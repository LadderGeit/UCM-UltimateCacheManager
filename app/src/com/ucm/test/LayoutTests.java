package com.ucm.test;

import com.ucm.toml.CompInfo;
import com.ucm.toml.Layout;
import com.ucm.toml.TomlFile;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks the Java layout engine against an oracle generated from the real js/layout.js, so the port
 * is compared with the thing it is a port of rather than with my reading of it.
 *
 * <p>The oracle covers: SIZE - layoutSize over every mode x awkward raws x parent sizes POS -
 * layoutPos over every mode x raws x parents x sizes CANVAS - canvasSizeFor / rootLayerId /
 * rootParentId per fixture GEO - relative and absolute geometry for every component of every
 * fixture
 *
 * <p>Regenerate with: node tools/gen-layout-oracle.js (from the repo root)
 *
 * <p>Run: java -cp out com.ucm.test.LayoutTests
 */
public final class LayoutTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static final String ORACLE = "testdata/layout-oracle.tsv";
    private static final String FIXTURES = "testdata/fixtures";

    public static void main(String[] args) throws Exception {
        File oracle = resolve(ORACLE);
        if (oracle == null) {
            System.out.println(
                    "Oracle not found at "
                            + ORACLE
                            + " - run it from the app/ folder, or regenerate with "
                            + "node tools/gen-layout-oracle.js");
            System.exit(1);
        }

        List<String> lines = Files.readAllLines(oracle.toPath(), StandardCharsets.UTF_8);
        int sizeChecks = 0, posChecks = 0, canvasChecks = 0, geoChecks = 0;
        List<String> mismatches = new ArrayList<>();

        // Fixtures are parsed once and reused across their GEO rows.
        Map<String, Widget> widgets = new HashMap<>();
        // Fixtures cut from the game's own interfaces are kept out of the public repository; their
        // rows are skipped
        // there, and named once each, rather than failing.
        Set<String> absentFixtures = new TreeSet<>();

        for (String line : lines) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t", -1);
            switch (f[0]) {
                case "SIZE":
                    {
                        String mode = nullable(f[1]);
                        int raw = Integer.parseInt(f[2]), parent = Integer.parseInt(f[3]);
                        int want = Integer.parseInt(f[4]);
                        int got = Layout.layoutSize(raw, mode, parent);
                        sizeChecks++;
                        if (got != want)
                            mismatches.add(
                                    String.format(
                                            "layoutSize(raw=%d, mode=%s, parent=%d) = %d, expected"
                                                    + " %d",
                                            raw, f[1], parent, got, want));
                        break;
                    }
                case "POS":
                    {
                        String mode = nullable(f[1]);
                        int raw = Integer.parseInt(f[2]), parent = Integer.parseInt(f[3]);
                        int size = Integer.parseInt(f[4]), want = Integer.parseInt(f[5]);
                        int got = Layout.layoutPos(raw, mode, parent, size);
                        posChecks++;
                        if (got != want)
                            mismatches.add(
                                    String.format(
                                            "layoutPos(raw=%d, mode=%s, parent=%d, size=%d) = %d,"
                                                    + " expected %d",
                                            raw, f[1], parent, size, got, want));
                        break;
                    }
                case "CANVAS":
                    {
                        Widget wdg = widget(widgets, f[1]);
                        if (wdg == null) {
                            absentFixtures.add(f[1]);
                            break;
                        }
                        canvasChecks++;
                        int wantW = Integer.parseInt(f[2]), wantH = Integer.parseInt(f[3]);
                        boolean wantFromRoot = Boolean.parseBoolean(f[4]);
                        String wantRid = f[5];
                        int wantRootParent = Integer.parseInt(f[6]);

                        if (wdg.canvas.w != wantW || wdg.canvas.h != wantH)
                            mismatches.add(
                                    f[1]
                                            + ": canvas "
                                            + wdg.canvas.w
                                            + "x"
                                            + wdg.canvas.h
                                            + ", expected "
                                            + wantW
                                            + "x"
                                            + wantH);
                        if (wdg.canvas.fromRoot != wantFromRoot)
                            mismatches.add(
                                    f[1]
                                            + ": fromRoot "
                                            + wdg.canvas.fromRoot
                                            + ", expected "
                                            + wantFromRoot);

                        Integer rid = Layout.rootLayerId(wdg.byId);
                        String gotRid = rid == null ? "null" : String.valueOf(rid);
                        if (!gotRid.equals(wantRid))
                            mismatches.add(
                                    f[1] + ": rootLayerId " + gotRid + ", expected " + wantRid);

                        int rp = Layout.rootParentId(wdg.byId);
                        if (rp != wantRootParent)
                            mismatches.add(
                                    f[1] + ": rootParentId " + rp + ", expected " + wantRootParent);
                        break;
                    }
                case "GEO":
                    {
                        Widget wdg = widget(widgets, f[1]);
                        if (wdg == null) {
                            absentFixtures.add(f[1]);
                            break;
                        }
                        geoChecks++;
                        int id = Integer.parseInt(f[2]);
                        Layout.Geo g = wdg.geo.get(id);
                        Layout.Geo a = wdg.abs.get(id);
                        if (g == null || a == null) {
                            mismatches.add(f[1] + " #" + id + ": no geometry computed");
                            break;
                        }
                        String want = f[3] + "," + f[4] + "," + f[5] + "," + f[6];
                        if (!g.toString().equals(want))
                            mismatches.add(f[1] + " #" + id + ": rel " + g + ", expected " + want);

                        int wantAx = Integer.parseInt(f[7]), wantAy = Integer.parseInt(f[8]);
                        if (a.x != wantAx || a.y != wantAy)
                            mismatches.add(
                                    f[1]
                                            + " #"
                                            + id
                                            + ": abs "
                                            + a.x
                                            + ","
                                            + a.y
                                            + ", expected "
                                            + wantAx
                                            + ","
                                            + wantAy);

                        boolean wantHidden = Boolean.parseBoolean(f[9]);
                        boolean gotHidden =
                                Layout.isEffectivelyHidden(wdg.byId, id, Collections.emptySet());
                        if (gotHidden != wantHidden)
                            mismatches.add(
                                    f[1]
                                            + " #"
                                            + id
                                            + ": hidden "
                                            + gotHidden
                                            + ", expected "
                                            + wantHidden);
                        break;
                    }
                default:
                    break;
            }
        }

        check(sizeChecks + " layoutSize cases match the JS", clean(mismatches, "layoutSize"));
        check(posChecks + " layoutPos cases match the JS", clean(mismatches, "layoutPos"));
        check(
                canvasChecks + " fixture canvases match the JS",
                clean(mismatches, "canvas", "rootLayerId", "rootParentId", "fromRoot"));
        check(
                geoChecks + " component geometries match the JS",
                clean(mismatches, "rel ", "abs ", "hidden ", "no geometry"));
        for (String name : absentFixtures)
            System.out.println(
                    "  skip  "
                            + FIXTURES
                            + "/"
                            + name
                            + " is not here - its rows were not compared");

        // A few properties the oracle cannot express.
        mutedHidesSubtree();
        cycleDoesNotHang();

        if (!mismatches.isEmpty()) {
            System.out.println("\nfirst mismatches:");
            for (int i = 0; i < Math.min(12, mismatches.size()); i++)
                System.out.println("    " + mismatches.get(i));
            if (mismatches.size() > 12)
                System.out.println("    ... and " + (mismatches.size() - 12) + " more");
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- properties the oracle cannot cover --------------------------------

    /** A muted ancestor hides its whole subtree, even though nothing is hidden in the file. */
    private static void mutedHidesSubtree() {
        String src =
                "[0]\nx = 0\ny = 0\nwidth = 200\nheight = 200\nparent = -1\n[0.cs2.Layer]\n"
                        + "scroll_height = 0\n"
                        + "[1]\nx = 5\ny = 5\nwidth = 50\nheight = 50\nparent = 0\n[1.cs2.Layer]\n"
                        + "scroll_height = 0\n"
                        + "[2]\nx = 5\ny = 5\nwidth = 10\nheight = 10\nparent = 1\n[2.cs2.Sprite]\n"
                        + "sprite = 1\n";
        List<CompInfo> infos = Layout.comps(TomlFile.parse(src));
        Map<Integer, CompInfo> byId = Layout.byId(infos);

        check(
                "nothing hidden to begin with",
                !Layout.isEffectivelyHidden(byId, 2, Collections.emptySet()));
        check(
                "muting a parent hides its descendants",
                Layout.isEffectivelyHidden(byId, 2, new HashSet<>(java.util.Arrays.asList(1))));
        check(
                "muting a sibling does not",
                !Layout.isEffectivelyHidden(byId, 2, new HashSet<>(java.util.Arrays.asList(99))));
    }

    /** A parent cycle must not recurse forever - the JS relies on data being sane. */
    private static void cycleDoesNotHang() {
        String src =
                "[0]\n"
                        + "x = 0\n"
                        + "y = 0\n"
                        + "width = 100\n"
                        + "height = 100\n"
                        + "parent = 1\n"
                        + "[0.cs2.Layer]\n"
                        + "scroll_height = 0\n"
                        + "[1]\n"
                        + "x = 0\n"
                        + "y = 0\n"
                        + "width = 100\n"
                        + "height = 100\n"
                        + "parent = 0\n"
                        + "[1.cs2.Layer]\n"
                        + "scroll_height = 0\n";
        List<CompInfo> infos = Layout.comps(TomlFile.parse(src));
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        try {
            Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, 512, 300);
            Map<Integer, Layout.Geo> abs = Layout.absoluteGeo(infos, byId, geo);
            check(
                    "a parent cycle terminates instead of overflowing",
                    geo.size() == 2 && abs.size() == 2);
        } catch (StackOverflowError e) {
            check("a parent cycle terminates instead of overflowing", false);
        }
    }

    // --- helpers -----------------------------------------------------------

    private static final class Widget {
        List<CompInfo> infos;
        Map<Integer, CompInfo> byId;
        Layout.CanvasSize canvas;
        Map<Integer, Layout.Geo> geo, abs;
    }

    private static Widget widget(Map<String, Widget> cache, String name) throws Exception {
        Widget w = cache.get(name);
        if (w != null) return w;
        File f = resolve(FIXTURES + "/" + name);
        if (f == null) return null;
        String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        w = new Widget();
        w.infos = Layout.comps(TomlFile.parse(text));
        w.byId = Layout.byId(w.infos);
        // No editor override: the oracle is generated with none either.
        w.canvas = Layout.canvasSizeFor(w.infos, w.byId, null, null);
        w.geo = Layout.layoutAll(w.infos, w.byId, w.canvas.w, w.canvas.h);
        w.abs = Layout.absoluteGeo(w.infos, w.byId, w.geo);
        cache.put(name, w);
        return w;
    }

    /**
     * Paths are written relative to {@code app/}, which is where the scripts run from. Falling back
     * to {@code app/...} lets the suite also be run from the repository root.
     */
    private static File resolve(String rel) {
        File f = new File(rel);
        if (f.exists()) return f;
        f = new File("app", rel);
        if (f.exists()) return f;
        f = new File(new File(System.getProperty("user.dir")), rel);
        return f.exists() ? f : null;
    }

    private static String nullable(String s) {
        return "null".equals(s) ? null : s;
    }

    private static boolean clean(List<String> mismatches, String... markers) {
        for (String m : mismatches) for (String k : markers) if (m.contains(k)) return false;
        return true;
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
