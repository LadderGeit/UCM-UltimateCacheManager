package com.ucm.test;

import com.ucm.cache.Js5Cache;
import com.ucm.packed.CustomNpcs;
import com.ucm.packed.JsonText;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A server's new npcs, customs/npcs (CustomNpcs): the port of its patcher, its checks, and writing
 * the files.
 *
 * <p>java -cp out;..\lib\* com.ucm.test.CustomNpcsTests ["&lt;server folder&gt;"]
 *
 * <p>The optional check proves the port against the server's own build: given a server folder (the
 * server's own, with customs/npcs, .data/symbols and the client cache its last start built), every
 * custom npc patched here from its game npc must be byte for byte what the server packed. The cases
 * below use small hand-made npcs, so they run anywhere.
 */
public final class CustomNpcsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        nothingChangedIsTheSameBytes();
        changesStayWhereTheyWere();
        theClientNeverGetsWhatOnlyTheServerReads();
        aggressionFollowsTheServer();
        walkIsPatchedInBothPlaces();
        animationsByName();
        paramsMergeByName();
        whatTheServerRefusesIsRefused();
        aNewFileAndAnEditInPlace();
        nextFreeIdSkipsTaken();
        realServer(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a small goblin -------------------------------------------------------------------

    private static final int GOBLIN = 3029;

    /**
     * A goblin as the game cache holds it: models, name, size, anims (13, 14, 17), ops, recolour,
     * stats, params, hunt.
     */
    private static byte[] goblin(boolean server) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(61);
        b.write(2);
        int32(b, 2898);
        int32(b, 2899);
        b.write(2);
        str(b, "Goblin");
        b.write(12);
        b.write(1);
        b.write(13);
        short16(b, 6182);
        b.write(17);
        short16(b, 6181);
        short16(b, 6181);
        short16(b, 6181);
        short16(b, 6181);
        b.write(31);
        str(b, "Attack");
        b.write(40);
        b.write(1);
        short16(b, 10304);
        short16(b, 5);
        b.write(74);
        short16(b, 1);
        b.write(77);
        short16(b, 5);
        b.write(95);
        short16(b, 2);
        b.write(249);
        b.write(2);
        b.write(0);
        b.write(0);
        b.write(0);
        b.write(50);
        int32(b, 7);
        b.write(0);
        b.write(0x00);
        b.write(0xFF);
        b.write(0xDC);
        int32(b, 6184);
        if (server) {
            b.write(206);
            b.write(3);
        }
        b.write(0);
        return b.toByteArray();
    }

    private static CustomNpcs.Symbols symbols() {
        CustomNpcs.Symbols s = new CustomNpcs.Symbols();
        s.npcs.put("goblin", GOBLIN);
        s.gameNpcs.add("goblin");
        s.params.put("slayer_category", 50);
        s.params.put("attack_melee", 65512);
        s.params.put("attack_anim", 65500);
        s.seqs.put("boss_ready", 8842);
        s.seqs.put("boss_walk", 8843);
        s.seqs.put("boss_attack", 8844);
        return s;
    }

    private static Map<String, Object> fields(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", 60000);
        m.put("copyFrom", "goblin");
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    // --- cases ----------------------------------------------------------------------------

    private static void nothingChangedIsTheSameBytes() {
        for (boolean server : new boolean[] {false, true}) {
            byte[] raw = goblin(server);
            check(
                    "a copy with no changes is its game npc's bytes" + (server ? " (server)" : ""),
                    Arrays.equals(raw, CustomNpcs.patch(raw, fields(), server, symbols())));
        }
    }

    private static void changesStayWhereTheyWere() {
        Map<String, Object> f =
                fields(
                        "name",
                        "Test goblin",
                        "combatLevel",
                        12,
                        "recolours",
                        List.of(List.of(10304, 926)),
                        "options",
                        Arrays.asList(null, "Attack", "Talk-to", null, null),
                        "stats",
                        Map.of("attack", 10, "hitpoints", 20));
        CustomNpcs.ServerDef d =
                CustomNpcs.decode(CustomNpcs.patch(goblin(false), f, false, symbols()));
        check("the name is changed", d.name.equals("Test goblin"));
        check("the level is changed", d.combatLevel == 12);
        check(
                "the options are the five slots given",
                Arrays.equals(d.options, new String[] {null, "Attack", "Talk-to", null, null}));
        check(
                "the stats are changed and the rest kept",
                d.stats.get("attack") == 10
                        && d.stats.get("hitpoints") == 20
                        && d.stats.get("strength") == 1);
        byte[] out = CustomNpcs.patch(goblin(false), f, false, symbols());
        // The name is still the second opcode: the client reads in order, and the server writes it
        // where it was.
        check(
                "the name is written where the game npc has it",
                (out[0] & 0xFF) == 61 && out[10] == 2);
    }

    private static void theClientNeverGetsWhatOnlyTheServerReads() {
        Map<String, Object> f =
                fields(
                        "examine",
                        "Testing.",
                        "wanderRange",
                        8,
                        "aggressive",
                        true,
                        "anims",
                        Map.of("attack", 6185));
        CustomNpcs.ServerDef client =
                CustomNpcs.decode(CustomNpcs.patch(goblin(false), f, false, symbols()));
        CustomNpcs.ServerDef server =
                CustomNpcs.decode(CustomNpcs.patch(goblin(true), f, true, symbols()));
        check(
                "the client has no examine, hunt or wander",
                client.examine == null && client.huntRange == 0 && client.wanderRange == 5);
        check(
                "the client keeps the game npc's attack anim param",
                Integer.valueOf(6184).equals(client.params.get(65500)));
        check("the server has the examine", "Testing.".equals(server.examine));
        check("the server has the wander range", server.wanderRange == 8);
        check(
                "the server has the new attack anim",
                Integer.valueOf(6185).equals(server.params.get(65500)));
    }

    private static void aggressionFollowsTheServer() {
        CustomNpcs.ServerDef on =
                CustomNpcs.decode(
                        CustomNpcs.patch(
                                goblin(true), fields("aggressive", true), true, symbols()));
        check(
                "aggressive gets the default range and player hunt",
                on.huntRange == CustomNpcs.DEFAULT_HUNT_RANGE
                        && Integer.valueOf(0).equals(on.huntMode));
        CustomNpcs.ServerDef ranged =
                CustomNpcs.decode(
                        CustomNpcs.patch(
                                goblin(true),
                                fields("aggressive", true, "huntRange", 9),
                                true,
                                symbols()));
        check("its own hunt range wins", ranged.huntRange == 9);
        byte[] hunting =
                CustomNpcs.patch(goblin(true), fields("aggressive", true), true, symbols());
        CustomNpcs.ServerDef off =
                CustomNpcs.decode(
                        CustomNpcs.patch(hunting, fields("aggressive", false), true, symbols()));
        check("not aggressive takes the hunt away", off.huntRange == 0 && off.huntMode == null);
    }

    private static void walkIsPatchedInBothPlaces() {
        CustomNpcs.ServerDef d =
                CustomNpcs.decode(
                        CustomNpcs.patch(
                                goblin(false),
                                fields("anims", Map.of("walk", 1234, "stand", 99)),
                                false,
                                symbols()));
        // decode reads 17 after 14, so its walk is what the client ends with.
        check("walk changes opcode 17's walk too", d.walkAnim == 1234);
        check("stand is changed", d.standAnim == 99);
    }

    private static void animationsByName() {
        Map<String, Object> named =
                fields(
                        "anims",
                        Map.of("stand", "boss_ready", "walk", "boss_walk", "attack", "boss_attack"));
        Map<String, Object> numbered =
                fields("anims", Map.of("stand", 8842, "walk", 8843, "attack", 8844));
        for (boolean server : new boolean[] {false, true}) {
            check(
                    "an animation by name is the same as by id" + (server ? " (server)" : ""),
                    Arrays.equals(
                            CustomNpcs.patch(goblin(server), named, server, symbols()),
                            CustomNpcs.patch(goblin(server), numbered, server, symbols())));
        }
        check(
                "animation names pass",
                CustomNpcs.problem(named, symbols(), Map.of()) == null);

        Map<String, Object> typo = fields("anims", Map.of("stand", "boss_redy"));
        String problem = CustomNpcs.problem(typo, symbols(), Map.of());
        check(
                "a misspelt animation is named",
                problem != null && problem.contains("stand") && problem.contains("boss_redy"));
        check(
                "a misspelt animation still opens, with the game npc's",
                Arrays.equals(
                        CustomNpcs.patch(goblin(false), typo, false, symbols()),
                        CustomNpcs.patch(goblin(false), fields(), false, symbols())));
    }

    private static void paramsMergeByName() {
        CustomNpcs.ServerDef d =
                CustomNpcs.decode(
                        CustomNpcs.patch(
                                goblin(false),
                                fields("params", Map.of("attack_melee", 15)),
                                false,
                                symbols()));
        check("a param by name is added", Integer.valueOf(15).equals(d.params.get(65512)));
        check("the game npc's params are kept", Integer.valueOf(7).equals(d.params.get(50)));
    }

    private static void whatTheServerRefusesIsRefused() {
        CustomNpcs.Symbols s = symbols();
        check("a good npc passes", CustomNpcs.problem(fields("name", "x"), s, Map.of()) == null);
        check("an unknown field", CustomNpcs.problem(fields("colour", 1), s, Map.of()) != null);
        check("an id outside the range", CustomNpcs.problem(fields("id", 5), s, Map.of()) != null);
        check(
                "an unknown copyFrom",
                CustomNpcs.problem(fields("copyFrom", "dragon"), s, Map.of()) != null);
        check(
                "a game npc's symbol",
                CustomNpcs.problem(fields("symbol", "goblin"), s, Map.of()) != null);
        check(
                "four options",
                CustomNpcs.problem(
                                fields("options", Arrays.asList(null, null, null, null)),
                                s,
                                Map.of())
                        != null);
        check(
                "an unknown stat",
                CustomNpcs.problem(fields("stats", Map.of("prayer", 1)), s, Map.of()) != null);
        check(
                "an unknown param",
                CustomNpcs.problem(fields("params", Map.of("nope", 1)), s, Map.of()) != null);
        check(
                "an unknown animation",
                CustomNpcs.problem(fields("anims", Map.of("run", 1)), s, Map.of()) != null);
        check(
                "combat with no speed",
                CustomNpcs.problem(fields("combat", Map.of("attacks", List.of())), s, Map.of())
                        != null);
    }

    private static void aNewFileAndAnEditInPlace() throws Exception {
        Path folder = Files.createTempDirectory("ucm-customnpcs");
        Map<String, Object> f =
                fields("symbol", "test_goblin", "name", "Test goblin", "combatLevel", 12);
        Path file = CustomNpcs.create(folder, f);
        check(
                "the file is named by id and name",
                file.getFileName().toString().equals("60000 test-goblin.json"));
        check("it reads back", CustomNpcs.load(folder).get(60000).fields.equals(f));
        try {
            CustomNpcs.create(folder, f);
            check("a taken id is refused", false);
        } catch (CustomNpcs.Refused expected) {
            check("a taken id is refused", true);
        }
        String before = Files.readString(file);
        Map<String, Object> after = new LinkedHashMap<>(f);
        after.put("name", "Big goblin");
        after.remove("combatLevel");
        after.put("aggressive", true);
        CustomNpcs.update(file, 60000, f, after);
        String text = Files.readString(file);
        check("an edit reads back", CustomNpcs.load(folder).get(60000).fields.equals(after));
        check(
                "the untouched lines stay as they were",
                text.contains("\"symbol\": \"test_goblin\",")
                        && text.startsWith(before.substring(0, before.indexOf("\"name\""))));
        CustomNpcs.update(file, 60000, after, after);
        check("saving without changes writes the same text", Files.readString(file).equals(text));

        // A hand-written array file keeps its other npcs and layout.
        Path array = folder.resolve("pair.json");
        String two =
                "[\n"
                        + "  {\"id\": 60001, \"copyFrom\": 3029, \"name\": \"A\"},\n"
                        + "  {\"id\": 60002, \"copyFrom\": 3029, \"name\": \"B\"}\n"
                        + "]\n";
        Files.writeString(array, two);
        Map<String, Object> b = new LinkedHashMap<>(CustomNpcs.load(folder).get(60002).fields);
        Map<String, Object> b2 = new LinkedHashMap<>(b);
        b2.put("name", "C");
        CustomNpcs.update(array, 60002, b, b2);
        check(
                "only that npc in an array changes",
                Files.readString(array).equals(two.replace("\"B\"", "\"C\"")));
        JsonText.parse(Files.readString(array));
    }

    private static void nextFreeIdSkipsTaken() throws Exception {
        Path folder = Files.createTempDirectory("ucm-customnpcs-ids");
        check("an empty folder starts at 60000", CustomNpcs.nextFreeId(folder) == 60000);
        CustomNpcs.create(folder, fields("id", 60004, "name", "x"));
        check("the next id is after the highest", CustomNpcs.nextFreeId(folder) == 60005);
    }

    // --- the server's own build -------------------------------------------------------------

    private static void realServer(Path server) throws Exception {
        if (server == null) {
            skipped.add(
                    "no server folder given - custom npcs not checked against a server's own"
                            + " build");
            return;
        }
        Path folder = server.resolve("customs/npcs");
        Map<Integer, CustomNpcs.Entry> entries = CustomNpcs.load(folder);
        if (entries.isEmpty()) {
            skipped.add("the server has no custom npcs to compare");
            return;
        }
        CustomNpcs.Symbols symbols =
                CustomNpcs.Symbols.read(server.resolve(".data/symbols"), folder);
        try (Js5Cache client = Js5Cache.open(server.resolve(".data/cache/client"));
                Js5Cache game = Js5Cache.open(server.resolve(".data/cache/game"))) {
            Map<Integer, byte[]> built = client.files(2, 9);
            Map<Integer, byte[]> gameNpcs = game.files(2, 9);
            for (CustomNpcs.Entry e : entries.values()) {
                String what = "custom npc " + e.id + " (" + e.file.getFileName() + ")";
                check(
                        what + ": the server reads it",
                        CustomNpcs.problem(e.fields, symbols, entries) == null);
                if (built.get(e.id) == null) {
                    skipped.add(what + ": not built by the server yet (start it once)");
                    continue;
                }
                int copyFrom = CustomNpcs.copyFromOf(e.fields, symbols);
                byte[] mine = CustomNpcs.patch(built.get(copyFrom), e.fields, false, symbols);
                check(
                        what + ": patched here as the server packed it",
                        Arrays.equals(mine, built.get(e.id)));
                CustomNpcs.ServerDef d =
                        CustomNpcs.decode(
                                CustomNpcs.patch(gameNpcs.get(copyFrom), e.fields, true, symbols));
                check(what + ": its server definition reads", d.name != null);
            }
        }
    }

    // --- helpers --------------------------------------------------------------------------

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else failures.add(name);
    }

    private static void int32(ByteArrayOutputStream b, int v) {
        b.write(v >>> 24);
        b.write(v >>> 16);
        b.write(v >>> 8);
        b.write(v);
    }

    private static void short16(ByteArrayOutputStream b, int v) {
        b.write(v >>> 8);
        b.write(v);
    }

    private static void str(ByteArrayOutputStream b, String s) {
        b.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
        b.write(0);
    }
}
