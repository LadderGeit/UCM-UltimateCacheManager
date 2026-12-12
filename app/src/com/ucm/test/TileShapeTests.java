package com.ucm.test;

import com.ucm.model.rl.TileShapeGen;

import java.util.ArrayList;
import java.util.List;

/**
 * The vendored tile shape generators, pinned to what the app shipped with.
 *
 * <p>java -cp out com.ucm.test.TileShapeTests
 *
 * <p>The generators were copied out of the client's MapImageDumper so the mask resolution could be
 * raised - the client's 4 makes a four-step staircase, which is invisible on a map thumbnail and
 * plainly toothed on a 3D surface. Copying 600 lines of procedural masks is exactly the kind of
 * move that introduces a silent transcription error, and a wrong mask still draws a perfectly
 * plausible riverbank on the wrong side of its tile.
 *
 * <p>So the copy is checked rather than trusted: regenerated at the client's own scale of 4 it has
 * to reproduce, bit for bit, the table this app rendered with before the generators arrived. Those
 * strings are the record of that table.
 */
public final class TileShapeTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    /** The shipped 4x4 masks, shape-major then rotation, 1 = overlay. */
    private static final String[] SHIPPED = {
        "1000110011101111", "1111111011001000", "1111011100110001", "0001001101111111",
        "1100110010001000", "1111001100000000", "0001000100110011", "0000000011001111",
        "0011001100010001", "0000000000111111", "1000100011001100", "1111110000000000",
        "0111011111111111", "1000111011111111", "1111111111101110", "1111111101110001",
        "1110111011111111", "1111111111101000", "1111111101110111", "0001011111111111",
        "1110111011101110", "1111111111110000", "0011001100110011", "0000000011111111",
        "0000000010001100", "1100100000000000", "0011000100000000", "0000000000010011",
        "1111111111110111", "0111111111111111", "1110111111111111", "1111111111111110",
    };

    public static void main(String[] args) {
        regeneratingAtTheClientsScaleMatchesTheShippedTable();
        everyScaleProducesAFullMask();
        aFinerScaleRefinesTheSameShape();
        refinementIsMonotonic();
        everyShapeLineMatchesTheGenerators();
        theTwoPiecesCoverTheTileExactly();

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) {
            System.out.println("  FAIL " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void regeneratingAtTheClientsScaleMatchesTheShippedTable() {
        byte[][][] masks = TileShapeGen.masks(4);
        int bad = 0;
        String first = null;
        for (int shape = 0; shape < 8; shape++) {
            for (int rotation = 0; rotation < 4; rotation++) {
                String want = SHIPPED[shape * 4 + rotation];
                byte[] got = masks[shape][rotation];
                if (got.length != want.length()) {
                    bad++;
                    continue;
                }
                for (int i = 0; i < got.length; i++) {
                    boolean a = got[i] != 0;
                    boolean b = want.charAt(i) == '1';
                    if (a != b) {
                        bad++;
                        if (first == null) {
                            first = "shape " + shape + " rot " + rotation + " cell " + i;
                        }
                    }
                }
            }
        }
        check(
                "regenerating at scale 4 reproduces the shipped table"
                        + (first == null ? "" : " - " + bad + " cells differ, first at " + first),
                bad == 0);
    }

    private static void everyScaleProducesAFullMask() {
        boolean ok = true;
        for (int scale : new int[] {2, 4, 8, 16}) {
            byte[][][] masks = TileShapeGen.masks(scale);
            if (masks.length != 8) {
                ok = false;
                continue;
            }
            for (byte[][] byRotation : masks) {
                for (byte[] mask : byRotation) {
                    if (mask == null || mask.length != scale * scale) {
                        ok = false;
                    }
                }
            }
        }
        check("scales 2, 4, 8 and 16 all produce complete masks", ok);
    }

    /**
     * A finer scale must sample the same boundary, not a different shape.
     *
     * <p>Checked by convergence rather than by comparing cells, since the whole point is that the
     * cells do not line up. Coverage settles as the sampling gets finer - a plain diagonal runs
     * 0.625, 0.563, 0.531, 0.516, 0.508 - which is what a fixed line being measured more accurately
     * looks like. A generator that changed shape with scale would wander instead.
     *
     * <p>It also shows why the client's 4 is worth leaving behind for this view: the coarse mask
     * does not merely look toothed, it systematically over-covers, pushing the overlay half a
     * sub-cell past where the boundary really is.
     */
    private static void aFinerScaleRefinesTheSameShape() {
        byte[][][] coarse = TileShapeGen.masks(64);
        byte[][][] fine = TileShapeGen.masks(128);
        double worst = 0;
        String where = null;
        for (int shape = 0; shape < 8; shape++) {
            for (int rotation = 0; rotation < 4; rotation++) {
                double a = coverage(coarse[shape][rotation]);
                double b = coverage(fine[shape][rotation]);
                if (Math.abs(a - b) > worst) {
                    worst = Math.abs(a - b);
                    where =
                            "shape " + shape + " rot " + rotation + " (" + round(a) + " vs "
                                    + round(b) + ")";
                }
            }
        }
        check(
                "coverage has converged by scale 64 (worst drift to 128 is "
                        + round(worst)
                        + " at "
                        + where
                        + ")",
                worst <= 0.02);
    }

    /** Every shape's coverage must move steadily, never jump about. */
    private static void refinementIsMonotonic() {
        int[] scales = {4, 8, 16, 32, 64, 128};
        boolean ok = true;
        String where = null;
        for (int shape = 0; shape < 8; shape++) {
            for (int rotation = 0; rotation < 4; rotation++) {
                double last = coverage(TileShapeGen.masks(scales[0])[shape][rotation]);
                double lastStep = 0;
                for (int i = 1; i < scales.length; i++) {
                    double now = coverage(TileShapeGen.masks(scales[i])[shape][rotation]);
                    double step = Math.abs(now - last);
                    if (i > 1 && step > lastStep + 1e-9) {
                        ok = false;
                        if (where == null) {
                            where =
                                    "shape "
                                            + shape
                                            + " rot "
                                            + rotation
                                            + " at scale "
                                            + scales[i];
                        }
                    }
                    lastStep = step;
                    last = now;
                }
            }
        }
        check(
                "each refinement moves less than the one before it"
                        + (where == null ? "" : " - widened at " + where),
                ok);
    }

    private static double coverage(byte[] mask) {
        int on = 0;
        for (byte b : mask) {
            if (b != 0) {
                on++;
            }
        }
        return on / (double) mask.length;
    }

    private static String round(double v) {
        return String.valueOf(Math.round(v * 1000) / 1000.0);
    }

    /**
     * The lines the surface is cut along have to be the shapes themselves.
     *
     * <p>The surface stopped sampling the masks and now clips each tile against a straight line,
     * because no mask resolution removes the teeth along a riverbank - a finer one only makes finer
     * teeth. The lines were recovered from the masks rather than transcribed from anywhere, so the
     * whole surface now rests on thirty-two triples that were fitted and then rounded off by hand.
     * A wrong one draws a perfectly plausible bank on the wrong side of its tile.
     *
     * <p>Checked against the generators at a resolution far above anything the app draws with,
     * ignoring only the single row of cells the line passes through, where a cell is genuinely half
     * one side and half the other.
     */
    private static void everyShapeLineMatchesTheGenerators() {
        int n = 257;
        byte[][][] masks = TileShapeGen.masks(n);
        int worst = 0;
        String where = "";
        int checked = 0;
        for (int shape = 1; shape <= 8; shape++) {
            for (int rot = 0; rot < 4; rot++) {
                int[] line = com.ucm.render.TileShapes.line(shape, rot);
                byte[] mask = masks[shape - 1][rot];
                if (line == null || mask == null) {
                    continue;
                }
                checked++;
                int bad = 0;
                for (int y = 0; y < n; y++) {
                    for (int x = 0; x < n; x++) {
                        double u = (x + 0.5) / n, v = (y + 0.5) / n;
                        double d = line[0] * u + line[1] * v - line[2];
                        if (Math.abs(d) < 2.5 / n) {
                            continue;
                        }
                        // The same two flips the surface reads a mask with.
                        if ((d >= 0) != (mask[(n - 1 - y) * n + x] != 0)) {
                            bad++;
                        }
                    }
                }
                if (bad > worst) {
                    worst = bad;
                    where = " - shape " + shape + " rotation " + rot;
                }
            }
        }
        check(
                "every shape line matches the generators ("
                        + checked
                        + " shapes, worst "
                        + worst
                        + " cells of "
                        + (n * n)
                        + where
                        + ")",
                checked == 32 && worst == 0);
    }

    /**
     * The two pieces have to be the tile, exactly.
     *
     * <p>Clipping produces the overlay side and the underlay side separately, and nothing checks
     * that they meet. Areas short of one leave a gap along the seam with the background showing
     * through; over one means they overlap and trade pixels the way two coplanar faces do.
     */
    private static void theTwoPiecesCoverTheTileExactly() {
        double worst = 0;
        String where = "";
        for (int shape = 1; shape <= 8; shape++) {
            for (int rot = 0; rot < 4; rot++) {
                int[] line = com.ucm.render.TileShapes.line(shape, rot);
                double sum =
                        area(com.ucm.render.TileShapes.clip(line, true))
                                + area(com.ucm.render.TileShapes.clip(line, false));
                double off = Math.abs(sum - 1);
                if (off > worst) {
                    worst = off;
                    where = " - shape " + shape + " rotation " + rot;
                }
            }
        }
        check(
                "the two pieces cover the tile exactly (worst "
                        + String.format("%.6f", worst)
                        + " off"
                        + where
                        + ")",
                worst < 1e-9);
    }

    /** Shoelace, on a polygon in tile coordinates. */
    private static double area(double[][] poly) {
        double a = 0;
        for (int i = 0; i < poly.length; i++) {
            double[] p = poly[i], q = poly[(i + 1) % poly.length];
            a += p[0] * q[1] - q[0] * p[1];
        }
        return Math.abs(a) / 2;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failures.add(name);
        }
    }
}
