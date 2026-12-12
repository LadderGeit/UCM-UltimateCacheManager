package com.ucm.test;

import com.ucm.render.Renderer;
import com.ucm.toml.CompInfo;
import com.ucm.toml.Layout;
import com.ucm.toml.TomlFile;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks that every component a widget contains is actually reachable by the canvas renderer. Run
 * with:
 *
 * <p>java -cp out com.ucm.test.RenderWalkTests [folderOfRealWidgets]
 *
 * <p>The renderer walks the tree from the top level down. A widget can have components at {@code
 * parent = -1} sitting <em>beside</em> the root layer - title bars and close buttons usually live
 * there - and walking only the root layer's children loses all of them silently: nothing errors,
 * the pieces just never appear on the canvas. That is the regression these tests guard.
 */
public final class RenderWalkTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        siblingsOfTheRootAreReached();
        theirChildrenAreReachedToo();
        rootLayerItselfIsNotDrawn();
        widgetsWithoutARootLayerStillWalk();
        if (args.length > 0) everyComponentOfEveryRealWidgetIsReachable(new File(args[0]));

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /** A root layer #0, a sibling layer #2 at parent -1, and a child #3 in it. */
    private static TomlFile fixture(boolean withRoot) {
        StringBuilder t = new StringBuilder("root = 900\n");
        if (withRoot) t.append(block(0, -1, 0, 0, 512, 300, true));
        t.append(block(1, withRoot ? 0 : -1, 10, 10, 40, 40, false));
        t.append(block(2, -1, 6, 7, 500, 23, true));
        t.append(block(3, 2, 474, 1, 26, 23, false));
        return TomlFile.parse(t.toString());
    }

    private static String block(int id, int parent, int x, int y, int w, int h, boolean layer) {
        String s =
                "\n["
                        + id
                        + "]\nx = "
                        + x
                        + "\ny = "
                        + y
                        + "\nwidth = "
                        + w
                        + "\nheight = "
                        + h
                        + "\ncontent = 0\nparent = "
                        + parent
                        + "\n"
                        + "\n["
                        + id
                        + ".cs2]\nalign_x = \"Min\"\nalign_y = \"Min\"\n"
                        + "align_width = \"Abs\"\nalign_height = \"Abs\"\nactions = []\n";
        return s
                + (layer
                        ? "\n["
                                + id
                                + ".cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                                + "no_click_through = false\n"
                        : "\n["
                                + id
                                + ".cs2.Sprite]\nsprite = 297\ntexture = 0\ntilling = false\n"
                                + "opacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                                + "flipped_vertically = false\nflipped_horizontally = false\n");
    }

    /**
     * Ids the renderer visits. Calls the renderer's own entry point rather than a copy of it, so
     * changing the walk changes what this sees.
     */
    private static Set<Integer> reachable(TomlFile file) {
        Renderer.Scene s = Renderer.scene(file, null, null);
        Set<Integer> seen = new HashSet<>();
        for (CompInfo c : Renderer.topLevelDrawOrder(s)) descend(s, c.id, seen);
        return seen;
    }

    private static void descend(Renderer.Scene s, int id, Set<Integer> seen) {
        if (!seen.add(id)) return;
        for (CompInfo k : s.children.getOrDefault(id, Collections.emptyList())) {
            descend(s, k.id, seen);
        }
    }

    private static void siblingsOfTheRootAreReached() {
        Set<Integer> seen = reachable(fixture(true));
        check("sibling of the root layer is drawn", seen.contains(2));
        check("child of the root layer is drawn", seen.contains(1));
    }

    private static void theirChildrenAreReachedToo() {
        Set<Integer> seen = reachable(fixture(true));
        // This is the close-button case: two levels down from a top-level
        // sibling of the root.
        check("child of a top-level sibling is drawn", seen.contains(3));
    }

    private static void rootLayerItselfIsNotDrawn() {
        Set<Integer> seen = reachable(fixture(true));
        // The root layer IS the artboard; drawing it as a component would
        // paint a box over the whole widget.
        check("root layer is not drawn as a component", !seen.contains(0));
    }

    private static void widgetsWithoutARootLayerStillWalk() {
        Set<Integer> seen = reachable(fixture(false));
        check("no root layer: top level is drawn", seen.contains(1) && seen.contains(2));
        check("no root layer: nested is drawn", seen.contains(3));
    }

    /**
     * Across the real widgets: every component that is not the root, and not orphaned by a broken
     * parent reference, must be reachable.
     */
    private static void everyComponentOfEveryRealWidgetIsReachable(File dir) throws Exception {
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files == null || files.length == 0) {
            // No cache path given, or it holds no widgets. The synthetic cases
            // above still cover the walk, so this is a skip rather than a fail.
            System.out.println("  ..    no widgets under " + dir + " - skipped");
            return;
        }
        int tried = 0, bad = 0, missedTotal = 0;
        for (File file : files) {
            TomlFile f = TomlFile.parse(Files.readString(file.toPath()));
            if (f.blocks.isEmpty()) continue;
            tried++;
            Renderer.Scene s = Renderer.scene(f, null, null);
            Set<Integer> seen = reachable(f);
            int missed = 0;
            for (CompInfo i : Layout.comps(f)) {
                if (s.rootId != null && i.id == s.rootId) continue;
                if (!seen.contains(i.id)) missed++;
            }
            if (missed > 0) {
                bad++;
                missedTotal += missed;
                if (bad <= 3)
                    System.out.println("      " + file.getName() + ": " + missed + " unreachable");
            }
        }
        check(
                "every component reachable in all "
                        + tried
                        + " real widgets"
                        + (missedTotal > 0 ? " (" + missedTotal + " missed)" : ""),
                bad == 0);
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
