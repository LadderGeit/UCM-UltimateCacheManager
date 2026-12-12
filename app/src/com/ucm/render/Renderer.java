package com.ucm.render;

import com.ucm.toml.CompInfo;
import com.ucm.toml.Layout;
import com.ucm.toml.TomlFile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the Interface Editor's artboard draws: every component laid out, and the order they are
 * drawn in. The drawing itself is the page's ({@code ifacecanvas.js}); this is the part the engine
 * needs to answer for it, and that the headless tests walk.
 *
 * <p>Up to 0.6 it also painted the widget onto a Graphics2D for the Swing editor, which went in
 * 0.7.0.
 */
public final class Renderer {

    /** A component's parent when it has none of its own: it sits at the top level. */
    private static final int TOP_LEVEL = -1;

    private Renderer() {}

    /** Everything the artboard needs, computed once per file change. */
    public static final class Scene {
        public List<CompInfo> infos;
        public Map<Integer, CompInfo> byId;
        public Layout.CanvasSize canvas;
        public Map<Integer, Layout.Geo> geo;
        public Map<Integer, Layout.Geo> abs;
        public Map<Integer, List<CompInfo>> children;
        public Integer rootId;
    }

    public static Scene scene(TomlFile file, Integer overrideW, Integer overrideH) {
        Scene s = new Scene();
        s.infos = Layout.comps(file);
        s.byId = Layout.byId(s.infos);
        s.canvas = Layout.canvasSizeFor(s.infos, s.byId, overrideW, overrideH);
        s.geo = Layout.layoutAll(s.infos, s.byId, s.canvas.w, s.canvas.h);
        s.abs = Layout.absoluteGeo(s.infos, s.byId, s.geo);
        s.rootId = Layout.rootLayerId(s.byId);
        s.children = buildChildren(s.infos, s.byId);
        return s;
    }

    /** parent id (or {@link #TOP_LEVEL}) -> its children, in id order. */
    static Map<Integer, List<CompInfo>> buildChildren(
            List<CompInfo> infos, Map<Integer, CompInfo> byId) {
        Map<Integer, List<CompInfo>> children = new HashMap<>();
        for (CompInfo i : infos) {
            int p =
                    (i.parent != null
                                    && i.parent >= 0
                                    && byId.containsKey(i.parent)
                                    && i.parent != i.id)
                            ? i.parent
                            : TOP_LEVEL;
            children.computeIfAbsent(p, k -> new ArrayList<>()).add(i);
        }
        for (List<CompInfo> l : children.values()) l.sort((a, b) -> Integer.compare(a.id, b.id));
        return children;
    }

    /**
     * What the canvas draws at the outermost level, in draw order.
     *
     * <p>The root layer IS the artboard, so it is never drawn as a component - but its siblings at
     * {@code parent = -1} are real components and must be. Title bars, close buttons and tab
     * headers live there. The two groups share one draw order, by id, exactly as the client draws
     * them.
     *
     * <p>Public so the headless tests can walk precisely what the renderer walks: an earlier
     * version visited only the root layer's children, which silently dropped every top-level
     * sibling and everything inside it - nothing errored, the pieces just never appeared.
     */
    public static List<CompInfo> topLevelDrawOrder(Scene s) {
        List<CompInfo> top = new ArrayList<>();
        for (CompInfo c : s.children.getOrDefault(TOP_LEVEL, Collections.emptyList())) {
            if (s.rootId != null && c.id == s.rootId) {
                top.addAll(s.children.getOrDefault(s.rootId, Collections.emptyList()));
            } else {
                top.add(c);
            }
        }
        top.sort((a, b) -> Integer.compare(a.id, b.id));
        return top;
    }
}
