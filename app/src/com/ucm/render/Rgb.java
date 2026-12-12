package com.ucm.render;

/** A 0xRRGGBB colour's channels, named once for every file that takes one apart. */
public final class Rgb {
    /** The colour bits of an int, without alpha. */
    public static final int MASK = 0xFFFFFF;

    /** The alpha bits of a fully opaque ARGB pixel. */
    public static final int OPAQUE = 0xFF000000;

    /** The most a channel holds. */
    public static final int CHANNEL_MAX = 0xFF;

    /** Bytes in one RGBA pixel. */
    public static final int RGBA_BYTES = 4;

    /** Red, green and blue. */
    public static final int CHANNELS = 3;

    private static final int ALPHA_SHIFT = 24, RED_SHIFT = 16, GREEN_SHIFT = 8;

    private Rgb() {}

    /** A colour with this alpha, from an opaque colour's channels. */
    public static int withAlpha(int rgb, int alpha) {
        return alpha << ALPHA_SHIFT | rgb & MASK;
    }

    public static int alpha(int argb) {
        return argb >>> ALPHA_SHIFT;
    }

    public static int red(int rgb) {
        return rgb >> RED_SHIFT & CHANNEL_MAX;
    }

    public static int green(int rgb) {
        return rgb >> GREEN_SHIFT & CHANNEL_MAX;
    }

    public static int blue(int rgb) {
        return rgb & CHANNEL_MAX;
    }

    public static int of(int red, int green, int blue) {
        return red << RED_SHIFT | green << GREEN_SHIFT | blue;
    }
}
