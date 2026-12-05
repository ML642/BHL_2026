package app.rubblemesh.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Little-endian byte writer. Every method range-checks its value so encoders never silently truncate. */
public final class LeWriter {
    private byte[] buf;
    private int size;

    public LeWriter(int initialCapacity) {
        buf = new byte[Math.max(16, initialCapacity)];
    }

    public LeWriter u8(int v) {
        checkRange(v, 0, 0xFF, "u8");
        return put(v);
    }

    public LeWriter i8(int v) {
        checkRange(v, Byte.MIN_VALUE, Byte.MAX_VALUE, "i8");
        return put(v);
    }

    public LeWriter u16(int v) {
        checkRange(v, 0, 0xFFFF, "u16");
        return put(v).put(v >>> 8);
    }

    public LeWriter i16(int v) {
        checkRange(v, Short.MIN_VALUE, Short.MAX_VALUE, "i16");
        return put(v).put(v >>> 8);
    }

    public LeWriter i32(int v) {
        for (int i = 0; i < 4; i++) put(v >>> (8 * i));
        return this;
    }

    public LeWriter i64(long v) {
        for (int i = 0; i < 8; i++) put((int) (v >>> (8 * i)));
        return this;
    }

    public LeWriter bytes(byte[] b) {
        ensure(b.length);
        System.arraycopy(b, 0, buf, size, b.length);
        size += b.length;
        return this;
    }

    /** Writes exactly {@code expectedLength} bytes or throws. */
    public LeWriter bytes(byte[] b, int expectedLength) {
        if (b.length != expectedLength) {
            throw new IllegalArgumentException("expected " + expectedLength + " bytes, got " + b.length);
        }
        return bytes(b);
    }

    /** {@code u8 length ‖ UTF-8}; throws if the encoded string is longer than {@code maxBytes}. */
    public LeWriter str(String s, int maxBytes) {
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > maxBytes || utf8.length > 0xFF) {
            throw new IllegalArgumentException("string longer than " + maxBytes + " bytes");
        }
        return u8(utf8.length).bytes(utf8);
    }

    public int size() {
        return size;
    }

    public byte[] toByteArray() {
        return Arrays.copyOf(buf, size);
    }

    private LeWriter put(int v) {
        ensure(1);
        buf[size++] = (byte) v;
        return this;
    }

    private void ensure(int extra) {
        if (size + extra > buf.length) buf = Arrays.copyOf(buf, Math.max(buf.length * 2, size + extra));
    }

    private static void checkRange(long v, long min, long max, String type) {
        if (v < min || v > max) throw new IllegalArgumentException(type + " out of range: " + v);
    }
}
