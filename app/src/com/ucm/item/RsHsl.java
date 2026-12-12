package com.ucm.item;

import com.ucm.render.Rgb;

/**
 * RuneScape's packed HSL colour encoding - the values {@code replace_color} holds in the item
 * TOMLs.
 *
 * <p>A colour is one 16-bit word: hue in bits 10-15, saturation in 7-9, lightness in 0-6. That is
 * why hand-editing a recolour is so unpleasant - {@code 22410} and {@code 22416} look unrelated but
 * are the same hue and saturation with the lightness nudged from 10 to 16.
 */
public final class RsHsl {

    /** Bits in each field, from the top: hue, saturation, lightness. */
    public static final int HUE_BITS = 6, SATURATION_BITS = 3, LIGHTNESS_BITS = 7;

    private static final int SATURATION_SHIFT = LIGHTNESS_BITS;
    private static final int HUE_SHIFT = SATURATION_SHIFT + SATURATION_BITS;

    /** The largest value each field holds. */
    public static final int HUE_MAX = (1 << HUE_BITS) - 1,
            SATURATION_MAX = (1 << SATURATION_BITS) - 1,
            LIGHTNESS_MAX = (1 << LIGHTNESS_BITS) - 1;

    /** All three fields: a packed colour is one 16-bit word. */
    public static final int MASK = (1 << HUE_SHIFT + HUE_BITS) - 1;

    /**
     * The lightness, and everything but it. Shading a face keeps its hue and saturation and moves
     * only its lightness.
     */
    public static final int LIGHTNESS_MASK = LIGHTNESS_MAX;

    public static final int HUE_SATURATION_MASK = MASK & ~LIGHTNESS_MASK;

    private RsHsl() {}

    public static int hue(int hsl) {
        return (hsl >> HUE_SHIFT) & HUE_MAX;
    }

    public static int saturation(int hsl) {
        return (hsl >> SATURATION_SHIFT) & SATURATION_MAX;
    }

    public static int lightness(int hsl) {
        return hsl & LIGHTNESS_MAX;
    }

    public static int pack(int hue, int saturation, int lightness) {
        return ((hue & HUE_MAX) << HUE_SHIFT)
                | ((saturation & SATURATION_MAX) << SATURATION_SHIFT)
                | (lightness & LIGHTNESS_MAX);
    }

    /** Packed HSL to 24-bit RGB, for swatches and for tinting rendered faces. */
    public static int toRgb(int hsl) {
        double h = hue(hsl) / (double) HUE_MAX;
        double s = saturation(hsl) / (double) SATURATION_MAX;
        double l = lightness(hsl) / (double) LIGHTNESS_MAX;

        // The textbook HSL to RGB conversion: thirds and sixths of the hue circle.

        double q = l < 0.5 ? l * (1 + s) : l + s - l * s;
        double p = 2 * l - q;
        int r = channel(p, q, h + 1.0 / 3);
        int g = channel(p, q, h);
        int b = channel(p, q, h - 1.0 / 3);
        return Rgb.of(r, g, b);
    }

    /** Nearest packed HSL for a given RGB, so a colour picker can round-trip. */
    public static int fromRgb(int rgb) {
        double r = Rgb.red(rgb) / (double) Rgb.CHANNEL_MAX;
        double g = Rgb.green(rgb) / (double) Rgb.CHANNEL_MAX;
        double b = Rgb.blue(rgb) / (double) Rgb.CHANNEL_MAX;

        // The textbook RGB to HSL conversion: the hue is in sixths of the circle.

        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        double l = (max + min) / 2;
        double h = 0, s = 0;

        if (max != min) {
            double d = max - min;
            s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
            if (max == r) h = (g - b) / d + (g < b ? 6 : 0);
            else if (max == g) h = (b - r) / d + 2;
            else h = (r - g) / d + 4;
            h /= 6;
        }
        return pack(
                (int) Math.round(h * HUE_MAX),
                (int) Math.round(s * SATURATION_MAX),
                (int) Math.round(l * LIGHTNESS_MAX));
    }

    private static int channel(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        double v;
        if (t < 1.0 / 6) v = p + (q - p) * 6 * t;
        else if (t < 1.0 / 2) v = q;
        else if (t < 2.0 / 3) v = p + (q - p) * (2.0 / 3 - t) * 6;
        else v = p;
        return (int) Math.max(0, Math.min(Rgb.CHANNEL_MAX, Math.round(v * Rgb.CHANNEL_MAX)));
    }
}
