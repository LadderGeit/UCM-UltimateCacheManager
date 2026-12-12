package com.ucm.engine;

import com.ucm.Prefs;
import com.ucm.cache.CacheBytes;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;
import com.ucm.packed.CustomObjects;
import com.ucm.render.GroundTextures;
import com.ucm.render.Models3D;
import com.ucm.toml.Defs;
import com.ucm.toml.Layers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The Model Viewer: a folder of loose model files ({@code .dat}, the bytes a cache's model archive
 * holds, one model each), listed and turned on the Browser's turntable.
 *
 * <p>Models come as files more often than as part of a cache - a developer sends a folder of them,
 * named by what they are rather than by id - and the only question is what each one looks like. So
 * this reads any folder, needs no cache, and changes nothing.
 *
 * <p>Each model is lit exactly as the Browser lights an object's ({@link Models3D#lit}, life size,
 * no recolours), so a model looks the same here as it does placed in the cache. Textures come from
 * the cache chosen in Settings when there is one: a loose model names its textures by id and has no
 * pictures of its own, so without a cache its textured faces show their base colour.
 */
final class Models {

    static final String EDITOR_ID = "model-viewer";

    /**
     * How deep a folder is searched. A folder sent as a zip usually unpacks into a folder holding
     * the folder, and looking one or two levels down finds the models without anyone having to pick
     * the inner one.
     */
    private static final int DEPTH = 4;

    /**
     * More than any folder of models is likely to hold, so a wrong pick (a whole drive) stops
     * rather than crawls.
     */
    private static final int MAX_FILES = 20_000;

    private Path folder;

    /** The files found in {@link #folder}, by their path relative to it with forward slashes. */
    private final Map<String, Path> files = new LinkedHashMap<>();

    private Path texturesFrom;
    private GroundTextures textures;
    private boolean texturesRead;

    /**
     * The folder last opened, so the viewer comes back to it; and whether a model can be made an
     * object here.
     */
    synchronized Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("folder", Prefs.editor(EDITOR_ID).get("folder", null));
        out.put("hasCache", Browser.cacheRoot() != null);
        out.put("objects", customObjects() != null);
        out.put("objectsNote", customObjects() != null ? null : NO_OBJECTS);
        out.put("firstCustomObject", CustomObjects.FIRST_OBJECT);
        out.put("optionSlots", CustomObjects.OPTION_SLOTS);
        out.put("maxObjectSize", CacheBytes.U8_MAX);
        return out;
    }

    // --- a model made into an object -----------------------------------------------------------

    private static final String NO_OBJECTS =
            "Making an object needs a packed cache with its server around it (Settings > Cache):"
                    + " the model goes into the server's customs/models and the object into its"
                    + " customs/objects.";

    /**
     * The server's customs/objects, or null when the packed cache in use has no server around it.
     */
    private static Path customObjects() {
        return PackedSource.customObjects();
    }

    private static Path needObjects() {
        Path dir = customObjects();
        if (dir == null) throw new Engine.Refused(NO_OBJECTS);
        return dir;
    }

    /** The server's customs/models, which an object's model goes into. */
    private static Path needModels() {
        Path dir = PackedSource.customModels();
        if (dir == null) throw new Engine.Refused(NO_OBJECTS);
        return dir;
    }

    /** The server's client cache, as CustomObjects needs it; read once per call. */
    private static com.ucm.packed.CustomObjects.Game gameOf(com.ucm.cache.Js5Cache cache)
            throws IOException {
        Map<Integer, byte[]> objects =
                cache.files(
                        com.ucm.cache.CacheIndex.CONFIG, com.ucm.cache.CacheIndex.Config.OBJECTS);
        return new com.ucm.packed.CustomObjects.Game() {
            @Override
            public byte[] object(int id) {
                return objects == null ? null : objects.get(id);
            }

            @Override
            public boolean hasModel(int id) throws IOException {
                return cache.table(com.ucm.cache.CacheIndex.MODELS).groups.containsKey(id);
            }
        };
    }

    /**
     * A game object, to start a new one from: its name, size, options and whether it can be walked
     * through.
     */
    synchronized Map<String, Object> objectInfo(int id) throws IOException {
        needObjects();
        try (com.ucm.cache.Js5Cache cache = com.ucm.cache.Js5Cache.open(PackedSource.source())) {
            byte[] raw = gameOf(cache).object(id);
            if (raw == null) throw new Engine.Refused("There is no object " + id + " in the cache");
            if (id >= com.ucm.packed.CustomObjects.FIRST_OBJECT) {
                throw new Engine.Refused(
                        "Object "
                                + id
                                + " is a custom one; a new object starts from a game object, below "
                                + com.ucm.packed.CustomObjects.FIRST_OBJECT);
            }
            return com.ucm.packed.CustomObjects.describe(id, raw);
        }
    }

    /**
     * What making [name] into an object would give it: the ids it would take, and the files it
     * could go in.
     */
    synchronized Map<String, Object> objectPlan(String name) throws IOException {
        Path objects = needObjects();
        Path file = name == null ? null : files.get(name);
        if (file == null)
            throw new Engine.Refused("Open the folder again - " + name + " is not in it");
        try (com.ucm.cache.Js5Cache cache = com.ucm.cache.Js5Cache.open(PackedSource.source())) {
            var game = gameOf(cache);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("modelId", com.ucm.packed.CustomObjects.nextModelId(needModels(), game));
            out.put("objectId", com.ucm.packed.CustomObjects.nextObjectId(objects, game));
            out.put("files", com.ucm.packed.CustomObjects.files(objects));
            out.put("folder", objects.toString());
            return out;
        }
    }

    /**
     * The model [name] made into a new object: the model into the server's customs/models, the
     * object into [file] in its customs/objects, copying game object [copyFrom] with the given
     * name, options, size and walkable. Also written into UCM's view as the server will build it,
     * so the World Editor can place it before the server restarts.
     */
    synchronized Map<String, Object> makeObject(Map<String, Object> p) throws IOException {
        Path objects = needObjects();
        String name = Json.str(p, "model");
        Path file = name == null ? null : files.get(name);
        if (file == null)
            throw new Engine.Refused("Open the folder again - " + name + " is not in it");
        com.ucm.packed.CustomObjects.Spec spec = new com.ucm.packed.CustomObjects.Spec();
        spec.name = Json.str(p, "name");
        spec.copyFrom = p.get("copyFrom") instanceof Number n ? n.intValue() : -1;
        if (p.get("options") instanceof List<?> l) {
            spec.options = new String[com.ucm.packed.CustomObjects.OPTION_SLOTS];
            for (int i = 0; i < spec.options.length && i < l.size(); i++)
                spec.options[i] = l.get(i) == null ? null : String.valueOf(l.get(i));
        }
        if (p.get("size") instanceof List<?> l && l.size() == 2) {
            spec.size = new int[] {((Number) l.get(0)).intValue(), ((Number) l.get(1)).intValue()};
        }
        if (p.get("walkable") instanceof Boolean b) spec.walkable = b;
        spec.symbol = Json.str(p, "symbol");
        com.ucm.packed.CustomObjects.Result r;
        try (com.ucm.cache.Js5Cache cache = com.ucm.cache.Js5Cache.open(PackedSource.source())) {
            r =
                    com.ucm.packed.CustomObjects.make(
                            objects,
                            needModels(),
                            com.ucm.packed.CustomObjects.locSymbols(PackedSource.symbols()),
                            gameOf(cache),
                            Files.readAllBytes(file),
                            file.getFileName().toString(),
                            spec,
                            Json.str(p, "file"));
        } catch (com.ucm.packed.CustomObjects.Refused e) {
            throw new Engine.Refused(e.getMessage());
        }
        // The view's copy: the model as the cache will hold it, the object as the server will build
        // it.
        Path toml = com.ucm.packed.PackedView.tomlRoot();
        String stock = com.ucm.toml.Layers.stock(toml);
        Path layer = toml.resolve(stock == null ? Layers.STOCK : stock);
        Files.createDirectories(layer.resolve("model"));
        Files.createDirectories(layer.resolve("object"));
        Files.write(layer.resolve("model").resolve(r.modelId + ".bin"), r.model);
        Files.writeString(
                layer.resolve("object").resolve(r.objectId + ".toml"),
                r.viewToml,
                java.nio.charset.StandardCharsets.UTF_8);
        com.ucm.toml.Layers.forget();
        com.ucm.toml.CachePaths paths = com.ucm.toml.CachePaths.from(toml);
        Defs objectDefs = com.ucm.Caches.objects(paths);
        if (objectDefs != null) objectDefs.added(r.objectId);
        com.ucm.Caches.noteName("objects", toml, paths.objectDirs(), r.objectId, spec.name.trim());
        Engine.WORLD.objectAdded(r.objectId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("objectId", r.objectId);
        out.put("modelId", r.modelId);
        String objectFile = PackedSource.shown(objects.resolve(r.objectFile));
        String modelFile = PackedSource.shown(needModels().resolve(r.modelFile));
        out.put("objectFile", objectFile);
        out.put("modelFile", modelFile);
        out.put(
                "said",
                "Made object "
                        + r.objectId
                        + " \""
                        + spec.name.trim()
                        + "\" with model "
                        + r.modelId
                        + " ("
                        + objectFile
                        + ", "
                        + modelFile
                        + ")  ·  place it in the World Editor;"
                        + " the server packs it at its next start");
        return out;
    }

    /**
     * Every {@code .dat} in [folder] and below, each decoded once so the list can say what it is -
     * and which files are not models at all. Decoding all 800 of a typical folder takes well under
     * a second.
     */
    synchronized Map<String, Object> open(String path) throws IOException {
        if (path == null || path.isBlank()) throw new Engine.Refused("Choose a folder of models");
        Path dir = Path.of(path).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir))
            throw new Engine.Refused("That folder is not there any more: " + dir);
        List<Path> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir, DEPTH)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".dat"))
                    .limit(MAX_FILES + 1)
                    .forEach(found::add);
        }
        if (found.size() > MAX_FILES) {
            throw new Engine.Refused(
                    "More than "
                            + MAX_FILES
                            + " .dat files under "
                            + dir
                            + " - choose the folder the models are in");
        }
        folder = dir;
        files.clear();
        List<Object> models = new ArrayList<>();
        for (Path p : found) {
            String name = dir.relativize(p).toString().replace('\\', '/');
            files.put(name, p);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            byte[] data = Files.readAllBytes(p);
            m.put("bytes", data.length);
            try {
                ModelDefinition def = decode(data);
                m.put("faces", def.faceCount);
                m.put("vertices", def.vertexCount);
            } catch (Exception | StackOverflowError e) {
                m.put("error", why(e));
            }
            models.add(m);
        }
        Prefs.editor(EDITOR_ID).put("folder", dir.toString());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("folder", dir.toString());
        out.put("models", models);
        return out;
    }

    /** One model, lit for the turntable - Browser.mesh's shape, which modelgl.js draws. */
    synchronized Map<String, Object> preview(String name) throws IOException {
        Path file = name == null ? null : files.get(name);
        if (file == null)
            throw new Engine.Refused("Open the folder again - " + name + " is not in it");
        if (!Files.isRegularFile(file)) throw new Engine.Refused(name + " is not there any more");
        ModelDefinition def;
        try {
            def = decode(Files.readAllBytes(file));
        } catch (Exception | StackOverflowError e) {
            throw new Engine.Refused(name + " is not a model the client can read: " + why(e));
        }
        GroundTextures source = textures();
        Models3D.Lit lit = Models3D.lit(def, List.of(), List.of(), source);
        // Counted from the model, not the lit mesh: a face whose texture could
        // not be found is drawn in its colour, and the mesh no longer says it
        // wanted one.
        int textured = 0, missing = 0;
        for (int f = 0; def.faceTextures != null && f < def.faceCount; f++) {
            int t = def.faceTextures[f];
            if (t < 0) continue;
            textured++;
            if (source == null || source.texels(t) == null) missing++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("faces", def.faceCount);
        out.put("vertices", def.vertexCount);
        out.put("textured", textured);
        out.put("untextured", missing);
        out.put("hasCache", source != null);
        out.put("model", Browser.mesh(lit, source));
        // Only a model with vertex groups (labels) can be moved by an animation; the rest are drawn
        // as they are.
        out.put("animatable", def.hasVertexGroups());
        return out;
    }

    /**
     * Animation [seq] from the cache chosen in Settings, played on model [name]: every frame, as
     * the Browser and the NPC Manager play them. A loose model has no animation of its own, so any
     * of the cache's can be tried on it; one made for another model moves the wrong parts, as it
     * would in game.
     */
    synchronized Map<String, Object> anim(String name, int seq) throws IOException {
        Path file = name == null ? null : files.get(name);
        if (file == null)
            throw new Engine.Refused("Open the folder again - " + name + " is not in it");
        Path root = Browser.cacheRoot();
        if (root == null)
            throw new Engine.Refused(
                    "Animations come from a cache: choose one in Settings > Cache");
        if (seq < 0) throw new Engine.Refused("An animation is a number, 0 or above");
        ModelDefinition def;
        try {
            def = decode(Files.readAllBytes(file));
        } catch (Exception | StackOverflowError e) {
            throw new Engine.Refused(name + " is not a model the client can read: " + why(e));
        }
        if (!def.hasVertexGroups())
            throw new Engine.Refused(name + " has no vertex groups, so no animation can move it");
        GroundTextures source = textures();
        List<Object> frames =
                Browser.frames(def, root, seq, m -> Models3D.lit(m, List.of(), List.of(), source));
        if (frames.isEmpty()) {
            throw new Engine.Refused(
                    "Animation "
                            + seq
                            + " has no frames this view can play: it is not in the cache, or it"
                            + " is a skeletal one");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("seq", seq);
        out.put("frames", frames);
        return out;
    }

    /**
     * RuneLite's loader, as the client decodes a model. It reads past the end of a damaged file
     * rather than saying so, which is what the reason shows.
     */
    private static ModelDefinition decode(byte[] data) {
        if (data.length < 2) throw new IllegalArgumentException("the file is empty");
        ModelDefinition def = new ModelLoader().load(0, data);
        if (def.faceCount <= 0 || def.vertexCount <= 0)
            throw new IllegalArgumentException("it has no faces");
        return def;
    }

    private static String why(Throwable e) {
        if (e instanceof StackOverflowError) return "the file is damaged";
        if (e instanceof IndexOutOfBoundsException
                || e instanceof java.nio.BufferUnderflowException
                || (e instanceof IllegalArgumentException
                        && String.valueOf(e.getMessage()).startsWith("newPosition"))) {
            // Reading past the end, or at a negative index: the counts and
            // offsets in the file do not fit its own data.
            return "the file is damaged: its data does not fit together";
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    /** The chosen cache's textures, read once per cache - Settings can change it at any time. */
    private GroundTextures textures() {
        Path root = Browser.cacheRoot();
        if (!Objects.equals(root, texturesFrom) || !texturesRead) {
            texturesFrom = root;
            texturesRead = true;
            textures = root == null ? null : GroundTextures.from(root.toFile());
        }
        return textures;
    }
}
