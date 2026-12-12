package com.ucm.render.gl;

import com.ucm.GameUnits;
import com.ucm.render.Surface3D;
import com.ucm.render.TriangleSink;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Triangles in world space, ready to go to the graphics card.
 *
 * <p>Built by capturing what the software passes hand a {@link com.ucm.render.Raster}: each vertex
 * arrives in the capture camera's screen space and is mapped back to the world through {@link
 * Surface3D.Projector#worldOf}. Everything else a triangle carries - how it is coloured, its id,
 * its opacity, its depth bias - goes along with it unchanged, so the shaders can colour it exactly
 * as the software renderer would.
 *
 * <p>Not indexed: nearly every vertex belongs to one triangle and carries that triangle's colour
 * and id, so sharing vertices would save almost nothing.
 */
public final class Mesh implements TriangleSink {

    private static final int FLOATS = 8, INTS = 6;

    /** Room for this many triangles at first; the buffer doubles when it fills. */
    private static final int FIRST_TRIANGLES = 1024;

    /** How a triangle is coloured - one branch each in the fragment shader. */
    static final int FLAT = 0, SHADED = 1, TEXTURED = 2, HSL = 3;

    /**
     * Bytes per vertex: eight floats (x, y, z, shade, u, v, alpha, bias) and six ints (kind,
     * colour, layer, id, scroll u, scroll v).
     */
    static final int STRIDE = FLOATS * Float.BYTES + INTS * Integer.BYTES;

    private final Surface3D.Projector capture;
    private final Textures textures;
    private ByteBuffer data =
            ByteBuffer.allocateDirect(STRIDE * GameUnits.CORNERS * FIRST_TRIANGLES)
                    .order(ByteOrder.nativeOrder());
    private int vertices;

    Mesh(Surface3D.Projector capture, Textures textures) {
        this.capture = capture;
        this.textures = textures;
    }

    int vertexCount() {
        return vertices;
    }

    /** The packed vertices, positioned at zero and limited to what was written. */
    ByteBuffer data() {
        ByteBuffer out = data.duplicate().order(ByteOrder.nativeOrder());
        out.position(0);
        out.limit(vertices * STRIDE);
        return out;
    }

    /** Once uploaded the copy here is not needed; dropping it frees the memory. */
    void release() {
        data = ByteBuffer.allocateDirect(0);
    }

    private void vertex(
            double sx,
            double sy,
            double depth,
            float shade,
            float u,
            float v,
            float alpha,
            float bias,
            int kind,
            int colour,
            int layer,
            int id,
            int du,
            int dv) {
        if (data.remaining() < STRIDE) {
            ByteBuffer bigger =
                    ByteBuffer.allocateDirect(data.capacity() * 2).order(ByteOrder.nativeOrder());
            data.flip();
            bigger.put(data);
            data = bigger;
        }
        double[] w = capture.worldOf(sx, sy, depth);
        data.putFloat((float) w[0]).putFloat((float) w[1]).putFloat((float) w[2]);
        data.putFloat(shade).putFloat(u).putFloat(v).putFloat(alpha).putFloat(bias);
        data.putInt(kind).putInt(colour).putInt(layer).putInt(id).putInt(du).putInt(dv);
        vertices++;
    }

    // --- the sink -------------------------------------------------------------

    @Override
    public synchronized void flat(
            int id,
            double x0,
            double y0,
            double z0,
            double x1,
            double y1,
            double z1,
            double x2,
            double y2,
            double z2,
            int argb) {
        vertex(x0, y0, z0, 1, 0, 0, 1, 0, FLAT, argb, 0, id, 0, 0);
        vertex(x1, y1, z1, 1, 0, 0, 1, 0, FLAT, argb, 0, id, 0, 0);
        vertex(x2, y2, z2, 1, 0, 0, 1, 0, FLAT, argb, 0, id, 0, 0);
    }

    @Override
    public synchronized void shaded(
            int id,
            double x0,
            double y0,
            double z0,
            double l0,
            double x1,
            double y1,
            double z1,
            double l1,
            double x2,
            double y2,
            double z2,
            double l2,
            int rgb,
            double alpha,
            double bias) {
        vertex(x0, y0, z0, (float) l0, 0, 0, (float) alpha, (float) bias, SHADED, rgb, 0, id, 0, 0);
        vertex(x1, y1, z1, (float) l1, 0, 0, (float) alpha, (float) bias, SHADED, rgb, 0, id, 0, 0);
        vertex(x2, y2, z2, (float) l2, 0, 0, (float) alpha, (float) bias, SHADED, rgb, 0, id, 0, 0);
    }

    @Override
    public synchronized void textured(
            int id,
            double x0,
            double y0,
            double z0,
            double u0,
            double v0,
            double l0,
            double x1,
            double y1,
            double z1,
            double u1,
            double v1,
            double l1,
            double x2,
            double y2,
            double z2,
            double u2,
            double v2,
            double l2,
            int[] texels,
            int size,
            double alpha,
            int du,
            int dv,
            double bias) {
        int layer = textures.layerOf(texels, size);
        vertex(
                x0,
                y0,
                z0,
                (float) l0,
                (float) u0,
                (float) v0,
                (float) alpha,
                (float) bias,
                TEXTURED,
                0,
                layer,
                id,
                du,
                dv);
        vertex(
                x1,
                y1,
                z1,
                (float) l1,
                (float) u1,
                (float) v1,
                (float) alpha,
                (float) bias,
                TEXTURED,
                0,
                layer,
                id,
                du,
                dv);
        vertex(
                x2,
                y2,
                z2,
                (float) l2,
                (float) u2,
                (float) v2,
                (float) alpha,
                (float) bias,
                TEXTURED,
                0,
                layer,
                id,
                du,
                dv);
    }

    @Override
    public synchronized void hsl(
            int id,
            double x0,
            double y0,
            double z0,
            double lum0,
            double x1,
            double y1,
            double z1,
            double lum1,
            double x2,
            double y2,
            double z2,
            double lum2,
            int hueSat,
            int[] palette,
            double alpha,
            double bias) {
        vertex(
                x0,
                y0,
                z0,
                (float) lum0,
                0,
                0,
                (float) alpha,
                (float) bias,
                HSL,
                hueSat,
                0,
                id,
                0,
                0);
        vertex(
                x1,
                y1,
                z1,
                (float) lum1,
                0,
                0,
                (float) alpha,
                (float) bias,
                HSL,
                hueSat,
                0,
                id,
                0,
                0);
        vertex(
                x2,
                y2,
                z2,
                (float) lum2,
                0,
                0,
                (float) alpha,
                (float) bias,
                HSL,
                hueSat,
                0,
                id,
                0,
                0);
    }
}
