package app.rubblemesh.protocol;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** 4-byte summary of everything a node holds; equal hashes mean nothing to exchange (SPEC §9.4). */
public final class DataHash {
    private DataHash() {
    }

    public static byte[] compute(Collection<InventoryEntry> records, Collection<CommandId> commands) {
        List<InventoryEntry> sortedRecords = new ArrayList<>(records);
        sortedRecords.sort(Comparator.comparing(e -> e.nodeId));
        List<CommandId> sortedCommands = new ArrayList<>(commands);
        sortedCommands.sort(Comparator.naturalOrder());

        LeWriter w = new LeWriter(1 + sortedRecords.size() * 14 + sortedCommands.size() * CommandId.SIZE);
        for (InventoryEntry e : sortedRecords) w.bytes(e.nodeId.toBytes()).i64(e.version);
        w.u8(0xFF);
        for (CommandId id : sortedCommands) w.bytes(id.toBytes());

        byte[] digest = Bytes.sha256(w.toByteArray());
        byte[] out = new byte[Protocol.DATA_HASH_SIZE];
        System.arraycopy(digest, 0, out, 0, out.length);
        return out;
    }
}
