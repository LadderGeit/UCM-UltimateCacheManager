package com.ucm.toml;

import com.ucm.FileNames;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The engine's layout model, ported from {@code js/layout.js}.
 *
 * <p>Sizes are resolved first, then positions, both relative to the parent's box. The alignment
 * modes come from the cache format:
 *
 * <ul>
 *   <li>size: {@code Abs} (raw px), {@code Minus} (parent minus raw), {@code AbsThs} (raw/16384 of
 *       the parent)
 *   <li>position: {@code Min} / {@code Center} / {@code Max}, each optionally suffixed {@code Ths}
 *       to read the raw value as sixteen-thousandths of the parent
 * </ul>
 *
 * <p>All arithmetic is done in floating point before rounding, exactly as the JavaScript does -
 * integer division here would silently disagree with the client. Java's {@code Math.round} rounds
 * halves toward positive infinity, which matches JavaScript's {@code Math.round}.
 */
public final class Layout {

    /** Sixteen-thousandths: a full parent span is this many units. */
    public static final int THS = 16384;

    /** An alignment mode ending in this is in sixteen-thousandths of the parent (THS). */
    private static final String THS_SUFFIX = "Ths";

    /**
     * The fixed-mode game screen, which is where a main-screen interface opens. A root with no
     * fixed size is previewed in it, and a new interface starts at it. This was 512x300, a number
     * carried over from the web editor that matches nothing in the client, and an interface built
     * for the real screen (the Well of Goodwill, 512x334) hung 34 pixels off the bottom of the
     * artboard.
     */
    public static final int SCREEN_W = 512, SCREEN_H = 334;

    /** A canvas sized to its components keeps this margin and is never smaller than this. */
    private static final int CANVAS_MARGIN = 8, MIN_CANVAS_W = 120, MIN_CANVAS_H = 80;

    private Layout() {}

    /** A resolved box. x/y are relative to the parent's content box. */
    public static final class Geo {
        public final int x, y, w, h;

        public Geo(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        @Override
        public String toString() {
            return x + "," + y + "," + w + "," + h;
        }
    }

    /** Canvas size, and whether it came from a real root layer or a preview frame. */
    public static final class CanvasSize {
        public final int w, h;
        public final boolean fromRoot;

        public CanvasSize(int w, int h, boolean fromRoot) {
            this.w = w;
            this.h = h;
            this.fromRoot = fromRoot;
        }
    }

    // --- primitives --------------------------------------------------------

    public static int layoutSize(Integer raw, String mode, int parentSize) {
        int r = raw == null ? 0 : raw;
        if ("Minus".equals(mode)) return Math.max(0, parentSize - r);
        if ("AbsThs".equals(mode)) return (int) Math.round((double) parentSize * r / THS);
        return r; // Abs
    }

    /**
     * The raw value a size mode needs in order to come out at {@code size}.
     *
     * <p>The inverse of {@link #layoutSize}. A mode says how the stored number is <em>read</em>, so
     * changing one on its own moves the component: 30 meaning "thirty pixels wide" becomes "thirty
     * short of the parent" the instant the mode changes. Recomputing the number in the same edit is
     * what lets someone pick a mode without also doing the arithmetic.
     */
    public static int rawSize(String mode, int size, int parentSize) {
        if ("Minus".equals(mode)) {
            return parentSize - size;
        }
        if ("AbsThs".equals(mode)) {
            return parentSize == 0 ? 0 : (int) Math.round((double) size * THS / parentSize);
        }
        return size; // Abs
    }

    /**
     * The raw value a position mode needs in order to come out at {@code target}, which is measured
     * from the parent's top left.
     *
     * <p>The inverse of {@link #layoutPos}, Ths modes included - unlike {@code EditSession.rawFor},
     * which approximates them as Min because a drag only has to land in the right place, not to
     * preserve a proportion. Switching a mode has to preserve one.
     */
    public static int rawPos(String mode, int target, int parentSize, int size) {
        String m = mode == null ? "Min" : mode;
        boolean ths = m.endsWith(THS_SUFFIX);
        if (ths) {
            m = FileNames.without(m, THS_SUFFIX);
        }

        double off;
        if ("Center".equals(m)) {
            off = target - Math.round((parentSize - size) / 2.0);
        } else if ("Max".equals(m)) {
            off = parentSize - size - target;
        } else {
            off = target; // Min
        }

        if (ths) {
            return parentSize == 0 ? 0 : (int) Math.round(off * THS / parentSize);
        }
        return (int) Math.round(off);
    }

    public static int layoutPos(Integer raw, String mode, int parentSize, int size) {
        double r = raw == null ? 0 : raw;
        String m = mode;
        if (m != null && m.endsWith(THS_SUFFIX)) {
            r = Math.round(parentSize * r / THS);
            m = FileNames.without(m, THS_SUFFIX);
        }
        if ("Center".equals(m)) return (int) (Math.round((parentSize - size) / 2.0) + r);
        if ("Max".equals(m)) return (int) (parentSize - size - r);
        return (int) r; // Min
    }

    // --- whole-widget resolution -------------------------------------------

    public static Map<Integer, CompInfo> byId(List<CompInfo> infos) {
        Map<Integer, CompInfo> m = new HashMap<>();
        for (CompInfo i : infos) m.put(i.id, i);
        return m;
    }

    /** id -&gt; box, with x/y relative to the parent. */
    public static Map<Integer, Geo> layoutAll(
            List<CompInfo> infos, Map<Integer, CompInfo> infoById, int rootW, int rootH) {
        Map<Integer, Geo> geo = new LinkedHashMap<>();
        for (CompInfo info : infos) resolve(info, infoById, geo, rootW, rootH, new HashSet<>());
        return geo;
    }

    private static Geo resolve(
            CompInfo info,
            Map<Integer, CompInfo> infoById,
            Map<Integer, Geo> geo,
            int rootW,
            int rootH,
            Set<Integer> visiting) {
        Geo cached = geo.get(info.id);
        if (cached != null) return cached;

        int pw = rootW, ph = rootH;
        if (hasUsableParent(info, infoById) && visiting.add(info.id)) {
            Geo pg = resolve(infoById.get(info.parent), infoById, geo, rootW, rootH, visiting);
            visiting.remove(info.id);
            pw = pg.w;
            ph = pg.h;
        }

        int w = layoutSize(info.w, info.alignW, pw);
        int h = layoutSize(info.h, info.alignH, ph);
        int x = layoutPos(info.x, info.alignX, pw, w);
        int y = layoutPos(info.y, info.alignY, ph, h);

        Geo g = new Geo(x, y, w, h);
        geo.put(info.id, g);
        return g;
    }

    /** Absolute canvas-space geometry, by adding each parent's origin down the chain. */
    public static Map<Integer, Geo> absoluteGeo(
            List<CompInfo> infos, Map<Integer, CompInfo> infoById, Map<Integer, Geo> geo) {
        Map<Integer, Geo> out = new LinkedHashMap<>();
        for (CompInfo i : infos) walk(i.id, infoById, geo, out, new HashSet<>());
        return out;
    }

    private static Geo walk(
            int id,
            Map<Integer, CompInfo> infoById,
            Map<Integer, Geo> geo,
            Map<Integer, Geo> out,
            Set<Integer> visiting) {
        Geo cached = out.get(id);
        if (cached != null) return cached;

        CompInfo i = infoById.get(id);
        Geo g = geo.get(id);
        if (i == null || g == null) return null;

        int ax = g.x, ay = g.y;
        if (hasUsableParent(i, infoById) && visiting.add(id)) {
            Geo p = walk(i.parent, infoById, geo, out, visiting);
            visiting.remove(id);
            if (p != null) {
                ax += p.x;
                ay += p.y;
            }
        }
        Geo abs = new Geo(ax, ay, g.w, g.h);
        out.put(id, abs);
        return abs;
    }

    /**
     * The JS guards only against a component parenting itself. The visiting set used above
     * additionally breaks longer cycles, which would otherwise recurse until the stack ran out;
     * valid widgets are unaffected.
     */
    private static boolean hasUsableParent(CompInfo i, Map<Integer, CompInfo> infoById) {
        return i.parent != null
                && i.parent >= 0
                && infoById.containsKey(i.parent)
                && i.parent != i.id;
    }

    // --- what counts as "the canvas" ---------------------------------------

    /** Whether a size mode means "this literal number of pixels". */
    private static boolean isFixed(String mode) {
        return mode == null || "Abs".equals(mode);
    }

    /** An override worth using, or the fallback. */
    private static int usable(Integer value, int fallback) {
        return value == null || value <= 0 ? fallback : value;
    }

    /**
     * Id of the root layer, or null when the widget has none.
     *
     * <p>#0 is not automatically the canvas: tab-style widgets have several components side by side
     * at parent -1 and the client sizes the interface from whatever container it is opened into.
     */
    public static Integer rootLayerId(Map<Integer, CompInfo> infoById) {
        CompInfo c0 = infoById.get(0);
        if (c0 == null) return null;
        if (c0.parent != null && c0.parent >= 0) return null; // #0 nested in something
        return ("Layer".equals(c0.kind) || "Layer1".equals(c0.kind)) ? Integer.valueOf(0) : null;
    }

    /** The parent id that means "top level" in this widget: 0 or -1. */
    public static int rootParentId(Map<Integer, CompInfo> infoById) {
        Integer rid = rootLayerId(infoById);
        return rid == null ? -1 : 0;
    }

    /**
     * Canvas size for a widget. When there is no root layer this is only the editor's preview
     * frame: the caller's remembered override if it has one, otherwise the bounding box of the
     * top-level components.
     *
     * @param overrideW editor-only preview width, or null
     * @param overrideH editor-only preview height, or null
     */
    public static CanvasSize canvasSizeFor(
            List<CompInfo> infos,
            Map<Integer, CompInfo> infoById,
            Integer overrideW,
            Integer overrideH) {
        Integer rid = rootLayerId(infoById);
        if (rid != null) {
            CompInfo r = infoById.get(rid);
            // Only a root with a literal size of its own decides the canvas.
            //
            // A root set to Stretch or Percent takes its size from whatever
            // opens it - in the client, the container the interface is shown
            // in - and the editor is not that. This used to read the raw
            // number regardless of the mode, so "Stretch 0" was read as a
            // width of zero and fell back to a hard-coded 512x300: a template
            // built to fill its container previewed at one arbitrary size and
            // ignored anything the artboard was set to.
            boolean ownW = isFixed(r.alignW) && r.w != null && r.w != 0;
            boolean ownH = isFixed(r.alignH) && r.h != null && r.h != 0;
            if (ownW && ownH) {
                return new CanvasSize(r.w, r.h, true);
            }
            // Whatever the caller is previewing at fills in for the container,
            // per axis, so a root fixed in one direction keeps that number.
            int w = ownW ? r.w : usable(overrideW, SCREEN_W);
            int h = ownH ? r.h : usable(overrideH, SCREEN_H);
            // fromRoot stays true unless a preview size actually supplied one
            // of the numbers: with no override the default size is still
            // reported as the root's, which the fixture oracle pins. It only
            // becomes a preview frame once someone has chosen a size, and then
            // the artboard is drawn as one.
            boolean previewed =
                    (!ownW && overrideW != null && overrideW > 0)
                            || (!ownH && overrideH != null && overrideH > 0);
            return new CanvasSize(w, h, !previewed);
        }
        if (overrideW != null && overrideH != null && overrideW != 0 && overrideH != 0) {
            return new CanvasSize(overrideW, overrideH, false);
        }
        int w = 0, h = 0;
        for (CompInfo i : infos) {
            if (i.parent != null && i.parent >= 0) continue; // top level only
            w = Math.max(w, nz(i.x) + nz(i.w));
            h = Math.max(h, nz(i.y) + nz(i.h));
        }
        return new CanvasSize(
                Math.max(MIN_CANVAS_W, w + CANVAS_MARGIN),
                Math.max(MIN_CANVAS_H, h + CANVAS_MARGIN),
                false);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    // --- visibility --------------------------------------------------------

    /**
     * True when the component, or anything it sits inside, is hidden in the file or muted in the
     * editor.
     */
    public static boolean isEffectivelyHidden(
            Map<Integer, CompInfo> infoById, int id, Set<Integer> muted) {
        CompInfo cur = infoById.get(id);
        Set<Integer> seen = new HashSet<>();
        while (cur != null) {
            if (cur.hidden || (muted != null && muted.contains(cur.id))) return true;
            if (cur.parent == null || cur.parent < 0 || seen.contains(cur.id)) break;
            seen.add(cur.id);
            cur = infoById.get(cur.parent);
        }
        return false;
    }

    // --- convenience -------------------------------------------------------

    /** Every component of a parsed widget, in file order. */
    public static List<CompInfo> comps(TomlFile file) {
        List<CompInfo> out = new ArrayList<>();
        for (TomlFile.Block b : file.blocks) out.add(CompInfo.of(b));
        return out;
    }
}
