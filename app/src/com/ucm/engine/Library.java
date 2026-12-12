package com.ucm.engine;

import static com.ucm.engine.Encode.png;

import com.ucm.Settings;
import com.ucm.cache.MapFormat;
import com.ucm.render.MapRender;
import com.ucm.toml.CachePaths;
import com.ucm.toml.DatMaps;
import com.ucm.toml.FloorColours;
import com.ucm.toml.Layers;
import com.ucm.toml.MapLibrary;
import com.ucm.toml.PackMaps;
import com.ucm.toml.RegionToml;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The World Editor's map library, from the engine's side: maps imported from elsewhere, kept beside
 * the cache until they are placed over a region ({@link MapLibrary}), and the arrangement board
 * that lays a set of them out on the region grid.
 *
 * <p>The Swing dialogs did the same with the same class ({@code MapLibraryDialog}, {@code
 * MapArrangeDialog}). The board is drawn by the page; it is sent each map's picture and its edge
 * rows, and judges the seams itself as a map is carried about.
 *
 * <p>A map is named to the page by its folder's name - unique in the library, and never a path the
 * page could point anywhere else.
 */
final class Library {

    /** A region's four edges, in the order its edge strips are listed. */
    private static final int SIDES = 4;

    /** Pixels per tile in the board's pictures: sharp up to the largest zoom. */
    private static final int THUMB = 4;

    private Path root;

    private static Path cacheRoot() {
        File configured = Settings.cache();
        if (configured == null || !configured.isDirectory()) return null;
        CachePaths p = CachePaths.from(configured.toPath());
        return p.resolved() ? p.tomlRoot() : null;
    }

    /**
     * Where the library is kept: beside the cache being read, except while a packed cache is read.
     * Its view is a copy UCM rebuilds, so it keeps no library of its own while a TOML cache is set,
     * and the maps already kept beside that cache stay in reach for export.
     */
    private static Path shelfBeside(Path cacheRoot) {
        if (Settings.usePacked()) {
            File toml = Settings.tomlCache();
            if (toml != null && toml.isDirectory()) {
                CachePaths p = CachePaths.from(toml.toPath());
                if (p.resolved()) return p.tomlRoot();
            }
        }
        return cacheRoot;
    }

    private Path library() {
        root = cacheRoot();
        if (root == null)
            throw new Engine.Refused("Set the cache path first - the library lives next to it");
        return MapLibrary.root(shelfBeside(root));
    }

    /** Placing writes into the cache, which a packed cache's view never takes (PackedSource). */
    private static void needPlaceable() {
        if (Settings.usePacked()) throw new Engine.Refused(PackedSource.NO_PLACING);
    }

    /** The list as the page shows it, with whether its maps can be placed here and why not. */
    private static Map<String, Object> listing(Path library, List<Map<String, Object>> maps) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", library.toString());
        out.put("maps", maps);
        out.put("placeable", !Settings.usePacked());
        if (Settings.usePacked()) out.put("placeNote", PackedSource.NO_PLACING);
        return out;
    }

    /** One map, by its folder's name. Also how the World Editor's Replace from finds one. */
    MapLibrary.Entry entry(String key) {
        Path library = library();
        for (MapLibrary.Entry e : MapLibrary.list(library)) {
            if (e.folder.getFileName().toString().equals(key)) return e;
        }
        throw new Engine.Refused("There is no map \"" + key + "\" in the library any more");
    }

    private static String keyOf(MapLibrary.Entry e) {
        return e.folder.getFileName().toString();
    }

    private static Map<String, Object> row(MapLibrary.Entry e) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", keyOf(e));
        out.put("name", e.name);
        out.put("set", MapLibrary.setName(e.name));
        out.put("source", e.source);
        out.put("imported", e.imported);
        out.put("region", e.suggestedRegion);
        out.put("placedIn", e.placedIn);
        out.put("file", e.regionFile().toString());
        return out;
    }

    // --- the list -----------------------------------------------------------------------

    synchronized Map<String, Object> list() {
        Path library = library();
        List<Map<String, Object>> maps = new ArrayList<>();
        for (MapLibrary.Entry e : MapLibrary.list(library)) maps.add(row(e));
        return listing(library, maps);
    }

    /**
     * What an import would bring in, without bringing it: how many maps, how many say where they
     * belong, how many are only half a map, and which files were not maps at all
     * (MapLibraryDialog.importMaps).
     */
    synchronized Map<String, Object> scan(List<Object> paths) throws IOException {
        library();
        DatMaps.Result result = DatMaps.read(pathsOf(paths));
        int named = 0, alone = 0;
        for (DatMaps.Found f : result.maps) {
            named += f.hasRegion() ? 1 : 0;
            alone += f.terrain == null || f.landscape == null ? 1 : 0;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("maps", result.maps.size());
        out.put("named", named);
        out.put("alone", alone);
        out.put("skipped", result.skipped);
        return out;
    }

    /**
     * A region the World Editor has open, kept as a library map under [name]: its text as it
     * stands, unsaved edits included, knowing the region it is ([rx], [ry]).
     */
    synchronized Map<String, Object> keep(
            String name, String regionText, int rx, int ry, String source) throws IOException {
        Path library = library();
        MapLibrary.Entry kept = MapLibrary.keep(library, name, regionText, rx, ry, source);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", keyOf(kept));
        out.put("name", kept.name);
        out.put(
                "said",
                "Kept in the map library as \""
                        + kept.name
                        + "\"  ·  a copy: nothing it was read from changed");
        return out;
    }

    /** Brings the maps in. Nothing in the cache changes until one is placed. */
    synchronized Map<String, Object> importMaps(List<Object> paths) throws IOException {
        Path library = library();
        DatMaps.Result result = DatMaps.read(pathsOf(paths));
        if (result.maps.isEmpty())
            throw new Engine.Refused("None of those files is a map this can read");
        List<MapLibrary.Entry> added = MapLibrary.add(library, result.maps);
        Map<String, Object> out = new LinkedHashMap<>(list());
        out.put("added", added.stream().map(Library::keyOf).toList());
        out.put(
                "said",
                "Imported "
                        + added.size()
                        + (added.size() == 1 ? " map" : " maps")
                        + " into the library");
        return out;
    }

    /**
     * Library maps written out as one map pack ({@link PackMaps}), as RSPSi writes it and servers
     * take for custom maps. Every map must know its region (from its own files, or set by Arrange),
     * and no two the same one.
     */
    synchronized Map<String, Object> exportPack(List<Object> keys, String target)
            throws IOException {
        if (target == null || target.isBlank())
            throw new Engine.Refused("Where should the pack go?");
        if (keys == null || keys.isEmpty()) throw new Engine.Refused("Which maps?");
        List<PackMaps.Region> regions = new ArrayList<>();
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (Object key : keys) {
            MapLibrary.Entry e = entry(String.valueOf(key));
            int[] region = MapLibrary.suggestedRegion(e.regionFile());
            if (region == null) {
                throw new Engine.Refused(
                        "\""
                                + e.name
                                + "\" has no region yet. Give it one with Arrange…, then export.");
            }
            if (!taken.add(region[0] + "_" + region[1])) {
                throw new Engine.Refused(
                        "Two maps are set for region "
                                + region[0]
                                + "_"
                                + region[1]
                                + ". Move one with Arrange….");
            }
            RegionToml map =
                    RegionToml.parse(Files.readString(e.regionFile(), StandardCharsets.UTF_8));
            regions.add(new PackMaps.Region(region[0], region[1], map));
        }
        Path out = Path.of(target);
        if (!PackMaps.isPack(out)) out = out.resolveSibling(out.getFileName() + PackMaps.EXTENSION);
        Files.write(out, PackMaps.write(regions));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("file", out.toString());
        result.put(
                "said",
                "Exported "
                        + regions.size()
                        + (regions.size() == 1 ? " region" : " regions")
                        + " to "
                        + out.getFileName());
        return result;
    }

    private static List<Path> pathsOf(List<Object> paths) {
        List<Path> out = new ArrayList<>();
        if (paths != null)
            for (Object p : paths) if (p != null) out.add(Path.of(String.valueOf(p)));
        if (out.isEmpty()) throw new Engine.Refused("Which files?");
        return out;
    }

    synchronized Map<String, Object> rename(String key, String name) throws IOException {
        MapLibrary.Entry e = entry(key);
        if (name == null || name.isBlank()) throw new Engine.Refused("A name, please");
        MapLibrary.Entry renamed = MapLibrary.rename(e, name.trim());
        Map<String, Object> out = new LinkedHashMap<>(list());
        out.put("key", keyOf(renamed));
        out.put("moved", Map.of(e.folder.toString(), renamed.folder.toString()));
        return out;
    }

    /** Takes a map off the shelf; regions it was placed in keep their copy. */
    synchronized Map<String, Object> delete(String key) throws IOException {
        MapLibrary.delete(entry(key));
        return list();
    }

    // --- placing --------------------------------------------------------------------------

    /** What placing a map in a region would replace, and where it would be written. */
    synchronized Map<String, Object> placePlan(String key, int rx, int ry) {
        needPlaceable();
        entry(key);
        checkRegion(rx, ry);
        Path target = MapLibrary.patchFile(root, rx, ry);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("region", rx + "_" + ry);
        out.put("replaces", MapLibrary.wouldReplace(root, rx, ry).name());
        out.put("layer", root.relativize(target).getName(0).toString());
        out.put("target", target.toString());
        return out;
    }

    /**
     * Copies a map over a region's patch. A patch that was there is kept in the library's {@code
     * _replaced} folder first; the stock layer is never touched (MapLibrary.place).
     */
    synchronized Map<String, Object> place(String key, int rx, int ry) throws IOException {
        MapLibrary.Entry e = entry(key);
        checkRegion(rx, ry);
        Path target = MapLibrary.patchFile(root, rx, ry);
        Path backup = MapLibrary.place(root, e, rx, ry);
        Map<String, Object> out = new LinkedHashMap<>(list());
        out.put("target", target.toString());
        out.put("region", rx + "_" + ry);
        out.put(
                "backup",
                backup == null ? null : MapLibrary.root(root).relativize(backup).toString());
        out.put(
                "said",
                "Placed in "
                        + rx
                        + "_"
                        + ry
                        + (backup != null
                                ? ". The previous patch is at "
                                        + MapLibrary.root(root).relativize(backup)
                                        + "."
                                : "."));
        return out;
    }

    private static void checkRegion(int rx, int ry) {
        if (rx < 0
                || rx >= MapFormat.REGIONS_PER_AXIS
                || ry < 0
                || ry >= MapFormat.REGIONS_PER_AXIS)
            throw new Engine.Refused(
                    "Region X and Y are each 0 to " + (MapFormat.REGIONS_PER_AXIS - 1) + ".");
    }

    // --- the arrangement board -------------------------------------------------------------

    /**
     * Every map for the board: where the library says it belongs, its set, and the outermost rows
     * of its ground plane - height, underlay and overlay on each side, north, east, south, west -
     * for the page to judge the seams with (MapArrangeDialog.Edges).
     */
    synchronized Map<String, Object> board() {
        Path library = library();
        List<Map<String, Object>> maps = new ArrayList<>();
        for (MapLibrary.Entry e : MapLibrary.list(library)) {
            Map<String, Object> m = row(e);
            try {
                RegionToml region =
                        RegionToml.parse(Files.readString(e.regionFile(), StandardCharsets.UTF_8));
                m.put("edges", edges(region));
            } catch (Exception ignored) {
                // An unreadable map still moves about; it just has no seams.
            }
            maps.add(m);
        }
        return listing(library, maps);
    }

    private static Map<String, Object> edges(RegionToml region) {
        int last = RegionToml.SIZE - 1;
        List<List<Integer>> height = new ArrayList<>(),
                underlay = new ArrayList<>(),
                overlay = new ArrayList<>();
        for (int side = 0; side < SIDES; side++) {
            List<Integer> h = new ArrayList<>(), u = new ArrayList<>(), o = new ArrayList<>();
            for (int i = 0; i < RegionToml.SIZE; i++) {
                RegionToml.Tile t =
                        switch (side) {
                            case 0 -> region.peek(i, last, 0);
                            case 1 -> region.peek(last, i, 0);
                            case 2 -> region.peek(i, 0, 0);
                            default -> region.peek(0, i, 0);
                        };
                // -1 for no tile at all, which a seam says nothing about; a tile
                // without the field is null, as the Swing board compared them.
                h.add(t == null ? -1 : t.height);
                u.add(t == null ? null : t.attrUnderlay);
                o.add(t == null ? null : t.overlay);
            }
            height.add(h);
            underlay.add(u);
            overlay.add(o);
        }
        return Map.of("height", height, "underlay", underlay, "overlay", overlay);
    }

    /** Pictures of maps, north up, {@link #THUMB} pixels a tile, by key. */
    synchronized Map<String, Object> thumbs(List<Object> keys) throws IOException {
        Path library = library();
        FloorColours floors = FloorColours.near(root);
        Map<String, MapLibrary.Entry> byKey = new HashMap<>();
        for (MapLibrary.Entry e : MapLibrary.list(library)) byKey.put(keyOf(e), e);
        Map<String, Object> out = new LinkedHashMap<>();
        if (keys == null) return out;
        for (Object k : keys) {
            MapLibrary.Entry e = byKey.get(String.valueOf(k));
            if (e == null) continue;
            try {
                RegionToml region =
                        RegionToml.parse(Files.readString(e.regionFile(), StandardCharsets.UTF_8));
                out.put(
                        keyOf(e),
                        png(new MapRender(region, floors, null).toImage(0, THUMB, false)));
            } catch (Exception ignored) {
                // No picture: the cell is drawn plain.
            }
        }
        return out;
    }

    /**
     * The cache's own region for cells no library map sits in, drawn faintly behind the set so a
     * coast or a road can be followed into it. Null where the cache has none. With it, what placing
     * there would replace.
     */
    synchronized Map<String, Object> cells(List<Object> cells, boolean pictures)
            throws IOException {
        library();
        FloorColours floors = FloorColours.near(root);
        Map<String, Object> out = new LinkedHashMap<>();
        if (cells == null) return out;
        for (Object c : cells) {
            String cell = String.valueOf(c);
            if (!cell.matches("\\d{1,3}_\\d{1,3}")) continue;
            String[] p = cell.split("_");
            int rx = Integer.parseInt(p[0]), ry = Integer.parseInt(p[1]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("replaces", MapLibrary.wouldReplace(root, rx, ry).name());
            if (pictures) {
                Path file = gameRegion(rx, ry);
                String image = null;
                if (file != null) {
                    try {
                        RegionToml region =
                                RegionToml.parse(Files.readString(file, StandardCharsets.UTF_8));
                        image = png(new MapRender(region, floors, null).toImage(0, THUMB, false));
                    } catch (Exception ignored) {
                        // Plain cell.
                    }
                }
                m.put("image", image);
            }
            out.put(cell, m);
        }
        return out;
    }

    /** The file the game reads for a region: the highest layer holding it. */
    private Path gameRegion(int rx, int ry) {
        for (String layer : Layers.byPriority(root)) {
            Path file =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(rx + "_" + ry)
                            .resolve("region.toml");
            if (Files.isRegularFile(file)) return file;
        }
        return null;
    }

    /**
     * Saves where maps sit on the board: their suggested regions, a name that carries its place
     * renamed with it (MapLibrary.setSuggestedRegions).
     *
     * @param changes key to region "x_y", or null for the tray
     * @return the list, and folders renamed, old to new, by path
     */
    synchronized Map<String, Object> arrange(Map<String, Object> changes) throws IOException {
        Path library = library();
        Map<String, MapLibrary.Entry> byKey = new HashMap<>();
        for (MapLibrary.Entry e : MapLibrary.list(library)) byKey.put(keyOf(e), e);
        Map<MapLibrary.Entry, String> staged = new LinkedHashMap<>();
        Map<String, String> taken = new HashMap<>();
        if (changes != null) {
            for (Map.Entry<String, Object> c : changes.entrySet()) {
                MapLibrary.Entry e = byKey.get(c.getKey());
                if (e == null)
                    throw new Engine.Refused(
                            "There is no map \"" + c.getKey() + "\" in the library any more");
                String region = c.getValue() == null ? null : String.valueOf(c.getValue());
                if (region != null && !region.matches("\\d{1,3}_\\d{1,3}"))
                    throw new Engine.Refused("Not a region: " + region);
                if (!Objects.equals(region, e.suggestedRegion)) staged.put(e, region);
            }
        }
        // Two maps in one cell is a board that cannot be drawn: refused whole.
        for (MapLibrary.Entry e : byKey.values()) {
            String region = staged.containsKey(e) ? staged.get(e) : e.suggestedRegion;
            if (region != null && taken.put(region, keyOf(e)) != null) {
                throw new Engine.Refused("Two maps would both belong in " + region);
            }
        }
        Map<Path, Path> moved =
                staged.isEmpty() ? Map.of() : MapLibrary.setSuggestedRegions(staged);
        Map<String, Object> out = new LinkedHashMap<>(list());
        Map<String, String> renamed = new LinkedHashMap<>();
        for (Map.Entry<Path, Path> m : moved.entrySet()) {
            renamed.put(m.getKey().getFileName().toString(), m.getValue().getFileName().toString());
        }
        out.put("renamed", renamed);
        out.put("saved", staged.size());
        return out;
    }

    /**
     * What placing a whole set would do, cell by cell: new regions, stock ones, patches kept aside.
     */
    synchronized Map<String, Object> placeSetPlan(List<Object> cells) {
        needPlaceable();
        library();
        int fresh = 0, stock = 0;
        List<String> patched = new ArrayList<>();
        if (cells != null) {
            for (Object c : cells) {
                String[] p = String.valueOf(c).split("_");
                int rx = Integer.parseInt(p[0]), ry = Integer.parseInt(p[1]);
                switch (MapLibrary.wouldReplace(root, rx, ry)) {
                    case NOTHING -> fresh++;
                    case STOCK -> stock++;
                    case PATCH -> patched.add(rx + "_" + ry);
                }
            }
        }
        return Map.of("fresh", fresh, "stock", stock, "patched", patched);
    }

    /**
     * Places a set: every map into the region the board shows it in. Placing reads each map from
     * its folder, so it goes before any save of the arrangement that might rename one.
     */
    synchronized Map<String, Object> placeSet(Map<String, Object> cells) throws IOException {
        Path library = library();
        Map<String, MapLibrary.Entry> byKey = new HashMap<>();
        for (MapLibrary.Entry e : MapLibrary.list(library)) byKey.put(keyOf(e), e);
        int placed = 0;
        List<String> failed = new ArrayList<>();
        if (cells != null) {
            for (Map.Entry<String, Object> c : cells.entrySet()) {
                MapLibrary.Entry e = byKey.get(c.getKey());
                String cell = String.valueOf(c.getValue());
                if (e == null || !cell.matches("\\d{1,3}_\\d{1,3}")) {
                    failed.add(c.getKey() + ": not in the library");
                    continue;
                }
                String[] p = cell.split("_");
                try {
                    MapLibrary.place(root, e, Integer.parseInt(p[0]), Integer.parseInt(p[1]));
                    placed++;
                } catch (IOException ex) {
                    failed.add(cell + ": " + ex.getMessage());
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>(list());
        out.put("placed", placed);
        out.put("failed", failed);
        return out;
    }
}
