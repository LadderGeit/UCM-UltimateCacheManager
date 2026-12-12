package com.ucm.render;

import com.ucm.item.RsHsl;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/**
 * A frame to draw triangles into: colour, depth, and what was hit.
 *
 * <p>Lifted out of {@code ItemRenderer}, which had it inline and private. Two reasons it had to
 * come out. The obvious one is that the surface view needs the same rasteriser and copying it would
 * leave two to fix. The measured one is that the old shape allocated a fresh {@code BufferedImage},
 * three {@code w*h} arrays and a full-frame {@code setRGB} <i>per model</i> - 8.09ms each at
 * 1200x800, which for a scene of 54 npcs is 437ms of pure bookkeeping against roughly 37ms of
 * actual triangles. A scene is many models in one frame, so the frame has to be the thing that is
 * passed around.
 *
 * <p>{@code idAt} is whatever the caller wants to identify later - a face index for a single model,
 * a tile or npc for a scene. Picking then costs one array read instead of a second pass.
 */
public final class Raster {

    /** Below this a triangle's area counts as zero: it is edge-on, and nothing is drawn. */
    private static final double NEAR_ZERO = 1e-9;

    public final int width;
    public final int height;

    /**
     * The rows this view is allowed to touch.
     *
     * <p>Whole frame by default. A band view shares the same pixel, depth and id arrays as the
     * frame it came from but writes only its own rows, which is what lets several threads rasterise
     * into one frame without a lock: no two of them can reach the same pixel, so the depth test
     * stays a plain read-then-write and needs no atomics.
     */
    private int clipY0;

    private int clipY1 = Integer.MAX_VALUE;

    /**
     * A view of this frame limited to rows {@code [y0, y1)}.
     *
     * <p>Shares the arrays deliberately - the point is that the workers fill one frame between
     * them. Nothing else about the raster is copied because nothing else is written.
     */
    public Raster band(int y0, int y1) {
        Raster view = new Raster(this, width, height);
        view.clipY0 = Math.max(0, y0);
        view.clipY1 = Math.min(height, y1);
        return view;
    }

    /** The first row this view may write, and one past the last. */
    public int bandStart() {
        return clipY0;
    }

    public int bandEnd() {
        return Math.min(height, clipY1);
    }

    public final int[] pixels;
    public final double[] depth;
    public final int[] idAt;

    public Raster(int width, int height) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        int n = this.width * this.height;
        this.pixels = new int[n];
        this.depth = new double[n];
        this.idAt = new int[n];
        this.sink = null;
    }

    // --- capturing ------------------------------------------------------------

    /**
     * Where triangles go instead of into pixels, or null for an ordinary frame.
     *
     * <p>A capturing frame has the size its caller asked for - the passes use it to decide what is
     * on screen - but no pixels at all: it may be tens of thousands wide, so that everything a
     * region holds lands inside it and nothing is culled, and it never needs to store one.
     */
    private final TriangleSink sink;

    /** Depth bias hints for a capture - see {@link TriangleSink}. Ignored otherwise. */
    private double objectLift;

    private double faceBias;

    /** A frame that hands every triangle to {@code sink} and draws nothing. */
    public static Raster capturing(int width, int height, TriangleSink sink) {
        return new Raster(width, height, sink);
    }

    private Raster(int width, int height, TriangleSink sink) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.pixels = new int[1];
        this.depth = new double[1];
        this.idAt = new int[1];
        this.sink = sink;
    }

    public boolean capturing() {
        return sink != null;
    }

    /** Lift for everything drawn until changed, in depth-per-pixel units. */
    public void liftHint(double pixels) {
        objectLift = pixels;
    }

    /** Priority separation for the next face, in depth-per-pixel units. */
    public void priorityHint(double pixels) {
        faceBias = pixels;
    }

    private double bias() {
        return objectLift + faceBias;
    }

    /**
     * Whether this view records a triangle whose top is at {@code topY}.
     *
     * <p>A banded pass hands a triangle to every band it crosses, which for a frame of pixels is
     * right - each fills its own rows - and for a capture would record it several times over.
     * Exactly one band owns each triangle: the one holding its top row.
     */
    private boolean owns(double topY) {
        int row = (int) Math.max(0, Math.min(height - 1, Math.floor(topY)));
        return row >= clipY0 && row < bandEnd();
    }

    /**
     * A second handle on one frame's arrays, for {@link #band}.
     *
     * <p>Private: sharing a frame's pixels is only ever right for a band view, where the clip
     * guarantees the two handles never write the same pixel.
     */
    private Raster(Raster share, int width, int height) {
        this.width = share.width;
        this.height = share.height;
        this.pixels = share.pixels;
        this.depth = share.depth;
        this.idAt = share.idAt;
        this.sink = share.sink;
        this.objectLift = share.objectLift;
    }

    /** Resets the frame. Depth starts at infinity so the first triangle wins. */
    public void clear(int background) {
        Arrays.fill(pixels, background);
        Arrays.fill(depth, Double.MAX_VALUE);
        Arrays.fill(idAt, -1);
    }

    /**
     * Edge-function rasteriser with per-pixel depth, so faces interleave correctly rather than
     * being sorted and hoped over.
     */
    public void triangle(
            int id,
            int x0,
            int y0,
            double z0,
            int x1,
            int y1,
            double z1,
            int x2,
            int y2,
            double z2,
            int argb) {
        if (sink != null) {
            if (owns(Math.min(y0, Math.min(y1, y2)))) {
                sink.flat(id, x0, y0, z0, x1, y1, z1, x2, y2, z2, argb);
            }
            return;
        }
        int minX = Math.max(0, Math.min(x0, Math.min(x1, x2)));
        int maxX = Math.min(width - 1, Math.max(x0, Math.max(x1, x2)));
        int minY = Math.max(clipY0, Math.min(y0, Math.min(y1, y2)));
        int maxY = Math.min(bandEnd() - 1, Math.max(y0, Math.max(y1, y2)));
        if (minX > maxX || minY > maxY) {
            return;
        }

        double area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        if (Math.abs(area) < NEAR_ZERO) {
            return;
        }

        // Stepped rather than recomputed. Expanding either weight, the terms
        // in cx*cy cancel and what is left is linear in both - so across a row
        // each one advances by a constant. Two divisions and six
        // multiplications per pixel become one addition each, over about a
        // million pixels a frame.
        double invArea = 1 / area;
        double w0dx = (y1 - y2) * invArea, w0dy = (x2 - x1) * invArea;
        double w1dx = (y2 - y0) * invArea, w1dy = (x0 - x2) * invArea;
        double w0Origin = (x1 * y2 - y1 * x2) * invArea;
        double w1Origin = (x2 * y0 - y2 * x0) * invArea;
        for (int y = minY; y <= maxY; y++) {
            double rowY = y + 0.5, rowX = minX + 0.5;
            double w0 = w0Origin + w0dx * rowX + w0dy * rowY;
            double w1 = w1Origin + w1dx * rowX + w1dy * rowY;
            for (int x = minX; x <= maxX; x++, w0 += w0dx, w1 += w1dx) {
                double w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) {
                    continue;
                }

                double d = w0 * z0 + w1 * z1 + w2 * z2;
                int idx = y * width + x;
                if (d >= depth[idx]) {
                    continue;
                }
                depth[idx] = d;
                pixels[idx] = argb;
                idAt[idx] = id;
            }
        }
    }

    /**
     * One colour, but lit per corner and interpolated across the face.
     *
     * <p>Vertices are continuous rather than rounded to whole pixels, and that matters for more
     * than sharpness. Two triangles sharing an edge only tile exactly if they agree about where
     * that edge is; rounding each one's corners independently moves the shared edge by up to half a
     * pixel each way and opens hairline gaps along it. The inside test below is inclusive, so a
     * pixel centre lying exactly on a shared edge is claimed by both neighbours rather than by
     * neither, and there is nothing left to leak through.
     *
     * <p>Flat shading gives every triangle a single brightness taken from its own normal. On a
     * model that reads as faceting and is arguably correct; on terrain it is wrong and obvious.
     * Ground is a heightfield sampled at every tile corner, so two triangles sharing an edge can
     * differ by one unit of height and still come out visibly different shades - which reads as the
     * tiles being deformed rather than as the lighting being blocky. Lighting the corners and
     * interpolating between them is what makes a hillside look like a hillside.
     */
    public void shadedTriangle(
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
            int rgb) {
        shadedTriangle(id, x0, y0, z0, l0, x1, y1, z1, l1, x2, y2, z2, l2, rgb, 1);
    }

    /**
     * The same, part transparent.
     *
     * <p>The cache gives a face an opacity, and ignoring it is not a subtle loss: a floor decal is
     * stored as near-black at about a third opaque, so drawn solid it is a black stain rather than
     * a hint of wear on the stone. Depth is still written - these are flat things lying on other
     * things, and letting what is behind them win the pixel afterwards would be worse than the
     * blend being order-dependent.
     */
    public void shadedTriangle(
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
            double alpha) {
        if (sink != null) {
            if (owns(Math.min(y0, Math.min(y1, y2)))) {
                sink.shaded(id, x0, y0, z0, l0, x1, y1, z1, l1, x2, y2, z2, l2, rgb, alpha, bias());
            }
            return;
        }
        int minX = (int) Math.max(0, Math.floor(Math.min(x0, Math.min(x1, x2))));
        int maxX = (int) Math.min(width - 1, Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = (int) Math.max(clipY0, Math.floor(Math.min(y0, Math.min(y1, y2))));
        int maxY = (int) Math.min(bandEnd() - 1, Math.ceil(Math.max(y0, Math.max(y1, y2))));
        if (minX > maxX || minY > maxY) {
            return;
        }
        double area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        if (Math.abs(area) < NEAR_ZERO) {
            return;
        }
        // Stepped rather than recomputed. Expanding either weight, the terms
        // in cx*cy cancel and what is left is linear in both - so across a row
        // each one advances by a constant. Two divisions and six
        // multiplications per pixel become one addition each, over about a
        // million pixels a frame.
        double invArea = 1 / area;
        double w0dx = (y1 - y2) * invArea, w0dy = (x2 - x1) * invArea;
        double w1dx = (y2 - y0) * invArea, w1dy = (x0 - x2) * invArea;
        double w0Origin = (x1 * y2 - y1 * x2) * invArea;
        double w1Origin = (x2 * y0 - y2 * x0) * invArea;
        for (int y = minY; y <= maxY; y++) {
            double rowY = y + 0.5, rowX = minX + 0.5;
            double w0 = w0Origin + w0dx * rowX + w0dy * rowY;
            double w1 = w1Origin + w1dx * rowX + w1dy * rowY;
            for (int x = minX; x <= maxX; x++, w0 += w0dx, w1 += w1dx) {
                double w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) {
                    continue;
                }
                double d = w0 * z0 + w1 * z1 + w2 * z2;
                int idx = y * width + x;
                if (d >= depth[idx]) {
                    continue;
                }
                depth[idx] = d;
                int lit = scale(rgb, w0 * l0 + w1 * l1 + w2 * l2);
                pixels[idx] = Rgb.OPAQUE | (alpha >= 1 ? lit : blend(pixels[idx], lit, alpha));
                idAt[idx] = id;
            }
        }
    }

    /**
     * The same triangle, sampled from a texture instead of one flat colour.
     *
     * <p>The uv interpolation here is affine, with no perspective divide, and that is exact rather
     * than an approximation: the surface view projects orthographically, so screen position is an
     * affine function of world position and the usual perspective correction has nothing to
     * correct. If the projection ever becomes perspective this has to become uv/z, and the symptom
     * of forgetting is textures that swim and shear on tiles seen at a steep angle.
     *
     * @param texels {@code size * size} pixels, row-major, no alpha
     * @param tint multiplied into every sample, for the ground's own shading
     */
    public void texturedTriangle(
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
            int size) {
        texturedTriangle(
                id, x0, y0, z0, u0, v0, l0, x1, y1, z1, u1, v1, l1, x2, y2, z2, u2, v2, l2, texels,
                size, 1);
    }

    /** The same, part transparent - see {@link #shadedTriangle}. */
    public void texturedTriangle(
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
            double alpha) {
        texturedTriangle(
                id, x0, y0, z0, u0, v0, l0, x1, y1, z1, u1, v1, l1, x2, y2, z2, u2, v2, l2, texels,
                size, alpha, 0, 0);
    }

    /**
     * The same, sampled at an offset, for a texture that scrolls.
     *
     * <p>An animated texture is the sheet moving under the face rather than the face moving, so the
     * offset goes on the texel coordinate and nothing about the geometry changes. Both offsets are
     * in texels and wrap with the coordinate they are added to - see {@code GroundTextures.offset}.
     */
    public void texturedTriangle(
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
            int dv) {
        if (sink != null) {
            if (owns(Math.min(y0, Math.min(y1, y2)))) {
                sink.textured(
                        id, x0, y0, z0, u0, v0, l0, x1, y1, z1, u1, v1, l1, x2, y2, z2, u2, v2, l2,
                        texels, size, alpha, du, dv, bias());
            }
            return;
        }
        int minX = (int) Math.max(0, Math.floor(Math.min(x0, Math.min(x1, x2))));
        int maxX = (int) Math.min(width - 1, Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = (int) Math.max(clipY0, Math.floor(Math.min(y0, Math.min(y1, y2))));
        int maxY = (int) Math.min(bandEnd() - 1, Math.ceil(Math.max(y0, Math.max(y1, y2))));
        if (minX > maxX || minY > maxY) {
            return;
        }
        double area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        if (Math.abs(area) < NEAR_ZERO) {
            return;
        }

        // Stepped rather than recomputed. Expanding either weight, the terms
        // in cx*cy cancel and what is left is linear in both - so across a row
        // each one advances by a constant. Two divisions and six
        // multiplications per pixel become one addition each, over about a
        // million pixels a frame.
        double invArea = 1 / area;
        double w0dx = (y1 - y2) * invArea, w0dy = (x2 - x1) * invArea;
        double w1dx = (y2 - y0) * invArea, w1dy = (x0 - x2) * invArea;
        double w0Origin = (x1 * y2 - y1 * x2) * invArea;
        double w1Origin = (x2 * y0 - y2 * x0) * invArea;
        for (int y = minY; y <= maxY; y++) {
            double rowY = y + 0.5, rowX = minX + 0.5;
            double w0 = w0Origin + w0dx * rowX + w0dy * rowY;
            double w1 = w1Origin + w1dx * rowX + w1dy * rowY;
            for (int x = minX; x <= maxX; x++, w0 += w0dx, w1 += w1dx) {
                double w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) {
                    continue;
                }
                double d = w0 * z0 + w1 * z1 + w2 * z2;
                int idx = y * width + x;
                if (d >= depth[idx]) {
                    continue;
                }

                double u = w0 * u0 + w1 * u1 + w2 * u2;
                double v = w0 * v0 + w1 * v1 + w2 * v2;
                double tint = w0 * l0 + w1 * l1 + w2 * l2;
                // Wrapped, not clamped: ground textures tile, and a clamp smears
                // the edge row of the sheet across everything past the seam.
                int tx = (((int) (u * size) + du) % size + size) % size;
                int ty = (((int) (v * size) + dv) % size + size) % size;
                int texel = texels[ty * size + tx];
                // Zero is the sheet's transparent colour, not black.
                //
                // A texture is a sprite drawn over palette entry zero, and the
                // client's textured scanline skips that texel outright - every
                // branch in Graphics3D reads `if ((var3 = var1[...]) != 0)`.
                // Painting it instead is not a slight darkening: the leaf sheets
                // are 23% and 22% zero, because a leaf is a shape cut out of an
                // empty background, so drawing the background opaque puts a black
                // fringe around every tree in the scene.
                //
                // Skipped whole - no pixel, no depth, no id - so what is behind
                // shows through and stays clickable.
                if ((texel & Rgb.MASK) == 0) {
                    continue;
                }

                depth[idx] = d;
                int lit = scale(texel, tint);
                pixels[idx] = Rgb.OPAQUE | (alpha >= 1 ? lit : blend(pixels[idx], lit, alpha));
                idAt[idx] = id;
            }
        }
    }

    /** Multiplies a colour by a shading factor. */
    private static int scale(int rgb, double f) {
        return Rgb.of(
                channel(Rgb.red(rgb) * f), channel(Rgb.green(rgb) * f), channel(Rgb.blue(rgb) * f));
    }

    /** How much a face is lit, without applying it to a colour. */
    public static double lightness(double[] normal, double[] light, double ambient) {
        double lambert =
                Math.max(0, normal[0] * light[0] + normal[1] * light[1] + normal[2] * light[2]);
        return ambient + (1 - ambient) * lambert;
    }

    /**
     * A line drawn onto the surface, depth-tested like everything else.
     *
     * <p>Depth-tested rather than painted over the finished image, so a grid line behind a hill is
     * hidden by the hill. Drawn flat over the top it reads as a wireframe floating in front of the
     * scene, which is worse than no grid at all on anything but level ground.
     *
     * @param bias pulls the line towards the camera, so it sits on the surface it traces instead of
     *     fighting it for the same pixels
     * @param alpha 0..1, blended into what is already there - a tile grid has to be visible without
     *     becoming the thing you look at
     */
    public void line(
            double x0,
            double y0,
            double z0,
            double x1,
            double y1,
            double z1,
            int rgb,
            double bias,
            double alpha) {
        if (sink != null) {
            return; // a capture takes geometry; the grid is drawn by whoever renders it
        }
        double dx = x1 - x0, dy = y1 - y0;
        int steps = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)));
        if (steps <= 0) {
            return;
        }
        // One sample per pixel of the longer axis: fewer leaves gaps, more just
        // writes the same pixel twice.
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.round(x0 + dx * t);
            int y = (int) Math.round(y0 + dy * t);
            if (x < 0 || y < 0 || x >= width || y >= height) {
                continue;
            }
            double d = (z0 + (z1 - z0) * t) - bias;
            int idx = y * width + x;
            if (d >= depth[idx]) {
                continue;
            }
            pixels[idx] = Rgb.OPAQUE | blend(pixels[idx], rgb, alpha);
            // Deliberately not touching depth or idAt: a grid line is paint on
            // the surface, not a thing standing on it, and a click that lands on
            // one should still pick the tile underneath.
        }
    }

    /** Mixes a colour into one already in the frame. */
    private static int blend(int under, int over, double alpha) {
        double a = Math.max(0, Math.min(1, alpha));
        int r = channel(Rgb.red(under) * (1 - a) + Rgb.red(over) * a);
        int g = channel(Rgb.green(under) * (1 - a) + Rgb.green(over) * a);
        int b = channel(Rgb.blue(under) * (1 - a) + Rgb.blue(over) * a);
        return Rgb.of(r, g, b);
    }

    /**
     * Outlines everything drawn with one id, by finding its edge in the frame.
     *
     * <p>The id buffer already knows exactly which pixels belong to a thing, so the silhouette is
     * free and exact - no bounding box that swells around a raised arm, and no second projection of
     * the geometry. A pixel is on the edge when one of its four neighbours belongs to something
     * else.
     */
    public void outline(int id, int rgb) {
        if (id < 0 || sink != null) {
            return;
        }
        int[] edge = new int[width * height];
        int found = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = y * width + x;
                if (idAt[i] != id) {
                    continue;
                }
                boolean border =
                        x == 0
                                || y == 0
                                || x == width - 1
                                || y == height - 1
                                || idAt[i - 1] != id
                                || idAt[i + 1] != id
                                || idAt[i - width] != id
                                || idAt[i + width] != id;
                if (border) {
                    edge[found++] = i;
                }
            }
        }
        // Collected first, then written: marking as it goes would grow the
        // outline inward, one ring per row, because the pixels it just wrote
        // are no longer the id it is looking for.
        for (int i = 0; i < found; i++) {
            pixels[edge[i]] = Rgb.OPAQUE | rgb;
        }
    }

    /**
     * The client's own shading: interpolate lightness, look the colour up.
     *
     * <p>This is the difference between looking like the game and looking like a diagram of it, and
     * it is not a matter of degree.
     *
     * <p>A face colour in the cache is <b>HSL</b>, and the client shades by moving the
     * <i>lightness</i> and reading the result out of a palette whose entries were built with a
     * gamma curve. Converting to RGB first and then multiplying, which is the obvious thing and
     * what this did, is wrong twice over: the textbook HSL conversion misses the curve, so every
     * colour comes out duller than the game's, and multiplying rgb drives a turned-away face to
     * black instead of to a darker shade of its own hue - which is why the trees had black edges.
     *
     * <p>Hue and saturation are constant across a face, so only lightness is carried per vertex.
     * The client interpolates the packed value whole and lets hue bleed at the seams; keeping them
     * apart costs nothing and avoids that.
     *
     * @param hueSat the face's hue and saturation bits, already masked
     * @param lum0..2 lightness at each corner, 0..127 after lighting
     */
    public void hslTriangle(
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
            double alpha) {
        if (sink != null) {
            if (owns(Math.min(y0, Math.min(y1, y2)))) {
                sink.hsl(
                        id, x0, y0, z0, lum0, x1, y1, z1, lum1, x2, y2, z2, lum2, hueSat, palette,
                        alpha, bias());
            }
            return;
        }
        int minX = (int) Math.max(0, Math.floor(Math.min(x0, Math.min(x1, x2))));
        int maxX = (int) Math.min(width - 1, Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = (int) Math.max(clipY0, Math.floor(Math.min(y0, Math.min(y1, y2))));
        int maxY = (int) Math.min(bandEnd() - 1, Math.ceil(Math.max(y0, Math.max(y1, y2))));
        if (minX > maxX || minY > maxY) {
            return;
        }
        double area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
        if (Math.abs(area) < NEAR_ZERO) {
            return;
        }
        // Stepped rather than recomputed. Expanding either weight, the terms
        // in cx*cy cancel and what is left is linear in both - so across a row
        // each one advances by a constant. Two divisions and six
        // multiplications per pixel become one addition each, over about a
        // million pixels a frame.
        double invArea = 1 / area;
        double w0dx = (y1 - y2) * invArea, w0dy = (x2 - x1) * invArea;
        double w1dx = (y2 - y0) * invArea, w1dy = (x0 - x2) * invArea;
        double w0Origin = (x1 * y2 - y1 * x2) * invArea;
        double w1Origin = (x2 * y0 - y2 * x0) * invArea;
        for (int y = minY; y <= maxY; y++) {
            double rowY = y + 0.5, rowX = minX + 0.5;
            double w0 = w0Origin + w0dx * rowX + w0dy * rowY;
            double w1 = w1Origin + w1dx * rowX + w1dy * rowY;
            for (int x = minX; x <= maxX; x++, w0 += w0dx, w1 += w1dx) {
                double w2 = 1 - w0 - w1;
                if (w0 < 0 || w1 < 0 || w2 < 0) {
                    continue;
                }
                double d = w0 * z0 + w1 * z1 + w2 * z2;
                int idx = y * width + x;
                if (d >= depth[idx]) {
                    continue;
                }
                int lum = (int) (w0 * lum0 + w1 * lum1 + w2 * lum2);
                if (lum < 0) {
                    lum = 0;
                } else if (lum > RsHsl.LIGHTNESS_MAX) {
                    lum = RsHsl.LIGHTNESS_MAX;
                }
                int rgb = palette[(hueSat | lum) & RsHsl.MASK];
                depth[idx] = d;
                pixels[idx] = Rgb.OPAQUE | (alpha >= 1 ? rgb : blend(pixels[idx], rgb, alpha));
                idAt[idx] = id;
            }
        }
    }

    /** What the frame ended up looking like. */
    public BufferedImage image() {
        if (view == null) {
            // Wrapped around the pixels rather than copied out of them.
            //
            // setRGB walks a million pixels through the colour model every time
            // it is called, and allocates the four megabytes it walks them into,
            // for an image that is thrown away as soon as it is blitted. Backing
            // the image with this array directly makes the rasteriser write
            // straight into what gets drawn, and there is nothing left to copy.
            //
            // The image therefore aliases the frame: it shows whatever the
            // raster last drew, which is what a caller wants when it draws it
            // immediately, and not what one wants if it is kept.
            java.awt.image.DataBufferInt buffer =
                    new java.awt.image.DataBufferInt(pixels, pixels.length);
            java.awt.image.DirectColorModel model =
                    (java.awt.image.DirectColorModel) java.awt.image.ColorModel.getRGBdefault();
            java.awt.image.WritableRaster raster =
                    java.awt.image.Raster.createPackedRaster(
                            buffer, width, height, width, model.getMasks(), null);
            view = new BufferedImage(model, raster, false, null);
        }
        return view;
    }

    /** The image wrapped around {@link #pixels}, made once - see {@link #image}. */
    private BufferedImage view;

    /** What was drawn at a pixel, or -1. */
    public int at(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            return -1;
        }
        return idAt[y * width + x];
    }

    /** Flat shading against a fixed light, shared so surfaces and models agree. */
    public static int shade(int rgb, double[] normal, double[] light, double ambient) {
        return scale(rgb, lightness(normal, light, ambient));
    }

    private static int channel(double v) {
        return (int) Math.max(0, Math.min(Rgb.CHANNEL_MAX, Math.round(v)));
    }
}
