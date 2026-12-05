package app.rubblemesh.data

import app.rubblemesh.crypto.Ed25519Signer
import app.rubblemesh.crypto.Ed25519Verifier
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeRecord
import app.rubblemesh.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom

class NodeStoreTest {
    private var now = 1_000_000L
    private val commandKey = Ed25519Signer.generate()
    private val store = NodeStore(Ed25519Verifier, commandKey.publicKey, clock = { now })
    private val peer = Ed25519Signer.generate().nodeId

    private fun record(signer: Ed25519Signer, version: Long, createdAt: Long = 0, battery: Int = 50): ByteArray {
        val beacon = Beacon.builder(signer.nodeId, if (createdAt == 0L) Mode.RELAY else Mode.SOS).battery(battery).build()
        val unsigned = NodeRecord.unsigned(version, createdAt, beacon, signer.publicKey, ByteArray(0))
        return unsigned.withSignature(signer.sign(unsigned.signedBytes())).encode()
    }

    private fun command(target: NodeId = peer, createdAt: Long = 1): ByteArray {
        val unsigned = Command.unsigned(CommandId.random(SecureRandom()), Command.Kind.DOWNLOADED, target, createdAt, 1, peer)
        return unsigned.withSignature(commandKey.sign(unsigned.signedBytes())).encode()
    }

    @Test
    fun higherVersionWinsAndEqualKeepsExisting() {
        val node = Ed25519Signer.generate()
        assertEquals(UpsertResult.NEW, store.upsertRecord(record(node, 10, battery = 50), peer))
        assertEquals(UpsertResult.STALE, store.upsertRecord(record(node, 10, battery = 99), peer))
        assertEquals(50, store.record(node.nodeId)!!.record.beacon.battery)
        assertEquals(UpsertResult.STALE, store.upsertRecord(record(node, 9), peer))
        assertEquals(UpsertResult.UPDATED, store.upsertRecord(record(node, 11, battery = 40), peer))
        assertEquals(40, store.record(node.nodeId)!!.record.beacon.battery)
    }

    @Test
    fun invalidRecordsAreCountedNotStored() {
        val bytes = record(Ed25519Signer.generate(), 1)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertEquals(UpsertResult.INVALID, store.upsertRecord(bytes, peer))
        assertEquals(UpsertResult.INVALID, store.upsertRecord(byteArrayOf(1, 2, 3), peer))
        assertEquals(0, store.records.value.size)
        assertEquals(2, store.stats.value.invalidRecords)
    }

    @Test
    fun whenFullRelaysAreEvictedBeforeSosRecords() {
        val sos = Ed25519Signer.generate()
        store.upsertRecord(record(sos, 1, createdAt = 100), peer)
        now++
        val oldestRelay = Ed25519Signer.generate()
        store.upsertRecord(record(oldestRelay, 1), peer)
        repeat(Protocol.MAX_RECORDS - 2) {
            now++
            store.upsertRecord(record(Ed25519Signer.generate(), 1), peer)
        }
        assertEquals(Protocol.MAX_RECORDS, store.records.value.size)

        store.upsertRecord(record(Ed25519Signer.generate(), 1, createdAt = 200), peer)
        assertEquals(Protocol.MAX_RECORDS, store.records.value.size)
        assertNull("oldest relay goes first", store.record(oldestRelay.nodeId))
        assertNotNull("SOS record survives", store.record(sos.nodeId))
    }

    @Test
    fun duplicateCommandsAreIgnoredAndOldOnesExpire() {
        val bytes = command()
        assertNotNull(store.addCommand(bytes, peer))
        assertNull(store.addCommand(bytes, peer))
        assertEquals(1, store.commands.value.size)

        now += NodeStore.COMMAND_TTL_MS + 1
        store.addCommand(command(), peer)
        assertEquals("the 24-h-old command was pruned", 1, store.commands.value.size)
        assertNull("a peer that got it later cannot hand it back", store.addCommand(bytes, peer))
        assertEquals(1, store.commands.value.size)
    }

    @Test
    fun dataHashChangesWithContent() {
        val empty = store.dataHashHex.value
        store.upsertRecord(record(Ed25519Signer.generate(), 1), peer)
        val one = store.dataHashHex.value
        store.addCommand(command(), peer)
        assertEquals(3, setOf(empty, one, store.dataHashHex.value).size)
    }

    @Test
    fun floodOfNewSosRecordsCannotPushOutUndownloadedOnes() {
        val first = Ed25519Signer.generate()
        store.upsertRecord(record(first, 1, createdAt = 100), peer)
        repeat(Protocol.MAX_RECORDS - 1) {
            now++
            store.upsertRecord(record(Ed25519Signer.generate(), 1, createdAt = 100), peer)
        }
        now++
        assertEquals(UpsertResult.FULL, store.upsertRecord(record(Ed25519Signer.generate(), 1, createdAt = 200), peer))
        assertNotNull("the earliest victim stays", store.record(first.nodeId))
        assertEquals(Protocol.MAX_RECORDS, store.records.value.size)
    }

    @Test
    fun downloadedSosRecordsAreEvictedBeforeUndownloadedOnes() {
        val downloaded = Ed25519Signer.generate()
        store.upsertRecord(record(downloaded, 1, createdAt = 100), peer)
        store.addCommand(command(downloaded.nodeId, 100), peer)
        repeat(Protocol.MAX_RECORDS - 1) {
            now++
            store.upsertRecord(record(Ed25519Signer.generate(), 1, createdAt = 100), peer)
        }
        val newcomer = Ed25519Signer.generate()
        assertEquals(UpsertResult.NEW, store.upsertRecord(record(newcomer, 1, createdAt = 200), peer))
        assertNull("a rescuer already has it", store.record(downloaded.nodeId))
        assertNotNull(store.record(newcomer.nodeId))
    }

    @Test
    fun retiredCommandStaysRetiredAfterRestart() {
        val disk = MemoryPersistence()
        val first = NodeStore(Ed25519Verifier, commandKey.publicKey, clock = { now }, persistence = disk)
        val old = command()
        first.addCommand(old, peer)
        now += NodeStore.COMMAND_TTL_MS + 1
        first.addCommand(command(), peer) // prunes and retires the old one

        val restarted = NodeStore(Ed25519Verifier, commandKey.publicKey, clock = { now }, persistence = disk)
        restarted.restore()
        assertNull("a peer cannot hand the expired command back", restarted.addCommand(old, peer))
    }

    private class MemoryPersistence : StorePersistence {
        private var saved: StoreSnapshot? = null

        override fun save(records: List<StoredRecord>, commands: List<StoredCommand>, retiredCommands: List<CommandId>) {
            saved = StoreSnapshot(
                records.map { PersistedItem(it.bytes, it.receivedAt, it.receivedFrom) },
                commands.map { PersistedItem(it.bytes, it.receivedAt, it.receivedFrom) },
                retiredCommands,
            )
        }

        override fun load(): StoreSnapshot? = saved
    }
}
