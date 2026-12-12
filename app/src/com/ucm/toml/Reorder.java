package com.ucm.toml;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Changing draw order among siblings.
 *
 * <p>Draw order follows id order within a parent: a higher id is drawn in front. So "move up" is
 * not a property change, it is a renumber - the component swaps ids with the sibling it passes.
 * Ported from {@code moveComp()} and {@code placeRelative()} in the browser editor's edit.js.
 *
 * <p>Pure model work, no Swing, so the headless tests can drive it.
 */
public final class Reorder {

    private Reorder() {}

    /** Where to move a component among its siblings. */
    public enum Dir {
        /** Earlier sibling - lower id, drawn further behind. */
        UP,
        /** Later sibling - higher id, drawn further in front. */
        DOWN,
        TOP,
        BOTTOM
    }

    public static final class Result {
        /** The component's id after the move, or null when nothing moved. */
        public final Integer newId;

        public Result(Integer newId) {
            this.newId = newId;
        }

        public boolean moved() {
            return newId != null;
        }
    }

    /** Ids of everything sharing {@code id}'s parent, in ascending order. */
    public static List<Integer> siblingsOf(TomlFile file, int id) {
        List<CompInfo> infos = Layout.comps(file);
        CompInfo me = Layout.byId(infos).get(id);
        if (me == null) return List.of();
        List<Integer> out = new ArrayList<>();
        for (CompInfo i : infos) {
            boolean sameParent =
                    (i.parent == null ? -1 : i.parent) == (me.parent == null ? -1 : me.parent);
            if (sameParent) out.add(i.id);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    /** True when {@code id} can actually move that way - for greying out menus. */
    public static boolean canMove(TomlFile file, int id, Dir dir) {
        List<Integer> siblings = siblingsOf(file, id);
        int idx = siblings.indexOf(id);
        if (idx < 0) return false;
        switch (dir) {
            case UP:
            case TOP:
                return idx > 0;
            case DOWN:
            case BOTTOM:
                return idx < siblings.size() - 1;
            default:
                return false;
        }
    }

    /** Moves {@code id} among its siblings, then renumbers the widget into canonical tree order. */
    public static Result move(TomlFile file, int id, Dir dir) {
        List<Integer> siblings = siblingsOf(file, id);
        int idx = siblings.indexOf(id);
        if (idx < 0) return new Result(null);

        List<Integer> steps = new ArrayList<>();
        switch (dir) {
            case UP:
                if (idx > 0) steps.add(siblings.get(idx - 1));
                break;
            case DOWN:
                if (idx < siblings.size() - 1) steps.add(siblings.get(idx + 1));
                break;
            case TOP:
                for (int i = idx - 1; i >= 0; i--) steps.add(siblings.get(i));
                break;
            case BOTTOM:
                for (int i = idx + 1; i < siblings.size(); i++) steps.add(siblings.get(i));
                break;
        }
        if (steps.isEmpty()) return new Result(null);

        int cur = id;
        for (Integer other : steps) {
            swapIds(file, cur, other);
            cur = other;
        }
        // Only the swapped pair changes id. Following this with a canonical
        // renumber would tidy the whole widget and move ids nothing asked to
        // move, which is exactly what breaks wired server handlers.
        return new Result(cur);
    }

    /**
     * Places {@code dragId} immediately before or after {@code targetId}, moving it into the
     * target's parent first if it is not already there.
     *
     * <p>This is what a drop between two tree rows means.
     */
    public static Result placeRelative(TomlFile file, int dragId, int targetId, boolean after) {
        if (dragId == targetId) return new Result(null);
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        CompInfo target = byId.get(targetId);
        CompInfo drag = byId.get(dragId);
        if (target == null || drag == null) return new Result(null);

        Integer rootId = Layout.rootLayerId(byId);
        if (rootId != null && dragId == rootId) return new Result(null);

        int targetParent = target.parent == null ? -1 : target.parent;

        // Step 1: same parent as the target, keeping the on-screen position.
        // Reparent already handles the alignment-mode conversion, so this does
        // not repeat that maths.
        int workingDrag = dragId, workingTarget = targetId;
        int dragParent = drag.parent == null ? -1 : drag.parent;
        if (dragParent != targetParent) {
            if (!Reparent.check(file, List.of(dragId), targetParent).ok()) return new Result(null);
            Reparent.Result rr = Reparent.apply(file, List.of(dragId), targetParent);
            // The reparent renumbers, so both ids may have shifted underneath us.
            workingDrag = rr.map.getOrDefault(dragId, dragId);
            workingTarget = rr.map.getOrDefault(targetId, targetId);
        }

        // Step 2: swap along the sibling list until it sits beside the target.
        List<Integer> siblings = siblingsOf(file, workingDrag);
        int from = siblings.indexOf(workingDrag);
        int ti = siblings.indexOf(workingTarget);
        if (from < 0 || ti < 0) return new Result(workingDrag);

        List<Integer> steps = new ArrayList<>();
        if (!after) {
            if (from < ti) steps.addAll(siblings.subList(from + 1, ti));
            else if (from > ti) {
                steps.addAll(siblings.subList(ti, from));
                reverse(steps);
            }
        } else {
            if (from < ti) steps.addAll(siblings.subList(from + 1, ti + 1));
            else if (from > ti) {
                steps.addAll(siblings.subList(ti + 1, from));
                reverse(steps);
            }
        }

        int cur = workingDrag;
        for (Integer other : steps) {
            swapIds(file, cur, other);
            cur = other;
        }
        // Only the swapped pair changes id. Following this with a canonical
        // renumber would tidy the whole widget and move ids nothing asked to
        // move, which is exactly what breaks wired server handlers.
        return new Result(cur);
    }

    private static void reverse(List<Integer> list) {
        for (int i = 0, j = list.size() - 1; i < j; i++, j--) {
            Integer tmp = list.get(i);
            list.set(i, list.get(j));
            list.set(j, tmp);
        }
    }

    /**
     * Swaps two component ids, rewriting both their section headers and any {@code parent} key that
     * pointed at either of them.
     *
     * <p>Each block only ever contains its own id's sections, so renaming a block's headers in
     * place cannot collide with the other block's.
     */
    public static void swapIds(TomlFile file, int a, int b) {
        if (a == b) return;
        for (TomlFile.Block blk : file.blocks) {
            if (blk.id != a && blk.id != b) continue;
            int nid = blk.id == a ? b : a;
            blk.text = blk.text.replaceAll("(?m)^\\[" + blk.id + "(?=[\\.\\]])", "[" + nid);
            blk.id = nid;
        }
        for (TomlFile.Block blk : file.blocks) {
            Integer p = TomlFile.getInt(blk.text, blk.id, "", "parent");
            if (p == null) continue;
            if (p == a)
                blk.text = TomlFile.setRaw(blk.text, blk.id, "", "parent", String.valueOf(b));
            else if (p == b)
                blk.text = TomlFile.setRaw(blk.text, blk.id, "", "parent", String.valueOf(a));
        }
        file.blocks.sort(Comparator.comparingInt(x -> x.id));
    }
}
