package com.ucm.engine;

import static com.ucm.engine.Encode.b64;
import static com.ucm.engine.Encode.png;

import com.ucm.Caches;
import com.ucm.GameUnits;
import com.ucm.Prefs;
import com.ucm.Settings;
import com.ucm.item.ItemCache;
import com.ucm.item.ItemIcon;
import com.ucm.model.Poses;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelMerge;
import com.ucm.model.rl.ModelRasteriser;
import com.ucm.render.GroundTextures;
import com.ucm.render.Models3D;
import com.ucm.render.SpriteSource;
import com.ucm.toml.CachePaths;
import com.ucm.toml.Defs;
import com.ucm.toml.Layers;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The Browser, from the engine's side: every object, npc, item and sprite in the cache, what each
 * one is, and a picture of it.
 *
 * <p>Read-only, like the Swing browser ({@code DefBrowserPanel}), and built on the same pieces: ids
 * from the directory listing, which is instant; names from the shared index ({@link Caches#names}),
 * which the Swing browser, the Item Manager and the World Editor's pickers read and write too, so a
 * cache indexed by any of them is indexed for all. The first time a cache is indexed the names are
 * read in the background and {@code browser.progress} says how far it has got; {@code
 * browser.names} says when they are there.
 *
 * <p>Objects and npcs are previewed as the Swing browser previews them, through the World Editor's
 * renderer - except that the lit model is sent ({@link Models3D#lit}) and the page turns it on the
 * graphics card, so dragging it costs nothing here. Items show their inventory icon, drawn large by
 * the client's own sprite factory; sprites show themselves.
 */
final class Browser {

    /** Indexing names reports progress every this many definitions. */
    private static final int PROGRESS_EVERY = 1024;

    static final String EDITOR_ID = "browser";

    /** A preview's side when the page does not say. */
    static final int PREVIEW_SIZE = 300;

    enum Kind {
        OBJECTS("objects"),
        NPCS("npcs"),
        ITEMS("items"),
        SPRITES("sprites");

        final String what;

        Kind(String what) {
            this.what = what;
        }

        Path[] dirs(CachePaths p) {
            return this == NPCS ? p.npcDirs() : this == ITEMS ? p.itemDirs() : p.objectDirs();
        }
    }

    private Path root;
    private CachePaths paths;
    private final Map<Kind, Defs> defs = new EnumMap<>(Kind.class);
    private final Map<Kind, Map<Integer, String>> names = new EnumMap<>(Kind.class);
    private final Set<Kind> indexing = EnumSet.noneOf(Kind.class);

    /** Bumped when the cache moves, so a read of the old one does not land on the new. */
    private int generation;

    private SpriteSource sprites;
    private GroundTextures textures;
    private boolean texturesRead;

    // --- the cache ----------------------------------------------------------------------

    /**
     * The TOML root of the cache chosen in Settings, or null - the Model Viewer reads its textures
     * from it too.
     */
    static Path cacheRoot() {
        File configured = Settings.cache();
        if (configured == null || !configured.isDirectory()) return null;
        CachePaths p = CachePaths.from(configured.toPath());
        return p.resolved() ? p.tomlRoot() : null;
    }

    /** Settings can move the cache at any time; this follows. */
    private void follow() {
        Path wanted = cacheRoot();
        if (Objects.equals(wanted, root)) return;
        generation++;
        root = wanted;
        paths = wanted == null ? null : CachePaths.from(wanted);
        defs.clear();
        names.clear();
        indexing.clear();
        sprites = null;
        textures = null;
        texturesRead = false;
    }

    private void need() {
        follow();
        if (root == null) throw new Engine.Refused("No cache set - choose one in Settings");
    }

    private static Kind kind(String name) {
        try {
            return Kind.valueOf(String.valueOf(name));
        } catch (IllegalArgumentException e) {
            throw new Engine.Refused(
                    "The Browser lists objects, npcs, items and sprites, not " + name);
        }
    }

    private Defs defs(Kind kind) {
        return defs.computeIfAbsent(
                kind,
                k ->
                        k == Kind.OBJECTS
                                ? Caches.objects(paths)
                                : k == Kind.NPCS ? Caches.npcs(paths) : Defs.items(paths));
    }

    private SpriteSource sprites() {
        if (sprites == null) {
            sprites = new SpriteSource();
            sprites.indexCacheFolder(root.toFile());
        }
        return sprites;
    }

    private GroundTextures textures() {
        if (!texturesRead) {
            texturesRead = true;
            textures = GroundTextures.from(root.toFile());
        }
        return textures;
    }

    // --- the lists ----------------------------------------------------------------------

    synchronized Map<String, Object> state() {
        follow();
        String last = Prefs.editor(EDITOR_ID).get("kind", Kind.OBJECTS.name());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hasCache", root != null);
        out.put("root", root == null ? null : root.toString());
        out.put(
                "kind",
                EnumSet.allOf(Kind.class).stream().anyMatch(k -> k.name().equals(last))
                        ? last
                        : Kind.OBJECTS.name());
        return out;
    }

    /**
     * Every id of one kind, and its names in step once they are known. Remembered as the list to
     * open on next time - someone who works on npcs all week should not start on objects every
     * morning.
     */
    synchronized Map<String, Object> list(String name) {
        need();
        Kind kind = kind(name);
        Prefs.editor(EDITOR_ID).put("kind", kind.name());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind.name());
        if (kind == Kind.SPRITES) {
            // Sprites have no names: the meta carries a number where a
            // definition carries a word.
            out.put("ids", new ArrayList<>(sprites().allIds()));
            out.put("names", null);
            out.put("indexing", false);
            return out;
        }
        Defs d = defs(kind);
        int[] all = d.ids();
        Map<Integer, String> known = names.get(kind);
        if (known == null && !indexing.contains(kind)) index(kind, d);
        List<Object> ids = new ArrayList<>(all.length);
        List<Object> nameList = known == null ? null : new ArrayList<>(all.length);
        for (int id : all) {
            ids.add(id);
            if (nameList != null) nameList.add(known.getOrDefault(id, ""));
        }
        out.put("ids", ids);
        out.put("names", nameList);
        out.put("indexing", known == null);
        return out;
    }

    /** Reads the names in the background, from the cheapest source still current. */
    private void index(Kind kind, Defs d) {
        final int gen = generation;
        final Path tomlRoot = root;
        final Path[] dirs = kind.dirs(paths);
        indexing.add(kind);
        Thread t =
                new Thread(
                        () -> {
                            Map<Integer, String> found = null;
                            try {
                                found =
                                        Caches.names(
                                                kind.what,
                                                tomlRoot,
                                                dirs,
                                                () -> {
                                                    int[] all = d.ids();
                                                    Map<Integer, String> built =
                                                            new LinkedHashMap<>();
                                                    for (int i = 0; i < all.length; i++) {
                                                        if (gen != generation)
                                                            return null; // the cache moved on
                                                        Defs.Def def = d.get(all[i]);
                                                        built.put(
                                                                all[i],
                                                                def.named() ? def.name : "");
                                                        if (i % PROGRESS_EVERY == 0) {
                                                            Engine.event(
                                                                    "browser.progress",
                                                                    Map.of(
                                                                            "kind",
                                                                            kind.name(),
                                                                            "done",
                                                                            i,
                                                                            "total",
                                                                            all.length));
                                                        }
                                                    }
                                                    return built;
                                                },
                                                id -> {
                                                    // Straight from disk for this one id, so an
                                                    // edit made in
                                                    // another editor is seen rather than the copy
                                                    // held here.
                                                    d.reread(id);
                                                    Defs.Def def = d.get(id);
                                                    return def.named() ? def.name : "";
                                                });
                            } catch (RuntimeException e) {
                                found = null;
                            } finally {
                                boolean current;
                                synchronized (Browser.this) {
                                    current = gen == generation;
                                    if (current) {
                                        names.put(kind, found == null ? Map.of() : found);
                                        indexing.remove(kind);
                                    }
                                }
                                if (current)
                                    Engine.event("browser.names", Map.of("kind", kind.name()));
                            }
                        },
                        "browser-names-" + kind.what);
        t.setDaemon(true);
        t.start();
    }

    // --- one entry ----------------------------------------------------------------------

    /** What there is to say about one entry, the Swing browser's detail card as data. */
    synchronized Map<String, Object> detail(String name, int id) {
        need();
        Kind kind = kind(name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind.name());
        out.put("id", id);
        if (kind == Kind.SPRITES) {
            BufferedImage art = sprites().get(id);
            out.put("title", "Sprite " + id);
            // The composited canvas, not the png on disk: meta.toml carries the
            // real size, and that is the number that surprises people.
            out.put("size", art == null ? null : List.of(art.getWidth(), art.getHeight()));
            Path dir = spriteDir(id);
            if (dir != null) {
                out.put("layer", layerOf(dir));
                out.put("path", relative(dir));
            }
            return out;
        }
        Defs.Def def = defs(kind).get(id);
        out.put("title", def.label());
        out.put("named", def.named());
        // An item file carries different fields - its artwork is an inventory
        // model, its options live under other keys - so size and models are
        // left out for items rather than shown as the defaults they would be.
        if (kind != Kind.ITEMS) {
            if (def.combatLevel > 0) out.put("combatLevel", def.combatLevel);
            out.put("size", List.of(def.width, def.height));
            out.put("models", new ArrayList<>(def.models));
            out.put("recolours", def.recolours.size());
            out.put("retextures", def.retextures.size());
            // In 128ths, width, height, depth - only when it is not life size.
            List<Integer> scale =
                    kind == Kind.NPCS
                            ? List.of(def.scaleWidth, def.scaleHeight, def.scaleWidth)
                            : List.of(def.modelSizeX, def.modelSizeHeight, def.modelSizeY);
            if (scale.stream().anyMatch(s -> s != GameUnits.LIFE_SIZE)) out.put("scale", scale);
            if (kind == Kind.OBJECTS && def.rotated) out.put("mirrored", true);
            List<Object> animations = animationsOf(def, kind);
            if (!animations.isEmpty()) {
                out.put("animation", ((Map<?, ?>) animations.get(0)).get("seq"));
                out.put("animations", animations);
            }
        }
        if (def.file != null) {
            out.put("layer", layerOf(def.file));
            out.put("file", def.file.getFileName().toString());
            out.put("path", relative(def.file));
        }
        out.put("actions", new ArrayList<>(def.actions));
        return out;
    }

    /**
     * A picture of one entry: a lit model for an object or npc, the inventory icon for an item, the
     * sprite itself for a sprite.
     *
     * @param w the preview's width, so an item icon is drawn at a scale that fills it rather than
     *     magnified afterwards
     */
    synchronized Map<String, Object> preview(String name, int id, int w, int h) throws IOException {
        need();
        Kind kind = kind(name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind.name());
        out.put("id", id);
        if (kind == Kind.SPRITES) {
            BufferedImage art = sprites().get(id);
            out.put("type", art == null ? "none" : "sprite");
            if (art != null) {
                out.put("image", png(art));
                out.put("w", art.getWidth());
                out.put("h", art.getHeight());
            }
            return out;
        }
        if (kind == Kind.ITEMS) {
            // The model the inventory icon is drawn from, lit and angled the way
            // the client draws that icon - the Item Manager's model view. It
            // opens at the icon's own angle, so it looks like the icon, and
            // then turns.
            ItemCache items = Caches.items(root.toFile());
            ItemIcon icons = Caches.icons(root.toFile());
            ModelRasteriser.Mesh mesh;
            ItemCache.ItemEntry entry = null;
            try {
                entry = items == null || icons == null ? null : items.load(id);
                mesh = entry == null ? null : icons.mesh(id, entry);
            } catch (Exception | StackOverflowError e) {
                mesh = null;
            }
            out.put("type", mesh == null ? "none" : "item");
            if (mesh != null) {
                Integer modelId = entry.getInt("inventory_model");
                out.put(
                        "mesh",
                        Items.encodeMesh(
                                mesh,
                                id,
                                modelId == null ? null : items.model(modelId),
                                icons.rasteriser(),
                                textures()));
            }
            return out;
        }
        Defs.Def def = defs(kind).get(id);
        List<Object> animations = animationsOf(def, kind);
        int animation =
                animations.isEmpty() ? -1 : (Integer) ((Map<?, ?>) animations.get(0)).get("seq");
        ModelDefinition model = modelFor(def, animation >= 0);
        if (model == null || model.faceCount == 0) {
            out.put("type", "none");
            return out;
        }
        // As the game draws it: in the first frame of its idle (an npc) or its
        // animation (an object), and at its own proportions.
        boolean posed = animation >= 0 && Poses.pose(model, root, animation);
        out.put("type", "model");
        out.put("model", mesh(lit(def, kind, model), textures()));
        out.put("animation", animation >= 0 ? animation : null);
        out.put("animations", animations);
        out.put("posed", posed);
        return out;
    }

    /**
     * [model], an object's or npc's, lit as the game draws it: its recolours and its own
     * proportions.
     */
    private Models3D.Lit lit(Defs.Def def, Kind kind, ModelDefinition model) {
        return kind == Kind.NPCS
                ? Models3D.lit(
                        model,
                        def.recolours,
                        def.retextures,
                        textures(),
                        def.scaleWidth,
                        def.scaleHeight,
                        def.scaleWidth,
                        false)
                : Models3D.lit(
                        model,
                        def.recolours,
                        def.retextures,
                        textures(),
                        def.modelSizeX,
                        def.modelSizeHeight,
                        def.modelSizeY,
                        def.rotated);
    }

    /**
     * Every frame of animation [seq] on object or npc [id], for the preview to play over the model
     * {@link #preview} sent: the NPC Manager's frames ({@link #frames}). None for an item or a
     * sprite, or a sequence with no frames.
     */
    synchronized Map<String, Object> anim(String name, int id, int seq) {
        need();
        Kind kind = kind(name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind.name());
        out.put("id", id);
        out.put("seq", seq);
        out.put("frames", List.of());
        if ((kind != Kind.OBJECTS && kind != Kind.NPCS) || seq < 0) return out;
        Defs.Def def = defs(kind).get(id);
        ModelDefinition model = def == null ? null : modelFor(def, true);
        if (model == null || model.faceCount == 0) return out;
        out.put("frames", frames(model, root, seq, m -> lit(def, kind, m)));
        return out;
    }

    /**
     * Every frame of animation [seq] (the cache at [tomlRoot]) on [model], which is posed in place
     * and so must be a copy of its own: each frame's positions and shade as [light] lights it, and
     * its length in the client's 20 ms ticks. The shape modelgl.js plays (setFrames). Empty when
     * the model has no vertex groups to move, or the sequence no frames this view can read (a
     * skeletal one).
     */
    static List<Object> frames(
            ModelDefinition model,
            Path tomlRoot,
            int seq,
            java.util.function.Function<ModelDefinition, Models3D.Lit> light) {
        List<Object> out = new ArrayList<>();
        if (model == null || tomlRoot == null || seq < 0 || !model.hasVertexGroups()) return out;
        for (int[] f : Poses.frames(tomlRoot, seq)) {
            if (!Poses.poseFrame(model, tomlRoot, f[0], f[1])) continue;
            Models3D.Lit lit = light.apply(model);
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("positions", b64(lit.positions));
            frame.put("shade", b64(lit.shade));
            frame.put("length", Math.max(1, f[2]));
            out.add(frame);
        }
        return out;
    }

    /**
     * The definition's models as one. A definition lists several - a body, a head, a weapon - and
     * drawing only the first gives a headless torso.
     *
     * @param own fresh copies, for a model about to be posed: posing moves the vertices, and the
     *     cache hands the same model to everyone
     */
    private ModelDefinition modelFor(Defs.Def def, boolean own) {
        ItemCache models = Caches.items(root.toFile());
        if (models == null || def.models.isEmpty()) return null;
        List<ModelDefinition> parts = new ArrayList<>();
        for (int mid : def.models) {
            ModelDefinition m = own ? models.freshModel(mid) : models.model(mid);
            if (m != null) parts.add(m);
        }
        return parts.isEmpty() ? null : ModelMerge.of(parts);
    }

    private static final java.util.regex.Pattern IDLE =
            java.util.regex.Pattern.compile("(?m)^\\s*seq_idle\\s*=\\s*(\\d+)");
    private static final java.util.regex.Pattern WALK =
            java.util.regex.Pattern.compile("(?m)^\\s*seq_walk\\s*=\\s*(\\d+)");
    private static final java.util.regex.Pattern ANIMATION =
            java.util.regex.Pattern.compile("(?m)^\\s*animation\\s*=\\s*(\\d+)");

    /**
     * The animations a definition plays, as {name, seq}: an object's own, from its file; an npc's
     * Stand and Walk from its file, then the Attack, Defend and Death the server plays, the NPC
     * Manager's five. The client cache has no attack, defend or death, so those come from a packed
     * server's game cache (Npcs.serverAnims) and are missing without one. The first is the one the
     * preview is posed in. None for an item.
     */
    private static List<Object> animationsOf(Defs.Def def, Kind kind) {
        List<Object> out = new ArrayList<>();
        if (def == null || kind == Kind.ITEMS) return out;
        if (def.file != null) {
            try {
                String text = Files.readString(def.file);
                int stand = find(kind == Kind.NPCS ? IDLE : ANIMATION, text);
                if (stand >= 0)
                    out.add(
                            Map.of(
                                    "name",
                                    kind == Kind.NPCS ? "Stand" : "Animation",
                                    "seq",
                                    stand));
                int walk = kind == Kind.NPCS ? find(WALK, text) : -1;
                if (walk >= 0) out.add(Map.of("name", "Walk", "seq", walk));
            } catch (IOException | RuntimeException e) {
                out.clear();
            }
        }
        if (kind == Kind.NPCS) {
            Map<String, Integer> server = Engine.NPCS.serverAnims(def.id);
            for (String name : List.of("attack", "defend", "death")) {
                Integer seq = server.get(name);
                if (seq != null)
                    out.add(
                            Map.of(
                                    "name",
                                    Character.toUpperCase(name.charAt(0)) + name.substring(1),
                                    "seq",
                                    seq));
            }
        }
        return out;
    }

    private static int find(java.util.regex.Pattern p, String text) {
        java.util.regex.Matcher m = p.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /**
     * A lit model as modelgl.js draws it, with the texture sheets its faces sample from [source].
     */
    static Map<String, Object> mesh(Models3D.Lit lit, GroundTextures source) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("faces", lit.faces);
        m.put("radius", lit.radius);
        m.put("decal", lit.decal);
        m.put("mirrored", lit.mirrored);
        m.put("priorityPixels", Models3D.Lit.PRIORITY_PIXELS);
        m.put("positions", b64(lit.positions));
        m.put("shade", b64(lit.shade));
        m.put("uvs", b64(lit.uvs));
        m.put("hueSat", b64(lit.hueSat));
        m.put("texture", b64(lit.texture));
        m.put("clear", b64(lit.clear));
        m.put("priority", b64(lit.priority));
        // The sheets those faces sample, each with how it scrolls.
        Set<Integer> used = new LinkedHashSet<>();
        for (int t : lit.texture) if (t >= 0) used.add(t);
        List<Object> sheets = new ArrayList<>();
        for (int t : used) {
            int[] texels = source == null ? null : source.texels(t);
            if (texels == null) continue;
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("id", t);
            s.put("size", (int) Math.round(Math.sqrt(texels.length)));
            s.put("texels", b64(texels));
            int[] scroll = source.scroll(t);
            if (scroll != null) {
                s.put("speed", scroll[0]);
                s.put("du", scroll[1]);
                s.put("dv", scroll[2]);
            }
            sheets.add(s);
        }
        m.put("sheets", sheets);
        return m;
    }

    /** The client's colour and sine tables, for the item view: it lights and projects with them. */
    synchronized Map<String, Object> itemTables() {
        need();
        ItemIcon icons = Caches.icons(root.toFile());
        if (icons == null) throw new Engine.Refused("No cache set - choose one in Settings");
        return Items.tablesOf(icons.rasteriser());
    }

    /** The palette every coloured face is looked up in, 65,536 entries. */
    Map<String, Object> palette() {
        return Map.of(
                "palette",
                b64(Models3D.PALETTE),
                "scrollMillis",
                com.ucm.model.rl.RSTextureProvider.SCROLL_MILLIS);
    }

    // --- where things come from ----------------------------------------------------------

    /** The folder one sprite id resolves to, patch layer first. */
    private Path spriteDir(int id) {
        for (String layer : Layers.byPriority(root)) {
            Path at = root.resolve(layer).resolve("sprite").resolve(String.valueOf(id));
            if (Files.isDirectory(at)) return at;
        }
        return null;
    }

    /** Which cache layer a file sits in, such as 1_patches. */
    private String layerOf(Path file) {
        Path rel = root.relativize(file);
        return rel.getNameCount() > 0 ? rel.getName(0).toString() : "?";
    }

    /** The path from the toml root down, which is the part worth reading. */
    private String relative(Path file) {
        return root.relativize(file).toString();
    }

    // --- encoding ------------------------------------------------------------------------

}
