package com.ucm.engine;

import static com.ucm.engine.Encode.png;

import com.ucm.FileNames;
import com.ucm.Prefs;
import com.ucm.Settings;
import com.ucm.render.CacheFont;
import com.ucm.render.FontCatalogue;
import com.ucm.render.Renderer;
import com.ucm.render.ScriptDrawings;
import com.ucm.render.SpriteSource;
import com.ucm.toml.Clipboard;
import com.ucm.toml.CompInfo;
import com.ucm.toml.Components;
import com.ucm.toml.EditSession;
import com.ucm.toml.Grouping;
import com.ucm.toml.InterfaceLayers;
import com.ucm.toml.Layers;
import com.ucm.toml.Layout;
import com.ucm.toml.Listeners;
import com.ucm.toml.Naming;
import com.ucm.toml.Reorder;
import com.ucm.toml.Reparent;
import com.ucm.toml.TomlFile;
import com.ucm.toml.WidgetTemplates;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The Interface Editor, from the engine's side: one open widget and every edit made to it.
 *
 * <p>The page draws the widget and handles the pointer; this holds the file. Every edit goes
 * through the same classes the Swing editor uses - {@link EditSession} for format-preserving writes
 * and whole-file undo, {@link Components}, {@link Reorder}, {@link Reparent}, {@link Grouping} and
 * {@link Clipboard} for the structural ones - so a file comes back byte-for-byte wherever it was
 * not touched, and every id shift is reported.
 *
 * <p>Two things differ from the Swing canvas, both on purpose:
 *
 * <ul>
 *   <li>Dragging and nudging move a component by pixels on screen, converted back through its own
 *       position mode ({@link Layout#rawPos}). The Swing canvas added the pixels to the stored
 *       number, so a right-aligned component moved left when dragged right and a percent-placed one
 *       hardly moved at all.
 *   <li>Text is drawn in the game's own bitmap fonts ({@link #fonts}) rather than a lookalike, so
 *       it lands where it lands in game.
 * </ul>
 *
 * <p>Every document carries a version, and an edit made against an older one is refused rather than
 * applied to whatever now has those ids.
 */
final class Interfaces {

    static final String EDITOR_ID = "interface-editor";
    private static final String LAST_WIDGET = "lastWidget";
    private static final String LAST_VANILLA = "lastWidgetWasVanilla";

    /** Where a new widget goes when the folder has none: an id past the stock interfaces. */
    private static final int FIRST_NEW_WIDGET = 928;

    /** The header sprite a new tab panel starts with, offered for the user to change. */
    private static final int DEFAULT_TAB_SPRITE = 4595;

    /** The preview is never made smaller than this on either side. */
    private static final int MIN_PREVIEW = 16;

    private static final String PREVIEW_W = "previewW.";
    private static final String PREVIEW_H = "previewH.";

    private File folder;
    private InterfaceLayers layers;
    private final SpriteSource sprites = new SpriteSource();
    private File spriteSource;
    private final Map<Integer, Map<String, Object>> spriteUris = new HashMap<>();

    private EditSession session;
    private String name;
    private boolean vanilla;
    private Integer previewW, previewH;
    private int version;

    /** The last copy made here, for when the system clipboard cannot be read. */
    private static Clipboard.Snippet clipboard;

    // --- folders ------------------------------------------------------------------------

    /**
     * Settings can move either folder at any time; this editor follows. With no interface folder of
     * its own it uses the cache, which is where a layered dump keeps them.
     */
    private void follow() {
        // From a packed cache: the game's interfaces in its view, and the server's own in its
        // customs/interfaces
        // (InterfaceLayers.packed). An interface folder set for a TOML cache belongs to that cache,
        // not this one.
        boolean packed = Settings.usePacked();
        File wanted =
                packed
                        ? com.ucm.packed.PackedView.tomlRoot().toFile()
                        : Settings.interfaces() != null ? Settings.interfaces() : Settings.cache();
        java.nio.file.Path customs = packed ? PackedSource.customInterfaces() : null;
        File customsDir = customs == null ? null : customs.toFile();
        if (!Objects.equals(wanted, followed) || !Objects.equals(customsDir, followedCustoms)) {
            followed = wanted;
            followedCustoms = customsDir;
            useFolder(wanted);
        }
        // The packed cache's sprites are its view's, and the server's own beside its interfaces; a
        // sprite folder
        // set for a TOML cache is that cache's.
        File sprite = packed ? wanted : Settings.sprites();
        if (!Objects.equals(sprite, spriteSource)) {
            spriteSource = sprite;
            spriteUris.clear();
            if (sprite != null && sprite.isDirectory()) sprites.indexCacheFolder(sprite);
            sprites.addLooseFolder(customsDir == null ? null : new File(customsDir, "sprites"));
        }
    }

    /** What follow() last resolved, so a change of either folder is noticed. */
    private File followed, followedCustoms;

    /**
     * The vanilla cache's interface ids, which a custom interface cannot take; read once per
     * folder.
     */
    private java.util.Set<Integer> vanillaIds;

    private void useFolder(File dir) {
        folder = null;
        layers = null;
        session = null;
        name = null;
        vanillaIds = null;
        if (dir == null || !dir.isDirectory()) return;
        layers =
                followedCustoms != null
                        ? InterfaceLayers.packed(dir, followedCustoms, vanillaIdsOrNull())
                        : InterfaceLayers.of(dir);
        folder = layers != null ? layers.root() : dir;
    }

    /**
     * The vanilla cache's interface ids, read once per folder; null when there is no vanilla cache
     * to read.
     */
    private java.util.Set<Integer> vanillaIdsOrNull() {
        if (vanillaIds != null) return vanillaIds;
        java.nio.file.Path vanilla = PackedSource.vanilla();
        if (vanilla == null) return null;
        try (com.ucm.cache.Js5Cache c = com.ucm.cache.Js5Cache.open(vanilla)) {
            vanillaIds =
                    new java.util.HashSet<>(
                            c.table(com.ucm.cache.CacheIndex.INTERFACES).groups.keySet());
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return vanillaIds;
    }

    /** True while a packed cache is read with no server around it: nothing here can be saved. */
    private boolean packedReadOnly() {
        return Settings.usePacked() && followedCustoms == null;
    }

    /**
     * Before a packed-cache save of interface [id] as [text]: the server's own rules, so it does
     * not stop at its next start. A game interface cannot be packed over, and the file must encode
     * as the server encodes it.
     */
    private void checkForServer(int id, String text) throws IOException {
        if (packedReadOnly()) throw new Engine.Refused(PackedSource.READ_ONLY);
        if (layers == null || !layers.isPacked()) return;
        if (vanillaIdsOrNull() == null) {
            throw new Engine.Refused(
                    "The server's vanilla cache ("
                            + PackedSource.layout().where("vanilla")
                            + ") is not there, so UCM cannot tell which interface ids are the"
                            + " game's. Start the server once, or set it under Settings > Cache >"
                            + " Server paths, then save.");
        }
        if (layers.packedElsewhere(id + ".toml")) {
            throw new Engine.Refused(
                    "Interface "
                            + id
                            + " is packed by the server from its own files, not from"
                            + " customs/interfaces, and saving it there too would stop the server"
                            + " on a duplicate id. Change it where the server keeps it, or Save as"
                            + " a new id for a TOML copy (the next free one is "
                            + nextId().get("id")
                            + ").");
        }
        if (vanillaIds.contains(id)) {
            throw new Engine.Refused(
                    "Interface "
                            + id
                            + " is one of the game's, and the server packs custom interfaces only"
                            + " at ids the game does not use. Save as a new id instead (the next"
                            + " free one is "
                            + nextId().get("id")
                            + ").");
        }
        try {
            com.ucm.packed.InterfaceToml.encode(text, id);
        } catch (com.ucm.packed.InterfaceToml.Refused e) {
            throw new Engine.Refused(
                    "The server would not pack this, and stops at startup on it: "
                            + e.getMessage()
                            + ".");
        }
    }

    /** What a save message ends with: where it goes from here. */
    private String packsNext() {
        return layers != null && layers.isPacked()
                ? " - the server packs it at its next start"
                : " - run build_cache to pack it";
    }

    private String stock() {
        String s = layers == null ? null : layers.stockName();
        return s == null ? Layers.STOCK : s;
    }

    private List<String> widgetNames() {
        if (layers != null) return layers.widgetNames();
        List<String> names = new ArrayList<>();
        File[] files =
                folder == null
                        ? null
                        : folder.listFiles((d, n) -> n.toLowerCase().endsWith(".toml"));
        if (files != null) for (File f : files) names.add(f.getName());
        names.sort(Interfaces::compareNames);
        return names;
    }

    /** Numeric where possible, so 9.toml sorts before 100.toml. */
    private static int compareNames(String a, String b) {
        Integer ia = widgetId(a), ib = widgetId(b);
        if (ia != null && ib != null) return Integer.compare(ia, ib);
        if (ia != null) return -1;
        if (ib != null) return 1;
        return a.compareToIgnoreCase(b);
    }

    private static Integer widgetId(String name) {
        String bare =
                name.endsWith(FileNames.TOML) ? FileNames.without(name, FileNames.TOML) : name;
        try {
            return Integer.parseInt(bare);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    synchronized Map<String, Object> state() {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hasFolder", folder != null);
        out.put("folder", folder);
        out.put("layered", layers != null);
        out.put("patchLayer", layers == null ? null : layers.patchLayer());
        out.put("stockLayer", layers == null ? null : stock());
        if (folder != null) {
            List<String> names = widgetNames();
            List<String> custom = new ArrayList<>();
            for (String n : names) {
                if (layers == null || !Layers.isStock(layers.layerOf(n))) custom.add(n);
            }
            out.put("custom", custom);
            out.put("vanilla", layers == null ? List.of() : layers.widgetNamesIn(stock()));
        } else {
            out.put("custom", List.of());
            out.put("vanilla", List.of());
        }
        out.put("open", name);
        out.put("openVanilla", vanilla);
        out.put("last", Prefs.editor(EDITOR_ID).get(LAST_WIDGET, null));
        out.put("lastVanilla", Prefs.editor(EDITOR_ID).getBoolean(LAST_VANILLA, false));
        out.put("sprites", sprites.indexedCount());
        out.put("dirty", session != null && session.dirty());
        return out;
    }

    // --- the open widget -------------------------------------------------------------------

    synchronized Map<String, Object> open(String widget, boolean fromStock) throws IOException {
        follow();
        if (folder == null) throw new Engine.Refused("No interface folder - set one in Settings");
        if (widget == null) throw new Engine.Refused("No widget named");
        EditSession s;
        String note;
        if (layers != null) {
            File source = fromStock ? layers.fileIn(stock(), widget) : layers.fileFor(widget);
            if (source == null) source = layers.fileFor(widget);
            if (source == null || !source.isFile())
                throw new Engine.Refused(widget + " is not in this cache");
            s = EditSession.open(source, layers.targetFor(widget));
            String from = fromStock ? stock() : layers.layerOf(widget);
            boolean fresh = layers.wouldCreatePatch(widget);
            if (layers.isPacked()) {
                note =
                        InterfaceLayers.CUSTOMS.equals(from)
                                ? "from " + InterfaceLayers.CUSTOMS + "/" + source.getName()
                                : InterfaceLayers.PACKED_ELSEWHERE.equals(from)
                                        ? "packed by the server from its own files, not"
                                                + " customs/interfaces - shown as it built it; Save"
                                                + " as a new id for a TOML copy"
                                        : "one of the game's interfaces - Save as a new id to make"
                                                + " a custom copy";
            } else {
                note =
                        "from "
                                + from
                                + (fromStock && !fresh
                                        ? " - saving replaces your patch in " + layers.patchLayer()
                                        : fresh
                                                ? " - saving creates a patch in "
                                                        + layers.patchLayer()
                                                : "");
            }
        } else {
            File f = new File(folder, widget);
            if (!f.isFile()) throw new Engine.Refused(widget + " is not in this folder");
            s = EditSession.open(f);
            note = "";
        }
        session = s;
        name = widget;
        vanilla = fromStock;
        // Asked once, as the file is read: afterwards the text differs from the
        // disk because it has been edited, which says nothing about the reader.
        roundTrips = s.roundTrips();
        noteText = note;
        int w = Prefs.editor(EDITOR_ID).getInt(PREVIEW_W + widget, 0);
        int h = Prefs.editor(EDITOR_ID).getInt(PREVIEW_H + widget, 0);
        previewW = w > 0 ? w : null;
        previewH = h > 0 ? h : null;
        Prefs.editor(EDITOR_ID).put(LAST_WIDGET, widget);
        Prefs.editor(EDITOR_ID).putBoolean(LAST_VANILLA, fromStock);
        version++;
        return document();
    }

    private String noteText = "";
    private boolean roundTrips = true;

    private EditSession need() {
        if (session == null) throw new Engine.Refused("No widget is open");
        return session;
    }

    synchronized Map<String, Object> document() {
        if (session == null) return null;
        Renderer.Scene scene = Renderer.scene(session.doc(), previewW, previewH);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("version", version);
        doc.put("name", name);
        doc.put("vanilla", vanilla);
        doc.put("note", noteText);
        doc.put("dirty", session.dirty());
        doc.put("canUndo", session.canUndo());
        doc.put("canRedo", session.canRedo());
        doc.put("roundTrips", roundTrips);
        doc.put("file", session.source().getAbsolutePath());
        doc.put("target", session.target().getAbsolutePath());
        Map<String, Object> canvas = new LinkedHashMap<>();
        canvas.put("w", scene.canvas.w);
        canvas.put("h", scene.canvas.h);
        canvas.put("fromRoot", scene.canvas.fromRoot);
        canvas.put("stretches", !rootHasOwnSize(scene));
        doc.put("canvas", canvas);
        doc.put("rootId", scene.rootId);
        List<Object> order = new ArrayList<>();
        for (CompInfo c : Renderer.topLevelDrawOrder(scene)) order.add(c.id);
        doc.put("top", order);
        List<Object> comps = new ArrayList<>();
        int max = 0;
        for (CompInfo c : scene.infos) {
            comps.add(comp(c, scene));
            max = Math.max(max, c.id);
        }
        doc.put("comps", comps);
        doc.put("maxId", max);
        doc.put("scriptEvents", Listeners.NAMES);
        return doc;
    }

    private Map<String, Object> comp(CompInfo c, Renderer.Scene scene) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id);
        m.put("parent", c.parent);
        m.put("kind", c.kind);
        m.put("cs1", c.cs1);
        m.put("name", c.name);
        m.put("detail", c.detail());
        m.put("row", c.rowLabel());
        m.put("hidden", c.hidden);
        m.put("hiddenEff", Layout.isEffectivelyHidden(scene.byId, c.id, Set.of()));
        m.put("x", c.x);
        m.put("y", c.y);
        m.put("w", c.w);
        m.put("h", c.h);
        m.put("alignX", c.alignX);
        m.put("alignY", c.alignY);
        m.put("alignW", c.alignW);
        m.put("alignH", c.alignH);
        Layout.Geo g = scene.geo.get(c.id), a = scene.abs.get(c.id);
        m.put("geo", g == null ? null : List.of(g.x, g.y, g.w, g.h));
        m.put("abs", a == null ? null : List.of(a.x, a.y, a.w, a.h));
        // As a person reads it: CompInfo keeps the file's escapes.
        m.put("text", c.text == null ? null : unescape(c.text));
        m.put("font", c.font);
        m.put("color", c.color == null ? null : TomlFile.signedToHex(c.color));
        m.put("ax", c.ax);
        m.put("ay", c.ay);
        m.put("shadowed", c.shadowed);
        m.put("lineHeight", c.lineHeight);
        m.put("sprite", c.sprite);
        m.put("tiling", c.tiling);
        m.put("flipH", c.flipH);
        m.put("flipV", c.flipV);
        m.put("angle", c.angle);
        m.put("shadowColor", c.shadowColor == null ? null : TomlFile.signedToHex(c.shadowColor));
        m.put("borderKind", c.borderKind);
        m.put("scrollH", c.scrollH);
        m.put("fill", c.fill);
        m.put("opacity", c.opacity);
        m.put("clickMask", c.clickMask);
        m.put("actions", c.actions);
        m.put("hasCs2", session.hasSection(c.id, ".cs2"));
        scripts(c, g, m);
        return m;
    }

    /**
     * The hooks the artboard draws, by what the page calls each state: the drawing on load, under
     * the mouse, and after the mouse leaves. The game runs them in that order.
     */
    private static final Map<String, String> DRAWN_STATES =
            Map.of("on_load", "load", "on_mouse_over", "over", "on_mouse_leave", "leave");

    /**
     * A component's hooks as written, each with its script and, for one {@link ScriptDrawings}
     * knows, what it is; and what the known ones draw at the component's current size.
     */
    private void scripts(CompInfo c, Layout.Geo g, Map<String, Object> m) {
        TomlFile.Block block = session.doc().block(c.id);
        Map<String, String> hooks =
                block == null || c.cs1 ? Map.of() : Listeners.of(block.text, c.id);
        List<Object> list = new ArrayList<>();
        Map<String, Object> drawn = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : hooks.entrySet()) {
            Map<String, Object> hook = new LinkedHashMap<>();
            hook.put("event", e.getKey());
            hook.put("text", e.getValue());
            try {
                Listeners.Hook h = Listeners.parse(e.getValue());
                hook.put("script", h.script());
                hook.put("label", ScriptDrawings.label(h.script()));
                String state = DRAWN_STATES.get(e.getKey());
                List<ScriptDrawings.Piece> pieces =
                        state == null || g == null ? null : ScriptDrawings.draw(h, g.w, g.h);
                if (pieces != null) drawn.put(state, pieces(pieces));
            } catch (Listeners.Unreadable bad) {
                hook.put("problem", bad.getMessage());
            }
            list.add(hook);
        }
        m.put("scripts", list);
        m.put("drawn", drawn.isEmpty() ? null : drawn);
    }

    private static List<Object> pieces(List<ScriptDrawings.Piece> pieces) {
        List<Object> out = new ArrayList<>();
        for (ScriptDrawings.Piece p : pieces) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("x", p.x());
            m.put("y", p.y());
            m.put("w", p.w());
            m.put("h", p.h());
            m.put("sprite", p.sprite());
            m.put("tiling", p.tiling());
            m.put("hoverSprite", p.hoverSprite());
            if (p.text() != null) {
                m.put("text", p.text());
                m.put("font", p.font());
                m.put("color", TomlFile.signedToHex(p.colour()));
                m.put("shadowed", p.shadowed());
                m.put("ax", "Center");
                m.put("ay", "Center");
            }
            out.add(m);
        }
        return out;
    }

    /** Only a literal size counts: Stretch and Percent have nothing here to measure against. */
    private static boolean rootHasOwnSize(Renderer.Scene s) {
        if (s.rootId == null) return false;
        CompInfo r = s.byId.get(s.rootId);
        return r != null
                && "Abs".equals(r.alignW)
                && r.w != null
                && r.w != 0
                && "Abs".equals(r.alignH)
                && r.h != null
                && r.h != 0;
    }

    synchronized Map<String, Object> setPreviewSize(int w, int h) {
        need();
        previewW = Math.max(MIN_PREVIEW, w);
        previewH = Math.max(MIN_PREVIEW, h);
        Prefs.editor(EDITOR_ID).putInt(PREVIEW_W + name, previewW);
        Prefs.editor(EDITOR_ID).putInt(PREVIEW_H + name, previewH);
        version++;
        return document();
    }

    // --- edits ----------------------------------------------------------------------------------

    /**
     * One edit, and what to say about it.
     *
     * @return {@code document}, and optionally {@code message} (said in the status bar, as a
     *     warning when {@code warn}) and {@code select} (the ids to select afterwards, after any
     *     renumbering)
     */
    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> edit(Map<String, Object> p) {
        EditSession s = need();
        Object v = p.get("version");
        if (!(v instanceof Number n) || n.intValue() != version) {
            throw new Engine.Refused("The widget changed underneath that edit - try again");
        }
        String op = Json.str(p, "op");
        Renderer.Scene scene = Renderer.scene(s.doc(), previewW, previewH);
        Out out = new Out();
        switch (op == null ? "" : op) {
            case "write" -> write(s, p, out);
            case "geom" -> geom(s, scene, p, out);
            case "mode" -> mode(s, scene, p, out);
            case "align" -> align(s, scene, p, out);
            case "move" -> move(s, scene, p, out);
            case "resize" -> resize(s, scene, p, out);
            case "add" -> add(s, p, out);
            case "addSprites" -> addSprites(s, p, out);
            case "applySprite" -> applySprite(s, p, out);
            case "delete" -> delete(s, p, out);
            case "rename" -> rename(s, p, out);
            case "reorder" -> reorder(s, p, out);
            case "place" -> place(s, p, out);
            case "moveInto" -> moveInto(s, p, out);
            case "renumber" -> renumber(s, p, out);
            case "duplicate" -> duplicate(s, p, out);
            case "paste" -> paste(s, p, out);
            case "script" -> script(s, p, out);
            default -> throw new Engine.Refused("Unknown edit: " + op);
        }
        if (out.changed) version++;
        Map<String, Object> reply = new LinkedHashMap<>();
        if (out.confirm != null) reply.put("confirm", out.confirm);
        reply.put("document", document());
        if (out.message != null) reply.put("message", out.message);
        reply.put("warn", out.warn);
        if (out.select != null) reply.put("select", out.select);
        return reply;
    }

    /** What an edit did, for the reply. */
    private static final class Out {
        boolean changed;
        String message;
        boolean warn;
        List<Integer> select;

        /**
         * Set instead of changing anything: the page asks, then sends the edit again, confirmed.
         */
        String confirm;

        void say(String text, boolean warning) {
            message = text;
            warn = warning;
        }
    }

    private static List<Integer> ids(Map<String, Object> p, String key) {
        List<Integer> out = new ArrayList<>();
        List<Object> raw = Json.list(p, key);
        if (raw != null) for (Object o : raw) if (o instanceof Number n) out.add(n.intValue());
        return out;
    }

    private static int num(Map<String, Object> p, String key, int fallback) {
        Object o = p.get(key);
        return o instanceof Number n ? n.intValue() : fallback;
    }

    private static Integer optNum(Map<String, Object> p, String key) {
        Object o = p.get(key);
        return o instanceof Number n ? n.intValue() : null;
    }

    /**
     * A property written to the whole selection, the lead first (Sidebar.write).
     *
     * <p>A text field re-commits its value when it loses focus, so a write that changes nothing on
     * the lead changes nothing anywhere - unless the page says it was a deliberate gesture, like
     * picking a colour the lead already has.
     */
    private void write(EditSession s, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        String suffix = Json.str(p, "suffix"), key = Json.str(p, "key"), raw = rawValue(p);
        if (suffix == null || key == null || raw == null)
            throw new Engine.Refused("Nothing to write");
        if (!s.hasSection(id, suffix)) {
            out.say(
                    "#"
                            + id
                            + " has no ["
                            + id
                            + suffix
                            + "] section, so `"
                            + key
                            + "` cannot be written.",
                    true);
            return;
        }
        if (!Json.bool(p, "deliberate", false) && raw.equals(s.raw(id, suffix, key))) return;
        s.snapshot();
        for (Integer target : targets(id, ids(p, "selection"))) {
            if (!s.hasSection(target, suffix)) continue;
            out.changed |= s.changed(target, suffix, key, raw);
        }
    }

    /**
     * Sets one of a component's hooks ({@code on_load = "93(id)"}), or takes it out when the text
     * is empty. A hook the server's encoder could not read is refused here, before it is saved.
     */
    private void script(EditSession s, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        String event = Json.str(p, "event"), text = Json.str(p, "text");
        if (event == null || !Listeners.NAMES.contains(event))
            throw new Engine.Refused("No such script event: " + event);
        if (!s.hasSection(id, Listeners.SECTION))
            throw new Engine.Refused("#" + id + " is an old-style component, which has no scripts");
        String now = s.raw(id, Listeners.SECTION, event);
        String wanted = text == null ? "" : text.trim();
        if (wanted.isEmpty()) {
            if (now == null) return;
            s.snapshot();
            out.changed |= s.remove(id, Listeners.SECTION, event) == EditSession.Result.CHANGED;
            out.say("Took " + event + " off #" + id, false);
            return;
        }
        try {
            Listeners.parse(wanted);
        } catch (Listeners.Unreadable e) {
            throw new Engine.Refused(
                    "The server could not read that: "
                            + e.getMessage()
                            + ". Write a script number and its arguments, like 93(id)");
        }
        if (now != null && TomlFile.stringValue(now).equals(wanted)) return;
        s.snapshot();
        out.changed |= s.changed(id, Listeners.SECTION, event, quote(wanted));
    }

    /**
     * The value to write, in the file's form, from whichever kind the page sent: a string (quoted),
     * an RRGGBB colour (the signed int the file keeps), a comma-separated list of names (a TOML
     * list), a flag or a number.
     */
    private static String rawValue(Map<String, Object> p) {
        if (p.get("text") instanceof String s) return quote(s);
        if (p.get("hex") instanceof String hex) {
            String v = hex.trim().replace("#", "");
            if (!v.matches("[0-9a-fA-F]{6}"))
                throw new Engine.Refused("A colour is six hex digits, like FF981F");
            return TomlFile.hexToSignedText(v.toUpperCase());
        }
        if (p.get("list") instanceof String names) return CompInfo.rawList(names);
        if (p.get("bool") instanceof Boolean b) return String.valueOf(b);
        if (p.get("int") instanceof Number n) return String.valueOf(n.longValue());
        return null;
    }

    private static List<Integer> targets(int id, List<Integer> selection) {
        List<Integer> ids = new ArrayList<>(selection);
        if (!ids.contains(id)) ids.add(id);
        return ids;
    }

    /** A position as stored (x, y), or a size in pixels converted through its mode. */
    private void geom(EditSession s, Renderer.Scene scene, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        String key = Json.str(p, "key");
        Integer value = optNum(p, "value");
        CompInfo info = scene.byId.get(id);
        if (info == null || key == null || value == null) return;
        int raw;
        if ("width".equals(key) || "height".equals(key)) {
            Layout.Geo box = parentBox(scene, info);
            boolean wide = "width".equals(key);
            raw =
                    Layout.rawSize(
                            wide ? info.alignW : info.alignH,
                            Math.max(0, value),
                            wide ? box.w : box.h);
        } else if ("x".equals(key) || "y".equals(key)) {
            raw = value;
        } else {
            throw new Engine.Refused("Not a geometry key: " + key);
        }
        Integer now = s.geom(id, key);
        if (now != null && now == raw) return;
        s.snapshot();
        out.changed = s.setInt(id, key, raw);
    }

    /** What a component is measured against: its parent, or the canvas. */
    private static Layout.Geo parentBox(Renderer.Scene scene, CompInfo info) {
        if (info.parent != null && info.parent >= 0) {
            Layout.Geo pg = scene.geo.get(info.parent);
            if (pg != null) return pg;
        }
        return new Layout.Geo(0, 0, scene.canvas.w, scene.canvas.h);
    }

    /** A layout mode changed without moving anything (Sidebar.setLayoutMode). */
    private void mode(EditSession s, Renderer.Scene scene, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        String alignKey = Json.str(p, "alignKey"),
                geomKey = Json.str(p, "geomKey"),
                mode = Json.str(p, "mode");
        if (alignKey == null || geomKey == null || mode == null) return;
        boolean vertical = "y".equals(geomKey) || "height".equals(geomKey);
        boolean size = "width".equals(geomKey) || "height".equals(geomKey);
        String raw = quote(mode);
        s.snapshot();
        for (Integer target : targets(id, ids(p, "selection"))) {
            if (!s.hasSection(target, ".cs2")) continue;
            if (raw.equals(s.raw(target, ".cs2", alignKey))) continue;
            CompInfo info = scene.byId.get(target);
            Layout.Geo g = scene.geo.get(target);
            if (info != null && g != null) {
                Layout.Geo pg = parentBox(scene, info);
                int parentSize = vertical ? pg.h : pg.w;
                int self = vertical ? g.h : g.w;
                out.changed |=
                        s.setInt(
                                target,
                                geomKey,
                                size
                                        ? Layout.rawSize(mode, self, parentSize)
                                        : Layout.rawPos(
                                                mode, vertical ? g.y : g.x, parentSize, self));
            }
            out.changed |= s.changed(target, ".cs2", alignKey, raw);
        }
    }

    /** Aligns each selected component within its own parent (Sidebar.alignOne). */
    private void align(EditSession s, Renderer.Scene scene, Map<String, Object> p, Out out) {
        String edge = Json.str(p, "edge");
        List<Integer> ids = ids(p, "ids");
        if (ids.isEmpty() || edge == null) return;
        s.snapshot();
        for (Integer id : ids) {
            CompInfo info = scene.byId.get(id);
            Layout.Geo g = scene.geo.get(id);
            if (info == null || g == null) continue;
            Layout.Geo pg = parentBox(scene, info);
            String key;
            int target;
            switch (edge) {
                case "left" -> {
                    key = "x";
                    target = 0;
                }
                case "hcenter" -> {
                    key = "x";
                    target = (int) Math.round((pg.w - g.w) / 2.0);
                }
                case "right" -> {
                    key = "x";
                    target = pg.w - g.w;
                }
                case "top" -> {
                    key = "y";
                    target = 0;
                }
                case "vcenter" -> {
                    key = "y";
                    target = (int) Math.round((pg.h - g.h) / 2.0);
                }
                case "bottom" -> {
                    key = "y";
                    target = pg.h - g.h;
                }
                default -> {
                    continue;
                }
            }
            String mode = "x".equals(key) ? info.alignX : info.alignY;
            int psize = "x".equals(key) ? pg.w : pg.h, self = "x".equals(key) ? g.w : g.h;
            out.changed |=
                    s.changed(
                            id,
                            "",
                            key,
                            String.valueOf(EditSession.rawFor(mode, target, psize, self)));
        }
    }

    /**
     * Moves the selection by pixels on screen - a drag or a nudge.
     *
     * <p>What moves is the selection's roots (a child travels with its parent), with the artboard
     * standing for its contents. Each lands where the pointer put it and the stored number is
     * worked back through the component's own mode, so every mode follows the pointer.
     */
    private void move(EditSession s, Renderer.Scene scene, Map<String, Object> p, Out out) {
        int dx = num(p, "dx", 0), dy = num(p, "dy", 0);
        if (dx == 0 && dy == 0) return;
        s.snapshot();
        for (Integer id : movableRoots(scene, ids(p, "ids"))) {
            CompInfo info = scene.byId.get(id);
            Layout.Geo g = scene.geo.get(id);
            if (info == null || g == null) continue;
            Layout.Geo pg = parentBox(scene, info);
            if (dx != 0)
                out.changed |= s.setInt(id, "x", Layout.rawPos(info.alignX, g.x + dx, pg.w, g.w));
            if (dy != 0)
                out.changed |= s.setInt(id, "y", Layout.rawPos(info.alignY, g.y + dy, pg.h, g.h));
        }
    }

    /**
     * What a drag of these ids moves: their outermost members, the artboard standing for its
     * contents.
     */
    private static List<Integer> movableRoots(Renderer.Scene scene, Collection<Integer> selection) {
        Set<Integer> picked = new LinkedHashSet<>(selection);
        List<Integer> out = new ArrayList<>();
        for (Integer id : picked) {
            CompInfo i = scene.byId.get(id);
            boolean nested = false;
            Set<Integer> seen = new java.util.HashSet<>();
            while (i != null && i.parent != null && i.parent >= 0 && seen.add(i.id)) {
                if (picked.contains(i.parent)) {
                    nested = true;
                    break;
                }
                i = scene.byId.get(i.parent);
            }
            if (nested) continue;
            if (scene.rootId != null && id.equals(scene.rootId)) {
                for (CompInfo c : scene.infos) {
                    if (c.parent != null && c.parent.equals(scene.rootId)) out.add(c.id);
                }
            } else {
                out.add(id);
            }
        }
        return out;
    }

    /** The resize handle: a size in pixels, stored through the component's size modes. */
    private void resize(EditSession s, Renderer.Scene scene, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        CompInfo info = scene.byId.get(id);
        if (info == null) return;
        Layout.Geo pg = parentBox(scene, info);
        int w = Math.max(1, num(p, "w", 1)), h = Math.max(1, num(p, "h", 1));
        s.snapshot();
        out.changed |= s.setInt(id, "width", Layout.rawSize(info.alignW, w, pg.w));
        out.changed |= s.setInt(id, "height", Layout.rawSize(info.alignH, h, pg.h));
    }

    private void add(EditSession s, Map<String, Object> p, Out out) {
        String kindName = Json.str(p, "kind");
        Components.Kind kind =
                switch (kindName == null ? "" : kindName) {
                    case "text" -> Components.Kind.TEXT;
                    case "rectangle" -> Components.Kind.RECTANGLE;
                    case "layer" -> Components.Kind.LAYER;
                    default -> throw new Engine.Refused("Cannot add a " + kindName);
                };
        Integer selected = optNum(p, "selected");
        int parent = Components.parentFor(s.doc(), selected);
        // A new layer with things selected means "put these in a layer".
        List<Integer> toPack =
                kind == Components.Kind.LAYER ? packable(s, ids(p, "selection")) : List.of();
        s.snapshot();
        Components.Result r;
        int packed = 0;
        if (kind == Components.Kind.LAYER && !toPack.isEmpty()) {
            Grouping.Result g = Grouping.wrap(s.doc(), toPack, selected);
            packed = g.packed;
            r = g.added;
        } else {
            r = Components.add(s.doc(), kind, selected);
        }
        s.markDirty();
        out.changed = true;
        String message =
                switch (kind) {
                    case RECTANGLE ->
                            "Added rectangle %s - set its colour, fill and opacity on the right";
                    case LAYER ->
                            packed > 0
                                    ? "Added layer %s with " + packed + " component(s) inside it"
                                    : parent >= 0
                                            ? "Added layer %s inside #" + parent
                                            : "Added layer %s at the top level - select a layer"
                                                    + " first to nest it";
                    default -> "Added text %s";
                };
        added(r, message, out);
    }

    /** The selection, outermost members only and never the artboard. */
    private static List<Integer> packable(EditSession s, List<Integer> selection) {
        if (selection.isEmpty()) return List.of();
        Map<Integer, CompInfo> byId = Layout.byId(s.comps());
        Integer artboard = Layout.rootLayerId(byId);
        List<Integer> out = new ArrayList<>();
        for (Integer id : Reparent.selectionRoots(byId, selection)) {
            if (artboard == null || !artboard.equals(id)) out.add(id);
        }
        return out;
    }

    private static void added(Components.Result r, String message, Out out) {
        StringBuilder ids = new StringBuilder();
        for (Integer id : r.ids) ids.append(ids.length() == 0 ? "" : ", ").append('#').append(id);
        out.say(
                message.replace("%s", ids)
                        + (r.renumbered ? " - ids renumbered, update wired server handlers!" : ""),
                r.renumbered);
        Integer primary = r.primary();
        out.select = primary == null ? List.of() : List.of(primary);
    }

    private void addSprites(EditSession s, Map<String, Object> p, Out out) {
        List<Integer> chosen = ids(p, "sprites");
        if (chosen.isEmpty()) return;
        List<int[]> picked = new ArrayList<>();
        for (Integer id : chosen) {
            BufferedImage img = sprites.get(id);
            picked.add(
                    new int[] {
                        id, img == null ? 0 : img.getWidth(), img == null ? 0 : img.getHeight()
                    });
        }
        s.snapshot();
        Components.Result r = Components.addSprites(s.doc(), optNum(p, "selected"), picked);
        s.markDirty();
        out.changed = true;
        added(r, "Added " + r.ids.size() + " sprite component(s): %s", out);
        out.select = new ArrayList<>(r.ids);
    }

    /** Restamps a sprite component, resizing it to the new artwork. */
    private void applySprite(EditSession s, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1), sprite = num(p, "sprite", -1);
        CompInfo ci = s.byId().get(id);
        if (ci == null || sprite < 0) return;
        s.snapshot();
        if ("Sprite1".equals(ci.kind)) {
            s.set(id, ".cs1.DynamicSprite", "default", "{ id = " + sprite + " }");
        } else {
            s.set(id, ".cs2.Sprite", "sprite", String.valueOf(sprite));
        }
        BufferedImage img = sprites.get(sprite);
        String resized = "";
        if (img != null) {
            s.setInt(id, "width", img.getWidth());
            s.setInt(id, "height", img.getHeight());
            resized = " (resized to " + img.getWidth() + " × " + img.getHeight() + ")";
        }
        s.markDirty();
        out.changed = true;
        out.say("Sprite " + sprite + " applied to #" + id + resized, false);
        out.select = List.of(id);
    }

    /**
     * Deletes the selection and everything inside it. Asked for twice: first to say what it would
     * take and which ids would shift, then confirmed.
     */
    private void delete(EditSession s, Map<String, Object> p, Out out) {
        Set<Integer> targets = new LinkedHashSet<>(ids(p, "ids"));
        Integer artboard = Layout.rootLayerId(Layout.byId(s.comps()));
        if (artboard != null && targets.remove(artboard) && targets.isEmpty()) {
            out.say("The canvas cannot be deleted", true);
            return;
        }
        if (targets.isEmpty()) {
            out.say("Select a component to delete", true);
            return;
        }
        Components.Deletion plan = Components.planDelete(s.doc(), targets);
        if (plan.count() == 0) return;
        if (!Json.bool(p, "confirmed", false)) {
            int extra = plan.count() - targets.size();
            StringBuilder msg =
                    new StringBuilder(
                            targets.size() > 1
                                    ? "Delete "
                                            + targets.size()
                                            + " selected components ("
                                            + plan.count()
                                            + " in total, including children)?"
                                    : "Delete #"
                                            + targets.iterator().next()
                                            + (extra > 0
                                                    ? " and its " + extra + " child component(s)?"
                                                    : "?"));
            if (plan.shifted > 0) {
                msg.append("\n\n")
                        .append(plan.shifted)
                        .append(
                                " higher component id(s) will shift down to keep ids contiguous,"
                                        + " which the cache format requires.")
                        .append(
                                " If any of them are wired to server handlers, update those"
                                        + " constants to match.");
            }
            out.confirm = msg.toString();
            return;
        }
        s.snapshot();
        Components.delete(s.doc(), plan);
        s.markDirty();
        out.changed = true;
        out.select = List.of();
        out.say(
                "Deleted "
                        + plan.count()
                        + " component(s)"
                        + (plan.shifted > 0 ? " - " + plan.shifted + " id(s) renumbered" : ""),
                plan.shifted > 0);
    }

    /** A name, kept in the file as a comment so it travels with it. Blank removes it. */
    private void rename(EditSession s, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        String next = Json.str(p, "name");
        TomlFile.Block block = s.doc().block(id);
        if (block == null || next == null) return;
        String updated = Naming.setName(block.text, id, next);
        if (updated.equals(block.text)) return;
        s.snapshot();
        block.text = updated;
        s.markDirty();
        out.changed = true;
        out.select = List.of(id);
        out.say(
                next.trim().isEmpty()
                        ? "Name cleared on #" + id
                        : "#" + id + " named \"" + next.trim() + "\"",
                false);
    }

    private void reorder(EditSession s, Map<String, Object> p, Out out) {
        int id = num(p, "id", -1);
        Reorder.Dir dir = Reorder.Dir.valueOf(Json.str(p, "dir"));
        // Asked before the snapshot, not undone after it: EditSession.undo skips
        // snapshots equal to the file and then restores the one below, so undoing
        // a move that changed nothing would take back the edit before it.
        if (!Reorder.canMove(s.doc(), id, dir)) {
            out.say(
                    "Already at the "
                            + (dir == Reorder.Dir.UP || dir == Reorder.Dir.TOP ? "back" : "front")
                            + " of its layer",
                    false);
            return;
        }
        s.snapshot();
        Reorder.Result r = Reorder.move(s.doc(), id, dir);
        if (!r.moved()) return;
        s.markDirty();
        out.changed = true;
        out.select = List.of(r.newId);
        out.say(
                "Draw order changed - #"
                        + id
                        + " is now #"
                        + r.newId
                        + ". Update server handler constants if these ids are wired!",
                true);
    }

    /** Drops a component immediately in front of or behind another row. */
    private void place(EditSession s, Map<String, Object> p, Out out) {
        int drag = num(p, "drag", -1), target = num(p, "target", -1);
        boolean after = Json.bool(p, "after", false);
        if (drag == target) return;
        Map<Integer, CompInfo> byId = Layout.byId(s.comps());
        CompInfo t = byId.get(target);
        int parent = t == null || t.parent == null ? -1 : t.parent;
        if (!Reparent.check(byId, List.of(drag), parent).ok()) return;
        s.snapshot();
        // placeRelative moves it into the target's layer first when it is not there.
        Reorder.Result r = Reorder.placeRelative(s.doc(), drag, target, after);
        // Nothing moved: the snapshot stays, and undo skips it as unchanged.
        if (!r.moved()) return;
        s.markDirty();
        out.changed = true;
        out.select = List.of(r.newId);
        out.say("Placed as #" + r.newId + " - ids renumbered, update wired server handlers!", true);
    }

    private void moveInto(EditSession s, Map<String, Object> p, Out out) {
        List<Integer> ids = ids(p, "ids");
        int parent = num(p, "parent", -1);
        Reparent.Check check = Reparent.check(s.doc(), ids, parent);
        if (!check.ok()) {
            out.say(check.problem, true);
            return;
        }
        s.snapshot();
        Reparent.Result r = Reparent.apply(s.doc(), ids, parent);
        s.markDirty();
        out.changed = true;
        List<Integer> now = new ArrayList<>();
        for (Integer id : ids) {
            Integer mapped = r.map.get(id);
            if (mapped != null) now.add(mapped);
        }
        out.select = now;
        out.say(
                "Moved "
                        + r.moved
                        + " component(s) to "
                        + (parent < 0 ? "the top level" : "#" + parent)
                        + (r.renumbered ? " - ids renumbered, update wired server handlers!" : ""),
                r.renumbered);
    }

    /** Tree order, parents first, no gaps. Asked first, because every wired handler follows. */
    private void renumber(EditSession s, Map<String, Object> p, Out out) {
        Map<Integer, Integer> preview = Components.previewRenumber(s.doc());
        int moving = 0;
        for (Map.Entry<Integer, Integer> e : preview.entrySet()) {
            if (!e.getKey().equals(e.getValue())) moving++;
        }
        if (moving == 0) {
            out.say("Ids are already in tree order - nothing to do", false);
            return;
        }
        if (!Json.bool(p, "confirmed", false)) {
            out.confirm =
                    moving
                            + " component id(s) will change.\n\n"
                            + "Server code addresses this widget's children by id, so every wired"
                            + " handler for a moved component needs updating to match.";
            return;
        }
        s.snapshot();
        Components.renumberCanonical(s.doc());
        s.markDirty();
        out.changed = true;
        out.select = List.of();
        out.say(moving + " id(s) renumbered - update wired server handlers!", true);
    }

    /** A copy of the selection beside itself, contents included. */
    private void duplicate(EditSession s, Map<String, Object> p, Out out) {
        List<Integer> roots = packable(s, ids(p, "ids"));
        if (roots.isEmpty()) {
            out.say("Select something to duplicate", true);
            return;
        }
        Map<Integer, CompInfo> byId = Layout.byId(s.comps());
        CompInfo first = byId.get(roots.get(0));
        int parent = first == null || first.parent == null ? -1 : first.parent;
        Clipboard.Snippet snippet = Clipboard.copy(s.doc(), roots);
        if (snippet.isEmpty()) return;
        s.snapshot();
        Components.Result r = Clipboard.paste(s.doc(), snippet, parent);
        s.markDirty();
        out.changed = true;
        out.select = new ArrayList<>(r.ids);
        out.say(
                "Duplicated "
                        + snippet.size()
                        + " component(s)"
                        + (r.renumbered ? " - ids renumbered, update wired server handlers!" : ""),
                r.renumbered);
    }

    /** Pastes what was copied last, here or in another window, into the selected layer. */
    private void paste(EditSession s, Map<String, Object> p, Out out) {
        Clipboard.Snippet snippet = pasteSource();
        if (snippet == null || snippet.isEmpty()) {
            out.say("Clipboard is empty", true);
            return;
        }
        int parent = Components.parentFor(s.doc(), optNum(p, "selected"));
        s.snapshot();
        Components.Result r = Clipboard.paste(s.doc(), snippet, parent);
        s.markDirty();
        out.changed = true;
        out.select = new ArrayList<>(r.ids);
        out.say(
                "Pasted "
                        + r.ids.size()
                        + " component(s)"
                        + (parent < 0 ? " at the top level" : " into #" + parent)
                        + (r.renumbered ? " - ids renumbered, update wired server handlers!" : ""),
                r.renumbered);
    }

    /**
     * Copies to the system clipboard as well as here, so another window of the app - Swing or shell
     * - can paste it.
     */
    synchronized Map<String, Object> copy(List<Object> raw) {
        EditSession s = need();
        List<Integer> ids = new ArrayList<>();
        for (Object o : raw) if (o instanceof Number n) ids.add(n.intValue());
        if (ids.isEmpty()) throw new Engine.Refused("Nothing selected");
        Clipboard.Snippet snippet = Clipboard.copy(s.doc(), ids);
        if (snippet.isEmpty()) throw new Engine.Refused("Nothing to copy");
        clipboard = snippet;
        try {
            java.awt.Toolkit.getDefaultToolkit()
                    .getSystemClipboard()
                    .setContents(
                            new java.awt.datatransfer.StringSelection(Clipboard.toText(snippet)),
                            null);
        } catch (Exception ignored) {
            // The copy still works inside this window.
        }
        return Map.of("count", snippet.size());
    }

    private static Clipboard.Snippet pasteSource() {
        try {
            java.awt.datatransfer.Transferable t =
                    java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
            if (t != null
                    && t.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.stringFlavor)) {
                Clipboard.Snippet fromSystem =
                        Clipboard.fromText(
                                String.valueOf(
                                        t.getTransferData(
                                                java.awt.datatransfer.DataFlavor.stringFlavor)));
                if (fromSystem != null && !fromSystem.isEmpty()) return fromSystem;
            }
        } catch (Exception ignored) {
            // Busy or empty: the copy made here is the fallback.
        }
        return clipboard;
    }

    /** Which of the tree's menu entries apply to these rows. */
    synchronized Map<String, Object> treeMenu(int id, List<Object> raw) {
        EditSession s = need();
        List<Integer> targets = new ArrayList<>();
        for (Object o : raw) if (o instanceof Number n) targets.add(n.intValue());
        if (targets.isEmpty()) targets.add(id);
        boolean single = targets.size() == 1;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Reorder.Dir dir : Reorder.Dir.values()) {
            out.put(dir.name(), single && Reorder.canMove(s.doc(), id, dir));
        }
        Map<Integer, CompInfo> byId = Layout.byId(Layout.comps(s.doc()));
        List<Object> into = new ArrayList<>();
        for (Integer layer : Reparent.layerIds(s.doc())) {
            if (Reparent.check(byId, targets, layer).ok()) into.add(layer);
        }
        out.put("into", into);
        out.put("top", Reparent.check(byId, targets, -1).ok());
        return out;
    }

    synchronized Map<String, Object> undo() {
        EditSession s = need();
        s.undo();
        version++;
        return document();
    }

    synchronized Map<String, Object> redo() {
        EditSession s = need();
        s.redo();
        version++;
        return document();
    }

    /** Drops unsaved work by reading the widget again. */
    synchronized Map<String, Object> revert() throws IOException {
        if (session == null) return null;
        return open(name, vanilla);
    }

    // --- saving ------------------------------------------------------------------------------

    /**
     * Saves, unless something about the target needs saying first - then the reply is {@code
     * confirm} and nothing is written until the page sends the matching flag.
     */
    synchronized Map<String, Object> save(boolean replaceOk, boolean changedOk) throws IOException {
        EditSession s = need();
        if (!s.dirty()) return Map.of("message", "Nothing to save", "document", document());
        Integer savedId = widgetId(name);
        if (savedId != null) checkForServer(savedId, s.doc().serialize());
        else if (packedReadOnly()) throw new Engine.Refused(PackedSource.READ_ONLY);
        if (s.wouldReplace() && !replaceOk) {
            return Map.of(
                    "confirm",
                    "replace",
                    "message",
                    "A custom "
                            + s.name()
                            + " already exists in "
                            + s.target().getParentFile().getParentFile().getName()
                            + ", and this one was opened from the stock cache."
                            + "\n\nSaving replaces that custom copy.");
        }
        if (s.changedOnDisk() && !changedOk) {
            return Map.of(
                    "confirm",
                    "changed",
                    "message",
                    s.name()
                            + " has changed on disk since you opened it."
                            + "\n\nSaving replaces whatever changed there with this.");
        }
        java.nio.file.Files.createDirectories(s.target().toPath().getParent());
        s.save();
        relist();
        version++;
        return Map.of("message", "Saved " + savedName(s) + packsNext(), "document", document());
    }

    /** The highest widget id in the folder, plus one - where a new one goes by default. */
    synchronized Map<String, Object> nextId() {
        follow();
        int next = 0;
        for (String n : widgetNames()) {
            Integer id = widgetId(n);
            if (id != null) next = Math.max(next, id + 1);
        }
        return Map.of("id", next == 0 ? FIRST_NEW_WIDGET : next, "tabSprite", DEFAULT_TAB_SPRITE);
    }

    private File targetFor(String widget) {
        return layers != null ? layers.targetFor(widget) : new File(folder, widget);
    }

    /**
     * The saved file as people know it: in customs/interfaces by its own name there, else the
     * widget's.
     */
    private String savedName(EditSession s) {
        return layers != null && layers.isPacked()
                ? InterfaceLayers.CUSTOMS + "/" + s.target().getName()
                : s.name();
    }

    /** The open widget under another id; further edits go to the new file. */
    synchronized Map<String, Object> saveAs(int id, boolean overwrite) throws IOException {
        EditSession s = need();
        String widget = id + ".toml";
        if (widget.equals(s.name())) {
            return save(true, true);
        }
        checkForServer(id, s.doc().serialize());
        File target = targetFor(widget);
        if (target.isFile() && !overwrite) return Map.of("exists", target.getAbsolutePath());
        java.nio.file.Files.createDirectories(target.toPath().getParent());
        s.saveTo(target);
        relist();
        Map<String, Object> doc = open(widget, false);
        return Map.of(
                "message",
                "Saved as "
                        + (layers != null && layers.isPacked()
                                ? InterfaceLayers.CUSTOMS + "/" + target.getName()
                                : widget)
                        + packsNext(),
                "document",
                doc);
    }

    /**
     * A new widget from a template: the standard window (a copy of 855's frame), a blank root
     * layer, a tab panel, or a copy of another widget.
     */
    synchronized Map<String, Object> create(Map<String, Object> p) throws IOException {
        follow();
        if (folder == null) throw new Engine.Refused("No interface folder - set one in Settings");
        String template = Json.str(p, "template");
        int id = num(p, "id", -1);
        if (id < 0) throw new Engine.Refused("A widget id is a number, 0 or more");
        String widget = id + ".toml";
        File target = targetFor(widget);
        if (target.isFile() && !Json.bool(p, "overwrite", false)) {
            return Map.of("exists", target.getAbsolutePath());
        }
        String text;
        String said = "";
        switch (template == null ? "" : template) {
            case "DUPLICATE" -> {
                String source = Json.str(p, "source");
                if (source == null) throw new Engine.Refused("Duplicate which widget?");
                text = WidgetTemplates.duplicate(readWidget(source), id);
                said = " - copy of " + source + ", component ids unchanged";
            }
            case "TAB" -> text = WidgetTemplates.tabPanel(id, num(p, "sprite", DEFAULT_TAB_SPRITE));
            case "WINDOW" -> {
                String frame = null;
                try {
                    if (widgetNames().contains("855.toml")) frame = readWidget("855.toml");
                } catch (IOException ignored) {
                    // No frame to copy: the blank root is the fallback.
                }
                text =
                        frame != null
                                ? WidgetTemplates.frameFrom855(frame, id)
                                : WidgetTemplates.blankRoot(id);
                if (frame == null)
                    said = " - 855.toml is not in this folder, so it has a blank root layer";
            }
            default -> text = WidgetTemplates.blankRoot(id);
        }
        checkForServer(id, text);
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.writeString(target.toPath(), text);
        relist();
        Map<String, Object> doc = open(widget, false);
        return Map.of(
                "message",
                "Created "
                        + (layers != null && layers.isPacked()
                                ? InterfaceLayers.CUSTOMS + "/" + target.getName()
                                : widget)
                        + said
                        + packsNext(),
                "document",
                doc);
    }

    /** A file was written: which layer owns which widget has to be read again. */
    private void relist() {
        if (layers == null) return;
        layers =
                layers.isPacked()
                        ? InterfaceLayers.packed(folder, followedCustoms, vanillaIdsOrNull())
                        : InterfaceLayers.of(folder);
    }

    private String readWidget(String widget) throws IOException {
        File f = layers != null ? layers.fileFor(widget) : new File(folder, widget);
        if (f == null || !f.isFile()) throw new IOException(widget + " is not in this folder");
        return Files.readString(f.toPath());
    }

    /** The file as it would be saved. */
    synchronized Map<String, Object> source() {
        EditSession s = need();
        return Map.of(
                "file",
                s.target().getAbsolutePath(),
                "text",
                s.doc().serialize(),
                "dirty",
                s.dirty());
    }

    // --- pictures ------------------------------------------------------------------------------

    /** Sprites as images the page can show, with their sizes. Missing ones are left out. */
    synchronized Map<String, Object> sprites(List<Object> wanted) {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        for (Object o : wanted) {
            if (!(o instanceof Number n)) continue;
            int id = n.intValue();
            if (!spriteUris.containsKey(id)) {
                Map<String, Object> entry = null;
                try {
                    BufferedImage img = sprites.get(id);
                    if (img != null)
                        entry = Map.of("uri", png(img), "w", img.getWidth(), "h", img.getHeight());
                } catch (IOException | RuntimeException e) {
                    // One unreadable sprite costs one picture.
                }
                spriteUris.put(id, entry);
            }
            if (spriteUris.get(id) != null) out.put(String.valueOf(id), spriteUris.get(id));
        }
        return out;
    }

    /** Every sprite id there is, for the sprite picker. */
    synchronized Map<String, Object> spriteIds() {
        follow();
        return Map.of("ids", new ArrayList<>(sprites.allIds()), "indexed", sprites.indexedCount());
    }

    /**
     * The game's own fonts, for the page to draw text with: each font's cell height, advance table
     * and glyph offsets, and its glyphs packed into one image with where each one sits.
     */
    synchronized List<Object> fonts() throws IOException {
        File cache = Settings.cache();
        File toml = cache == null ? null : com.ucm.item.ItemCache.findTomlRoot(cache);
        return packFonts(toml == null ? null : toml.toPath());
    }

    /** The same, for any cache - the Login Screen Editor draws its words with them too. */
    static List<Object> packFonts(java.nio.file.Path toml) throws IOException {
        List<Object> out = new ArrayList<>();
        for (FontCatalogue.Font f : FontCatalogue.fonts()) {
            CacheFont font = toml == null ? null : CacheFont.load(toml, f.id);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.id);
            m.put("name", f.name);
            m.put("label", f.label());
            if (font == null) {
                m.put("available", false);
                out.add(m);
                continue;
            }
            int[] advance = new int[CacheFont.CHARACTERS],
                    offX = new int[CacheFont.CHARACTERS],
                    offY = new int[CacheFont.CHARACTERS];
            int[][] rects = new int[CacheFont.CHARACTERS][];
            int width = 0, height = 1;
            BufferedImage[] glyphs = new BufferedImage[CacheFont.CHARACTERS];
            for (int c = 0; c < CacheFont.CHARACTERS; c++) {
                advance[c] = font.advance(c);
                int[] off = font.offset(c);
                offX[c] = off[0];
                offY[c] = off[1];
                glyphs[c] = font.glyphImage(c);
                if (glyphs[c] != null) {
                    width += glyphs[c].getWidth() + 1;
                    height = Math.max(height, glyphs[c].getHeight());
                }
            }
            BufferedImage atlas =
                    new BufferedImage(Math.max(1, width), height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = atlas.createGraphics();
            int x = 0;
            List<Object> rectList = new ArrayList<>();
            for (int c = 0; c < CacheFont.CHARACTERS; c++) {
                if (glyphs[c] == null) {
                    rectList.add(null);
                    continue;
                }
                g.drawImage(glyphs[c], x, 0, null);
                rectList.add(List.of(x, 0, glyphs[c].getWidth(), glyphs[c].getHeight()));
                x += glyphs[c].getWidth() + 1;
            }
            g.dispose();
            m.put("available", true);
            m.put("height", font.height());
            m.put("ascent", font.ascent());
            m.put("advance", toList(advance));
            m.put("offsetX", toList(offX));
            m.put("offsetY", toList(offY));
            m.put("rects", rectList);
            m.put("atlas", png(atlas));
            out.add(m);
        }
        return out;
    }

    private static List<Object> toList(int[] a) {
        List<Object> out = new ArrayList<>(a.length);
        for (int v : a) out.add(v);
        return out;
    }

    /**
     * A TOML string. Backslashes first, then quotes: the Swing sidebar escaped only the quotes, so
     * a text that already held one came back as an escaped quote that the next edit escaped again -
     * and a backslash before a quote ends the string early.
     */
    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The inside of a TOML basic string, with its escapes undone. */
    static String unescape(String s) {
        return TomlFile.unescape(s);
    }
}
