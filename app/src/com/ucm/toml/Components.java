package com.ucm.toml;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Creating and removing components inside an open widget.
 *
 * <p>A direct port of the web editor's structural tools (js/tools.js, js/browser.js and
 * js/edit.js). The block text these produce is byte-for-byte what the web editor writes, because
 * those shapes are the ones known to load in game - a component missing its {@code [n.cs2]}
 * section, or carrying a key the client does not expect, either renders wrong or is skipped
 * entirely, and neither failure says so.
 *
 * <p>The one deliberate omission is {@code remapEditorMeta}. The web editor keeps component
 * nicknames and mute flags in browser storage keyed by id, so renumbering has to carry them along;
 * this app has no such side table, and everything it shows comes back out of the file.
 */
public final class Components {

    /**
     * Where new components land. The first goes this far in from the parent's corner; later ones
     * step down and right so they never stack invisibly, wrapping after this many spots. Sprites
     * added together step by less, and one whose size is unknown is drawn at the web editor's
     * fallback size.
     */
    private static final class Spawn {
        static final int FIRST = 10, SPOTS = 12, STEP = 16, SPRITE_STEP = 14;
        static final int WIDTH = 120, TEXT_HEIGHT = 14, RECTANGLE_HEIGHT = 60, SPRITE_SIZE = 32;

        private Spawn() {}
    }

    /** Following parents up through deleted components stops after this many, in case of a loop. */
    private static final int MAX_NESTING = 500;

    private Components() {}

    /** The component types the add tools can create. */
    public enum Kind {
        TEXT("text"),
        RECTANGLE("rectangle"),
        LAYER("layer");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** What an add left behind, after ids were shuffled into canonical order. */
    public static final class Result {
        /** The new components, by their id *after* renumbering. */
        public final List<Integer> ids;

        /** True when renumbering moved existing components - worth warning about. */
        public final boolean renumbered;

        /**
         * Old id to new id for every component, after the canonical renumber.
         *
         * <p>Adding a component reshuffles ids, so anything the caller was holding on to - a
         * selection it means to act on next - has moved. Without this the caller has no way to find
         * it again.
         */
        public final Map<Integer, Integer> map;

        Result(List<Integer> ids, boolean renumbered) {
            this(ids, renumbered, Map.of());
        }

        Result(List<Integer> ids, boolean renumbered, Map<Integer, Integer> map) {
            this.map = map;
            this.ids = ids;
            this.renumbered = renumbered;
        }

        /** The last one added, which is the one to select. */
        public Integer primary() {
            return ids.isEmpty() ? null : ids.get(ids.size() - 1);
        }
    }

    // --- where a new component lands ---------------------------------------

    /**
     * The id a new component should get: the lowest one nothing is using, or one past the top when
     * the widget is packed solid.
     *
     * <p>Reusing a hole rather than always appending keeps ids dense without ever moving an
     * existing component, which is the whole point - server code addresses a widget's children by
     * id, so an id that shifts is a handler that breaks. A deleted component's id is the only one
     * it is safe to hand out, because nothing is wired to it any more.
     */
    public static int nextId(TomlFile file) {
        Set<Integer> used = new HashSet<>();
        int top = -1;
        for (TomlFile.Block b : file.blocks) {
            used.add(b.id);
            if (b.id > top) top = b.id;
        }
        for (int id = 0; id <= top; id++) if (!used.contains(id)) return id;
        return top + 1;
    }

    /**
     * Where a newly created component should land: inside the selected layer, beside a selected
     * non-layer (so, its own parent), or at the top level when nothing is selected.
     */
    public static int spawnParent(List<CompInfo> infos, Integer selected) {
        Map<Integer, CompInfo> infoById = Layout.byId(infos);
        int top = Layout.rootParentId(infoById);
        CompInfo me = selected == null ? null : infoById.get(selected);
        if (me == null) return top;
        if ("Layer".equals(me.kind) || "Layer1".equals(me.kind)) return me.id;
        return (me.parent != null && me.parent >= 0) ? me.parent : top;
    }

    /** Cascaded so new components never stack invisibly on top of each other. */
    public static int spawnSpot(List<CompInfo> infos, int parent) {
        int n = 0;
        for (CompInfo i : infos) if (i.parent != null && i.parent == parent) n++;
        return Spawn.FIRST + (n % Spawn.SPOTS) * Spawn.STEP;
    }

    // --- the blocks themselves ---------------------------------------------

    /** The geometry section every component starts with. */
    private static String head(int id, int x, int y, int w, int h, int parent) {
        return "\n["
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
    }

    public static String textBlock(int id, int parent, int spot) {
        return head(id, spot, spot, Spawn.WIDTH, Spawn.TEXT_HEIGHT, parent)
                + "\n["
                + id
                + ".cs2.Text]\nalignment_x = \"Min\"\nalignment_y = \"Center\"\n"
                + "font = 495\nline_height = 0\ntext = \"New text\"\nshadowed = true\n"
                + "color = -3305141\n";
    }

    public static String rectangleBlock(int id, int parent, int spot) {
        return head(id, spot, spot, Spawn.WIDTH, Spawn.RECTANGLE_HEIGHT, parent)
                + "\n["
                + id
                + ".cs2.Rectangle]\ncolor = 3355443\nfill = true\nopacity = 0\n";
    }

    public static String layerBlock(int id, int parent, int spot) {
        return head(id, spot, spot, 100, 100, parent)
                + "\n["
                + id
                + ".cs2.Layer]\nscroll_width = 0\nscroll_height = 0\n"
                + "no_click_through = false\n";
    }

    public static String spriteBlock(int id, int parent, int x, int y, int w, int h, int sprite) {
        return head(id, x, y, w, h, parent)
                + "\n["
                + id
                + ".cs2.Sprite]\nsprite = "
                + sprite
                + "\ntexture = 0\n"
                + "tilling = false\nopacity = 0\nborder_kind = 0\nshadow_color = 0\n"
                + "flipped_vertically = false\nflipped_horizontally = false\n";
    }

    public static String blockFor(Kind kind, int id, int parent, int spot) {
        switch (kind) {
            case TEXT:
                return textBlock(id, parent, spot);
            case RECTANGLE:
                return rectangleBlock(id, parent, spot);
            default:
                return layerBlock(id, parent, spot);
        }
    }

    // --- the add operations ------------------------------------------------

    /**
     * Adds one component of the given kind. The caller is expected to have taken an undo snapshot
     * first, the same way the web editor does.
     *
     * @param selected the currently selected component, or null
     */
    public static Result add(TomlFile file, Kind kind, Integer selected) {
        List<CompInfo> infos = Layout.comps(file);
        int parent = spawnParent(infos, selected);
        int spot = spawnSpot(infos, parent);
        int id = nextId(file);
        file.blocks.add(new TomlFile.Block(id, blockFor(kind, id, parent, spot)));
        return finish(file, List.of(id));
    }

    /** The parent an {@link #add} would use, for wording the toast beforehand. */
    public static int parentFor(TomlFile file, Integer selected) {
        return spawnParent(Layout.comps(file), selected);
    }

    /**
     * Adds one component per sprite, each at its sprite's natural size, stepping 14px down and
     * right so a multi-pick does not land in one pile.
     *
     * @param sprites sprite id, width, height - width and height 0 fall back to 32, which is what
     *     the web editor uses when a sprite will not load
     */
    public static Result addSprites(TomlFile file, Integer selected, List<int[]> sprites) {
        List<CompInfo> infos = Layout.comps(file);
        int parent = spawnParent(infos, selected);
        int off = spawnSpot(infos, parent) - Spawn.FIRST;
        List<Integer> added = new ArrayList<>();
        for (int[] s : sprites) {
            int w = s[1] > 0 ? s[1] : Spawn.SPRITE_SIZE;
            int h = s[2] > 0 ? s[2] : Spawn.SPRITE_SIZE;
            int id = nextId(file);
            file.blocks.add(
                    new TomlFile.Block(
                            id,
                            spriteBlock(
                                    id, parent, Spawn.FIRST + off, Spawn.FIRST + off, w, h, s[0])));
            added.add(id);
            off += Spawn.SPRITE_STEP;
        }
        return finish(file, added);
    }

    /**
     * Tidies the block order and reports the new components.
     *
     * <p>Deliberately does <em>not</em> renumber. Adding a component used to put the whole widget
     * back into tree order, which read nicely in the layer list and silently moved every id a
     * server handler was wired to. Ids are now left alone; {@link #renumberCanonical} is still
     * there for when the tree order genuinely matters, but it is a thing you ask for.
     */
    public static Result finish(TomlFile file, List<Integer> added) {
        file.blocks.sort(Comparator.comparingInt(b -> b.id));
        return new Result(new ArrayList<>(added), false, identityMap(file));
    }

    /**
     * Every component mapped to itself.
     *
     * <p>The id maps these operations hand back are documented as covering every component, and
     * callers index them directly rather than through {@code getOrDefault}. Now that nothing moves,
     * the honest answer is a full map that happens to be the identity - not an empty one.
     */
    static Map<Integer, Integer> identityMap(TomlFile file) {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        for (TomlFile.Block b : file.blocks) map.put(b.id, b.id);
        return map;
    }

    // --- deleting ------------------------------------------------------------

    /** What a delete would remove, worked out before anything is touched. */
    public static final class Deletion {
        /** Everything that goes: the targets plus their descendants. */
        public final List<Integer> doomed;

        /** How many surviving components will have their id changed. */
        public final int shifted;

        Deletion(List<Integer> doomed, int shifted) {
            this.doomed = doomed;
            this.shifted = shifted;
        }

        public int count() {
            return doomed.size();
        }
    }

    /**
     * Works out what deleting these would take with it, so the caller can say so before doing it.
     *
     * <p>Deleting a layer deletes what is inside it, and the ids above the gap close up - the
     * format wants them contiguous. Both are worth knowing in advance: the first because a layer's
     * children are not visible in the selection, the second because server handlers address
     * components by id.
     */
    public static Deletion planDelete(TomlFile file, Collection<Integer> targets) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, List<Integer>> childrenOf = childrenOf(infos);

        Set<Integer> doomed = new LinkedHashSet<>();
        for (Integer t : targets) collect(t, childrenOf, doomed);
        if (doomed.isEmpty()) return new Deletion(List.of(), 0);

        int lowest = Integer.MAX_VALUE;
        for (Integer d : doomed) lowest = Math.min(lowest, d);

        // Nothing shifts any more - the ids the delete frees are simply left
        // open for the next component to take.
        return new Deletion(new ArrayList<>(doomed), 0);
    }

    /**
     * Removes the planned components, leaving every survivor's id alone.
     *
     * <p>The gap is left open on purpose: closing it would move ids that server code is wired to.
     * {@link #nextId} hands the freed ids out again, so the numbering stays dense without anything
     * having to move.
     *
     * <p>A component whose parent was deleted is handed to the nearest surviving ancestor rather
     * than to the top level, so deleting a wrapper layer leaves its contents where they were on
     * screen instead of scattering them.
     *
     * <p>The caller is expected to have taken an undo snapshot.
     */
    public static void delete(TomlFile file, Deletion plan) {
        if (plan.doomed.isEmpty()) return;
        Set<Integer> doomed = new LinkedHashSet<>(plan.doomed);

        // Parents as they were, so an orphan can be walked up past ancestors
        // that are being deleted in the same pass.
        Map<Integer, Integer> wasParent = new HashMap<>();
        for (CompInfo i : Layout.comps(file)) wasParent.put(i.id, i.parent == null ? -1 : i.parent);

        List<TomlFile.Block> remaining = new ArrayList<>();
        for (TomlFile.Block b : file.blocks) if (!doomed.contains(b.id)) remaining.add(b);
        remaining.sort(Comparator.comparingInt(b -> b.id));

        // Ids are left exactly as they were; the only thing a delete can need
        // to rewrite is an orphan's parent.
        for (TomlFile.Block b : remaining) {
            Integer p = TomlFile.getInt(b.text, b.id, "", "parent");
            if (p == null || p < 0 || !doomed.contains(p)) continue;
            Integer up = wasParent.get(p);
            int guard = 0;
            while (up != null && up >= 0 && doomed.contains(up) && guard++ < MAX_NESTING) {
                up = wasParent.get(up);
            }
            int moved = (up == null || up < 0 || doomed.contains(up)) ? -1 : up;
            b.text = TomlFile.setRaw(b.text, b.id, "", "parent", String.valueOf(moved));
        }

        file.blocks.clear();
        file.blocks.addAll(remaining);
    }

    private static Map<Integer, List<Integer>> childrenOf(List<CompInfo> infos) {
        Map<Integer, CompInfo> infoById = Layout.byId(infos);
        Map<Integer, List<Integer>> childrenOf = new HashMap<>();
        for (CompInfo i : infos) {
            boolean parented =
                    i.parent != null
                            && i.parent >= 0
                            && infoById.containsKey(i.parent)
                            && i.parent != i.id;
            childrenOf.computeIfAbsent(parented ? i.parent : -1, k -> new ArrayList<>()).add(i.id);
        }
        for (List<Integer> kids : childrenOf.values()) Collections.sort(kids);
        return childrenOf;
    }

    private static void collect(int id, Map<Integer, List<Integer>> childrenOf, Set<Integer> into) {
        if (!into.add(id)) return;
        for (Integer kid : childrenOf.getOrDefault(id, List.of())) collect(kid, childrenOf, into);
    }

    // --- canonical ids ------------------------------------------------------

    /**
     * The old-id-to-new-id map {@link #renumberCanonical} would apply, worked out without touching
     * the file.
     *
     * <p>Lets a caller say how many components a renumber would move before asking whether to go
     * ahead.
     */
    public static Map<Integer, Integer> previewRenumber(TomlFile file) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, List<Integer>> childrenOf = childrenOf(infos);

        List<Integer> order = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        for (Integer root : childrenOf.getOrDefault(-1, List.of()))
            walk(root, childrenOf, seen, order);
        // Anything in a parent cycle is unreachable from a root, but still has
        // to keep a place - dropping it would delete components.
        for (CompInfo i : infos) walk(i.id, childrenOf, seen, order);

        Map<Integer, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < order.size(); i++) map.put(order.get(i), i);
        return map;
    }

    /**
     * Renumbers the whole widget into tree order: every parent before its children, siblings in
     * ascending id, starting at 0 with no gaps.
     *
     * <p>This is what keeps the layer list readable as you build, and it is also why adding a
     * component can move the ones already there. Ids are how server code addresses a widget's
     * children, so a shift means wired handlers need updating - the callers say so out loud when
     * {@link Result#renumbered} is set.
     *
     * @return old id to new id, for every component
     */
    public static Map<Integer, Integer> renumberCanonical(TomlFile file) {
        Map<Integer, Integer> map = previewRenumber(file);

        boolean canonical = true;
        for (Map.Entry<Integer, Integer> e : map.entrySet()) {
            if (!e.getKey().equals(e.getValue())) {
                canonical = false;
                break;
            }
        }
        if (canonical) return map;

        // Two passes with a placeholder marker. Renaming straight to the target
        // would let the next block's pass re-match an id another block still
        // holds, and quietly merge the two.
        int[] renamed = new int[file.blocks.size()];
        for (int k = 0; k < file.blocks.size(); k++) {
            TomlFile.Block b = file.blocks.get(k);
            Integer to = map.get(b.id);
            renamed[k] = to == null ? b.id : to;
            b.text = b.text.replaceAll("(?m)^\\[" + b.id + "(?=[\\.\\]])", "[ " + renamed[k]);
        }
        for (int k = 0; k < file.blocks.size(); k++) {
            TomlFile.Block b = file.blocks.get(k);
            b.text = b.text.replaceAll("(?m)^\\[ ", "[");
            b.id = renamed[k];
            Integer p = TomlFile.getInt(b.text, b.id, "", "parent");
            if (p != null && p >= 0 && map.containsKey(p) && !map.get(p).equals(p)) {
                b.text = TomlFile.setRaw(b.text, b.id, "", "parent", String.valueOf(map.get(p)));
            }
        }
        file.blocks.sort(Comparator.comparingInt(b -> b.id));
        return map;
    }

    private static void walk(
            int id,
            Map<Integer, List<Integer>> childrenOf,
            Set<Integer> seen,
            List<Integer> order) {
        if (!seen.add(id)) return;
        order.add(id);
        for (Integer kid : childrenOf.getOrDefault(id, List.of())) {
            walk(kid, childrenOf, seen, order);
        }
    }
}
