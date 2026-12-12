package com.ucm.cache;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The game cache's encoding of numbers, strings and params, in one place: every definition and
 * index in the cache is big-endian, unsigned unless said otherwise, with strings as ISO-8859-1
 * bytes ending in a zero byte.
 *
 * <p>Each decoder used to carry its own copy of these; one copy means one behaviour.
 */
public final class CacheBytes {
    /** The largest value an unsigned byte holds, and so the most entries a byte count can give. */
    public static final int U8_MAX = 0xFF;

    /**
     * The largest value an unsigned short holds; the cache writes "none" as this in short fields.
     */
    public static final int U16_MAX = 0xFFFF;

    /** The largest value an unsigned 24-bit number holds. */
    public static final int U24_MAX = 0xFFFFFF;

    /** The byte that ends a string. */
    public static final int STRING_END = 0;

    /** Bytes in a short and an int. */
    public static final int SHORT_BYTES = Short.BYTES;

    public static final int INT_BYTES = Integer.BYTES;

    /** A three-byte number, as group lengths and sector numbers are. */
    public static final int U24_BYTES = 3;

    /** In a params block: the flag byte that says a value is a string rather than an int. */
    private static final int PARAM_IS_STRING = 1;

    private static final int PARAM_IS_INT = 0;

    /** A param's key is 24 bits. */
    private static final int PARAM_KEY_BYTES = 3;

    private CacheBytes() {}

    // --- reading from a buffer's position -----------------------------------------------------

    public static int u8(ByteBuffer b) {
        return Byte.toUnsignedInt(b.get());
    }

    public static int u16(ByteBuffer b) {
        return Short.toUnsignedInt(b.getShort());
    }

    public static int u24(ByteBuffer b) {
        return u8(b) << Short.SIZE | u16(b);
    }

    public static void skip(ByteBuffer b, int bytes) {
        b.position(b.position() + bytes);
    }

    /** A two-byte big smart holding this means "none". */
    public static final int SMART_NONE = Short.MAX_VALUE;

    /** Two bytes, or four when the top bit is set (and then without it). */
    public static int bigSmart(ByteBuffer b) {
        return b.get(b.position()) < 0 ? b.getInt() & Integer.MAX_VALUE : u16(b);
    }

    /** A big smart where {@link #SMART_NONE} stands for none, read as -1. */
    public static int nullableBigSmart(ByteBuffer b) {
        boolean wide = b.get(b.position()) < 0;
        int v = bigSmart(b);
        return !wide && v == SMART_NONE ? -1 : v;
    }

    /** A string at the buffer's position; the position ends past its terminator. */
    public static String readString(ByteBuffer b) {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = u8(b)) != STRING_END) sb.append((char) c);
        return sb.toString();
    }

    public static void skipString(ByteBuffer b) {
        while (u8(b) != STRING_END) {
            // to the terminator
        }
    }

    // --- reading at an offset -----------------------------------------------------------------

    public static int u16(ByteBuffer b, int at) {
        return Byte.toUnsignedInt(b.get(at)) << Byte.SIZE | Byte.toUnsignedInt(b.get(at + 1));
    }

    public static int u24(ByteBuffer b, int at) {
        return Byte.toUnsignedInt(b.get(at)) << Short.SIZE | u16(b, at + 1);
    }

    public static int u16(byte[] b, int at) {
        return Byte.toUnsignedInt(b[at]) << Byte.SIZE | Byte.toUnsignedInt(b[at + 1]);
    }

    public static int u24(byte[] b, int at) {
        return Byte.toUnsignedInt(b[at]) << Short.SIZE | u16(b, at + 1);
    }

    /** A signed big-endian int at [at]. */
    public static int i32(byte[] b, int at) {
        return u16(b, at) << Short.SIZE | u16(b, at + SHORT_BYTES);
    }

    // --- writing ------------------------------------------------------------------------------

    /** [s] as the cache writes it: ISO-8859-1 bytes and the terminator. */
    public static byte[] string(String s) {
        byte[] text = s.getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[text.length + 1];
        System.arraycopy(text, 0, out, 0, text.length);
        out[text.length] = STRING_END;
        return out;
    }

    /** [v]'s low three bytes, high first. */
    public static byte[] u24Bytes(int v) {
        return new byte[] {(byte) (v >> 2 * Byte.SIZE), (byte) (v >> Byte.SIZE), (byte) v};
    }

    public static byte[] u16Bytes(int v) {
        return ByteBuffer.allocate(SHORT_BYTES).putShort((short) v).array();
    }

    public static byte[] i32Bytes(int v) {
        return ByteBuffer.allocate(INT_BYTES).putInt(v).array();
    }

    // --- params -------------------------------------------------------------------------------

    /**
     * A params block (opcode 249 of items, npcs and objects): a count byte, then per param a string
     * flag, a 24-bit key and an int or a string. Read into [into], whose kind decides the order the
     * params come back in, and so the order a caller that rewrites them writes them in.
     */
    public static <M extends Map<Integer, Object>> M readParams(byte[] payload, M into) {
        ByteBuffer b = ByteBuffer.wrap(payload);
        int count = u8(b);
        for (int i = 0; i < count; i++) {
            boolean isString = u8(b) == PARAM_IS_STRING;
            int key = u24(b);
            into.put(key, isString ? readString(b) : (Object) b.getInt());
        }
        return into;
    }

    /** Moves [b] past a params block at its position. */
    public static void skipParams(ByteBuffer b) {
        for (int i = u8(b); i > 0; i--) {
            boolean isString = u8(b) == PARAM_IS_STRING;
            skip(b, PARAM_KEY_BYTES);
            if (isString) skipString(b);
            else skip(b, INT_BYTES);
        }
    }

    /**
     * [params] as a params block, in the map's order. The count is one byte, so a caller with more
     * than {@link #U8_MAX} params has to refuse them first.
     */
    public static byte[] paramBytes(Map<Integer, Object> params) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(params.size());
        for (Map.Entry<Integer, Object> e : params.entrySet()) {
            boolean isString = e.getValue() instanceof String;
            out.write(isString ? PARAM_IS_STRING : PARAM_IS_INT);
            int key = e.getKey();
            out.write(key >>> Short.SIZE);
            out.writeBytes(u16Bytes(key));
            out.writeBytes(
                    isString ? string((String) e.getValue()) : i32Bytes((Integer) e.getValue()));
        }
        return out.toByteArray();
    }
}
