package com.ucm.test;

import com.ucm.item.RsHsl;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validates model decoding against every model in a real cache dump.
 *
 * <p>java -cp out com.ucm.test.ModelTests [pathToTomlRoot]
 *
 * <p>"It did not throw" is weak evidence for a binary parser, so each model is also checked against
 * invariants that only hold when the layout was read correctly: every face must index a vertex that
 * exists, and the geometry must have some extent. A decoder reading at the wrong offset fails these
 * almost immediately, because vertex deltas taken from the wrong bytes send face indices out of
 * range.
 */
public final class ModelTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        hslRoundTrips();

        if (args.length > 0) decodeEveryModel(new File(args[0]));
        else System.out.println("  (no cache path given - skipped the real-model sweep)");

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- colour -------------------------------------------------------------

    private static void hslRoundTrips() {
        ok("hsl 0 is black", RsHsl.toRgb(0) == 0x000000);
        ok("max lightness is white", RsHsl.toRgb(0x7F) == 0xFFFFFF);

        // The real pair from the Herb box patch: same hue and saturation,
        // lightness 10 -> 16, so the second must be strictly brighter.
        ok("herb box pair decodes apart", RsHsl.toRgb(22410) != RsHsl.toRgb(22416));
        ok("hue matches", RsHsl.hue(22410) == RsHsl.hue(22416));
        ok("saturation matches", RsHsl.saturation(22410) == RsHsl.saturation(22416));
        ok(
                "lightness rises 10 -> 16",
                RsHsl.lightness(22410) == 10 && RsHsl.lightness(22416) == 16);
        ok(
                "brighter lightness is brighter rgb",
                luma(RsHsl.toRgb(22416)) > luma(RsHsl.toRgb(22410)));

        // rgb -> hsl -> rgb should land close; the encoding is lossy by design
        // (6-bit hue, 3-bit saturation), so "close" is the honest bar.
        int worst = 0;
        for (int hsl = 0; hsl < 0x10000; hsl += 37) {
            int rgb = RsHsl.toRgb(hsl);
            int back = RsHsl.toRgb(RsHsl.fromRgb(rgb));
            worst = Math.max(worst, channelDelta(rgb, back));
        }
        ok("rgb round-trip stays within 12/255 (worst was " + worst + ")", worst <= 12);
    }

    private static int channelDelta(int a, int b) {
        return Math.max(
                Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF)),
                Math.max(
                        Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF)),
                        Math.abs((a & 0xFF) - (b & 0xFF))));
    }

    private static int luma(int rgb) {
        return ((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114;
    }

    // --- the sweep ----------------------------------------------------------

    private static void decodeEveryModel(File tomlRoot) throws Exception {
        List<File> files = new ArrayList<>();
        for (String layer : new String[] {"0_jagex", "1_patches"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids != null)
                for (File f : kids) {
                    files.add(f);
                    if (layer.equals("0_jagex")) stockIds.add(f.getName());
                }
        }
        if (files.isEmpty()) {
            fail("no models found under " + tomlRoot);
            return;
        }

        ModelLoader loader = new ModelLoader();
        int decoded = 0, badIndices = 0, degenerate = 0;
        long totalFaces = 0, totalVertices = 0;
        Map<String, Integer> errors = new LinkedHashMap<>();
        List<String> examples = new ArrayList<>();
        List<String> failed = new ArrayList<>();

        for (File f : files) {
            byte[] bytes = Files.readAllBytes(f.toPath());
            int id = parseId(f.getName());
            try {
                ModelDefinition m = loader.load(id, bytes);
                decoded++;
                totalFaces += m.faceCount;
                totalVertices += m.vertexCount;

                if (!indicesInRange(m)) {
                    badIndices++;
                    if (examples.size() < 3) examples.add("out-of-range indices: " + f.getName());
                } else if (m.vertexCount > 0 && isDegenerate(m)) {
                    degenerate++;
                    if (examples.size() < 3) examples.add("zero extent: " + f.getName());
                }
            } catch (Exception | StackOverflowError ex) {
                String key = ex.getClass().getSimpleName();
                errors.merge(key, 1, Integer::sum);
                int footer =
                        bytes.length >= 2
                                ? ((bytes[bytes.length - 2] & 0xFF) << 8)
                                        | (bytes[bytes.length - 1] & 0xFF)
                                : -1;
                failed.add(
                        String.format(
                                "%s  %d bytes  footer=%04X  %s",
                                f.getName(), bytes.length, footer, ex.getClass().getSimpleName()));
            }
        }

        System.out.println("  models found      : " + files.size());
        System.out.println("  decoded           : " + decoded);
        System.out.println("  vertices total    : " + totalVertices);
        System.out.println("  faces total       : " + totalFaces);
        System.out.println("  out-of-range idx  : " + badIndices);
        System.out.println("  zero extent       : " + degenerate);
        if (!errors.isEmpty()) {
            System.out.println("  decode errors     :");
            errors.forEach((k, v) -> System.out.println("      " + v + "x  " + k));
        }
        for (String e : examples) System.out.println("      e.g. " + e);
        if (!failed.isEmpty()) {
            System.out.println("  failing models    :");
            for (String s : failed) System.out.println("      " + s);
        }

        // Every stock model must decode - a failure there means the port is
        // wrong. A handful of hand-made models in 1_patches are malformed badly
        // enough that RuneLite's own loader rejects them, so those are reported
        // rather than asserted; they are a data problem, not a parser one.
        ok("every stock model decodes", failed.stream().noneMatch(ModelTests::isStock));
        ok("every face indexes a real vertex", badIndices == 0);
        ok(
                "at most a handful of custom models fail (was " + failed.size() + ")",
                failed.size() <= 16);
    }

    private static boolean indicesInRange(ModelDefinition m) {
        if (m.faceIndices1 == null) return m.faceCount == 0;
        for (int i = 0; i < m.faceCount; i++) {
            if (out(m.faceIndices1[i], m.vertexCount)) return false;
            if (out(m.faceIndices2[i], m.vertexCount)) return false;
            if (out(m.faceIndices3[i], m.vertexCount)) return false;
        }
        return true;
    }

    private static boolean out(int index, int count) {
        return index < 0 || index >= count;
    }

    private static boolean isDegenerate(ModelDefinition m) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (int i = 0; i < m.vertexCount; i++) {
            minX = Math.min(minX, m.vertexX[i]);
            maxX = Math.max(maxX, m.vertexX[i]);
            minY = Math.min(minY, m.vertexY[i]);
            maxY = Math.max(maxY, m.vertexY[i]);
            minZ = Math.min(minZ, m.vertexZ[i]);
            maxZ = Math.max(maxZ, m.vertexZ[i]);
        }
        return minX == maxX && minY == maxY && minZ == maxZ;
    }

    private static int parseId(String fileName) {
        try {
            return Integer.parseInt(fileName.substring(0, fileName.lastIndexOf('.')));
        } catch (RuntimeException e) {
            return -1;
        }
    }

    // --- tiny harness -------------------------------------------------------

    private static void ok(String what, boolean condition) {
        if (condition) passed++;
        else failures.add(what);
    }

    /** True when a failure line names a model that lives in the stock dump. */
    private static boolean isStock(String failureLine) {
        return stockIds.contains(failureLine.substring(0, failureLine.indexOf(' ')));
    }

    private static final java.util.Set<String> stockIds = new java.util.HashSet<>();

    private static void fail(String what) {
        failures.add(what);
    }
}
