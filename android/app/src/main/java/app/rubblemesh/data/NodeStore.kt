package app.rubblemesh.data

import app.rubblemesh.protocol.Bytes
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.DataHash
import app.rubblemesh.protocol.GossipFrame
import app.rubblemesh.protocol.InventoryEntry
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.NodeRecord
import app.rubblemesh.protocol.Protocol
import app.rubblemesh.protocol.SignatureVerifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A validated record plus local metadata that never goes on the wire (SPEC §7). */
class StoredRecord(
    val record: NodeRecord,
    val bytes: ByteArray,
    /** Wall-clock ms on this phone. */
    val receivedAt: Long,
    /** Peer we got it from; null for our own record. Shown as "via <short id>". */
    val receivedFrom: NodeId?,
)

class StoredCommand(
    val command: Command,
    val bytes: ByteArray,
    val receivedAt: Long,
    val receivedFrom: NodeId?,
)

enum class UpsertResult { NEW, UPDATED, STALE, INVALID }

data class StoreStats(
    val records: Int = 0,
    val commands: Int = 0,
    val invalidRecords: Int = 0,
    val invalidCommands: Int = 0,
)

/**
 * Everything this node holds and gossips: signed records (one per nodeId) and rescuer commands.
 *
 * - Nothing is stored before its signature is checked (SPEC §7, §8.2).
 * - Merge: per nodeId keep the higher version; on equal versions keep the existing one.
 * - Limits: 500 records (relays evicted first), 1000 commands kept for 24 h by local receive time. A dropped
 *   command id is remembered, so the same command does not come back from a peer that received it later.
 *
 * Thread-safe; state is published through StateFlows for the UI and the gossip engine.
 */
class NodeStore(
    private val verifier: SignatureVerifier,
    private val commandPublicKey: ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val persistence: StorePersistence? = null,
) {
    private val lock = Any()
    private val recordMap = LinkedHashMap<NodeId, StoredRecord>()
    private val commandMap = LinkedHashMap<CommandId, StoredCommand>()
    /** Ids of commands dropped by age or by the limit, so a peer that got them later cannot hand them back. */
    private val retiredCommands = LinkedHashSet<CommandId>()
    private var invalidRecords = 0
    private var invalidCommands = 0

    private val _records = MutableStateFlow<List<StoredRecord>>(emptyList())
    val records: StateFlow<List<StoredRecord>> = _records.asStateFlow()

    private val _commands = MutableStateFlow<List<StoredCommand>>(emptyList())
    val commands: StateFlow<List<StoredCommand>> = _commands.asStateFlow()

    /** dataHash as 8 hex chars, so StateFlow equality works. */
    private val _dataHash = MutableStateFlow(Bytes.toHex(DataHash.compute(emptyList(), emptyList())))
    val dataHashHex: StateFlow<String> = _dataHash.asStateFlow()

    private val _stats = MutableStateFlow(StoreStats())
    val stats: StateFlow<StoreStats> = _stats.asStateFlow()

    private data class Snapshot(
        val records: List<StoredRecord>,
        val commands: List<StoredCommand>,
        val dataHashHex: String,
        val stats: StoreStats,
        val persist: Boolean,
    )

    /** Loads the persisted snapshot, re-validating every item. */
    fun restore() {
        val snapshot = persistence?.load() ?: return
        val published = synchronized(lock) {
            snapshot.records.forEach { s ->
                decodeValidRecord(s.bytes)?.let { recordMap[it.nodeId] = StoredRecord(it, s.bytes, s.receivedAt, s.receivedFrom) }
            }
            snapshot.commands.forEach { s ->
                decodeValidCommand(s.bytes)?.let { commandMap[it.id] = StoredCommand(it, s.bytes, s.receivedAt, s.receivedFrom) }
            }
            pruneCommands()
            snapshotLocked(persist = false)
        }
        publish(published)
    }

    fun upsertRecord(bytes: ByteArray, from: NodeId?): UpsertResult {
        val (result, snapshot) = synchronized(lock) {
            val record = decodeValidRecord(bytes)
            if (record == null) {
                invalidRecords++
                return@synchronized UpsertResult.INVALID to snapshotLocked(persist = false)
            }
            val existing = recordMap[record.nodeId]
            if (existing != null && record.version <= existing.record.version) {
                return@synchronized UpsertResult.STALE to null
            }
            if (existing == null) evictRecordIfFull()
            recordMap[record.nodeId] = StoredRecord(record, bytes.clone(), clock(), from)
            (if (existing == null) UpsertResult.NEW else UpsertResult.UPDATED) to snapshotLocked()
        }
        snapshot?.let(::publish)
        return result
    }

    /** @return the stored command if it is new and valid; null for duplicates and invalid ones. */
    fun addCommand(bytes: ByteArray, from: NodeId?): StoredCommand? {
        val (stored, snapshot) = synchronized(lock) {
            val command = decodeValidCommand(bytes)
            if (command == null) {
                invalidCommands++
                return@synchronized null to snapshotLocked(persist = false)
            }
            if (commandMap.containsKey(command.id) || command.id in retiredCommands) {
                return@synchronized null to null
            }
            pruneCommands()
            if (commandMap.size >= Protocol.MAX_COMMANDS) {
                commandMap.values.minByOrNull { it.receivedAt }?.let { retireCommand(it.command.id) }
            }
            val item = StoredCommand(command, bytes.clone(), clock(), from)
            commandMap[command.id] = item
            item to snapshotLocked()
        }
        snapshot?.let(::publish)
        return stored
    }

    fun record(nodeId: NodeId): StoredRecord? = synchronized(lock) { recordMap[nodeId] }

    fun inventory(): GossipFrame.Inventory = synchronized(lock) {
        GossipFrame.Inventory(
            recordMap.values.map { InventoryEntry(it.record.nodeId, it.record.version) },
            commandMap.keys.toList(),
        )
    }

    /** Records the peer lacks or holds in an older version, given what we know it has. */
    fun recordsMissingFrom(peerHas: Map<NodeId, Long>): List<StoredRecord> = synchronized(lock) {
        recordMap.values.filter { (peerHas[it.record.nodeId] ?: Long.MIN_VALUE) < it.record.version }
    }

    fun commandsMissingFrom(peerHas: Set<CommandId>): List<StoredCommand> = synchronized(lock) {
        commandMap.values.filter { it.command.id !in peerHas }
    }

    /** True when a valid DOWNLOADED command exists for this SOS session (SPEC §8.3). */
    fun isDownloaded(nodeId: NodeId, createdAt: Long): Boolean = synchronized(lock) {
        commandMap.values.any { it.command.kind == Command.Kind.DOWNLOADED && it.command.targets(nodeId, createdAt) }
    }

    private fun decodeValidRecord(bytes: ByteArray): NodeRecord? = try {
        NodeRecord.decode(bytes).takeIf { it.isValid(verifier) }
    } catch (e: MalformedException) {
        null
    }

    private fun decodeValidCommand(bytes: ByteArray): Command? = try {
        Command.decode(bytes).takeIf { it.isValid(verifier, commandPublicKey) }
    } catch (e: MalformedException) {
        null
    }

    /** When full, drop the relay (createdAt = 0) heard of longest ago; SOS records go last. Never our own. */
    private fun evictRecordIfFull() {
        if (recordMap.size < Protocol.MAX_RECORDS) return
        val candidates = recordMap.values.filter { it.receivedFrom != null }
        val victim = candidates.filter { !it.record.isSos }.minByOrNull { it.receivedAt }
            ?: candidates.minByOrNull { it.receivedAt }
            ?: return
        recordMap.remove(victim.record.nodeId)
    }

    private fun pruneCommands() {
        val cutoff = clock() - COMMAND_TTL_MS
        commandMap.values.filter { it.receivedAt < cutoff }.forEach { retireCommand(it.command.id) }
    }

    private fun retireCommand(id: CommandId) {
        commandMap.remove(id)
        retiredCommands += id
        if (retiredCommands.size > MAX_RETIRED_COMMANDS) retiredCommands.remove(retiredCommands.first())
    }

    private fun snapshotLocked(persist: Boolean = true): Snapshot {
        val records = recordMap.values.toList()
        val commands = commandMap.values.toList()
        val hash = Bytes.toHex(
            DataHash.compute(records.map { InventoryEntry(it.record.nodeId, it.record.version) }, commandMap.keys),
        )
        return Snapshot(records, commands, hash, StoreStats(records.size, commands.size, invalidRecords, invalidCommands), persist)
    }

    private fun publish(s: Snapshot) {
        _records.value = s.records
        _commands.value = s.commands
        _dataHash.value = s.dataHashHex
        _stats.value = s.stats
        if (s.persist) persistence?.save(s.records, s.commands)
    }

    companion object {
        const val COMMAND_TTL_MS = 24 * 3600 * 1000L
        /** 16 bytes each: a few seconds of memory for far more ids than one disaster produces. */
        const val MAX_RETIRED_COMMANDS = 4 * Protocol.MAX_COMMANDS
    }
}
