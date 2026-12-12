package com.ucm.test;

import com.ucm.toml.CompInfo;
import com.ucm.toml.Components;
import com.ucm.toml.Grouping;
import com.ucm.toml.Layout;
import com.ucm.toml.Reparent;
import com.ucm.toml.TomlFile;
import com.ucm.toml.WidgetTemplates;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Headless checks for moving components between layers. Run with:
 *
 * <p>java -cp out com.ucm.test.ReparentTests [folderOfRealWidgets]
 *
 * <p>The property that matters is that a component keeps its place on screen: x/y are stored
 * relative to the parent and through an alignment mode, so a move that forgets to convert them
 * makes the whole layout jump.
 */
public final class ReparentTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        movesIntoALayer();
        keepsAbsolutePosition();
        refusesNonLayerTargets();
        refusesOwnSubtree();
        refusesTheRootLayer();
        selectionRootsDropsCoveredChildren();
        movesBackToTopLevel();
        movesSeveralAtOnce();
        movesNestedSelectionOnlyOnce();
        wrappingASelectionPutsItInsideTheNewLayer();
        aWrappedSelectionIsNotClippedAway();
        wrappingKeepsEveryComponentWhereItWas();
        File real = TestArgs.folder(args);
        if (real != null) everyRealWidgetSurvivesARoundTrip(real);

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /** Root layer #0, a child layer #1, and a sprite #2 sitting at the top. */
    private static TomlFile fixture() {
        String t =
                WidgetTemplates.blankRoot(900)
                        + "\n[1]\nx = 40\ny = 30\nwidth = 200\nheight = 100\n"
                        + "content = 0\nparent = 0\n"
                        + "\n[1.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                        + "\n[1.cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                        + "no_click_through = false\n"
                        + "\n[2]\nx = 100\ny = 80\nwidth = 32\nheight = 32\n"
                        + "content = 0\nparent = 0\n"
                        + "\n[2.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                        + "\n[2.cs2.Sprite]\nsprite = 297\ntexture = 0\ntilling = false\n"
                        + "opacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                        + "flipped_vertically = false\nflipped_horizontally = false\n";
        return TomlFile.parse(t);
    }

    private static int[] absoluteOf(TomlFile f, int id) {
        List<CompInfo> infos = Layout.comps(f);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Layout.Geo g = Layout.absoluteGeo(infos, byId, geo).get(id);
        return g == null ? null : new int[] {g.x, g.y};
    }

    private static void movesIntoALayer() {
        TomlFile f = fixture();
        check("into a layer: allowed", Reparent.check(f, List.of(2), 1).ok());
        Reparent.Result r = Reparent.apply(f, List.of(2), 1);
        check("into a layer: one moved", r.moved == 1);
        Integer now = r.map.get(2);
        Integer parent = TomlFile.getInt(f.block(now).text, now, "", "parent");
        check("into a layer: parent updated", parent != null && parent == r.map.get(1));
    }

    private static void keepsAbsolutePosition() {
        TomlFile f = fixture();
        int[] before = absoluteOf(f, 2);
        Reparent.Result r = Reparent.apply(f, List.of(2), 1);
        int[] after = absoluteOf(f, r.map.get(2));
        // The sprite was at 100,80 in the root and the layer starts at 40,30,
        // so the stored x/y must become 60,50 for it not to move on screen.
        check("keeps position: same x", before != null && after != null && before[0] == after[0]);
        check("keeps position: same y", before != null && after != null && before[1] == after[1]);
    }

    private static void refusesNonLayerTargets() {
        TomlFile f = fixture();
        Reparent.Check c = Reparent.check(f, List.of(1), 2);
        check("refuses a sprite as parent", !c.ok());
        check("refuses a sprite: says why", c.problem != null && c.problem.contains("not a layer"));
    }

    private static void refusesOwnSubtree() {
        TomlFile f = fixture();
        Reparent.apply(f, List.of(2), 1); // #2 now lives inside #1
        // Moving #1 into its own child would detach the branch entirely.
        Reparent.Check c = Reparent.check(f, List.of(1), 2);
        check("refuses own subtree", !c.ok());
    }

    private static void refusesTheRootLayer() {
        TomlFile f = fixture();
        check("refuses moving the root", !Reparent.check(f, List.of(0), 1).ok());
    }

    private static void selectionRootsDropsCoveredChildren() {
        TomlFile f = fixture();
        Reparent.apply(f, List.of(2), 1);
        List<CompInfo> infos = Layout.comps(f);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        // Selecting a layer and something inside it must move the layer once,
        // not shift the child twice.
        var roots = Reparent.selectionRoots(byId, List.of(1, 2));
        check("selection roots: keeps only the outermost", roots.size() == 1 && roots.contains(1));
    }

    private static void movesBackToTopLevel() {
        TomlFile f = fixture();
        Reparent.apply(f, List.of(2), 1);
        int[] before = absoluteOf(f, 2);
        Reparent.Result r = Reparent.apply(f, List.of(2), -1);
        Integer now = r.map.get(2);
        Integer parent = TomlFile.getInt(f.block(now).text, now, "", "parent");
        check("to top level: parent is -1", parent != null && parent == -1);
        int[] after = absoluteOf(f, now);
        check(
                "to top level: keeps position",
                before != null && after != null && before[0] == after[0] && before[1] == after[1]);
    }

    /** A Ctrl+click selection of two components moves as one. */
    private static void movesSeveralAtOnce() {
        TomlFile f = fixture();
        // #1 is the layer, #2 the sprite; add a second sprite as #3.
        f =
                TomlFile.parse(
                        f.serialize()
                                + "\n[3]\nx = 200\ny = 150\nwidth = 16\nheight = 16\n"
                                + "content = 0\nparent = 0\n"
                                + "\n[3.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                                + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                                + "\n[3.cs2.Sprite]\nsprite = 298\ntexture = 0\ntilling = false\n"
                                + "opacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                                + "flipped_vertically = false\nflipped_horizontally = false\n");
        int[] beforeTwo = absoluteOf(f, 2);
        int[] beforeThree = absoluteOf(f, 3);

        Reparent.Result r = Reparent.apply(f, List.of(2, 3), 1);
        check("multi: both moved", r.moved == 2);
        check(
                "multi: #2 keeps position",
                java.util.Arrays.equals(beforeTwo, absoluteOf(f, r.map.get(2))));
        check(
                "multi: #3 keeps position",
                java.util.Arrays.equals(beforeThree, absoluteOf(f, r.map.get(3))));
    }

    /**
     * Selecting a layer and something inside it must move the layer only. Moving both would shift
     * the child twice - once with its parent, once on its own - which is the classic way a nested
     * drag scatters a layout.
     */
    private static void movesNestedSelectionOnlyOnce() {
        TomlFile f = fixture();
        Reparent.apply(f, List.of(2), 1); // #2 now lives inside layer #1
        int[] before = absoluteOf(f, 2);
        // Now move the layer and its child together to the top level.
        Reparent.Result r = Reparent.apply(f, List.of(1, 2), -1);
        check("nested: only the layer counted as moved", r.moved == 1);
        check(
                "nested: child keeps its place",
                java.util.Arrays.equals(before, absoluteOf(f, r.map.get(2))));
    }

    /**
     * The real check: for every widget, move a component into the first layer that will accept it
     * and confirm nothing lands somewhere else on screen.
     */
    private static void everyRealWidgetSurvivesARoundTrip(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            check("real widgets: found some in " + dir, false);
            return;
        }
        int tried = 0, bad = 0;
        for (File file : files) {
            TomlFile f = TomlFile.parse(Files.readString(file.toPath()));
            List<Integer> layers = Reparent.layerIds(f);
            CompInfo victim = null;
            for (CompInfo i : Layout.comps(f)) {
                if (!layers.contains(i.id)) {
                    victim = i;
                    break;
                }
            }
            if (victim == null || layers.isEmpty()) continue;
            Integer target = null;
            for (Integer l : layers) {
                if (Reparent.check(f, List.of(victim.id), l).ok()) {
                    target = l;
                    break;
                }
            }
            if (target == null) continue;
            tried++;
            int[] before = absoluteOf(f, victim.id);
            Reparent.Result r = Reparent.apply(f, List.of(victim.id), target);
            int[] after = absoluteOf(f, r.map.get(victim.id));
            if (before == null || after == null || before[0] != after[0] || before[1] != after[1]) {
                bad++;
                if (bad <= 3) System.out.println("      moved on screen in " + file.getName());
            }
        }
        check("reparent keeps position in all " + tried + " real widgets", bad == 0);
    }

    // --- harness -----------------------------------------------------------

    // --- wrapping a selection in a new layer ---------------------------------

    /** Absolute canvas-space geometry for every component in a widget. */
    private static Map<Integer, Layout.Geo> absolute(TomlFile file) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        return Layout.absoluteGeo(infos, byId, Layout.layoutAll(infos, byId, cs.w, cs.h));
    }

    /** A root layer with three components spread across it. */
    private static TomlFile spread() {
        TomlFile f = TomlFile.parse(WidgetTemplates.blankRoot(901));
        for (int i = 0; i < 3; i++) {
            Components.Result r = Components.add(f, Components.Kind.RECTANGLE, 0);
            int id = r.ids.get(0);
            TomlFile.Block b = f.block(id);
            b.text = TomlFile.setRaw(b.text, id, "", "x", String.valueOf(20 + i * 90));
            b.text = TomlFile.setRaw(b.text, id, "", "y", String.valueOf(30 + i * 60));
            b.text = TomlFile.setRaw(b.text, id, "", "width", "40");
            b.text = TomlFile.setRaw(b.text, id, "", "height", "25");
        }
        return f;
    }

    private static List<Integer> nonLayers(TomlFile f) {
        List<Integer> out = new ArrayList<>();
        for (CompInfo i : Layout.comps(f)) if (!"Layer".equals(i.kind)) out.add(i.id);
        return out;
    }

    private static void wrappingASelectionPutsItInsideTheNewLayer() {
        TomlFile f = spread();
        List<Integer> sel = nonLayers(f);
        Grouping.Result g = Grouping.wrap(f, sel, sel.get(0));

        check("wrapping reports a layer", g.ok());
        check(
                "wrapping moved all " + sel.size() + " of them (" + g.packed + ")",
                g.packed == sel.size());

        Map<Integer, CompInfo> byId = Layout.byId(Layout.comps(f));
        int inside = 0;
        for (Integer old : sel) {
            CompInfo ci = byId.get(g.map.getOrDefault(old, old));
            if (ci != null && ci.parent != null && ci.parent.equals(g.layer)) inside++;
        }
        check(
                "every one of them now has the new layer as its parent (" + inside + ")",
                inside == sel.size());
    }

    /**
     * The layer has to end up big enough to hold what went into it.
     *
     * <p>Layers clip their children, so a new layer left at its default size would take the
     * selection in and then hide most of it - the components are still there, still listed, and
     * simply not drawn.
     */
    private static void aWrappedSelectionIsNotClippedAway() {
        TomlFile f = spread();
        List<Integer> sel = nonLayers(f);
        Grouping.Result g = Grouping.wrap(f, sel, sel.get(0));

        Map<Integer, Layout.Geo> abs = absolute(f);
        Layout.Geo box = abs.get(g.layer);
        check("the new layer has a box", box != null);
        if (box == null) return;

        int outside = 0;
        for (Integer old : sel) {
            Layout.Geo c = abs.get(g.map.getOrDefault(old, old));
            if (c == null) continue;
            if (c.x < box.x
                    || c.y < box.y
                    || c.x + c.w > box.x + box.w
                    || c.y + c.h > box.y + box.h) outside++;
        }
        check(
                "nothing sticks out of the layer that now clips it (" + outside + " does)",
                outside == 0);
        check(
                "the layer is no bigger than it needs to be (" + box.w + "x" + box.h + ")",
                box.w > 0 && box.h > 0 && box.w < 512 && box.h < 300);
    }

    /** Grouping is not a move: everything has to stay where it was on screen. */
    private static void wrappingKeepsEveryComponentWhereItWas() {
        TomlFile f = spread();
        List<Integer> sel = nonLayers(f);
        Map<Integer, Layout.Geo> was = absolute(f);

        Grouping.Result g = Grouping.wrap(f, sel, sel.get(0));
        Map<Integer, Layout.Geo> now = absolute(f);

        int worst = 0;
        for (Integer old : sel) {
            Layout.Geo a = was.get(old), b = now.get(g.map.getOrDefault(old, old));
            if (a == null || b == null) continue;
            worst = Math.max(worst, Math.abs(a.x - b.x) + Math.abs(a.y - b.y));
        }
        check("wrapping moves nothing on screen (worst " + worst + "px)", worst == 0);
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
