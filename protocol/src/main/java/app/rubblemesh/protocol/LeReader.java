package app.rubblemesh.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Little-endian byte reader. Any read past the end throws {@link MalformedException}. */
public final class LeReader {
    private final byte[] buf;
    private final int end;
    private int pos;

    public LeReader(byte[] buf) {
        this(buf, 0, buf == null ? -1 : buf.length);
    }

    public LeReader(byte[] buf, int offset, int length) {
        if (buf == null || offset < 0 || length < 0 || offset > buf.length || length > buf.length - offset) {
            throw new MalformedException("bad slice");
        }
        this.buf = buf;
        this.pos = offset;
        this.end = offset + length;
    }

    public int u8() {
        require(1);
        return buf[pos++] & 0xFF;
    }

    public int i8() {
        require(1);
        return buf[pos++];
    }

    public int u16() {
        require(2);
        int v = (buf[pos] & 0xFF) | (buf[pos + 1] & 0xFF) << 8;
        pos += 2;
        return v;
    }

    public int i16() {
        return (short) u16();
    }

    public int i32() {
        require(4);
        int v = 0;
        for (int i = 0; i < 4; i++) v |= (buf[pos + i] & 0xFF) << (8 * i);
        pos += 4;
        return v;
    }

    public long i64() {
        require(8);
        long v = 0;
        for (int i = 0; i < 8; i++) v |= (long) (buf[pos + i] & 0xFF) << (8 * i);
        pos += 8;
        return v;
    }

    public byte[] bytes(int n) {
        if (n < 0) throw new MalformedException("negative length");
        require(n);
        byte[] out = Arrays.copyOfRange(buf, pos, pos + n);
        pos += n;
        return out;
    }

    public String str(int maxBytes) {
        int len = u8();
        if (len > maxBytes) throw new MalformedException("string longer than " + maxBytes);
        return new String(bytes(len), StandardCharsets.UTF_8);
    }

    public int position() {
        return pos;
    }

    public int remaining() {
        return end - pos;
    }

    /** Fails on trailing bytes: every format here has an exact length. */
    public void expectEnd() {
        if (pos != end) throw new MalformedException((end - pos) + " trailing bytes");
    }

    private void require(int n) {
        if (end - pos < n) throw new MalformedException("truncated: need " + n + ", have " + (end - pos));
    }
}
