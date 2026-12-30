package com.ucm.test;

import com.ucm.engine.Json;
import com.ucm.model.ModelEncoder;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.render.Locs3D;
import com.ucm.render.Npcs3D;
import com.ucm.render.Terrain;
import com.ucm.toml.RegionToml;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

/**
 * The World Editor's engine side, spoken to the way the shell speaks to it, against a cache this
 * suite makes and throws away: a region patched over its stock copy, with a wall, a crate, a
 * minimap icon, a roof, a bridge, an npc and a ground item on it, and the spawn files that put the
 * last two there.
 *
 * <p>The 3D meshes are read back from the files the engine hands the page, and checked for what the
 * page's shaders rely on: the layout, the picking ids each part draws with, and that those ids come
 * back as the things that drew them. Nothing it does may write to the cache, and the suite checks
 * that too.
 */
public final class WorldEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;

    private static final short BLUE = 0x2A6B, RED = 0x6D40;
    private static final int STRIDE = 56;

    /** Region 10_10 starts at world 640, 640. */
    private static final int BASE = 640;

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }

    private static void same(String what, Object expected, Object actual) {
        boolean ok = java.util.Objects.equals(expected, actual);
        check(what + (ok ? "" : " - expected " + expected + ", got " + actual), ok);
    }

    public static void main(String[] args) throws Exception {
        // The cache alone, somewhere to point a scripted run of the shell at.
        if (args.length == 2 && "--fixture".equals(args[0])) {
            Path at = Path.of(args[1]);
            makeCache(at.resolve("data/cache/toml"), at.resolve("data"));
            // A small set in the library: two naming their regions, one waiting in the tray.
            RegionToml isle = RegionToml.parse("");
            for (int x = 0; x < 64; x++) {
                for (int y = 0; y < 64; y++) {
                    isle.tile(x, y, 0).height = 12;
                    isle.tile(x, y, 0).attrUnderlay = 82 + 1;
                }
            }
            for (String[] m :
                    new String[][] {
                        {"isle 10_12", "10_12"}, {"isle 10_13", "10_13"}, {"isle #2", null}
                    }) {
                Path folder = at.resolve("data/cache/map_library").resolve(m[0]);
                write(folder.resolve("region.toml"), isle.serialize());
                write(
                        folder.resolve("map.properties"),
                        "name="
                                + m[0]
                                + "\nsource=fixture\n"
                                + (m[1] == null ? "" : "suggestedRegion=" + m[1] + "\n"));
            }
            System.out.println("fixture at " + at.resolve("data/cache/toml"));
            return;
        }
        Path dir = Files.createTempDirectory("ucm-world");
        Path toml = dir.resolve("data/cache/toml");
        makeCache(toml, dir.resolve("data"));
        Path blobs = dir.resolve("blobs");
        String node = "ucm-world-test-" + ProcessHandle.current().pid();

        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        javaExe,
                        "-Djava.awt.headless=true",
                        "-Ducm.prefs.node=" + node,
                        "-Duser.home=" + dir.resolve("home"),
                        "-Ducm.blobs=" + blobs,
                        "-cp",
                        System.getProperty("java.class.path"),
                        "com.ucm.engine.Engine");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process engine = pb.start();
        BufferedReader from =
                new BufferedReader(
                        new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter to =
                new BufferedWriter(
                        new OutputStreamWriter(engine.getOutputStream(), StandardCharsets.UTF_8));
        try {
            from.readLine(); // ready
            run(from, to, dir, toml, blobs);
        } finally {
            to.close();
            engine.waitFor(10, TimeUnit.SECONDS);
            java.util.prefs.Preferences.userRoot().node(node).removeNode();
            try (Stream<Path> all = Files.walk(dir)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    @SuppressWarnings("unchecked")
    private static void run(BufferedReader from, BufferedWriter to, Path dir, Path toml, Path blobs)
            throws Exception {
        check(
                "with no cache set, the World Editor says so",
                Boolean.FALSE.equals(
                        result(ask(from, to, "world.state", Map.of())).get("hasCache")));
        check(
                "and listing regions is refused with a reason",
                error(ask(from, to, "world.regions", Map.of())).contains("No cache set"));

        useCache(from, to, toml);
        Map<String, String> before = fingerprint(dir.resolve("data"));
        Map<String, Object> st = result(ask(from, to, "world.state", Map.of()));
        check("a cache set in Settings is followed", Boolean.TRUE.equals(st.get("hasCache")));
        check("nothing to reopen the first time", st.get("last") == null && st.get("open") == null);
        check(
                "and nothing is open to describe",
                error(ask(from, to, "world.document", Map.of())).contains("Open a region first"));

        // --- the region list ---------------------------------------------------------------
        List<Object> regions =
                Json.list(result(ask(from, to, "world.regions", Map.of())), "regions");
        same("every region in every layer is listed", 3, regions.size());
        Map<String, Object> first = (Map<String, Object>) regions.get(0),
                second = (Map<String, Object>) regions.get(1);
        same("in region order", "10_10", first.get("name"));
        same("the patch ahead of the stock copy it overrides", "1_patches", first.get("layer"));
        check(
                "which is listed too, and marked stock",
                "10_10".equals(second.get("name")) && Boolean.TRUE.equals(second.get("stock")));
        same("a region's id is x << 8 | y", 2570L, first.get("id"));
        same(
                "its path reads from the toml root down",
                Path.of("1_patches", "region", "10_10", "region.toml").toString(),
                first.get("path"));

        // --- opening ---------------------------------------------------------------------------
        check(
                "a file that is not there is refused",
                error(
                                ask(
                                        from,
                                        to,
                                        "world.open",
                                        Map.of("file", dir.resolve("nope.toml").toString())))
                        .contains("no region file"));
        String patch = (String) first.get("file");
        Map<String, Object> doc = result(ask(from, to, "world.open", Map.of("file", patch)));
        same("opening names the region from its folder", "10_10", doc.get("name"));
        same("and places it in the world", List.of((long) BASE, (long) BASE), doc.get("base"));
        same("from the layer it was found in", "1_patches", doc.get("layer"));
        same("every object on every plane is counted", 5L, num(doc, "objects"));
        same("with the tiles holding more than one", 1L, num(doc, "stacked"));
        same("blocked tiles, per plane", List.of(1L, 0L, 0L, 0L), doc.get("blocked"));
        same("npcs standing in it, per plane", List.of(1L, 0L, 0L, 0L), doc.get("npcs"));
        Path garbage = dir.resolve("garbage/10_10/region.toml");
        Files.createDirectories(garbage.getParent());
        Files.writeString(garbage, "[0_0_0]\nheight = oops\n");
        check(
                "an unreadable region is refused",
                error(ask(from, to, "world.open", Map.of("file", garbage.toString())))
                        .contains("Could not read"));
        same(
                "and the region that was open stays open",
                "10_10",
                result(ask(from, to, "world.document", Map.of())).get("name"));
        Files.delete(garbage);
        same(
                "the region opened is the one reopened next time",
                patch,
                result(ask(from, to, "world.state", Map.of())).get("last"));

        // --- the flags grid ----------------------------------------------------------------------
        Map<String, Object> tiles = result(ask(from, to, "world.tiles", Map.of("plane", 0)));
        int[] flags = ints((String) tiles.get("flags")),
                height = ints((String) tiles.get("height"));
        int[] underlay = ints((String) tiles.get("underlay")),
                surface = ints((String) tiles.get("surface"));
        same("one entry per tile", 64 * 64, flags.length);
        check("the blocked tile is flagged blocked", (flags[6 * 64 + 6] & 1) != 0);
        check("and a walkable one is not", (flags[5 * 64 + 5] & 1) == 0);
        check("a bridged column says so on every plane", (flags[7 * 64 + 7] & 2) != 0);
        check("a tile with nothing stored is marked empty", (flags[40 * 64 + 40] & 4) == 0);
        same("stored heights come through", 20, height[5 * 64 + 5]);
        same("underlays as the id the definitions use", 1, underlay[5 * 64 + 5]);
        same("surface shading is the cache's own floor colour", 0x3A7A3A, surface[5 * 64 + 5]);
        List<Object> objects = Json.list(tiles, "objects");
        Map<String, Object> crate = find(objects, 5, 5, 2);
        check(
                "objects come with their tile, type and rotation",
                crate != null && num(crate, "type") == 10 && num(crate, "rot") == 1);
        check(
                "and whether they stop movement",
                crate != null && Boolean.TRUE.equals(crate.get("clips")));
        Map<String, Object> patchObj = find(objects, 5, 5, 3);
        check("a minimap icon carries its area", patchObj != null && num(patchObj, "icon") == 5);
        check(
                "and the mud patch is not a clipping thing",
                patchObj != null && Boolean.FALSE.equals(patchObj.get("clips")));
        List<Object> npcRows = Json.list(tiles, "npcs"), itemRows = Json.list(tiles, "items");
        check(
                "npcs come in local coordinates, with their names",
                npcRows.size() == 1
                        && num((Map<String, Object>) npcRows.get(0), "x") == 5
                        && num((Map<String, Object>) npcRows.get(0), "y") == 6
                        && "Guard".equals(((Map<String, Object>) npcRows.get(0)).get("name")));
        check(
                "ground items too",
                itemRows.size() == 1 && num((Map<String, Object>) itemRows.get(0), "x") == 8);
        List<Object> icons = Json.list(tiles, "icons");
        check(
                "minimap icons are listed for the marks",
                icons.size() == 1 && num((Map<String, Object>) icons.get(0), "area") == 5);
        check(
                "an icon nothing is linked to is not adrift",
                icons.size() == 1
                        && Boolean.FALSE.equals(
                                ((Map<String, Object>) icons.get(0)).get("adrift")));
        check(
                "another plane has its own tiles",
                ints(
                                (String)
                                        result(ask(from, to, "world.tiles", Map.of("plane", 1)))
                                                .get("flags"))[6 * 64 + 6]
                        == 0);
        check(
                "a plane past the last is refused",
                error(ask(from, to, "world.tiles", Map.of("plane", 4))).contains("no plane 4"));

        // --- the map picture
        // -----------------------------------------------------------------------
        Map<String, Object> pic =
                result(ask(from, to, "world.picture", Map.of("plane", 0, "cell", 4)));
        BufferedImage img = decode((String) pic.get("image"));
        same(
                "the Map is the whole region at the asked cell size",
                256 + "x" + 256,
                img.getWidth() + "x" + img.getHeight());
        int npcPixel = img.getRGB(5 * 4 + 2, (63 - 6) * 4 + 2) & 0xFFFFFF;
        same("an npc shows as the minimap's yellow dot", 0xFFD933, npcPixel);
        int noNpc =
                decode(
                                        (String)
                                                result(
                                                                ask(
                                                                        from,
                                                                        to,
                                                                        "world.picture",
                                                                        Map.of(
                                                                                "plane", 0, "cell",
                                                                                4, "npcs", false)))
                                                        .get("image"))
                                .getRGB(5 * 4 + 2, (63 - 6) * 4 + 2)
                        & 0xFFFFFF;
        check("and not when npcs are switched off", noNpc != 0xFFD933);

        // --- heights ---------------------------------------------------------------------------
        Map<String, Object> surf = result(ask(from, to, "world.surface", Map.of("plane", 0)));
        int[] corners = ints((String) surf.get("corners")),
                tileHeights = ints((String) surf.get("tiles"));
        same("every tile corner, 65 a side", 65 * 65, corners.length);
        same("every tile's own height", 64 * 64, tileHeights.length);
        RegionToml region =
                RegionToml.parse(Files.readString(Path.of(patch)).replace("\r\n", "\n"));
        Terrain terrain = Terrain.of(region, 10, 10);
        check(
                "they are the renderer's own heights",
                tileHeights[5 * 64 + 5] == terrain.tileHeight(5, 5, 0)
                        && corners[9 * 65 + 3] == terrain.cornerHeight(9, 3, 0)
                        && corners[64 * 65 + 64] == terrain.cornerHeight(64, 64, 0));
        check(
                "and a raised tile stands above its neighbours",
                tileHeights[5 * 64 + 5] != tileHeights[20 * 64 + 20]);

        // --- the 3D meshes ---------------------------------------------------------------------
        Map<String, Mesh> meshes = new TreeMap<>();
        for (String part :
                List.of("ground", "WALL", "DECORATION", "SCENERY", "ROOF", "GROUND", "npcs")) {
            meshes.put(part, mesh(from, to, blobs, 0, part, false));
        }
        check("the ground is captured", meshes.get("ground").vertices > 0);
        check(
                "each part is whole triangles, in the stride the shaders read",
                meshes.values().stream()
                        .allMatch(m ->
                                m.vertices % 3 == 0
                                        && (m.bytes == null
                                                ? m.vertices == 0
                                                : m.bytes.length == m.vertices * STRIDE)));
        check("the wall is drawn", meshes.get("WALL").vertices > 0);
        check("the crate is drawn", meshes.get("SCENERY").vertices > 0);
        check(
                "the mud patch and the item on the floor are drawn",
                meshes.get("GROUND").vertices > 0);
        check("the npc is drawn", meshes.get("npcs").vertices > 0);
        check(
                "a part with nothing in it sends no file",
                meshes.get("ROOF").vertices == 0 && meshes.get("ROOF").token == null);
        check(
                "the ground draws with tile ids",
                meshes.get("ground").ids().stream().allMatch(id -> id >= 0 && id < Npcs3D.ID_BASE));
        check(
                "objects draw with object ids",
                meshes.get("SCENERY").ids().stream().allMatch(id -> id >= Locs3D.ID_BASE));
        check(
                "npcs draw with npc ids",
                meshes.get("npcs").ids().stream()
                        .allMatch(id -> id >= Npcs3D.ID_BASE && id < Locs3D.ID_BASE));
        check(
                "everything sits within the region, centred on the origin",
                meshes.values().stream().allMatch(Mesh::inRegion));
        check(
                "the colouring kinds are the four the shaders know",
                meshes.values().stream()
                        .allMatch(m -> m.kinds().stream().allMatch(k -> k >= 0 && k <= 3)));
        check(
                "a file is handed over once: the engine only writes it",
                meshes.values().stream()
                        .allMatch(m ->
                                m.token == null
                                        || Files.isRegularFile(blobs.resolve(m.token + ".bin"))));
        check(
                "its name is random, not a counter",
                meshes.get("ground").token.matches("[0-9a-f]{32}"));
        Map<String, Object> tex = result(ask(from, to, "world.textures", Map.of("from", 0)));
        same("no textures in a cache without any", 0L, num(tex, "count"));

        // Roofs pull the planes above down; without it they stay up there.
        check(
                "a roof above is left out without Roofs",
                mesh(from, to, blobs, 0, "ROOF", false).vertices == 0);
        check("and drawn with it", mesh(from, to, blobs, 0, "ROOF", true).vertices > 0);

        // --- picking ---------------------------------------------------------------------------
        int crateId =
                meshes.get("SCENERY").ids().stream()
                        .filter(id -> {
                            Map<String, Object> p = pick(from, to, id, false);
                            return p != null && num(p, "id") == 2;
                        })
                        .findFirst()
                        .orElse(-1);
        Map<String, Object> crateHit = crateId < 0 ? null : pick(from, to, crateId, false);
        check(
                "an object's id picks it, on the tile it stands on",
                crateHit != null
                        && "object".equals(crateHit.get("kind"))
                        && num(crateHit, "x") == 5
                        && num(crateHit, "y") == 5);
        Map<String, Object> bridged =
                meshes.get("SCENERY").ids().stream()
                        .map(id -> pick(from, to, id, false))
                        .filter(p -> p != null && num(p, "id") == 4)
                        .findFirst()
                        .orElse(null);
        check(
                "a bridge deck's scenery is drawn on the plane below, filed where it is",
                bridged != null && num(bridged, "plane") == 1 && num(bridged, "x") == 7);
        Map<String, Object> item =
                meshes.get("GROUND").ids().stream()
                        .map(id -> pick(from, to, id, false))
                        .filter(p -> p != null && "item".equals(p.get("kind")))
                        .findFirst()
                        .orElse(null);
        check(
                "a ground item picks as an item",
                item != null && num(item, "id") == 10 && num(item, "x") == 8);
        Map<String, Object> npc = pick(from, to, meshes.get("npcs").ids().get(0), false);
        check(
                "an npc picks as its spawn",
                npc != null
                        && "npc".equals(npc.get("kind"))
                        && num(npc, "id") == 1
                        && num(npc, "y") == 6);
        Map<String, Object> tile = pick(from, to, 12 * 64 + 34, false);
        check(
                "a tile id picks the tile",
                tile != null
                        && "tile".equals(tile.get("kind"))
                        && num(tile, "x") == 12
                        && num(tile, "y") == 34);
        check("nothing drawn picks nothing", pick(from, to, -1, false) == null);

        // --- the sidebar
        // ---------------------------------------------------------------------------
        Map<String, Object> seen =
                inspect(from, to, List.of(crateHit == null ? "" : crateHit.get("ref")));
        List<String> titles = titles(seen);
        same("an object's sidebar is its tile, then the object", List.of("Tile", "Object"), titles);
        Map<String, Object> hl = (Map<String, Object>) seen.get("highlight");
        check(
                "its silhouette is outlined by the id it was drawn with",
                Json.list(hl, "ids").contains((long) crateId));
        // Two by one, a quarter turn: it covers one tile east and two north.
        check(
                "and its whole footprint ringed, turned with it",
                Json.list(hl, "rings").contains(List.of(5L, 5L, 6L, 7L, 0L)));
        String tileText = text(seen, "Tile");
        check(
                "the tile section names what is on it",
                tileText.contains("Test crate") && tileText.contains("Mud patch"));
        check(
                "says which of them clips",
                tileText.contains("clips") && tileText.contains("no clip"));
        check(
                "and puts world coordinates first",
                tileText.startsWith("World") && tileText.contains((BASE + 5) + ", " + (BASE + 5)));
        check("the object's own options are listed", text(seen, "Object").contains("Search"));
        Map<String, Object> onNpc = inspect(from, to, List.of("t:5:6:0"));
        same(
                "a tile with an npc on it describes the npc too",
                List.of("Tile", "NPC"),
                titles(onNpc));
        check(
                "by its spawn name and its cache name",
                text(onNpc, "NPC").contains("Guard") && text(onNpc, "NPC").contains("Test guard"));
        Map<String, Object> two = inspect(from, to, List.of("t:1:1:0", "t:5:6:0"));
        same("two picks list the selection first", "Selection", titles(two).get(0));
        Map<String, Object> stale = inspect(from, to, List.of("o:5:5:0:9", "t:1:1:0"));
        same(
                "a pick that is no longer there drops out",
                List.of("t:1:1:0"),
                stale.get("selection"));
        check(
                "blocked shows on the tile it is set on",
                text(inspect(from, to, List.of("t:6:6:0")), "Tile").contains("blocked"));

        // --- nothing written ---------------------------------------------------------------------
        same(
                "looking changes nothing in the cache or the spawns",
                before,
                fingerprint(dir.resolve("data")));
        try (Stream<Path> b = Files.list(blobs)) {
            check(
                    "the files for the page are all in the folder the shell named",
                    b.allMatch(p -> p.getFileName().toString().matches("[0-9a-f]{32}\\.bin")));
        }

        editing(from, to, dir, toml);
        library(from, to, dir, toml);
        alongside(from, to, dir, toml);
        floorsAndCopies(from, to, dir, toml);
        rotationsTogether(from, to, toml);
    }

    /**
     * The Object card's Rotation, with several objects selected, is all of theirs - as Rotate 90
     * from the menu is.
     */
    @SuppressWarnings("unchecked")
    private static void rotationsTogether(BufferedReader from, BufferedWriter to, Path toml)
            throws Exception {
        doc =
                result(
                        ask(
                                from,
                                to,
                                "world.open",
                                Map.of(
                                        "file",
                                        toml.resolve("1_patches/region/10_10/region.toml")
                                                .toString())));
        String crate = "o:5:5:0:0", wall = "o:5:4:0:0";
        Map<String, Object> choice = null;
        for (Object s : Json.list(inspect(from, to, List.of(wall, crate)), "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) s).get("items")) {
                Map<String, Object> m = (Map<String, Object>) it;
                if ("choice".equals(m.get("t")) && "rotation".equals(m.get("key"))) choice = m;
            }
        }
        check(
                "two objects facing different ways: the card's Rotation has no ref of its own and"
                        + " no one value",
                choice != null && choice.get("ref") == null && choice.get("value") == null);
        edit(from, to, Map.of("op", "rotate", "refs", List.of(wall, crate), "rotation", 2));
        Map<String, Object> tiles = tilesOf(from, to, 0);
        check(
                "a choice sets them all",
                num(objectAt(tiles, 5, 5, 2), "rot") == 2
                        && num(objectAt(tiles, 5, 4, 1), "rot") == 2);
        for (Object s : Json.list(inspect(from, to, List.of(wall, crate)), "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) s).get("items")) {
                Map<String, Object> m = (Map<String, Object>) it;
                if ("choice".equals(m.get("t")) && "rotation".equals(m.get("key"))) choice = m;
            }
        }
        same("and then the card shows the rotation they share", "2", choice.get("value"));
        ask(from, to, "world.discard", Map.of());

        // Removing a selection of tiles, as Select area makes, removes what stands on them.
        doc =
                result(
                        ask(
                                from,
                                to,
                                "world.open",
                                Map.of(
                                        "file",
                                        toml.resolve("1_patches/region/10_10/region.toml")
                                                .toString())));
        List<Object> area = List.of("t:5:5:0", "t:5:6:0", "t:8:8:0", "t:1:1:0");
        Map<String, Object> on = result(ask(from, to, "world.onTiles", Map.of("refs", area)));
        // The sections before have pasted onto 5,5, so its objects are counted from the tiles
        // rather than assumed.
        long objectsThere =
                Json.list(tilesOf(from, to, 0), "objects").stream()
                        .map(o -> (Map<String, Object>) o)
                        .filter(o ->
                                (num(o, "x") == 5 && num(o, "y") == 5)
                                        || (num(o, "x") == 5 && num(o, "y") == 6)
                                        || (num(o, "x") == 8 && num(o, "y") == 8)
                                        || (num(o, "x") == 1 && num(o, "y") == 1))
                        .count();
        check(
                "the tiles are counted: their objects, the guard on 5,6, the gem on 8,8 ("
                        + on
                        + ")",
                num(on, "objects") == objectsThere
                        && objectsThere >= 2
                        && num(on, "npcs") == 1
                        && num(on, "items") == 1);
        edit(from, to, Map.of("op", "clearTiles", "refs", area, "all", false));
        Map<String, Object> left = tilesOf(from, to, 0);
        check(
                "objects only takes the objects",
                objectAt(left, 5, 5, 2) == null && objectAt(left, 5, 5, 3) == null);
        check(
                "and leaves the npc and the ground item",
                anyAt(Json.list(left, "npcs"), 5, 6) && anyAt(Json.list(left, "items"), 8, 8));
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        check("Undo puts them back", objectAt(tilesOf(from, to, 0), 5, 5, 2) != null);
        edit(from, to, Map.of("op", "clearTiles", "refs", area));
        left = tilesOf(from, to, 0);
        check(
                "everything takes all of it",
                objectAt(left, 5, 5, 2) == null
                        && !anyAt(Json.list(left, "npcs"), 5, 6)
                        && !anyAt(Json.list(left, "items"), 8, 8));
        Map<String, Object> empty =
                edit(from, to, Map.of("op", "clearTiles", "refs", List.of("t:1:1:0")));
        check(
                "a tile with nothing on it says so",
                Boolean.TRUE.equals(empty.get("unchanged"))
                        && String.valueOf(empty.get("said")).contains("Nothing stands"));
        ask(from, to, "world.discard", Map.of());
    }

    // --- floors, and the region kept or replaced elsewhere
    // ------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> floorOf(BufferedReader from, BufferedWriter to, String ref)
            throws Exception {
        for (Object s : Json.list(inspect(from, to, List.of(ref)), "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) s).get("items")) {
                if ("floor".equals(((Map<String, Object>) it).get("t")))
                    return (Map<String, Object>) it;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void floorsAndCopies(BufferedReader from, BufferedWriter to, Path dir, Path toml)
            throws Exception {
        Path patchFile = toml.resolve("1_patches/region/10_10/region.toml");
        ask(from, to, "world.discard", Map.of());
        doc = result(ask(from, to, "world.open", Map.of("file", patchFile.toString())));
        String fileWas = Files.readString(patchFile);

        Map<String, Object> palette = result(ask(from, to, "world.floors", Map.of()));
        same("the palette lists the cache's underlays", 3, Json.list(palette, "underlays").size());
        same("and overlays, a black one too", 2, Json.list(palette, "overlays").size());
        same("and every shape at every rotation", 12, Json.list(palette, "shapes").size());
        String full = (String) ((List<Object>) Json.list(palette, "shapes").get(0)).get(0);
        check("shape 0 covers the whole tile", full.chars().allMatch(c -> c == '1'));

        Map<String, Object> f = floorOf(from, to, "t:1:1:0");
        check(
                "the Tile card has the tile's floor",
                f != null && num(f, "underlay") == 1 && num(f, "overlay") == -1);

        edit(
                from,
                to,
                Map.of(
                        "op",
                        "floor",
                        "refs",
                        List.of("t:1:1:0", "t:2:1:0"),
                        "floor",
                        Map.of("underlay", 2)));
        f = floorOf(from, to, "t:2:1:0");
        check(
                "painting an underlay sets it on every tile given",
                f != null && num(f, "underlay") == 2 && num(f, "overlay") == -1);
        check(
                "and the surface view repaints it",
                ints((String) tilesOf(from, to, 0).get("underlay"))[1 * 64 + 1] == 2);

        edit(
                from,
                to,
                Map.of(
                        "op",
                        "floor",
                        "refs",
                        List.of("t:1:1:0"),
                        "floor",
                        Map.of("overlay", 0, "shape", 3, "rotation", 2)));
        f = floorOf(from, to, "t:1:1:0");
        check(
                "an overlay goes on with its shape and rotation",
                num(f, "overlay") == 0 && num(f, "shape") == 3 && num(f, "rotation") == 2);
        check("leaving the underlay as it was", num(f, "underlay") == 2);
        check(
                "stored as the client reads it: overlay id + 1, shape and rotation in one byte",
                RegionToml.parse(regionText(from, to)).peek(1, 1, 0).overlay == 1
                        && RegionToml.parse(regionText(from, to)).peek(1, 1, 0).attrOverlay
                                == 2 + 3 * 4 + 2);

        edit(
                from,
                to,
                Map.of("op", "floor", "refs", List.of("t:1:1:0"), "floor", Map.of("rotation", 0)));
        f = floorOf(from, to, "t:1:1:0");
        check(
                "a rotation alone turns the shape, keeping it",
                num(f, "shape") == 3 && num(f, "rotation") == 0 && num(f, "overlay") == 0);

        Map<String, Object> again =
                edit(
                        from,
                        to,
                        Map.of(
                                "op",
                                "floor",
                                "refs",
                                List.of("t:1:1:0"),
                                "floor",
                                Map.of("rotation", 0)));
        check("the same floor again changes nothing", Boolean.TRUE.equals(again.get("unchanged")));
        check(
                "an underlay the cache lacks is refused",
                editError(
                                from,
                                to,
                                Map.of(
                                        "op",
                                        "floor",
                                        "refs",
                                        List.of("t:1:1:0"),
                                        "floor",
                                        Map.of("underlay", 9)))
                        .contains("no underlay 9"));
        check(
                "a shape past 11 is refused",
                editError(
                                from,
                                to,
                                Map.of(
                                        "op",
                                        "floor",
                                        "refs",
                                        List.of("t:1:1:0"),
                                        "floor",
                                        Map.of("shape", 12)))
                        .contains("0 to 11"));

        edit(
                from,
                to,
                Map.of("op", "floor", "refs", List.of("t:1:1:0"), "floor", Map.of("overlay", -1)));
        f = floorOf(from, to, "t:1:1:0");
        check(
                "taking the overlay off leaves the underlay",
                num(f, "overlay") == -1 && num(f, "underlay") == 2);
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        check("and Undo puts it back", num(floorOf(from, to, "t:1:1:0"), "overlay") == 0);

        // A tile with neither an underlay nor an overlay is not drawn in the client. It used to be
        // drawn here
        // in the colour blended from the tiles around it, so a path tile stripped of its overlay
        // looked like grass.
        long groundWas =
                num(
                        result(
                                ask(
                                        from,
                                        to,
                                        "world.mesh",
                                        Map.of("plane", 0, "part", "ground", "roofs", false))),
                        "vertices");
        Map<String, Object> bare =
                edit(
                        from,
                        to,
                        Map.of(
                                "op",
                                "floor",
                                "refs",
                                List.of("t:2:1:0"),
                                "floor",
                                Map.of("underlay", -1)));
        check(
                "the answer warns that it is now a hole in game",
                String.valueOf(bare.get("said")).contains("a hole in the ground in game"));
        f = floorOf(from, to, "t:2:1:0");
        check(
                "taking the underlay off a tile with no overlay leaves it no floor",
                num(f, "underlay") == -1 && num(f, "overlay") == -1);
        long groundNow =
                num(
                        result(
                                ask(
                                        from,
                                        to,
                                        "world.mesh",
                                        Map.of("plane", 0, "part", "ground", "roofs", false))),
                        "vertices");
        same(
                "and the 3D ground draws nothing there: its two triangles gone, as in the client",
                groundWas - 6,
                groundNow);
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        same("painting writes nothing until Save", fileWas, Files.readString(patchFile));

        // --- the region elsewhere: as a pack, in the library, and back ---
        String edited = regionText(from, to);
        Path pack = dir.resolve("copy");
        Map<String, Object> exported =
                result(ask(from, to, "world.exportPack", Map.of("file", pack.toString())));
        Path packFile = Path.of((String) exported.get("file"));
        check(
                "Export as .pack writes a .pack",
                packFile.getFileName().toString().equals("copy.pack")
                        && Files.isRegularFile(packFile));
        com.ucm.toml.DatMaps.Result read = com.ucm.toml.DatMaps.read(List.of(packFile));
        check(
                "holding this region, as it is now, unsaved edits included",
                read.maps.size() == 1
                        && read.maps.get(0).regionX == 10
                        && read.maps.get(0).regionY == 10
                        && read.maps.get(0).toRegion().peek(1, 1, 0).overlay == 1);
        same("and the region's own file is untouched", fileWas, Files.readString(patchFile));
        check("it is still unsaved", Boolean.TRUE.equals(doc.get("dirty")));

        Map<String, Object> kept =
                result(ask(from, to, "world.keepInLibrary", Map.of("name", "home draft")));
        same("Keep in map library names it as asked", "home draft", kept.get("name"));
        Map<String, Object> listed = null;
        for (Object m : Json.list(result(ask(from, to, "library.list", Map.of())), "maps")) {
            if ("home draft".equals(((Map<String, Object>) m).get("key")))
                listed = (Map<String, Object>) m;
        }
        check(
                "it is in the library, knowing its region",
                listed != null && "10_10".equals(listed.get("region")));
        check(
                "with this region's text, edits and all",
                listed != null
                        && Files.readString(Path.of((String) listed.get("file"))).equals(edited));

        // Discard the edits, then bring them back from the pack: one undo step, unsaved until Save.
        ask(from, to, "world.discard", Map.of());
        doc = result(ask(from, to, "world.open", Map.of("file", patchFile.toString())));
        check(
                "after discarding, the tile has no overlay",
                num(floorOf(from, to, "t:1:1:0"), "overlay") == -1);
        Map<String, Object> replaced =
                result(
                        ask(
                                from,
                                to,
                                "world.replaceFrom",
                                Map.of("paths", List.of(packFile.toString()))));
        doc = (Map<String, Object>) replaced.get("document");
        check(
                "Replace from file brings the pack's region in",
                num(floorOf(from, to, "t:1:1:0"), "overlay") == 0);
        check("as an unsaved edit", Boolean.TRUE.equals(doc.get("dirty")));
        same("nothing written yet", fileWas, Files.readString(patchFile));
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        check(
                "Undo takes the replacement back",
                num(floorOf(from, to, "t:1:1:0"), "overlay") == -1);
        replaced = result(ask(from, to, "world.replaceFrom", Map.of("key", "home draft")));
        doc = (Map<String, Object>) replaced.get("document");
        check(
                "Replace from map library brings the kept copy in",
                num(floorOf(from, to, "t:1:1:0"), "overlay") == 0);
        check(
                "a key the library lacks is refused",
                error(ask(from, to, "world.replaceFrom", Map.of("key", "no such map")))
                        .contains("no map"));
        ask(from, to, "world.discard", Map.of());
    }

    /**
     * The region in focus's text as it stands, through Keep in map library's own path: the library
     * entry's file.
     */
    @SuppressWarnings("unchecked")
    private static String regionText(BufferedReader from, BufferedWriter to) throws Exception {
        Map<String, Object> kept =
                result(ask(from, to, "world.keepInLibrary", Map.of("name", "probe")));
        String key = (String) kept.get("key");
        String text = null;
        for (Object m : Json.list(result(ask(from, to, "library.list", Map.of())), "maps")) {
            if (key.equals(((Map<String, Object>) m).get("key")))
                text = Files.readString(Path.of((String) ((Map<String, Object>) m).get("file")));
        }
        ask(from, to, "library.delete", Map.of("key", key));
        return text;
    }

    // --- the map library -----------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static void library(BufferedReader from, BufferedWriter to, Path dir, Path toml)
            throws Exception {
        Map<String, Object> lib = result(ask(from, to, "library.list", Map.of()));
        same(
                "the library sits beside the toml folder, not in it",
                toml.getParent().resolve("map_library").toString(),
                lib.get("root"));
        check("and starts empty", Json.list(lib, "maps").isEmpty());

        // Two maps in .dat files: one naming its region (10_12 is 2572), one not; and a file that
        // is no map.
        Path dats = dir.resolve("dats");
        Files.createDirectories(dats);
        RegionToml isle = RegionToml.parse("");
        for (int x = 0; x < 64; x++) {
            for (int y = 0; y < 64; y++) {
                isle.tile(x, y, 0).height = 12;
                isle.tile(x, y, 0).attrUnderlay = 82 + 1;
            }
        }
        isle.tile(8, 8, 0).objects.add(new RegionToml.Loc(2, 10 << 2));
        Files.write(dats.resolve("2572 isle.dat"), DatMapsTests.encodeTerrain(isle, false));
        Files.write(
                dats.resolve((2572 + com.ucm.toml.DatMaps.LANDSCAPE_OFFSET) + " isle.dat"),
                DatMapsTests.encodeObjects(isle));
        Files.write(dats.resolve("500 extra.dat"), DatMapsTests.encodeTerrain(isle, false));
        Files.write(dats.resolve("501 extra.dat"), DatMapsTests.encodeObjects(isle));
        Files.writeString(dats.resolve("notes.dat"), "not a map at all");
        Map<String, Object> scan =
                result(ask(from, to, "library.scan", Map.of("paths", List.of(dats.toString()))));
        check(
                "an import is looked at first: two maps, one naming its region",
                num(scan, "maps") == 2 && num(scan, "named") == 1);
        check("and what is not a map is said", Json.list(scan, "skipped").size() == 1);
        check(
                "looking brings nothing in",
                Json.list(result(ask(from, to, "library.list", Map.of())), "maps").isEmpty());
        Map<String, Object> imported =
                result(ask(from, to, "library.import", Map.of("paths", List.of(dats.toString()))));
        List<Object> maps = Json.list(imported, "maps");
        check(
                "then both come in, by name",
                maps.size() == 2
                        && String.valueOf(maps).contains("isle 10_12")
                        && String.valueOf(maps).contains("extra #500"));
        Map<String, Object> isleRow =
                (Map<String, Object>)
                        maps.stream()
                                .filter(m ->
                                        "isle 10_12".equals(((Map<String, Object>) m).get("name")))
                                .findFirst()
                                .orElseThrow();
        same("a map that names its region belongs there", "10_12", isleRow.get("region"));
        check(
                "and the cache is untouched by an import",
                !Files.exists(toml.resolve("1_patches/region/10_12")));

        Map<String, Object> renamed =
                result(
                        ask(
                                from,
                                to,
                                "library.rename",
                                Map.of("key", "extra #500", "name", "extra")));
        same("rename moves the map's folder with its name", "extra", renamed.get("key"));

        // The arrangement board.
        Map<String, Object> board = result(ask(from, to, "library.board", Map.of()));
        Map<String, Object> edges =
                (Map<String, Object>)
                        ((Map<String, Object>) Json.list(board, "maps").get(0)).get("edges");
        check(
                "the board gets each map's edge rows, four sides of 64",
                Json.list(edges, "height").size() == 4
                        && ((List<Object>) Json.list(edges, "height").get(0)).size() == 64);
        Map<String, Object> thumbs =
                result(
                        ask(
                                from,
                                to,
                                "library.thumbs",
                                Map.of("keys", List.of("isle 10_12", "extra"))));
        check(
                "and a picture of each, four pixels a tile",
                thumbs.size() == 2 && decode((String) thumbs.get("extra")).getWidth() == 256);
        Map<String, Object> cells =
                result(
                        ask(
                                from,
                                to,
                                "library.cells",
                                Map.of(
                                        "cells",
                                        List.of("10_10", "10_11", "10_12"),
                                        "pictures",
                                        true)));
        check(
                "a cell says what placing there would replace",
                "PATCH".equals(((Map<String, Object>) cells.get("10_10")).get("replaces"))
                        && "STOCK"
                                .equals(((Map<String, Object>) cells.get("10_11")).get("replaces"))
                        && "NOTHING"
                                .equals(
                                        ((Map<String, Object>) cells.get("10_12"))
                                                .get("replaces")));
        check(
                "and shows the cache's own region faintly where there is one",
                ((Map<String, Object>) cells.get("10_11")).get("image") != null
                        && ((Map<String, Object>) cells.get("10_12")).get("image") == null);
        check(
                "two maps in one cell are refused",
                error(ask(from, to, "library.arrange", Map.of("changes", Map.of("extra", "10_12"))))
                        .contains("both belong in 10_12"));
        Map<String, Object> arranged =
                result(
                        ask(
                                from,
                                to,
                                "library.arrange",
                                Map.of("changes", Map.of("extra", "10_13"))));
        check(
                "a move on the board is saved as where the map belongs",
                num(arranged, "saved") == 1
                        && String.valueOf(Json.list(arranged, "maps")).contains("region=10_13"));

        // A library map open in the editor, with its set's neighbour alongside.
        Map<String, Object> opened =
                result(
                        ask(
                                from,
                                to,
                                "world.open",
                                Map.of("file", String.valueOf(isleRow.get("file")))));
        check(
                "a library map opens as it is, heights shown where its files say it goes",
                Boolean.TRUE.equals(opened.get("library"))
                        && "10_12".equals(opened.get("shownAt"))
                        && opened.get("base") == null);
        List<Object> spots =
                Json.list(result(ask(from, to, "world.spots", Map.of("plane", 0))), "spots");
        check(
                "beside a library map only other library maps are offered",
                spots.size() == 1
                        && "10_13".equals(((Map<String, Object>) spots.get(0)).get("name")));
        Map<String, Object> added =
                result(ask(from, to, "world.addNeighbour", Map.of("dx", 0, "dy", 1)));
        check(
                "and shown as the library's",
                String.valueOf(added.get("said")).contains("10_13 (library)"));
        // The other way round: a map alongside to the south meets the open one
        // along its own north edge, so those corners are the open map's heights.
        // The library lookup leaves the open map out, and they used to fall back
        // to made-up heights - a one-tile trench along the seam.
        Map<String, Object> extraRow =
                (Map<String, Object>)
                        Json.list(arranged, "maps").stream()
                                .filter(r -> "extra".equals(((Map<String, Object>) r).get("name")))
                                .findFirst()
                                .orElseThrow();
        result(ask(from, to, "world.open", Map.of("file", String.valueOf(extraRow.get("file")))));
        result(ask(from, to, "world.addNeighbour", Map.of("dx", 0, "dy", -1)));
        int[] south =
                ints(
                        (String)
                                result(
                                                ask(
                                                        from,
                                                        to,
                                                        "world.surface",
                                                        Map.of(
                                                                "plane",
                                                                0,
                                                                "beside",
                                                                List.of(0, -1))))
                                        .get("corners"));
        int[] open =
                ints(
                        (String)
                                result(ask(from, to, "world.surface", Map.of("plane", 0)))
                                        .get("tiles"));
        boolean meets = true;
        for (int x = 0; x < 64; x++) meets &= south[x * 65 + 64] == open[x * 64];
        check(
                "a map alongside meets the open one at its heights, with no trench along the seam",
                meets);
        result(ask(from, to, "world.open", Map.of("file", String.valueOf(isleRow.get("file")))));
        result(ask(from, to, "world.addNeighbour", Map.of("dx", 0, "dy", 1)));

        // Placing.
        Map<String, Object> plan =
                result(
                        ask(
                                from,
                                to,
                                "library.placePlan",
                                Map.of("key", "isle 10_12", "x", 10, "y", 12)));
        check(
                "placing where there is no region makes one, in the patch layer",
                "NOTHING".equals(plan.get("replaces")) && "1_patches".equals(plan.get("layer")));
        Map<String, Object> placed =
                result(
                        ask(
                                from,
                                to,
                                "library.place",
                                Map.of("key", "isle 10_12", "x", 10, "y", 12)));
        Path patch = toml.resolve("1_patches/region/10_12/region.toml");
        check(
                "placing writes the map as the region's patch",
                Files.isRegularFile(patch)
                        && Files.readString(patch)
                                .equals(
                                        Files.readString(
                                                Path.of(String.valueOf(isleRow.get("file")))))
                        && placed.get("backup") == null);
        placed =
                result(
                        ask(
                                from,
                                to,
                                "library.place",
                                Map.of("key", "isle 10_12", "x", 10, "y", 12)));
        check(
                "placing over a patch keeps the old one aside first",
                placed.get("backup") != null
                        && Files.isRegularFile(
                                toml.getParent()
                                        .resolve("map_library")
                                        .resolve(String.valueOf(placed.get("backup")))));
        Map<String, Object> setPlan =
                result(
                        ask(
                                from,
                                to,
                                "library.placeSetPlan",
                                Map.of("cells", List.of("10_12", "10_13"))));
        check(
                "a set's plan counts what each cell replaces",
                num(setPlan, "fresh") == 1
                        && Json.list(setPlan, "patched").equals(List.of("10_12")));
        Map<String, Object> set =
                result(
                        ask(
                                from,
                                to,
                                "library.placeSet",
                                Map.of("cells", Map.of("isle 10_12", "10_12", "extra", "10_13"))));
        check(
                "and places every map of it",
                num(set, "placed") == 2
                        && Files.isRegularFile(toml.resolve("1_patches/region/10_13/region.toml")));
        result(ask(from, to, "library.delete", Map.of("key", "extra")));
        check(
                "deleting a map leaves the regions it was placed in",
                Json.list(result(ask(from, to, "library.list", Map.of())), "maps").size() == 1
                        && Files.isRegularFile(toml.resolve("1_patches/region/10_13/region.toml")));
    }

    // --- regions alongside ---------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static void alongside(BufferedReader from, BufferedWriter to, Path dir, Path toml)
            throws Exception {
        Path blobs = dir.resolve("blobs");
        Path northFile = toml.resolve("0_jagex/region/10_11/region.toml");
        String northWas = Files.readString(northFile);
        doc =
                result(
                        ask(
                                from,
                                to,
                                "world.open",
                                Map.of(
                                        "file",
                                        toml.resolve("1_patches/region/10_10/region.toml")
                                                .toString())));
        check(
                "opening a region takes the ones alongside off",
                Json.list(doc, "neighbours").isEmpty());
        List<Object> spots =
                Json.list(result(ask(from, to, "world.spots", Map.of("plane", 0))), "spots");
        check(
                "a + is offered only where the cache has a region",
                spots.size() == 1
                        && "10_11".equals(((Map<String, Object>) spots.get(0)).get("name")));
        List<Object> at = (List<Object>) ((Map<String, Object>) spots.get(0)).get("at");
        check(
                "just past the north edge, in the middle of it",
                ((Number) at.get(0)).doubleValue() == 0
                        && ((Number) at.get(2)).doubleValue() < -64 * 128 / 2.0);
        check(
                "a region that is not there is refused",
                error(ask(from, to, "world.addNeighbour", Map.of("dx", 1, "dy", 0)))
                        .contains("no region 11_10"));
        Map<String, Object> added =
                result(ask(from, to, "world.addNeighbour", Map.of("dx", 0, "dy", 1)));
        doc = (Map<String, Object>) added.get("document");
        check(
                "adding one says so",
                String.valueOf(added.get("said")).contains("Showing 10_11 alongside"));
        same(
                "and it takes the first slot",
                1L,
                num((Map<String, Object>) Json.list(doc, "neighbours").get(0), "slot"));

        // An npc lives in the spawn files, not the region's own file: moving one,
        // and nothing else, still leaves its region with something to save.
        String npc = npcSpawnRef(from, to, -1, -1);
        check("the region has an npc to move", npc != null);
        Map<String, Object> npcAt = null;
        for (Object o : Json.list(tilesOf(from, to, 0), "npcs")) npcAt = (Map<String, Object>) o;
        long nx = num(npcAt, "x"), ny = num(npcAt, "y");
        edit(from, to, Map.of("op", "moveNpc", "ref", npc, "x", nx == 40 ? 41 : 40, "y", 40));
        same(
                "moving only an npc counts its region as changed",
                List.of("10_10"),
                Json.list(doc, "changed"));
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        check(
                "and undoing it leaves nothing to save",
                Json.list(doc, "changed").isEmpty() && Boolean.FALSE.equals(doc.get("dirty")));
        spots = Json.list(result(ask(from, to, "world.spots", Map.of("plane", 0))), "spots");
        check(
                "its own edges then offer what lies past it - the region placed from the library",
                spots.stream()
                        .anyMatch(s -> "10_12".equals(((Map<String, Object>) s).get("name"))));

        Map<String, Object> m =
                result(
                        ask(
                                from,
                                to,
                                "world.mesh",
                                Map.of(
                                        "plane",
                                        0,
                                        "part",
                                        "ground",
                                        "roofs",
                                        false,
                                        "beside",
                                        List.of(0, 1))));
        check("its ground is captured from its own heights", num(m, "vertices") > 0);
        same("and placed a region north", List.of(0.0, -8192.0), m.get("offset"));
        Mesh scenery = mesh(from, to, blobs, 0, "SCENERY", false, List.of(0, 1));
        check("its crate is drawn", scenery.vertices() > 0);
        check(
                "its npcs are asked for like the open region's",
                result(
                                ask(
                                        from,
                                        to,
                                        "world.mesh",
                                        Map.of(
                                                "plane",
                                                0,
                                                "part",
                                                "npcs",
                                                "roofs",
                                                false,
                                                "beside",
                                                List.of(0, 1))))
                        .containsKey("vertices"));
        int span = com.ucm.render.Surface3D.SLOT_SPAN;
        Map<String, Object> tilePick =
                result(
                        ask(
                                from,
                                to,
                                "world.pick",
                                Map.of("plane", 0, "roofs", false, "id", span + 5 * 64 + 6)));
        check(
                "a click in it picks its tile, with which region it is in",
                tilePick != null
                        && "tile".equals(tilePick.get("kind"))
                        && "10_11".equals(tilePick.get("region"))
                        && "b:0:1:t:5:6:0".equals(tilePick.get("ref"))
                        && List.of(0L, 1L).equals(tilePick.get("area")));
        Map<String, Object> objPick =
                result(
                        ask(
                                from,
                                to,
                                "world.pick",
                                Map.of(
                                        "plane",
                                        0,
                                        "roofs",
                                        false,
                                        "id",
                                        span + scenery.ids().get(0))));
        check(
                "or its objects",
                objPick != null
                        && "object".equals(objPick.get("kind"))
                        && num(objPick, "id") == 2
                        && num(objPick, "x") == 3
                        && String.valueOf(objPick.get("ref")).startsWith("b:0:1:o:3:3:0:"));
        String crate = String.valueOf(objPick.get("ref"));
        Map<String, Object> seen = inspect(from, to, List.of(crate));
        same(
                "the sidebar shows its tile and object, as the open region's would",
                List.of("Tile", "Object"),
                titles(seen));
        check("and names the region", "10_11".equals(seen.get("region")));
        check(
                "its silhouette is outlined in its own slot",
                Json.list((Map<String, Object>) seen.get("highlight"), "ids")
                        .contains((long) (span + scenery.ids().get(0))));
        check(
                "and its tiles ringed on its own heights",
                String.valueOf(Json.list((Map<String, Object>) seen.get("highlight"), "rings"))
                        .contains("0, 1]"));

        // Edited like the open region.
        Object openScenes = doc.get("scenes");
        Object besideScenes =
                ((Map<String, Object>) Json.list(doc, "neighbours").get(0)).get("scenes");
        Map<String, Object> turned = edit(from, to, Map.of("op", "rotate", "refs", List.of(crate)));
        check(
                "a region alongside is edited like the open one",
                String.valueOf(turned.get("said")).contains("rotation"));
        check(
                "and only it is unsaved",
                List.of("10_11").equals(doc.get("changed"))
                        && Boolean.TRUE.equals(doc.get("dirty")));
        check(
                "its scene is built again and the open region's kept",
                openScenes.equals(doc.get("scenes"))
                        && !besideScenes.equals(
                                ((Map<String, Object>) Json.list(doc, "neighbours").get(0))
                                        .get("scenes")));
        check(
                "with unsaved changes it cannot be taken off",
                error(ask(from, to, "world.removeNeighbour", Map.of("dx", 0, "dy", 1)))
                        .contains("unsaved changes"));

        // Over the seam: the crate dragged into the open region, in the 3D view's frame.
        Map<String, Object> dragged =
                edit(
                        from,
                        to,
                        Map.of("op", "moveObject", "ref", crate, "x", 30, "y", 30, "frame", true));
        check(
                "dragged over the seam, it lands in the open region",
                objectAt(tilesOf(from, to, 0), 30, 30, 2) != null
                        && String.valueOf(dragged.get("said")).contains("10_10"));
        check(
                "and is selected there, by the open region's reference",
                String.valueOf(selected(dragged)).startsWith("o:30:30:0:"));
        check(
                "the region it came from no longer has it",
                ((List<Object>) inspect(from, to, List.of(crate)).get("selection")).isEmpty());
        check(
                "both are unsaved",
                ((List<Object>) doc.get("changed")).containsAll(List.of("10_10", "10_11")));
        doc = (Map<String, Object>) result(ask(from, to, "world.undo", Map.of())).get("document");
        check(
                "one undo puts it back in both",
                objectAt(tilesOf(from, to, 0), 30, 30, 2) == null
                        && ((List<Object>) inspect(from, to, List.of(crate)).get("selection"))
                                        .size()
                                == 1);
        doc = (Map<String, Object>) result(ask(from, to, "world.redo", Map.of())).get("document");
        Map<String, Object> landed = objectAt(tilesOf(from, to, 0), 30, 30, 2);
        check("and redo does it again", landed != null);
        // And back out over it: 74 in the frame is row 10 of the region north.
        String home = "o:30:30:0:" + num(landed, "slot");
        Map<String, Object> back =
                edit(
                        from,
                        to,
                        Map.of("op", "moveObject", "ref", home, "x", 3, "y", 74, "frame", true));
        check(
                "dragged back north, it lands in 10_11 at 3, 10",
                String.valueOf(selected(back)).startsWith("b:0:1:o:3:10:0:")
                        && objectAt(tilesOf(from, to, 0), 30, 30, 2) == null);
        check(
                "a drag off every region on screen is refused",
                editError(
                                from,
                                to,
                                Map.of(
                                        "op",
                                        "moveObject",
                                        "ref",
                                        selected(back),
                                        "x",
                                        3,
                                        "y",
                                        200,
                                        "frame",
                                        true))
                        .contains("off the regions"));

        // A height on the seam reaches the open region's edge, which is made of its corners.
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "heights",
                        "rule",
                        "set",
                        "value",
                        400,
                        "refs",
                        List.of("b:0:1:t:5:0:0")));
        int[] openCorners =
                ints(
                        (String)
                                result(ask(from, to, "world.surface", Map.of("plane", 0)))
                                        .get("corners"));
        int[] northTiles =
                ints(
                        (String)
                                result(
                                                ask(
                                                        from,
                                                        to,
                                                        "world.surface",
                                                        Map.of(
                                                                "plane",
                                                                0,
                                                                "beside",
                                                                List.of(0, 1))))
                                        .get("tiles"));
        check(
                "a height set on the seam is the open region's edge too",
                openCorners[5 * 65 + 64] == northTiles[5 * 64]);
        // Tiles on both sides levelled together, to the last one picked.
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "heights",
                        "rule",
                        "level",
                        "refs",
                        List.of("t:6:63:0", "b:0:1:t:6:0:0", "b:0:1:t:5:0:0")));
        openCorners =
                ints(
                        (String)
                                result(ask(from, to, "world.surface", Map.of("plane", 0)))
                                        .get("corners"));
        northTiles =
                ints(
                        (String)
                                result(
                                                ask(
                                                        from,
                                                        to,
                                                        "world.surface",
                                                        Map.of(
                                                                "plane",
                                                                0,
                                                                "beside",
                                                                List.of(0, 1))))
                                        .get("tiles"));
        check(
                "Level across the seam brings both regions to the last tile's height",
                northTiles[6 * 64] == northTiles[5 * 64]
                        && openCorners[6 * 65 + 63] == northTiles[5 * 64]);

        // The flat views follow the focus.
        Map<String, Object> focused =
                result(ask(from, to, "world.focus", Map.of("dx", 0, "dy", 1)));
        check("focus puts the region alongside in the header", "10_11".equals(focused.get("name")));
        check("and in the flat views", objectAt(tilesOf(from, to, 0), 3, 10, 2) != null);
        doc = result(ask(from, to, "world.focus", Map.of("dx", 0, "dy", 0)));
        check(
                "and back",
                "10_10".equals(doc.get("name"))
                        && objectAt(tilesOf(from, to, 0), 3, 10, 2) == null);

        // Copied out of it and pasted, as before.
        Map<String, Object> copied =
                result(
                        ask(
                                from,
                                to,
                                "world.copy",
                                Map.of("plane", 0, "refs", List.of(selected(back)))));
        doc = (Map<String, Object>) copied.get("document");
        same("copied out of it", "1 object", doc.get("clip"));
        edit(from, to, Map.of("op", "paste", "refs", List.of("t:40:40:0")));
        check("and pasted into the open region", objectAt(tilesOf(from, to, 0), 40, 40, 2) != null);

        // Save writes every region changed, and nothing else.
        Map<String, Object> saved =
                result(ask(from, to, "world.save", Map.of("slotsOk", true, "straysOk", true)));
        doc = (Map<String, Object>) saved.get("document");
        Path northPatch = toml.resolve("1_patches/region/10_11/region.toml");
        check(
                "saving writes every region changed - the stock one into the patch layer, never"
                        + " over stock",
                Files.readString(northFile).equals(northWas)
                        && Files.isRegularFile(northPatch)
                        && Files.readString(northPatch).contains("[3_10_0]")
                        && Files.readString(toml.resolve("1_patches/region/10_10/region.toml"))
                                .contains("[40_40_0]"));
        check(
                "and says how many, and where",
                String.valueOf(saved.get("said")).contains("2 regions")
                        && String.valueOf(saved.get("said")).contains("into 1_patches")
                        && !Boolean.TRUE.equals(doc.get("dirty")));

        severalNpcsAtOnce(from, to);

        Map<String, Object> hs =
                result(ask(from, to, "world.surface", Map.of("plane", 0, "beside", List.of(0, 1))));
        same("its heights, for the rings", 65 * 65, ints((String) hs.get("corners")).length);
        doc =
                (Map<String, Object>)
                        result(ask(from, to, "world.removeNeighbour", Map.of("dx", 0, "dy", 1)))
                                .get("document");
        check(
                "saved, it can be taken off again",
                Json.list(doc, "neighbours").isEmpty()
                        && result(
                                        ask(
                                                from,
                                                to,
                                                "world.pick",
                                                Map.of("plane", 0, "roofs", false, "id", span + 5)))
                                == null);
        Files.delete(northPatch);
        Files.delete(northPatch.getParent());

        // A stock region opened on its own: it says where it saves, and Save asks
        // before replacing a copy the patch layer already has.
        Path stock1010 = toml.resolve("0_jagex/region/10_10/region.toml"),
                patch1010 = toml.resolve("1_patches/region/10_10/region.toml");
        String stockWas = Files.readString(stock1010), patchWas = Files.readString(patch1010);
        doc = result(ask(from, to, "world.open", Map.of("file", stock1010.toString())));
        same("a stock region says it saves to the patch layer", "1_patches", doc.get("savesTo"));
        edit(from, to, Map.of("op", "blocked", "refs", List.of("t:1:1:0")));
        Map<String, Object> asked =
                result(ask(from, to, "world.save", Map.of("slotsOk", true, "straysOk", true)));
        check(
                "saving it over the patch layer's own copy asks first",
                "replace".equals(asked.get("ask"))
                        && Files.readString(patch1010).equals(patchWas)
                        && Files.readString(stock1010).equals(stockWas));
        Map<String, Object> replaced =
                result(
                        ask(
                                from,
                                to,
                                "world.save",
                                Map.of("slotsOk", true, "straysOk", true, "replaceOk", true)));
        doc = (Map<String, Object>) replaced.get("document");
        check(
                "answered, it writes the patch and never stock",
                Files.readString(stock1010).equals(stockWas)
                        && !Files.readString(patch1010).equals(patchWas));
        check(
                "after which the region is the patch, and saves there",
                "1_patches".equals(doc.get("layer")) && doc.get("savesTo") == null);
        Files.writeString(patch1010, patchWas);
    }

    /**
     * Removing and cutting several npcs, in the open region and the one north of it together: those
     * and no others. Each removal reads the spawn file again, which used to leave the rest of the
     * selection pointing at other npcs (reported 2026-12-30).
     */
    @SuppressWarnings("unchecked")
    private static void severalNpcsAtOnce(BufferedReader from, BufferedWriter to)
            throws Exception {
        List<String> tiles =
                List.of(
                        "t:50:50:0",
                        "t:51:50:0",
                        "t:52:50:0",
                        "t:53:50:0",
                        "b:0:1:t:20:10:0",
                        "b:0:1:t:21:10:0",
                        "b:0:1:t:22:10:0");
        for (int x = 50; x <= 53; x++)
            edit(from, to, Map.of("op", "add", "kind", "npc", "id", 1, "x", x, "y", 50));
        for (int x = 20; x <= 22; x++) {
            edit(
                    from,
                    to,
                    Map.of(
                            "op", "add", "kind", "npc", "id", 1, "x", x, "y", 74, "frame", true));
        }
        for (String t : tiles) check("an npc stands on " + t, npcOn(from, to, t) != null);
        for (String op : List.of("remove", "cut")) {
            List<String> refs = new ArrayList<>();
            for (String t : tiles)
                if (!t.equals("t:53:50:0") && !t.equals("b:0:1:t:22:10:0"))
                    refs.add(npcOn(from, to, t));
            edit(from, to, Map.of("op", op, "refs", refs));
            List<String> left = new ArrayList<>();
            for (String t : tiles) if (npcOn(from, to, t) != null) left.add(t);
            same(
                    op + " of several npcs across two regions takes those and no others",
                    List.of("t:53:50:0", "b:0:1:t:22:10:0"),
                    left);
            doc =
                    (Map<String, Object>)
                            result(ask(from, to, "world.undo", Map.of())).get("document");
            for (String t : tiles)
                check(op + " undone puts back " + t, npcOn(from, to, t) != null);
        }
        for (int i = 0; i < tiles.size(); i++)
            doc =
                    (Map<String, Object>)
                            result(ask(from, to, "world.undo", Map.of())).get("document");
    }

    /** The reference of the npc on a tile, or null when none stands there. */
    @SuppressWarnings("unchecked")
    private static String npcOn(BufferedReader from, BufferedWriter to, String tile)
            throws Exception {
        for (Object s : Json.list(inspect(from, to, List.of(tile)), "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) s).get("items")) {
                Map<String, Object> m = (Map<String, Object>) it;
                if (String.valueOf(m.get("ref")).startsWith("n:")) return (String) m.get("ref");
            }
        }
        return null;
    }

    // --- editing
    // -----------------------------------------------------------------------------------

    private static Map<String, Object> doc;

    /** An edit, at the version the last answer left. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> edit(
            BufferedReader from, BufferedWriter to, Map<String, Object> params) throws Exception {
        Map<String, Object> p = new java.util.LinkedHashMap<>(params);
        p.put("version", doc.get("version"));
        p.putIfAbsent("plane", 0);
        Map<String, Object> r = result(ask(from, to, "world.edit", p));
        doc = (Map<String, Object>) r.get("document");
        return r;
    }

    private static String editError(
            BufferedReader from, BufferedWriter to, Map<String, Object> params) throws Exception {
        Map<String, Object> p = new java.util.LinkedHashMap<>(params);
        p.put("version", doc.get("version"));
        p.putIfAbsent("plane", 0);
        return error(ask(from, to, "world.edit", p));
    }

    @SuppressWarnings("unchecked")
    private static String selected(Map<String, Object> r) {
        List<Object> sel = (List<Object>) r.get("select");
        return sel == null || sel.isEmpty()
                ? null
                : (String) ((Map<String, Object>) sel.get(sel.size() - 1)).get("ref");
    }

    private static Map<String, Object> tilesOf(BufferedReader from, BufferedWriter to, int plane)
            throws Exception {
        return result(ask(from, to, "world.tiles", Map.of("plane", plane)));
    }

    private static Map<String, Object> objectAt(Map<String, Object> tiles, int x, int y, int id) {
        return find(Json.list(tiles, "objects"), x, y, id);
    }

    @SuppressWarnings("unchecked")
    private static boolean anyAt(List<Object> rows, int x, int y) {
        return rows.stream()
                .anyMatch(o ->
                        num((Map<String, Object>) o, "x") == x
                                && num((Map<String, Object>) o, "y") == y);
    }

    @SuppressWarnings("unchecked")
    private static void editing(BufferedReader from, BufferedWriter to, Path dir, Path toml)
            throws Exception {
        Path data = dir.resolve("data");
        Path regionFile = toml.resolve("1_patches/region/10_10/region.toml");
        Path npcFile = data.resolve("npcs/spawns/10_10.json"),
                itemFile = data.resolve("items/spawns/10_10.json");
        String regionBefore = Files.readString(regionFile), npcsBefore = Files.readString(npcFile);
        doc = result(ask(from, to, "world.document", Map.of()));
        check(
                "nothing to undo before an edit",
                Boolean.FALSE.equals(doc.get("canUndo")) && Boolean.FALSE.equals(doc.get("dirty")));

        // Blocked, on one tile and then off again.
        Map<String, Object> r = edit(from, to, Map.of("op", "blocked", "refs", List.of("t:1:1:0")));
        same(
                "a click with Toggle blocked blocks an open tile",
                List.of(2L, 0L, 0L, 0L),
                doc.get("blocked"));
        check(
                "which is unsaved work, and can be undone",
                Boolean.TRUE.equals(doc.get("dirty")) && Boolean.TRUE.equals(doc.get("canUndo")));
        check("and says what it did", String.valueOf(r.get("said")).contains("Blocked 1 tile"));
        same("Undo is named after it", r.get("said"), doc.get("undoSaid"));
        edit(from, to, Map.of("op", "blocked", "refs", List.of("t:1:1:0")));
        same("and again unblocks it", List.of(1L, 0L, 0L, 0L), doc.get("blocked"));
        check(
                "back as it is on disk, nothing is unsaved - Save has nothing to write",
                Boolean.FALSE.equals(doc.get("dirty")) && Json.list(doc, "changed").isEmpty());
        Map<String, Object> stale =
                new java.util.LinkedHashMap<>(
                        Map.of("op", "blocked", "refs", List.of("t:1:1:0"), "plane", 0));
        stale.put("version", ((Number) doc.get("version")).intValue() - 1);
        check(
                "an edit made against an older document is refused",
                error(ask(from, to, "world.edit", stale)).contains("changed while"));
        Map<String, Object> nothing =
                edit(from, to, Map.of("op", "blocked", "refs", List.of("t:6:6:0"), "value", true));
        check(
                "an edit that changes nothing says so",
                Boolean.TRUE.equals(nothing.get("unchanged")));

        // Movement from the sidebar covers an object's whole footprint.
        edit(from, to, Map.of("op", "movement", "ref", "o:5:5:0:0", "blocked", true));
        int[] flags = ints((String) tilesOf(from, to, 0).get("flags"));
        check(
                "Movement on the crate blocks both its tiles, turned with it",
                (flags[5 * 64 + 5] & 1) != 0
                        && (flags[5 * 64 + 6] & 1) != 0
                        && (flags[6 * 64 + 5] & 1) == 0);

        // With several tiles selected, the sidebar's Movement is all of them - both ways.
        List<Object> row = List.of("t:50:50:0", "t:51:50:0", "t:52:50:0");
        Map<String, Object> choice = movementChoice(inspect(from, to, row));
        check(
                "over a selection the Movement switch has no tile of its own",
                choice != null && choice.get("ref") == null);
        same("and with nothing under it blocked it says walkable", "walkable", choice.get("value"));
        r = edit(from, to, Map.of("op", "movement", "refs", row, "blocked", true));
        flags = ints((String) tilesOf(from, to, 0).get("flags"));
        check(
                "Blocked over three selected tiles blocks all three, not just the last one picked",
                (flags[50 * 64 + 50] & 1) != 0
                        && (flags[51 * 64 + 50] & 1) != 0
                        && (flags[52 * 64 + 50] & 1) != 0);
        check("and says so", String.valueOf(r.get("said")).contains("Blocked 3 tiles"));
        same(
                "the switch then says blocked",
                "blocked",
                movementChoice(inspect(from, to, row)).get("value"));
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "movement",
                        "refs",
                        List.of("t:50:50:0", "t:51:50:0"),
                        "blocked",
                        false));
        check(
                "with some blocked and some not, it shows neither",
                movementChoice(inspect(from, to, row)).get("value") == null);
        edit(from, to, Map.of("op", "movement", "refs", row, "blocked", false));
        flags = ints((String) tilesOf(from, to, 0).get("flags"));
        check(
                "Walkable over the selection opens every tile in it",
                (flags[50 * 64 + 50] & 1) == 0
                        && (flags[51 * 64 + 50] & 1) == 0
                        && (flags[52 * 64 + 50] & 1) == 0);
        same(
                "a single tile's switch is still that tile's",
                "t:52:50:0",
                movementChoice(inspect(from, to, List.of("t:52:50:0"))).get("ref"));

        // Dragging it carries its collision along - but not off a tile something else still stands
        // on.
        r = edit(from, to, Map.of("op", "moveObject", "ref", "o:5:5:0:0", "x", 10, "y", 10));
        Map<String, Object> t0 = tilesOf(from, to, 0);
        flags = ints((String) t0.get("flags"));
        check(
                "a dragged object lands on the tile it was dropped on",
                objectAt(t0, 10, 10, 2) != null && objectAt(t0, 5, 5, 2) == null);
        check("and stays selected there", String.valueOf(selected(r)).startsWith("o:10:10:0"));
        check(
                "its blocked tiles go with it",
                (flags[10 * 64 + 10] & 1) != 0
                        && (flags[10 * 64 + 11] & 1) != 0
                        && (flags[5 * 64 + 6] & 1) == 0);
        check(
                "except where something else still stands - the mud patch keeps its tile blocked",
                (flags[5 * 64 + 5] & 1) != 0);
        r = edit(from, to, Map.of("op", "moveObject", "ref", selected(r), "x", 7, "y", 7));
        check(
                "dropped on a bridged column from the ground it keeps its plane - one the column"
                        + " draws",
                objectAt(tilesOf(from, to, 0), 7, 7, 2) != null
                        && String.valueOf(selected(r)).startsWith("o:7:7:0"));
        Map<String, Object> offDeck =
                edit(from, to, Map.of("op", "moveObject", "ref", "o:7:7:1:0", "x", 15, "y", 15));
        check(
                "carried off a bridge deck onto plain ground it lands on the plane that ground is"
                        + " drawn from",
                objectAt(tilesOf(from, to, 0), 15, 15, 4) != null
                        && String.valueOf(selected(offDeck)).startsWith("o:15:15:0"));
        r =
                edit(
                        from,
                        to,
                        Map.of("op", "moveObject", "ref", selected(r), "x", 12, "y", 12, "z", 0));
        check(
                "Move to... puts it exactly where it is told",
                objectAt(tilesOf(from, to, 0), 12, 12, 2) != null);
        String crate = selected(r);
        check(
                "moving it where it already is changes nothing",
                Boolean.TRUE.equals(
                        edit(
                                        from,
                                        to,
                                        Map.of(
                                                "op",
                                                "moveObject",
                                                "ref",
                                                crate,
                                                "x",
                                                12,
                                                "y",
                                                12,
                                                "z",
                                                0))
                                .get("unchanged")));

        // Turning.
        edit(from, to, Map.of("op", "rotate", "refs", List.of(crate)));
        same(
                "Rotate turns it a quarter",
                2L,
                num(objectAt(tilesOf(from, to, 0), 12, 12, 2), "rot"));
        edit(from, to, Map.of("op", "rotate", "refs", List.of(crate), "rotation", 0));
        same(
                "and the sidebar's Rotation sets it outright",
                0L,
                num(objectAt(tilesOf(from, to, 0), 12, 12, 2), "rot"));

        // Undo and redo walk the whole history.
        int steps = 0;
        while (Boolean.TRUE.equals(doc.get("canUndo"))) {
            doc =
                    (Map<String, Object>)
                            result(ask(from, to, "world.undo", Map.of())).get("document");
            steps++;
        }
        check(
                "undoing everything puts the crate back",
                objectAt(tilesOf(from, to, 0), 5, 5, 2) != null);
        same("one undo step per edit that changed something", 12, steps);
        same("and the collision", List.of(1L, 0L, 0L, 0L), doc.get("blocked"));
        check(
                "with nothing left, Undo is refused with a reason",
                error(ask(from, to, "world.undo", Map.of())).contains("Nothing to undo"));
        check(
                "and Redo is named after the edit it would put back",
                String.valueOf(doc.get("redoSaid")).contains("Blocked 1 tile"));
        Map<String, Object> redone = result(ask(from, to, "world.redo", Map.of()));
        doc = (Map<String, Object>) redone.get("document");
        same("redo puts the first edit back", List.of(2L, 0L, 0L, 0L), doc.get("blocked"));
        check(
                "saying which",
                String.valueOf(redone.get("said")).startsWith("Redone: Blocked 1 tile")
                        && String.valueOf(doc.get("undoSaid")).contains("Blocked 1 tile"));

        // Placing.
        r = edit(from, to, Map.of("op", "add", "kind", "object", "id", 1, "x", 20, "y", 20));
        Map<String, Object> placed = objectAt(tilesOf(from, to, 0), 20, 20, 1);
        check(
                "an object goes down as scenery at rotation 0, selected",
                placed != null
                        && num(placed, "type") == 10
                        && num(placed, "rot") == 0
                        && String.valueOf(selected(r)).startsWith("o:20:20:0"));
        String wall = selected(r);
        r = edit(from, to, Map.of("op", "add", "kind", "npc", "id", 1, "x", 21, "y", 21));
        String npcAdded = selected(r);
        check(
                "an npc goes into the region's spawn file, named from its definition",
                npcAdded != null
                        && npcAdded.startsWith("n:")
                        && Json.list(tilesOf(from, to, 0), "npcs").stream()
                                .anyMatch(o ->
                                        num((Map<String, Object>) o, "x") == 21
                                                && "Test guard"
                                                        .equals(
                                                                ((Map<String, Object>) o)
                                                                        .get("name"))));
        r = edit(from, to, Map.of("op", "add", "kind", "item", "id", 10, "x", 22, "y", 22));
        String itemAdded = selected(r);
        check(
                "an item too",
                itemAdded != null && Json.list(tilesOf(from, to, 0), "items").size() == 2);
        same("nothing is written until Save", npcsBefore, Files.readString(npcFile));

        // Moving spawns.
        r = edit(from, to, Map.of("op", "moveNpc", "ref", npcAdded, "x", 23, "y", 24));
        check(
                "a dragged npc lands on the tile",
                anyAt(Json.list(tilesOf(from, to, 0), "npcs"), 23, 24));
        npcAdded = selected(r);
        r =
                edit(
                        from,
                        to,
                        Map.of(
                                "op", "moveNpc", "ref", npcAdded, "x", BASE + 25, "y", BASE + 25,
                                "z", 0, "world", true));
        npcAdded = selected(r);
        // A drag changes the spawn's numbers, and its file's text only when saved;
        // undoing the second drag must not take the first one back with it.
        result(ask(from, to, "world.undo", Map.of()));
        check(
                "undoing the second npc move keeps the first",
                anyAt(Json.list(tilesOf(from, to, 0), "npcs"), 23, 24));
        r = result(ask(from, to, "world.redo", Map.of()));
        doc = (Map<String, Object>) r.get("document");
        Map<String, Object> fields =
                result(ask(from, to, "world.spawnFields", Map.of("ref", npcAdded)));
        same(
                "Relocate takes world coordinates",
                List.of((long) BASE + 25, (long) BASE + 25),
                List.of(fields.get("x"), fields.get("y")));
        r = edit(from, to, Map.of("op", "moveItem", "ref", itemAdded, "x", 26, "y", 26));
        itemAdded = selected(r);
        check(
                "a dragged item lands on the tile",
                anyAt(Json.list(tilesOf(from, to, 0), "items"), 26, 26));

        // A group moves as one, or not at all.
        check(
                "a group that would leave the region is refused whole",
                editError(
                                from,
                                to,
                                Map.of(
                                        "op",
                                        "moveGroup",
                                        "refs",
                                        List.of(wall, npcAdded, itemAdded),
                                        "dx",
                                        50,
                                        "dy",
                                        0))
                        .contains("off the region"));
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "moveGroup",
                        "refs",
                        List.of(wall, npcAdded, itemAdded),
                        "dx",
                        1,
                        "dy",
                        2));
        Map<String, Object> moved = tilesOf(from, to, 0);
        check(
                "a group moves every member by the tiles the pointer travelled",
                objectAt(moved, 21, 22, 1) != null
                        && anyAt(Json.list(moved, "items"), 27, 28)
                        && anyAt(Json.list(moved, "npcs"), 26, 27));

        // A minimap icon, dragged by its picture: refused onto another ground decoration.
        edit(from, to, Map.of("op", "add", "kind", "object", "id", 3, "x", 30, "y", 30));
        String blocker = "o:30:30:0:0";
        check(
                "an added object is placed as scenery, so it holds no decoration slot",
                num(objectAt(tilesOf(from, to, 0), 30, 30, 3), "type") == 10);
        edit(from, to, Map.of("op", "moveIcon", "ref", "o:5:5:0:1", "x", 4, "y", 3));
        check("an icon moves onto a free tile", objectAt(tilesOf(from, to, 0), 4, 3, 3) != null);

        // An icon added by its picture, and one duplicated.
        String added = selected(edit(from, to, Map.of("op", "addIcon", "id", 3, "x", 31, "y", 31)));
        check(
                "an added icon stands as a ground decoration, selected",
                "o:31:31:0:0".equals(added)
                        && num(objectAt(tilesOf(from, to, 0), 31, 31, 3), "type") == 22);
        check(
                "a second on the same tile is refused, as a tile holds one ground decoration",
                editError(from, to, Map.of("op", "addIcon", "id", 3, "x", 31, "y", 31))
                        .contains("one ground decoration"));
        check(
                "an object with no icon is not added as one",
                editError(from, to, Map.of("op", "addIcon", "id", 2, "x", 32, "y", 32))
                        .contains("puts no icon"));
        int iconsBefore = Json.list(tilesOf(from, to, 0), "icons").size();
        String iconCopy = selected(edit(from, to, Map.of("op", "duplicateIcon", "ref", added)));
        check(
                "Duplicate icon puts a copy on the nearest tile free of ground decorations,"
                    + " selected",
                Json.list(tilesOf(from, to, 0), "icons").size() == iconsBefore + 1
                        && iconCopy != null
                        && iconCopy.startsWith("o:30:30:0:"));
        check(
                "a tile that is not an icon is not duplicated as one",
                editError(from, to, Map.of("op", "duplicateIcon", "ref", "t:31:31:0"))
                        .contains("minimap icon"));
        for (int undo = 0; undo < 2; undo++)
            doc =
                    (Map<String, Object>)
                            result(ask(from, to, "world.undo", Map.of())).get("document");
        edit(from, to, Map.of("op", "remove", "refs", List.of(blocker)));

        // Removing, duplicating, a spawn's own settings.
        String copyOf =
                selected(
                        edit(
                                from,
                                to,
                                Map.of(
                                        "op",
                                        "duplicateNpc",
                                        "ref",
                                        npcSpawnRef(from, to, 26, 27))));
        check(
                "Duplicate makes a second spawn and selects it",
                copyOf != null && Json.list(tilesOf(from, to, 0), "npcs").size() == 3);
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "npcFields",
                        "ref",
                        copyOf,
                        "fields",
                        Map.of("direction", "NORTH", "walkRange", "3", "world", "")));
        fields =
                result(
                        ask(
                                from,
                                to,
                                "world.spawnFields",
                                Map.of("ref", npcSpawnRef(from, to, -1, -1))));
        check(
                "a spawn's direction and walk range are written into its entry",
                "NORTH".equals(fields.get("direction")) && "3".equals(fields.get("walkRange")));

        // Copy and paste: the copy faces the same way, walks as far and spawns on the same world.
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "npcFields",
                        "ref",
                        npcSpawnRef(from, to, -1, -1),
                        "fields",
                        Map.of("direction", "WEST", "walkRange", "5", "world", "2")));
        result(
                ask(
                        from,
                        to,
                        "world.copy",
                        Map.of("plane", 0, "refs", List.of(npcSpawnRef(from, to, -1, -1)))));
        String pastedNpc =
                selected(edit(from, to, Map.of("op", "paste", "refs", List.of("t:45:45:0"))));
        check(
                "a pasted npc lands where it is pasted, and is selected",
                pastedNpc != null && anyAt(Json.list(tilesOf(from, to, 0), "npcs"), 45, 45));
        Map<String, Object> pastedFields =
                result(ask(from, to, "world.spawnFields", Map.of("ref", pastedNpc)));
        check(
                "with the direction, walk range and world of the one copied, not the defaults",
                "WEST".equals(pastedFields.get("direction"))
                        && "5".equals(pastedFields.get("walkRange"))
                        && "2".equals(pastedFields.get("world")));
        edit(from, to, Map.of("op", "remove", "refs", List.of(pastedNpc)));
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "remove",
                        "refs",
                        List.of(npcSpawnRef(from, to, -1, -1), "o:21:22:0:0")));
        Map<String, Object> after = tilesOf(from, to, 0);
        check(
                "Remove takes every selected thing",
                objectAt(after, 21, 22, 1) == null && Json.list(after, "npcs").size() == 2);
        check(
                "a reference to something gone is refused, not guessed at",
                editError(from, to, Map.of("op", "rotate", "refs", List.of("o:21:22:0:0")))
                        .contains("Select an object first"));

        // The clipboard: a tile's floor and the object on it, pasted elsewhere.
        Map<String, Object> copied =
                result(
                        ask(
                                from,
                                to,
                                "world.copy",
                                Map.of("plane", 0, "refs", List.of("t:5:5:0", "o:5:5:0:0"))));
        check(
                "Copy says what it took",
                String.valueOf(copied.get("said")).contains("1 object and 1 tile"));
        doc = (Map<String, Object>) copied.get("document");
        same(
                "and the document knows the clipboard holds it",
                "1 object and 1 tile",
                doc.get("clip"));
        edit(from, to, Map.of("op", "paste", "refs", List.of("t:40:40:0")));
        Map<String, Object> pasted = tilesOf(from, to, 0);
        check("Paste puts the object down where it is pasted", objectAt(pasted, 40, 40, 2) != null);
        check("and the floor with it", ints((String) pasted.get("underlay"))[40 * 64 + 40] == 1);
        edit(from, to, Map.of("op", "cut", "refs", List.of("o:40:40:0:0")));
        check(
                "Cut takes the object away and holds it",
                objectAt(tilesOf(from, to, 0), 40, 40, 2) == null
                        && "1 object".equals(doc.get("clip")));
        // The paste preview's footprint: each tile from the anchor, the last picked - here the west
        // end.
        doc =
                (Map<String, Object>)
                        result(
                                        ask(
                                                from,
                                                to,
                                                "world.copy",
                                                Map.of(
                                                        "plane",
                                                        0,
                                                        "refs",
                                                        List.of(
                                                                "t:7:5:0",
                                                                "t:6:5:0",
                                                                "t:5:5:0",
                                                                "o:5:5:0:0"))))
                                .get("document");
        same(
                "the document gives the clipboard's footprint from the anchor, the object as big as"
                        + " it stands",
                "[[2, 0, 1, 1], [1, 0, 1, 1], [0, 0, 1, 1], [0, 0, 1, 2]]",
                String.valueOf(doc.get("clipShape")));

        // Heights.
        Map<String, Object> hs =
                edit(
                        from,
                        to,
                        Map.of(
                                "op",
                                "heights",
                                "refs",
                                List.of("t:2:2:0"),
                                "rule",
                                "nudge",
                                "steps",
                                1));
        check(
                "a nudge raises the stored height a step",
                ints((String) tilesOf(from, to, 0).get("height"))[2 * 64 + 2] == 11
                        && String.valueOf(hs.get("said")).contains("Raise: 1 tile"));
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "heights",
                        "refs",
                        List.of("t:2:2:0", "t:3:3:0", "t:5:5:0"),
                        "rule",
                        "level"));
        int[] height = ints((String) tilesOf(from, to, 0).get("height"));
        check(
                "Level brings the selection to the anchor - the last one picked",
                height[2 * 64 + 2] == 20 && height[3 * 64 + 3] == 20);
        edit(
                from,
                to,
                Map.of("op", "heights", "refs", List.of("t:2:2:0"), "rule", "set", "value", 0));
        check(
                "Set height puts a tile where it is told - a stored 0",
                ints((String) tilesOf(from, to, 0).get("height"))[2 * 64 + 2] == 0);
        Map<String, Object> plan =
                result(
                        ask(
                                from,
                                to,
                                "world.rampPlan",
                                Map.of("plane", 0, "refs", List.of("t:10:1:0", "t:10:4:0"))));
        same("a ramp up a column runs north by default", "NORTH", plan.get("guess"));
        edit(
                from,
                to,
                Map.of(
                        "op",
                        "heights",
                        "refs",
                        List.of("t:10:1:0", "t:10:4:0"),
                        "rule",
                        "ramp",
                        "dir",
                        "NORTH",
                        "bottom",
                        0,
                        "top",
                        160));
        height = ints((String) tilesOf(from, to, 0).get("height"));
        check(
                "Ramp climbs evenly, a corner at a time",
                height[10 * 64 + 1] < height[10 * 64 + 2]
                        && height[10 * 64 + 2] < height[10 * 64 + 3]
                        && height[10 * 64 + 3] < height[10 * 64 + 4]
                        && height[10 * 64 + 4] < height[10 * 64 + 5]);
        check(
                "and the column east of it holds its far corners",
                height[11 * 64 + 5] == height[10 * 64 + 5]);
        edit(from, to, Map.of("op", "bridge", "refs", List.of("t:8:8:0")));
        check(
                "Bridge flags the column",
                (ints((String) tilesOf(from, to, 0).get("flags"))[8 * 64 + 8] & 2) != 0);

        // Right-click options: a cache patch, written at once.
        Map<String, Object> opts =
                result(ask(from, to, "world.options", Map.of("kind", "object", "id", 2)));
        same(
                "an object's options, five slots",
                List.of("Search", "", "", "", ""),
                opts.get("slots"));
        Map<String, Object> wrote =
                result(
                        ask(
                                from,
                                to,
                                "world.setOptions",
                                Map.of(
                                        "kind",
                                        "object",
                                        "id",
                                        2,
                                        "options",
                                        List.of("Search", "Kick", "", "", ""))));
        check(
                "changing them writes a patch into the patch layer",
                String.valueOf(wrote.get("said")).contains("2.toml")
                        && Files.isRegularFile(toml.resolve("1_patches/object/2.toml")));
        same(
                "which reads back",
                List.of("Search", "Kick", "", "", ""),
                result(ask(from, to, "world.options", Map.of("kind", "object", "id", 2)))
                        .get("slots"));
        doc = result(ask(from, to, "world.document", Map.of()));

        // Linking an icon to what it marks, and bringing it back when it wanders.
        Map<String, Object> owner =
                result(
                        ask(
                                from,
                                to,
                                "world.iconOwner",
                                Map.of("ref", "o:4:3:0:0", "kind", "object")));
        same(
                "linking offers something named nearby that is not itself an icon - the wall",
                1L,
                num(owner, "suggested"));
        Map<String, Object> linked =
                result(
                        ask(
                                from,
                                to,
                                "world.link",
                                Map.of("ref", "o:4:3:0:0", "kind", "object", "owner", 2)));
        doc = (Map<String, Object>) linked.get("document");
        check(
                "the link is kept beside the app's data, not in the cache",
                Files.walk(dir.resolve("home"))
                        .anyMatch(f -> f.getFileName().toString().startsWith("mapicons-")));
        check("an icon near its owner is not adrift", Boolean.FALSE.equals(linked.get("adrift")));
        edit(from, to, Map.of("op", "moveIcon", "ref", "o:4:3:0:0", "x", 50, "y", 50));
        Map<String, Object> icon =
                (Map<String, Object>)
                        Json.list(tilesOf(from, to, 0), "icons").stream()
                                .filter(o -> num((Map<String, Object>) o, "x") == 50)
                                .findFirst()
                                .orElse(null);
        check(
                "one moved away from its owner is drawn adrift",
                icon != null && Boolean.TRUE.equals(icon.get("adrift")));
        Map<String, Object> save = result(ask(from, to, "world.save", Map.of()));
        check(
                "Save asks about an icon standing away from what it marks, and writes nothing yet",
                "strays".equals(save.get("ask"))
                        && regionBefore.equals(Files.readString(regionFile)));
        edit(from, to, Map.of("op", "bringIcon", "ref", "o:50:50:0:0"));
        check(
                "bringing it over puts it on its owner's own tile",
                objectAt(tilesOf(from, to, 0), 5, 5, 3) != null);

        // A tile holding two ground decorations: asked about, saved anyway.
        result(ask(from, to, "world.copy", Map.of("plane", 0, "refs", List.of("o:5:5:0:1"))));
        edit(from, to, Map.of("op", "paste", "refs", List.of("t:5:5:0")));
        save = result(ask(from, to, "world.save", Map.of()));
        check(
                "Save asks first about a tile the client cannot load",
                "slots".equals(save.get("ask"))
                        && String.valueOf(save.get("clashes")).contains("ground decoration"));
        save = result(ask(from, to, "world.save", Map.of("slotsOk", true, "straysOk", true)));
        doc = (Map<String, Object>) save.get("document");
        check(
                "saved anyway, it says what it wrote",
                Boolean.TRUE.equals(save.get("saved"))
                        && String.valueOf(save.get("said")).contains("spawn file"));
        check("and is no longer unsaved", Boolean.FALSE.equals(doc.get("dirty")));
        RegionToml onDisk = RegionToml.parse(Files.readString(regionFile).replace("\r\n", "\n"));
        check(
                "the region on disk is the one edited",
                onDisk.bridge(8, 8)
                        && onDisk.blocked(1, 1, 0)
                        && onDisk.peek(5, 5, 0).objects.stream().filter(l -> l.id == 3).count()
                                == 2);
        check(
                "the spawn files too",
                Files.readString(npcFile).contains(String.valueOf(BASE + 26))
                        && Files.readString(itemFile).contains(String.valueOf(BASE + 27)));

        // Unsaved work let go.
        edit(from, to, Map.of("op", "blocked", "refs", List.of("t:0:0:0")));
        doc = result(ask(from, to, "world.discard", Map.of()));
        check(
                "Don't save reads the region back from disk",
                Boolean.FALSE.equals(doc.get("dirty"))
                        && Boolean.FALSE.equals(doc.get("canUndo"))
                        && (ints((String) tilesOf(from, to, 0).get("flags"))[0] & 1) == 0);
        check(
                "verifying with no packed cache says where it looked",
                error(ask(from, to, "world.verify", Map.of())).contains("main_file_cache.dat2"));
        Map<String, Object> unlinked =
                result(ask(from, to, "world.unlink", Map.of("ref", "o:5:5:0:1")));
        check(
                "and an icon can be let go of its owner",
                String.valueOf(unlinked.get("said")).contains("no longer linked"));
    }

    /** The spawn standing on a tile, or the last spawn listed when x is -1. */
    @SuppressWarnings("unchecked")
    private static String npcSpawnRef(BufferedReader from, BufferedWriter to, int x, int y)
            throws Exception {
        Map<String, Object> want = null;
        for (Object o : Json.list(tilesOf(from, to, 0), "npcs")) {
            Map<String, Object> n = (Map<String, Object>) o;
            if (x < 0 || (num(n, "x") == x && num(n, "y") == y)) want = n;
        }
        if (want == null) return null;
        Map<String, Object> seen =
                inspect(from, to, List.of("t:" + num(want, "x") + ":" + num(want, "y") + ":0"));
        for (Object s : Json.list(seen, "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) s).get("items")) {
                Map<String, Object> m = (Map<String, Object>) it;
                if ("thing".equals(m.get("t")) && "npc".equals(m.get("kind")))
                    return (String) m.get("ref");
            }
        }
        return null;
    }

    // --- meshes
    // ------------------------------------------------------------------------------------

    /** A captured part, read back from the file the engine wrote for the page. */
    private record Mesh(String token, int vertices, byte[] bytes) {
        private ByteBuffer buffer() {
            return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        List<Integer> ids() {
            List<Integer> out = new ArrayList<>();
            if (bytes == null) return out;
            ByteBuffer b = buffer();
            for (int v = 0; v < vertices; v += 3) {
                int id = b.getInt(v * STRIDE + 44);
                if (!out.contains(id)) out.add(id);
            }
            return out;
        }

        List<Integer> kinds() {
            List<Integer> out = new ArrayList<>();
            if (bytes == null) return out;
            ByteBuffer b = buffer();
            for (int v = 0; v < vertices; v++) {
                int kind = b.getInt(v * STRIDE + 32);
                if (!out.contains(kind)) out.add(kind);
            }
            return out;
        }

        boolean inRegion() {
            if (bytes == null) return true;
            ByteBuffer b = buffer();
            for (int v = 0; v < vertices; v++) {
                float x = b.getFloat(v * STRIDE), z = b.getFloat(v * STRIDE + 8);
                if (Math.abs(x) > 4096 + 256 || Math.abs(z) > 4096 + 256) return false;
            }
            return true;
        }
    }

    private static Mesh mesh(
            BufferedReader from,
            BufferedWriter to,
            Path blobs,
            int plane,
            String part,
            boolean roofs)
            throws Exception {
        Map<String, Object> m =
                result(
                        ask(
                                from,
                                to,
                                "world.mesh",
                                Map.of("plane", plane, "part", part, "roofs", roofs)));
        String token = (String) m.get("token");
        byte[] bytes = token == null ? null : Files.readAllBytes(blobs.resolve(token + ".bin"));
        return new Mesh(token, (int) num(m, "vertices"), bytes);
    }

    /** A part of a region shown alongside, {dx, dy}. */
    private static Mesh mesh(
            BufferedReader from,
            BufferedWriter to,
            Path blobs,
            int plane,
            String part,
            boolean roofs,
            List<Integer> beside)
            throws Exception {
        Map<String, Object> m =
                result(
                        ask(
                                from,
                                to,
                                "world.mesh",
                                Map.of(
                                        "plane", plane, "part", part, "roofs", roofs, "beside",
                                        beside)));
        String token = (String) m.get("token");
        byte[] bytes = token == null ? null : Files.readAllBytes(blobs.resolve(token + ".bin"));
        return new Mesh(token, (int) num(m, "vertices"), bytes);
    }

    private static Map<String, Object> pick(
            BufferedReader from, BufferedWriter to, int id, boolean roofs) {
        try {
            return result(
                    ask(from, to, "world.pick", Map.of("plane", 0, "roofs", roofs, "id", id)));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Map<String, Object> inspect(
            BufferedReader from, BufferedWriter to, List<Object> refs) throws Exception {
        return result(
                ask(from, to, "world.inspect", Map.of("plane", 0, "roofs", false, "refs", refs)));
    }

    @SuppressWarnings("unchecked")
    /** The sidebar's Movement switch, or null when it is not there. */
    private static Map<String, Object> movementChoice(Map<String, Object> inspected) {
        for (Object sec : Json.list(inspected, "sections")) {
            for (Object it : (List<Object>) ((Map<String, Object>) sec).get("items")) {
                Map<String, Object> m = (Map<String, Object>) it;
                if ("choice".equals(m.get("t")) && "movement".equals(m.get("key"))) return m;
            }
        }
        return null;
    }

    private static List<String> titles(Map<String, Object> inspected) {
        List<String> out = new ArrayList<>();
        for (Object s : Json.list(inspected, "sections"))
            out.add((String) ((Map<String, Object>) s).get("title"));
        return out;
    }

    /** A section's subtitle, rows, notes and headings as one line of text. */
    @SuppressWarnings("unchecked")
    private static String text(Map<String, Object> inspected, String title) {
        StringBuilder out = new StringBuilder();
        for (Object s : Json.list(inspected, "sections")) {
            Map<String, Object> sec = (Map<String, Object>) s;
            if (!title.equals(sec.get("title"))) continue;
            if (sec.get("sub") != null) out.append(sec.get("sub")).append(' ');
            for (Object o : (List<Object>) sec.get("items")) {
                Map<String, Object> it = (Map<String, Object>) o;
                for (String k : List.of("label", "value", "text")) {
                    if (it.get(k) != null) out.append(it.get(k)).append(' ');
                }
            }
        }
        return out.toString().trim();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> find(List<Object> objects, int x, int y, int id) {
        for (Object o : objects) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (num(m, "x") == x && num(m, "y") == y && num(m, "id") == id) return m;
        }
        return null;
    }

    // --- the cache
    // ---------------------------------------------------------------------------------

    private static void makeCache(Path toml, Path data) throws Exception {
        Path stock = toml.resolve("0_jagex"), patch = toml.resolve("1_patches");
        Files.createDirectories(stock.resolve("model"));
        Files.write(stock.resolve("model/100.bin"), ModelEncoder.encode(pyramid()));
        Files.write(stock.resolve("model/101.bin"), ModelEncoder.encode(flat()));
        write(
                stock.resolve("object/1.toml"),
                "id = 1\nname = \"Test wall\"\nmodels = [[100, 0]]\n");
        write(
                stock.resolve("object/2.toml"),
                "id = 2\n"
                        + "name = \"Test crate\"\n"
                        + "size = [2, 1]\n"
                        + "actions = [\n"
                        + "    \"Search\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "]\n"
                        + "models = [[100, -1]]\n");
        write(
                stock.resolve("object/3.toml"),
                "id = 3\nname = \"Mud patch\"\nmodels = [[101, 22]]\nclip = 0\nmap_icon = 5\n");
        write(
                stock.resolve("object/4.toml"),
                "id = 4\nname = \"Deck crate\"\nmodels = [[100, -1]]\n");
        write(stock.resolve("object/5.toml"), "id = 5\nname = \"Roof\"\nmodels = [[101, 12]]\n");
        write(
                stock.resolve("npc/1.toml"),
                "id = 1\nname = \"Test guard\"\ncombat_level = 21\nmodels = [100]\n");
        write(
                stock.resolve("item/10.toml"),
                "id = 10\nname = \"Test gem\"\ninventory_model = 100\n");
        write(
                stock.resolve("tile/underlay.toml"),
                "0 = 1000000\n1 = " + 0x3A7A3A + "\n2 = " + 0x80602A + "\n");
        write(
                stock.resolve("tile/overlay.toml"),
                "0 = { primary = " + 0x3050A0 + " }\n1 = { primary = 0 }\n");

        // The stock copy is plain; the patch over it is the one opened.
        write(stock.resolve("region/10_10/region.toml"), "[0_0_0]\nheight = 5\n");
        // North of it, stock: ground and a crate, to be shown alongside.
        RegionToml north = RegionToml.parse("");
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                RegionToml.Tile t = north.tile(x, y, 0);
                t.height = 10;
                t.attrUnderlay = 82 + 1;
            }
        }
        north.tile(3, 3, 0).objects.add(new RegionToml.Loc(2, 10 << 2));
        write(stock.resolve("region/10_11/region.toml"), north.serialize());
        RegionToml r = RegionToml.parse("");
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                RegionToml.Tile t = r.tile(x, y, 0);
                t.height = 10;
                t.attrUnderlay = 82 + 1;
            }
        }
        RegionToml.Tile raised = r.tile(5, 5, 0);
        raised.height = 20;
        raised.objects.add(new RegionToml.Loc(2, (10 << 2) | 1)); // crate, scenery, a quarter turn
        raised.objects.add(new RegionToml.Loc(3, 22 << 2)); // mud patch, a ground decoration
        r.tile(5, 4, 0).objects.add(new RegionToml.Loc(1, 0)); // a wall
        r.setBlocked(6, 6, 0, true);
        // A bridged column: its deck, with a crate on it, is stored on plane 1.
        r.setBridge(7, 7, true);
        RegionToml.Tile deck = r.tile(7, 7, 1);
        deck.height = 0;
        deck.attrUnderlay = 82 + 1;
        deck.objects.add(new RegionToml.Loc(4, 10 << 2));
        // A roof, up on plane 2 where nothing pulls it down without Roofs.
        r.tile(2, 2, 2).objects.add(new RegionToml.Loc(5, 12 << 2));
        write(patch.resolve("region/10_10/region.toml"), r.serialize());

        write(
                data.resolve("npcs/spawns/10_10.json"),
                "[\n  {\"name\": \"Guard\", \"id\": 1, \"x\": "
                        + (BASE + 5)
                        + ", \"y\": "
                        + (BASE + 6)
                        + ", \"z\": 0}\n]\n");
        write(
                data.resolve("items/spawns/10_10.json"),
                "[\n  {\"id\": 10, \"x\": "
                        + (BASE + 8)
                        + ", \"y\": "
                        + (BASE + 8)
                        + ", \"z\": 0}\n]\n");
    }

    /** Every file under a folder, by its bytes, so a write anywhere shows. */
    private static Map<String, String> fingerprint(Path root) throws Exception {
        Map<String, String> out = new TreeMap<>();
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (Stream<Path> all = Files.walk(root)) {
            for (Path p : (Iterable<Path>) all.filter(Files::isRegularFile)::iterator) {
                out.put(
                        root.relativize(p).toString(),
                        HexFormat.of().formatHex(sha.digest(Files.readAllBytes(p))));
            }
        }
        return out;
    }

    private static void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static ModelDefinition pyramid() {
        ModelDefinition m = new ModelDefinition();
        m.id = 100;
        m.vertexCount = 5;
        m.vertexX = new int[] {-60, 60, 60, -60, 0};
        m.vertexY = new int[] {0, 0, 0, 0, -110};
        m.vertexZ = new int[] {-60, -60, 60, 60, 0};
        m.faceCount = 6;
        m.faceIndices1 = new int[] {0, 1, 2, 3, 0, 0};
        m.faceIndices2 = new int[] {1, 2, 3, 0, 2, 3};
        m.faceIndices3 = new int[] {4, 4, 4, 4, 1, 2};
        m.faceColors = new short[] {BLUE, RED, BLUE, RED, BLUE, BLUE};
        return m;
    }

    private static ModelDefinition flat() {
        ModelDefinition m = new ModelDefinition();
        m.id = 101;
        m.vertexCount = 4;
        m.vertexX = new int[] {-64, 64, 64, -64};
        m.vertexY = new int[] {0, 0, 0, 0};
        m.vertexZ = new int[] {-64, -64, 64, 64};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 0};
        m.faceIndices2 = new int[] {1, 2};
        m.faceIndices3 = new int[] {2, 3};
        m.faceColors = new short[] {RED, RED};
        return m;
    }

    // --- talking to the engine
    // ---------------------------------------------------------------------

    private static void useCache(BufferedReader from, BufferedWriter to, Path toml)
            throws Exception {
        Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
        settings.put("cache", toml.toString());
        settings.putIfAbsent("worlds", List.of());
        ask(from, to, "settings.save", settings);
    }

    private static int[] ints(String b64) {
        ByteBuffer b =
                ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[b.remaining() / 4];
        b.asIntBuffer().get(out);
        return out;
    }

    private static BufferedImage decode(String dataUri) throws Exception {
        return ImageIO.read(
                new ByteArrayInputStream(
                        Base64.getDecoder().decode(dataUri.substring(dataUri.indexOf(',') + 1))));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Map<String, Object> reply) {
        if (Json.str(reply, "error") != null) throw new AssertionError(Json.str(reply, "error"));
        return (Map<String, Object>) reply.get("result");
    }

    private static String error(Map<String, Object> reply) {
        return String.valueOf(Json.str(reply, "error"));
    }

    private static long num(Map<String, Object> m, String key) {
        Object o = m.get(key);
        return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ask(
            BufferedReader from, BufferedWriter to, String method, Map<String, Object> params)
            throws Exception {
        int id = nextId++;
        to.write(Json.write(Map.of("id", id, "method", method, "params", params)) + "\n");
        to.flush();
        while (true) {
            String line = from.readLine();
            if (line == null) throw new AssertionError("the engine went away during " + method);
            Map<String, Object> got = (Map<String, Object>) Json.parse(line);
            if (got.get("event") != null) continue;
            return got;
        }
    }
}
