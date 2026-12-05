package app.rubblemesh.data

import androidx.core.util.AtomicFile
import app.rubblemesh.protocol.Command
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

class StoreSnapshot(val records: List<PersistedItem>, val commands: List<PersistedItem>)

interface StorePersistence {
    fun save(records: List<StoredRecord>, commands: List<StoredCommand>)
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
    private val pending = AtomicReference<Pair<List<StoredRecord>, List<StoredCommand>>?>(null)

    override fun save(records: List<StoredRecord>, commands: List<StoredCommand>) {
        if (pending.getAndSet(records to commands) == null) executor.execute(::writeLatest)
    }

    private fun writeLatest() {
        val (records, commands) = pending.getAndSet(null) ?: return
        val w = LeWriter(4096).u8(FORMAT).u16(records.size)
        records.forEach { w.u16(it.bytes.size).bytes(it.bytes); writeMeta(w, it.receivedAt, it.receivedFrom) }
        w.u16(commands.size)
        commands.forEach { w.bytes(it.bytes, Command.SIZE); writeMeta(w, it.receivedAt, it.receivedFrom) }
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
        if (r.u8() != FORMAT) null else {
            val records = List(r.u16()) { readItem(r, r.u16()) }
            val commands = List(r.u16()) { readItem(r, Command.SIZE) }
            StoreSnapshot(records, commands)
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
        const val FORMAT = 1
    }
}
