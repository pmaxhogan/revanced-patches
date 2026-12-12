package app.vantage.extension.music;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and rebuilds protobuf messages on the wire format, by field number. Field numbers are part of
 * the protocol, so unlike the app's obfuscated message classes they do not move with an app update.
 */
final class ProtoWire {
    private static final int WIRE_VARINT = 0;
    private static final int WIRE_I64 = 1;
    private static final int WIRE_LEN = 2;
    private static final int WIRE_I32 = 5;

    private ProtoWire() {
    }

    /** One top-level field: [start, end) covers tag + value; value is [valueStart, end). */
    static final class Span {
        int number, wireType, start, valueStart, end;
    }

    /** Builds a message field by field. */
    static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void rawVarint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        Writer varint(int number, long value) {
            rawVarint((long) number << 3 | WIRE_VARINT);
            rawVarint(value);
            return this;
        }

        Writer bytes(int number, byte[] value) {
            rawVarint((long) number << 3 | WIRE_LEN);
            rawVarint(value.length);
            return raw(value);
        }

        Writer string(int number, String value) {
            return bytes(number, value.getBytes(StandardCharsets.UTF_8));
        }

        Writer message(int number, Writer value) {
            return bytes(number, value.toByteArray());
        }

        /** Appends fields that are already encoded. */
        Writer raw(byte[] fields) {
            out.write(fields, 0, fields.length);
            return this;
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    private static long readVarint(byte[] b, int[] pos) {
        long result = 0;
        int shift = 0;
        while (true) {
            byte x = b[pos[0]++];
            result |= (long) (x & 0x7f) << shift;
            if ((x & 0x80) == 0) return result;
            shift += 7;
            if (shift > 63) throw new IllegalArgumentException("malformed varint");
        }
    }

    /** Reads the field at pos[0], or returns null at the end of the buffer. */
    static Span next(byte[] b, int[] pos) {
        if (pos[0] >= b.length) return null;
        Span s = new Span();
        s.start = pos[0];
        long tag = readVarint(b, pos);
        s.number = (int) (tag >>> 3);
        s.wireType = (int) (tag & 7);
        switch (s.wireType) {
            case WIRE_VARINT:
                s.valueStart = pos[0];
                readVarint(b, pos);
                break;
            case WIRE_I64:
                s.valueStart = pos[0];
                pos[0] += 8;
                break;
            case WIRE_LEN: {
                long len = readVarint(b, pos);
                s.valueStart = pos[0];
                pos[0] += (int) len;
                break;
            }
            case WIRE_I32:
                s.valueStart = pos[0];
                pos[0] += 4;
                break;
            default:
                throw new IllegalArgumentException("unsupported wire type " + s.wireType);
        }
        if (pos[0] < s.valueStart || pos[0] > b.length) {
            throw new IllegalArgumentException("truncated field " + s.number);
        }
        s.end = pos[0];
        return s;
    }

    /** The values of every length-delimited field with this number, in order. */
    static List<byte[]> all(byte[] b, int number) {
        List<byte[]> values = new ArrayList<>();
        int[] pos = {0};
        for (Span s; (s = next(b, pos)) != null; ) {
            if (s.number != number || s.wireType != WIRE_LEN) continue;
            byte[] value = new byte[s.end - s.valueStart];
            System.arraycopy(b, s.valueStart, value, 0, value.length);
            values.add(value);
        }
        return values;
    }

    static byte[] firstField(byte[] b, int number) {
        List<byte[]> values = all(b, number);
        return values.isEmpty() ? null : values.get(0);
    }

    /** The first value at the end of a chain of nested fields, or null when a link is missing. */
    static byte[] path(byte[] b, int... numbers) {
        for (int number : numbers) {
            if (b == null) return null;
            b = firstField(b, number);
        }
        return b;
    }

    static long firstVarint(byte[] b, int number, long absent) {
        int[] pos = {0};
        for (Span s; (s = next(b, pos)) != null; ) {
            if (s.number == number && s.wireType == WIRE_VARINT) {
                return readVarint(b, new int[]{s.valueStart});
            }
        }
        return absent;
    }

    /** {@code base} without the given fields, followed by those fields as they appear in {@code donor}. */
    static byte[] replaceFields(byte[] base, byte[] donor, int... numbers) {
        Writer out = new Writer();
        copyFields(base, out, false, numbers);
        copyFields(donor, out, true, numbers);
        return out.toByteArray();
    }

    private static void copyFields(byte[] from, Writer to, boolean listed, int... numbers) {
        int[] pos = {0};
        for (Span s; (s = next(from, pos)) != null; ) {
            if (contains(numbers, s.number) == listed) to.out.write(from, s.start, s.end - s.start);
        }
    }

    private static boolean contains(int[] values, int v) {
        for (int x : values) if (x == v) return true;
        return false;
    }

    /** Whether the encoded tag of a length-delimited field occurs anywhere in the bytes, at any depth. */
    static boolean mentionsField(byte[] b, int number) {
        Writer tag = new Writer();
        tag.rawVarint((long) number << 3 | WIRE_LEN);
        byte[] wanted = tag.toByteArray();
        for (int i = 0; i + wanted.length <= b.length; i++) {
            int j = 0;
            while (j < wanted.length && b[i + j] == wanted[j]) j++;
            if (j == wanted.length) return true;
        }
        return false;
    }
}
