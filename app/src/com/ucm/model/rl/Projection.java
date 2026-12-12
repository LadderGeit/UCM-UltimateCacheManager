package com.ucm.model.rl;

import com.ucm.GameUnits;

/**
 * The camera a render actually used, so other things can be drawn in the same space as the model.
 *
 * <p>Exists for the ground grid. A grid painted in screen space slides under the item as it turns,
 * which tells you nothing; a grid that is to look like it lies beneath the item has to go through
 * the identical transform its vertices did - the same rotations, the same offsets, the same lens,
 * the same centre. Reproducing that arithmetic in the panel would be a slow drift waiting to
 * happen, so {@link ModelRasteriser} hands the real numbers over instead.
 *
 * <p>The arithmetic below mirrors the vertex loop of {@link Model#projectAndDraw} line for line, in
 * floating point rather than fixed. The client's shifts are there to be fast on 2001 hardware, not
 * to be part of the result, and a grid drawn with antialiased strokes has sub-pixel positions
 * anyway.
 */
public final class Projection {

    /**
     * Nearest camera depth that still projects. The perspective divide is by this value, so
     * anything at or behind zero is not merely off-screen - it folds through the lens and lands
     * somewhere meaningless.
     */
    private static final int NEAR = 1;

    /** Halvings when looking for where a line crosses the near plane: far finer than a pixel. */
    private static final int CLIP_STEPS = 24;

    private final int yan, zan, xan;
    private final int xOffset, yOffset, zOffset;
    private final double zoom;
    private final double centreX, centreY;

    /**
     * The same {@code Model.renderScale} the geometry went through, so callers can keep working in
     * the model's own units and land on the same pixels.
     */
    private final int scale;

    Projection(
            int yan,
            int zan,
            int xan,
            int xOffset,
            int yOffset,
            int zOffset,
            double zoom,
            double centreX,
            double centreY,
            int scale) {
        this.yan = yan;
        this.zan = zan;
        this.xan = xan;
        this.xOffset = xOffset;
        this.yOffset = yOffset;
        this.zOffset = zOffset;
        this.zoom = zoom;
        this.centreX = centreX;
        this.centreY = centreY;
        this.scale = scale;
    }

    /**
     * A model-space point as screen coordinates plus camera depth.
     *
     * @return {@code {screenX, screenY, depth}}. Depth below {@link #NEAR} means the point is at or
     *     behind the lens and the first two numbers are meaningless - see {@link #clipToNear}.
     */
    public double[] project(double px, double py, double pz) {
        // Integer, and shifted rather than divided, exactly as the vertex loop
        // does it. Floating point looks like the safer choice and is not: the
        // client truncates at every one of these steps, three of them in a row,
        // and the difference compounds into a floor that sits a few pixels off
        // the item it is supposed to be under.
        int x = (int) Math.round(px * scale),
                y = (int) Math.round(py * scale),
                z = (int) Math.round(pz * scale);

        // Long throughout, unlike the client's own vertex loop.
        //
        // That loop only ever handles vertices, which renderScale keeps inside a
        // couple of thousand units. This one is handed arbitrary points - the
        // ground grid runs its lines thousands of units out - and renderScale
        // multiplies those too, so a coordinate past about 385 model units
        // makes x * 65536 wrap an int. The symptom is not subtle and does not
        // look like arithmetic: straight grid lines stop being straight and the
        // floor turns into a tangle as soon as the view zooms out far enough to
        // need a wide one.
        if (zan != 0) {
            long s = Graphics3D.SINE[zan], c = Graphics3D.COSINE[zan];
            long t = y * s + x * c >> GameUnits.TRIG_SHIFT;
            y = (int) (y * c - x * s >> GameUnits.TRIG_SHIFT);
            x = (int) t;
        }
        // yzRotation is always zero here: free look spends its two axes on yaw
        // and pitch, and the client's own roll is folded into zan above.
        if (yan != 0) {
            long s = Graphics3D.SINE[yan], c = Graphics3D.COSINE[yan];
            long t = z * s + x * c >> GameUnits.TRIG_SHIFT;
            z = (int) (z * c - x * s >> GameUnits.TRIG_SHIFT);
            x = (int) t;
        }

        x += xOffset;
        y += yOffset;
        z += zOffset;

        int sinX = Graphics3D.SINE[xan], cosX = Graphics3D.COSINE[xan];
        // Long, mirroring the vertex loop: the offsets carry the camera
        // distance, which renderScale has already multiplied up.
        int up = (int) (((long) y * cosX - (long) z * sinX) >> GameUnits.TRIG_SHIFT);
        int depth = (int) (((long) y * sinX + (long) z * cosX) >> GameUnits.TRIG_SHIFT);
        if (depth < NEAR) return new double[] {0, 0, depth};

        // Only the perspective divide stays in floating point. The client
        // truncates it into a pixel index because it is about to address an
        // array; a stroked line has no such excuse, and rounding grid lines to
        // whole pixels makes them crawl as the view turns.
        return new double[] {x * zoom / depth + centreX, up * zoom / depth + centreY, depth};
    }

    /** Whether a projected point came back usable. */
    public static boolean visible(double[] p) {
        return p[2] >= NEAR;
    }

    /**
     * Pulls the far end of a segment forward until it clears the lens.
     *
     * <p>A grid line running away under the camera crosses the near plane somewhere along its
     * length. Dropping the whole segment would punch holes in the floor at exactly the angles the
     * user is most likely to be looking from; walking the crossing point down instead keeps the
     * part that is genuinely in front.
     *
     * @param keep a point known to be in front, in model space
     * @param drop the offending end, in model space
     * @return the projected crossing point, or null if the two are too close to separate
     */
    public double[] clipToNear(double[] keep, double[] drop) {
        double lo = 0, hi = 1; // fraction along keep -> drop
        double[] best = null;
        for (int i = 0; i < CLIP_STEPS; i++) {
            double mid = (lo + hi) / 2;
            double[] p =
                    project(
                            keep[0] + (drop[0] - keep[0]) * mid,
                            keep[1] + (drop[1] - keep[1]) * mid,
                            keep[2] + (drop[2] - keep[2]) * mid);
            if (visible(p)) {
                best = p;
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return best;
    }
}
