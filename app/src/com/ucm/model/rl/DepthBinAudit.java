package com.ucm.model.rl;

import com.ucm.GameUnits;

/**
 * Counts faces the rasteriser would bin outside the range it actually draws.
 *
 * <p>{@code Model.draw} sorts faces into {@code facesByDistance[avgZ + radius]} and then walks bins
 * {@code diameter - 1} down to 0. The backing array is a fixed {@code [6000][512]}, so a face
 * binned past {@code diameter} is not an error - it lands somewhere the draw loop never looks and
 * is quietly missing from the picture.
 *
 * <p>That happens when {@code radius} and {@code diameter} were measured by {@code
 * calculateBoundsCylinder}, which assumes the model stands upright about its own origin. Tip it far
 * enough and its depth outgrows the range.
 *
 * <p>Lives beside {@link Model} because that class is package-private; it exists for the regression
 * test in {@code com.ucm.test.RasteriserTests}.
 */
public final class DepthBinAudit {

    private DepthBinAudit() {}

    /** The camera stands this many radii from the model, as the free-look view's does. */
    private static final int CAMERA_RADII = 2;

    private static final double BRIGHTNESS = 0.8;

    /** What {@code faceColors3} holds for a face the rasteriser skipped outright. */
    private static final int SKIPPED = -2;

    private static final double NEAR_ZERO = 1e-9;

    /** How far outside a triangle a point may sit and still count as inside it. */
    private static final double EDGE = 0.001;

    /** How much nearer a face has to be to count as in front: rounding is not a mistake. */
    private static final int NEARER_BY = 1;

    /** A small frame for counting, a larger one where faces must not crowd together. */
    private enum Frame {
        SMALL(64, 400),
        LARGE(256, 700);
        final int size, zoom;

        Frame(int size, int zoom) {
            this.size = size;
            this.zoom = zoom;
        }
    }

    /** Projects and draws [m] from [distance] away, turned by [yan] and tilted by [xan]. */
    private static void draw(Model m, int distance, int yan, int xan, Frame frame) {
        int lean = distance * Graphics3D.SINE[xan] >> GameUnits.TRIG_SHIFT;
        int back = distance * Graphics3D.COSINE[xan] >> GameUnits.TRIG_SHIFT;
        Graphics3D g = new Graphics3D(null);
        g.setRasterBuffer(new int[frame.size * frame.size], frame.size, frame.size);
        g.setRasterClipping();
        g.setOffset(frame.size / 2, frame.size / 2);
        g.Rasterizer3D_zoom = frame.zoom;
        g.setBrightness(BRIGHTNESS);
        m.projectAndDraw(g, 0, yan, 0, xan, 0, lean, back);
    }

    /**
     * Returned when more than 512 faces share one depth bin and the rasteriser throws. A different
     * failure from binning out of range: this one is loud.
     */
    public static final int OVERFLOW = -1;

    /**
     * How many faces would be lost drawing this model at the given angles.
     *
     * @param invariantBounds true for the rotation-invariant 3D bound the free-look view uses;
     *     false for the upright cylinder bound it used before
     */
    public static int lostFaces(ModelDefinition def, int yan, int xan, boolean invariantBounds) {
        Model m = geometryOnly(def);
        m.calculateBoundsCylinder();
        // Mirror what the free-look view does, so this measures the real thing:
        // both the camera distance and the depth bins come off a bound that does
        // not assume the model is upright.
        int radius =
                Math.max(
                        1,
                        invariantBounds
                                ? Math.max(m.radius, ModelRasteriser.magnitude3d(m))
                                : m.radius);
        int distance = radius * CAMERA_RADII;
        if (invariantBounds) {
            ModelRasteriser.useRotationInvariantBounds(m);
            // Mirror the free-look path exactly, or this measures a binning
            // nobody uses. The farthest-corner key pushes every bin index up by
            // the face's own depth extent, which is precisely the thing that
            // could push one past the end.
            m.sortByFarthestCorner = true;
        }

        try {
            draw(m, distance, yan, xan, Frame.SMALL);
        } catch (ArrayIndexOutOfBoundsException overflow) {
            // More than 512 faces landed in one depth bin. Separate failure from
            // the one this audit is for, and the caller needs to tell them apart.
            return OVERFLOW;
        }

        int lost = 0;
        for (int f = 0; f < m.indicesCount; f++) {
            if (m.faceColors3[f] == SKIPPED) {
                continue;
            }
            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            int bin =
                    (m.sortByFarthestCorner
                                    ? Math.max(
                                            m.modelViewportZs[a],
                                            Math.max(m.modelViewportZs[b], m.modelViewportZs[c]))
                                    : (m.modelViewportZs[a]
                                                    + m.modelViewportZs[b]
                                                    + m.modelViewportZs[c])
                                            / GameUnits.CORNERS)
                            + m.radius;
            if (bin < 0 || bin >= m.diameter) {
                lost++;
            }
        }
        return lost;
    }

    /**
     * How the faces of a model divide up at one angle: how many the rasteriser skips outright, how
     * many its winding test drops as back faces, and how many actually reach the screen.
     *
     * <p>Separates "the geometry is missing" from "the geometry is facing away", which look
     * identical in a render and have nothing to do with each other.
     *
     * @return {@code {total, skipped, backFacing, drawn}}
     */
    public static int[] faceCensus(ModelDefinition def, int yan, int xan) {
        Model m = geometryOnly(def);
        m.calculateBoundsCylinder();
        int radius = Math.max(1, Math.max(m.radius, ModelRasteriser.magnitude3d(m)));
        ModelRasteriser.useRotationInvariantBounds(m);

        int distance = radius * CAMERA_RADII;
        draw(m, distance, yan, xan, Frame.SMALL);

        int skipped = 0, backFacing = 0, drawn = 0;
        for (int f = 0; f < m.indicesCount; f++) {
            if (m.faceColors3[f] == SKIPPED) {
                skipped++;
                continue;
            }
            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            // The rasteriser's own winding test, verbatim.
            long area =
                    (long) (m.modelViewportXs[a] - m.modelViewportXs[b])
                                    * (m.modelViewportYs[c] - m.modelViewportYs[b])
                            - (long) (m.modelViewportXs[c] - m.modelViewportXs[b])
                                    * (m.modelViewportYs[a] - m.modelViewportYs[b]);
            if (area > 0) drawn++;
            else backFacing++;
        }
        return new int[] {m.indicesCount, skipped, backFacing, drawn};
    }

    /**
     * Counts faces drawn on top of a face that is actually in front of them.
     *
     * <p>The rasteriser has no depth buffer: it orders whole faces and paints them in turn, so
     * wherever two overlap on screen the one painted second wins outright. Order them wrongly and a
     * face at the back is painted over one at the front - on a single-coloured model that shows up
     * as a dark face sitting on a bright one, which reads as a hole.
     *
     * <p>Counted by taking each drawn face's centre, finding every other face covering that point,
     * and asking whether the one painted later was really the nearer of the two. Sampling the
     * centre rather than every pixel keeps this cheap; a face wrongly ordered over another's centre
     * is the visible case anyway.
     *
     * @param farthestCorner order by each face's farthest corner, as the free-look view does,
     *     rather than by its centre as the client does
     */
    public static int sortMistakes(ModelDefinition def, int yan, int xan, boolean farthestCorner) {
        Model m = geometryOnly(def);
        m.calculateBoundsCylinder();
        int radius = Math.max(1, Math.max(m.radius, ModelRasteriser.magnitude3d(m)));
        ModelRasteriser.useRotationInvariantBounds(m);

        int distance = radius * CAMERA_RADII;
        try {
            draw(m, distance, yan, xan, Frame.LARGE);
        } catch (ArrayIndexOutOfBoundsException overflow) {
            return OVERFLOW;
        }

        int[] xs = m.modelViewportYs, ys = m.modelViewportXs, zs = m.modelViewportZs;
        int n = m.indicesCount;
        int[] paintedAt = new int[n];
        boolean[] drawn = new boolean[n];
        for (int f = 0; f < n; f++) {
            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            long winding =
                    (long) (xs[a] - xs[b]) * (ys[c] - ys[b])
                            - (long) (xs[c] - xs[b]) * (ys[a] - ys[b]);
            drawn[f] = winding != 0;
            paintedAt[f] =
                    farthestCorner
                            ? Math.max(zs[a], Math.max(zs[b], zs[c]))
                            : (zs[a] + zs[b] + zs[c])
                                    / GameUnits.CORNERS; // larger = farther = painted first
        }

        int mistakes = 0;
        for (int i = 0; i < n; i++) {
            if (!drawn[i]) continue;
            int ai = m.indices1[i], bi = m.indices2[i], ci = m.indices3[i];
            double cx = (xs[ai] + xs[bi] + xs[ci]) / (double) GameUnits.CORNERS;
            double cy = (ys[ai] + ys[bi] + ys[ci]) / (double) GameUnits.CORNERS;
            double zi = (zs[ai] + zs[bi] + zs[ci]) / (double) GameUnits.CORNERS;

            for (int j = 0; j < n; j++) {
                if (i == j || !drawn[j]) continue;
                double[] where =
                        barycentric(xs, ys, m.indices1[j], m.indices2[j], m.indices3[j], cx, cy);
                if (where == null) continue;
                double zj =
                        where[0] * zs[m.indices1[j]]
                                + where[1] * zs[m.indices2[j]]
                                + where[2] * zs[m.indices3[j]];
                boolean paintedLater = paintedAt[j] < paintedAt[i];
                boolean actuallyNearer = zj < zi - NEARER_BY;
                if (paintedLater && !actuallyNearer) mistakes++;
            }
        }
        return mistakes;
    }

    /** Where a point sits inside a triangle, or null if it is outside. */
    private static double[] barycentric(
            int[] xs, int[] ys, int a, int b, int c, double px, double py) {
        double d =
                (ys[b] - ys[c]) * (double) (xs[a] - xs[c])
                        + (xs[c] - xs[b]) * (double) (ys[a] - ys[c]);
        if (Math.abs(d) < NEAR_ZERO) return null;
        double l1 = ((ys[b] - ys[c]) * (px - xs[c]) + (xs[c] - xs[b]) * (py - ys[c])) / d;
        double l2 = ((ys[c] - ys[a]) * (px - xs[c]) + (xs[a] - xs[c]) * (py - ys[c])) / d;
        double l3 = 1 - l1 - l2;
        return l1 >= -EDGE && l2 >= -EDGE && l3 >= -EDGE ? new double[] {l1, l2, l3} : null;
    }

    /**
     * Counts faces turned away from the camera that get painted over one turned toward it.
     *
     * <p>This is the failure that put holes in a plant pot. Drawing both sides in one pass leaves
     * the order to a single depth per face, and on a curved hollow wall the far side can sort in
     * front of the near side. A face pointing away is lit as such, so it lands as a black gash
     * across the wall in front of it.
     *
     * <p>Two passes - every back face, then every front face - make it impossible: whatever a front
     * face covers, it covers last. This counts what would happen either way so the guarantee can be
     * tested rather than assumed.
     *
     * @param twoPass order back faces before front ones, as the preview does, rather than mixing
     *     both into one depth sort
     */
    public static int backFacesOverFrontFaces(
            ModelDefinition def, int yan, int xan, boolean twoPass) {
        Model m = geometryOnly(def);
        m.calculateBoundsCylinder();
        int radius = Math.max(1, Math.max(m.radius, ModelRasteriser.magnitude3d(m)));
        ModelRasteriser.useRotationInvariantBounds(m);

        int distance = radius * CAMERA_RADII;
        try {
            draw(m, distance, yan, xan, Frame.LARGE);
        } catch (ArrayIndexOutOfBoundsException overflow) {
            return OVERFLOW;
        }

        int[] xs = m.modelViewportYs, ys = m.modelViewportXs, zs = m.modelViewportZs;
        int n = m.indicesCount;
        boolean[] facingAway = new boolean[n];
        boolean[] drawn = new boolean[n];
        int[] depth = new int[n];
        for (int f = 0; f < n; f++) {
            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            long winding =
                    (long) (xs[a] - xs[b]) * (ys[c] - ys[b])
                            - (long) (xs[c] - xs[b]) * (ys[a] - ys[b]);
            drawn[f] = winding != 0;
            facingAway[f] = winding < 0;
            depth[f] = Math.max(zs[a], Math.max(zs[b], zs[c]));
        }

        int showing = 0;
        for (int away = 0; away < n; away++) {
            if (!drawn[away] || !facingAway[away]) continue;
            int a = m.indices1[away], b = m.indices2[away], c = m.indices3[away];
            double cx = (xs[a] + xs[b] + xs[c]) / (double) GameUnits.CORNERS;
            double cy = (ys[a] + ys[b] + ys[c]) / (double) GameUnits.CORNERS;

            for (int toward = 0; toward < n; toward++) {
                if (!drawn[toward] || facingAway[toward]) continue;
                if (barycentric(
                                xs,
                                ys,
                                m.indices1[toward],
                                m.indices2[toward],
                                m.indices3[toward],
                                cx,
                                cy)
                        == null) {
                    continue;
                }
                // Which one lands last? In two passes the front face always
                // does; in one, whichever sorts nearer.
                boolean awayWins = twoPass ? false : depth[away] < depth[toward];
                if (awayWins) {
                    showing++;
                    break;
                }
            }
        }
        return showing;
    }

    /** A Model carrying only what the depth test needs - no lighting. */
    private static Model geometryOnly(ModelDefinition def) {
        Model m = new Model();
        m.verticesCount = def.vertexCount;
        m.verticesX = def.vertexX.clone();
        m.verticesY = def.vertexY.clone();
        m.verticesZ = def.vertexZ.clone();
        m.indicesCount = def.faceCount;
        m.indices1 = def.faceIndices1.clone();
        m.indices2 = def.faceIndices2.clone();
        m.indices3 = def.faceIndices3.clone();
        m.faceColors1 = new int[def.faceCount];
        m.faceColors2 = new int[def.faceCount];
        m.faceColors3 = new int[def.faceCount];
        return m;
    }
}
