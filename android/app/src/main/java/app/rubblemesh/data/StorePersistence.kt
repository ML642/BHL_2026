package app.rubblemesh.data

import androidx.core.util.AtomicFile
import app.rubblemesh.protocol.Command
import app.rubblemesh.protocol.CommandId
import app.rubblemesh.protocol.LeReader
import app.rubblemesh.protocol.LeWriter
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.NodeId
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** Raw persisted item: bytes as received plus local metadata. Validated again on load. */
class PersistedItem(val bytes: ByteArray, val receivedAt: Long, val receivedFrom: NodeId?)

/** [retiredCommands]: ids of commands dropped by age or limit, so peers cannot hand them back after a restart. */
class StoreSnapshot(
    val records: List<PersistedItem>,
    val commands: List<PersistedItem>,
    val retiredCommands: List<CommandId> = emptyList(),
)

interface StorePersistence {
    fun save(records: List<StoredRecord>, commands: List<StoredCommand>, retiredCommands: List<CommandId>)
    fun load(): StoreSnapshot?
}

/**
 * Keeps the gossip store across process restarts in one small binary file. The data set is tiny (≤ 500 signed
 * records, ≤ 1000 commands) and holds no plaintext profiles: profiles inside records are HPKE ciphertext.
 * Writes are coalesced on a background thread; only the latest snapshot is written.
 */
class FileStorePersistence(dir: File) : StorePersistence {
    private val file = AtomicFile(File(dir, "node_store.bin"))
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "store-writer") }
    private class Pending(val records: List<StoredRecord>, val commands: List<StoredCommand>, val retired: List<CommandId>)

    private val pending = AtomicReference<Pending?>(null)

    override fun save(records: List<StoredRecord>, commands: List<StoredCommand>, retiredCommands: List<CommandId>) {
        if (pending.getAndSet(Pending(records, commands, retiredCommands)) == null) executor.execute(::writeLatest)
    }

    private fun writeLatest() {
        val p = pending.getAndSet(null) ?: return
        val w = LeWriter(4096).u8(FORMAT).u16(p.records.size)
        p.records.forEach { w.u16(it.bytes.size).bytes(it.bytes); writeMeta(w, it.receivedAt, it.receivedFrom) }
        w.u16(p.commands.size)
        p.commands.forEach { w.bytes(it.bytes, Command.SIZE); writeMeta(w, it.receivedAt, it.receivedFrom) }
        w.u16(p.retired.size)
        p.retired.forEach { w.bytes(it.toBytes()) }
        var out: java.io.FileOutputStream? = null
        try {
            out = file.startWrite()
            out.write(w.toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            out?.let(file::failWrite)
        }
    }

    override fun load(): StoreSnapshot? = try {
        val r = LeReader(file.readFully())
        val format = r.u8()
        if (format != FORMAT && format != FORMAT_WITHOUT_RETIRED) null else {
            val records = List(r.u16()) { readItem(r, r.u16()) }
            val commands = List(r.u16()) { readItem(r, Command.SIZE) }
            val retired = if (format == FORMAT) List(r.u16()) { CommandId.of(r.bytes(CommandId.SIZE)) } else emptyList()
            StoreSnapshot(records, commands, retired)
        }
    } catch (e: IOException) {
        null
    } catch (e: MalformedException) {
        null
    }

    private fun writeMeta(w: LeWriter, receivedAt: Long, from: NodeId?) {
        w.i64(receivedAt)
        if (from == null) w.u8(0) else w.u8(1).bytes(from.toBytes())
    }

    private fun readItem(r: LeReader, size: Int): PersistedItem {
        val bytes = r.bytes(size)
        val receivedAt = r.i64()
        val from = if (r.u8() == 1) NodeId.of(r.bytes(NodeId.SIZE)) else null
        return PersistedItem(bytes, receivedAt, from)
    }

    private companion object {
        /** Local file format, not a wire format: 2 appends the retired command ids. */
        const val FORMAT = 2
        const val FORMAT_WITHOUT_RETIRED = 1
    }
}
