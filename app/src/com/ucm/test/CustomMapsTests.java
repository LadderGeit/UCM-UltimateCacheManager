package com.ucm.test;

import com.ucm.packed.CustomMaps;
import com.ucm.toml.DatMaps;
import com.ucm.toml.RegionToml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Saving World Editor regions into a server's customs/maps (CustomMaps).
 *
 * <p>java -cp out;..\lib\* com.ucm.test.CustomMapsTests ["&lt;server folder&gt;"]
 *
 * <p>The optional check is the one that proves the model: given a server folder (the server's own,
 * with customs/maps and the .data/cache/vanilla and client caches its last start built), every
 * region customs/maps touches is taken from the built client cache and saved, unchanged, into a
 * copy of customs/maps. If UCM works a region out as the server does, nothing is written. The cases
 * below cover what the real folder may not have: removals, packs of several regions, gzipped files,
 * refusals.
 */
public final class CustomMapsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    private static final int A = 50 << 8 | 50, B = 50 << 8 | 51;

    public static void main(String[] args) throws Exception {
        anUnchangedRegionWritesNothing();
        anObjectsOnlyEditWritesOneDat();
        aNewRegionWithBothHalvesIsAPack();
        aRegionInAPackOfSeveralStaysThereAndTheOthersKeepTheirBytes();
        objectsTheAdditionsAddAreLeftToThem();
        objectsTheRemovalsTakeAreKeptForThem();
        aNewObjectWhereARemovalPointsIsRefused();
        movingAnAddedObjectTakesItsLineAlong();
        deletingAnAddedObjectTakesItsLineOut();
        aGzippedFileStaysGzipped();
        aHalfInTwoFilesIsRefused();
        terrainUcmCannotReadIsNotSaved();
        theFolderIsTheServersOwn();
        realServer(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a small world --------------------------------------------------------------------

    /** Vanilla: two regions, a little terrain and a few objects each. */
    private static RegionToml vanillaRegion(int seed) {
        RegionToml r = new RegionToml();
        r.tile(3, 7, 0).height = 10 + seed;
        r.tile(4, 4, 0).attrUnderlay = 82 + seed;
        r.tile(10, 10, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        r.tile(12, 30, 0).objects.add(new RegionToml.Loc(1278 + seed, 10 << 2 | 1));
        r.tile(40, 40, 1).objects.add(new RegionToml.Loc(9000, 0));
        return r;
    }

    private static final Map<Integer, RegionToml> VANILLA =
            Map.of(A, vanillaRegion(0), B, vanillaRegion(1));

    private static byte[] terrain(RegionToml r) {
        byte[] t = DatMaps.encodeTerrain(r, false);
        return Arrays.copyOf(t, t.length + 1);
    }

    private static final CustomMaps.Vanilla VANILLA_SOURCE =
            id -> {
                RegionToml r = VANILLA.get(id);
                return r == null
                        ? new byte[2][]
                        : new byte[][] {terrain(r), DatMaps.encodeObjects(r)};
            };

    /** A copy, so an edit never touches the vanilla one. */
    private static RegionToml copy(RegionToml r) {
        return RegionToml.parse(r.serialize());
    }

    private static Path folder() throws Exception {
        Path d = Files.createTempDirectory("ucm-custommaps");
        d.toFile().deleteOnExit();
        return d;
    }

    private static List<String> names(Path folder) throws Exception {
        try (Stream<Path> s = Files.list(folder)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static CustomMaps.Result save(Path folder, int id, RegionToml r) throws Exception {
        return CustomMaps.save(folder, VANILLA_SOURCE, id >> 8, id & 0xFF, r);
    }

    /** The objects of a stream, as "id@x,y,z:attributes" sorted. */
    private static List<String> objects(byte[] stream) {
        RegionToml r = DatMaps.decode(null, stream);
        List<String> out = new ArrayList<>();
        for (int z = 0; z < 4; z++) {
            for (int x = 0; x < 64; x++) {
                for (int y = 0; y < 64; y++) {
                    RegionToml.Tile t = r.peek(x, y, z);
                    if (t != null)
                        for (RegionToml.Loc l : t.objects)
                            out.add(l.id + "@" + x + "," + y + "," + z + ":" + l.attributes);
                }
            }
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    // --- cases ----------------------------------------------------------------------------

    private static void anUnchangedRegionWritesNothing() throws Exception {
        Path f = folder();
        CustomMaps.Result r = save(f, A, copy(VANILLA.get(A)));
        check(
                "a region saved as vanilla has it writes nothing",
                r.written.isEmpty() && names(f).isEmpty());
    }

    private static void anObjectsOnlyEditWritesOneDat() throws Exception {
        Path f = folder();
        RegionToml edit = copy(VANILLA.get(A));
        edit.tile(20, 20, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        CustomMaps.Result r = save(f, A, edit);
        same(
                "an objects-only edit writes the objects half alone, named as the server's export"
                        + " names it",
                List.of((A + CustomMaps.OBJECTS_NAME_OFFSET) + " 50_50.dat"),
                names(f));
        check("and it is flagged as objects, not terrain", r.objects && !r.terrain);
        same(
                "and holds the edit's objects",
                objects(DatMaps.encodeObjects(edit)),
                objects(Files.readAllBytes(f.resolve(names(f).get(0)))));
        edit.tile(3, 7, 0).height = 99;
        save(f, A, edit);
        same(
                "a terrain edit next adds the terrain half beside it, with the same label",
                List.of(A + " 50_50.dat", (A + CustomMaps.OBJECTS_NAME_OFFSET) + " 50_50.dat"),
                names(f));
        byte[] t = Files.readAllBytes(f.resolve(A + " 50_50.dat"));
        check(
                "terrain is written as revision 241 stores it, ending in one 0 byte",
                t[t.length - 1] == 0 && Arrays.equals(t, terrain(edit)));
    }

    private static void aNewRegionWithBothHalvesIsAPack() throws Exception {
        Path f = folder();
        RegionToml edit = copy(VANILLA.get(A));
        edit.tile(1, 1, 0).height = 50;
        edit.tile(2, 2, 0).objects.add(new RegionToml.Loc(4000, 0));
        save(f, A, edit);
        same(
                "both halves of a region with no custom files go into one pack",
                List.of(A + " 50_50.pack"),
                names(f));
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(f.resolve(A + " 50_50.pack")));
        check("a TPK1 pack of one region", b.getInt() == 0x54504B31 && b.getInt() == 1);
    }

    private static void aRegionInAPackOfSeveralStaysThereAndTheOthersKeepTheirBytes()
            throws Exception {
        Path f = folder();
        // An RSPSi pack (no TPK1 header) of both regions, A first, with A's set position 0,0 and
        // B's 0,1.
        RegionToml a = copy(VANILLA.get(A)), b = copy(VANILLA.get(B));
        a.tile(5, 5, 0).objects.add(new RegionToml.Loc(5000, 0));
        b.tile(6, 6, 0).objects.add(new RegionToml.Loc(5001, 0));
        byte[] pack = rspsiPack(new int[] {A, B}, new RegionToml[] {a, b});
        Files.write(f.resolve("set.pack"), pack);
        b.tile(7, 7, 0).objects.add(new RegionToml.Loc(5002, 0));
        CustomMaps.Result r = save(f, B, b);
        same(
                "an edit to a region in a pack rewrites that pack and makes no other file",
                List.of("set.pack"),
                names(f));
        same("and the result names it", List.of("set.pack"), r.written);
        byte[] after = Files.readAllBytes(f.resolve("set.pack"));
        int aLength = recordLength(pack, 4);
        check(
                "the pack keeps its RSPSi layout and its count",
                ByteBuffer.wrap(after).getInt() == 2);
        check(
                "the other region's record is byte for byte as it was",
                Arrays.equals(
                        Arrays.copyOfRange(pack, 4, 4 + aLength),
                        Arrays.copyOfRange(after, 4, 4 + aLength)));
        ByteBuffer rb = ByteBuffer.wrap(after, 4 + aLength, after.length - 4 - aLength);
        int objectsId = rb.getInt(), terrainId = rb.getInt(), x = rb.getInt(), y = rb.getInt();
        byte[] objects = new byte[rb.getInt()];
        rb.get(objects);
        check(
                "the edited region keeps its ids and its place in the set",
                objectsId == B && terrainId == B && x == 0 && y == 1);
        same("and holds the edit", objects(DatMaps.encodeObjects(b)), objects(objects));
    }

    private static void objectsTheAdditionsAddAreLeftToThem() throws Exception {
        Path f = folder();
        // The server adds a pillar at 3210, 3211 (region 50_50, tile 10, 11) on level 0, shape 10,
        // rotation 0.
        String additions = "# a comment kept as it is\n5555 3210 3211 0 10 0\n";
        Files.writeString(f.resolve("object-additions.txt"), additions);
        RegionToml game = copy(VANILLA.get(A));
        game.tile(10, 11, 0).objects.add(new RegionToml.Loc(5555, 10 << 2));
        check(
                "a region showing what the additions add saves nothing",
                save(f, A, copy(game)).written.isEmpty());
        game.tile(30, 30, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        CustomMaps.Result r = save(f, A, game);
        byte[] saved = Files.readAllBytes(f.resolve(r.written.get(0)));
        check(
                "the added object is left out of the saved objects",
                objects(saved).stream().noneMatch(s -> s.startsWith("5555@")));
        check("while the new one is in", objects(saved).contains("1276@30,30,0:40"));
        check(
                "and object-additions.txt is untouched",
                additions.equals(read(f.resolve("object-additions.txt"))));
        same("the result counts the addition it left to the file", 1, r.added);
    }

    private static void objectsTheRemovalsTakeAreKeptForThem() throws Exception {
        Path f = folder();
        // Vanilla has 9000 at tile 40, 40 on level 1 (world 3240, 3240); the server removes it.
        Files.writeString(f.resolve("object-removals.txt"), "9000 3240 3240 1\n");
        RegionToml game = copy(VANILLA.get(A));
        game.tile(40, 40, 1).objects.clear();
        check(
                "a region missing only what the removals take saves nothing",
                save(f, A, copy(game)).written.isEmpty());
        game.tile(31, 31, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        CustomMaps.Result r = save(f, A, game);
        byte[] saved = Files.readAllBytes(f.resolve(r.written.get(0)));
        check(
                "the removed object is kept in the saved objects, for the server to take out again",
                objects(saved).contains("9000@40,40,1:0"));
        same("and counted", 1, r.removed);
        check("saving the same again writes nothing", save(f, A, game).written.isEmpty());
    }

    private static void aNewObjectWhereARemovalPointsIsRefused() throws Exception {
        Path f = folder();
        Files.writeString(f.resolve("object-removals.txt"), "\n# poll booth\n7777 3215 3215 0\n");
        RegionToml game = copy(VANILLA.get(A));
        game.tile(15, 15, 0).objects.add(new RegionToml.Loc(7777, 10 << 2));
        refused(
                "an object the removals would take out of the saved region is refused, naming the"
                        + " line",
                () -> save(f, A, game),
                "object-removals.txt line 3");
        check("and nothing is written", names(f).equals(List.of("object-removals.txt")));
    }

    private static void movingAnAddedObjectTakesItsLineAlong() throws Exception {
        Path f = folder();
        Files.writeString(
                f.resolve("object-additions.txt"),
                "# the portal\r\n"
                    + "5555 3210 3211 0 10 0  # by the bank\r\n"
                    + "6666 3230 3230 0 10 0\r\n");
        RegionToml game = copy(VANILLA.get(A));
        game.tile(30, 30, 0).objects.add(new RegionToml.Loc(6666, 10 << 2));
        game.tile(20, 21, 0).objects.add(new RegionToml.Loc(5555, 10 << 2 | 1)); // moved, turned
        CustomMaps.Result r = save(f, A, game);
        same(
                "moving an added object writes only its line",
                List.of("object-additions.txt"),
                r.written);
        same(
                "which follows it, the comments and line ends kept",
                "# the portal\r\n5555 3220 3221 0 10 1  # by the bank\r\n6666 3230 3230 0 10 0\r\n",
                read(f.resolve("object-additions.txt")));
        check("saving the same again writes nothing", save(f, A, game).written.isEmpty());
    }

    private static void deletingAnAddedObjectTakesItsLineOut() throws Exception {
        Path f = folder();
        Files.writeString(
                f.resolve("object-additions.txt"),
                "# a pillar\n5555 3210 3211 0 10 0\n# two posts\n6666 3212 3212 0 10 0\n"
                        + "6666 3213 3213 0 10 0\n");
        RegionToml game = copy(VANILLA.get(A)); // the pillar and one post deleted
        game.tile(13, 13, 0).objects.add(new RegionToml.Loc(6666, 10 << 2));
        CustomMaps.Result r = save(f, A, game);
        same(
                "a deleted added object loses its line, and a comment left over nothing goes too",
                "# two posts\n6666 3213 3213 0 10 0\n",
                read(f.resolve("object-additions.txt")));
        same("the result counts the addition still there", 1, r.added);
        check("saving the same again writes nothing", save(f, A, game).written.isEmpty());
    }

    private static void aGzippedFileStaysGzipped() throws Exception {
        Path f = folder();
        RegionToml edit = copy(VANILLA.get(A));
        edit.tile(20, 21, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        Path gz = f.resolve((A + CustomMaps.OBJECTS_NAME_OFFSET) + " town.dat.gz");
        Files.write(gz, gzip(DatMaps.encodeObjects(edit)));
        edit.tile(22, 22, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        CustomMaps.Result r = save(f, A, edit);
        same(
                "an objects half kept gzipped is rewritten in place",
                List.of(gz.getFileName().toString()),
                r.written);
        same(
                "still gzipped, holding the edit",
                objects(DatMaps.encodeObjects(edit)),
                objects(gunzip(Files.readAllBytes(gz))));
        edit.tile(3, 7, 0).height = 70;
        save(f, A, edit);
        check(
                "a terrain half added next takes the gzipped file's label",
                Files.exists(f.resolve(A + " town.dat")));
    }

    private static void aHalfInTwoFilesIsRefused() throws Exception {
        Path f = folder();
        byte[] o = DatMaps.encodeObjects(VANILLA.get(A));
        Files.write(f.resolve((A + CustomMaps.OBJECTS_NAME_OFFSET) + " one.dat"), o);
        Files.write(f.resolve(A + " two.dat"), o);
        refused(
                "a region whose objects are in two files is refused, as the server would stop",
                () -> save(f, A, copy(VANILLA.get(A))),
                "twice");
    }

    private static void terrainUcmCannotReadIsNotSaved() throws Exception {
        Path f = folder();
        RegionToml base = copy(VANILLA.get(A));
        byte[] tiles = DatMaps.encodeTerrain(base, false);
        byte[] odd =
                Arrays.copyOf(
                        tiles, tiles.length + 4); // three bytes more than revision 241's one 0
        odd[odd.length - 1] = 7;
        CustomMaps.Vanilla source = id -> new byte[][] {odd, DatMaps.encodeObjects(base)};
        RegionToml edit = copy(base);
        edit.tile(1, 1, 0).height = 3;
        refused(
                "terrain with data after its tiles is not saved when changed",
                () -> CustomMaps.save(f, source, 50, 50, edit),
                "after its tiles");
        RegionToml objectsOnly = copy(base);
        objectsOnly.tile(9, 9, 0).objects.add(new RegionToml.Loc(1276, 10 << 2));
        CustomMaps.Result r = CustomMaps.save(f, source, 50, 50, objectsOnly);
        check("while its objects still save", r.objects && !r.terrain);
    }

    private static void theFolderIsTheServersOwn() throws Exception {
        Path server = folder();
        Path client = server.resolve(".data").resolve("cache").resolve("client");
        Files.createDirectories(client);
        check(
                "a packed cache with no customs folder around it has nowhere to save",
                CustomMaps.folderFor(client) == null);
        Files.createDirectories(server.resolve("customs"));
        same(
                "a server's client cache saves into its customs/maps",
                server.resolve("customs").resolve("maps").toAbsolutePath(),
                CustomMaps.folderFor(client));
    }

    /**
     * Every region a real server's customs/maps touches, saved unchanged from its built client
     * cache.
     */
    private static void realServer(Path server) throws Exception {
        if (server == null) {
            skipped.add(
                    "no server folder given - customs/maps not checked against a server's own"
                            + " build");
            return;
        }
        Path client = server.resolve(".data/cache/client"),
                vanilla = server.resolve(".data/cache/vanilla");
        Path copy = folder();
        try (Stream<Path> s = Files.list(server.resolve("customs/maps"))) {
            for (Path p : s.toList())
                if (Files.isRegularFile(p)) Files.copy(p, copy.resolve(p.getFileName()));
        }
        Map<Integer, Boolean> regions = new HashMap<>();
        try (Stream<Path> s = Files.list(copy)) {
            for (Path p : s.toList()) {
                String n = p.getFileName().toString();
                if (n.endsWith(".pack"))
                    for (int id : packRegions(Files.readAllBytes(p))) regions.put(id, true);
                if (n.endsWith(".txt")) {
                    for (String line : Files.readAllLines(p)) {
                        String l = line.replaceAll("#.*", "").trim();
                        if (l.isEmpty()) continue;
                        String[] v = l.split("\\s+");
                        regions.put(
                                (Integer.parseInt(v[1]) >> 6) << 8 | (Integer.parseInt(v[2]) >> 6),
                                true);
                    }
                }
            }
        }
        List<String> wrote = new ArrayList<>();
        try (com.ucm.cache.Js5Cache cache = com.ucm.cache.Js5Cache.open(client)) {
            for (int id : regions.keySet()) {
                Map<Integer, byte[]> files = cache.files(5, id);
                RegionToml r = DatMaps.decode(files.get(0), files.get(1));
                CustomMaps.Result result = CustomMaps.save(copy, vanilla, id >> 8, id & 0xFF, r);
                if (!result.written.isEmpty())
                    wrote.add((id >> 8) + "_" + (id & 0xFF) + " " + result.written);
            }
        }
        same(
                "all "
                        + regions.size()
                        + " regions the server's customs touch, saved as it built them, write"
                        + " nothing",
                List.of(),
                wrote);
    }

    // --- helpers --------------------------------------------------------------------------

    private static byte[] rspsiPack(int[] ids, RegionToml[] maps) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(ids.length);
        for (int i = 0; i < ids.length; i++) {
            byte[] o = DatMaps.encodeObjects(maps[i]), t = terrain(maps[i]);
            out.writeInt(ids[i]);
            out.writeInt(ids[i]);
            out.writeInt((ids[i] >> 8) - (ids[0] >> 8));
            out.writeInt((ids[i] & 0xFF) - (ids[0] & 0xFF));
            out.writeInt(o.length);
            out.write(o);
            out.writeInt(t.length);
            out.write(t);
        }
        return bytes.toByteArray();
    }

    /** The length of an RSPSi record starting at [at]. */
    private static int recordLength(byte[] pack, int at) {
        ByteBuffer b = ByteBuffer.wrap(pack, at, pack.length - at);
        b.position(b.position() + 16);
        int o = b.getInt();
        b.position(b.position() + o);
        int t = b.getInt();
        return 16 + 4 + o + 4 + t;
    }

    private static List<Integer> packRegions(byte[] pack) {
        ByteBuffer b = ByteBuffer.wrap(pack);
        int header = b.getInt();
        boolean tpk1 = header == 0x54504B31;
        int count = tpk1 ? b.getInt() : header;
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            b.getInt();
            out.add(b.getInt() & 0xFFFF);
            b.getInt();
            b.getInt();
            if (tpk1) b.get();
            int o = b.getInt();
            b.position(b.position() + o);
            int t = b.getInt();
            b.position(b.position() + t);
        }
        return out;
    }

    private static byte[] gzip(byte[] data) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bytes)) {
            gz.write(data);
        }
        return bytes.toByteArray();
    }

    private static byte[] gunzip(byte[] data) throws Exception {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return in.readAllBytes();
        }
    }

    private static String read(Path p) throws Exception {
        return Files.readString(p);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void refused(String what, Action action, String says) {
        try {
            action.run();
            failures.add(what + " - it was saved");
        } catch (CustomMaps.Refused e) {
            check(what, e.getMessage().contains(says));
            if (!e.getMessage().contains(says)) failures.add("  said: " + e.getMessage());
        } catch (Exception e) {
            failures.add(what + " - " + e);
        }
    }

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
        check(
                what
                        + (expected.equals(actual)
                                ? ""
                                : " - expected " + expected + ", got " + actual),
                expected.equals(actual));
    }
}
