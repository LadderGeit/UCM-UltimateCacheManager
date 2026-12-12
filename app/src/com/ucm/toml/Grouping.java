package com.ucm.toml;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Wrapping a selection in a new layer - the group gesture.
 *
 * <p>Pure model work, no Swing, so the headless tests can drive it.
 *
 * <p>The order of operations is the whole content of this class, because <em>layers clip their
 * children</em>. A new layer is born at a default size, and anything that falls outside it after
 * being moved in stops being drawn - so the layer is sized around the selection <em>before</em>
 * anything is moved, and only then does the reparent run and measure each component's new offset
 * against the box the layer actually ended up with.
 */
public final class Grouping {

    private Grouping() {}

    public static final class Result {
        /** The new layer's id, after every renumber, or null when nothing happened. */
        public final Integer layer;

        /** How many components ended up inside it. */
        public final int packed;

        /** Old id to new id across the whole operation, for callers holding ids. */
        public final Map<Integer, Integer> map;

        /**
         * The same thing an ordinary add reports, so the caller can feed it to whatever it already
         * uses to redraw and announce a new component.
         */
        public final Components.Result added;

        Result(Integer layer, int packed, Map<Integer, Integer> map, boolean renumbered) {
            this.layer = layer;
            this.packed = packed;
            this.map = map;
            this.added =
                    new Components.Result(
                            layer == null ? List.of() : List.of(layer), renumbered, map);
        }

        public boolean ok() {
            return layer != null;
        }
    }

    /**
     * Adds a layer and moves {@code ids} into it.
     *
     * <p>The caller is expected to have taken an undo snapshot, and to have reduced the selection
     * to its outermost members - a child already travels with its parent.
     *
     * @param ids what to wrap; empty just adds an empty layer
     * @param selected where a plain "add layer" would have put it
     */
    public static Result wrap(TomlFile file, Collection<Integer> ids, Integer selected) {
        Components.Result added = Components.add(file, Components.Kind.LAYER, selected);
        if (added.ids.isEmpty()) return new Result(null, 0, Map.of(), false);

        int layer = added.ids.get(0);
        Map<Integer, Integer> map = new java.util.LinkedHashMap<>(added.map);

        List<Integer> moving = new ArrayList<>();
        for (Integer id : ids) {
            int now = map.getOrDefault(id, id);
            if (now != layer) moving.add(now);
        }
        if (moving.isEmpty() || !Reparent.check(file, moving, layer).ok()) {
            return new Result(layer, 0, map, added.renumbered);
        }

        fitAround(file, layer, moving);
        Reparent.Result moved = Reparent.apply(file, moving, layer);

        // Neither the add nor the reparent moves ids any more, so both maps are
        // normally empty. Composed anyway rather than assumed away: a caller
        // that renumbers between the two would otherwise get stale ids back.
        for (Map.Entry<Integer, Integer> e : map.entrySet()) {
            e.setValue(moved.map.getOrDefault(e.getValue(), e.getValue()));
        }
        for (Map.Entry<Integer, Integer> e : moved.map.entrySet()) {
            map.putIfAbsent(e.getKey(), e.getValue());
        }
        return new Result(
                moved.map.getOrDefault(layer, layer),
                moving.size(),
                map,
                added.renumbered || moved.renumbered);
    }

    /** Sizes and positions {@code layer} to cover exactly what it is about to hold. */
    private static void fitAround(TomlFile file, int layer, List<Integer> ids) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Map<Integer, Layout.Geo> abs = Layout.absoluteGeo(infos, byId, geo);

        int x1 = Integer.MAX_VALUE, y1 = Integer.MAX_VALUE;
        int x2 = Integer.MIN_VALUE, y2 = Integer.MIN_VALUE;
        for (Integer id : ids) {
            Layout.Geo g = abs.get(id);
            if (g == null) continue;
            x1 = Math.min(x1, g.x);
            y1 = Math.min(y1, g.y);
            x2 = Math.max(x2, g.x + g.w);
            y2 = Math.max(y2, g.y + g.h);
        }
        if (x1 > x2 || y1 > y2) return; // nothing measurable

        CompInfo info = byId.get(layer);
        TomlFile.Block b = file.block(layer);
        if (info == null || b == null) return;

        int p = info.parent == null ? -1 : info.parent;
        Layout.Geo pAbs = p >= 0 ? abs.get(p) : null;
        Layout.Geo pGeo = p >= 0 ? geo.get(p) : null;
        int px = pAbs == null ? 0 : pAbs.x, py = pAbs == null ? 0 : pAbs.y;
        int pw = pGeo == null ? cs.w : pGeo.w, ph = pGeo == null ? cs.h : pGeo.h;

        // "width" and "height" are the keys CompInfo reads. setRaw inserts a key
        // it cannot find rather than failing, so a wrong name here writes a line
        // nothing will ever read and leaves the layer at its default size.
        b.text = TomlFile.setRaw(b.text, layer, "", "width", String.valueOf(x2 - x1));
        b.text = TomlFile.setRaw(b.text, layer, "", "height", String.valueOf(y2 - y1));
        b.text =
                TomlFile.setRaw(
                        b.text,
                        layer,
                        "",
                        "x",
                        String.valueOf(EditSession.rawFor(info.alignX, x1 - px, pw, x2 - x1)));
        b.text =
                TomlFile.setRaw(
                        b.text,
                        layer,
                        "",
                        "y",
                        String.valueOf(EditSession.rawFor(info.alignY, y1 - py, ph, y2 - y1)));
    }
}
