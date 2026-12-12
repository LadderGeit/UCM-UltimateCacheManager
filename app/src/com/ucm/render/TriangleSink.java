package com.ucm.render;

/**
 * Where a capturing {@link Raster} sends triangles instead of filling pixels.
 *
 * <p>The 3D passes - ground, objects, npcs - already know how to turn a region into triangles: tile
 * shapes, textures, the client's palette shading, model lighting, all of it. Capturing what they
 * hand the raster, rather than rewriting them, is how the graphics card draws exactly what the
 * software renderer draws, from the one source of truth.
 *
 * <p>Coordinates arrive in the screen space of the camera the capture was made with - {@code x, y}
 * in pixels, {@code z} the raster's depth - and are mapped back to the world by whoever receives
 * them.
 *
 * <p>{@code bias} is depth to pull towards the camera, in units of {@link
 * Surface3D.Projector#depthPerPixel}: face priorities and the lift given to anything lying flat.
 * The software renderer bakes these into depth for the camera it is drawing with; a capture has to
 * carry them separately, because they are worth a different amount of depth at every angle and
 * zoom.
 */
public interface TriangleSink {

    /** One flat colour, {@code argb}. */
    void flat(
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
            int argb);

    /** An rgb colour scaled by a lightness interpolated across the corners. */
    void shaded(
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
            double bias);

    /** Sampled from {@code texels}, tinted by an interpolated lightness. */
    void textured(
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
            double bias);

    /** The client's shading: a palette entry by hue, saturation and lightness. */
    void hsl(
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
            double bias);
}
