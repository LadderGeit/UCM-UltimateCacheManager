package com.ucm.toml;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Copying components, including between widgets.
 *
 * <p>A copy carries whole subtrees: taking a layer takes everything inside it, because a layer
 * without its contents is not the thing that was selected.
 *
 * <p>Pasted components always get fresh ids appended at the end, so nothing already in the target
 * widget is renumbered - which matters because server handlers address components by number. The
 * paste is renumbered into canonical order afterwards, exactly like adding a component is.
 */
public final class Clipboard {

    private Clipboard() {}

    /** A detached set of blocks, ready to paste into any widget. */
    public static final class Snippet {
        /** Blocks in their original ids, parents intact within the snippet. */
        public final List<TomlFile.Block> blocks;

        /** Ids that had no parent inside the snippet - the pasted top level. */
        public final List<Integer> roots;

        /**
         * Where each root sat on screen in the widget it came from, absolute.
         *
         * <p>A component's x and y are relative to its parent, so carrying them across unchanged
         * only works when the paste lands under a parent whose origin happens to match the old one.
         * Anywhere else, everything shifts by the difference between the two - measured at up to
         * 355px on a 512x300 widget, which is far enough to push a component outside its new parent
         * and have it clipped away entirely. That is what "it only pasted some of them" looks like:
         * they all arrived, most of them off-screen.
         *
         * <p>Keeping the absolute position means the paste can put each root back where it was,
         * whichever parent it lands in - and it has to travel with the snippet because the target
         * widget knows nothing about the source widget's geometry.
         */
        public final Map<Integer, int[]> origins;

        Snippet(List<TomlFile.Block> blocks, List<Integer> roots, Map<Integer, int[]> origins) {
            this.blocks = blocks;
            this.roots = roots;
            this.origins = origins;
        }

        public boolean isEmpty() {
            return blocks.isEmpty();
        }

        public int size() {
            return blocks.size();
        }
    }

    /**
     * The first line of a serialised snippet.
     *
     * <p>Its only job is to let {@link #fromText} tell our own clipboard content apart from
     * whatever else the user has copied. Without it, pasting after copying a paragraph of text
     * would try to parse prose as TOML.
     */
    public static final String MARKER = "# ucm-clipboard v1";

    /**
     * Writes a snippet as text, so it can go on the system clipboard.
     *
     * <p>The blocks are already raw TOML, so this is a marker line and a concatenation - no
     * re-serialising, which is the same promise {@link TomlFile} makes everywhere else: text the
     * user did not touch comes back byte-identical.
     */
    public static String toText(Snippet snippet) {
        StringBuilder sb = new StringBuilder(MARKER);
        // Where each root was on screen, appended to the marker line: "id:x,y"
        // separated by semicolons. It rides on a comment line so the rest of
        // the payload stays exactly the TOML it was.
        if (!snippet.origins.isEmpty()) {
            sb.append(" origins=");
            boolean first = true;
            for (Map.Entry<Integer, int[]> e : snippet.origins.entrySet()) {
                if (!first) sb.append(';');
                first = false;
                sb.append(e.getKey())
                        .append(':')
                        .append(e.getValue()[0])
                        .append(',')
                        .append(e.getValue()[1]);
            }
        }
        sb.append('\n');
        for (TomlFile.Block b : snippet.blocks) sb.append(b.text);
        return sb.toString();
    }

    /** Reads the origins back off the marker line, ignoring anything malformed. */
    private static Map<Integer, int[]> originsFrom(String header) {
        Map<Integer, int[]> out = new LinkedHashMap<>();
        int at = header.indexOf("origins=");
        if (at < 0) return out;
        for (String part : header.substring(at + "origins=".length()).trim().split(";")) {
            try {
                int colon = part.indexOf(':'), comma = part.indexOf(',', colon + 1);
                if (colon < 0 || comma < 0) continue;
                out.put(
                        Integer.valueOf(part.substring(0, colon).trim()),
                        new int[] {
                            Integer.parseInt(part.substring(colon + 1, comma).trim()),
                            Integer.parseInt(part.substring(comma + 1).trim())
                        });
            } catch (NumberFormatException ignored) {
                // A snippet someone hand-edited. Losing one origin costs a
                // misplaced component; refusing the paste costs the lot.
            }
        }
        return out;
    }

    /**
     * Reads back what {@link #toText} wrote, or null if this is not ours.
     *
     * <p>The roots are recomputed rather than carried: a block whose parent is not itself in the
     * snippet had its parent left behind, which is exactly what made it a root when it was copied.
     * That keeps the format to one thing - the blocks - with nothing to get out of step.
     */
    public static Snippet fromText(String text) {
        if (text == null || !text.startsWith(MARKER)) return null;
        TomlFile parsed = TomlFile.parse(text);
        if (parsed.blocks.isEmpty()) return null;

        List<TomlFile.Block> blocks = new ArrayList<>();
        Set<Integer> present = new LinkedHashSet<>();
        for (TomlFile.Block b : parsed.blocks) {
            blocks.add(new TomlFile.Block(b.id, b.text));
            present.add(b.id);
        }
        List<Integer> roots = new ArrayList<>();
        for (TomlFile.Block b : blocks) {
            Integer parent = TomlFile.getInt(b.text, b.id, "", "parent");
            if (parent == null || parent < 0 || !present.contains(parent)) roots.add(b.id);
        }
        int nl = text.indexOf('\n');
        return new Snippet(blocks, roots, originsFrom(nl < 0 ? text : text.substring(0, nl)));
    }

    /** Takes {@code ids} and everything beneath them out of {@code file}, without modifying it. */
    public static Snippet copy(TomlFile file, Collection<Integer> ids) {
        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Map<Integer, List<Integer>> kids = new HashMap<>();
        for (CompInfo i : infos) {
            int p = i.parent == null ? -1 : i.parent;
            kids.computeIfAbsent(p, k -> new ArrayList<>()).add(i.id);
        }

        // Only outermost members: a child already travels with its parent.
        Set<Integer> roots = Reparent.selectionRoots(byId, ids);
        Set<Integer> taken = new LinkedHashSet<>();
        for (Integer r : roots) collect(r, kids, taken);

        List<TomlFile.Block> blocks = new ArrayList<>();
        for (Integer id : taken) {
            TomlFile.Block b = file.block(id);
            if (b != null) blocks.add(new TomlFile.Block(b.id, b.text));
        }

        // Only the roots need one: everything below them keeps its position
        // automatically, because its parent travels with it.
        Map<Integer, int[]> origins = new LinkedHashMap<>();
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Map<Integer, Layout.Geo> abs = Layout.absoluteGeo(infos, byId, geo);
        for (Integer r : roots) {
            Layout.Geo g = abs.get(r);
            if (g != null) origins.put(r, new int[] {g.x, g.y});
        }
        return new Snippet(blocks, new ArrayList<>(roots), origins);
    }

    private static void collect(int id, Map<Integer, List<Integer>> kids, Set<Integer> into) {
        if (!into.add(id)) return;
        for (Integer k : kids.getOrDefault(id, List.of())) collect(k, kids, into);
    }

    /**
     * Pastes a snippet into {@code file} under {@code parent} (-1 for the top level), giving every
     * component a fresh id.
     *
     * @return the pasted components' ids, after the canonical renumber
     */
    public static Components.Result paste(TomlFile file, Snippet snippet, int parent) {
        if (snippet.isEmpty()) return new Components.Result(List.of(), false);

        // Map every old id to a new one first, so parent references inside the
        // snippet can be rewritten without colliding with the target widget.
        Map<Integer, Integer> remap = new HashMap<>();
        int next = Components.nextId(file);
        for (TomlFile.Block b : snippet.blocks) remap.put(b.id, next++);

        Set<Integer> rootSet = new LinkedHashSet<>(snippet.roots);
        List<Integer> added = new ArrayList<>();
        for (TomlFile.Block b : snippet.blocks) {
            int newId = remap.get(b.id);
            String text = b.text.replaceAll("(?m)^\\[" + b.id + "(?=[\\.\\]])", "[" + newId);
            Integer oldParent = TomlFile.getInt(b.text, b.id, "", "parent");
            int newParent =
                    rootSet.contains(b.id)
                            ? parent
                            : (oldParent != null && remap.containsKey(oldParent)
                                    ? remap.get(oldParent)
                                    : parent);
            text = TomlFile.setRaw(text, newId, "", "parent", String.valueOf(newParent));
            file.blocks.add(new TomlFile.Block(newId, text));
            added.add(newId);
        }

        placeRoots(file, snippet, remap, parent);
        return Components.finish(file, added);
    }

    /**
     * Puts each pasted root back where it was on screen.
     *
     * <p>The same conversion {@link Reparent#apply} does when a component is dragged into another
     * layer: take the position it should end up at, subtract the new parent's origin, and express
     * the remainder in whatever alignment mode the component uses. Skipped for anything the snippet
     * has no origin for - a snippet from an older build, or a root whose geometry could not be
     * measured - so the worst case is the old behaviour rather than a crash.
     */
    private static void placeRoots(
            TomlFile file, Snippet snippet, Map<Integer, Integer> remap, int parent) {
        if (snippet.origins.isEmpty()) return;

        List<CompInfo> infos = Layout.comps(file);
        Map<Integer, CompInfo> byId = Layout.byId(infos);
        Layout.CanvasSize cs = Layout.canvasSizeFor(infos, byId, null, null);
        Map<Integer, Layout.Geo> geo = Layout.layoutAll(infos, byId, cs.w, cs.h);
        Map<Integer, Layout.Geo> abs = Layout.absoluteGeo(infos, byId, geo);

        Layout.Geo parentAbs = parent >= 0 ? abs.get(parent) : null;
        Layout.Geo parentGeo = parent >= 0 ? geo.get(parent) : null;
        int px = parentAbs == null ? 0 : parentAbs.x;
        int py = parentAbs == null ? 0 : parentAbs.y;
        int pw = parentGeo == null ? cs.w : parentGeo.w;
        int ph = parentGeo == null ? cs.h : parentGeo.h;

        for (Integer oldRoot : snippet.roots) {
            int[] want = snippet.origins.get(oldRoot);
            Integer newId = remap.get(oldRoot);
            if (want == null || newId == null) continue;
            CompInfo info = byId.get(newId);
            TomlFile.Block b = file.block(newId);
            if (info == null || b == null) continue;

            // Size can depend on the parent's, so it is measured against the
            // new one - the same trap Reparent documents.
            int selfW = Layout.layoutSize(info.w, info.alignW, pw);
            int selfH = Layout.layoutSize(info.h, info.alignH, ph);
            b.text =
                    TomlFile.setRaw(
                            b.text,
                            newId,
                            "",
                            "x",
                            String.valueOf(
                                    EditSession.rawFor(info.alignX, want[0] - px, pw, selfW)));
            b.text =
                    TomlFile.setRaw(
                            b.text,
                            newId,
                            "",
                            "y",
                            String.valueOf(
                                    EditSession.rawFor(info.alignY, want[1] - py, ph, selfH)));
        }
    }
}
