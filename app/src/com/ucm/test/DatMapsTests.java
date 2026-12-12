package com.ucm.test;

import com.ucm.toml.DatMaps;
import com.ucm.toml.MapLibrary;
import com.ucm.toml.RegionToml;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Importing .dat map files, and the library they land in.
 *
 * <p>java -cp out com.ucm.test.DatMapsTests ["&lt;raw map dir&gt;" "&lt;cache toml root&gt;"]
 *
 * <p>The optional check is the one that matters most: a folder of raw {@code m48_54.dat} / {@code
 * l48_54.dat} pairs pulled out of the packed cache, decoded here, must come out as the exact text
 * of the project's own {@code 0_jagex} region.toml for the same region. Without it the round trips
 * below only prove this code agrees with itself.
 */
public final class DatMapsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        currentTerrainRoundTrips();
        legacyTerrainRoundTrips();
        objectsLandOnTheirTiles();
        nonsenseIsNotAMap();
        offsetNamesPairAndNameTheirRegion();
        consecutiveNamesPairOnlyWhenTheyAgree();
        labelsLoseTheirStrayNumbers();
        revision241TerrainIsTerrain();
        packsRoundTrip();
        aBrokenPackIsReportedNotImported();
        libraryPlacesAndKeepsWhatItReplaced();
        matchesTheProjectsOwnDump(
                args.length > 1 ? Path.of(args[0]) : null,
                args.length > 1 ? Path.of(args[1]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) {
            System.out.println("  SKIP " + s);
        }
        for (String f : failures) {
            System.out.println("  FAIL " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a region with one of everything --------------------------------------

    private static RegionToml sample() {
        RegionToml r = new RegionToml();
        RegionToml.Tile a = r.tile(3, 7, 0);
        a.height = 17;
        a.attrUnderlay = 129;
        a.attr = 51;
        RegionToml.Tile b = r.tile(10, 20, 0);
        b.attrOverlay = 6;
        b.overlay = 300; // over 255: only the current format holds it
        b.attrUnderlay = 90;
        RegionToml.Tile c = r.tile(63, 63, 1);
        c.height = 30;
        r.tile(5, 5, 0).objects.add(new RegionToml.Loc(1276, 10 << 2 | 1));
        r.tile(5, 5, 0).objects.add(new RegionToml.Loc(40000, 22 << 2));
        r.tile(40, 2, 2).objects.add(new RegionToml.Loc(1276, 0));
        return r;
    }

    private static void currentTerrainRoundTrips() {
        RegionToml want = sample();
        byte[] terrain = encodeTerrain(want, false);
        byte[] objects = encodeObjects(want);
        check(
                "current-format terrain is recognised",
                DatMaps.sniff(terrain) == DatMaps.Kind.TERRAIN);
        check("an object stream is recognised", DatMaps.sniff(objects) == DatMaps.Kind.LANDSCAPE);
        RegionToml got = decode(terrain, objects);
        check(
                "current format round-trips to the same region.toml",
                got.serialize().equals(want.serialize()));
    }

    private static void legacyTerrainRoundTrips() {
        RegionToml want = sample();
        want.tile(10, 20, 0).overlay = 200; // legacy overlays are one byte
        byte[] terrain = encodeTerrain(want, true);
        check(
                "legacy terrain is recognised",
                DatMaps.sniff(terrain) == DatMaps.Kind.TERRAIN_LEGACY);
        RegionToml got = decode(terrain, encodeObjects(want));
        check(
                "legacy format round-trips to the same region.toml",
                got.serialize().equals(want.serialize()));
    }

    private static void objectsLandOnTheirTiles() {
        RegionToml got = decode(encodeTerrain(new RegionToml(), false), encodeObjects(sample()));
        RegionToml.Tile t = got.peek(40, 2, 2);
        check(
                "an object keeps its tile and plane",
                t != null && t.objects.size() == 1 && t.objects.get(0).id == 1276);
        RegionToml.Tile two = got.peek(5, 5, 0);
        check(
                "two objects on one tile both arrive, type and rotation intact",
                two != null
                        && two.objects.size() == 2
                        && two.objects.get(0).type() == 10
                        && two.objects.get(0).rotation() == 1);
    }

    private static void nonsenseIsNotAMap() {
        byte[] junk = "not a map at all".getBytes(StandardCharsets.UTF_8);
        check("text is not taken for a map", DatMaps.sniff(junk) == DatMaps.Kind.UNKNOWN);
        byte[] cut = encodeTerrain(sample(), false);
        byte[] half = java.util.Arrays.copyOf(cut, cut.length / 2);
        check(
                "a truncated terrain file is refused, not half-read",
                DatMaps.sniff(half) != DatMaps.Kind.TERRAIN);
    }

    // --- revision 241 and map packs ----------------------------------------------

    private static void revision241TerrainIsTerrain() {
        byte[] tiles = encodeTerrain(sample(), false);
        byte[] rev241 = java.util.Arrays.copyOf(tiles, tiles.length + 1);
        check(
                "revision 241 terrain, with its trailing 0, is terrain",
                DatMaps.sniff(rev241) == DatMaps.Kind.TERRAIN);
        rev241[rev241.length - 1] = 7;
        check(
                "a stray byte that is not 0 is still refused",
                DatMaps.sniff(rev241) != DatMaps.Kind.TERRAIN);
    }

    private static void packsRoundTrip() throws Exception {
        RegionToml home = sample();
        RegionToml east = sample();
        east.tile(1, 1, 0).height = 99;
        east.tile(2, 2, 0).objects.add(new RegionToml.Loc(65004, 10 << 2 | 3));
        byte[] pack =
                com.ucm.toml.PackMaps.write(
                        List.of(
                                new com.ucm.toml.PackMaps.Region(48, 54, home),
                                new com.ucm.toml.PackMaps.Region(49, 54, east)));
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(pack);
        check(
                "a written pack is TPK1, as the server's own are",
                b.getInt() == 0x54504B31 && b.getInt() == 2);
        check(
                "the first region is named by its id, at 0,0 in the set",
                b.getInt() == 12342
                        && b.getInt() == 12342
                        && b.getInt() == 0
                        && b.getInt() == 0
                        && b.get() == 0);

        Path dir = Files.createTempDirectory("packmaps");
        Path file = dir.resolve("12342 home.pack");
        Files.write(file, pack);
        DatMaps.Result r = DatMaps.read(List.of(file));
        check(
                "a pack's regions all import, none skipped",
                r.maps.size() == 2 && r.skipped.isEmpty());
        DatMaps.Found first = r.maps.isEmpty() ? null : r.maps.get(0);
        check(
                "a pack's map is named after the file and its region",
                first != null && first.name.equals("home 48_54"));
        check(
                "a pack's map knows its region",
                first != null && first.regionX == 48 && first.regionY == 54);
        check(
                "a pack's first region decodes to the region it was written from",
                first != null && first.toRegion().serialize().equals(home.serialize()));
        check(
                "a pack's second region decodes to the region it was written from",
                r.maps.size() == 2
                        && r.maps.get(1).toRegion().serialize().equals(east.serialize()));
    }

    private static void aBrokenPackIsReportedNotImported() throws Exception {
        byte[] pack =
                com.ucm.toml.PackMaps.write(
                        List.of(new com.ucm.toml.PackMaps.Region(48, 54, sample())));
        Path dir = Files.createTempDirectory("packmaps");
        Path file = dir.resolve("cut.pack");
        Files.write(file, java.util.Arrays.copyOf(pack, pack.length - 10));
        DatMaps.Result r = DatMaps.read(List.of(file));
        check(
                "a cut-short pack imports nothing and says why",
                r.maps.isEmpty() && r.skipped.size() == 1);
    }

    // --- pairing ----------------------------------------------------------------

    private static void offsetNamesPairAndNameTheirRegion() throws Exception {
        RegionToml map = sample();
        Path dir = Files.createTempDirectory("datmaps");
        int region = (34 << 8) | 51;
        Files.write(dir.resolve(region + " priff dono.dat"), encodeTerrain(map, false));
        Files.write(
                dir.resolve((region + DatMaps.LANDSCAPE_OFFSET) + " priff dono.dat"),
                encodeObjects(map));
        DatMaps.Result r = DatMaps.read(List.of(dir));
        check(
                "an id + 2^24 landscape pairs with its terrain",
                r.maps.size() == 1
                        && r.maps.get(0).terrain != null
                        && r.maps.get(0).landscape != null);
        check(
                "that scheme names the region: 8755 is 34_51",
                r.maps.size() == 1 && r.maps.get(0).regionX == 34 && r.maps.get(0).regionY == 51);
        check(
                "and the map is called after it",
                r.maps.size() == 1 && r.maps.get(0).name.equals("priff dono 34_51"));
    }

    private static void consecutiveNamesPairOnlyWhenTheyAgree() throws Exception {
        RegionToml map = sample();
        Path dir = Files.createTempDirectory("datmaps");
        Files.write(dir.resolve("138 wilderness.dat"), encodeTerrain(map, false));
        Files.write(dir.resolve("139 wilderness.dat"), encodeObjects(map));
        Files.write(dir.resolve("500 castle.dat"), encodeTerrain(map, false));
        Files.write(dir.resolve("501 swamp.dat"), encodeObjects(map));
        DatMaps.Result r = DatMaps.read(List.of(dir));
        DatMaps.Found wild = find(r, "wilderness #138");
        DatMaps.Found castle = find(r, "castle #500");
        check(
                "consecutive files with the same name pair up",
                wild != null && wild.landscape != null && !wild.hasRegion());
        check(
                "consecutive files with different names do not",
                castle != null && castle.landscape == null);
        check(
                "the unpaired objects still import, labelled as such",
                find(r, "swamp #501 (objects only)") != null);
    }

    private static void labelsLoseTheirStrayNumbers() throws Exception {
        RegionToml map = sample();
        Path dir = Files.createTempDirectory("datmaps");
        Files.write(dir.resolve("0 skilling island.dat"), encodeTerrain(map, false));
        Files.write(dir.resolve("1 0 skilling island.dat"), encodeObjects(map));
        DatMaps.Result r = DatMaps.read(List.of(dir));
        check(
                "\"1 0 skilling island\" pairs with \"0 skilling island\"",
                r.maps.size() == 1 && r.maps.get(0).landscape != null);
    }

    // --- library ----------------------------------------------------------------

    private static void libraryPlacesAndKeepsWhatItReplaced() throws Exception {
        Path cache = Files.createTempDirectory("ucmcache");
        Path toml = cache.resolve("toml");
        Files.createDirectories(toml.resolve("0_jagex").resolve("region").resolve("50_50"));
        Files.writeString(
                toml.resolve("0_jagex/region/50_50/region.toml"), "[0_0_0]\nheight = 1\n");
        Path library = MapLibrary.root(toml);
        check(
                "the library sits beside the toml root, not inside it",
                library.equals(cache.resolve(MapLibrary.FOLDER)));

        Path dir = Files.createTempDirectory("datmaps");
        Files.write(dir.resolve("12850 test.dat"), encodeTerrain(sample(), false));
        Files.write(
                dir.resolve((12850 + DatMaps.LANDSCAPE_OFFSET) + " test.dat"),
                encodeObjects(sample()));
        MapLibrary.add(library, DatMaps.read(List.of(dir)).maps);
        List<MapLibrary.Entry> entries = MapLibrary.list(library);
        check(
                "an import lists",
                entries.size() == 1 && "50_50".equals(entries.get(0).suggestedRegion));
        MapLibrary.Entry e = entries.get(0);

        check(
                "placing over stock only is reported as such",
                MapLibrary.wouldReplace(toml, 50, 50) == MapLibrary.Replaces.STOCK);
        Path first = MapLibrary.place(toml, e, 50, 50);
        Path patch = toml.resolve("1_patches/region/50_50/region.toml");
        check(
                "placing writes the patch and backs up nothing",
                first == null && Files.readString(patch).equals(Files.readString(e.regionFile())));
        check(
                "the stock region is left alone",
                Files.readString(toml.resolve("0_jagex/region/50_50/region.toml"))
                        .equals("[0_0_0]\nheight = 1\n"));

        Files.writeString(patch, "[1_1_0]\nheight = 5\n");
        Path backup = MapLibrary.place(toml, e, 50, 50);
        check(
                "placing over a patch keeps the old one first",
                backup != null && Files.readString(backup).equals("[1_1_0]\nheight = 5\n"));
        check("and the backup never lists as a map", MapLibrary.list(library).size() == 1);
        check(
                "placements are recorded",
                MapLibrary.list(library).get(0).placedIn.equals("50_50, 50_50"));
    }

    // --- against the real thing -------------------------------------------------

    private static void matchesTheProjectsOwnDump(Path raw, Path tomlRoot) throws Exception {
        if (raw == null || !Files.isDirectory(raw) || tomlRoot == null) {
            skipped.add("no raw map folder given - not checked against the project's dump");
            return;
        }
        int regions = 0;
        try (var stream = Files.list(raw)) {
            for (Path m :
                    stream.filter(p -> p.getFileName().toString().matches("m\\d+_\\d+\\.dat"))
                            .toList()) {
                String name = m.getFileName().toString().substring(1).replace(".dat", "");
                Path l = raw.resolve("l" + name + ".dat");
                Path dumped =
                        tomlRoot.resolve("0_jagex/region").resolve(name).resolve("region.toml");
                if (!Files.isRegularFile(l) || !Files.isRegularFile(dumped)) {
                    continue;
                }
                String mine = decode(Files.readAllBytes(m), Files.readAllBytes(l)).serialize();
                String theirs = Files.readString(dumped).replace("\r\n", "\n");
                check(
                        "region " + name + " decodes to the dumped region.toml, byte for byte",
                        mine.equals(theirs));
                regions++;
            }
        }
        if (regions == 0) {
            skipped.add("no m/l pairs with a dumped region.toml in " + raw);
        }
    }

    // --- helpers ----------------------------------------------------------------

    private static RegionToml decode(byte[] terrain, byte[] objects) {
        try {
            Path dir = Files.createTempDirectory("datmaps");
            Files.write(dir.resolve("1 x.dat"), terrain);
            Files.write(dir.resolve((1 + DatMaps.LANDSCAPE_OFFSET) + " x.dat"), objects);
            return DatMaps.read(List.of(dir)).maps.get(0).toRegion();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static DatMaps.Found find(DatMaps.Result r, String name) {
        for (DatMaps.Found f : r.maps) {
            if (f.name.equals(name)) {
                return f;
            }
        }
        return null;
    }

    /** Terrain the way a cache writes it: overlay, settings, underlay, then height or end. */
    static byte[] encodeTerrain(RegionToml r, boolean legacy) {
        return DatMaps.encodeTerrain(r, legacy);
    }

    static byte[] encodeObjects(RegionToml r) {
        return DatMaps.encodeObjects(r);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failures.add(name);
        }
    }
}
