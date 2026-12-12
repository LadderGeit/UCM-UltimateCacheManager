package com.ucm.engine;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;

import javax.imageio.ImageIO;

/**
 * How the engine packs arrays and pictures into a JSON answer: arrays as base64 of their
 * little-endian bytes, which the page reads straight into typed arrays, and pictures as PNG data
 * URLs an image element can show.
 */
final class Encode {

    private Encode() {}

    static String b64(byte[] a) {
        return Base64.getEncoder().encodeToString(a);
    }

    static String b64(short[] a) {
        ByteBuffer b = littleEndian(a.length * Short.BYTES);
        b.asShortBuffer().put(a);
        return b64(b.array());
    }

    static String b64(int[] a) {
        ByteBuffer b = littleEndian(a.length * Integer.BYTES);
        b.asIntBuffer().put(a);
        return b64(b.array());
    }

    static String b64(float[] a) {
        ByteBuffer b = littleEndian(a.length * Float.BYTES);
        b.asFloatBuffer().put(a);
        return b64(b.array());
    }

    static String png(BufferedImage img) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(img, "png", bytes);
        return "data:image/png;base64," + b64(bytes.toByteArray());
    }

    private static ByteBuffer littleEndian(int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
