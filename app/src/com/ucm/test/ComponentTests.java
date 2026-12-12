package com.ucm.test;

import com.ucm.toml.CompInfo;
import com.ucm.toml.Components;
import com.ucm.toml.Layout;
import com.ucm.toml.TomlFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Adding components, against the web editor these were ported from.
 *
 * <p>The block text is checked byte-for-byte rather than by parsing it back. A component that
 * parses fine here can still be wrong in game - the client wants particular keys in a particular
 * shape, and the web editor's output is the version that is known to load. Comparing parsed values
 * would pass on text the game rejects, which is exactly the mistake the newDrops writer made.
 *
 * <p>Run: java -cp out com.ucm.test.ComponentTests
 */
public final class ComponentTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) {
        blockText();
        spawnPlacement();
        renumbering();
        adding();
        sprites();
        deleting();

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL  " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- the exact strings js/tools.js writes -------------------------------

    private static void blockText() {
        String head =
                "\n[7]\nx = 26\ny = 26\nwidth = %W%\nheight = %H%\n"
                        + "content = 0\nparent = 3\n"
                        + "\n[7.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n";

        eq(
                "a text block is byte-identical to the web editor's",
                head.replace("%W%", "120").replace("%H%", "14")
                        + "\n[7.cs2.Text]\nalignment_x = \"Min\"\nalignment_y = \"Center\"\n"
                        + "font = 495\nline_height = 0\ntext = \"New text\"\nshadowed = true\n"
                        + "color = -3305141\n",
                Components.textBlock(7, 3, 26));

        eq(
                "a rectangle block is byte-identical",
                head.replace("%W%", "120").replace("%H%", "60")
                        + "\n[7.cs2.Rectangle]\ncolor = 3355443\nfill = true\nopacity = 0\n",
                Components.rectangleBlock(7, 3, 26));

        eq(
                "a layer block is byte-identical",
                head.replace("%W%", "100").replace("%H%", "100")
                        + "\n[7.cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                        + "no_click_through = false\n",
                Components.layerBlock(7, 3, 26));

        eq(
                "a sprite block is byte-identical",
                "\n[7]\nx = 24\ny = 24\nwidth = 36\nheight = 32\ncontent = 0\nparent = 3\n"
                        + "\n[7.cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n"
                        + "\n[7.cs2.Sprite]\nsprite = 4595\ntexture = 0\n"
                        + "tilling = false\nopacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                        + "flipped_vertically = false\nflipped_horizontally = false\n",
                Components.spriteBlock(7, 3, 24, 24, 36, 32, 4595));

        // Every kind has to carry a [n.cs2] section - without it the client has
        // no alignment for the component and skips it.
        for (Components.Kind k : Components.Kind.values()) {
            TomlFile f = TomlFile.parse(Components.blockFor(k, 5, 0, 10));
            check(
                    "a new " + k.label() + " parses back as one component",
                    f.blocks.size() == 1 && f.blocks.get(0).id == 5);
            check(
                    "a new " + k.label() + " has its cs2 section",
                    TomlFile.hasSection(f.blocks.get(0).text, 5, ".cs2"));
        }
    }

    // --- where new components land ------------------------------------------

    private static void spawnPlacement() {
        // #0 a root layer, #1 a layer inside it, #2 and #3 text inside #0.
        TomlFile f = TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 0) + text(3, 0));
        List<CompInfo> infos = Layout.comps(f);

        check("nothing selected spawns at the top level", Components.spawnParent(infos, null) == 0);
        check(
                "a selected layer takes the new component inside it",
                Components.spawnParent(infos, 1) == 1);
        check(
                "a selected non-layer spawns beside itself, in its own parent",
                Components.spawnParent(infos, 2) == 0);
        check(
                "a selection that is not in the file falls back to the top level",
                Components.spawnParent(infos, 99) == 0);

        check(
                "the first child of an empty layer lands at 10",
                Components.spawnSpot(infos, 1) == 10);
        check("siblings cascade by 16", Components.spawnSpot(infos, 0) == 10 + 3 * 16);

        // Widgets with no root layer sit at -1, and new components must too.
        TomlFile flat = TomlFile.parse(text(0, -1) + text(1, -1));
        check(
                "a widget with no root layer spawns at -1",
                Components.spawnParent(Layout.comps(flat), null) == -1);

        check("the first id in an empty widget is 0", Components.nextId(new TomlFile()) == 0);
        check(
                "a packed widget appends past the highest, not the count",
                Components.nextId(TomlFile.parse(layer(0, -1) + text(1, 0) + text(2, 0))) == 3);
        check(
                "a hole is handed out before the top is extended",
                Components.nextId(TomlFile.parse(layer(0, -1) + text(9, 0))) == 1);
        check(
                "the lowest hole wins",
                Components.nextId(
                                TomlFile.parse(layer(0, -1) + text(1, 0) + text(4, 0) + text(6, 0)))
                        == 2);

        stableIds();
    }

    /**
     * The point of the free list: editing must never move an id that already exists, because server
     * code addresses a widget's children by id.
     */
    private static void stableIds() {
        TomlFile f = TomlFile.parse(layer(0, -1) + text(1, 0) + text(2, 0) + text(3, 0));

        Components.Result added = Components.add(f, Components.Kind.TEXT, 0);
        check(
                "adding appends rather than renumbering (#" + added.primary() + ")",
                added.primary() != null && added.primary() == 4);
        check("adding moved nothing", !added.renumbered);
        check(
                "the existing ids are all still there",
                ids(f).equals(java.util.List.of(0, 1, 2, 3, 4)));

        Components.Deletion plan = Components.planDelete(f, java.util.List.of(2));
        check("a delete reports nothing shifting", plan.shifted == 0);
        Components.delete(f, plan);
        check(
                "deleting leaves the survivors' ids alone",
                ids(f).equals(java.util.List.of(0, 1, 3, 4)));

        check("the freed id is what the next component takes", Components.nextId(f) == 2);
        Components.Result reused = Components.add(f, Components.Kind.TEXT, 0);
        check(
                "and it really takes it (#" + reused.primary() + ")",
                reused.primary() != null && reused.primary() == 2);
        check(
                "so the numbering closes up without anything moving",
                ids(f).equals(java.util.List.of(0, 1, 2, 3, 4)));
    }

    /** Every component id in the file, ascending. */
    private static java.util.List<Integer> ids(TomlFile f) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (TomlFile.Block b : f.blocks) out.add(b.id);
        java.util.Collections.sort(out);
        return out;
    }

    // --- canonical renumbering ----------------------------------------------

    private static void renumbering() {
        TomlFile canonical = TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 1));
        String before = canonical.serialize();
        Map<Integer, Integer> same = Components.renumberCanonical(canonical);
        check(
                "an already-canonical widget is left exactly as it was",
                canonical.serialize().equals(before));
        check(
                "and reports an identity map",
                same.get(0) == 0 && same.get(1) == 1 && same.get(2) == 2);

        // #5 is a layer at the top with #2 inside it; tree order is 0,5,2 -> 0,1,2
        TomlFile f = TomlFile.parse(layer(0, -1) + text(2, 5) + layer(5, 0));
        Map<Integer, Integer> map = Components.renumberCanonical(f);
        check("a child renumbers after its parent", map.get(5) == 1 && map.get(2) == 2);
        check(
                "blocks come out in id order",
                f.blocks.get(0).id == 0 && f.blocks.get(1).id == 1 && f.blocks.get(2).id == 2);

        TomlFile.Block child = f.block(2);
        check(
                "the child's parent was rewritten to the parent's new id",
                TomlFile.getInt(child.text, 2, "", "parent") == 1);
        check(
                "every section header of a renumbered block moved together",
                TomlFile.hasSection(f.block(1).text, 1, ".cs2")
                        && TomlFile.hasSection(f.block(1).text, 1, ".cs2.Layer"));
        check("no placeholder marker survived into the text", f.serialize().indexOf('\0') < 0);
        check("nothing was lost or duplicated", f.blocks.size() == 3);

        // A swap is the case a single-pass rename gets wrong: renaming 0->1
        // first would let the pass for the block that is still 1 re-match it.
        TomlFile swap = TomlFile.parse(text(1, -1) + layer(0, 1));
        Components.renumberCanonical(swap);
        check(
                "ids that swap places do not collide",
                swap.blocks.size() == 2
                        && swap.blocks.get(0).id == 0
                        && swap.blocks.get(1).id == 1);

        // A parent cycle cannot be walked from any root; the components still
        // have to survive, because renumbering must never delete anything.
        TomlFile cyclic = TomlFile.parse(layer(4, 5) + layer(5, 4));
        Components.renumberCanonical(cyclic);
        check("components in a parent cycle keep their place", cyclic.blocks.size() == 2);
    }

    // --- the add operations --------------------------------------------------

    private static void adding() {
        TomlFile f = TomlFile.parse(layer(0, -1) + layer(1, 0));
        Components.Result r = Components.add(f, Components.Kind.TEXT, 1);
        check(
                "adding inside a selected layer gives the next id",
                r.ids.equals(List.of(2)) && r.primary() == 2);
        check("nothing was renumbered, so no warning is due", !r.renumbered);
        check(
                "the new component is parented to the selected layer",
                TomlFile.getInt(f.block(2).text, 2, "", "parent") == 1);
        check(
                "and it is a text component",
                "Text".equals(Layout.byId(Layout.comps(f)).get(2).kind));

        // Adding into a layer that is not last used to push everything after it
        // down into tree order. It must not any more: the new component goes on
        // the end and the ones already there keep the ids handlers are wired to.
        TomlFile shift = TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 0));
        Components.Result s = Components.add(shift, Components.Kind.RECTANGLE, 1);
        check(
                "a component added inside an earlier layer still takes the free id",
                s.ids.equals(List.of(3)));
        check(
                "the component that used to be displaced kept its id",
                "Text".equals(Layout.byId(Layout.comps(shift)).get(2).kind));
        check("and nothing is reported as shifted", !s.renumbered);
        check(
                "the new one is inside the layer that was selected",
                TomlFile.getInt(shift.block(3).text, 3, "", "parent") == 1);

        check(
                "the file still round-trips through the parser",
                TomlFile.parse(shift.serialize()).serialize().equals(shift.serialize()));
    }

    private static void sprites() {
        TomlFile f = TomlFile.parse(layer(0, -1));
        Components.Result r =
                Components.addSprites(
                        f, null, List.of(new int[] {4595, 36, 32}, new int[] {800, 0, 0}));
        check("one component per picked sprite", r.ids.equals(List.of(1, 2)));

        check(
                "a sprite component is born at its sprite's real size",
                TomlFile.getInt(f.block(1).text, 1, "", "width") == 36
                        && TomlFile.getInt(f.block(1).text, 1, "", "height") == 32);
        check(
                "a sprite whose size is unknown falls back to 32",
                TomlFile.getInt(f.block(2).text, 2, "", "width") == 32);
        check(
                "multiple sprites step down and across so they do not stack",
                TomlFile.getInt(f.block(1).text, 1, "", "x") == 10
                        && TomlFile.getInt(f.block(2).text, 2, "", "x") == 24);
        check(
                "each carries its own sprite id",
                TomlFile.getInt(f.block(1).text, 1, ".cs2.Sprite", "sprite") == 4595
                        && TomlFile.getInt(f.block(2).text, 2, ".cs2.Sprite", "sprite") == 800);
    }

    // --- deleting -------------------------------------------------------------

    private static void deleting() {
        // #0 root, #1 a layer inside it, #2 text inside #1, #3 text inside #0.
        TomlFile f = TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 1) + text(3, 0));

        Components.Deletion leaf = Components.planDelete(f, List.of(3));
        check("deleting a leaf takes only itself", leaf.count() == 1);
        check("and nothing above it shifts, being the highest id", leaf.shifted == 0);

        Components.Deletion branch = Components.planDelete(f, List.of(1));
        check("deleting a layer takes its children with it", branch.count() == 2);
        check("nothing behind it has to move", branch.shifted == 0);

        Components.delete(f, branch);
        check("the layer and its child are gone", f.blocks.size() == 2);
        check(
                "the survivor keeps the id it had, leaving a gap",
                f.blocks.get(0).id == 0 && f.blocks.get(1).id == 3);
        Map<Integer, CompInfo> after = Layout.byId(Layout.comps(f));
        check("the survivor is the text that was #3", "Text".equals(after.get(3).kind));
        check("and it still hangs off the root", after.get(3).parent == 0);
        check("the gap it left is the next id handed out", Components.nextId(f) == 1);
        check(
                "the file still round-trips",
                TomlFile.parse(f.serialize()).serialize().equals(f.serialize()));

        // Deleting the root takes the whole widget, which is allowed - the web
        // editor lets #0 go too.
        TomlFile whole = TomlFile.parse(layer(0, -1) + text(1, 0) + text(2, 0));
        Components.delete(whole, Components.planDelete(whole, List.of(0)));
        check("deleting the root takes the whole tree", whole.blocks.isEmpty());

        // Deleting from the middle of a flat widget: everything above closes up
        // and every surviving parent reference has to follow.
        TomlFile flat =
                TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 0) + text(3, 0) + layer(4, 3));
        Components.Deletion mid = Components.planDelete(flat, List.of(2));
        check("only the targeted component goes", mid.count() == 1);
        check("nothing above it is reported as shifting", mid.shifted == 0);
        Components.delete(flat, mid);
        Map<Integer, CompInfo> moved = Layout.byId(Layout.comps(flat));
        check("#3 is still #3", moved.containsKey(3) && moved.size() == 4);
        check(
                "its child did not move either, and still points at it",
                moved.get(4) != null && moved.get(4).parent == 3);

        // Multiple targets at once, one of which is inside the other - the
        // overlap must not be counted or deleted twice.
        TomlFile both = TomlFile.parse(layer(0, -1) + layer(1, 0) + text(2, 1) + text(3, 0));
        Components.Deletion overlap = Components.planDelete(both, List.of(1, 2));
        check("a target already covered by another is not double counted", overlap.count() == 2);
        Components.delete(both, overlap);
        check("and the delete removes exactly those two", both.blocks.size() == 2);

        // The failure that renders as a blank canvas rather than as an error.
        for (TomlFile doc : new TomlFile[] {f, flat, both}) {
            Map<Integer, CompInfo> byId = Layout.byId(Layout.comps(doc));
            for (CompInfo c : byId.values()) {
                if (c.parent != null && c.parent >= 0 && !byId.containsKey(c.parent)) {
                    check("no parent reference dangles after a delete", false);
                    return;
                }
            }
        }
        check("no parent reference dangles after a delete", true);
    }

    // --- fixtures ------------------------------------------------------------

    private static String layer(int id, int parent) {
        return Components.layerBlock(id, parent, 10);
    }

    private static String text(int id, int parent) {
        return Components.textBlock(id, parent, 10);
    }

    private static void eq(String what, String expected, String actual) {
        if (expected.equals(actual)) {
            check(what, true);
            return;
        }
        check(what, false);
        System.out.println("        expected: " + expected.replace("\n", "\\n"));
        System.out.println("        actual:   " + actual.replace("\n", "\\n"));
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }
}
