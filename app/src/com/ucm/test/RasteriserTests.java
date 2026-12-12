package com.ucm.test;

import com.ucm.item.ItemCache;
import com.ucm.item.ItemIcon;
import com.ucm.model.rl.DepthBinAudit;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;
import com.ucm.model.rl.ModelRasteriser;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Guards the free-look preview against dropping geometry as it turns. Run with:
 *
 * <p>java -cp out com.ucm.test.RasteriserTests [pathToTomlRoot]
 *
 * <p>The bug this exists for: the rasteriser bins faces by depth and only draws bins below {@code
 * diameter}. With the upright cylinder bounds, tipping a model far enough pushes its depth past
 * that range and the faces beyond it are dropped silently - the item appears to vanish at some
 * angles and come back at others. Nothing throws, so only a count catches it.
 */
public final class RasteriserTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    /** Every 22.5 degrees, which is fine enough to catch the bad arc. */
    private static final int STEP = 128;

    public static void main(String[] args) throws Exception {
        aTallModelIsLostWithUprightBounds();
        aTallModelSurvivesWithInvariantBounds();
        theRenderScaleStaysInsideTheDepthSlots();
        if (args.length > 0) {
            realModelsSurviveAFullSweep(new File(args[0]));
            aSmallModelTurnsWithoutChangingShape(new File(args[0]));
            zoomingPastThePanelKeepsDrawing(new File(args[0]));
            draggingDoesNotJudder(new File(args[0]));
            facesAreNotPaintedOverNearerOnes(new File(args[0]));
            theLightFollowsTheCamera(new File(args[0]));
            nothingFacingAwayIsPaintedOverSomethingFacingYou(new File(args[0]));
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /**
     * Tall and narrow is the shape that breaks: the cylinder bounds are driven by the horizontal
     * extent, so a model far taller than it is wide outgrows them the moment it is tipped onto its
     * side.
     */
    private static ModelDefinition tallModel() {
        ModelDefinition m = new ModelDefinition();
        m.id = 1;
        int steps = 40;
        m.vertexCount = steps * 3;
        m.vertexX = new int[m.vertexCount];
        m.vertexY = new int[m.vertexCount];
        m.vertexZ = new int[m.vertexCount];
        for (int i = 0; i < steps; i++) {
            int y = -i * 25; // RS grows upward as y falls
            m.vertexX[i * 3] = -8;
            m.vertexY[i * 3] = y;
            m.vertexZ[i * 3] = 0;
            m.vertexX[i * 3 + 1] = 8;
            m.vertexY[i * 3 + 1] = y;
            m.vertexZ[i * 3 + 1] = 0;
            m.vertexX[i * 3 + 2] = 0;
            m.vertexY[i * 3 + 2] = y;
            m.vertexZ[i * 3 + 2] = 8;
        }
        m.faceCount = steps;
        m.faceIndices1 = new int[steps];
        m.faceIndices2 = new int[steps];
        m.faceIndices3 = new int[steps];
        m.faceColors = new short[steps];
        for (int i = 0; i < steps; i++) {
            m.faceIndices1[i] = i * 3;
            m.faceIndices2[i] = i * 3 + 1;
            m.faceIndices3[i] = i * 3 + 2;
            m.faceColors[i] = 100;
        }
        return m;
    }

    /** Confirms the fixture actually reproduces the bug, so the next test means something. */
    private static void aTallModelIsLostWithUprightBounds() {
        ModelDefinition m = tallModel();
        int worst = 0;
        for (int xan = 0; xan < 2048; xan += STEP) {
            worst = Math.max(worst, DepthBinAudit.lostFaces(m, 0, xan, false));
        }
        check("upright bounds do lose faces on a tall model (" + worst + " at worst)", worst > 0);
    }

    private static void aTallModelSurvivesWithInvariantBounds() {
        ModelDefinition m = tallModel();
        int worst = 0, worstAngle = -1;
        for (int xan = 0; xan < 2048; xan += STEP) {
            int lost = DepthBinAudit.lostFaces(m, 0, xan, true);
            if (lost > worst) {
                worst = lost;
                worstAngle = xan * 360 / 2048;
            }
        }
        check(
                "invariant bounds lose nothing on a tall model"
                        + (worst > 0 ? " (" + worst + " lost at " + worstAngle + " degrees)" : ""),
                worst == 0);
    }

    /**
     * The real check: turn actual cache models through a full rotation and require every face to
     * stay drawable.
     */
    private static void realModelsSurviveAFullSweep(File tomlRoot) throws Exception {
        List<File> files = new ArrayList<>();
        for (String layer : new String[] {"1_patches", "0_jagex"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids != null) {
                for (File f : kids) files.add(f);
            }
        }
        if (files.isEmpty()) {
            System.out.println("  ..    no models under " + tomlRoot + " - skipped the sweep");
            return;
        }

        // A sample: the sweep is 16 projections per model, so every model in the
        // cache would be a million of them for no extra signal.
        int sample = Math.min(files.size(), 400);
        ModelLoader loader = new ModelLoader();
        int tried = 0, bad = 0, overflowed = 0, overflowedBefore = 0;
        for (int i = 0; i < sample; i++) {
            File f = files.get(i * files.size() / sample);
            int id;
            try {
                id = Integer.parseInt(f.getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition def;
            try {
                def = loader.load(id, Files.readAllBytes(f.toPath()));
            } catch (Exception | StackOverflowError ex) {
                continue;
            }
            if (def.vertexCount == 0 || def.faceCount == 0) {
                continue;
            }
            tried++;
            for (int xan = 0; xan < 2048; xan += STEP) {
                int lost = DepthBinAudit.lostFaces(def, 0, xan, true);
                if (lost == DepthBinAudit.OVERFLOW) {
                    // Compare against the old bounds: if that overflows too, the
                    // model was always going to, and the fix did not cause it.
                    boolean alsoBefore =
                            DepthBinAudit.lostFaces(def, 0, xan, false) == DepthBinAudit.OVERFLOW;
                    overflowed++;
                    if (alsoBefore) overflowedBefore++;
                    if (overflowed <= 3) {
                        System.out.println(
                                "      bin overflow: "
                                        + f.getName()
                                        + " at "
                                        + (xan * 360 / 2048)
                                        + " degrees"
                                        + (alsoBefore ? " (also with the old bounds)" : " (NEW)"));
                    }
                    break;
                }
                if (lost > 0) {
                    bad++;
                    if (bad <= 3)
                        System.out.println(
                                "      lost faces: "
                                        + f.getName()
                                        + " at "
                                        + (xan * 360 / 2048)
                                        + " degrees");
                    break;
                }
            }
        }
        check(
                "all "
                        + tried
                        + " sampled models keep every face through a full turn"
                        + (bad > 0 ? " (" + bad + " did not)" : ""),
                bad == 0);
        System.out.println(
                "      ("
                        + overflowed
                        + " hit the 512-per-bin ceiling, "
                        + overflowedBefore
                        + " of them with the old bounds too)");
    }

    /**
     * The precision scale has to be big enough to matter and small enough to bin: {@code Model}
     * sorts faces into 6000 depth slots and draws nothing at all if the diameter overruns them.
     */
    private static void theRenderScaleStaysInsideTheDepthSlots() {
        // The contract is not that every model fits - one whose diameter
        // already overruns 6000 draws as nothing, and did so long before any of
        // this. It is that scaling must never turn a model the client could
        // draw into one it cannot.
        boolean binnable = true, useful = true;
        for (int radius = 1; radius < 6000; radius++) {
            int scale = ModelRasteriser.precisionScale(radius);
            boolean drawableBefore = radius * 2 < 6000;
            if (drawableBefore && (scale < 1 || radius * scale * 2 >= 6000)) binnable = false;
            if ((long) radius * scale < radius) useful = false;
        }
        check("scaling never makes a drawable model undrawable", binnable);
        check("no radius is scaled down", useful);
        check(
                "a tiny model is scaled up a lot (" + ModelRasteriser.precisionScale(38) + "x)",
                ModelRasteriser.precisionScale(38) > 20);
        check(
                "a large model is left exactly as the client has it",
                ModelRasteriser.precisionScale(3000) == 1);
    }

    /**
     * The bug this is for: the client rotates in fixed point and truncates, so a model only a few
     * dozen units across has its vertices snap to different integers as it turns. In game that is
     * invisible - items are drawn into a 36x32 icon - but a preview magnifies each snap into a
     * visible jump, and the silhouette appears to change shape rather than rotate.
     *
     * <p>Measured as the area of the drawn silhouette across a slow turn. A bottle is close enough
     * to a solid of revolution that its area should barely move; before {@code Model.renderScale}
     * the worst step was 5.6% of the mean, after it 0.8%.
     */
    private static void aSmallModelTurnsWithoutChangingShape(File tomlRoot) throws Exception {
        if (!new File(tomlRoot, "0_jagex/item").isDirectory()) {
            System.out.println("  ..    no items under " + tomlRoot + " - skipped");
            return;
        }
        ItemCache cache = new ItemCache(tomlRoot);
        ItemIcon icons = new ItemIcon(cache);

        // Found rather than hardcoded: the models that suffer are the small
        // ones, and which ids those are is a property of somebody's cache.
        int chosen = -1, chosenRadius = 0;
        List<Integer> ids = cache.itemIds();
        for (int i = 0; i < ids.size() && chosen < 0; i += 7) {
            int id = ids.get(i);
            ItemCache.ItemEntry entry;
            try {
                entry = cache.load(id);
            } catch (Exception ex) {
                continue;
            }
            if (entry == null) continue;
            Integer modelId = entry.getInt("inventory_model");
            if (modelId == null) continue;
            ModelDefinition def = cache.model(modelId);
            if (def == null || def.vertexCount < 24 || def.faceCount < 24) continue;
            int radius = radiusOf(def);
            if (radius > 0 && radius < 50) {
                chosen = id;
                chosenRadius = radius;
            }
        }
        if (chosen < 0) {
            System.out.println("  ..    no small item model found - skipped");
            return;
        }

        ItemCache.ItemEntry entry = cache.load(chosen);
        int size = 240, steps = 48;
        int[] area = new int[steps];
        for (int i = 0; i < steps; i++) {
            BufferedImage img = icons.freeLook(chosen, entry, i * 6, 180, 2.0, 0, 0, size, size);
            if (img == null) {
                System.out.println("  ..    item " + chosen + " did not render");
                return;
            }
            int drawn = 0;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) if ((img.getRGB(x, y) >>> 24) != 0) drawn++;
            }
            area[i] = drawn;
        }

        double mean = 0;
        for (int v : area) mean += v;
        mean /= steps;
        int worst = 0;
        for (int i = 1; i < steps; i++) worst = Math.max(worst, Math.abs(area[i] - area[i - 1]));
        double pct = mean <= 0 ? 100 : 100.0 * worst / mean;

        check(
                String.format(
                        java.util.Locale.ROOT,
                        "item %d (radius %d) turns smoothly - worst step %.1f%% of its area",
                        chosen,
                        chosenRadius,
                        pct),
                pct < 2.5);
    }

    /**
     * Zooming in until the item is bigger than the panel must not blank it.
     *
     * <p>It used to. The rasteriser's alpha-254 case smears sideways by reading the pixel after the
     * one it writes, which on the buffer's last pixel reads off the end; the exception was caught
     * and turned into a null image, so the item just disappeared past a certain zoom with nothing
     * said. Anything carrying a face at that alpha - potions do - was affected.
     */
    private static void zoomingPastThePanelKeepsDrawing(File tomlRoot) throws Exception {
        if (!new File(tomlRoot, "0_jagex/item").isDirectory()) return;
        ItemCache cache = new ItemCache(tomlRoot);
        ItemIcon icons = new ItemIcon(cache);

        // A failed render comes back null - that is the shape the bug took, and
        // it is the only thing worth asserting. Drawn-pixel counts are not: at
        // forty times, the panel can legitimately sit inside a gap in a thin
        // model and see mostly background.
        int size = 200;
        int failed = 0, tried = 0;
        List<Integer> ids = cache.itemIds();
        for (int i = 0; i < ids.size() && tried < 25; i += 137) {
            int id = ids.get(i);
            ItemCache.ItemEntry entry;
            try {
                entry = cache.load(id);
            } catch (Exception ex) {
                continue;
            }
            if (entry == null || entry.getInt("inventory_model") == null) continue;
            if (icons.freeLook(id, entry, 300, 200, 1.0, 0, 0, size, size) == null) continue;
            tried++;

            for (double zoom : new double[] {4, 12, 40}) {
                if (icons.freeLook(id, entry, 300, 200, zoom, 0, 0, size, size) == null) {
                    failed++;
                    System.out.println(
                            "      item " + id + " failed to render at " + (int) zoom + "x");
                    break;
                }
            }
        }
        check(
                "all "
                        + tried
                        + " items still render when zoomed past the panel"
                        + (failed > 0 ? " (" + failed + " failed)" : ""),
                tried > 5 && failed == 0);
    }

    /**
     * A slow drag has to move the picture smoothly.
     *
     * <p>Measured on where the item sits, not on how much of it changed. The silhouette's centre of
     * mass creeps as a model turns; it does not hop. So one step moving several times further than
     * the rest is the picture snapping, which is exactly what juddering is.
     *
     * <p>Counting changed pixels instead does not work: a bottle is nearly symmetric about its own
     * axis, so turning it barely changes the picture at all and the smallest wobble looks enormous
     * next to that. The centroid has no such blind spot.
     *
     * <p>The bug this caught: the point the model is pinned to was rotated in unscaled units and
     * scaled only afterwards, so it moved in whole-unit steps while the geometry moved smoothly - a
     * six pixel snap on a key filling the panel.
     */
    private static void draggingDoesNotJudder(File tomlRoot) throws Exception {
        if (!new File(tomlRoot, "0_jagex/item").isDirectory()) return;
        ItemCache cache = new ItemCache(tomlRoot);
        ItemIcon icons = new ItemIcon(cache);

        int size = 200, steps = 40;
        int tried = 0, juddered = 0;
        double worst = 0;
        int worstItem = -1;
        List<Integer> ids = cache.itemIds();
        for (int i = 0; i < ids.size() && tried < 12; i += 211) {
            int id = ids.get(i);
            ItemCache.ItemEntry entry;
            try {
                entry = cache.load(id);
            } catch (Exception ex) {
                continue;
            }
            if (entry == null || entry.getInt("inventory_model") == null) continue;
            if (icons.freeLook(id, entry, 0, 190, 1.5, 0, 0, size, size) == null) continue;
            tried++;

            // Four raw angle units is one pixel of mouse drag.
            List<double[]> centres = new ArrayList<>();
            for (int f = 0; f <= steps; f++) {
                BufferedImage frame =
                        icons.freeLook(id, entry, -60 + f * 4, 190, 1.5, 0, 0, size, size);
                double[] centre = centroid(frame, size);
                if (centre != null) centres.add(centre);
            }
            if (centres.size() < steps) continue;

            double[] moved = new double[centres.size() - 1];
            for (int f = 1; f < centres.size(); f++) {
                moved[f - 1] =
                        Math.hypot(
                                centres.get(f)[0] - centres.get(f - 1)[0],
                                centres.get(f)[1] - centres.get(f - 1)[1]);
            }

            // Against the typical step rather than the neighbouring ones, so a
            // single hop cannot raise the bar it is measured against.
            double[] sorted = moved.clone();
            java.util.Arrays.sort(sorted);
            double typical = Math.max(0.05, sorted[sorted.length / 2]);
            double biggest = sorted[sorted.length - 1];
            double hop = biggest / typical;

            if (hop > worst) {
                worst = hop;
                worstItem = id;
            }
            // A hop has to be both out of proportion and big enough to see.
            if (hop > 6 && biggest > 1.5) {
                juddered++;
                if (juddered <= 3) {
                    System.out.printf(
                            "      item %d hops %.1fpx where it usually moves %.2fpx%n",
                            id, biggest, typical);
                }
            }
        }
        check(
                String.format(
                        java.util.Locale.ROOT,
                        "all %d sampled items turn smoothly (worst hop %.1fx the usual step, item"
                                + " %d)",
                        tried,
                        worst,
                        worstItem),
                tried > 5 && juddered == 0);
    }

    /** Centre of mass of everything drawn, or null if nothing was. */
    private static double[] centroid(BufferedImage img, int size) {
        if (img == null) return null;
        long sx = 0, sy = 0, n = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if ((img.getRGB(x, y) >>> 24) != 0) {
                    sx += x;
                    sy += y;
                    n++;
                }
            }
        }
        return n == 0 ? null : new double[] {sx / (double) n, sy / (double) n};
    }

    /**
     * The preview must order faces better than the client does.
     *
     * <p>With no depth buffer, whichever face is painted second wins the pixels they share - so
     * ordering them wrongly paints a far face over a near one. On a single-coloured model that is a
     * dark patch on a bright surface, and it was what made a key look like it had a hole in it.
     *
     * <p>The client orders by a face's centre, which is one number for something occupying a range
     * of depths. The free-look view orders by the farthest corner, so nothing that could be in
     * front of any part of a face is painted before it. This holds it to being a clear improvement
     * rather than a change - measured, not asserted by eye.
     */
    private static void facesAreNotPaintedOverNearerOnes(File tomlRoot) throws Exception {
        if (!new File(tomlRoot, "0_jagex/model").isDirectory()) return;
        ItemCache cache = new ItemCache(tomlRoot);

        File[] files =
                new File(tomlRoot, "0_jagex/model")
                        .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
        if (files == null) return;

        long byCentre = 0, byFarthest = 0;
        int worstCentre = 0, worstFarthest = 0, models = 0;
        for (int i = 0; i < files.length && models < 40; i += 149) {
            int id;
            try {
                id = Integer.parseInt(files[i].getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition def;
            try {
                def = cache.model(id);
            } catch (Exception | StackOverflowError ex) {
                continue;
            }
            if (def == null || def.faceCount < 20 || def.faceCount > 2000) continue;
            models++;

            for (int xan = 0; xan < 2048; xan += 256) {
                int centre = DepthBinAudit.sortMistakes(def, 300, xan, false);
                int farthest = DepthBinAudit.sortMistakes(def, 300, xan, true);
                if (centre == DepthBinAudit.OVERFLOW || farthest == DepthBinAudit.OVERFLOW) {
                    continue;
                }
                byCentre += centre;
                byFarthest += farthest;
                worstCentre = Math.max(worstCentre, centre);
                worstFarthest = Math.max(worstFarthest, farthest);
            }
        }

        check(
                "ordering by the farthest corner beats the client's centre across "
                        + models
                        + " models ("
                        + byCentre
                        + " mistakes -> "
                        + byFarthest
                        + ")",
                models > 10 && byFarthest * 2 < byCentre);
        check(
                "and the worst single frame improves too ("
                        + worstCentre
                        + " -> "
                        + worstFarthest
                        + ")",
                worstFarthest < worstCentre);
    }

    /**
     * In the dragged view the light has to follow the camera, not the item.
     *
     * <p>The client bakes shading once from a light fixed in the model's own space, because in game
     * an item is only ever seen from one angle. Turn it and the shading turns with it: a flat top
     * face keeps whatever brightness it was given and, held at the wrong angle, reads as a slope
     * pointing away from you. That is what made a key look bevelled when it is a flat plate.
     *
     * <p>Tested by looking at each item from the front and then from directly behind. With the
     * light on the camera both views are lit alike, because each time you are looking at surfaces
     * that face you. With it welded to the model, one side is lit and the other is in shadow.
     *
     * <p>The median across a sample, not the worst: a genuinely lopsided model - an open box, a
     * hollow shape - really does look different from behind, and no lighting rule changes that.
     * Measured, the median went from 13.2 to 0.6.
     */
    private static void theLightFollowsTheCamera(File tomlRoot) throws Exception {
        if (!new File(tomlRoot, "0_jagex/item").isDirectory()) return;
        ItemCache cache = new ItemCache(tomlRoot);
        ItemIcon icons = new ItemIcon(cache);

        int size = 180;
        List<Double> differences = new ArrayList<>();
        List<Integer> ids = cache.itemIds();
        for (int i = 0; i < ids.size() && differences.size() < 20; i += 173) {
            int id = ids.get(i);
            ItemCache.ItemEntry entry;
            try {
                entry = cache.load(id);
            } catch (Exception ex) {
                continue;
            }
            if (entry == null || entry.getInt("inventory_model") == null) continue;

            double front =
                    meanBrightness(icons.freeLook(id, entry, 0, 0, 1.2, 0, 0, size, size), size);
            double back =
                    meanBrightness(icons.freeLook(id, entry, 1024, 0, 1.2, 0, 0, size, size), size);
            if (front < 0 || back < 0) continue;
            differences.add(Math.abs(front - back));
        }

        if (differences.size() < 10) {
            System.out.println("  ..    too few renderable items - skipped");
            return;
        }
        java.util.Collections.sort(differences);
        double median = differences.get(differences.size() / 2);
        check(
                String.format(
                        java.util.Locale.ROOT,
                        "front and back are lit alike across %d items (median difference %.1f)",
                        differences.size(),
                        median),
                median < 3.0);
    }

    /** Average brightness of everything drawn, or -1 if almost nothing was. */
    private static double meanBrightness(BufferedImage img, int size) {
        if (img == null) return -1;
        long sum = 0, drawn = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int p = img.getRGB(x, y);
                if ((p >>> 24) == 0) continue;
                sum += ((p >> 16 & 0xFF) + (p >> 8 & 0xFF) + (p & 0xFF)) / 3;
                drawn++;
            }
        }
        return drawn < 50 ? -1 : sum / (double) drawn;
    }

    /**
     * A face turned away from the camera must never be painted over one turned toward it.
     *
     * <p>The preview draws both sides, so that a flat single-sided sheet - a bowstring, a banner -
     * is visible whichever way it is held. Drawing them in one pass is what put holes in a plant
     * pot: on a curved hollow wall the far side can sort in front of the near side, and a face
     * pointing away is dark, so it lands as a black gash.
     *
     * <p>Two passes remove the possibility rather than reduce it. Measured over these models, one
     * pass shows the far side through the near one hundreds of times; two passes, never.
     */
    private static void nothingFacingAwayIsPaintedOverSomethingFacingYou(File tomlRoot)
            throws Exception {
        if (!new File(tomlRoot, "0_jagex/model").isDirectory()) return;
        ItemCache cache = new ItemCache(tomlRoot);
        File[] files =
                new File(tomlRoot, "0_jagex/model")
                        .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
        if (files == null) return;

        int models = 0;
        long onePass = 0, twoPass = 0;
        for (int i = 0; i < files.length && models < 30; i += 149) {
            int id;
            try {
                id = Integer.parseInt(files[i].getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition def;
            try {
                def = cache.model(id);
            } catch (Exception | StackOverflowError ex) {
                continue;
            }
            if (def == null || def.faceCount < 20 || def.faceCount > 2000) continue;
            models++;

            for (int xan = 0; xan < 2048; xan += 256) {
                int mixed = DepthBinAudit.backFacesOverFrontFaces(def, 300, xan, false);
                int split = DepthBinAudit.backFacesOverFrontFaces(def, 300, xan, true);
                if (mixed != DepthBinAudit.OVERFLOW) onePass += mixed;
                if (split != DepthBinAudit.OVERFLOW) twoPass += split;
            }
        }

        check(
                "drawing both sides in one pass really does show the far side through"
                        + " the near one ("
                        + onePass
                        + " times across "
                        + models
                        + " models)",
                models > 10 && onePass > 0);
        check("and drawing back faces first removes it entirely (" + twoPass + ")", twoPass == 0);
    }

    /** The bounding radius, measured in every direction rather than upright. */
    private static int radiusOf(ModelDefinition def) {
        long worst = 0;
        for (int i = 0; i < def.vertexCount; i++) {
            long x = def.vertexX[i], y = def.vertexY[i], z = def.vertexZ[i];
            worst = Math.max(worst, x * x + y * y + z * z);
        }
        return (int) Math.sqrt((double) worst);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL  " + name);
        }
    }
}
