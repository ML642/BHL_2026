package app.rubblemesh.protocol;

import java.security.SecureRandom;
import java.util.Arrays;

/** Random 8-byte command id (SPEC §8.1). Ordered as unsigned bytes for dataHash. */
public final class CommandId implements Comparable<CommandId> {
    public static final int SIZE = Protocol.COMMAND_ID_SIZE;

    private final byte[] bytes;

    private CommandId(byte[] bytes) {
        this.bytes = bytes;
    }

    public static CommandId of(byte[] bytes) {
        if (bytes.length != SIZE) throw new IllegalArgumentException("command id must be " + SIZE + " bytes");
        return new CommandId(bytes.clone());
    }

    public static CommandId random(SecureRandom random) {
        byte[] b = new byte[SIZE];
        random.nextBytes(b);
        return new CommandId(b);
    }

    public byte[] toBytes() {
        return bytes.clone();
    }

    public String getHex() {
        return Bytes.toHex(bytes);
    }

    @Override
    public int compareTo(CommandId other) {
        return Bytes.compareUnsigned(bytes, other.bytes);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CommandId && Arrays.equals(bytes, ((CommandId) o).bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return getHex();
    }
}
