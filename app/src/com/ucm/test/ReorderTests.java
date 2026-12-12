package com.ucm.test;

import com.ucm.toml.CompInfo;
import com.ucm.toml.Layout;
import com.ucm.toml.Reorder;
import com.ucm.toml.TomlFile;
import com.ucm.toml.WidgetTemplates;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Headless checks for sibling draw order. Run with:
 *
 * <p>java -cp out com.ucm.test.ReorderTests [folderOfRealWidgets]
 *
 * <p>Draw order follows id order within a parent, so every move here is a renumber. The invariants
 * that matter: the component count never changes, the parent/child structure never changes, and no
 * component's on-screen geometry changes - only which of two overlapping things is on top.
 */
public final class ReorderTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        movesUpAndDown();
        clampsAtTheEnds();
        topAndBottom();
        swapIdsIsItsOwnInverse();
        swapIdsRewritesChildParents();
        placeRelativeBeforeAndAfter();
        placeRelativeAcrossLayersKeepsPosition();
        File real = TestArgs.folder(args);
        if (real != null) realWidgetsSurviveEveryMove(real);

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /** Root #0 with three sprite children #1 #2 #3, plus a second layer #4. */
    private static TomlFile fixture() {
        StringBuilder t = new StringBuilder(WidgetTemplates.blankRoot(900));
        for (int i = 1; i <= 3; i++) {
            t.append("\n[")
                    .append(i)
                    .append("]\nx = ")
                    .append(i * 10)
                    .append("\ny = 5\nwidth = 20\nheight = 20\ncontent = 0\nparent = 0\n")
                    .append("\n[")
                    .append(i)
                    .append(".cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n")
                    .append("align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n")
                    .append("\n[")
                    .append(i)
                    .append(".cs2.Sprite]\nsprite = 29")
                    .append(i)
                    .append("\ntexture = 0\ntilling = false\nopacity = 0\n")
                    .append("border_kind = 0\nshadow_color = 0\n")
                    .append("flipped_vertically = false\nflipped_horizontally = false\n");
        }
        t.append("\n[4]\nx = 100\ny = 100\nwidth = 150\nheight = 80\n")
                .append("content = 0\nparent = 0\n")
                .append("\n[4.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n")
                .append("align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n")
                .append("\n[4.cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n")
                .append("no_click_through = false\n");
        return TomlFile.parse(t.toString());
    }

    private static void movesUpAndDown() {
        TomlFile f = fixture();
        Reorder.Result r = Reorder.move(f, 2, Reorder.Dir.UP);
        // #2 swaps with #1, so it becomes #1 and is drawn further behind.
        check("move up: reports the new id", r.moved() && r.newId == 1);
        check("move up: component count unchanged", f.blocks.size() == 5);

        TomlFile g = fixture();
        Reorder.Result d = Reorder.move(g, 2, Reorder.Dir.DOWN);
        check("move down: reports the new id", d.moved() && d.newId == 3);
    }

    private static void clampsAtTheEnds() {
        TomlFile f = fixture();
        check("cannot move the first sibling up", !Reorder.canMove(f, 1, Reorder.Dir.UP));
        check("up at the top is a no-op", !Reorder.move(f, 1, Reorder.Dir.UP).moved());
        check("cannot move the last sibling down", !Reorder.canMove(f, 4, Reorder.Dir.DOWN));
        check("down at the bottom is a no-op", !Reorder.move(f, 4, Reorder.Dir.DOWN).moved());
    }

    private static void topAndBottom() {
        TomlFile f = fixture();
        Reorder.Result r = Reorder.move(f, 3, Reorder.Dir.TOP);
        check("to top: becomes the first sibling", r.moved() && r.newId == 1);

        TomlFile g = fixture();
        Reorder.Result b = Reorder.move(g, 1, Reorder.Dir.BOTTOM);
        check("to bottom: becomes the last sibling", b.moved() && b.newId == 4);
    }

    private static void swapIdsIsItsOwnInverse() {
        TomlFile f = fixture();
        String before = f.serialize();
        Reorder.swapIds(f, 1, 3);
        check("swap changes the file", !f.serialize().equals(before));
        Reorder.swapIds(f, 1, 3);
        check("swapping back restores it byte-for-byte", f.serialize().equals(before));
    }

    private static void swapIdsRewritesChildParents() {
        TomlFile f = fixture();
        Reorder.swapIds(f, 0, 4); // the root layer and the other layer trade ids
        // Everything that pointed at #0 must now point at #4, or the tree breaks.
        Map<Integer, Integer> parents = new LinkedHashMap<>();
        for (CompInfo i : Layout.comps(f)) parents.put(i.id, i.parent == null ? -1 : i.parent);
        boolean ok = true;
        for (Map.Entry<Integer, Integer> e : parents.entrySet()) {
            if (e.getKey() == 4) continue; // the old root, now #4
            if (e.getKey() == 0) continue; // the old layer, now #0
            if (e.getValue() != 4) ok = false; // children follow the root
        }
        check("swap rewrites child parent references", ok);
    }

    private static void placeRelativeBeforeAndAfter() {
        TomlFile f = fixture();
        Reorder.Result r = Reorder.placeRelative(f, 3, 1, false);
        check("place before: takes the target's slot", r.moved() && r.newId == 1);

        TomlFile g = fixture();
        Reorder.Result a = Reorder.placeRelative(g, 1, 3, true);
        check("place after: lands just past the target", a.moved() && a.newId == 3);
    }

    private static void placeRelativeAcrossLayersKeepsPosition() {
        TomlFile f = fixture();
        // Move #1 into layer #4 first so the sprite has a sibling in there.
        com.ucm.toml.Reparent.apply(f, List.of(1), 4);
        int[] before = absoluteOf(f, idOfSprite(f, 291));
        Reorder.Result r = Reorder.placeRelative(f, idOfSprite(f, 292), idOfSprite(f, 291), true);
        check("place across layers: moved", r.moved());
        int[] after = absoluteOf(f, idOfSprite(f, 291));
        // Reordering must not shift anything on screen - only draw order.
        check(
                "place across layers: untouched sibling stays put",
                before != null && after != null && before[0] == after[0] && before[1] == after[1]);
    }

    /** Finds a component by its sprite id, since plain ids shift as we renumber. */
    private static Integer idOfSprite(TomlFile f, int spriteId) {
        for (CompInfo i : Layout.comps(f)) {
            if (i.sprite != null && i.sprite == spriteId) return i.id;
        }
        return null;
    }

    private static int[] absoluteOf(TomlFile f, Integer id) {
        if (id == null) return null;
        List<CompInfo> infos = Layout.comps(f);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Layout.Geo g = Layout.absoluteGeo(infos, byId, geo).get(id);
        return g == null ? null : new int[] {g.x, g.y};
    }

    /**
     * The real check: in every widget, move something up and back down and confirm the file is
     * byte-identical. A renumber that loses a component, or rewrites a parent wrongly, cannot
     * survive that.
     */
    private static void realWidgetsSurviveEveryMove(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            check("real widgets: found some in " + dir, false);
            return;
        }
        int tried = 0, lost = 0, notRestored = 0;
        for (File file : files) {
            String original = Files.readString(file.toPath());
            TomlFile f = TomlFile.parse(original);
            int count = f.blocks.size();

            Integer victim = null;
            for (CompInfo i : Layout.comps(f)) {
                if (Reorder.canMove(f, i.id, Reorder.Dir.DOWN)
                        && Reorder.canMove(f, i.id, Reorder.Dir.UP)) {
                    victim = i.id;
                    break;
                }
            }
            if (victim == null) continue;
            tried++;

            Reorder.Result down = Reorder.move(f, victim, Reorder.Dir.DOWN);
            if (f.blocks.size() != count) {
                lost++;
                continue;
            }
            Reorder.move(f, down.newId, Reorder.Dir.UP);
            if (f.blocks.size() != count) {
                lost++;
                continue;
            }

            // Only meaningful for widgets already in canonical order, which the
            // renumber leaves alone; the rest legitimately come back different.
            TomlFile fresh = TomlFile.parse(original);
            com.ucm.toml.Components.renumberCanonical(fresh);
            if (fresh.serialize().equals(original) && !f.serialize().equals(original)) {
                notRestored++;
                if (notRestored <= 3) System.out.println("      not restored: " + file.getName());
            }
        }
        check("no components lost across " + tried + " real widgets", lost == 0);
        check("down-then-up restores the file byte-for-byte", notRestored == 0);
    }

    // --- harness -----------------------------------------------------------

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
