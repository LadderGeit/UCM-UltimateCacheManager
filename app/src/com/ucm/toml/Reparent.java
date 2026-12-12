package com.ucm.toml;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moving components between layers.
 *
 * <p>Ported from {@code reparentSelection()} in the browser editor's edit.js. Pure model work, no
 * Swing, so the headless tests can drive it.
 *
 * <p>The subtle part is that a component's stored x/y are relative to its parent <em>and</em>
 * expressed through its alignment mode. Moving it into a different layer therefore has to recompute
 * those raw numbers, or the component jumps on screen. Absolute positions are measured before the
 * move and converted back afterwards via {@link EditSession#rawFor}.
 */
public final class Reparent {

    private Reparent() {}

    /** Why a move was refused, or {@link #OK}. */
    public static final class Check {
        public static final Check OK = new Check(null);

        /** Null when the move is allowed. */
        public final String problem;

        Check(String problem) {
            this.problem = problem;
        }

        public boolean ok() {
            return problem == null;
        }
    }

    public static final class Result {
        /** Old id to new id after the canonical renumber. */
        public final Map<Integer, Integer> map;

        /** How many components actually moved. */
        public final int moved;

        /** True when the renumber shifted ids that were already there. */
        public final boolean renumbered;

        Result(Map<Integer, Integer> map, int moved, boolean renumbered) {
            this.map = map;
            this.moved = moved;
            this.renumbered = renumbered;
        }
    }

    /**
     * Whether {@code ids} may be moved into {@code targetParent}.
     *
     * @param targetParent a layer's id, or -1 for the top level
     */
    public static Check check(TomlFile file, Collection<Integer> ids, int targetParent) {
        return check(Layout.byId(Layout.comps(file)), ids, targetParent);
    }

    /**
     * The same check against an already-parsed widget.
     *
     * <p>Asking "which layers could this go into?" means one check per layer, and parsing the file
     * inside each one made the layers tree's right-click menu take five seconds on a 731-component
     * widget - 236 layers times a 14ms parse. The caller parses once and passes it in.
     */
    public static Check check(
            Map<Integer, CompInfo> byId, Collection<Integer> ids, int targetParent) {
        if (targetParent >= 0) {
            CompInfo t = byId.get(targetParent);
            if (t == null) return new Check("There is no component #" + targetParent + ".");
            // Only layers clip and contain children; dropping into a sprite or
            // a text component would produce a file the client cannot lay out.
            if (!"Layer".equals(t.kind) && !"Layer1".equals(t.kind)) {
                return new Check("#" + targetParent + " is a " + t.kind + ", not a layer.");
            }
        }

        Integer rootId = Layout.rootLayerId(byId);
        for (Integer id : ids) {
            if (rootId != null && id.equals(rootId)) {
                return new Check("#" + id + " is the widget root - it cannot be moved.");
            }
            if (id == targetParent) {
                return new Check("A component cannot be its own parent.");
            }
            // A component may not move inside its own subtree: that detaches
            // the whole branch from the tree and the client would never draw it.
            if (inSubtree(byId, targetParent, id)) {
                return new Check("Cannot move #" + id + " into its own subtree.");
            }
        }
        return Check.OK;
    }

    /**
     * Moves {@code ids} into {@code targetParent}, keeping every component where it appears on
     * screen, then renumbers into canonical tree order.
     *
     * <p>Call {@link #check} first; this assumes the move is legal.
     */
    public static Result apply(TomlFile file, Collection<Integer> ids, int targetParent) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        // No size override: reparenting must measure against the same canvas
        // the editor is drawing, not a preview frame of its own.
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Map<Integer, Layout.Geo> abs = Layout.absoluteGeo(infos, byId, geo);
        Integer rootId = Layout.rootLayerId(byId);

        // Only the outermost of a nested selection moves; a child carried
        // along by its parent must not be shifted a second time.
        Set<Integer> roots = selectionRoots(byId, ids);

        int moved = 0;
        for (Integer id : roots) {
            if (rootId != null && id.equals(rootId)) continue;
            CompInfo info = byId.get(id);
            TomlFile.Block b = file.block(id);
            if (info == null || b == null) continue;

            Layout.Geo self = abs.get(id);
            Layout.Geo pAbs = targetParent >= 0 ? abs.get(targetParent) : null;
            Layout.Geo pGeo = targetParent >= 0 ? geo.get(targetParent) : null;
            int pX = pAbs == null ? 0 : pAbs.x;
            int pY = pAbs == null ? 0 : pAbs.y;
            int pW = pGeo == null ? cs.w : pGeo.w;
            int pH = pGeo == null ? cs.h : pGeo.h;
            // The component's own size can depend on its parent's (alignment
            // modes Minus and Ths are relative), so it must be measured
            // against the NEW parent. Using the size it had in the old one
            // puts anything centred or right-aligned in the wrong place - the
            // browser editor gets this wrong, which is why a centred Text in
            // 882.toml jumps when moved.
            int selfW = Layout.layoutSize(info.w, info.alignW, pW);
            int selfH = Layout.layoutSize(info.h, info.alignH, pH);

            b.text = TomlFile.setRaw(b.text, id, "", "parent", String.valueOf(targetParent));
            if (self != null) {
                b.text =
                        TomlFile.setRaw(
                                b.text,
                                id,
                                "",
                                "x",
                                String.valueOf(
                                        EditSession.rawFor(info.alignX, self.x - pX, pW, selfW)));
                b.text =
                        TomlFile.setRaw(
                                b.text,
                                id,
                                "",
                                "y",
                                String.valueOf(
                                        EditSession.rawFor(info.alignY, self.y - pY, pH, selfH)));
            }
            moved++;
        }

        // Reparenting rewrites a parent key and nothing else. It used to be
        // followed by a canonical renumber to put the tree back in order, which
        // moved ids that server handlers are wired to for no reason the move
        // itself required. Ids stay put; Edit > Renumber ids is there when the
        // tree order genuinely matters.
        return new Result(Components.identityMap(file), moved, false);
    }

    /**
     * The outermost members of a selection: any id whose ancestor is also selected is dropped,
     * because moving the ancestor already carries it.
     */
    public static Set<Integer> selectionRoots(
            Map<Integer, CompInfo> byId, Collection<Integer> ids) {
        Set<Integer> set = new HashSet<>(ids);
        Set<Integer> roots = new LinkedHashSet<>();
        for (Integer id : ids) {
            boolean covered = false;
            CompInfo cur = byId.get(id);
            Set<Integer> seen = new HashSet<>();
            while (cur != null && cur.parent != null && cur.parent >= 0 && seen.add(cur.id)) {
                if (set.contains(cur.parent)) {
                    covered = true;
                    break;
                }
                cur = byId.get(cur.parent);
            }
            if (!covered) roots.add(id);
        }
        return roots;
    }

    /** True when {@code id} is {@code rootId} or sits somewhere beneath it. */
    private static boolean inSubtree(Map<Integer, CompInfo> byId, int id, int rootId) {
        if (id == rootId) return true;
        CompInfo cur = byId.get(id);
        Set<Integer> seen = new HashSet<>();
        while (cur != null && cur.parent != null && cur.parent >= 0 && seen.add(cur.id)) {
            if (cur.parent == rootId) return true;
            cur = byId.get(cur.parent);
        }
        return false;
    }

    /** Ids of every layer in the widget, for a "move into…" menu. */
    public static List<Integer> layerIds(TomlFile file) {
        List<Integer> out = new ArrayList<>();
        for (CompInfo i : Layout.comps(file)) {
            if ("Layer".equals(i.kind) || "Layer1".equals(i.kind)) out.add(i.id);
        }
        return out;
    }
}
