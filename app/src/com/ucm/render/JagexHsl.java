package com.ucm.render;

import com.ucm.item.RsHsl;

/**
 * The colour space the game blends terrain in.
 *
 * <p>Underlays are stored as plain RGB, but the client does not average them as RGB. It converts
 * each to hue/saturation/lightness, averages those over a neighbourhood, and converts back. The
 * difference is not subtle: averaging RGB pulls blends toward grey, because two saturated colours
 * of opposing hue meet in the middle of the cube rather than around its edge.
 *
 * <p>Transcribed from the cache library's {@code UnderlayDefinition.calculateHsl} and {@code
 * JagexColor}, not reconstructed. An earlier attempt at this used the packed 6/3/7 short instead of
 * the 8/8/8 "full" form and rendered the whole region in teals - the two pack the same three fields
 * at different scales, so mixing them up is silent and total.
 */
public final class JagexHsl {

    /** The "full" form's scale: each field is 0 to 255, a fraction of this. */
    private static final double FULL = 256.0;

    private static final int FULL_MAX = 0xFF;

    /** Scale of the hue weight an underlay carries, as the client computes it. */
    private static final double WEIGHT_SCALE = 512.0;

    /** The packed form's levels per field: 64 hues, 8 saturations, 128 lightnesses. */
    private static final int HUE_LEVELS = RsHsl.HUE_MAX + 1,
            SATURATION_LEVELS = RsHsl.SATURATION_MAX + 1,
            LIGHTNESS_LEVELS = RsHsl.LIGHTNESS_MAX + 1;

    private JagexHsl() {}

    /**
     * An rgb colour as the client's hue (a fraction of the circle, not yet wrapped), saturation and
     * lightness, all 0 to 1. Every conversion here starts from this, as the client's three copies
     * of it do.
     */
    private record Hsl(double hue, double saturation, double lightness) {}

    private static Hsl hsl(int rgb) {
        double red = Rgb.red(rgb) / FULL;
        double green = Rgb.green(rgb) / FULL;
        double blue = Rgb.blue(rgb) / FULL;

        double min = Math.min(red, Math.min(green, blue));
        double max = Math.max(red, Math.max(green, blue));

        double hue = 0.0;
        double saturation = 0.0;
        double lightness = (max + min) / 2.0;

        // The textbook conversion: the hue in sixths of the circle.
        if (min != max) {
            saturation =
                    lightness < 0.5 ? (max - min) / (min + max) : (max - min) / (2.0 - max - min);
            if (red == max) {
                hue = (green - blue) / (max - min);
            } else if (green == max) {
                hue = 2.0 + (blue - red) / (max - min);
            } else {
                hue = 4.0 + (red - green) / (max - min);
            }
        }
        return new Hsl(hue / 6.0, saturation, lightness);
    }

    /** Hue, saturation, lightness and hue multiplier for one packed RGB. */
    public static int[] fromRgb(int rgb) {
        Hsl c = hsl(rgb);
        int sat = clamp((int) (c.saturation() * FULL));
        int light = clamp((int) (c.lightness() * FULL));

        // Weights the hue by how much colour the tile actually carries, so a
        // near-grey tile barely drags the hue of a saturated neighbour.
        int multiplier =
                c.lightness() > 0.5
                        ? (int) (c.saturation() * (1.0 - c.lightness()) * WEIGHT_SCALE)
                        : (int) (c.saturation() * c.lightness() * WEIGHT_SCALE);
        if (multiplier < 1) {
            multiplier = 1;
        }
        return new int[] {(int) (multiplier * c.hue()), sat, light, multiplier};
    }

    /**
     * Packed 6/3/7 hue, saturation and lightness, which is what the client's colour palette is
     * indexed by.
     *
     * <p>Distinct from {@link #fromRgb}, which answers in 8/8/8 and weights the hue for blending
     * neighbours. This one is for drawing: ground colours are stored as rgb in the cache, and the
     * client turns them into hsl before it shades them, because shading means moving the lightness.
     */
    public static int pack637(int rgb) {
        Hsl c = hsl(rgb);
        double hue = c.hue() < 0 ? c.hue() + 1 : c.hue();
        int h = Math.min(RsHsl.HUE_MAX, (int) (hue * HUE_LEVELS));
        int sat = Math.min(RsHsl.SATURATION_MAX, (int) (c.saturation() * SATURATION_LEVELS));
        int lum = Math.min(RsHsl.LIGHTNESS_MAX, (int) (c.lightness() * LIGHTNESS_LEVELS));
        return RsHsl.pack(h, sat, lum);
    }

    /**
     * Hue, saturation and lightness the way an <em>overlay</em> stores them.
     *
     * <p>Distinct from {@link #fromRgb} in one field that matters: the hue is plain, {@code (int)
     * (256 * hue)}, with no multiplier. Underlays weight their hue so a neighbourhood can be
     * averaged by how much colour each tile carries; an overlay is never blended with anything, so
     * it has no use for the weight and does not compute one.
     *
     * <p>Recovering the plain hue from {@code fromRgb} instead - dividing the weight back out - is
     * not the same number. Both truncate, so the round trip loses up to a unit, which is exactly
     * the one-unit disagreement every tile of 19_40 used to carry.
     */
    public static int[] overlayHsl(int rgb) {
        Hsl c = hsl(rgb);
        return new int[] {
            (int) (FULL * c.hue()),
            clamp((int) (c.saturation() * FULL)),
            clamp((int) (c.lightness() * FULL))
        };
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : Math.min(value, FULL_MAX);
    }

    /** Back to RGB, through the 8/8/8 packing the blend works in. */
    public static int toRgb(int hue, int saturation, int lightness) {
        double h = (hue & FULL_MAX) / FULL;
        double s = (saturation & FULL_MAX) / FULL;
        double l = (lightness & FULL_MAX) / FULL;

        // The textbook conversion back, by sixth of the hue circle.
        double chroma = (1.0 - Math.abs(2.0 * l - 1.0)) * s;
        double x = chroma * (1 - Math.abs((h * 6.0) % 2.0 - 1.0));
        double base = l - chroma / 2;

        double r = base;
        double g = base;
        double b = base;
        switch ((int) (h * 6.0)) {
            case 0 -> {
                r += chroma;
                g += x;
            }
            case 1 -> {
                g += chroma;
                r += x;
            }
            case 2 -> {
                g += chroma;
                b += x;
            }
            case 3 -> {
                b += chroma;
                g += x;
            }
            case 4 -> {
                b += chroma;
                r += x;
            }
            default -> {
                r += chroma;
                b += x;
            }
        }

        // Masked, not clamped: 256 wraps to 0 here exactly as it does in the
        // reference, and clamping instead would quietly disagree with the game
        // on the brightest tiles.
        return Rgb.of(
                (int) (r * FULL) & FULL_MAX,
                (int) (g * FULL) & FULL_MAX,
                (int) (b * FULL) & FULL_MAX);
    }
}
