package com.ucm.engine;

import static com.ucm.engine.Encode.b64;
import static com.ucm.engine.Encode.png;

import com.ucm.Caches;
import com.ucm.GameUnits;
import com.ucm.Prefs;
import com.ucm.Settings;
import com.ucm.cache.AreaSprites;
import com.ucm.cache.CacheBytes;
import com.ucm.cache.IconObjects;
import com.ucm.cache.LocKind;
import com.ucm.cache.MapFormat;
import com.ucm.item.ItemCache;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelMerge;
import com.ucm.render.GroundTextures;
import com.ucm.render.Locs3D;
import com.ucm.render.MapRender;
import com.ucm.render.Npcs3D;
import com.ucm.render.Rgb;
import com.ucm.render.Surface3D;
import com.ucm.render.Terrain;
import com.ucm.render.gl.SceneMeshes;
import com.ucm.toml.CachePaths;
import com.ucm.toml.Defs;
import com.ucm.toml.FloorColours;
import com.ucm.toml.ItemSpawns;
import com.ucm.toml.Layers;
import com.ucm.toml.MapIcons;
import com.ucm.toml.MapLibrary;
import com.ucm.toml.NpcSpawns;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The World Editor, from the engine's side: a region open for inspecting, drawn three ways.
 *
 * <p>The Swing editor ({@code MapEditorPanel}) did everything in one panel. Here the engine holds
 * the region and its definitions and answers questions about them; the page draws. The three views
 * split like this:
 *
 * <ul>
 *   <li><b>Flags</b> - the tile grid - is drawn by the page from {@link #tiles}, which carries
 *       every fact the grid and its hover card show.
 *   <li><b>Map</b> is {@link MapRender}'s own picture, sent as an image ({@link #picture}): the
 *       ground blend and the plane compositing are worth having exactly once.
 *   <li><b>3D</b> is drawn on the page's graphics card from the triangles the Swing editor's GPU
 *       path draws from - each pass captured once by {@link SceneMeshes} - so the picture is the
 *       same one, and turning it costs nothing here. The meshes are tens of megabytes for a busy
 *       region, far too much for a line of JSON, so each goes to a file the shell hands the page as
 *       bytes ({@link #mesh}).
 * </ul>
 *
 * <p>The model building - which objects a plane draws, the bridge rule, the roofs pulled down from
 * the planes above, the npcs and ground items - follows {@code MapEditorPanel} line for line, so
 * both editors show the same world.
 */
final class World {

    /** Shared with the Swing editor, so either one reopens where the other left off. */
    static final String EDITOR_ID = "map-editor";

    /** Pixels per tile in a map picture when the page does not say. */
    static final int PICTURE_CELL = 16;

    static final String LAST_REGION = "lastRegion";

    private static final int GRID = RegionToml.SIZE;
    private static final int PLANES = RegionToml.PLANES;

    /**
     * Fields of a selection ref: "t:x:y:plane", "o:x:y:plane:slot", or "n:" / "i:" and an index.
     */
    private static final int REF_KIND = 0,
            REF_X = 1,
            REF_Y = 2,
            REF_PLANE = 3,
            REF_SLOT = 4,
            REF_INDEX = 1;

    /** A ref routed to another area: "b:dx:dy:" and then the area's own ref. */
    private static final int ROUTED_FIELDS = 4, ROUTED_DX = 1, ROUTED_DY = 2, ROUTED_REF = 3;

    /** Bits of a tile's flags as the page reads them (world.js): blocked, bridge, stored. */
    private static final int TILE_BLOCKED = 1, TILE_BRIDGE = 2, TILE_STORED = 4;

    /** A tile ring is x0, y0, x1, y1 and plane; one in another area adds its dx and dy. */
    private static final int RING_FIELDS = 5;

    /** A box of tiles: its corners, west/south then east/north. */
    private static final int BOX_X0 = 0, BOX_Y0 = 1, BOX_X1 = 2, BOX_Y1 = 3;

    /** What a paste touched, for {@link #edited}: terrain, objects, spawns. */
    private static final int TOUCHED_TERRAIN = 0, TOUCHED_OBJECTS = 1, TOUCHED_SPAWNS = 2;

    private static final int TOUCHED_KINDS = 3;

    /** The largest pixel cell of the flat map picture. */
    private static final int MAX_CELL = 32;

    /** How far past half a region the neighbouring areas' spots reach, in tiles. */
    private static final double SPOT_MARGIN_TILES = 1.5;

    /** A polynomial hash's seed and multiplier. */
    private static final long HASH_SEED = 1125899906842597L;

    private static final int HASH_PRIME = 31;

    /** Random bytes in a blob folder's token. */
    private static final int TOKEN_BYTES = 16;

    private static final Pattern REGION_DIR = Pattern.compile("^(\\d+)_(\\d+)$");

    /** Where a map with no region of its own stands for its heights - see previewOrigin. */
    private static final int PREVIEW_REGION_X = 50, PREVIEW_REGION_Y = 50;

    /** Mesh parts the page can ask for: the ground, each object kind, and the npcs. */
    private static final List<String> PARTS =
            List.of("ground", "WALL", "DECORATION", "SCENERY", "ROOF", "GROUND", "npcs");

    // --- the cache ----------------------------------------------------------------------

    private Path root;
    private CachePaths paths;

    // --- the region being worked on -----------------------------------------------------
    //
    // Every region on screen can be edited (see Area). These fields are the one
    // being worked on right now - the active area - so the commands below read
    // and write "the region" without knowing there are others; activate() swaps
    // another area into them.

    private Path file;
    private RegionToml region;
    private int baseX = -1, baseY = -1;
    private boolean dirty;

    /** Bumped by anything that changes what the page shows. */
    private int version;

    /**
     * Bumped by anything that changes one part of the 3D scene, so the page fetches that part again
     * and keeps the rest: the ground (heights, floors, bridges), the objects and ground items, and
     * the npcs.
     */
    private int sceneGround, sceneObjects, sceneNpcs;

    private FloorColours floors;
    private ObjectDefs objectDefs;
    private Defs objectModelDefs, npcDefs;
    private ItemCache modelCache;
    private GroundTextures groundTextures;
    private MapIcons mapIcons;
    private AreaSprites areaSprites;

    /** Area id to the object placed for it when an icon is added (IconObjects), read when asked. */
    private Map<Integer, Integer> iconObjects;

    private NpcSpawns spawns;

    /**
     * A packed cache's server's npcs, when that is where [spawns] came from; null for a TOML
     * cache's.
     */
    private com.ucm.packed.ServerSpawns serverSpawns;

    private ItemSpawns itemSpawns;
    private MapRender render;
    private Terrain terrain;
    private SceneMeshes meshes;
    private final Map<String, RegionToml> edgeRegions = new HashMap<>();
    private Map<String, Path> libraryByRegion;

    /** Ground per plane, and the plane above's for bridge decks. */
    private Map<Integer, MapRender.Ground[][]> grounds = new HashMap<>();

    /** The objects a plane draws, for one setting of Roofs. See locModels. */
    private List<Locs3D.Placed> locModels;

    private int locPlane = -1;
    private long locScene = -1;
    private boolean locRoofs;

    private List<Npcs3D.Placed> npcModels;
    private List<NpcSpawns.Spawn> npcModelSpawns;
    private int npcPlane = -1;
    private long npcScene = -1;

    private static Path cacheRoot() {
        File configured = Settings.cache();
        if (configured == null || !configured.isDirectory()) return null;
        CachePaths p = CachePaths.from(configured.toPath());
        return p.resolved() ? p.tomlRoot() : null;
    }

    /** Settings can move the cache at any time; a region from the old one is closed. */
    private void follow() {
        Path wanted = cacheRoot();
        if (Objects.equals(wanted, root)) return;
        root = wanted;
        paths = wanted == null ? null : CachePaths.from(wanted);
        close();
    }

    private void need() {
        follow();
        if (root == null) throw new Engine.Refused("No cache set - choose one in Settings");
    }

    /**
     * A request about the open regions. Starts with the focus - the one the flat views and the
     * header describe - active, whatever the request before left behind.
     */
    private void needRegion() {
        need();
        if (anchor == null) throw new Engine.Refused("Open a region first");
        activate(focus);
    }

    private void close() {
        areas.clear();
        anchor = active = focus = null;
        origin = null;
        step = null;
        edgeBefore.clear();
        onDisk.clear();
        file = null;
        region = null;
        baseX = baseY = -1;
        dirty = false;
        undo.clear();
        redo.clear();
        render = null;
        terrain = null;
        meshes = null;
        spawns = null;
        serverSpawns = null;
        itemSpawns = null;
        edgeRegions.clear();
        libraryByRegion = null;
        forgetScene();
        version++;
    }

    /** Everything built from the region, for the next question to build again. */
    private void forgetScene() {
        changed(true, true, true);
    }

    /** Which parts of the scene an edit changed, for them - and only them - to be built again. */
    private void changed(boolean ground, boolean objects, boolean npcs) {
        version++;
        if (ground) {
            grounds.clear();
            sceneGround++;
        }
        if (ground || objects) {
            locModels = null;
            sceneObjects++;
        }
        if (ground || npcs) {
            npcModels = null;
            npcModelSpawns = null;
            sceneNpcs++;
        }
    }

    /** What a mesh part was captured from: objects stand on the ground, and so do npcs. */
    private long sceneOf(String part) {
        return switch (part) {
            case "ground" -> sceneGround;
            case "npcs" -> pair(sceneGround, sceneNpcs);
            default -> pair(sceneGround, sceneObjects);
        };
    }

    // --- state and the region list ------------------------------------------------------

    synchronized Map<String, Object> state() {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hasCache", root != null);
        out.put("root", root == null ? null : root.toString());
        String last = Prefs.editor(EDITOR_ID).get(LAST_REGION, null);
        out.put("last", last != null && Files.isRegularFile(Path.of(last)) ? last : null);
        out.put("open", region == null ? null : document());
        return out;
    }

    /** One region.toml a layer holds. */
    private record FoundRegion(int x, int y, String layer, Path toml) {}

    /**
     * Every region in every layer, patches ahead of stock where a region is in both (RegionPicker).
     */
    synchronized Map<String, Object> regions() {
        need();
        List<Map<String, Object>> out = new ArrayList<>();
        List<FoundRegion> found = new ArrayList<>();
        for (String layer : Layers.byPriority(root)) {
            Path dir = root.resolve(layer).resolve("region");
            if (!Files.isDirectory(dir)) continue;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                for (Path sub : stream) {
                    Matcher m = REGION_DIR.matcher(sub.getFileName().toString());
                    Path toml = sub.resolve("region.toml");
                    if (m.matches() && Files.isRegularFile(toml)) {
                        found.add(
                                new FoundRegion(
                                        Integer.parseInt(m.group(1)),
                                        Integer.parseInt(m.group(2)),
                                        layer,
                                        toml));
                    }
                }
            } catch (IOException ignored) {
                // A half-built cache lists what it has.
            }
        }
        found.sort(
                Comparator.comparingInt((FoundRegion r) -> MapFormat.regionId(r.x(), r.y()))
                        .thenComparingInt(r -> Layers.priority(r.layer())));
        for (FoundRegion r : found) {
            Map<String, Object> row = new LinkedHashMap<>();
            int x = r.x(), y = r.y();
            row.put("name", x + "_" + y);
            row.put("x", x);
            row.put("y", y);
            row.put("id", MapFormat.regionId(x, y));
            row.put("layer", r.layer());
            row.put("stock", Layers.isStock(r.layer()));
            row.put("file", r.toml().toString());
            row.put("path", root.relativize(r.toml()).toString());
            out.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("regions", out);
        result.put("root", root.toString());
        // From a packed cache every region is the view's one layer: the page names the packed cache
        // instead
        // of a layer and a view file, as the World Editor's header does.
        if (PackedSource.inView(root)) {
            result.put("packedSource", PackedSource.sourcePath());
            Path customs = PackedSource.customMaps();
            if (customs != null) result.put("customMaps", customs.toString());
        }
        return result;
    }

    // --- opening ------------------------------------------------------------------------

    /**
     * Reads a region, normalising line endings so a round trip stays exact (MapEditorPanel.load).
     */
    synchronized Map<String, Object> open(String path) throws IOException {
        need();
        if (path == null || path.isBlank()) throw new Engine.Refused("Which region?");
        Path at = Path.of(path);
        if (!Files.isRegularFile(at))
            throw new Engine.Refused("There is no region file at " + path);
        RegionToml read;
        try {
            read =
                    RegionToml.parse(
                            Files.readString(at, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        } catch (Exception e) {
            throw new Engine.Refused("Could not read " + at.getFileName() + ": " + e.getMessage());
        }
        close();
        region = read;
        file = at;
        readOrigin(at);
        origin =
                baseX >= 0
                        ? new int[] {baseX / GRID, baseY / GRID}
                        : MapLibrary.suggestedRegion(file);
        int[] named = baseX >= 0 ? origin : previewOrigin();
        String label =
                baseX >= 0
                        ? origin[0] + "_" + origin[1]
                        : origin != null
                                ? origin[0] + "_" + origin[1] + " (library)"
                                : at.getParent().getFileName().toString();
        anchor = new Area(0, 0, 0, label, named[0], named[1], at, baseX, baseY);
        anchor.savedText = region.serialize();
        areas.add(anchor);
        active = focus = anchor;
        floors = FloorColours.near(root);
        objectDefs = ObjectDefs.near(root);
        npcDefs = Caches.npcs(paths);
        objectModelDefs = Caches.objects(paths);
        int[] shown = shownAt();
        render = new MapRender(region, floors, objectDefs, shown[0], shown[1], edgeLookup());
        terrain = Terrain.of(region, shown[0], shown[1], edgeLookup());
        // Decoded lazily per texture, so a region that uses three does not pay for four hundred.
        groundTextures = GroundTextures.from(root.toFile());
        mapIcons = MapIcons.read(root);
        areaSprites = AreaSprites.open(root);
        iconObjects = null;
        modelCache = Caches.items(root.toFile());
        // From a packed cache's server: the npcs it places (its game cache, less removed.json, plus
        // spawns.json), edited
        // here and saved into its data/npcs files (ServerSpawns). The cache has none of its own,
        // and a TOML cache's
        // spawn folder is that cache's server's.
        serverSpawns = null;
        if (PackedSource.inView(root) && PackedSource.source() != null) {
            Defs names = npcDefs;
            serverSpawns =
                    com.ucm.packed.ServerSpawns.read(
                            PackedSource.layout(),
                            id -> {
                                Defs.Def d = names == null ? null : names.get(id);
                                return d == null ? null : d.name;
                            });
        }
        spawns = serverSpawns != null ? serverSpawns.spawns() : NpcSpawns.load(paths.npcSpawnDir());
        itemSpawns = ItemSpawns.load(paths.itemSpawnDir());
        npcsSaved = spawns == null ? Map.of() : spawns.snapshot();
        itemsSaved = itemSpawns == null ? Map.of() : itemSpawns.snapshot();
        anchor.savedSpawns = spawnsIn(anchor);
        render.setSpawns(spawns, baseX, baseY);
        render.setItems(itemSpawns);
        meshes = new SceneMeshes();
        Prefs.editor(EDITOR_ID).put(LAST_REGION, at.toAbsolutePath().toString());
        return document();
    }

    private void readOrigin(Path at) {
        baseX = baseY = -1;
        Path parent = at.getParent();
        if (parent == null) return;
        Matcher m = REGION_DIR.matcher(parent.getFileName().toString());
        if (m.matches()) {
            baseX = Integer.parseInt(m.group(1)) * GRID;
            baseY = Integer.parseInt(m.group(2)) * GRID;
        }
    }

    /**
     * Where the region being worked on is drawn: its own region, or a stand-in for a library map.
     */
    private int[] shownAt() {
        return new int[] {active.rx, active.ry};
    }

    private int[] previewOrigin() {
        int[] named = MapLibrary.suggestedRegion(file);
        return named != null ? named : new int[] {PREVIEW_REGION_X, PREVIEW_REGION_Y};
    }

    /** The region the first one opened is, which every other on screen is placed from - or null. */
    private int[] namedOrigin() {
        return origin;
    }

    /** Whether the set on screen is library maps, which only ever sit beside each other. */
    private boolean openIsLibraryMap() {
        Path folder = anchor == null ? null : anchor.file.getParent();
        return folder != null
                && folder.getParent() != null
                && MapLibrary.FOLDER.equals(folder.getParent().getFileName().toString());
    }

    /**
     * The regions around one, for the height seams and the underlay blend: one on screen as it is
     * now, unsaved edits and all; past those, the one on disk.
     */
    private Terrain.Neighbours edgeLookup() {
        return (rx, ry) -> {
            for (Area a : areas) {
                if (a.rx == rx && a.ry == ry) return regionOf(a);
            }
            if (namedOrigin() == null) return null;
            String name = rx + "_" + ry;
            if (!edgeRegions.containsKey(name)) edgeRegions.put(name, previewRegion(rx, ry));
            return edgeRegions.get(name);
        };
    }

    private Map<String, Path> libraryByRegion() {
        if (libraryByRegion == null) {
            libraryByRegion = new HashMap<>();
            if (openIsLibraryMap()) {
                for (MapLibrary.Entry e : MapLibrary.list(anchor.file.getParent().getParent())) {
                    if (e.suggestedRegion != null && !e.regionFile().equals(anchor.file)) {
                        libraryByRegion.putIfAbsent(e.suggestedRegion, e.regionFile());
                    }
                }
            }
        }
        return libraryByRegion;
    }

    /** Beside a library map only other library maps; beside a cache region the cache's own. */
    private RegionToml previewRegion(int rx, int ry) {
        Path at = regionFile(rx, ry);
        if (at == null) return null;
        try {
            return RegionToml.parse(
                    Files.readString(at, StandardCharsets.UTF_8).replace("\r\n", "\n"));
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * The file a region beside the open ones comes from: the library's, or the cache's top layer.
     */
    private Path regionFile(int rx, int ry) {
        if (openIsLibraryMap()) return libraryByRegion().get(rx + "_" + ry);
        if (root == null) return null;
        for (String layer : Layers.byPriority(root)) {
            Path at =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(rx + "_" + ry)
                            .resolve("region.toml");
            if (Files.isRegularFile(at)) return at;
        }
        return null;
    }

    /**
     * An object definition just written into the cache (the Model Viewer's Use as object): read
     * again when next drawn.
     */
    synchronized void objectAdded(int id) {
        if (objectDefs != null) objectDefs.forget(id);
        if (objectModelDefs != null) objectModelDefs.added(id);
    }

    // --- the region in focus, elsewhere ----------------------------------------------------

    /**
     * The region in focus, unsaved edits included, written as a one-region .pack ({@link
     * com.ucm.toml.PackMaps}) to [target]. Nothing it was read from changes, and it stays unsaved:
     * a copy taken, not a save.
     */
    synchronized Map<String, Object> exportPack(String target) throws IOException {
        needRegion();
        if (target == null || target.isBlank())
            throw new Engine.Refused("Where should the pack go?");
        activate(focus);
        Path out = Path.of(target);
        if (!com.ucm.toml.PackMaps.isPack(out))
            out = out.resolveSibling(out.getFileName() + com.ucm.toml.PackMaps.EXTENSION);
        Files.write(
                out,
                com.ucm.toml.PackMaps.write(
                        List.of(new com.ucm.toml.PackMaps.Region(focus.rx, focus.ry, region))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("file", out.toString());
        result.put(
                "said",
                "Exported "
                        + focus.name
                        + " to "
                        + out.getFileName()
                        + "  ·  a copy: nothing it was read from changed");
        return result;
    }

    /** The same copy kept in the map library under [name], to open and work on there. */
    synchronized Map<String, Object> keepInLibrary(String name) throws IOException {
        needRegion();
        activate(focus);
        String text = region.serialize();
        return Engine.LIBRARY.keep(
                name == null || name.isBlank() ? focus.name : name.trim(),
                text,
                focus.rx,
                focus.ry,
                "World Editor: " + focus.name);
    }

    /**
     * The region in focus replaced by a map from elsewhere: a library map by its [key], or the map
     * in .pack or .dat [paths] - the one for this region, when they hold several. One that brings
     * only terrain, or only objects, replaces only that half. An edit like any other: undone in one
     * step, and written only by Save.
     */
    synchronized Map<String, Object> replaceFrom(List<Object> paths, String key)
            throws IOException {
        needRegion();
        RegionToml incoming;
        boolean terrainToo = true, objectsToo = true;
        String from;
        if (key != null && !key.isBlank()) {
            com.ucm.toml.MapLibrary.Entry e = Engine.LIBRARY.entry(key);
            incoming = RegionToml.parse(Files.readString(e.regionFile(), StandardCharsets.UTF_8));
            from = "\"" + e.name + "\" from the map library";
        } else {
            List<Path> files = new ArrayList<>();
            if (paths != null)
                for (Object p : paths) if (p != null) files.add(Path.of(String.valueOf(p)));
            if (files.isEmpty()) throw new Engine.Refused("Which file?");
            com.ucm.toml.DatMaps.Result read = com.ucm.toml.DatMaps.read(files);
            if (read.maps.isEmpty())
                throw new Engine.Refused("None of those files is a map this can read");
            com.ucm.toml.DatMaps.Found found = null;
            if (read.maps.size() == 1) {
                found = read.maps.get(0);
            } else {
                for (com.ucm.toml.DatMaps.Found f : read.maps) {
                    if (f.regionX == focus.rx && f.regionY == focus.ry) found = f;
                }
                if (found == null) {
                    List<String> names = new ArrayList<>();
                    for (com.ucm.toml.DatMaps.Found f : read.maps)
                        names.add(f.hasRegion() ? f.regionX + "_" + f.regionY : f.name);
                    throw new Engine.Refused(
                            "Those files hold "
                                    + read.maps.size()
                                    + " maps ("
                                    + String.join(", ", names)
                                    + ") and none of them is "
                                    + focus.name
                                    + ". Pick the one file to use.");
                }
            }
            incoming = found.toRegion();
            terrainToo = found.terrain != null;
            objectsToo = found.landscape != null;
            from = found.sources();
        }
        activate(focus);
        beginEdit();
        try {
            snapshot();
            RegionToml next =
                    terrainToo && objectsToo
                            ? incoming
                            : combine(
                                    terrainToo ? incoming : region, objectsToo ? incoming : region);
            if (next.serialize().equals(region.serialize())) {
                dropStep();
                return unchanged(focus.name + " is already the same as " + from);
            }
            region = next;
            edited(true, true, false);
            String half =
                    terrainToo && objectsToo
                            ? ""
                            : terrainToo
                                    ? " (its terrain; the objects stay)"
                                    : " (its objects; the terrain stays)";
            return answer(
                    "Replaced "
                            + focus.name
                            + " with "
                            + from
                            + half
                            + "  ·  Save writes it, Undo takes it back",
                    List.of());
        } finally {
            step = null;
            edgeBefore.clear();
        }
    }

    /** A region with [terrain]'s floors and heights and [objects]' objects. */
    private static RegionToml combine(RegionToml terrain, RegionToml objects) {
        RegionToml out = RegionToml.parse(terrain.serialize());
        for (int z = 0; z < PLANES; z++) {
            for (int x = 0; x < GRID; x++) {
                for (int y = 0; y < GRID; y++) {
                    RegionToml.Tile had = out.peek(x, y, z);
                    if (had != null) had.objects.clear();
                    RegionToml.Tile src = objects.peek(x, y, z);
                    if (src != null && !src.objects.isEmpty()) {
                        for (RegionToml.Loc loc : src.objects)
                            out.tile(x, y, z)
                                    .objects
                                    .add(new RegionToml.Loc(loc.id, loc.attributes));
                    }
                }
            }
        }
        return out;
    }

    /**
     * Unsaved work let go: every region on screen and the spawns read again from disk, the same
     * regions still on screen in the same places.
     */
    synchronized Map<String, Object> discard() throws IOException {
        needRegion();
        List<int[]> beside = new ArrayList<>();
        for (Area a : areas) if (a != anchor) beside.add(new int[] {a.dx, a.dy});
        int[] focusAt = {focus.dx, focus.dy};
        Map<String, Object> out = open(anchor.file.toString());
        for (int[] d : beside) {
            try {
                addNeighbour(d[0], d[1]);
            } catch (Engine.Refused gone) {
                // Deleted from disk in the meantime: it stays off.
            }
        }
        Area was = areaAt(focusAt[0], focusAt[1]);
        if (was != null) focus = was;
        activate(focus);
        return beside.isEmpty() ? out : document();
    }

    // --- the document -------------------------------------------------------------------

    /**
     * The document: the region in focus - the one the flat views and the header show - with, for
     * the 3D view, every region on screen and what each part of it was last built from. Unsaved is
     * any region on screen, or any spawn file.
     */
    synchronized Map<String, Object> document() {
        needRegion();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("scenes", scenes(anchor));
        out.put("file", file.toString());
        out.put(
                "path",
                root != null && file.startsWith(root)
                        ? root.relativize(file).toString()
                        : file.toString());
        List<String> changed = new ArrayList<>();
        for (Area a : areas) if (dirtyOf(a)) changed.add(a.name);
        out.put("dirty", !changed.isEmpty() || spawnsDiffer());
        out.put("changed", changed);
        out.put("focus", List.of(focus.dx, focus.dy));
        out.put("focusName", focus.name);
        out.put("canUndo", !undo.isEmpty());
        out.put("canRedo", !redo.isEmpty());
        out.put("undoSaid", undo.isEmpty() ? null : undo.peek().said());
        out.put("redoSaid", redo.isEmpty() ? null : redo.peek().said());
        out.put("clip", clip == null || clip.isEmpty() ? null : describe(clip));
        out.put("clipShape", clip == null || clip.isEmpty() ? null : clipShape(clip));
        boolean library = openIsLibraryMap();
        out.put("library", library);
        if (baseX >= 0) {
            int rx = baseX / GRID, ry = baseY / GRID;
            out.put("name", rx + "_" + ry);
            out.put("regionId", MapFormat.regionId(rx, ry));
            out.put("base", List.of(baseX, baseY));
            out.put("layer", layerOf(file));
            Path into = saveTarget(focus);
            out.put("savesTo", into.equals(file) ? null : layerOf(into));
            // A packed cache's view is not saved into (World.save): the page says so, and shows
            // where the region
            // really comes from rather than the view's own file.
            // From a server's packed cache the region saves into that server's customs/maps
            // instead.
            boolean fromPacked = PackedSource.inView(into);
            Path customs = fromPacked ? PackedSource.customMaps() : null;
            out.put("readOnly", fromPacked && customs == null);
            if (fromPacked) {
                out.put("packedSource", PackedSource.sourcePath());
                out.put("savesTo", null);
                if (customs != null) out.put("customMaps", customs.toString());
            }
        } else {
            Path folder = file.getParent();
            out.put(
                    "name",
                    library ? folder.getFileName().toString() : file.getFileName().toString());
            out.put("base", null);
            int[] at = previewOrigin();
            out.put("shownAt", at[0] + "_" + at[1]);
            out.put("shownAtNamed", MapLibrary.suggestedRegion(file) != null);
        }
        int objects = 0, stacked = 0;
        int[] blocked = new int[PLANES];
        for (int z = 0; z < PLANES; z++) {
            for (int x = 0; x < GRID; x++) {
                for (int y = 0; y < GRID; y++) {
                    RegionToml.Tile t = region.peek(x, y, z);
                    if (t != null && !t.objects.isEmpty()) {
                        objects += t.objects.size();
                        if (t.objects.size() > 1) stacked++;
                    }
                }
            }
        }
        for (int[] t : region.blockedTiles()) {
            if (t[2] >= 0 && t[2] < PLANES) blocked[t[2]]++;
        }
        out.put("objects", objects);
        out.put("stacked", stacked);
        out.put("blocked", Arrays.stream(blocked).boxed().toList());
        List<Integer> npcs = new ArrayList<>();
        for (int z = 0; z < PLANES; z++)
            npcs.add(spawns == null || baseX < 0 ? 0 : spawns.inRegion(baseX, baseY, z).size());
        out.put("npcs", npcs);
        out.put("npcSpawns", spawns == null ? 0 : spawns.count());
        out.put("neighbours", neighbourRows());
        out.put("anchorName", anchor.name);
        out.put("anchorDirty", dirtyOf(anchor));
        return out;
    }

    private String layerOf(Path at) {
        if (root == null || !at.startsWith(root)) return null;
        Path rel = root.relativize(at);
        return rel.getNameCount() > 0 ? rel.getName(0).toString() : null;
    }

    // --- the flags grid -----------------------------------------------------------------

    /**
     * Everything the flags grid and the hover card show about one plane, tile by tile, so the page
     * can draw and describe it without asking again.
     *
     * <p>Tiles are numbered {@code x * 64 + y}. Per tile: whether it is blocked or bridged, its
     * stored height, overlay and underlay, and the colour the Surface shading paints it (the
     * cache's own floor colours, or -1). Objects, npcs, items and minimap icons are lists, each
     * entry carrying its tile.
     */
    synchronized Map<String, Object> tiles(int plane) {
        needRegion();
        plane = planeOf(plane);
        int n = GRID * GRID;
        int[] flags = new int[n],
                height = new int[n],
                overlay = new int[n],
                underlay = new int[n],
                surface = new int[n];
        List<Map<String, Object>> objects = new ArrayList<>();
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                int i = x * GRID + y;
                RegionToml.Tile tile = region.peek(x, y, plane);
                flags[i] =
                        (region.blocked(x, y, plane) ? TILE_BLOCKED : 0)
                                | (region.bridge(x, y) ? TILE_BRIDGE : 0)
                                | (tile != null ? TILE_STORED : 0);
                height[i] = tile == null || tile.height == null ? -1 : tile.height;
                overlay[i] = tile == null || tile.overlay == null ? -1 : tile.overlay;
                underlay[i] =
                        tile == null || tile.attrUnderlay == null
                                ? -1
                                : tile.attrUnderlay - MapFormat.UNDERLAY_BASE;
                surface[i] = surfaceColour(tile);
                if (tile == null) continue;
                for (int slot = 0; slot < tile.objects.size(); slot++) {
                    RegionToml.Loc loc = tile.objects.get(slot);
                    ObjectDefs.Def def = objectDefs.get(loc.id);
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("x", x);
                    o.put("y", y);
                    o.put("slot", slot);
                    o.put("id", loc.id);
                    o.put("type", loc.type());
                    o.put("rot", loc.rotation());
                    o.put("clips", def.blocks(loc.type()));
                    if (def.mapIcon >= 0) o.put("icon", def.mapIcon);
                    objects.add(o);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("plane", plane);
        out.put("flags", b64(flags));
        out.put("height", b64(height));
        out.put("overlay", b64(overlay));
        out.put("underlay", b64(underlay));
        out.put("surface", b64(surface));
        out.put("objects", objects);
        out.put("npcs", npcRows(plane));
        out.put("items", itemRows(plane));
        out.put("icons", wrap(iconRows(plane), focus));
        out.put("focus", List.of(focus.dx, focus.dy));
        return out;
    }

    /**
     * Surface shading: the overlay's floor colour, else the underlay's (MapEditorPanel.background).
     */
    private int surfaceColour(RegionToml.Tile tile) {
        if (tile == null) return -1;
        if (tile.overlay != null) {
            Color c = floors.overlay(tile.overlay - MapFormat.OVERLAY_BASE);
            if (c != null) return c.getRGB() & Rgb.MASK;
        }
        if (tile.attrUnderlay != null) {
            Color c = floors.underlay(tile.attrUnderlay - MapFormat.UNDERLAY_BASE);
            if (c != null) return c.getRGB() & Rgb.MASK;
        }
        return -1;
    }

    private List<Map<String, Object>> npcRows(int plane) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (spawns == null || baseX < 0) return out;
        for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, plane)) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("x", sp.x - baseX);
            o.put("y", sp.y - baseY);
            o.put("id", sp.id);
            o.put("name", sp.name == null ? "" : sp.name);
            out.add(o);
        }
        return out;
    }

    private List<Map<String, Object>> itemRows(int plane) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (itemSpawns == null || baseX < 0) return out;
        for (ItemSpawns.Spawn sp : itemSpawns.inRegion(baseX, baseY, plane)) {
            out.add(Map.of("x", sp.x - baseX, "y", sp.y - baseY, "id", sp.id));
        }
        return out;
    }

    /**
     * Minimap icons on a plane, each with whether it has wandered from the thing it marks
     * (MapEditorPanel.paintMapIconMarks).
     */
    private List<Map<String, Object>> iconRows(int plane) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                if (tile == null) continue;
                for (int slot = 0; slot < tile.objects.size(); slot++) {
                    RegionToml.Loc loc = tile.objects.get(slot);
                    int area = objectDefs.get(loc.id).mapIcon;
                    if (area < 0) continue;
                    MapIcons.Owner owner = mapIcons.ownerOf(loc.id);
                    int[] at = owner == null ? null : iconLocator().find(owner, x, y, plane);
                    boolean adrift =
                            owner != null
                                    && (at == null
                                            || Math.abs(at[0] - x) > MapIcons.NEAR
                                            || Math.abs(at[1] - y) > MapIcons.NEAR);
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("x", x);
                    o.put("y", y);
                    o.put("ref", "o:" + x + ":" + y + ":" + plane + ":" + slot);
                    o.put("id", loc.id);
                    o.put("area", area);
                    o.put("adrift", adrift);
                    o.put("to", at != null && !adrift ? List.of(at[0], at[1]) : null);
                    out.add(o);
                }
            }
        }
        return out;
    }

    private MapIcons.Locator iconLocator() {
        return (owner, nx, ny, z) -> {
            if (owner.kind == MapIcons.Kind.NPC) {
                if (spawns == null || baseX < 0) return null;
                int[] best = null;
                int bestDistance = Integer.MAX_VALUE;
                for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, z)) {
                    if (sp.id != owner.id) continue;
                    int lx = sp.x - baseX, ly = sp.y - baseY;
                    int distance = Math.max(Math.abs(lx - nx), Math.abs(ly - ny));
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = new int[] {lx, ly};
                    }
                }
                return best;
            }
            return MapIcons.placementOf(region, owner.id, nx, ny, z, GRID);
        };
    }

    /** The area artwork for minimap icons, by area id; missing ones are left out. */
    synchronized Map<String, Object> iconSprites(List<Object> areas) throws IOException {
        need();
        if (areaSprites == null) areaSprites = AreaSprites.open(root);
        Map<String, Object> out = new LinkedHashMap<>();
        if (areas == null) return out;
        for (Object a : areas) {
            int area = ((Number) a).intValue();
            BufferedImage img = areaSprites.icon(area);
            if (img != null) out.put(String.valueOf(area), png(img));
        }
        return out;
    }

    /**
     * Every minimap icon that can be added, to choose by its picture: the area and the object
     * placed for it (IconObjects). Only areas an unnamed marker object carries are offered: adding
     * the icon of a named object would mean placing that object, a portal or a stall, which is
     * Browse and place's work. In revision 241 that is all 387 (measured 2026-12-14). Icons have no
     * names to list them by: the area table names 882 of its 1,269 areas, but those are the world
     * map's place labels (Lumbridge, Falador), never an icon's.
     */
    synchronized Map<String, Object> iconChoices() throws IOException {
        needRegion();
        if (areaSprites == null) areaSprites = AreaSprites.open(root);
        if (iconObjects == null) iconObjects = IconObjects.read(root, objectDefs);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : new java.util.TreeMap<>(iconObjects).entrySet()) {
            if (!areaSprites.areas().contains(e.getKey())) continue;
            if (!objectDefs.get(e.getValue()).name.isBlank()) continue;
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("area", e.getKey());
            c.put("object", e.getValue());
            out.add(c);
        }
        return Map.of("choices", out);
    }

    /**
     * A minimap icon as the picker lists it: by its area, the number its picture is filed under.
     */
    private String iconName(int objectId) {
        return "#" + objectDefs.get(objectId).mapIcon;
    }

    // --- the map picture ----------------------------------------------------------------

    /**
     * The Map view, as {@link MapRender} paints it: {@code cell} pixels a tile, north up. The page
     * scales it; it is drawn at a size that stays sharp at the zooms people use.
     */
    synchronized Map<String, Object> picture(
            int plane, int cell, boolean objects, boolean walls, boolean npcs, boolean upper)
            throws IOException {
        needRegion();
        plane = planeOf(plane);
        cell = Math.max(1, Math.min(MAX_CELL, cell));
        BufferedImage img =
                new BufferedImage(GRID * cell, GRID * cell, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        render.paint(g, plane, cell, objects, walls, npcs, upper);
        g.dispose();
        return Map.of("version", version, "plane", plane, "cell", cell, "image", png(img));
    }

    // --- the 3D scene -------------------------------------------------------------------

    /**
     * Heights for the 3D view's grid, its tile rings and for working out which tile is under the
     * pointer: every tile corner of the plane (65 by 65, x major), every tile's own height, and -
     * where a bridge carries the plane above - that deck's corners and which tiles it covers.
     */
    /** A region alongside's corners, for ringing what is picked in it. */
    synchronized Map<String, Object> surface(int plane, int dx, int dy) {
        needRegion();
        plane = planeOf(plane);
        Area a = areaAt(dx, dy);
        if (a == null || a == anchor)
            throw new Engine.Refused("That region is not shown alongside");
        activate(a);
        int c = GRID + 1;
        int[] corners = new int[c * c];
        for (int x = 0; x < c; x++) {
            for (int y = 0; y < c; y++) corners[x * c + y] = terrain.cornerHeight(x, y, plane);
        }
        int[] tiles = new int[GRID * GRID];
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) tiles[x * GRID + y] = terrain.tileHeight(x, y, plane);
        }
        return Map.of(
                "plane",
                plane,
                "dx",
                dx,
                "dy",
                dy,
                "corners",
                b64(corners),
                "tiles",
                b64(tiles),
                "scene",
                sceneOf("ground"));
    }

    /** The heights of the region opened first - the one the 3D view is laid out from. */
    synchronized Map<String, Object> surface(int plane) {
        needRegion();
        activate(anchor);
        plane = planeOf(plane);
        int c = GRID + 1;
        int[] corners = new int[c * c];
        for (int x = 0; x < c; x++) {
            for (int y = 0; y < c; y++) corners[x * c + y] = terrain.cornerHeight(x, y, plane);
        }
        int[] tiles = new int[GRID * GRID];
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) tiles[x * GRID + y] = terrain.tileHeight(x, y, plane);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("plane", plane);
        out.put("corners", b64(corners));
        out.put("tiles", b64(tiles));
        boolean[][] bridgeTiles = bridgeTiles();
        MapRender.Ground[][] bridgeGround = bridgeGround(plane, bridgeTiles);
        boolean[][] deck =
                bridgeGround == null
                        ? null
                        : Surface3D.deckTiles(
                                terrain, ground(plane), bridgeTiles, bridgeGround, plane);
        if (deck != null) {
            int[] deckCorners = new int[c * c];
            for (int x = 0; x < c; x++) {
                for (int y = 0; y < c; y++)
                    deckCorners[x * c + y] = terrain.cornerHeight(x, y, plane + 1);
            }
            int[] mask = new int[GRID * GRID];
            for (int x = 0; x < GRID; x++) {
                for (int y = 0; y < GRID; y++) mask[x * GRID + y] = deck[x][y] ? 1 : 0;
            }
            out.put("deckCorners", b64(deckCorners));
            out.put("deck", b64(mask));
        }
        return out;
    }

    private MapRender.Ground[][] ground(int plane) {
        return grounds.computeIfAbsent(plane, render::ground);
    }

    private boolean[][] bridgeTiles() {
        boolean[][] out = new boolean[GRID][GRID];
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) out[x][y] = region.bridge(x, y);
        }
        return out;
    }

    /** The plane above's ground, when any column of this plane is bridged. */
    private MapRender.Ground[][] bridgeGround(int plane, boolean[][] bridgeTiles) {
        boolean any = false;
        for (boolean[] column : bridgeTiles) {
            for (boolean b : column) any |= b;
        }
        return any && plane + 1 < PLANES ? ground(plane + 1) : null;
    }

    /**
     * One part of the 3D scene, captured and written for the page to fetch.
     *
     * <p>{@code part} is "ground", "npcs" or an object kind. The vertices are {@link
     * SceneMeshes#STRIDE} bytes each, in the layout the page's shaders read; the texture layers
     * they name are sent by {@link #textures}.
     */
    synchronized Map<String, Object> mesh(int plane, String part, boolean roofs)
            throws IOException {
        return mesh(plane, part, roofs, null);
    }

    /**
     * The same for a region shown alongside, when {@code beside} names one as {dx, dy}: built
     * exactly as the first one is, from its own region and heights, and answered with the slot its
     * picking ids are in and where it sits.
     */
    synchronized Map<String, Object> mesh(int plane, String part, boolean roofs, int[] beside)
            throws IOException {
        needRegion();
        plane = planeOf(plane);
        if (!PARTS.contains(part)) throw new Engine.Refused("No such part of the scene: " + part);
        SceneMeshes.Captured captured;
        long started = System.nanoTime();
        Area n = beside == null ? anchor : areaAt(beside[0], beside[1]);
        if (n == null) throw new Engine.Refused("That region is not shown alongside");
        activate(n);
        if (part.equals("ground")) {
            boolean[][] bridgeTiles = bridgeTiles();
            captured =
                    meshes.ground(
                            terrain,
                            ground(plane),
                            plane,
                            bridgeTiles,
                            bridgeGround(plane, bridgeTiles),
                            groundTextures);
        } else if (part.equals("npcs")) {
            captured = meshes.npcs(terrain, npcModels(plane), plane, groundTextures);
        } else {
            List<Locs3D.Placed> objects = locModels(plane, roofs);
            captured =
                    objects.isEmpty()
                            ? null
                            : meshes.objects(
                                    terrain,
                                    objects,
                                    plane,
                                    Locs3D.Kind.valueOf(part),
                                    groundTextures);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scene", sceneOf(part));
        out.put("plane", plane);
        out.put("part", part);
        if (n != anchor) {
            out.put("slot", n.slot);
            out.put("offset", List.of(n.offX(), n.offZ()));
        }
        out.put("roofs", roofs);
        out.put("stride", SceneMeshes.STRIDE);
        out.put("vertices", captured == null ? 0 : captured.vertices());
        out.put("textures", meshes.textureCount());
        out.put(
                "token",
                captured == null || captured.vertices() == 0 ? null : Blobs.write(captured.data()));
        out.put("millis", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return out;
    }

    /** Texture layers from {@code from} on, as RGBA, in the order the meshes number them. */
    synchronized Map<String, Object> textures(int from) {
        needRegion();
        int count = meshes.textureCount(), size = meshes.textureSize();
        from = Math.max(0, from);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("size", size);
        out.put("from", from);
        out.put("count", count);
        if (size > 0 && count > from) {
            ByteBuffer rgba = ByteBuffer.allocate((count - from) * size * size * Rgb.RGBA_BYTES);
            for (int i = from; i < count; i++) {
                for (int texel : meshes.texture(i)) {
                    rgba.put((byte) Rgb.red(texel))
                            .put((byte) Rgb.green(texel))
                            .put((byte) Rgb.blue(texel))
                            .put((byte) Rgb.CHANNEL_MAX);
                }
            }
            out.put("rgba", Base64.getEncoder().encodeToString(rgba.array()));
        }
        return out;
    }

    /**
     * Objects for one plane, built once and kept (MapEditorPanel.buildLocModels).
     *
     * <p>The plane above is read too, for two unrelated reasons: a bridged column carries this
     * level's own picture one plane up, and a building's roof lives on the planes above the floor
     * it covers, which is why Roofs pulls them down. Ground items go in last, as the scenery they
     * are drawn as.
     */
    private List<Locs3D.Placed> locModels(int z, boolean roofs) {
        if (locModels != null && locPlane == z && locRoofs == roofs && locScene == sceneOf("WALL"))
            return locModels;
        List<Locs3D.Placed> out = buildLocs(region, z, roofs);
        addGroundItems(out, z);
        locModels = out;
        locPlane = z;
        locRoofs = roofs;
        locScene = sceneOf("WALL");
        return out;
    }

    /**
     * The objects one region draws on a plane - the open one's, or a region's shown alongside, by
     * exactly the same rules so the two cannot drift apart.
     */
    private List<Locs3D.Placed> buildLocs(RegionToml src, int z, boolean roofs) {
        List<Locs3D.Placed> out = new ArrayList<>();
        Map<Long, ModelDefinition> merged = new HashMap<>();
        if (objectModelDefs != null && modelCache != null) {
            for (int x = 0; x < GRID; x++) {
                for (int y = 0; y < GRID; y++) {
                    boolean bridged = src.bridge(x, y);
                    int top = roofs ? PLANES - 1 : Math.min(z + 1, PLANES - 1);
                    for (int stored = z; stored <= top; stored++) {
                        boolean above = stored != z;
                        boolean bridgePull = above && bridged && stored == z + 1;
                        if (above && !bridgePull && !roofs) continue;
                        RegionToml.Tile tile = src.peek(x, y, stored);
                        if (tile == null) continue;
                        for (RegionToml.Loc loc : tile.objects) {
                            Locs3D.Kind kind = Locs3D.kindOf(loc.type());
                            Defs.Def def = objectModelDefs.get(loc.id);
                            ModelDefinition m = locModel(def, loc.type(), merged);
                            if (m == null) continue;
                            Locs3D.Placed placed =
                                    new Locs3D.Placed(
                                            out.size(),
                                            m,
                                            x,
                                            y,
                                            def.width,
                                            def.height,
                                            loc.rotation() * GameUnits.QUARTER_TURN,
                                            def.recolours,
                                            kind,
                                            stored,
                                            def.rotated,
                                            def.modelSizeX,
                                            def.modelSizeHeight,
                                            def.modelSizeY,
                                            loc);
                            placed.fromAbove = above && !bridgePull;
                            out.add(placed);
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Every model a placement's type asks for, joined once per id and type. */
    private ModelDefinition locModel(Defs.Def def, int type, Map<Long, ModelDefinition> cache) {
        List<Integer> ids = def.modelsFor(type);
        if (ids.isEmpty()) return null;
        if (ids.size() == 1) return modelCache.model(ids.get(0));
        long key = pair(def.id, type);
        if (cache.containsKey(key)) return cache.get(key);
        List<ModelDefinition> parts = new ArrayList<>();
        for (int id : ids) {
            ModelDefinition part = modelCache.model(id);
            if (part != null) parts.add(part);
        }
        ModelDefinition joined = ModelMerge.of(parts);
        cache.put(key, joined);
        return joined;
    }

    /** Ground items, drawn with the scenery as their inventory model with its own recolours. */
    private void addGroundItems(List<Locs3D.Placed> out, int z) {
        if (itemSpawns == null || modelCache == null || baseX < 0) return;
        for (ItemSpawns.Spawn sp : itemSpawns.inRegion(baseX, baseY, z)) {
            Integer modelId;
            List<int[]> recolours;
            try {
                ItemCache.ItemEntry entry = modelCache.load(sp.id);
                modelId = entry.getInt("inventory_model");
                recolours = entry.pairs("replace_color");
            } catch (Exception ex) {
                continue;
            }
            if (modelId == null) continue;
            ModelDefinition m = modelCache.model(modelId);
            if (m == null) continue;
            Locs3D.Placed placed =
                    new Locs3D.Placed(
                            out.size(),
                            m,
                            sp.x - baseX,
                            sp.y - baseY,
                            1,
                            1,
                            0,
                            recolours,
                            Locs3D.Kind.GROUND,
                            z);
            placed.item = sp;
            out.add(placed);
        }
    }

    /** Npc models for one plane (MapEditorPanel.npcModels), with the bridge rule. */
    private List<Npcs3D.Placed> npcModels(int z) {
        if (npcModels != null && npcPlane == z && npcScene == sceneOf("npcs")) return npcModels;
        List<Npcs3D.Placed> out = new ArrayList<>();
        List<NpcSpawns.Spawn> used = new ArrayList<>();
        if (spawns != null && npcDefs != null && modelCache != null && baseX >= 0) {
            for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, z)) {
                Defs.Def def = npcDefs.get(sp.id);
                List<ModelDefinition> parts = new ArrayList<>();
                for (int mid : def.models) {
                    ModelDefinition m = modelCache.model(mid);
                    if (m != null) parts.add(m);
                }
                ModelDefinition merged = ModelMerge.of(parts);
                if (merged == null) continue;
                int lx = sp.x - baseX, ly = sp.y - baseY;
                int stands = region.bridge(lx, ly) && z + 1 < PLANES ? z + 1 : z;
                out.add(
                        new Npcs3D.Placed(
                                used.size(),
                                merged,
                                lx,
                                ly,
                                Math.max(def.width, def.height),
                                NpcSpawns.facing(spawns.field(sp, "direction")),
                                def.scaleWidth,
                                def.scaleHeight,
                                def.recolours,
                                stands));
                used.add(sp);
            }
        }
        npcModels = out;
        npcModelSpawns = used;
        npcPlane = z;
        npcScene = sceneOf("npcs");
        return out;
    }

    // --- the regions on screen ----------------------------------------------------------
    //
    // The region opened first and every region put beside it in 3D
    // (MapEditorPanel.Neighbour), each an Area that can be edited like the
    // first. The first is the anchor: the 3D view is laid out from it, its
    // references are plain ("t:5:6:0"), and every other area's carry where it
    // sits from it ("b:0:1:t:5:6:0"). Each area draws with its picking ids in a
    // slot of its own, kept while it is on screen, so a click says which one it
    // hit; the anchor has slot zero.
    //
    // One area at a time is active - swapped into the fields the commands read
    // (activate) - and one is the focus, which the flat views and the header
    // show. Beside a library map only other library maps, and beside a cache
    // region only the cache's own.

    /**
     * How many regions the ids can tell apart: slots of a positive int
     * (MapEditorPanel.MAX_REGIONS).
     */
    private static final int MAX_REGIONS = Integer.MAX_VALUE / Surface3D.SLOT_SPAN + 1;

    /**
     * How far into a region a floor still colours the ground of the one next to it (MapRender's
     * blend).
     */
    private static final int BLEND = 5;

    private final List<Area> areas = new ArrayList<>();
    private Area anchor, active, focus;

    /**
     * The anchor's region, which the others are placed from - null for a library map that names
     * none.
     */
    private int[] origin;

    /** Whether a region is in the cache, asked once each. */
    private final Map<String, Boolean> onDisk = new HashMap<>();

    private final class Area {
        /** Where it sits from the anchor, in regions: east is +x, north is +y. */
        final int dx, dy;

        final int slot;
        final String name;

        /** The region it is drawn as, for its heights. */
        final int rx, ry;

        /** Where it is read from - and saved to, unless that is stock (see saveTarget). */
        Path file;

        /** Where its tiles are in the world, or -1 for a library map. */
        final int baseX, baseY;

        // The working state, while another area is active (see activate).
        RegionToml region;
        boolean dirty;

        /**
         * The region's text as last read or saved. Unsaved means differing from it, not merely
         * edited: undoing back to it leaves nothing to save.
         */
        String savedText;

        /**
         * What stood in it - npcs and ground items, which live in the spawn files - as last read or
         * saved.
         */
        String savedSpawns;

        int sceneGround, sceneObjects, sceneNpcs;
        MapRender render;
        Terrain terrain;
        Map<Integer, MapRender.Ground[][]> grounds = new HashMap<>();
        List<Locs3D.Placed> locModels;
        int locPlane = -1;
        long locScene = -1;
        boolean locRoofs;
        List<Npcs3D.Placed> npcModels;
        List<NpcSpawns.Spawn> npcModelSpawns;
        int npcPlane = -1;
        long npcScene = -1;

        Area(
                int dx,
                int dy,
                int slot,
                String name,
                int rx,
                int ry,
                Path file,
                int baseX,
                int baseY) {
            this.dx = dx;
            this.dy = dy;
            this.slot = slot;
            this.name = name;
            this.rx = rx;
            this.ry = ry;
            this.file = file;
            this.baseX = baseX;
            this.baseY = baseY;
        }

        /**
         * Where it sits in world units: east is +x, and north is -z
         * (MapEditorPanel.Neighbour.offX).
         */
        double offX() {
            return dx * (double) GRID * Surface3D.TILE;
        }

        double offZ() {
            return -dy * (double) GRID * Surface3D.TILE;
        }
    }

    /**
     * After the spawn list was read again (a packed server's save): every region on screen draws
     * and picks from the new one. Kept, the npc models still held the old list's npcs, which the
     * new list does not contain, so every npc picked as "n:-1", the page dropped it, and no npc
     * could be selected or moved until the region was opened again.
     */
    private void spawnsReplaced() {
        for (Area a : areas) {
            if (a == active) continue;
            a.render.setSpawns(spawns, a.baseX, a.baseY);
            a.npcModels = null;
            a.npcModelSpawns = null;
            a.sceneNpcs++;
        }
        render.setSpawns(spawns, baseX, baseY);
        changed(false, false, true);
    }

    /** Makes an area the one the commands read and write. */
    private void activate(Area a) {
        if (a == null || a == active) return;
        if (active != null) {
            active.region = region;
            active.dirty = dirty;
            active.sceneGround = sceneGround;
            active.sceneObjects = sceneObjects;
            active.sceneNpcs = sceneNpcs;
            active.render = render;
            active.terrain = terrain;
            active.grounds = grounds;
            active.locModels = locModels;
            active.locPlane = locPlane;
            active.locScene = locScene;
            active.locRoofs = locRoofs;
            active.npcModels = npcModels;
            active.npcModelSpawns = npcModelSpawns;
            active.npcPlane = npcPlane;
            active.npcScene = npcScene;
        }
        active = a;
        file = a.file;
        baseX = a.baseX;
        baseY = a.baseY;
        region = a.region;
        dirty = a.dirty;
        sceneGround = a.sceneGround;
        sceneObjects = a.sceneObjects;
        sceneNpcs = a.sceneNpcs;
        render = a.render;
        terrain = a.terrain;
        grounds = a.grounds;
        locModels = a.locModels;
        locPlane = a.locPlane;
        locScene = a.locScene;
        locRoofs = a.locRoofs;
        npcModels = a.npcModels;
        npcModelSpawns = a.npcModelSpawns;
        npcPlane = a.npcPlane;
        npcScene = a.npcScene;
    }

    /** An area's region as it is now - the fields hold the active one's. */
    private RegionToml regionOf(Area a) {
        return a == active ? region : a.region;
    }

    private Terrain terrainOf(Area a) {
        return a == active ? terrain : a.terrain;
    }

    private boolean dirtyOf(Area a) {
        boolean edited = a == active ? dirty : a.dirty;
        // The flag says an edit happened; the text says whether it still shows.
        if (edited && (a.savedText == null || !regionOf(a).serialize().equals(a.savedText)))
            return true;
        // An npc or ground item is in no region's file, so moving one changes
        // none of their text - yet it is that region that has something to save.
        // Asked of every region, so one dragged from here to next door counts both.
        return a.savedSpawns != null && !spawnsIn(a).equals(a.savedSpawns);
    }

    /**
     * The npcs and ground items standing in a region, as one string to compare: each one's id, tile
     * and plane, and an npc's own entry for its settings. Sorted, so only what is there matters,
     * not the order it was read in.
     */
    private String spawnsIn(Area a) {
        if (a.baseX < 0) return "";
        List<String> here = new ArrayList<>();
        for (int z = 0; z < PLANES; z++) {
            if (spawns != null) {
                for (NpcSpawns.Spawn s : spawns.inRegion(a.baseX, a.baseY, z)) {
                    here.add(
                            "n "
                                    + s.id
                                    + " "
                                    + s.x
                                    + ","
                                    + s.y
                                    + ","
                                    + s.z
                                    + " "
                                    + spawns.entry(s));
                }
            }
            if (itemSpawns != null) {
                for (ItemSpawns.Spawn s : itemSpawns.inRegion(a.baseX, a.baseY, z)) {
                    here.add("i " + s.id + " " + s.x + "," + s.y + "," + s.z + " " + s.file);
                }
            }
        }
        java.util.Collections.sort(here);
        return String.join("\n", here);
    }

    /** The spawn files as last read or saved, to tell whether they differ now. */
    private Map<Path, String> npcsSaved = Map.of(), itemsSaved = Map.of();

    private boolean spawnsDiffer() {
        return (spawns != null && spawns.isDirty() && !spawns.snapshot().equals(npcsSaved))
                || (itemSpawns != null
                        && itemSpawns.isDirty()
                        && !itemSpawns.snapshot().equals(itemsSaved));
    }

    /** What each part of an area's scene was last built from, as the page keys its meshes. */
    private Map<String, Object> scenes(Area a) {
        int g = a == active ? sceneGround : a.sceneGround;
        int o = a == active ? sceneObjects : a.sceneObjects;
        int n = a == active ? sceneNpcs : a.sceneNpcs;
        return Map.of("ground", (long) g, "objects", pair(g, o), "npcs", pair(g, n));
    }

    private Area areaAt(int dx, int dy) {
        for (Area a : areas) {
            if (a.dx == dx && a.dy == dy) return a;
        }
        return null;
    }

    private Area areaBySlot(int slot) {
        for (Area a : areas) {
            if (a.slot == slot) return a;
        }
        return null;
    }

    /** The area a world tile is in, among those with a place in the world - or null. */
    private Area areaOfWorld(int wx, int wy) {
        for (Area a : areas) {
            if (a.baseX >= 0
                    && wx >= a.baseX
                    && wy >= a.baseY
                    && wx < a.baseX + GRID
                    && wy < a.baseY + GRID) return a;
        }
        return null;
    }

    private int freeSlot() {
        for (int s = 1; ; s++) {
            if (areaBySlot(s) == null) return s;
        }
    }

    /** A reference, split into the area it is in and the reference as that area reads it. */
    private record Routed(Area area, String ref) {}

    /**
     * Which area a reference from the page belongs to. Npcs and ground items are numbered across
     * every spawn file, so theirs name no area: they are in the one their tile is in.
     *
     * @return the area and its own reference, or null for a region not on screen
     */
    private Routed route(String ref) {
        if (ref == null) return null;
        if (ref.startsWith("b:")) {
            String[] f = ref.split(":", ROUTED_FIELDS);
            if (f.length < ROUTED_FIELDS) return null;
            try {
                Area a = areaAt(Integer.parseInt(f[ROUTED_DX]), Integer.parseInt(f[ROUTED_DY]));
                return a == null ? null : new Routed(a, f[ROUTED_REF]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (ref.startsWith("n:") || ref.startsWith("i:")) {
            Object at = resolve(ref);
            Area a =
                    at instanceof NpcSpawns.Spawn sp
                            ? areaOfWorld(sp.x, sp.y)
                            : at instanceof ItemSpawns.Spawn sp ? areaOfWorld(sp.x, sp.y) : null;
            return new Routed(a == null ? anchor : a, ref);
        }
        return new Routed(anchor, ref);
    }

    /** An area's own reference as the page knows it. */
    private String outer(Area a, String inner) {
        if (inner == null
                || a == null
                || a == anchor
                || inner.startsWith("n:")
                || inner.startsWith("i:")
                || inner.startsWith("b:")) {
            return inner;
        }
        return "b:" + a.dx + ":" + a.dy + ":" + inner;
    }

    /** An answer an area gave, with every reference in it as the page knows it. */
    @SuppressWarnings("unchecked")
    private <T> T wrap(T tree, Area a) {
        if (a == anchor || tree == null) return tree;
        if (tree instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey());
                Object v = e.getValue();
                out.put(key, key.equals("ref") && v instanceof String s ? outer(a, s) : wrap(v, a));
            }
            return (T) out;
        }
        if (tree instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object v : list) out.add(wrap(v, a));
            return (T) out;
        }
        return tree;
    }

    /**
     * A tile of the 3D view's frame - the anchor's are 0 to 63 - as the area it falls in and its
     * tile there.
     */
    private record Spot(Area area, int x, int y) {}

    private Spot spot(int fx, int fy) {
        Area a = areaAt(Math.floorDiv(fx, GRID), Math.floorDiv(fy, GRID));
        return a == null ? null : new Spot(a, Math.floorMod(fx, GRID), Math.floorMod(fy, GRID));
    }

    /**
     * References grouped by area, the primary's area last so its answer's selection ends with it.
     */
    private Map<Area, List<String>> byArea(List<String> refs) {
        Map<Area, List<String>> out = new LinkedHashMap<>();
        Area last = null;
        for (String r : refs) {
            Routed rt = route(r);
            if (rt == null) continue;
            out.computeIfAbsent(rt.area(), k -> new ArrayList<>()).add(rt.ref());
            last = rt.area();
        }
        if (last != null && out.size() > 1) {
            List<String> moved = out.remove(last);
            out.put(last, moved);
        }
        return out;
    }

    private List<Map<String, Object>> neighbourRows() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Area a : areas) {
            if (a == anchor) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dx", a.dx);
            row.put("dy", a.dy);
            row.put("name", a.name);
            row.put("slot", a.slot);
            row.put("dirty", dirtyOf(a));
            row.put("scenes", scenes(a));
            out.add(row);
        }
        return out;
    }

    /**
     * Puts the region {@code dx, dy} away on screen beside the open one, to be edited like it
     * (MapEditorPanel.addNeighbour). Beside a library map only other library maps: previewing an
     * imported set asks what that set looks like.
     */
    synchronized Map<String, Object> addNeighbour(int dx, int dy) {
        needRegion();
        int[] origin = namedOrigin();
        if (origin == null)
            throw new Engine.Refused("This map names no region, so nothing belongs beside it.");
        if ((dx == 0 && dy == 0) || areaAt(dx, dy) != null) {
            return Map.of("said", "", "document", document());
        }
        if (areas.size() >= MAX_REGIONS) {
            throw new Engine.Refused(
                    "That is "
                            + MAX_REGIONS
                            + " regions already - the most the view can tell apart"
                            + " when clicking. Take one off before adding another.");
        }
        int rx = origin[0] + dx, ry = origin[1] + dy;
        boolean fromLibrary = openIsLibraryMap();
        String name = rx + "_" + ry + (fromLibrary ? " (library)" : "");
        Path at = regionFile(rx, ry);
        RegionToml loaded = at == null ? null : previewRegion(rx, ry);
        if (loaded == null) throw new Engine.Refused("There is no region " + name + " to show.");
        Area a =
                new Area(
                        dx,
                        dy,
                        freeSlot(),
                        name,
                        rx,
                        ry,
                        at,
                        fromLibrary ? -1 : rx * GRID,
                        fromLibrary ? -1 : ry * GRID);
        a.region = loaded;
        a.savedText = loaded.serialize();
        a.savedSpawns = spawnsIn(a);
        areas.add(a);
        a.terrain = Terrain.of(loaded, rx, ry, edgeLookup());
        a.render = new MapRender(loaded, floors, objectDefs, rx, ry, edgeLookup());
        a.render.setSpawns(spawns, a.baseX, a.baseY);
        a.render.setItems(itemSpawns);
        version++;
        return Map.of("said", "Showing " + name + " alongside", "document", document());
    }

    /** Takes one region shown alongside back off; the others keep their places. */
    synchronized Map<String, Object> removeNeighbour(int dx, int dy) {
        needRegion();
        Area a = areaAt(dx, dy);
        if (a == null || a == anchor)
            throw new Engine.Refused("That region is not shown alongside");
        if (dirtyOf(a)) {
            throw new Engine.Refused(
                    a.name
                            + " has unsaved changes - save them, or undo them, before taking it"
                            + " off");
        }
        if (focus == a) focus = anchor;
        activate(focus);
        areas.remove(a);
        for (State s : undo) s.regions().remove(a);
        for (State s : redo) s.regions().remove(a);
        version++;
        return Map.of("said", "Took " + a.name + " off", "document", document());
    }

    /**
     * Which region the flat views and the header show: the one last clicked in 3D, among those on
     * screen. Nothing changes but what is described.
     */
    synchronized Map<String, Object> focus(int dx, int dy) {
        needRegion();
        Area a = areaAt(dx, dy);
        if (a == null) throw new Engine.Refused("That region is not on screen");
        focus = a;
        activate(focus);
        version++;
        return document();
    }

    /**
     * A "+" on every edge of every region on screen with a region beyond it that is not shown yet
     * (MapEditorPanel.paintAddSpots): where it sits in the world - just off the edge, at that
     * edge's own height - and which region. The page projects them, so a badge stays on its edge as
     * the camera turns.
     */
    synchronized Map<String, Object> spots(int plane) {
        needRegion();
        plane = planeOf(plane);
        List<Map<String, Object>> out = new ArrayList<>();
        int[] origin = namedOrigin();
        if (origin == null) return Map.of("spots", out);
        double span = GRID * (double) Surface3D.TILE;
        double reach = span / 2 + Surface3D.TILE * SPOT_MARGIN_TILES;
        Map<Long, Terrain> taken = new LinkedHashMap<>();
        for (Area a : areas) taken.put(cell(a.dx, a.dy), terrainOf(a));
        java.util.Set<String> offered = new java.util.HashSet<>();
        int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (Map.Entry<Long, Terrain> at : taken.entrySet()) {
            int cx = (int) (at.getKey() >> Integer.SIZE), cy = (int) (long) at.getKey();
            for (int[] side : sides) {
                int tx = cx + side[0], ty = cy + side[1];
                if (taken.containsKey(cell(tx, ty))) continue;
                int rx = origin[0] + tx, ry = origin[1] + ty;
                String name = rx + "_" + ry;
                if (!offered.add(name)
                        || !(openIsLibraryMap()
                                ? libraryByRegion().containsKey(name)
                                : regionOnDisk(rx, ry))) continue;
                int hx = side[0] == 0 ? GRID / 2 : (side[0] > 0 ? GRID : 0);
                int hy = side[1] == 0 ? GRID / 2 : (side[1] > 0 ? GRID : 0);
                double wy = -at.getValue().cornerHeight(hx, hy, plane);
                out.add(
                        Map.of(
                                "dx",
                                tx,
                                "dy",
                                ty,
                                "name",
                                name,
                                "at",
                                List.of(
                                        cx * span + side[0] * reach,
                                        wy,
                                        -cy * span - side[1] * reach)));
            }
        }
        return Map.of("spots", out);
    }

    private static long cell(int dx, int dy) {
        return pair(dx, dy);
    }

    /** Two ints as one long key, [high] in the top half. */
    private static long pair(int high, int low) {
        return ((long) high << Integer.SIZE) | Integer.toUnsignedLong(low);
    }

    private boolean regionOnDisk(int rx, int ry) {
        String name = rx + "_" + ry;
        Boolean known = onDisk.get(name);
        if (known != null) return known;
        boolean found = false;
        for (String layer : Layers.byPriority(root)) {
            if (Files.isRegularFile(
                    root.resolve(layer).resolve("region").resolve(name).resolve("region.toml"))) {
                found = true;
                break;
            }
        }
        onDisk.put(name, found);
        return found;
    }

    // --- seams --------------------------------------------------------------------------

    /**
     * A cheap fingerprint of the tiles near an area's edges - heights and floors - which is all a
     * neighbour reads of it: the corners along its own east and north edges, and the floors its
     * ground blends in.
     */
    private long edgeSignature() {
        long h = HASH_SEED;
        for (int z = 0; z < PLANES; z++) {
            for (int x = 0; x < GRID; x++) {
                for (int y = 0; y < GRID; y++) {
                    if (x >= BLEND && y >= BLEND && x < GRID - BLEND && y < GRID - BLEND) continue;
                    RegionToml.Tile t = region.peek(x, y, z);
                    h =
                            HASH_PRIME * h
                                    + (t == null
                                            ? 0
                                            : Objects.hash(
                                                    t.height,
                                                    t.attrUnderlay,
                                                    t.attrOverlay,
                                                    t.overlay,
                                                    t.attr));
                }
            }
        }
        return h;
    }

    /**
     * The areas around one whose ground reads its edges, built again: the ones west, south and
     * south-west take their far corners' heights from it, and all eight blend its floors into
     * theirs.
     */
    private void touchSeams(Area a) {
        Area was = active;
        for (Area n : new ArrayList<>(areas)) {
            if (n == a || Math.abs(n.dx - a.dx) > 1 || Math.abs(n.dy - a.dy) > 1) continue;
            activate(n);
            rebuildGround();
            changed(true, false, false);
        }
        activate(was);
    }

    // --- picking ------------------------------------------------------------------------

    /**
     * What a picking id from the 3D view stands for.
     *
     * <p>The page draws every part with the ids the capture gave it: a tile is {@code x * 64 + y},
     * an npc {@link Npcs3D#ID_BASE} plus its place in the npc list, an object {@link
     * Locs3D#ID_BASE} plus its place in the object list. Both lists are this plane's and this Roofs
     * setting's, which is what the meshes on the page were captured from.
     *
     * @return a pick: kind tile, object, item or npc, with its tile - or null
     */
    synchronized Map<String, Object> pick(int plane, boolean roofs, int id) {
        needRegion();
        plane = planeOf(plane);
        if (id < 0) return null;
        Area a = areaBySlot(Surface3D.slotOf(id));
        if (a == null) return null;
        activate(a);
        int local = Surface3D.localOf(id);
        Map<String, Object> p;
        if (local >= Locs3D.ID_BASE) {
            List<Locs3D.Placed> objects = locModels(plane, roofs);
            int index = local - Locs3D.ID_BASE;
            p = index < objects.size() ? pickOf(objects.get(index), plane) : null;
        } else if (local >= Npcs3D.ID_BASE) {
            npcModels(plane);
            int index = local - Npcs3D.ID_BASE;
            p = index < npcModelSpawns.size() ? npcPick(npcModelSpawns.get(index), plane) : null;
        } else {
            int x = Surface3D.xOf(local), y = Surface3D.yOf(local);
            p = onGrid(x, y) ? tilePick(x, y, plane) : null;
        }
        return p == null ? null : tag(p, a);
    }

    /** A pick of an area's, as the page knows it: its reference, and which region it is in. */
    private Map<String, Object> tag(Map<String, Object> pick, Area a) {
        Map<String, Object> out = new LinkedHashMap<>(pick);
        out.put("ref", outer(a, String.valueOf(pick.get("ref"))));
        out.put("area", List.of(a.dx, a.dy));
        out.put("region", a.name);
        return out;
    }

    private Map<String, Object> tilePick(int x, int y, int plane) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", "tile");
        p.put("x", x);
        p.put("y", y);
        p.put("plane", plane);
        p.put("ref", "t:" + x + ":" + y + ":" + plane);
        return p;
    }

    private Map<String, Object> pickOf(Locs3D.Placed placed, int plane) {
        if (placed.item != null) {
            int index = itemSpawns.all().indexOf(itemSpawns.live(placed.item));
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("kind", "item");
            p.put("x", placed.tileX);
            p.put("y", placed.tileY);
            p.put("plane", plane);
            p.put("id", placed.item.id);
            p.put("ref", "i:" + index);
            return p;
        }
        RegionToml.Tile tile = region.peek(placed.tileX, placed.tileY, placed.plane);
        int slot = tile == null ? -1 : indexOfIdentity(tile.objects, placed.loc);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", "object");
        p.put("x", placed.tileX);
        p.put("y", placed.tileY);
        p.put("plane", placed.plane);
        p.put("id", placed.loc.id);
        p.put("ref", "o:" + placed.tileX + ":" + placed.tileY + ":" + placed.plane + ":" + slot);
        return p;
    }

    private Map<String, Object> npcPick(NpcSpawns.Spawn sp, int plane) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("kind", "npc");
        p.put("x", sp.x - baseX);
        p.put("y", sp.y - baseY);
        p.put("plane", plane);
        p.put("id", sp.id);
        p.put("ref", "n:" + spawns.all().indexOf(sp));
        return p;
    }

    private static int indexOfIdentity(List<RegionToml.Loc> list, RegionToml.Loc loc) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == loc) return i;
        }
        return -1;
    }

    /**
     * What a page's reference points at now, with the area it is in active - or null when it is
     * gone.
     */
    private Object resolveOuter(String ref) {
        Routed r = route(ref);
        if (r == null) return null;
        activate(r.area());
        return resolve(r.ref());
    }

    /** What one of the active area's own references points at now, or null when it is gone. */
    private Object resolve(String ref) {
        if (ref == null) return null;
        String[] f = ref.split(":");
        try {
            switch (f[REF_KIND]) {
                case "t":
                    return onGrid(Integer.parseInt(f[REF_X]), Integer.parseInt(f[REF_Y]))
                            ? f
                            : null;
                case "o":
                    {
                        RegionToml.Tile tile =
                                region.peek(
                                        Integer.parseInt(f[REF_X]),
                                        Integer.parseInt(f[REF_Y]),
                                        Integer.parseInt(f[REF_PLANE]));
                        int slot = Integer.parseInt(f[REF_SLOT]);
                        return tile != null && slot >= 0 && slot < tile.objects.size()
                                ? tile.objects.get(slot)
                                : null;
                    }
                case "n":
                    {
                        int i = Integer.parseInt(f[REF_INDEX]);
                        return spawns != null && i >= 0 && i < spawns.all().size()
                                ? spawns.all().get(i)
                                : null;
                    }
                case "i":
                    {
                        int i = Integer.parseInt(f[REF_INDEX]);
                        return itemSpawns != null && i >= 0 && i < itemSpawns.all().size()
                                ? itemSpawns.all().get(i)
                                : null;
                    }
                default:
                    return null;
            }
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * How the 3D view marks a selection: the draw ids whose silhouettes it outlines, and the tile
     * rectangles it rings - an object's whole footprint, on the plane it stands on.
     */
    private Map<String, Object> highlight(List<String> refs, int plane, boolean roofs) {
        List<Integer> ids = new ArrayList<>();
        List<List<Integer>> rings = new ArrayList<>();
        for (String outerRef : refs) {
            Routed routed = route(outerRef);
            if (routed == null) continue;
            activate(routed.area());
            String ref = routed.ref();
            Object at = resolve(ref);
            if (at == null) continue;
            String[] f = ref.split(":");
            // Drawn in the area's own slot; ringed on its own heights, where it sits.
            int base = routed.area().slot * Surface3D.SLOT_SPAN;
            int ringsBefore = rings.size();
            if (at instanceof RegionToml.Loc loc) {
                List<Locs3D.Placed> objects = locModels(plane, roofs);
                Locs3D.Placed drawn = null;
                for (Locs3D.Placed p : objects) {
                    if (p.loc == loc) {
                        drawn = p;
                        break;
                    }
                }
                if (drawn != null) {
                    ids.add(base + Locs3D.ID_BASE + drawn.index);
                    boolean turned = (drawn.facing / GameUnits.QUARTER_TURN) % 2 == 1;
                    int tw = turned ? drawn.height : drawn.width,
                            th = turned ? drawn.width : drawn.height;
                    rings.add(
                            List.of(
                                    drawn.tileX,
                                    drawn.tileY,
                                    Math.min(GRID, drawn.tileX + tw),
                                    Math.min(GRID, drawn.tileY + th),
                                    drawn.plane));
                } else {
                    int x = Integer.parseInt(f[REF_X]), y = Integer.parseInt(f[REF_Y]);
                    rings.add(List.of(x, y, x + 1, y + 1, plane));
                }
            } else if (at instanceof NpcSpawns.Spawn sp) {
                npcModels(plane);
                int index = npcModelSpawns.indexOf(sp);
                if (index >= 0) ids.add(base + Npcs3D.ID_BASE + index);
            } else if (at instanceof ItemSpawns.Spawn sp) {
                List<Locs3D.Placed> objects = locModels(plane, roofs);
                for (Locs3D.Placed p : objects) {
                    if (p.item != null && p.item.sameAs(sp)) {
                        ids.add(base + Locs3D.ID_BASE + p.index);
                        break;
                    }
                }
                rings.add(
                        List.of(
                                sp.x - baseX,
                                sp.y - baseY,
                                sp.x - baseX + 1,
                                sp.y - baseY + 1,
                                plane));
            } else {
                int x = Integer.parseInt(f[REF_X]), y = Integer.parseInt(f[REF_Y]);
                rings.add(List.of(x, y, x + 1, y + 1, plane));
            }
            if (routed.area() != anchor) {
                for (int i = ringsBefore; i < rings.size(); i++) {
                    List<Integer> moved = new ArrayList<>(rings.get(i).subList(0, RING_FIELDS));
                    moved.add(routed.area().dx);
                    moved.add(routed.area().dy);
                    rings.set(i, moved);
                }
            }
        }
        return Map.of("ids", ids, "rings", rings);
    }

    // --- the sidebar --------------------------------------------------------------------

    /**
     * The sidebar for a selection (MapEditorPanel.updateSidebar and tileDetail): the tile first,
     * then what was picked on it. Sections are lists of items - a row, a note or a divider - for
     * the page to lay out.
     *
     * @param refs the selection, primary last, as the references picks carry
     */
    /** Rows the sidebar's Selection list shows before saying how many more. */
    private static final int SELECTION_ROWS = 60;

    synchronized Map<String, Object> inspect(int plane, boolean roofs, List<Object> refs) {
        needRegion();
        plane = planeOf(plane);
        List<String> selection = new ArrayList<>();
        if (refs != null) {
            for (Object r : refs) {
                if (r != null && resolveOuter(String.valueOf(r)) != null)
                    selection.add(String.valueOf(r));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", version);
        out.put("plane", plane);
        out.put("selection", selection);
        out.put("highlight", highlight(selection, plane, roofs));
        List<Map<String, Object>> sections = new ArrayList<>();
        String outerPrimary = selection.isEmpty() ? null : selection.get(selection.size() - 1);
        Routed routed = outerPrimary == null ? null : route(outerPrimary);
        Area in = routed == null ? focus : routed.area();
        String primary = routed == null ? null : routed.ref();
        // The list names things wherever they are; the cards below are the primary's region's.
        if (selection.size() > 1) {
            Section s = new Section("list", "Selection", selection.size() + " things");
            // The newest first, and only so many: a rectangle selected with Select area can be
            // hundreds of tiles,
            // and a row each made a sidebar nobody reads and a slow one to draw.
            int listed = 0;
            for (int i = selection.size() - 1; i >= 0 && listed < SELECTION_ROWS; i--, listed++) {
                Routed r = route(selection.get(i));
                activate(r.area());
                String where = r.area() == in ? "" : "  ·  " + r.area().name;
                s.row(kindLabel(r.ref()), pickLabel(r.ref()) + where, i == selection.size() - 1);
            }
            if (selection.size() > listed)
                s.note("… and " + (selection.size() - listed) + " more", "dim");
            s.note("Ctrl+click adds or removes", "dim");
            sections.add(s.out);
        }
        // With more than one thing selected, the Movement switch is the whole selection's, and so
        // is Rotation:
        // a quarter turn from the right-click menu turns every object selected, and the card's
        // choice used to
        // set only the primary's, which read as the choice not working.
        Many many = selection.size() > 1 ? movementOver(selection, plane) : null;
        int objectsSelected = 0;
        Integer sharedRotation = null;
        boolean rotationsDiffer = false;
        for (String r : selection) {
            Routed rr = route(r);
            if (rr == null) continue;
            activate(rr.area());
            if (resolve(rr.ref()) instanceof RegionToml.Loc l) {
                if (objectsSelected++ == 0) sharedRotation = l.rotation();
                else if (sharedRotation != l.rotation()) rotationsDiffer = true;
            }
        }
        activate(in);
        Object at = resolve(primary);
        int x = -1, y = -1;
        if (primary != null) {
            if (at instanceof NpcSpawns.Spawn sp) {
                x = sp.x - baseX;
                y = sp.y - baseY;
            } else if (at instanceof ItemSpawns.Spawn sp) {
                x = sp.x - baseX;
                y = sp.y - baseY;
            } else {
                String[] f = primary.split(":");
                x = Integer.parseInt(f[REF_X]);
                y = Integer.parseInt(f[REF_Y]);
            }
        }
        sections.add(tileSection(x, y, plane, primary, many));
        if (at instanceof RegionToml.Loc loc) {
            sections.add(
                    objectSection(
                            loc,
                            primary,
                            objectsSelected,
                            rotationsDiffer ? null : sharedRotation));
        }
        NpcSpawns.Spawn npc = at instanceof NpcSpawns.Spawn sp ? sp : npcAt(x, y, plane);
        if (npc != null) sections.add(npcSection(npc, refOf(npc)));
        out.put("sections", wrap(sections, in));
        out.put("x", x);
        out.put("y", y);
        out.put("area", List.of(in.dx, in.dy));
        out.put("region", in.name);
        return out;
    }

    /** One sidebar section being built. */
    private static final class Section {
        final Map<String, Object> out = new LinkedHashMap<>();
        final List<Map<String, Object>> items = new ArrayList<>();

        Section(String icon, String title, String sub) {
            out.put("icon", icon);
            out.put("title", title);
            out.put("sub", sub);
            out.put("items", items);
        }

        Section row(String label, String value) {
            return row(label, value, false);
        }

        Section row(String label, String value, boolean accent) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "row");
            r.put("label", label);
            r.put("value", value);
            if (accent) r.put("accent", true);
            items.add(r);
            return this;
        }

        Section note(String text, String tone) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "note");
            r.put("text", text);
            r.put("tone", tone);
            items.add(r);
            return this;
        }

        Section divider() {
            items.add(Map.of("t", "divider"));
            return this;
        }

        /** A heading inside the section; {@code area} puts a minimap icon's artwork beside it. */
        Section heading(String text, Integer area) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "heading");
            r.put("text", text);
            if (area != null) r.put("area", area);
            items.add(r);
            return this;
        }

        /**
         * The name of a thing on the tile, with the reference that selects it and what its menu
         * needs: its kind and id, and for a minimap icon whether it is linked to anything.
         */
        Section thing(String text, String ref, String kind, int id, Boolean linked) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "thing");
            r.put("text", text);
            if (ref != null) r.put("ref", ref);
            r.put("kind", kind);
            r.put("id", id);
            if (linked != null) r.put("linked", linked);
            items.add(r);
            return this;
        }

        /**
         * A tile's floor, editable in place: underlay and overlay by definition id (-1 for none),
         * the overlay's shape and rotation, and the colours to show them in. {@code ref} is the
         * tile, or null for the whole selection.
         */
        Section floor(
                String ref,
                int tiles,
                int underlay,
                int overlay,
                int shape,
                int rotation,
                Integer underlayRgb,
                Integer overlayRgb) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "floor");
            r.put("ref", ref);
            r.put("tiles", tiles);
            r.put("underlay", underlay);
            r.put("overlay", overlay);
            r.put("shape", shape);
            r.put("rotation", rotation);
            r.put("underlayRgb", underlayRgb);
            r.put("overlayRgb", overlayRgb);
            items.add(r);
            return this;
        }

        /** A setting changed in place: {@code key} names the edit, {@code ref} what it acts on. */
        Section choice(
                String label,
                String key,
                List<String> options,
                String value,
                String ref,
                String hint) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", "choice");
            r.put("label", label);
            r.put("key", key);
            r.put("options", options);
            r.put("value", value);
            r.put("ref", ref);
            if (hint != null) r.put("hint", hint);
            items.add(r);
            return this;
        }
    }

    private Map<String, Object> tileSection(int x, int y, int plane, String primary, Many many) {
        Section s = new Section("tag", "Tile", null);
        if (!onGrid(x, y)) {
            s.note("Click a tile to inspect it.", "dim");
            return s.out;
        }
        if (baseX >= 0) s.row("World", (baseX + x) + ", " + (baseY + y));
        s.row("Local", x + ", " + y + "  ·  plane " + plane);
        // Editable here. With an object selected on this plane it covers the object's
        // footprint; with several things selected, every tile under all of them -
        // no ref, which the page reads as the selection - and it shows a side only
        // when they all agree.
        String about =
                " This is map data, not an object: a blocked tile with nothing on it is where an"
                        + " invisible wall comes from. Objects clip on their own, from their"
                        + " definition.";
        if (many != null) {
            s.choice(
                    "Movement",
                    "movement",
                    List.of("walkable", "blocked"),
                    many.blocked() == null ? null : many.blocked() ? "blocked" : "walkable",
                    null,
                    (many.blocked() == null
                                    ? "Some of the "
                                            + plural(many.tiles(), "tile")
                                            + " under the selection stop movement and some do not;"
                                            + " either choice sets them all."
                                    : "Whether the "
                                            + plural(many.tiles(), "tile")
                                            + " under the selection stop movement.")
                            + about);
        } else {
            String movementRef =
                    primary != null
                                    && primary.startsWith("o:")
                                    && placeOf(primary) != null
                                    && placeOf(primary)[2] == plane
                            ? primary
                            : "t:" + x + ":" + y + ":" + plane;
            int covered =
                    movementRef.startsWith("o:")
                            ? footprintOf((RegionToml.Loc) resolve(movementRef), x, y).size()
                            : 1;
            s.choice(
                    "Movement",
                    "movement",
                    List.of("walkable", "blocked"),
                    region.blocked(x, y, plane) ? "blocked" : "walkable",
                    movementRef,
                    (covered > 1
                                    ? "Whether this object's " + covered + " tiles stop movement."
                                    : "Whether this tile stops movement.")
                            + about);
        }
        boolean bridged = region.bridge(x, y);
        s.row("Bridge", bridged ? "yes  ·  plane 1 is the surface" : "no", bridged);
        // The floor that shows here: on a bridged column, the one stored a plane up.
        RegionToml.Tile ground = region.peek(x, y, groundPlane(x, y, plane, plane));
        int underlay =
                ground == null || ground.attrUnderlay == null
                        ? -1
                        : ground.attrUnderlay - MapFormat.UNDERLAY_BASE;
        int overlay =
                ground == null || ground.overlay == null
                        ? -1
                        : ground.overlay - MapFormat.OVERLAY_BASE;
        int shapeByte =
                ground == null || ground.attrOverlay == null
                        ? MapFormat.FIRST_OVERLAY
                        : ground.attrOverlay;
        s.floor(
                many != null ? null : "t:" + x + ":" + y + ":" + plane,
                many != null ? many.tiles() : 1,
                underlay,
                overlay,
                MapFormat.overlayShape(shapeByte),
                MapFormat.overlayRotation(shapeByte),
                rgbOf(underlay < 0 ? null : floors.underlay(underlay)),
                rgbOf(overlay < 0 ? null : floors.overlayMap(overlay)));
        RegionToml.Tile tile = region.peek(x, y, plane);
        if (tile == null) {
            s.row("Terrain", "none");
            return s.out;
        }
        if (tile.height != null) s.row("Height", String.valueOf(tile.height));
        int here = terrain.cornerHeight(x, y, plane);
        s.row("Elevation", String.valueOf(-here));
        if (plane > 0) {
            int rise = terrain.cornerHeight(x, y, plane - 1) - here;
            s.row("Rise over plane " + (plane - 1), String.valueOf(rise), rise == 0);
        }

        for (int i = 0; i < tile.objects.size(); i++) {
            RegionToml.Loc loc = tile.objects.get(i);
            s.divider();
            Defs.Def full = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
            ObjectDefs.Def flat = objectDefs.get(loc.id);
            String name =
                    full != null && full.named()
                            ? full.name
                            : (!flat.name.isEmpty() ? flat.name : "(unnamed)");
            if (flat.mapIcon >= 0) s.heading("Minimap icon", flat.mapIcon);
            else s.heading(capitalise(nameFor(loc.type())), null);
            s.thing(
                    name + "   #" + loc.id,
                    "o:" + x + ":" + y + ":" + plane + ":" + i,
                    "object",
                    loc.id,
                    flat.mapIcon >= 0 ? mapIcons.ownerOf(loc.id) != null : null);
            s.row("Type", String.valueOf(loc.type()));
            s.row("Rotation", "rot " + loc.rotation());
            s.row("Size", flat.width + " × " + flat.height);
            s.row(
                    "Collision",
                    flat.blocks(loc.type()) ? "clips" : "no clip",
                    flat.blocks(loc.type()));
            if (flat.mapIcon >= 0) {
                MapIcons.Owner owner = mapIcons.ownerOf(loc.id);
                s.row("Area", String.valueOf(flat.mapIcon), true);
                s.row("Belongs to", owner == null ? "not linked" : ownerName(owner), owner != null);
            }
            int modelId = full == null ? -1 : full.modelFor(loc.type());
            if (modelId >= 0) s.row("Model", String.valueOf(modelId));
            if (full != null && !full.actions.isEmpty()) {
                s.note("Right-click options", "dim");
                for (String action : full.actions) s.note("· " + action, null);
            }
        }
        if (itemSpawns != null && baseX >= 0) {
            List<ItemSpawns.Spawn> all = itemSpawns.all();
            for (ItemSpawns.Spawn item : itemSpawns.inRegion(baseX, baseY, plane)) {
                if (item.x - baseX != x || item.y - baseY != y) continue;
                s.divider();
                s.heading("Ground item", null);
                String name = itemName(item.id);
                s.thing(
                        (name.isEmpty() ? "(unnamed)" : name) + "   #" + item.id,
                        "i:" + all.indexOf(item),
                        "item",
                        item.id,
                        null);
                s.row("File", item.fileName());
                s.note("Right-click options", "dim");
                s.note("· Take", null);
            }
        }
        if (spawns != null && baseX >= 0) {
            List<NpcSpawns.Spawn> all = spawns.all();
            for (NpcSpawns.Spawn npc : spawns.inRegion(baseX, baseY, plane)) {
                if (npc.x - baseX != x || npc.y - baseY != y) continue;
                s.divider();
                Defs.Def def = npcDefs == null ? null : npcDefs.get(npc.id);
                s.heading("NPC", null);
                s.thing(
                        (npc.name.isEmpty() ? (def != null ? def.label() : "(unnamed)") : npc.name)
                                + "   #"
                                + npc.id,
                        "n:" + all.indexOf(npc),
                        "npc",
                        npc.id,
                        null);
                if (def != null && def.combatLevel > 0)
                    s.row("Combat", String.valueOf(def.combatLevel));
                s.row("File", npc.fileName());
            }
        }
        return s.out;
    }

    /**
     * The primary object's card. With [objects] selected, more than one, its Rotation is all of
     * theirs - no ref, which the page reads as the selection - showing [shared], their one
     * rotation, or nothing when they differ.
     */
    private Map<String, Object> objectSection(
            RegionToml.Loc loc, String ref, int objects, Integer shared) {
        String[] f = ref.split(":");
        int x = Integer.parseInt(f[REF_X]),
                y = Integer.parseInt(f[REF_Y]),
                z = Integer.parseInt(f[REF_PLANE]);
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
        Section s =
                new Section(
                        "cube",
                        "Object",
                        def != null && def.named() ? def.name : "object " + loc.id);
        s.row("Id", String.valueOf(loc.id), true);
        s.row("Local", x + ", " + y + "  ·  plane " + z);
        if (baseX >= 0) s.row("World", (baseX + x) + ", " + (baseY + y));
        // 0-3, the number the file carries, not a compass bearing: rotation 0 is
        // the model's own orientation, not north.
        String about =
                "A quarter turn each, anticlockwise from the model's own orientation. Rotation 0 is"
                    + " not north - it is however the model was built. The shape below is the other"
                    + " half of the same byte and says which slot on the tile it occupies.";
        if (objects > 1) {
            s.choice(
                    "Rotation",
                    "rotation",
                    List.of("0", "1", "2", "3"),
                    shared == null ? null : String.valueOf(shared),
                    null,
                    (shared == null
                                    ? "The "
                                            + objects
                                            + " objects selected face different ways; a choice sets"
                                            + " them all. "
                                    : "Sets the rotation of all " + objects + " objects selected. ")
                            + about);
            s.note("Rotation sets all " + objects + " objects selected", "dim");
        } else {
            s.choice(
                    "Rotation",
                    "rotation",
                    List.of("0", "1", "2", "3"),
                    String.valueOf(loc.rotation()),
                    ref,
                    about);
        }
        s.row("Shape", String.valueOf(loc.type()));
        if (def != null)
            s.row("Size", def.widthAt(loc.rotation()) + " × " + def.heightAt(loc.rotation()));
        s.note("Right-click options", "dim");
        boolean any = false;
        if (def != null) {
            for (String action : def.actions) {
                if (action != null && !action.isBlank()) {
                    s.note("· " + action, null);
                    any = true;
                }
            }
        }
        if (!any) s.note("none", "dim");
        return s.out;
    }

    private Map<String, Object> npcSection(NpcSpawns.Spawn npc, String ref) {
        Defs.Def def = npcDefs == null ? null : npcDefs.get(npc.id);
        Section s =
                new Section(
                        "person",
                        "NPC",
                        npc.name == null || npc.name.isEmpty() ? "spawn " + npc.id : npc.name);
        s.row("Id", String.valueOf(npc.id), true);
        if (def != null && def.named() && !def.name.equals(npc.name)) s.row("Cache name", def.name);
        if (def != null && def.transformedFrom >= 0)
            s.row("Drawn as", "#" + def.transformedFrom + "  ·  transform", true);
        s.row("World", npc.x + ", " + npc.y);
        s.row(
                "Local",
                (baseX < 0 ? "?" : (npc.x - baseX) + ", " + (npc.y - baseY))
                        + "  ·  plane "
                        + npc.z);
        if (def != null) {
            if (def.combatLevel > 0) s.row("Combat", String.valueOf(def.combatLevel));
            s.row("Size", def.width + " × " + def.height);
        }
        s.row("File", npc.fileName());
        // The placement settings in place, as an object's rotation is: they were only in the
        // right-click form,
        // and a panel that shows them read-only reads as "cannot be changed".
        if (ref != null) {
            String facing =
                    orBlank(spawns.field(npc, "direction"))
                            .trim()
                            .toUpperCase(java.util.Locale.ROOT);
            s.choice(
                    "Direction",
                    "npcDirection",
                    List.of("NW", "N", "NE", "W", "E", "SW", "S", "SE"),
                    facing.isEmpty() ? "S" : facing,
                    ref,
                    "The way it faces when it spawns. South when the file does not say.");
            if (serverSpawns != null) {
                // The server's spawns.json knows only whether an npc wanders, not how far.
                String walk = orBlank(spawns.field(npc, "walkRange")).trim();
                s.choice(
                        "Wanders",
                        "npcWanders",
                        List.of("no", "yes"),
                        walk.isEmpty() || walk.equals("0") ? "no" : "yes",
                        ref,
                        "Whether it walks about. One from the server's game cache wanders;"
                                + " spawns.json's stand still unless told.");
            }
        }
        if (def != null && !def.actions.isEmpty()) {
            s.note("Right-click options", "dim");
            for (String action : def.actions) s.note("· " + action, null);
        }
        return s.out;
    }

    private NpcSpawns.Spawn npcAt(int x, int y, int plane) {
        if (spawns == null || baseX < 0 || !onGrid(x, y)) return null;
        for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, plane)) {
            if (sp.x - baseX == x && sp.y - baseY == y) return sp;
        }
        return null;
    }

    private String kindLabel(String ref) {
        return switch (ref.charAt(0)) {
            case 'o' -> "Object";
            case 'n' -> "NPC";
            case 'i' -> "Item";
            default -> "Tile";
        };
    }

    private String pickLabel(String ref) {
        Object at = resolve(ref);
        String[] f = ref.split(":");
        if (at instanceof RegionToml.Loc loc) {
            Defs.Def d = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
            return (d != null && d.named() ? d.name : "object " + loc.id)
                    + "  ·  "
                    + f[REF_X]
                    + ", "
                    + f[REF_Y];
        }
        if (at instanceof NpcSpawns.Spawn sp) {
            Defs.Def d = npcDefs == null ? null : npcDefs.get(sp.id);
            String name =
                    sp.name != null && !sp.name.isEmpty()
                            ? sp.name
                            : d != null && d.named() ? d.name : "npc " + sp.id;
            return name + "  ·  " + (sp.x - baseX) + ", " + (sp.y - baseY);
        }
        if (at instanceof ItemSpawns.Spawn sp) {
            String name = itemName(sp.id);
            return (name.isEmpty() ? "item " + sp.id : name)
                    + "  ·  "
                    + (sp.x - baseX)
                    + ", "
                    + (sp.y - baseY);
        }
        return f[REF_X] + ", " + f[REF_Y] + "  ·  plane " + f[REF_PLANE];
    }

    private String itemName(int id) {
        try {
            String read = modelCache == null ? null : modelCache.load(id).getString("name");
            return read == null ? "" : read;
        } catch (Exception e) {
            return "";
        }
    }

    private String ownerName(MapIcons.Owner owner) {
        if (owner.kind == MapIcons.Kind.NPC) {
            Defs.Def def = npcDefs == null ? null : npcDefs.get(owner.id);
            return def != null && def.named() ? def.name : "npc #" + owner.id;
        }
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(owner.id);
        return def != null && def.named() ? def.name : "#" + owner.id;
    }

    private static String nameFor(int type) {
        return LocKind.of(type).label;
    }

    private static String capitalise(String word) {
        return word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    // --- editing ------------------------------------------------------------------------
    //
    // Every edit is the Swing editor's command of the same name (MapEditorPanel),
    // taking the page's selection as references - the ones picks carry, primary
    // last - rather than the fields the Swing panel kept. Each answers with the
    // document, a line saying what happened, and the selection the page should
    // have afterwards: the references it sent may no longer point at anything.

    /**
     * One undo step (MapEditorPanel.State): the text of every region the edit touched, as it was
     * before, and every spawn file. Built as the edit goes - an edit that reaches into a second
     * region adds that region to the same step - so undoing a drag across a seam puts both back at
     * once.
     */
    private record State(
            Map<Area, String> regions,
            Map<Path, String> spawns,
            Map<Path, String> items,
            String[] label) {
        State(Map<Area, String> regions, Map<Path, String> spawns, Map<Path, String> items) {
            this(regions, spawns, items, new String[1]);
        }

        /** The line the edit answered with, for the Undo and Redo buttons to name it by. */
        String said() {
            return label[0];
        }
    }

    private final java.util.Deque<State> undo = new java.util.ArrayDeque<>();
    private final java.util.Deque<State> redo = new java.util.ArrayDeque<>();
    private static final int MAX_UNDO = 100;

    /** The step the edit in hand is building, or null between edits. */
    private State step;

    /**
     * Each touched area's edges before the edit, to tell whether its neighbours need building
     * again.
     */
    private final Map<Area, Long> edgeBefore = new HashMap<>();

    /** One stored height step: the cache keeps heights as a byte in units of 8. */
    private static final int HEIGHT_STEP = 8;

    /**
     * Keeps the active region as it is before an edit changes it: once per region per edit, in the
     * edit's one undo step.
     */
    private void snapshot() {
        if (step == null) {
            step =
                    new State(
                            new LinkedHashMap<>(),
                            spawns == null ? Map.of() : spawns.snapshot(),
                            itemSpawns == null ? Map.of() : itemSpawns.snapshot());
            undo.push(step);
            while (undo.size() > MAX_UNDO) undo.removeLast();
            redo.clear();
        }
        if (!step.regions().containsKey(active)) {
            step.regions().put(active, region.serialize());
            edgeBefore.put(active, edgeSignature());
        }
    }

    /** An edit that turned out to change nothing takes its undo step back. */
    private void dropStep() {
        if (step != null) undo.remove(step);
        step = null;
    }

    /** Starts an edit: a fresh undo step, built as it goes. */
    private void beginEdit() {
        step = null;
        edgeBefore.clear();
    }

    /** The regions a step holds, as they are now - what undoing it would lose, for redo. */
    private State capture(State like) {
        Map<Area, String> now = new LinkedHashMap<>();
        for (Area a : like.regions().keySet()) {
            if (areas.contains(a)) now.put(a, regionOf(a).serialize());
        }
        return new State(
                now,
                spawns == null ? Map.of() : spawns.snapshot(),
                itemSpawns == null ? Map.of() : itemSpawns.snapshot());
    }

    /** A step carries its edit's name across undo and redo. */
    private static State named(State into, State from) {
        into.label()[0] = from.said();
        return into;
    }

    private void restore(State s) {
        Map<Path, String> npcsWere = spawns == null ? Map.of() : spawns.snapshot();
        Map<Path, String> itemsWere = itemSpawns == null ? Map.of() : itemSpawns.snapshot();
        List<Area> put = new ArrayList<>();
        for (Map.Entry<Area, String> e : s.regions().entrySet()) {
            if (!areas.contains(e.getKey())) continue;
            activate(e.getKey());
            region = RegionToml.parse(e.getValue());
            rebuildGround();
            dirty = true;
            changed(true, true, true);
            put.add(e.getKey());
        }
        if (spawns != null) spawns.restore(s.spawns);
        if (itemSpawns != null) itemSpawns.restore(s.items);
        // Npcs and ground items are in no one region's text: wherever they
        // were or are now, those regions draw them again.
        boolean npcs = spawns != null && !npcsWere.equals(spawns.snapshot());
        boolean items = itemSpawns != null && !itemsWere.equals(itemSpawns.snapshot());
        if (npcs || items) {
            for (Area a : areas) {
                if (a.baseX < 0 || put.contains(a)) continue;
                activate(a);
                if (items) render.setItems(itemSpawns);
                changed(false, items, npcs);
            }
        }
        for (Area a : put) touchSeams(a);
        activate(focus);
    }

    synchronized Map<String, Object> undo() {
        needRegion();
        beginEdit();
        if (undo.isEmpty()) throw new Engine.Refused("Nothing to undo");
        State s = undo.pop();
        redo.push(named(capture(s), s));
        restore(s);
        return answer(s.said() == null ? "Undone" : "Undone: " + s.said(), List.of());
    }

    synchronized Map<String, Object> redo() {
        needRegion();
        beginEdit();
        if (redo.isEmpty()) throw new Engine.Refused("Nothing to redo");
        State s = redo.pop();
        undo.push(named(capture(s), s));
        restore(s);
        return answer(s.said() == null ? "Redone" : "Redone: " + s.said(), List.of());
    }

    /**
     * Everything derived from the tiles themselves, after an edit to a floor, a height or a bridge
     * rather than to something standing on one.
     */
    private void rebuildGround() {
        int[] shown = shownAt();
        terrain = Terrain.of(region, shown[0], shown[1], edgeLookup());
        render = new MapRender(region, floors, objectDefs, shown[0], shown[1], edgeLookup());
        render.setSpawns(spawns, baseX, baseY);
        render.setItems(itemSpawns);
        grounds.clear();
    }

    /**
     * What an edit answers: the document, what happened, and the selection now - as picks, the
     * shape {@link #pick} answers in - or null to keep the one the page has.
     */
    private Map<String, Object> answer(String said, List<String> select) {
        Map<String, Object> out = new LinkedHashMap<>();
        // The picks first, while the region the edit was made in is still active:
        // the references are its own until tagged with where it sits.
        List<Map<String, Object>> picks = null;
        if (select != null) {
            picks = new ArrayList<>();
            for (String ref : select) {
                int[] at = ref == null ? null : placeOf(ref);
                if (at == null) continue;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put(
                        "kind",
                        switch (ref.charAt(0)) {
                            case 'o' -> "object";
                            case 'n' -> "npc";
                            case 'i' -> "item";
                            default -> "tile";
                        });
                p.put("x", at[0]);
                p.put("y", at[1]);
                p.put("plane", at[2]);
                p.put("ref", ref);
                Object thing = resolve(ref);
                if (thing instanceof RegionToml.Loc loc) p.put("id", loc.id);
                else if (thing instanceof NpcSpawns.Spawn sp) p.put("id", sp.id);
                else if (thing instanceof ItemSpawns.Spawn sp) p.put("id", sp.id);
                picks.add(tag(p, active));
            }
        }
        // The first line an edit answers with names its undo step; a selection
        // spread over regions renames it with every region's line (perArea).
        if (step != null && step.said() == null && said != null && !said.isEmpty())
            step.label()[0] = said;
        out.put("document", document());
        out.put("said", said);
        out.put("select", picks);
        return out;
    }

    /** A no-op said out loud: nothing changed, so no undo step and no dirty mark. */
    private Map<String, Object> unchanged(String said) {
        Map<String, Object> out = answer(said, null);
        out.put("unchanged", true);
        return out;
    }

    private void edited(boolean ground, boolean objects, boolean npcs) {
        dirty = true;
        if (ground) rebuildGround();
        changed(ground, objects, npcs);
        // Its neighbours read its edges: built again when those changed.
        if (ground) {
            Long before = edgeBefore.get(active);
            long now = edgeSignature();
            if (before == null || before != now) {
                touchSeams(active);
                edgeBefore.put(active, now);
            }
        }
    }

    /**
     * One edit, on whichever regions on screen its references are in. Tiles dragged to come in the
     * 3D view's frame when {@code frame} is set - the anchor's tiles are 0 to 63, the region east
     * of it 64 to 127 - and are otherwise the thing's own region's, as a dialog gives them.
     */
    @SuppressWarnings("unchecked")
    synchronized Map<String, Object> edit(Map<String, Object> p) {
        needRegion();
        Object v = p.get("version");
        if (v instanceof Number n && n.intValue() != version) {
            throw new Engine.Refused("The region changed while that was on its way - try it again");
        }
        beginEdit();
        String op = String.valueOf(p.get("op"));
        int plane = planeOf(p.get("plane") instanceof Number n ? n.intValue() : 0);
        List<String> refs = new ArrayList<>();
        if (p.get("refs") instanceof List<?> list) {
            for (Object r : list) if (r != null) refs.add(String.valueOf(r));
        }
        String ref = p.get("ref") == null ? null : String.valueOf(p.get("ref"));
        boolean frame = Boolean.TRUE.equals(p.get("frame"));
        int z = p.get("z") instanceof Number zn ? zn.intValue() : -1;
        try {
            return switch (op) {
                case "blocked" ->
                        perArea(
                                refs,
                                in ->
                                        blocked(
                                                in,
                                                plane,
                                                p.get("value") instanceof Boolean b ? b : null));
                case "movement" ->
                        perArea(
                                refs.isEmpty() && ref != null ? List.of(ref) : refs,
                                in -> movement(in, plane, Boolean.TRUE.equals(p.get("blocked"))));
                case "bridge" -> perArea(refs, in -> bridge(in, plane));
                case "floor" ->
                        perArea(refs, in -> floor(in, plane, (Map<String, Object>) p.get("floor")));
                case "heights" -> heightsAcross(refs, plane, p);
                case "moveObject" -> moveObjectTo(ref, plane, num(p, "x"), num(p, "y"), z, frame);
                case "moveNpc" ->
                        moveNpcTo(
                                ref,
                                num(p, "x"),
                                num(p, "y"),
                                z,
                                Boolean.TRUE.equals(p.get("world")),
                                frame);
                case "moveItem" -> moveItemTo(ref, num(p, "x"), num(p, "y"), frame);
                case "moveGroup" -> moveGroup(refs, plane, num(p, "dx"), num(p, "dy"));
                case "moveIcon" -> inAreaOf(ref, r -> moveIcon(r, num(p, "x"), num(p, "y")));
                case "rotate" ->
                        perArea(
                                refs,
                                in ->
                                        rotate(
                                                in,
                                                p.get("rotation") instanceof Number r
                                                        ? r.intValue()
                                                        : -1));
                case "remove" -> perArea(refs, in -> remove(in, plane));
                case "clearTiles" ->
                        perArea(
                                refs,
                                in -> clearTiles(in, plane, !Boolean.FALSE.equals(p.get("all"))));
                case "add" ->
                        addAt(
                                String.valueOf(p.get("kind")),
                                num(p, "id"),
                                num(p, "x"),
                                num(p, "y"),
                                plane,
                                frame);
                case "duplicateNpc" -> inAreaOf(ref, this::duplicateNpc);
                case "addIcon" -> addIconAt(num(p, "id"), num(p, "x"), num(p, "y"), plane, frame);
                case "duplicateIcon" -> inAreaOf(ref, this::duplicateIcon);
                case "npcFields" ->
                        inAreaOf(ref, r -> npcFields(r, (Map<String, Object>) p.get("fields")));
                case "cut" -> cut(refs, plane);
                case "paste" -> paste(refs, plane);
                case "bringIcon" -> inAreaOf(ref, this::bringIcon);
                default -> throw new Engine.Refused("Not an edit the World Editor makes: " + op);
            };
        } finally {
            step = null;
            edgeBefore.clear();
        }
    }

    /** A page's reference to one thing, as its region reads it - with that region active. */
    private String routeIn(String ref) {
        Routed r = route(ref);
        if (r == null) return ref;
        activate(r.area());
        return r.ref();
    }

    /** A command about one thing, run in the region it is in. */
    private Map<String, Object> inAreaOf(
            String ref, java.util.function.Function<String, Map<String, Object>> run) {
        if (ref == null) return run.apply(null);
        Routed r = route(ref);
        if (r == null) throw new Engine.Refused("That is in a region no longer on screen");
        activate(r.area());
        return run.apply(r.ref());
    }

    /**
     * A command about a selection, run once in each region the selection is in - as one undo step,
     * and answered as one: each region's line, and the selection each leaves.
     */
    private Map<String, Object> perArea(
            List<String> refs, java.util.function.Function<List<String>, Map<String, Object>> run) {
        Map<Area, List<String>> groups = byArea(refs);
        if (groups.size() <= 1) {
            Area a = groups.isEmpty() ? focus : groups.keySet().iterator().next();
            activate(a);
            return run.apply(groups.isEmpty() ? List.of() : groups.get(a));
        }
        List<String> said = new ArrayList<>();
        List<Object> select = null;
        boolean changedAny = false;
        Engine.Refused refused = null;
        // Npcs and ground items are named by their place in one list, which an edit in the first
        // region shifts for the next: held here as themselves, and named again when their turn
        // comes.
        Map<String, Object> held = new HashMap<>();
        for (List<String> in : groups.values()) {
            for (String ref : in) {
                Object at = ref.startsWith("n:") || ref.startsWith("i:") ? resolve(ref) : null;
                if (at != null) held.put(ref, at);
            }
        }
        for (Map.Entry<Area, List<String>> g : groups.entrySet()) {
            activate(g.getKey());
            List<String> in = new ArrayList<>();
            for (String ref : g.getValue()) {
                Object at = held.get(ref);
                String now =
                        at instanceof NpcSpawns.Spawn sp
                                ? refOf(sp)
                                : at instanceof ItemSpawns.Spawn sp ? refOf(sp) : ref;
                if (now != null) in.add(now);
            }
            Map<String, Object> r;
            try {
                r = run.apply(in);
            } catch (Engine.Refused e) {
                refused = e;
                continue;
            }
            if (!Boolean.TRUE.equals(r.get("unchanged"))) changedAny = true;
            Object line = r.get("said");
            if (line != null && !String.valueOf(line).isEmpty())
                said.add(g.getKey().name + ": " + line);
            if (r.get("select") instanceof List<?> l) {
                if (select == null) select = new ArrayList<>();
                select.addAll(l);
            }
        }
        if (said.isEmpty() && refused != null) throw refused;
        if (step != null && !said.isEmpty()) step.label()[0] = String.join("  ·  ", said);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("document", document());
        out.put("said", String.join("  ·  ", said));
        out.put("select", select);
        if (!changedAny) out.put("unchanged", true);
        return out;
    }

    /**
     * Heights over a selection in more than one region: the same rules, with Level and Flatten
     * worked out from every tile selected wherever it is, so the regions end at one height. A ramp
     * stays in one region.
     */
    private Map<String, Object> heightsAcross(List<String> refs, int plane, Map<String, Object> p) {
        Map<Area, List<String>> groups = byArea(refs);
        String rule = String.valueOf(p.get("rule"));
        if (groups.size() <= 1) return perArea(refs, in -> heights(in, plane, p));
        if (rule.equals("ramp")) {
            throw new Engine.Refused(
                    "A ramp stays inside one region - ramp each side of the seam on its own");
        }
        if (!rule.equals("level") && !rule.equals("flatten"))
            return perArea(refs, in -> heights(in, plane, p));
        List<Integer> heights = new ArrayList<>();
        for (Map.Entry<Area, List<String>> g : groups.entrySet()) {
            activate(g.getKey());
            for (int[] t : tilesOf(g.getValue(), plane))
                heights.add(terrain.cornerHeight(t[0], t[1], t[2]));
        }
        if (heights.size() < 2) {
            throw new Engine.Refused(
                    rule.equals("level")
                            ? "Ctrl+click at least two tiles - the last one is the anchor"
                            : "Ctrl+click at least two tiles to flatten");
        }
        long sum = 0;
        for (int h : heights) sum += h;
        // The primary's region comes last, and its tile last in it.
        int target =
                rule.equals("level")
                        ? heights.get(heights.size() - 1)
                        : Math.round(sum / (float) heights.size());
        Map<String, Object> to = new LinkedHashMap<>(p);
        to.put("rule", "to");
        to.put("target", target);
        to.put("what", rule.equals("level") ? "Level" : "Flatten");
        return perArea(refs, in -> heights(in, plane, to));
    }

    /** A tile given by the page: in the 3D view's frame, or in {@code own}'s region. */
    private Spot target(int x, int y, boolean frame, Area own) {
        if (frame) return spot(x, y);
        return onGrid(x, y) ? new Spot(own, x, y) : null;
    }

    /** An object dragged or moved - into another region on screen too. */
    private Map<String, Object> moveObjectTo(
            String ref, int plane, int x, int y, int z, boolean frame) {
        Routed from = route(ref);
        if (from == null) throw new Engine.Refused("That object is not there any more");
        activate(from.area());
        Spot to = target(x, y, frame, from.area());
        if (to == null) {
            throw new Engine.Refused(
                    frame
                            ? "That is off the regions on screen"
                            : "Tile X and Y must be 0-63, plane 0-3.");
        }
        if (to.area() == from.area()) return moveObject(from.ref(), plane, to.x(), to.y(), z);
        return moveObjectAcross(from.ref(), plane, to, z);
    }

    /**
     * An object into the region next door: out of this one - the blocked tiles it held left clear,
     * unless something else stands there - and into that one, blocking the same way it did. Its
     * minimap icons stay: they are marks on this region's own map.
     */
    private Map<String, Object> moveObjectAcross(String ref, int plane, Spot to, int z) {
        if (!(resolve(ref) instanceof RegionToml.Loc loc))
            throw new Engine.Refused("That object is not there any more");
        if (z >= PLANES) throw new Engine.Refused("Tile X and Y must be 0-63, plane 0-3.");
        int[] from = placeOf(ref);
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
        int rot = loc.rotation();
        int w = def == null ? 1 : def.widthAt(rot), h = def == null ? 1 : def.heightAt(rot);
        boolean blocks = objectDefs.get(loc.id).blocks(loc.type());
        snapshot();
        boolean carried = false;
        if (blocks) {
            List<int[]> was = com.ucm.toml.Blocking.footprint(w, h, from[0], from[1], GRID);
            carried = com.ucm.toml.Blocking.anyBlocked(region, was, from[2]);
            com.ucm.toml.Blocking.Coverage others = coverageExcluding(loc, from[2]);
            for (int[] t : was) {
                if (!others.covers(t[0], t[1], from[2]))
                    region.setBlocked(t[0], t[1], from[2], false);
            }
        }
        RegionToml.Tile was = region.peek(from[0], from[1], from[2]);
        if (was != null) was.objects.remove(loc);
        edited(false, true, false);
        activate(to.area());
        int toZ = z >= 0 ? z : groundPlane(to.x(), to.y(), plane, from[2]);
        snapshot();
        region.tile(to.x(), to.y(), toZ).objects.add(loc);
        if (carried)
            com.ucm.toml.Blocking.setAll(
                    region, com.ucm.toml.Blocking.footprint(w, h, to.x(), to.y(), GRID), toZ, true);
        edited(false, true, false);
        return answer(
                objectName(loc.id) + " moved to " + where(to.x(), to.y()) + " in " + to.area().name,
                List.of(refOf(loc, to.x(), to.y(), toZ)));
    }

    /**
     * A spawn dragged, or relocated by world coordinates - it can cross into any region on screen.
     */
    private Map<String, Object> moveNpcTo(
            String ref, int x, int y, int z, boolean world, boolean frame) {
        Routed from = route(ref);
        if (from == null) throw new Engine.Refused("That npc is not there any more");
        activate(from.area());
        if (world) return moveNpc(from.ref(), x, y, z, true);
        Spot to = target(x, y, frame, from.area());
        if (to == null) throw new Engine.Refused("That is off the regions on screen");
        if (to.area().baseX < 0)
            throw new Engine.Refused("A library map has no npcs of its own - place the map first");
        activate(to.area());
        Map<String, Object> out = moveNpc(from.ref(), to.x(), to.y(), z, false);
        drawnAgain(from.area(), false, true);
        return out;
    }

    /** A ground item dragged - into any region on screen with a place in the world. */
    private Map<String, Object> moveItemTo(String ref, int x, int y, boolean frame) {
        Routed from = route(ref);
        if (from == null) throw new Engine.Refused("That item is not there any more");
        activate(from.area());
        Spot to = target(x, y, frame, from.area());
        if (to == null) throw new Engine.Refused("That is off the regions on screen");
        if (to.area().baseX < 0)
            throw new Engine.Refused("A library map has no ground items of its own");
        activate(to.area());
        Map<String, Object> out = moveItem(from.ref(), to.x(), to.y());
        drawnAgain(from.area(), true, false);
        return out;
    }

    /** A region that lost a spawn to another draws again without it; nothing of its own changed. */
    private void drawnAgain(Area a, boolean objects, boolean npcs) {
        if (a == active) return;
        Area was = active;
        activate(a);
        if (objects) render.setItems(itemSpawns);
        changed(false, objects, npcs);
        activate(was);
    }

    /** Browse and place: onto a tile of any region on screen. */
    private Map<String, Object> addAt(String kind, int id, int x, int y, int plane, boolean frame) {
        Spot at = target(x, y, frame, focus);
        if (at == null)
            throw new Engine.Refused("Select a tile first - the browser puts things on it");
        activate(at.area());
        return add(kind, id, at.x(), at.y(), plane);
    }

    private static int num(Map<String, Object> p, String key) {
        Object v = p.get(key);
        if (!(v instanceof Number n)) throw new Engine.Refused("Missing " + key);
        return n.intValue();
    }

    private static String plural(int n, String one) {
        return n + " " + one + (n == 1 ? "" : "s");
    }

    /** Where a reference points: its tile and plane, or null when it is gone. */
    private int[] placeOf(String ref) {
        Object at = resolve(ref);
        if (at == null) return null;
        if (at instanceof NpcSpawns.Spawn sp) return new int[] {sp.x - baseX, sp.y - baseY, sp.z};
        if (at instanceof ItemSpawns.Spawn sp) return new int[] {sp.x - baseX, sp.y - baseY, sp.z};
        String[] f = ref.split(":");
        return new int[] {
            Integer.parseInt(f[REF_X]), Integer.parseInt(f[REF_Y]), Integer.parseInt(f[REF_PLANE])
        };
    }

    private String refOf(RegionToml.Loc loc, int x, int y, int z) {
        RegionToml.Tile tile = region.peek(x, y, z);
        int slot = tile == null ? -1 : indexOfIdentity(tile.objects, loc);
        return slot < 0 ? "t:" + x + ":" + y + ":" + z : "o:" + x + ":" + y + ":" + z + ":" + slot;
    }

    private String refOf(NpcSpawns.Spawn sp) {
        NpcSpawns.Spawn live = sp == null || spawns == null ? null : spawns.live(sp);
        int i = live == null ? -1 : spawns.all().indexOf(live);
        return i < 0 ? null : "n:" + i;
    }

    private String refOf(ItemSpawns.Spawn sp) {
        ItemSpawns.Spawn live = sp == null || itemSpawns == null ? null : itemSpawns.live(sp);
        int i = live == null ? -1 : itemSpawns.all().indexOf(live);
        return i < 0 ? null : "i:" + i;
    }

    /**
     * The tiles a tile command acts on (MapEditorPanel.heightPicks). An object or npc in the
     * selection stands for the tile it is on, on the plane shown: you cannot raise a wall, only the
     * ground under it.
     */
    private List<int[]> tilesOf(List<String> refs, int plane) {
        List<int[]> out = new ArrayList<>();
        for (String ref : refs) {
            int[] at = placeOf(ref);
            if (at == null) continue;
            int[] tile = ref.startsWith("t:") ? at : new int[] {at[0], at[1], plane};
            boolean seen = false;
            for (int[] had : out)
                seen |= had[0] == tile[0] && had[1] == tile[1] && had[2] == tile[2];
            if (!seen) out.add(tile);
        }
        return out;
    }

    private static List<String> tileRefs(List<int[]> tiles) {
        List<String> out = new ArrayList<>();
        for (int[] t : tiles) out.add("t:" + t[0] + ":" + t[1] + ":" + t[2]);
        return out;
    }

    /**
     * The plane the surface under a tile is stored on at the level viewed: one up on a bridged
     * column (MapEditorPanel.groundPlane). {@code was} is kept when it already names one of that
     * column's two drawn planes.
     */
    private int groundPlane(int x, int y, int plane, int was) {
        if (!region.bridge(x, y) || plane + 1 >= PLANES) return plane;
        return was == plane || was == plane + 1 ? was : plane + 1;
    }

    // --- tile flags ---------------------------------------------------------------------

    /** Blocked on or off over the selection; with no value, on if any tile is still open. */
    private Map<String, Object> blocked(List<String> refs, int plane, Boolean value) {
        List<int[]> tiles = tilesOf(refs, plane);
        if (tiles.isEmpty()) throw new Engine.Refused("Select a tile first");
        boolean on =
                value != null
                        ? value
                        : tiles.stream().anyMatch(t -> !region.blocked(t[0], t[1], t[2]));
        if (tiles.stream().allMatch(t -> region.blocked(t[0], t[1], t[2]) == on)) {
            return unchanged(
                    plural(tiles.size(), "tile") + " already " + (on ? "blocked" : "walkable"));
        }
        snapshot();
        for (int[] t : tiles) region.setBlocked(t[0], t[1], t[2], on);
        edited(false, false, false);
        return answer((on ? "Blocked " : "Unblocked ") + plural(tiles.size(), "tile"), null);
    }

    // --- floors --------------------------------------------------------------------------

    private static Integer rgbOf(Color c) {
        return c == null ? null : c.getRGB() & Rgb.MASK;
    }

    /**
     * Every underlay and overlay a tile can be given, with the colour each shows (an overlay's as
     * the map paints it, from its texture where it has one; null for one the client draws as
     * nothing), and each overlay shape's picture at each rotation: 8 by 8, rows from the north, 1
     * where the overlay covers. Shape 0 covers the tile.
     */
    synchronized Map<String, Object> floors() {
        needRegion();
        List<Map<String, Object>> under = new ArrayList<>();
        for (int id : floors.underlayIds()) {
            Map<String, Object> u = new LinkedHashMap<>();
            u.put("id", id);
            u.put("rgb", rgbOf(floors.underlay(id)));
            under.add(u);
        }
        List<Map<String, Object>> over = new ArrayList<>();
        for (int id : floors.overlayIds()) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", id);
            o.put("rgb", rgbOf(floors.overlayMap(id)));
            if (floors.overlayTexture(id) >= 0) o.put("texture", floors.overlayTexture(id));
            over.add(o);
        }
        List<List<String>> shapes = new ArrayList<>();
        RegionToml.Tile probe = new RegionToml.Tile();
        for (int shape = 0; shape < SHAPES; shape++) {
            List<String> turns = new ArrayList<>();
            for (int rotation = 0; rotation < MapFormat.ROTATIONS; rotation++) {
                probe.attrOverlay = MapFormat.overlayOpcode(shape, rotation);
                byte[] mask = MapRender.shapeMask(probe);
                StringBuilder bits = new StringBuilder(MapRender.SUB * MapRender.SUB);
                for (int i = 0; i < MapRender.SUB * MapRender.SUB; i++)
                    bits.append(mask == null || mask[i] != 0 ? '1' : '0');
                turns.add(bits.toString());
            }
            shapes.add(turns);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("underlays", under);
        out.put("overlays", over);
        out.put("shapes", shapes);
        out.put("size", MapRender.SUB);
        return out;
    }

    /** Overlay shapes the stored byte can say: (byte - 2) / 4, for bytes 2 to 49. */
    private static final int SHAPES = 12;

    /**
     * The floor of every tile under [refs]: any of underlay and overlay (a definition id, or -1 to
     * take it off), and the overlay's shape (0 to 11) and rotation (0 to 3). What [spec] leaves out
     * stays as it is. On a bridged column the floor painted is the one that shows, a plane up, as
     * heights are.
     */
    private Map<String, Object> floor(List<String> refs, int plane, Map<String, Object> spec) {
        if (spec == null || spec.isEmpty()) throw new Engine.Refused("Which floor?");
        Integer underlay = spec.get("underlay") instanceof Number n ? n.intValue() : null;
        Integer overlay = spec.get("overlay") instanceof Number n ? n.intValue() : null;
        Integer shape = spec.get("shape") instanceof Number n ? n.intValue() : null;
        Integer rotation = spec.get("rotation") instanceof Number n ? n.intValue() : null;
        if (underlay != null && underlay >= 0 && floors.underlay(underlay) == null) {
            throw new Engine.Refused("There is no underlay " + underlay + " in this cache");
        }
        if (overlay != null && overlay >= 0 && !floors.overlayIds().contains(overlay)) {
            throw new Engine.Refused("There is no overlay " + overlay + " in this cache");
        }
        if (shape != null && (shape < 0 || shape >= SHAPES))
            throw new Engine.Refused("A shape is 0 to " + (SHAPES - 1));
        if (rotation != null && (rotation < 0 || rotation >= MapFormat.ROTATIONS))
            throw new Engine.Refused("A rotation is 0 to " + (MapFormat.ROTATIONS - 1));
        List<int[]> tiles = tilesOf(refs, plane);
        if (tiles.isEmpty()) throw new Engine.Refused("Select a tile first");
        snapshot();
        int changed = 0;
        for (int[] t : tiles) {
            RegionToml.Tile tile = region.tile(t[0], t[1], t[2]);
            Integer u0 = tile.attrUnderlay, o0 = tile.overlay, a0 = tile.attrOverlay;
            if (underlay != null)
                tile.attrUnderlay = underlay < 0 ? null : underlay + MapFormat.UNDERLAY_BASE;
            if (overlay != null) {
                if (overlay < 0) {
                    tile.overlay = null;
                    tile.attrOverlay = null;
                } else {
                    tile.overlay = overlay + MapFormat.OVERLAY_BASE;
                    if (tile.attrOverlay == null) tile.attrOverlay = MapFormat.FIRST_OVERLAY;
                }
            }
            if (tile.overlay != null && (shape != null || rotation != null)) {
                int s = shape != null ? shape : MapFormat.overlayShape(tile.attrOverlay);
                int r = rotation != null ? rotation : MapFormat.overlayRotation(tile.attrOverlay);
                tile.attrOverlay = MapFormat.overlayOpcode(s, r);
            }
            if (!Objects.equals(u0, tile.attrUnderlay)
                    || !Objects.equals(o0, tile.overlay)
                    || !Objects.equals(a0, tile.attrOverlay)) {
                changed++;
            }
        }
        if (changed == 0) {
            dropStep();
            return unchanged(
                    plural(tiles.size(), "tile")
                            + " already "
                            + (tiles.size() == 1 ? "has" : "have")
                            + " that floor");
        }
        edited(true, false, false);
        // Easy to do by accident: a path tile is often all overlay with no underlay beneath, so
        // taking its
        // overlay off leaves nothing, and the client draws no ground there at all.
        int bare = 0;
        for (int[] t : tiles) {
            RegionToml.Tile tile = region.peek(t[0], t[1], t[2]);
            if (tile == null || (tile.attrUnderlay == null && tile.overlay == null)) bare++;
        }
        return answer(
                "Floor of "
                        + plural(changed, "tile")
                        + " changed"
                        + (bare == 0
                                ? ""
                                : "  ·  "
                                        + plural(bare, "tile")
                                        + " now "
                                        + (bare == 1 ? "has" : "have")
                                        + " no underlay or overlay: a hole in the ground in game."
                                        + " Give "
                                        + (bare == 1 ? "it" : "them")
                                        + " an underlay"),
                null);
    }

    /** The sidebar's Movement choice, over everything selected in this region. */
    private Map<String, Object> movement(List<String> refs, int plane, boolean want) {
        List<int[]> tiles = movementTiles(refs, plane);
        if (tiles.isEmpty()) throw new Engine.Refused("That is not there any more");
        if (tiles.stream().allMatch(t -> region.blocked(t[0], t[1], plane) == want))
            return unchanged("No change");
        snapshot();
        for (int[] t : tiles) region.setBlocked(t[0], t[1], plane, want);
        edited(false, false, false);
        return answer((want ? "Blocked " : "Unblocked ") + plural(tiles.size(), "tile"), null);
    }

    /**
     * The tiles Movement acts on, on the plane shown. An object on that plane covers its whole
     * footprint, not the one tile it is filed under: a 2x2 tree blocked one square at a time leaves
     * a gap nobody can see. Anything else stands for the tile it is on.
     */
    private List<int[]> movementTiles(List<String> refs, int plane) {
        List<int[]> out = new ArrayList<>();
        for (String ref : refs) {
            int[] place = placeOf(ref);
            if (place == null) continue;
            List<int[]> here =
                    resolve(ref) instanceof RegionToml.Loc loc && place[2] == plane
                            ? footprintOf(loc, place[0], place[1])
                            : List.of(new int[] {place[0], place[1]});
            for (int[] t : here) {
                if (out.stream().noneMatch(had -> had[0] == t[0] && had[1] == t[1])) out.add(t);
            }
        }
        return out;
    }

    /**
     * How many tiles a selection's Movement covers, and whether they agree: blocked, walkable, or
     * null for both.
     */
    private record Many(int tiles, Boolean blocked) {}

    /**
     * Movement over a selection, wherever on screen its things are. Leaves another region active.
     */
    private Many movementOver(List<String> selection, int plane) {
        int tiles = 0, blocked = 0;
        for (Map.Entry<Area, List<String>> g : byArea(selection).entrySet()) {
            activate(g.getKey());
            for (int[] t : movementTiles(g.getValue(), plane)) {
                tiles++;
                if (region.blocked(t[0], t[1], plane)) blocked++;
            }
        }
        return new Many(tiles, tiles == 0 || (blocked > 0 && blocked < tiles) ? null : blocked > 0);
    }

    private List<int[]> footprintOf(RegionToml.Loc loc, int x, int y) {
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
        int rot = loc.rotation();
        return com.ucm.toml.Blocking.footprint(
                def == null ? 1 : def.widthAt(rot),
                def == null ? 1 : def.heightAt(rot),
                x,
                y,
                GRID);
    }

    /**
     * The bridge flag over the selection - bit 2 of a column's plane-1 settings, per column rather
     * than per plane (MapEditorPanel.toggleBridge).
     */
    private Map<String, Object> bridge(List<String> refs, int plane) {
        List<int[]> tiles = tilesOf(refs, plane);
        if (tiles.isEmpty()) throw new Engine.Refused("Select a tile first");
        boolean on = tiles.stream().anyMatch(t -> !region.bridge(t[0], t[1]));
        snapshot();
        for (int[] t : tiles) region.setBridge(t[0], t[1], on);
        edited(true, true, true);
        return answer(
                (on ? "Bridged " : "Cleared the bridge on ") + plural(tiles.size(), "tile"), null);
    }

    // --- heights ------------------------------------------------------------------------

    /**
     * The stored height a tile has, written or not, recovered from the one the renderer resolved.
     */
    private int storedAt(int[] t) {
        return (below(t) - terrain.cornerHeight(t[0], t[1], t[2])) / HEIGHT_STEP;
    }

    /** The stored height that puts a tile's corner at a world height. */
    private int storedFor(int[] t, int worldHeight) {
        return (below(t) - worldHeight) / HEIGHT_STEP;
    }

    /** What a tile's height is measured from: the plane below, or zero. */
    private int below(int[] t) {
        return t[2] == 0 ? 0 : terrain.cornerHeight(t[0], t[1], t[2] - 1);
    }

    /** One byte, and 1 reads back as 0 - so a nudge onto 1 carries on to 2. */
    private static int clampStored(int value) {
        int held = Math.max(0, Math.min(CacheBytes.U8_MAX, value));
        return held == 1 ? 2 : held;
    }

    /**
     * The height tools (MapEditorPanel.nudgeHeights, matchHeights, flattenHeights, setHeight,
     * rampHeights): {@code rule} is nudge (with steps, positive up), level (with the anchor - the
     * last pick), flatten, set (with value: the elevation, or the rise over the plane below) or
     * ramp.
     */
    private Map<String, Object> heights(List<String> refs, int plane, Map<String, Object> p) {
        List<int[]> tiles = tilesOf(refs, plane);
        if (tiles.isEmpty()) throw new Engine.Refused("Select a tile first");
        String rule = String.valueOf(p.get("rule"));
        if (rule.equals("ramp")) return ramp(tiles, p);
        java.util.function.ToIntFunction<int[]> to;
        String what;
        switch (rule) {
            case "nudge" -> {
                int steps = num(p, "steps");
                to = t -> storedAt(t) + steps;
                what = steps < 0 ? "Lower" : "Raise";
            }
            case "level" -> {
                if (tiles.size() < 2)
                    throw new Engine.Refused(
                            "Ctrl+click at least two tiles - the last one is the anchor");
                int[] anchor = tiles.get(tiles.size() - 1);
                int target = terrain.cornerHeight(anchor[0], anchor[1], anchor[2]);
                to = t -> storedFor(t, target);
                what = "Level";
            }
            case "flatten" -> {
                if (tiles.size() < 2)
                    throw new Engine.Refused("Ctrl+click at least two tiles to flatten");
                long sum = 0;
                for (int[] t : tiles) sum += terrain.cornerHeight(t[0], t[1], t[2]);
                int target = Math.round(sum / (float) tiles.size());
                to = t -> storedFor(t, target);
                what = "Flatten";
            }
            case "set" -> {
                int want = num(p, "value");
                to = t -> storedFor(t, below(t) - want);
                what = "Set";
            }
            case "to" -> {
                int target = num(p, "target");
                to = t -> storedFor(t, target);
                what = String.valueOf(p.getOrDefault("what", "Set"));
            }
            default -> throw new Engine.Refused("No such height rule: " + rule);
        }
        // Worked out before anything is written, so a run that moves nothing leaves no undo step.
        Map<int[], Integer> writes = new LinkedHashMap<>();
        for (int[] t : tiles) {
            int now = clampStored(to.applyAsInt(t));
            if (now != storedAt(t)) writes.put(t, now);
        }
        if (writes.isEmpty()) {
            return unchanged(
                    switch (rule) {
                        case "nudge" ->
                                "Already as "
                                        + (num(p, "steps") < 0 ? "low" : "high")
                                        + " as the format goes";
                        case "level" ->
                                "Level: the anchor is already that height. Ctrl+click a tile at the"
                                        + " height you want, last - or use Set height.";
                        case "flatten" -> "Flatten: the selection is already level";
                        default -> "Every selected tile is already at " + num(p, "value");
                    });
        }
        snapshot();
        for (Map.Entry<int[], Integer> e : writes.entrySet()) {
            region.tile(e.getKey()[0], e.getKey()[1], e.getKey()[2]).height = e.getValue();
        }
        edited(true, true, true);
        return answer(what + ": " + plural(writes.size(), "tile"), null);
    }

    /**
     * What the Ramp dialog opens with: the uphill direction the ground past each end suggests, and
     * the elevations there, for every direction.
     */
    synchronized Map<String, Object> rampPlan(int plane, List<Object> refList) {
        needRegion();
        List<String> outerRefs = new ArrayList<>();
        if (refList != null) for (Object r : refList) outerRefs.add(String.valueOf(r));
        Map<Area, List<String>> groups = byArea(outerRefs);
        if (groups.size() > 1)
            throw new Engine.Refused(
                    "A ramp stays inside one region - ramp each side of the seam on its own");
        List<String> refs = groups.isEmpty() ? List.of() : groups.values().iterator().next();
        if (!groups.isEmpty()) activate(groups.keySet().iterator().next());
        List<int[]> tiles = tilesOf(refs, planeOf(plane));
        if (tiles.isEmpty()) throw new Engine.Refused("Select the tiles the stairs stand on first");
        int[] box = boxOf(tiles);
        int z = tiles.get(0)[2];
        com.ucm.render.Ramp.Direction guess =
                box[BOX_Y1] - box[BOX_Y0] >= box[BOX_X1] - box[BOX_X0]
                        ? com.ucm.render.Ramp.Direction.NORTH
                        : com.ucm.render.Ramp.Direction.EAST;
        int steepest = 0;
        List<Map<String, Object>> dirs = new ArrayList<>();
        for (com.ucm.render.Ramp.Direction d : com.ucm.render.Ramp.Direction.values()) {
            int rise = rampEnd(d, false, box, z) - rampEnd(d, true, box, z);
            if (rise > steepest) {
                steepest = rise;
                guess = d;
            }
            dirs.add(
                    Map.of(
                            "dir",
                            d.name(),
                            "label",
                            d.label,
                            "bottom",
                            -rampEnd(d, false, box, z),
                            "top",
                            -rampEnd(d, true, box, z)));
        }
        int[] anchor = tiles.get(tiles.size() - 1);
        return Map.of(
                "guess",
                guess.name(),
                "dirs",
                dirs,
                "box",
                Arrays.stream(box).boxed().toList(),
                "now",
                below(anchor) - terrain.cornerHeight(anchor[0], anchor[1], anchor[2]),
                "tiles",
                tiles.size());
    }

    private static int[] boxOf(List<int[]> tiles) {
        int x0 = Integer.MAX_VALUE,
                y0 = Integer.MAX_VALUE,
                x1 = Integer.MIN_VALUE,
                y1 = Integer.MIN_VALUE;
        for (int[] t : tiles) {
            x0 = Math.min(x0, t[0]);
            y0 = Math.min(y0, t[1]);
            x1 = Math.max(x1, t[0]);
            y1 = Math.max(y1, t[1]);
        }
        return new int[] {x0, y0, x1, y1};
    }

    /** World height of the ground just past one end of a ramp, at the middle of that end. */
    private int rampEnd(com.ucm.render.Ramp.Direction dir, boolean high, int[] box, int z) {
        int x0 = box[BOX_X0], y0 = box[BOX_Y0], x1 = box[BOX_X1], y1 = box[BOX_Y1];
        boolean lowCoordinates =
                switch (dir) {
                    case NORTH, EAST -> !high;
                    case SOUTH, WEST -> high;
                };
        int x, y;
        if (dir.alongY()) {
            x = (x0 + x1) / 2;
            y = lowCoordinates ? y0 - 1 : y1 + 1;
        } else {
            x = lowCoordinates ? x0 - 1 : x1 + 1;
            y = (y0 + y1) / 2;
        }
        return terrain.cornerHeight(Math.max(0, x), Math.max(0, y), z);
    }

    /**
     * An even slope over the selection's box, by corners - so the column east and the row north of
     * it change too, holding its far corners (Ramp).
     */
    private Map<String, Object> ramp(List<int[]> tiles, Map<String, Object> p) {
        int[] box = boxOf(tiles);
        int z = tiles.get(0)[2];
        com.ucm.render.Ramp.Direction dir;
        try {
            dir = com.ucm.render.Ramp.Direction.valueOf(String.valueOf(p.get("dir")));
        } catch (IllegalArgumentException e) {
            throw new Engine.Refused("Which way is uphill?");
        }
        int bottom = num(p, "bottom"), top = num(p, "top");
        Map<String, Integer> writes = new LinkedHashMap<>();
        int pastEdge = 0;
        for (com.ucm.render.Ramp.Corner c :
                com.ucm.render.Ramp.corners(
                        box[BOX_X0], box[BOX_Y0], box[BOX_X1], box[BOX_Y1], dir, -bottom, -top)) {
            if (c.x() >= GRID || c.y() >= GRID) {
                pastEdge++;
                continue;
            }
            int[] t = {c.x(), c.y(), z};
            int stored = clampStored(storedFor(t, c.height()));
            if (stored != storedAt(t)) writes.put(c.x() + ":" + c.y(), stored);
        }
        if (writes.isEmpty())
            return unchanged("Ramp: already an even slope from " + bottom + " to " + top);
        snapshot();
        for (Map.Entry<String, Integer> e : writes.entrySet()) {
            String[] xy = e.getKey().split(":");
            region.tile(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]), z).height = e.getValue();
        }
        edited(true, true, true);
        return answer(
                "Ramp: "
                        + plural(writes.size(), "tile")
                        + (pastEdge > 0
                                ? " - the far edge is in the next region, so ramp that side there"
                                        + " too"
                                : ""),
                null);
    }

    // --- moving -------------------------------------------------------------------------

    /**
     * Carries an object's blocked tiles with it - only for objects that stop movement: a road at
     * clip 0 was never what blocked the tile under it (MapEditorPanel.moveBlockedWith).
     */
    private void moveBlockedWith(
            RegionToml.Loc loc, int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
        if (!objectDefs.get(loc.id).blocks(loc.type())) return;
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
        int rot = loc.rotation();
        com.ucm.toml.Blocking.moveWith(
                region,
                def == null ? 1 : def.widthAt(rot),
                def == null ? 1 : def.heightAt(rot),
                fromX,
                fromY,
                fromZ,
                toX,
                toY,
                toZ,
                GRID,
                coverageExcluding(loc, fromZ));
    }

    /** Which tiles of a plane still have something standing on them, ignoring one object. */
    private com.ucm.toml.Blocking.Coverage coverageExcluding(RegionToml.Loc moving, int z) {
        boolean[] held = new boolean[GRID * GRID];
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                RegionToml.Tile tile = region.peek(x, y, z);
                if (tile == null) continue;
                for (RegionToml.Loc other : tile.objects) {
                    if (other == moving) continue;
                    for (int[] t : footprintOf(other, x, y)) held[t[1] * GRID + t[0]] = true;
                }
            }
        }
        return (tx, ty, tz) ->
                tz == z && tx >= 0 && ty >= 0 && tx < GRID && ty < GRID && held[ty * GRID + tx];
    }

    /**
     * Takes an object's minimap icons along - only ones linked to it and standing with it
     * (MapEditorPanel.moveIconsWith).
     *
     * @return how many came
     */
    private int moveIconsWith(
            RegionToml.Loc owner, int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
        List<int[]> companions =
                mapIcons.companionsOf(
                        region,
                        new MapIcons.Owner(MapIcons.Kind.OBJECT, owner.id),
                        fromX,
                        fromY,
                        fromZ,
                        GRID);
        for (int[] at : companions) {
            RegionToml.Tile from = region.peek(at[0], at[1], fromZ);
            if (from == null) continue;
            RegionToml.Loc icon = null;
            for (RegionToml.Loc loc : from.objects) {
                if (loc.id == at[2]) {
                    icon = loc;
                    break;
                }
            }
            if (icon == null) continue;
            int nx = Math.max(0, Math.min(GRID - 1, at[0] + (toX - fromX)));
            int ny = Math.max(0, Math.min(GRID - 1, at[1] + (toY - fromY)));
            from.objects.remove(icon);
            region.tile(nx, ny, toZ).objects.add(icon);
        }
        return companions.size();
    }

    /**
     * Moves one object. With no plane it lands on whichever plane the target tile's surface is
     * stored on - a drag (MapEditorPanel.dropMovedLoc); with one it goes exactly there - Move to...
     * (moveObjectTo).
     */
    private Map<String, Object> moveObject(String ref, int plane, int x, int y, int z) {
        if (!(resolve(ref) instanceof RegionToml.Loc loc))
            throw new Engine.Refused("That object is not there any more");
        int[] from = placeOf(ref);
        if (!onGrid(x, y) || (z >= 0 && z >= PLANES))
            throw new Engine.Refused("Tile X and Y must be 0-63, plane 0-3.");
        int toZ = z >= 0 ? z : groundPlane(x, y, plane, from[2]);
        if (x == from[0] && y == from[1] && toZ == from[2]) return unchanged("It is already there");
        snapshot();
        moveBlockedWith(loc, from[0], from[1], from[2], x, y, toZ);
        int icons = moveIconsWith(loc, from[0], from[1], from[2], x, y, toZ);
        RegionToml.Tile was = region.peek(from[0], from[1], from[2]);
        if (was != null) was.objects.remove(loc);
        region.tile(x, y, toZ).objects.add(loc);
        edited(false, true, false);
        return answer(
                objectName(loc.id)
                        + " moved to "
                        + x
                        + ", "
                        + y
                        + (icons == 0
                                ? ""
                                : icons == 1
                                        ? "  ·  its minimap icon came too"
                                        : "  ·  " + icons + " minimap icons came too"),
                List.of(refOf(loc, x, y, toZ)));
    }

    /**
     * Moves a spawn: a drag gives local tiles, Relocate... world coordinates and a plane
     * (MapEditorPanel.relocateNpc).
     */
    private Map<String, Object> moveNpc(String ref, int x, int y, int z, boolean world) {
        if (!(resolve(ref) instanceof NpcSpawns.Spawn sp))
            throw new Engine.Refused("That npc is not there any more");
        int wx = world ? x : baseX + x, wy = world ? y : baseY + y;
        if (!world && !onGrid(x, y)) throw new Engine.Refused("That is off the region");
        if (wx == sp.x && wy == sp.y && (z < 0 || z == sp.z))
            return unchanged("It is already there");
        snapshot();
        NpcSpawns.Spawn at = sp;
        if (z >= 0 && z != at.z) at = spawns.setField(at, "z", String.valueOf(z), false);
        if (at != null) spawns.moveTo(at, wx, wy);
        edited(false, false, true);
        String now = refOf(at);
        return answer(
                npcLabel(sp) + " moved to " + wx + ", " + wy,
                now == null ? List.of() : List.of(now));
    }

    /** A ground item, on the plane it was on (MapEditorPanel.dropMovedItem). */
    private Map<String, Object> moveItem(String ref, int x, int y) {
        if (!(resolve(ref) instanceof ItemSpawns.Spawn sp))
            throw new Engine.Refused("That item is not there any more");
        if (!onGrid(x, y)) throw new Engine.Refused("That is off the region");
        if (sp.x - baseX == x && sp.y - baseY == y) return unchanged("It is already there");
        snapshot();
        ItemSpawns.Spawn moved = itemSpawns.moveTo(sp, baseX + x, baseY + y);
        edited(false, true, false);
        String now = refOf(moved);
        return answer(
                itemLabel(sp.id) + " moved to " + x + ", " + y,
                now == null ? List.of() : List.of(now));
    }

    /**
     * Everything selected, by the tiles the pointer travelled - over a seam into the region next
     * door too. All or nothing: half a building moved is worse than none
     * (MapEditorPanel.dropMovedGroup).
     */
    private Map<String, Object> moveGroup(List<String> refs, int plane, int dx, int dy) {
        if (dx == 0 && dy == 0) return unchanged("Nothing moved");
        record Move(Area from, Object at, int[] place, Spot to) {}
        List<Move> moves = new ArrayList<>();
        for (String r : refs) {
            Routed rt = route(r);
            if (rt == null || rt.ref().startsWith("t:")) continue;
            activate(rt.area());
            Object at = resolve(rt.ref());
            int[] place = placeOf(rt.ref());
            if (at == null || place == null) continue;
            Spot to =
                    spot(rt.area().dx * GRID + place[0] + dx, rt.area().dy * GRID + place[1] + dy);
            // An npc keeps its world tile wherever that is; everything else lands on a region on
            // screen.
            if (to == null && !(at instanceof NpcSpawns.Spawn)) {
                throw new Engine.Refused(
                        "That would take part of the selection off the regions on screen");
            }
            if (to != null
                    && to.area().baseX < 0
                    && (at instanceof NpcSpawns.Spawn || at instanceof ItemSpawns.Spawn)) {
                throw new Engine.Refused(
                        "Npcs and ground items stay in regions with a place in the world - not on a"
                                + " library map");
            }
            moves.add(new Move(rt.area(), at, place, to));
        }
        if (moves.isEmpty()) return unchanged("Nothing selected that moves");
        java.util.Set<Area> objectsIn = new java.util.LinkedHashSet<>(),
                npcsIn = new java.util.LinkedHashSet<>();
        int moved = 0;
        // Every object out first, then every one in: one in the way of another is not.
        for (Move m : moves) {
            if (!(m.at() instanceof RegionToml.Loc loc)) continue;
            activate(m.from());
            snapshot();
            RegionToml.Tile was = region.peek(m.place()[0], m.place()[1], m.place()[2]);
            if (was != null) was.objects.remove(loc);
            objectsIn.add(m.from());
        }
        for (Move m : moves) {
            if (!(m.at() instanceof RegionToml.Loc loc)) continue;
            activate(m.to().area());
            snapshot();
            int z = groundPlane(m.to().x(), m.to().y(), plane, m.place()[2]);
            region.tile(m.to().x(), m.to().y(), z).objects.add(loc);
            objectsIn.add(m.to().area());
            moved++;
        }
        for (Move m : moves) {
            activate(m.from());
            if (m.at() instanceof NpcSpawns.Spawn sp) {
                snapshot();
                if (spawns.moveTo(sp, sp.x + dx, sp.y + dy)) {
                    npcsIn.add(m.from());
                    if (m.to() != null) npcsIn.add(m.to().area());
                    moved++;
                }
            } else if (m.at() instanceof ItemSpawns.Spawn sp) {
                snapshot();
                if (itemSpawns.moveTo(sp, sp.x + dx, sp.y + dy) != null) {
                    objectsIn.add(m.from());
                    objectsIn.add(m.to().area());
                    moved++;
                }
            }
        }
        java.util.Set<Area> touched = new java.util.LinkedHashSet<>(objectsIn);
        touched.addAll(npcsIn);
        for (Area a : touched) {
            activate(a);
            render.setItems(itemSpawns);
            edited(false, objectsIn.contains(a), npcsIn.contains(a));
        }
        Move last = moves.get(moves.size() - 1);
        if (last.to() == null) {
            activate(focus);
            return answer("Moved " + plural(moved, "thing") + " by " + dx + ", " + dy, List.of());
        }
        activate(last.to().area());
        return answer(
                "Moved " + plural(moved, "thing") + " by " + dx + ", " + dy,
                List.of("t:" + last.to().x() + ":" + last.to().y() + ":" + plane));
    }

    /**
     * A minimap icon dragged in a flat view. Refused onto a tile that already holds a ground
     * decoration: two is a map the client cannot load.
     */
    private Map<String, Object> moveIcon(String ref, int x, int y) {
        if (!(resolve(ref) instanceof RegionToml.Loc icon))
            throw new Engine.Refused("That icon is not there any more");
        int[] from = placeOf(ref);
        if (!onGrid(x, y)) throw new Engine.Refused("That is off the region");
        if (x == from[0] && y == from[1]) return unchanged("Put back where it came from");
        RegionToml.Loc inTheWay = groundDecorationAt(x, y, from[2], icon);
        if (inTheWay != null) {
            throw new Engine.Refused(
                    where(x, y)
                            + " already has "
                            + objectName(inTheWay.id)
                            + " - a tile can only hold one ground decoration");
        }
        snapshot();
        region.peek(from[0], from[1], from[2]).objects.remove(icon);
        region.tile(x, y, from[2]).objects.add(icon);
        edited(false, true, false);
        return answer(
                objectName(icon.id) + " moved to " + where(x, y),
                List.of("t:" + x + ":" + y + ":" + from[2]));
    }

    private Map<String, Object> addIconAt(int id, int x, int y, int plane, boolean frame) {
        Spot at = target(x, y, frame, focus);
        if (at == null) throw new Engine.Refused("Select a tile first - the icon goes on it");
        activate(at.area());
        return addIcon(id, at.x(), at.y(), plane);
    }

    /**
     * A minimap icon put down: its marker object, as a ground decoration, which is how the game's
     * own markers stand (2752, the prayer symbol by the altar). Refused on a tile that has a ground
     * decoration already: two is a map the client cannot load.
     */
    private Map<String, Object> addIcon(int id, int x, int y, int plane) {
        if (!onGrid(x, y)) throw new Engine.Refused("Select a tile first - the icon goes on it");
        if (objectDefs.get(id).mapIcon < 0)
            throw new Engine.Refused(objectName(id) + " puts no icon on the map");
        RegionToml.Loc inTheWay = groundDecorationAt(x, y, plane, null);
        if (inTheWay != null) {
            throw new Engine.Refused(
                    where(x, y)
                            + " already has "
                            + objectName(inTheWay.id)
                            + " - a tile can only hold one ground decoration");
        }
        snapshot();
        RegionToml.Loc loc =
                new RegionToml.Loc(id, MapFormat.attributes(MapFormat.GROUND_DECORATION, 0));
        region.tile(x, y, plane).objects.add(loc);
        edited(false, true, false);
        return answer(
                "Added icon " + iconName(id) + " on " + where(x, y),
                List.of(refOf(loc, x, y, plane)));
    }

    /**
     * A copy of a minimap icon on the nearest tile that can take it, selected: it is the one about
     * to be dragged where it goes, as Duplicate NPC does.
     */
    private Map<String, Object> duplicateIcon(String ref) {
        if (!(resolve(ref) instanceof RegionToml.Loc icon) || objectDefs.get(icon.id).mapIcon < 0)
            throw new Engine.Refused("Select a minimap icon first");
        int[] from = placeOf(ref);
        boolean decoration =
                com.ucm.toml.TileSlots.slotOf(icon.type())
                        == com.ucm.toml.TileSlots.Slot.GROUND_DECORATION;
        int[] to = null;
        for (int r = 1; r < GRID && to == null; r++) {
            for (int dx = -r; dx <= r && to == null; dx++) {
                for (int dy = -r; dy <= r && to == null; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != r) continue;
                    int x = from[0] + dx, y = from[1] + dy;
                    if (onGrid(x, y)
                            && (!decoration || groundDecorationAt(x, y, from[2], null) == null))
                        to = new int[] {x, y};
                }
            }
        }
        if (to == null)
            throw new Engine.Refused("No tile in this region can take another ground decoration");
        snapshot();
        RegionToml.Loc copy = new RegionToml.Loc(icon.id, icon.attributes);
        region.tile(to[0], to[1], from[2]).objects.add(copy);
        edited(false, true, false);
        return answer(
                "Duplicated icon "
                        + iconName(icon.id)
                        + " onto "
                        + where(to[0], to[1])
                        + "  ·  drag it where it goes",
                List.of(refOf(copy, to[0], to[1], from[2])));
    }

    private RegionToml.Loc groundDecorationAt(int x, int y, int z, RegionToml.Loc moving) {
        RegionToml.Tile tile = region.peek(x, y, z);
        if (tile == null) return null;
        for (RegionToml.Loc loc : tile.objects) {
            if (loc != moving
                    && com.ucm.toml.TileSlots.slotOf(loc.type())
                            == com.ucm.toml.TileSlots.Slot.GROUND_DECORATION) return loc;
        }
        return null;
    }

    private String where(int x, int y) {
        return baseX >= 0 ? (baseX + x) + ", " + (baseY + y) : "tile " + x + ", " + y;
    }

    // --- turning, removing, adding ------------------------------------------------------

    /** A quarter turn for every selected object, or one object to a rotation (rotateSelection). */
    private Map<String, Object> rotate(List<String> refs, int rotation) {
        List<RegionToml.Loc> objects = new ArrayList<>();
        for (String r : refs) if (resolve(r) instanceof RegionToml.Loc loc) objects.add(loc);
        if (objects.isEmpty()) throw new Engine.Refused("Select an object first");
        if (rotation >= 0
                && objects.stream().allMatch(l -> l.rotation() == MapFormat.rotation(rotation)))
            return unchanged("No change");
        snapshot();
        for (RegionToml.Loc loc : objects) {
            int next = MapFormat.rotation(rotation >= 0 ? rotation : loc.rotation() + 1);
            loc.attributes = MapFormat.attributes(loc.type(), next);
        }
        edited(false, true, false);
        return answer(
                objects.size() == 1
                        ? objectName(objects.get(0).id)
                                + " now at rotation "
                                + objects.get(0).rotation()
                        : "Turned " + objects.size() + " objects a quarter turn",
                null);
    }

    /**
     * What stands on the tiles among [refs], on the plane each names: the objects filed under it,
     * and with [npcs] and [items] the npcs and ground items on it - as refs. A Select area
     * selection is tiles, and removing it meant removing what is on them.
     */
    private List<String> thingsOn(List<String> refs, boolean npcs, boolean items) {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String ref : refs) {
            if (!ref.startsWith("t:")) continue;
            String[] f = ref.split(":");
            int x = Integer.parseInt(f[REF_X]),
                    y = Integer.parseInt(f[REF_Y]),
                    z = Integer.parseInt(f[REF_PLANE]);
            if (!seen.add(x + ":" + y + ":" + z)) continue;
            RegionToml.Tile tile = region.peek(x, y, z);
            if (tile != null)
                for (int i = 0; i < tile.objects.size(); i++)
                    out.add("o:" + x + ":" + y + ":" + z + ":" + i);
            if (npcs && spawns != null && baseX >= 0) {
                for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, z)) {
                    if (sp.x - baseX == x && sp.y - baseY == y && refOf(sp) != null)
                        out.add(refOf(sp));
                }
            }
            if (items && itemSpawns != null && baseX >= 0) {
                for (ItemSpawns.Spawn sp : itemSpawns.inRegion(baseX, baseY, z)) {
                    if (sp.x - baseX == x && sp.y - baseY == y && refOf(sp) != null)
                        out.add(refOf(sp));
                }
            }
        }
        return out;
    }

    /**
     * How many objects, npcs and ground items stand on the tiles among [refs], wherever on screen
     * they are.
     */
    synchronized Map<String, Object> onTiles(List<Object> refs) {
        needRegion();
        List<String> given = new ArrayList<>();
        if (refs != null) for (Object r : refs) if (r != null) given.add(String.valueOf(r));
        int objects = 0, npcs = 0, items = 0;
        for (Map.Entry<Area, List<String>> g : byArea(given).entrySet()) {
            activate(g.getKey());
            for (String r : thingsOn(g.getValue(), true, true)) {
                switch (r.charAt(0)) {
                    case 'o' -> objects++;
                    case 'n' -> npcs++;
                    case 'i' -> items++;
                    default -> {}
                }
            }
        }
        activate(focus);
        return Map.of("objects", objects, "npcs", npcs, "items", items);
    }

    /**
     * Everything standing on the tiles among [refs] - or only objects, without [all] - removed, as
     * one edit.
     */
    private Map<String, Object> clearTiles(List<String> refs, int plane, boolean all) {
        List<String> things = thingsOn(refs, all, all);
        if (things.isEmpty())
            return unchanged(
                    "Nothing stands on " + (refs.size() == 1 ? "that tile" : "those tiles"));
        return remove(things, plane);
    }

    /**
     * Everything selected that stands on a tile - objects, npcs, ground items - not only the
     * primary (MapEditorPanel.removeSelection).
     */
    private Map<String, Object> remove(List<String> refs, int plane) {
        List<Object> things = new ArrayList<>();
        List<int[]> places = new ArrayList<>();
        for (String r : refs) {
            Object at = resolve(r);
            if (at == null || r.startsWith("t:")) continue;
            things.add(at);
            places.add(placeOf(r));
        }
        if (things.isEmpty()) throw new Engine.Refused("Nothing selected to remove");
        snapshot();
        int objects = 0, npcs = 0, items = 0;
        List<NpcSpawns.Spawn> goneNpcs = new ArrayList<>();
        for (int i = 0; i < things.size(); i++) {
            Object at = things.get(i);
            int[] place = places.get(i);
            if (at instanceof RegionToml.Loc loc) {
                RegionToml.Tile tile = region.peek(place[0], place[1], place[2]);
                if (tile != null) tile.objects.remove(loc);
                objects++;
            } else if (at instanceof ItemSpawns.Spawn sp) {
                itemSpawns.remove(sp);
                items++;
            } else if (at instanceof NpcSpawns.Spawn sp) {
                goneNpcs.add(sp);
            }
        }
        // Together: each removal reads the file again under the others.
        if (!goneNpcs.isEmpty()) npcs = spawns.removeAll(goneNpcs);
        edited(false, objects + items > 0, npcs > 0);
        List<String> parts = new ArrayList<>();
        if (objects > 0) parts.add(plural(objects, "object"));
        if (npcs > 0) parts.add(plural(npcs, "npc"));
        if (items > 0) parts.add(plural(items, "ground item"));
        int[] last = places.get(places.size() - 1);
        return answer(
                "Removed " + String.join(", ", parts),
                npcs > 0 ? List.of() : List.of("t:" + last[0] + ":" + last[1] + ":" + last[2]));
    }

    /**
     * Puts a new npc, object or ground item on a tile of the plane shown (MapEditorPanel.addNpcAt,
     * addObjectAt, addItemAt). An object goes down as type 10 at rotation 0 - both on the tile card
     * once it is down.
     */
    private Map<String, Object> add(String kind, int id, int x, int y, int plane) {
        if (!onGrid(x, y))
            throw new Engine.Refused("Select a tile first - the browser puts things on it");
        switch (kind) {
            case "object" -> {
                snapshot();
                RegionToml.Loc loc =
                        new RegionToml.Loc(id, MapFormat.attributes(MapFormat.SCENERY, 0));
                region.tile(x, y, plane).objects.add(loc);
                edited(false, true, false);
                return answer(
                        "Placed "
                                + objectName(id)
                                + " on "
                                + x
                                + ", "
                                + y
                                + "  ·  rotate it from the tile card",
                        List.of(refOf(loc, x, y, plane)));
            }
            case "npc" -> {
                Path file = newSpawnFile();
                if (spawns == null || file == null || baseX < 0)
                    throw new Engine.Refused("No spawn folder to write to");
                Defs.Def def = npcDefs == null ? null : npcDefs.get(id);
                snapshot();
                NpcSpawns.Spawn sp =
                        spawns.add(
                                file,
                                id,
                                def != null && def.named() ? def.name : "",
                                baseX + x,
                                baseY + y,
                                plane);
                if (sp == null) {
                    dropStep();
                    throw new Engine.Refused("Could not add that npc");
                }
                edited(false, false, true);
                return answer(
                        "Placed " + npcLabel(sp) + " on " + x + ", " + y + "  ·  " + sp.fileName(),
                        List.of(refOf(sp)));
            }
            case "item" -> {
                Path dir = paths.itemSpawnDir();
                if (itemSpawns == null || dir == null || baseX < 0)
                    throw new Engine.Refused("No data/items/spawns folder to write to");
                snapshot();
                Path into = itemSpawns.fileFor(dir, baseX, baseY);
                ItemSpawns.Spawn sp = itemSpawns.add(into, id, baseX + x, baseY + y, plane);
                if (sp == null) {
                    dropStep();
                    throw new Engine.Refused("Could not add that item");
                }
                edited(false, true, false);
                return answer(
                        "Placed "
                                + itemLabel(id)
                                + " on "
                                + x
                                + ", "
                                + y
                                + "  ·  "
                                + into.getFileName(),
                        List.of(refOf(sp)));
            }
            default -> throw new Engine.Refused("Place an npc, an object or an item, not " + kind);
        }
    }

    /**
     * Where a new npc is written: a packed cache's server's data/npcs/spawns.json, or a
     * region-named file in a TOML cache's spawn folder. Null when there is neither.
     */
    private Path newSpawnFile() {
        if (serverSpawns != null) return serverSpawns.addedFile();
        Path dir = paths.npcSpawnDir();
        return dir == null ? null : dir.resolve((baseX / GRID) + "_" + (baseY / GRID) + ".json");
    }

    /** A copy of a spawn, one tile away, selected: it is the one about to be moved. */
    private Map<String, Object> duplicateNpc(String ref) {
        if (!(resolve(ref) instanceof NpcSpawns.Spawn sp))
            throw new Engine.Refused("Select an npc first");
        snapshot();
        NpcSpawns.Spawn copy = spawns.duplicate(sp);
        if (copy == null) {
            dropStep();
            throw new Engine.Refused("Could not duplicate that spawn");
        }
        edited(false, false, true);
        return answer("Duplicated " + npcLabel(sp), List.of(refOf(copy)));
    }

    /** A spawn's own settings - direction, walk range, world - as its file writes them. */
    synchronized Map<String, Object> spawnFields(String ref) {
        needRegion();
        ref = routeIn(ref);
        if (!(resolve(ref) instanceof NpcSpawns.Spawn sp))
            throw new Engine.Refused("Select an npc first");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", npcLabel(sp));
        out.put("id", sp.id);
        out.put("x", sp.x);
        out.put("y", sp.y);
        out.put("z", sp.z);
        out.put("direction", orBlank(spawns.field(sp, "direction")));
        out.put("walkRange", orBlank(spawns.field(sp, "walkRange")));
        out.put("world", orBlank(spawns.field(sp, "world")));
        out.put("file", sp.fileName());
        return out;
    }

    private Map<String, Object> npcFields(String ref, Map<String, Object> fields) {
        if (!(resolve(ref) instanceof NpcSpawns.Spawn sp))
            throw new Engine.Refused("Select an npc first");
        if (fields == null) throw new Engine.Refused("Which fields?");
        // A field not given keeps what it has, so the panel can change one at a time.
        String direction =
                fields.containsKey("direction")
                        ? String.valueOf(fields.get("direction"))
                        : orBlank(spawns.field(sp, "direction"));
        String walk =
                fields.containsKey("walkRange")
                        ? String.valueOf(fields.get("walkRange"))
                        : orBlank(spawns.field(sp, "walkRange"));
        String world =
                fields.containsKey("world")
                        ? String.valueOf(fields.get("world"))
                        : orBlank(spawns.field(sp, "world"));
        if (direction.equals(orBlank(spawns.field(sp, "direction")))
                && walk.equals(orBlank(spawns.field(sp, "walkRange")))
                && world.equals(orBlank(spawns.field(sp, "world")))) {
            return unchanged("No change");
        }
        snapshot();
        // Only what differs: each setField reparses the spawn's file, and a packed cache's server
        // keeps
        // 25,000 npcs in one text, about a tenth of a second a time.
        NpcSpawns.Spawn at = sp;
        if (!direction.equals(orBlank(spawns.field(sp, "direction"))))
            at = spawns.setField(at, "direction", direction, true);
        if (at != null && !walk.equals(orBlank(spawns.field(at, "walkRange"))))
            at = spawns.setField(at, "walkRange", walk, false);
        if (at != null && !world.equals(orBlank(spawns.field(at, "world"))))
            at = spawns.setField(at, "world", world, true);
        edited(false, false, true);
        String now = refOf(at);
        return answer(
                "Placement settings for " + npcLabel(sp) + " changed",
                now == null ? List.of() : List.of(now));
    }

    private static String orBlank(String s) {
        return s == null ? "" : s;
    }

    // --- the clipboard ------------------------------------------------------------------

    /**
     * One thing on the clipboard, at an offset from the anchor (the primary). Copies, not
     * references: Cut deletes what it took (MapEditorPanel.Clipped). An npc keeps its whole spawn
     * entry, so the copy faces the same way, walks as far and spawns on the same world.
     */
    private record Clipped(
            char kind,
            int dx,
            int dy,
            int dz,
            int id,
            int attributes,
            RegionToml.Tile floor,
            String name,
            String entry) {}

    /** What Copy or Cut last took; it outlives the selection, and the region. */
    private List<Clipped> clip;

    /**
     * Takes the selection exactly as selected: a tile brings its floor and nothing standing on it,
     * an object only itself (MapEditorPanel.copySelection).
     */
    synchronized Map<String, Object> copy(int plane, List<Object> refList) {
        needRegion();
        List<String> refs = new ArrayList<>();
        if (refList != null) for (Object r : refList) refs.add(String.valueOf(r));
        List<Clipped> taken = take(refs);
        if (taken.isEmpty()) throw new Engine.Refused("Nothing selected to copy");
        clip = taken;
        return Map.of("said", describe(taken) + " copied", "document", document());
    }

    /**
     * The selection as clipboard entries, each at its offset from the primary in the 3D view's
     * frame.
     */
    private List<Clipped> take(List<String> refs) {
        List<Clipped> taken = new ArrayList<>();
        int[] primaryAt = null;
        for (int i = refs.size() - 1; i >= 0 && primaryAt == null; i--)
            primaryAt = framePlace(refs.get(i));
        if (primaryAt == null) return taken;
        for (String r : refs) {
            int[] f = framePlace(r);
            if (f == null) continue;
            Routed rt = route(r);
            activate(rt.area());
            Object at = resolve(rt.ref());
            int[] p = placeOf(rt.ref());
            if (at == null || p == null) continue;
            int dx = f[0] - primaryAt[0], dy = f[1] - primaryAt[1], dz = f[2] - primaryAt[2];
            if (at instanceof RegionToml.Loc loc)
                taken.add(new Clipped('o', dx, dy, dz, loc.id, loc.attributes, null, null, null));
            else if (at instanceof NpcSpawns.Spawn sp)
                taken.add(new Clipped('n', dx, dy, dz, sp.id, 0, null, sp.name, spawns.entry(sp)));
            else if (at instanceof ItemSpawns.Spawn sp)
                taken.add(new Clipped('i', dx, dy, dz, sp.id, 0, null, null, null));
            else
                taken.add(
                        new Clipped('t', dx, dy, dz, -1, 0, floorOf(p[0], p[1], p[2]), null, null));
        }
        return taken;
    }

    /**
     * Where a page's reference is in the 3D view's frame - x, y and plane - or null when it is
     * gone.
     */
    private int[] framePlace(String ref) {
        Routed rt = route(ref);
        if (rt == null) return null;
        activate(rt.area());
        int[] p = placeOf(rt.ref());
        return p == null
                ? null
                : new int[] {rt.area().dx * GRID + p[0], rt.area().dy * GRID + p[1], p[2]};
    }

    private RegionToml.Tile floorOf(int x, int y, int z) {
        return floorOf(region, x, y, z);
    }

    private static RegionToml.Tile floorOf(RegionToml src, int x, int y, int z) {
        RegionToml.Tile out = new RegionToml.Tile();
        RegionToml.Tile from = src.peek(x, y, z);
        if (from != null) {
            out.height = from.height;
            out.attr = from.attr;
            out.attrUnderlay = from.attrUnderlay;
            out.attrOverlay = from.attrOverlay;
            out.overlay = from.overlay;
        }
        return out;
    }

    /**
     * Copy, then delete what was copied - a floor only, the height and what stands on it staying.
     */
    private Map<String, Object> cut(List<String> refs, int plane) {
        List<Clipped> taken = take(refs);
        if (taken.isEmpty()) throw new Engine.Refused("Nothing selected to cut");
        clip = taken;
        Map<String, Object> out = perArea(refs, this::cutHere);
        out.put("said", describe(taken) + " cut");
        return out;
    }

    /** Deletes what Cut took from one region. */
    private Map<String, Object> cutHere(List<String> refs) {
        List<Object> things = new ArrayList<>();
        List<int[]> places = new ArrayList<>();
        for (String r : refs) {
            Object at = resolve(r);
            if (at != null) {
                things.add(at);
                places.add(placeOf(r));
            }
        }
        if (things.isEmpty()) return unchanged("");
        snapshot();
        boolean ground = false, objects = false;
        List<NpcSpawns.Spawn> goneNpcs = new ArrayList<>();
        for (int i = 0; i < things.size(); i++) {
            Object at = things.get(i);
            int[] p = places.get(i);
            if (at instanceof RegionToml.Loc loc) {
                RegionToml.Tile t = region.peek(p[0], p[1], p[2]);
                if (t != null) t.objects.remove(loc);
                objects = true;
            } else if (at instanceof NpcSpawns.Spawn sp) {
                goneNpcs.add(sp);
            } else if (at instanceof ItemSpawns.Spawn sp) {
                itemSpawns.remove(sp);
                objects = true;
            } else {
                RegionToml.Tile t = region.peek(p[0], p[1], p[2]);
                if (t != null) {
                    t.attr = null;
                    t.attrUnderlay = null;
                    t.attrOverlay = null;
                    t.overlay = null;
                }
                ground = true;
            }
        }
        if (!goneNpcs.isEmpty()) spawns.removeAll(goneNpcs);
        edited(ground, objects, !goneNpcs.isEmpty());
        return answer("", List.of());
    }

    /**
     * The clipboard, put down at the primary - spilling over a seam into the region next door when
     * it is on screen. The destination plane comes from the destination: something off a bridged
     * column pasted onto plain ground has to land where that ground is drawn from
     * (MapEditorPanel.pasteClip).
     */
    private Map<String, Object> paste(List<String> refs, int plane) {
        if (clip == null || clip.isEmpty()) throw new Engine.Refused("Nothing on the clipboard");
        int[] at = refs.isEmpty() ? null : framePlace(refs.get(refs.size() - 1));
        if (at == null) throw new Engine.Refused("Click where it should go first");
        List<Clipped> landed = new ArrayList<>();
        Map<Area, boolean[]> touched = new LinkedHashMap<>();
        String last = null;
        Area lastIn = null;
        for (Clipped c : clip) {
            Spot s = spot(at[0] + c.dx, at[1] + c.dy);
            if (s == null) continue;
            activate(s.area());
            int x = s.x(), y = s.y();
            boolean[] did = touched.computeIfAbsent(s.area(), k -> new boolean[TOUCHED_KINDS]);
            switch (c.kind) {
                case 'o' -> {
                    snapshot();
                    int z = groundPlane(x, y, plane, plane + c.dz);
                    RegionToml.Loc loc = new RegionToml.Loc(c.id, c.attributes);
                    region.tile(x, y, z).objects.add(loc);
                    did[TOUCHED_OBJECTS] = true;
                    last = refOf(loc, x, y, z);
                }
                case 'n' -> {
                    Path file = newSpawnFile();
                    if (spawns == null || file == null || baseX < 0) continue;
                    snapshot();
                    NpcSpawns.Spawn sp =
                            c.entry != null
                                    ? spawns.addCopy(
                                            file, c.entry, c.id, baseX + x, baseY + y, plane)
                                    : spawns.add(
                                            file,
                                            c.id,
                                            c.name == null ? "" : c.name,
                                            baseX + x,
                                            baseY + y,
                                            plane);
                    if (sp == null) continue;
                    did[TOUCHED_SPAWNS] = true;
                    last = refOf(sp);
                }
                case 'i' -> {
                    Path dir = paths.itemSpawnDir();
                    if (itemSpawns == null || dir == null || baseX < 0) continue;
                    snapshot();
                    ItemSpawns.Spawn sp =
                            itemSpawns.add(
                                    itemSpawns.fileFor(dir, baseX, baseY),
                                    c.id,
                                    baseX + x,
                                    baseY + y,
                                    plane);
                    if (sp == null) continue;
                    did[TOUCHED_OBJECTS] = true;
                    last = refOf(sp);
                }
                default -> {
                    snapshot();
                    int z = Math.max(0, Math.min(PLANES - 1, plane + c.dz));
                    RegionToml.pasteFloor(region.tile(x, y, z), c.floor);
                    did[TOUCHED_TERRAIN] = true;
                    last = "t:" + x + ":" + y + ":" + z;
                }
            }
            landed.add(c);
            lastIn = s.area();
        }
        if (landed.isEmpty()) {
            dropStep();
            activate(focus);
            throw new Engine.Refused("None of that would land inside the regions on screen");
        }
        for (Map.Entry<Area, boolean[]> e : touched.entrySet()) {
            boolean[] did = e.getValue();
            if (!did[TOUCHED_TERRAIN] && !did[TOUCHED_OBJECTS] && !did[TOUCHED_SPAWNS]) continue;
            activate(e.getKey());
            if (did[TOUCHED_OBJECTS]) render.setItems(itemSpawns);
            edited(did[TOUCHED_TERRAIN], did[TOUCHED_OBJECTS], did[TOUCHED_SPAWNS]);
        }
        activate(lastIn);
        return answer(describe(landed) + " pasted", last == null ? List.of() : List.of(last));
    }

    /** More rectangles than this and the paste preview gets the clipboard's outer edge instead. */
    private static final int CLIP_SHAPE_MAX = 2048;

    /**
     * Where the clipboard would land, for the page's paste preview: [dx, dy, width, length] per
     * tile it covers, from the anchor - an object as big as it stands, turned as it was copied.
     * Once, however many things share a tile, since the document carries it with every edit; a
     * whole region copied is its bounding box, as one rectangle.
     */
    private List<List<Integer>> clipShape(List<Clipped> items) {
        Map<String, List<Integer>> seen = new LinkedHashMap<>();
        int x0 = Integer.MAX_VALUE,
                y0 = Integer.MAX_VALUE,
                x1 = Integer.MIN_VALUE,
                y1 = Integer.MIN_VALUE;
        for (Clipped c : items) {
            int w = 1, h = 1;
            if (c.kind == 'o' && objectModelDefs != null) {
                Defs.Def def = objectModelDefs.get(c.id);
                int rot = new RegionToml.Loc(c.id, c.attributes).rotation();
                if (def != null) {
                    w = Math.max(1, def.widthAt(rot));
                    h = Math.max(1, def.heightAt(rot));
                }
            }
            seen.putIfAbsent(c.dx + ":" + c.dy + ":" + w + ":" + h, List.of(c.dx, c.dy, w, h));
            x0 = Math.min(x0, c.dx);
            y0 = Math.min(y0, c.dy);
            x1 = Math.max(x1, c.dx + w);
            y1 = Math.max(y1, c.dy + h);
        }
        if (seen.size() > CLIP_SHAPE_MAX) return List.of(List.of(x0, y0, x1 - x0, y1 - y0));
        return new ArrayList<>(seen.values());
    }

    /** "2 objects and 1 tile", for the line that says what just happened. */
    private static String describe(List<Clipped> items) {
        int objects = 0, npcs = 0, tiles = 0, ground = 0;
        for (Clipped c : items) {
            switch (c.kind) {
                case 'o' -> objects++;
                case 'n' -> npcs++;
                case 'i' -> ground++;
                default -> tiles++;
            }
        }
        List<String> parts = new ArrayList<>();
        if (objects > 0) parts.add(plural(objects, "object"));
        if (npcs > 0) parts.add(plural(npcs, "npc"));
        if (ground > 0) parts.add(plural(ground, "ground item"));
        if (tiles > 0) parts.add(plural(tiles, "tile"));
        if (parts.isEmpty()) return "Nothing";
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1))
                + " and "
                + parts.get(parts.size() - 1);
    }

    // --- minimap icons ------------------------------------------------------------------

    /**
     * A sensible default for linking an icon: the nearest spawn for an npc, or something nearby
     * that is not itself an icon, named first, for an object.
     */
    synchronized Map<String, Object> iconOwner(String ref, String kind) {
        needRegion();
        ref = routeIn(ref);
        if (!(resolve(ref) instanceof RegionToml.Loc icon))
            throw new Engine.Refused("That icon is not there any more");
        int[] at = placeOf(ref);
        MapIcons.Kind k = "npc".equals(kind) ? MapIcons.Kind.NPC : MapIcons.Kind.OBJECT;
        MapIcons.Owner current = mapIcons.ownerOf(icon.id);
        int suggested =
                current != null && current.kind == k
                        ? current.id
                        : nearestOwnerCandidate(at[0], at[1], at[2], k);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("icon", icon.id);
        out.put("suggested", suggested >= 0 ? suggested : null);
        out.put(
                "current",
                current == null
                        ? null
                        : Map.of(
                                "kind",
                                current.kind == MapIcons.Kind.NPC ? "npc" : "object",
                                "id",
                                current.id,
                                "name",
                                ownerName(current)));
        return out;
    }

    private int nearestOwnerCandidate(int x, int y, int z, MapIcons.Kind kind) {
        if (kind == MapIcons.Kind.NPC) {
            if (spawns == null || baseX < 0) return -1;
            int best = -1, bestDistance = Integer.MAX_VALUE;
            for (NpcSpawns.Spawn sp : spawns.inRegion(baseX, baseY, z)) {
                int distance = Math.max(Math.abs(sp.x - baseX - x), Math.abs(sp.y - baseY - y));
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = sp.id;
                }
            }
            return best;
        }
        int fallback = -1;
        for (int dx = -MapIcons.NEAR; dx <= MapIcons.NEAR; dx++) {
            for (int dy = -MapIcons.NEAR; dy <= MapIcons.NEAR; dy++) {
                RegionToml.Tile tile = region.peek(x + dx, y + dy, z);
                if (tile == null) continue;
                for (RegionToml.Loc loc : tile.objects) {
                    if (objectDefs.get(loc.id).mapIcon >= 0) continue;
                    Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(loc.id);
                    if (def != null && def.named()) return loc.id;
                    if (fallback < 0) fallback = loc.id;
                }
            }
        }
        return fallback;
    }

    /**
     * Says which thing an icon belongs to, for every region at once - the link is a fact about the
     * two ids, kept beside the app's other derived data, not in the cache
     * (MapEditorPanel.linkMapIcon). Answers whether the two are apart, and if so what bringing the
     * icon over would replace.
     */
    synchronized Map<String, Object> link(String ref, String kind, int ownerId) {
        needRegion();
        ref = routeIn(ref);
        if (!(resolve(ref) instanceof RegionToml.Loc icon))
            throw new Engine.Refused("That icon is not there any more");
        int[] at = placeOf(ref);
        MapIcons.Owner owner =
                new MapIcons.Owner(
                        "npc".equals(kind) ? MapIcons.Kind.NPC : MapIcons.Kind.OBJECT, ownerId);
        mapIcons.link(icon.id, owner);
        mapIcons.save();
        version++;
        String name = ownerName(owner);
        int[] ownerAt = iconLocator().find(owner, at[0], at[1], at[2]);
        boolean adrift =
                ownerAt == null
                        || Math.abs(ownerAt[0] - at[0]) > MapIcons.NEAR
                        || Math.abs(ownerAt[1] - at[1]) > MapIcons.NEAR;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("adrift", adrift);
        if (!adrift) {
            out.put("said", "Icon #" + icon.id + " now moves with " + name);
        } else if (ownerAt == null) {
            out.put(
                    "said",
                    "Icon #" + icon.id + " is linked to " + name + ", which is not in this region");
        } else {
            RegionToml.Loc inTheWay = groundDecorationAt(ownerAt[0], ownerAt[1], at[2], icon);
            out.put("ownerAt", List.of(ownerAt[0], ownerAt[1]));
            out.put(
                    "question",
                    "Icon #"
                            + icon.id
                            + " is at "
                            + where(at[0], at[1])
                            + " and "
                            + name
                            + " is at "
                            + where(ownerAt[0], ownerAt[1])
                            + ".\n\nMove the icon onto "
                            + where(ownerAt[0], ownerAt[1])
                            + "?"
                            + (inTheWay == null
                                    ? ""
                                    : "\n\nThat tile already has ground decoration "
                                            + objectName(inTheWay.id)
                                            + ", and a tile can only hold one.\n"
                                            + "Moving the icon there removes it."));
            out.put("said", "Icon #" + icon.id + " linked to " + name + " but left where it is");
        }
        out.put("document", document());
        return out;
    }

    /** The icon onto its owner's own tile, swapping out a ground decoration in the way. */
    private Map<String, Object> bringIcon(String ref) {
        if (!(resolve(ref) instanceof RegionToml.Loc icon))
            throw new Engine.Refused("That icon is not there any more");
        int[] at = placeOf(ref);
        MapIcons.Owner owner = mapIcons.ownerOf(icon.id);
        int[] to = owner == null ? null : iconLocator().find(owner, at[0], at[1], at[2]);
        if (to == null) throw new Engine.Refused("What it belongs to is not in this region");
        snapshot();
        region.peek(at[0], at[1], at[2]).objects.remove(icon);
        RegionToml.Tile onto = region.tile(to[0], to[1], at[2]);
        RegionToml.Loc inTheWay = groundDecorationAt(to[0], to[1], at[2], icon);
        if (inTheWay != null) onto.objects.remove(inTheWay);
        onto.objects.add(icon);
        edited(false, true, false);
        return answer(
                "Icon #"
                        + icon.id
                        + " moved onto "
                        + ownerName(owner)
                        + " at "
                        + where(to[0], to[1])
                        + (inTheWay == null ? "" : ", replacing " + objectName(inTheWay.id)),
                List.of("t:" + to[0] + ":" + to[1] + ":" + at[2]));
    }

    synchronized Map<String, Object> unlink(String ref) {
        needRegion();
        ref = routeIn(ref);
        if (!(resolve(ref) instanceof RegionToml.Loc icon))
            throw new Engine.Refused("That icon is not there any more");
        mapIcons.unlink(icon.id);
        mapIcons.save();
        version++;
        return Map.of("said", "Icon #" + icon.id + " is no longer linked", "document", document());
    }

    // --- right-click options ------------------------------------------------------------

    /**
     * A definition's right-click options. They belong to the npc or object id, not to the
     * placement, and are written as a cache patch straight away - the region's Save writes the
     * region and its spawns (MapEditorPanel editNpcOptions, editObjectOptions).
     */
    synchronized Map<String, Object> options(String kind, int id) {
        need();
        com.ucm.toml.DefActions actions = actionsFor(kind);
        List<String> was = actions.read(id);
        List<String> slots = new ArrayList<>();
        for (int i = 0; i < com.ucm.toml.DefActions.SLOTS; i++)
            slots.add(i < was.size() ? was.get(i) : "");
        return Map.of(
                "id",
                id,
                "kind",
                kind,
                "slots",
                slots,
                "name",
                "npc".equals(kind)
                        ? (npcDefs == null ? "npc " + id : npcDefs.get(id).label())
                        : objectName(id));
    }

    synchronized Map<String, Object> setOptions(String kind, int id, List<Object> given)
            throws IOException {
        need();
        com.ucm.toml.DefActions actions = actionsFor(kind);
        List<String> now = new ArrayList<>();
        for (int i = 0; i < com.ucm.toml.DefActions.SLOTS; i++) {
            now.add(
                    given != null && i < given.size() && given.get(i) != null
                            ? String.valueOf(given.get(i))
                            : "");
        }
        List<String> was = new ArrayList<>(actions.read(id));
        while (was.size() < com.ucm.toml.DefActions.SLOTS) was.add("");
        if (now.equals(was))
            return Map.of("said", "No change", "document", region == null ? Map.of() : document());
        Path written = actions.write(id, now);
        // The parsed definitions cache one Def per id and never notice the file changing.
        Defs defs = "npc".equals(kind) ? npcDefs : objectModelDefs;
        if (defs != null) defs.reread(id);
        version++;
        return Map.of(
                "said",
                "Wrote options to " + written.getFileName(),
                "document",
                region == null ? Map.of() : document());
    }

    private com.ucm.toml.DefActions actionsFor(String kind) {
        return switch (String.valueOf(kind)) {
            case "npc" -> com.ucm.toml.DefActions.npcs(paths);
            case "object" -> com.ucm.toml.DefActions.objects(paths);
            default ->
                    throw new Engine.Refused("Options belong to an npc or an object, not " + kind);
        };
    }

    // --- saving -------------------------------------------------------------------------

    /**
     * Writes every region on screen that changed, and every spawn file. Two things are asked about
     * first, across all of them, unless already answered: a tile holding two of one thing, which
     * the client cannot load (TileSlots), and minimap icons standing away from what they mark
     * (MapIcons.strays).
     */
    synchronized Map<String, Object> save(boolean slotsOk, boolean straysOk) throws IOException {
        return save(slotsOk, straysOk, false);
    }

    /**
     * The same, and a third question: a stock region saved over a copy the patch layer already has
     * of it, which Save would replace ({@code replaceOk} answers it).
     */
    synchronized Map<String, Object> save(boolean slotsOk, boolean straysOk, boolean replaceOk)
            throws IOException {
        needRegion();
        List<Area> changed = new ArrayList<>();
        for (Area a : areas) if (dirtyOf(a)) changed.add(a);
        // Nothing marked: the region in focus, as Save always wrote.
        if (changed.isEmpty()) changed.add(focus);
        // A packed cache's view is rebuilt over: an edit saved only into it would never reach the
        // game. A region of
        // it saves into the server's customs/maps instead (CustomMaps), and into the view as well,
        // so UCM shows it
        // before the server's next start packs it. With no server around the packed cache there is
        // nowhere to go.
        // Library maps live elsewhere and save as before.
        Path customs = null;
        for (Area a : changed) {
            if (!PackedSource.inView(saveTarget(a))) continue;
            customs = PackedSource.customMaps();
            if (customs == null) throw new Engine.Refused(PackedSource.READ_ONLY);
            if (a.baseX < 0)
                throw new Engine.Refused(
                        a.name + " has no place in the world, so it cannot be saved as a region");
        }
        if (!slotsOk) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Area a : changed) {
                activate(a);
                for (com.ucm.toml.TileSlots.Clash c :
                        com.ucm.toml.TileSlots.clashes(region, GRID, PLANES)) {
                    rows.add(
                            Map.of(
                                    "x",
                                    c.x,
                                    "y",
                                    c.y,
                                    "plane",
                                    c.plane,
                                    "where",
                                    whereIn(a, c.x, c.y),
                                    "area",
                                    List.of(a.dx, a.dy),
                                    "what",
                                    c.ids.size() + " " + c.slot.label() + "s " + c.ids));
                }
            }
            if (!rows.isEmpty()) {
                activate(focus);
                return Map.of("ask", "slots", "clashes", rows);
            }
        }
        if (!straysOk) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Area a : changed) {
                activate(a);
                for (MapIcons.Stray st : mapIcons.strays(region, GRID, PLANES, iconLocator())) {
                    rows.add(
                            Map.of(
                                    "x",
                                    st.x,
                                    "y",
                                    st.y,
                                    "plane",
                                    st.plane,
                                    "where",
                                    whereIn(a, st.x, st.y),
                                    "area",
                                    List.of(a.dx, a.dy),
                                    "what",
                                    "icon #"
                                            + st.iconId
                                            + "  -  "
                                            + ownerName(st.owner)
                                            + (st.ownerMissing()
                                                    ? " is not in this region"
                                                    : " is at "
                                                            + whereIn(
                                                                    a,
                                                                    st.ownerAt[0],
                                                                    st.ownerAt[1]))));
                }
            }
            if (!rows.isEmpty()) {
                activate(focus);
                return Map.of("ask", "strays", "strays", rows);
            }
        }
        if (!replaceOk) {
            List<String> replaced = new ArrayList<>();
            for (Area a : changed) {
                Path into = saveTarget(a);
                if (!into.equals(a.file) && !PackedSource.inView(into) && Files.exists(into))
                    replaced.add(a.name);
            }
            if (!replaced.isEmpty()) {
                activate(focus);
                String which = String.join(", ", replaced), patches = Layers.patchTarget(root);
                return Map.of(
                        "ask",
                        "replace",
                        "regions",
                        replaced,
                        "message",
                        (replaced.size() == 1
                                        ? which
                                                + " was opened from the stock cache, and "
                                                + patches
                                                + " already has a copy of its own."
                                        : which
                                                + " were opened from the stock cache, and "
                                                + patches
                                                + " already has copies of them.")
                                + "\n\nStock is never written to, so saving puts these edits in "
                                + patches
                                + " - replacing "
                                + (replaced.size() == 1 ? "that copy." : "those copies."));
            }
        }
        int intoPatches = 0;
        List<String> customFiles = new ArrayList<>();
        int unchanged = 0;
        for (Area a : changed) {
            activate(a);
            Path into = saveTarget(a);
            if (PackedSource.inView(into)) {
                com.ucm.packed.CustomMaps.Result r;
                try {
                    r =
                            com.ucm.packed.CustomMaps.save(
                                    customs,
                                    PackedSource.vanilla(),
                                    a.baseX / GRID,
                                    a.baseY / GRID,
                                    region);
                } catch (com.ucm.packed.CustomMaps.Refused e) {
                    activate(focus);
                    throw new Engine.Refused(e.getMessage());
                }
                for (String f : r.written) if (!customFiles.contains(f)) customFiles.add(f);
                if (r.written.isEmpty()) unchanged++;
                // The view's own copy too, which the next refresh after the server's start rewrites
                // the same.
                String text = region.serialize();
                Files.writeString(file, text, StandardCharsets.UTF_8);
                dirty = false;
                a.savedText = text;
                continue;
            }
            if (!into.equals(a.file)) {
                Files.createDirectories(into.getParent());
                // From now on this region is the patch: read from there, and saved there.
                a.file = into;
                file = into;
                intoPatches++;
                if (a == anchor)
                    Prefs.editor(EDITOR_ID).put(LAST_REGION, into.toAbsolutePath().toString());
            }
            String text = region.serialize();
            Files.writeString(file, text, StandardCharsets.UTF_8);
            dirty = false;
            a.savedText = text;
        }
        if (intoPatches > 0) onDisk.clear();
        int files = 0;
        boolean spawnsReread = false;
        if (spawns != null && spawns.isDirty()) {
            if (serverSpawns != null) {
                // The server's own files: what changed is written into data/npcs, then everything
                // read again.
                try {
                    files += serverSpawns.save(spawns);
                } catch (IllegalStateException e) {
                    throw new Engine.Refused(e.getMessage());
                }
                serverSpawns = serverSpawns.again();
                spawns = serverSpawns.spawns();
                spawnsReread = true;
            } else {
                files += spawns.dirtyFileCount();
                spawns.save();
            }
        }
        if (itemSpawns != null && itemSpawns.isDirty()) {
            files += itemSpawns.dirtyFileCount();
            itemSpawns.save();
        }
        npcsSaved = spawns == null ? Map.of() : spawns.snapshot();
        itemsSaved = itemSpawns == null ? Map.of() : itemSpawns.snapshot();
        // The spawn files are written whole, so every region on screen starts again from them.
        for (Area a : areas) a.savedSpawns = spawnsIn(a);
        activate(focus);
        if (spawnsReread) spawnsReplaced();
        version++;
        String regions =
                changed.size() == 1
                        ? changed.get(0).file.getFileName().toString()
                        : plural(changed.size(), "region");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        if (customs != null) {
            String what =
                    changed.size() == 1 ? changed.get(0).name : plural(changed.size(), "region");
            // Npcs on their own leave the map as it was, which is not "nothing": the server's npc
            // files were written.
            String npcFiles =
                    serverSpawns != null ? PackedSource.layout().where("npcData") : "spawn files";
            out.put(
                    "said",
                    customFiles.isEmpty()
                            ? (files > 0
                                    ? "Saved the npcs into the server's "
                                            + npcFiles
                                            + " ("
                                            + plural(files, "file")
                                            + ")  ·  "
                                            + "the server places them at its next start"
                                    : what + " already matches the game: nothing to write")
                            : "Saved "
                                    + what
                                    + " into "
                                    + PackedSource.shown(customs)
                                    + "/"
                                    + String.join(", ", customFiles)
                                    + (unchanged > 0
                                            ? " ("
                                                    + plural(unchanged, "region")
                                                    + " already matched)"
                                            : "")
                                    + "  ·  the server packs it at its next start"
                                    + (files > 0
                                            ? ", and the npcs into "
                                                    + npcFiles
                                                    + " ("
                                                    + plural(files, "file")
                                                    + ")"
                                            : ""));
            out.put("customFiles", customFiles);
        } else {
            out.put(
                    "said",
                    (files > 0
                                    ? "Saved "
                                            + (changed.size() == 1 ? "the region" : regions)
                                            + " and "
                                            + plural(files, "spawn file")
                                    : "Saved " + regions)
                            + (intoPatches == 0
                                    ? ""
                                    : "  ·  into "
                                            + Layers.patchTarget(root)
                                            + " - the stock copy is untouched"));
        }
        out.put("document", document());
        return out;
    }

    /**
     * Where saving an area writes: its own file - unless that is in the stock layer, which is never
     * written to. An edited stock region goes into the cache's patch layer instead, where the
     * packer reads it over the stock copy.
     */
    private Path saveTarget(Area a) {
        if (root == null
                || a.file == null
                || !a.file.startsWith(root)
                || !Layers.isStock(layerOf(a.file))) return a.file;
        return root.resolve(Layers.patchTarget(root))
                .resolve("region")
                .resolve(a.file.getParent().getFileName().toString())
                .resolve("region.toml");
    }

    /**
     * A tile, named for a list that can span regions: world coordinates, or the map's name and its
     * tile.
     */
    private String whereIn(Area a, int x, int y) {
        return a.baseX >= 0
                ? (a.baseX + x) + ", " + (a.baseY + y)
                : a.name + " tile " + x + ", " + y;
    }

    /**
     * The open region's objects against the archive the server serves: an edit here, a packer and a
     * client download can each be right while the next is not (MapEditorPanel.verifyAgainstCache).
     */
    synchronized Map<String, Object> verify() {
        needRegion();
        if (baseX < 0) throw new Engine.Refused("Open a region with a known origin first");
        File dir = com.ucm.cache.PackedCache.near(root.toFile());
        if (dir == null) {
            throw new Engine.Refused(
                    "No packed cache found beside this toml root. The check reads"
                            + " main_file_cache.dat2 and its index files, which normally sit in the"
                            + " folder containing toml.");
        }
        try (com.ucm.cache.PackedCache cache = com.ucm.cache.PackedCache.open(dir)) {
            if (cache == null)
                throw new Engine.Refused(
                        "The packed cache in " + dir + " has no reference table (idx255)");
            com.ucm.cache.PackedCache.Report report =
                    cache.verify(baseX / GRID, baseY / GRID, region);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", report.name);
            out.put("dir", dir.getPath());
            out.put("unreadable", report.unreadable);
            out.put("matches", report.unreadable == null && report.matches());
            out.put("here", report.tomlObjects);
            out.put("packed", report.cacheObjects);
            out.put("missing", report.missing.stream().map(String::valueOf).toList());
            out.put("extra", report.extra.stream().map(String::valueOf).toList());
            out.put("groups", report.groups);
            return out;
        } catch (IOException e) {
            throw new Engine.Refused("Could not read the packed cache: " + e.getMessage());
        }
    }

    // --- names --------------------------------------------------------------------------

    private String objectName(int id) {
        Defs.Def def = objectModelDefs == null ? null : objectModelDefs.get(id);
        return def != null && def.named() ? def.name + " (#" + id + ")" : "#" + id;
    }

    private static String npcLabel(NpcSpawns.Spawn sp) {
        return sp.name == null || sp.name.isEmpty() ? "npc " + sp.id : sp.name;
    }

    private String itemLabel(int id) {
        String name = itemName(id);
        return name.isEmpty() ? "item " + id : name;
    }

    // --- helpers ------------------------------------------------------------------------

    private static boolean onGrid(int x, int y) {
        return x >= 0 && x < GRID && y >= 0 && y < GRID;
    }

    private static int planeOf(int plane) {
        if (plane < 0 || plane >= PLANES) throw new Engine.Refused("There is no plane " + plane);
        return plane;
    }

    /**
     * Files the page fetches as bytes, for what is too large for a JSON line.
     *
     * <p>The shell names the folder ({@code -Ducm.blobs}) and hands a file over once, deleting it
     * as it does; the name is random so nothing can ask for one it was not given. Files nobody
     * fetched are swept after a minute.
     */
    static final class Blobs {
        private static final SecureRandom RANDOM = new SecureRandom();
        private static final long STALE_MILLIS = 60_000;
        private static Path dir;

        private Blobs() {}

        static synchronized Path dir() throws IOException {
            if (dir == null) {
                String named = System.getProperty("ucm.blobs");
                dir =
                        named != null && !named.isBlank()
                                ? Path.of(named)
                                : Files.createTempDirectory("ucm-blobs");
                Files.createDirectories(dir);
            }
            return dir;
        }

        /** Writes the bytes and answers the name to fetch them by. */
        static String write(ByteBuffer data) throws IOException {
            Path folder = dir();
            sweep(folder);
            byte[] raw = new byte[TOKEN_BYTES];
            RANDOM.nextBytes(raw);
            String token = HexFormat.of().formatHex(raw);
            try (FileChannel out =
                    FileChannel.open(
                            folder.resolve(token + ".bin"),
                            StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE)) {
                ByteBuffer b = data.duplicate();
                while (b.hasRemaining()) out.write(b);
            }
            return token;
        }

        private static void sweep(Path folder) {
            long now = System.currentTimeMillis();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder, "*.bin")) {
                for (Path f : stream) {
                    try {
                        if (now - Files.getLastModifiedTime(f).toMillis() > STALE_MILLIS)
                            Files.deleteIfExists(f);
                    } catch (IOException ignored) {
                        // Being read right now, most likely; next time.
                    }
                }
            } catch (IOException ignored) {
                // Nothing to sweep.
            }
        }
    }
}
