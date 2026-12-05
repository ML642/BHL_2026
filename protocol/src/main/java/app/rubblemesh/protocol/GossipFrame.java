package app.rubblemesh.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Gossip session frames over Nearby {@code BYTES} payloads: {@code type u8 ‖ body}, at most
 * {@link Protocol#MAX_FRAME_BYTES} each (SPEC §9.3).
 */
public abstract class GossipFrame {
    public static final int HELLO = 0x01;
    public static final int INVENTORY = 0x02;
    public static final int RECORDS = 0x03;
    public static final int COMMANDS = 0x04;
    public static final int DONE = 0x05;

    private GossipFrame() {
    }

    public abstract byte[] encode();

    public static GossipFrame decode(byte[] bytes) {
        if (bytes == null) throw new MalformedException("null frame");
        if (bytes.length > Protocol.MAX_FRAME_BYTES) throw new MalformedException("frame too long");
        LeReader r = new LeReader(bytes);
        int type = r.u8();
        GossipFrame frame;
        switch (type) {
            case HELLO:
                frame = new Hello(r.u8(), NodeId.of(r.bytes(NodeId.SIZE)), Mode.fromCode(r.u8()));
                break;
            case INVENTORY:
                frame = Inventory.read(r);
                break;
            case RECORDS:
                frame = new Records(readBlobs(r, true));
                break;
            case COMMANDS:
                frame = new Commands(readBlobs(r, false));
                break;
            case DONE:
                frame = new Done();
                break;
            default:
                throw new MalformedException("unknown frame type " + type);
        }
        r.expectEnd();
        return frame;
    }

    /** Splits records into RECORDS frames that each fit in {@link Protocol#MAX_FRAME_BYTES}. */
    public static List<Records> recordFrames(List<byte[]> records) {
        List<Records> frames = new ArrayList<>();
        List<byte[]> batch = new ArrayList<>();
        int size = 3;
        for (byte[] record : records) {
            int itemSize = 2 + record.length;
            if (!batch.isEmpty() && size + itemSize > Protocol.MAX_FRAME_BYTES) {
                frames.add(new Records(batch));
                batch = new ArrayList<>();
                size = 3;
            }
            batch.add(record);
            size += itemSize;
        }
        if (!batch.isEmpty()) frames.add(new Records(batch));
        return frames;
    }

    /** Splits commands into COMMANDS frames that each fit in {@link Protocol#MAX_FRAME_BYTES}. */
    public static List<Commands> commandFrames(List<byte[]> commands) {
        int perFrame = (Protocol.MAX_FRAME_BYTES - 3) / Command.SIZE;
        List<Commands> frames = new ArrayList<>();
        for (int i = 0; i < commands.size(); i += perFrame) {
            frames.add(new Commands(new ArrayList<>(commands.subList(i, Math.min(commands.size(), i + perFrame)))));
        }
        return frames;
    }

    private static List<byte[]> readBlobs(LeReader r, boolean lengthPrefixed) {
        int count = r.u16();
        List<byte[]> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(r.bytes(lengthPrefixed ? r.u16() : Command.SIZE));
        }
        return out;
    }

    public static final class Hello extends GossipFrame {
        public final int protocolVersion;
        public final NodeId nodeId;
        public final Mode mode;

        public Hello(int protocolVersion, NodeId nodeId, Mode mode) {
            this.protocolVersion = protocolVersion;
            this.nodeId = nodeId;
            this.mode = mode;
        }

        @Override
        public byte[] encode() {
            return new LeWriter(9).u8(HELLO).u8(protocolVersion).bytes(nodeId.toBytes()).u8(mode.getCode()).toByteArray();
        }
    }

    /** What a node holds: record versions by nodeId and command ids. */
    public static final class Inventory extends GossipFrame {
        public final List<InventoryEntry> records;
        public final List<CommandId> commands;

        public Inventory(List<InventoryEntry> records, List<CommandId> commands) {
            this.records = Collections.unmodifiableList(new ArrayList<>(records));
            this.commands = Collections.unmodifiableList(new ArrayList<>(commands));
        }

        @Override
        public byte[] encode() {
            LeWriter w = new LeWriter(5 + records.size() * 14 + commands.size() * CommandId.SIZE);
            w.u8(INVENTORY).u16(records.size());
            for (InventoryEntry e : records) w.bytes(e.nodeId.toBytes()).i64(e.version);
            w.u16(commands.size());
            for (CommandId id : commands) w.bytes(id.toBytes());
            if (w.size() > Protocol.MAX_FRAME_BYTES) throw new IllegalStateException("inventory frame too long");
            return w.toByteArray();
        }

        static Inventory read(LeReader r) {
            int nRec = r.u16();
            List<InventoryEntry> records = new ArrayList<>(nRec);
            for (int i = 0; i < nRec; i++) records.add(new InventoryEntry(NodeId.of(r.bytes(NodeId.SIZE)), r.i64()));
            int nCmd = r.u16();
            List<CommandId> commands = new ArrayList<>(nCmd);
            for (int i = 0; i < nCmd; i++) commands.add(CommandId.of(r.bytes(CommandId.SIZE)));
            return new Inventory(records, commands);
        }
    }

    /** Encoded {@link NodeRecord}s, each prefixed with its u16 length. */
    public static final class Records extends GossipFrame {
        public final List<byte[]> records;

        public Records(List<byte[]> records) {
            this.records = Collections.unmodifiableList(new ArrayList<>(records));
        }

        @Override
        public byte[] encode() {
            LeWriter w = new LeWriter(Protocol.MAX_FRAME_BYTES);
            w.u8(RECORDS).u16(records.size());
            for (byte[] rec : records) w.u16(rec.length).bytes(rec);
            if (w.size() > Protocol.MAX_FRAME_BYTES) throw new IllegalStateException("frame too long; use recordFrames()");
            return w.toByteArray();
        }
    }

    /** Encoded {@link Command}s, fixed size each. */
    public static final class Commands extends GossipFrame {
        public final List<byte[]> commands;

        public Commands(List<byte[]> commands) {
            this.commands = Collections.unmodifiableList(new ArrayList<>(commands));
        }

        @Override
        public byte[] encode() {
            LeWriter w = new LeWriter(3 + commands.size() * Command.SIZE);
            w.u8(COMMANDS).u16(commands.size());
            for (byte[] cmd : commands) w.bytes(cmd, Command.SIZE);
            if (w.size() > Protocol.MAX_FRAME_BYTES) throw new IllegalStateException("frame too long; use commandFrames()");
            return w.toByteArray();
        }
    }

    public static final class Done extends GossipFrame {
        @Override
        public byte[] encode() {
            return new byte[] {DONE};
        }
    }
}
