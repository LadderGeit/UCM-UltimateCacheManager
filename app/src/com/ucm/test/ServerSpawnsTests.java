package com.ucm.test;

import com.ucm.packed.ServerSpawns;
import com.ucm.toml.Defs;
import com.ucm.toml.NpcSpawns;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.stream.Stream;

/**
 * A packed cache's server npcs, edited in the World Editor (ServerSpawns).
 *
 * <p>java -cp out;..\lib\* com.ucm.test.ServerSpawnsTests ["&lt;server folder&gt;" "&lt;packed view
 * toml root&gt;"]
 *
 * <p>The fixture cases use a spawns.json and removed.json with no game cache. The optional check
 * reads the server's real game cache (read only) with a temp copy of its data/npcs, removes one
 * game cache npc and moves another, and asks that the server's own rules, read back, place exactly
 * what was left.
 */
public final class ServerSpawnsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    private static final String SYMBOLS = "100\tguard\n101\tbanker\n102\tshopkeeper\n";
    private static final Map<Integer, String> NAMES =
            Map.of(100, "Guard", 101, "Banker", 102, "Shop keeper", 103, "Nameless");
    private static final IntFunction<String> NAME_OF = NAMES::get;

    private static final String SPAWNS =
            String.join(
                    "\r\n",
                    "[",
                    "  {\"npc\": \"guard\", \"x\": 3200, \"z\": 3200, \"level\": 0, \"facing\":"
                            + " \"south\", \"comment\": \"Gate guard\"},",
                    "  {\"npc\": \"banker\", \"x\": 3201, \"z\": 3200, \"level\": 0, \"facing\":"
                            + " \"north\", \"wander\": true},",
                    "  {\"npc\": \"shopkeeper\", \"x\": 3202, \"z\": 3200, \"level\": 1,"
                            + " \"facing\": \"east\"}",
                    "]",
                    "");

    public static void main(String[] args) throws Exception {
        anUnchangedSaveWritesNothing();
        aMoveChangesOnlyItsOwnFields();
        turningAndWanderingAreWritten();
        removingTakesTheEntryOut();
        removingSeveralTakesOnlyThose();
        aNewNpcIsAddedBySymbol();
        aDuplicateIsANewEntry();
        anNpcWithoutASymbolIsRefused();
        noFilesYet();
        theSaveIsTheServers();
        undoPastASaveSavesTheUndo();
        realServer(
                args.length > 1 ? Path.of(args[0]) : null,
                args.length > 1 ? Path.of(args[1]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a small server folder ------------------------------------------------------------

    /** A throwaway server: symbols, and data/npcs with [spawns] (null for none). No game cache. */
    private static Path server(String spawns) throws Exception {
        Path dir = Files.createTempDirectory("ucm-spawns");
        Files.createDirectories(dir.resolve("data/npcs"));
        Files.createDirectories(dir.resolve(".data/symbols"));
        Files.writeString(dir.resolve(".data/symbols/npc.sym"), SYMBOLS);
        if (spawns != null) Files.writeString(dir.resolve("data/npcs/spawns.json"), spawns);
        return dir;
    }

    private static ServerSpawns read(Path server) {
        return ServerSpawns.read(
                server.resolve(".data/cache/game"),
                server.resolve("data/npcs"),
                server.resolve(".data/symbols/npc.sym"),
                NAME_OF);
    }

    private static String spawnsText(Path server) throws Exception {
        return Files.readString(server.resolve("data/npcs/spawns.json"), StandardCharsets.UTF_8);
    }

    private static NpcSpawns.Spawn at(NpcSpawns n, int x, int y) {
        for (NpcSpawns.Spawn sp : n.all()) if (sp.x == x && sp.y == y) return sp;
        return null;
    }

    private static List<String> lines(String text) {
        return List.of(text.split("\r\n", -1));
    }

    // --- cases -----------------------------------------------------------------------------

    private static void anUnchangedSaveWritesNothing() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        check("all three spawns.json npcs are read", spawns.spawns().count() == 3);
        check("an unchanged save writes no file", spawns.save(spawns.spawns()) == 0);
        check("and spawns.json is as it was", SPAWNS.equals(spawnsText(s)));
        check("and no removed.json is made", !Files.exists(s.resolve("data/npcs/removed.json")));
        delete(s);
    }

    private static void aMoveChangesOnlyItsOwnFields() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        n.moveTo(at(n, 3200, 3200), 3205, 3207);
        check("a move writes one file", spawns.save(n) == 1);
        List<String> before = lines(SPAWNS), after = lines(spawnsText(s));
        same("only the moved npc's line changes", before.size(), after.size());
        same(
                "its x and z, nothing else",
                before.get(1).replace("3200, \"z\": 3200", "3205, \"z\": 3207"),
                after.get(1));
        check(
                "the other lines keep their bytes",
                before.get(2).equals(after.get(2)) && before.get(3).equals(after.get(3)));
        check(
                "CRLF is kept",
                spawnsText(s).contains("\r\n")
                        && !spawnsText(s).replace("\r\n", "").contains("\n"));
        NpcSpawns back = read(s).spawns();
        check(
                "read back, it stands on its new tile",
                at(back, 3205, 3207) != null && at(back, 3200, 3200) == null);
        delete(s);
    }

    private static void turningAndWanderingAreWritten() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        n.setField(at(n, 3200, 3200), "direction", "NW", true);
        n.setField(at(n, 3200, 3200), "walkRange", "1", false);
        n.setField(at(n, 3201, 3200), "walkRange", "0", false);
        spawns.save(n);
        List<String> after = lines(spawnsText(s));
        check(
                "turning writes the server's word (north-west)",
                after.get(1).contains("\"facing\": \"north-west\""));
        check("a walk range makes a still npc wander", after.get(1).contains("\"wander\": true"));
        check("no walk range stops one that wandered", after.get(2).contains("\"wander\": false"));
        same("an npc left alone is untouched", lines(SPAWNS).get(3), after.get(3));
        NpcSpawns back = read(s).spawns();
        same("read back, it faces north-west", "NW", back.field(at(back, 3200, 3200), "direction"));
        delete(s);
    }

    private static void removingTakesTheEntryOut() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        n.remove(at(n, 3201, 3200));
        n.remove(at(n, 3202, 3200));
        spawns.save(n);
        String text = spawnsText(s);
        same(
                "removing the middle and the last leaves the first",
                String.join("\r\n", "[", lines(SPAWNS).get(1).replaceAll(",$", ""), "]", ""),
                text);
        check(
                "and nothing is added to removed.json",
                !Files.exists(s.resolve("data/npcs/removed.json")));
        same("read back, one npc", 1, read(s).spawns().count());
        delete(s);
    }

    /**
     * Several npcs picked first and then removed, as a selection is: one after another, each
     * removal moved the text under the rest, and npcs nobody had picked went instead.
     */
    private static void removingSeveralTakesOnlyThose() throws Exception {
        StringBuilder text = new StringBuilder("[\r\n");
        for (int i = 0; i < 12; i++) {
            text.append("  {\"npc\": \"")
                    .append(i % 2 == 0 ? "guard" : "shopkeeper")
                    .append("\", \"x\": ")
                    .append(3200 + i)
                    .append(", \"z\": 3200, \"level\": 0, \"facing\": \"south\"}")
                    .append(i < 11 ? ",\r\n" : "\r\n");
        }
        text.append("]\r\n");
        for (boolean together : new boolean[] {true, false}) {
            Path s = server(text.toString());
            ServerSpawns spawns = read(s);
            NpcSpawns n = spawns.spawns();
            // A pending move that gains a digit, before the ones removed.
            n.moveTo(at(n, 3200, 3200), 10200, 3200);
            List<NpcSpawns.Spawn> picked = new ArrayList<>();
            for (int i : new int[] {8, 2, 3, 4, 11}) picked.add(at(n, 3200 + i, 3200));
            if (together) same("five go", 5, n.removeAll(picked));
            else for (NpcSpawns.Spawn sp : picked) n.remove(sp);
            spawns.save(n);
            List<Integer> left = new ArrayList<>();
            for (NpcSpawns.Spawn sp : read(s).spawns().all()) left.add(sp.x);
            same(
                    "removing several " + (together ? "together" : "in turn") + " leaves the rest",
                    List.of(10200, 3201, 3205, 3206, 3207, 3209, 3210),
                    left);
            delete(s);
        }
    }

    private static void aNewNpcIsAddedBySymbol() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        n.add(spawns.addedFile(), 102, "", 3210, 3211, 2);
        spawns.save(n);
        List<String> after = lines(spawnsText(s));
        same(
                "it is appended at the others' indent",
                "  {\"npc\": \"shopkeeper\", \"x\": 3210, \"z\": 3211, \"level\": 2, \"facing\":"
                        + " \"south\", \"comment\": \"Added in UCM\"}",
                after.get(4));
        check("the line before it gains a comma", after.get(3).endsWith("},"));
        NpcSpawns back = read(s).spawns();
        check(
                "read back, it stands where it was put",
                at(back, 3210, 3211) != null && at(back, 3210, 3211).z == 2);
        delete(s);
    }

    private static void aDuplicateIsANewEntry() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        NpcSpawns.Spawn copy = n.duplicate(at(n, 3201, 3200));
        spawns.save(n);
        NpcSpawns back = read(s).spawns();
        same("the original stays and the copy is added", 4, back.count());
        check(
                "the copy wanders as its original does",
                spawnsText(s)
                        .contains(
                                "\"x\": "
                                        + copy.x
                                        + ", \"z\": "
                                        + copy.y
                                        + ", \"level\": 0, \"facing\": \"north\", \"wander\":"
                                        + " true"));
        check(
                "the original's line is untouched",
                spawnsText(s).startsWith(String.join("\r\n", lines(SPAWNS).subList(0, 3))));
        delete(s);
    }

    private static void anNpcWithoutASymbolIsRefused() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        n.add(spawns.addedFile(), 103, "", 3210, 3211, 0);
        try {
            spawns.save(n);
            check("an npc npc.sym cannot name is refused", false);
        } catch (IllegalStateException e) {
            check(
                    "an npc npc.sym cannot name is refused, saying which",
                    e.getMessage().contains("103"));
        }
        same("and spawns.json is as it was", SPAWNS, spawnsText(s));
        delete(s);
    }

    private static void noFilesYet() throws Exception {
        Path s = server(null);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        check("no spawns.json reads as no npcs", n.count() == 0);
        n.add(spawns.addedFile(), 100, "", 3000, 3001, 0);
        spawns.save(n);
        same(
                "the first npc makes the file",
                "[\n"
                    + "  {\"npc\": \"guard\", \"x\": 3000, \"z\": 3001, \"level\": 0, \"facing\":"
                    + " \"south\", \"comment\": \"Added in UCM\"}\n"
                    + "]\n",
                spawnsText(s));
        delete(s);
    }

    private static void theSaveIsTheServers() throws Exception {
        Path s = server(SPAWNS);
        NpcSpawns n = read(s).spawns();
        try {
            n.save();
            check("NpcSpawns.save refuses spawns a server keeps", false);
        } catch (IllegalStateException e) {
            check("NpcSpawns.save refuses spawns a server keeps", true);
        }
        delete(s);
    }

    /**
     * Undo keeps the spawn texts from before a save, while the save reads the files again; the uids
     * in those texts must still name the same npcs, or a second save writes the wrong ones. As the
     * World Editor does it: snapshot, edit, save, read again, restore.
     */
    private static void undoPastASaveSavesTheUndo() throws Exception {
        Path s = server(SPAWNS);
        ServerSpawns spawns = read(s);
        NpcSpawns n = spawns.spawns();
        Map<Path, String> was = n.snapshot();
        n.remove(at(n, 3200, 3200));
        n.moveTo(at(n, 3202, 3200), 3203, 3200);
        spawns.save(n);
        ServerSpawns after = spawns.again();
        NpcSpawns m = after.spawns();
        m.restore(was);
        check("the restored texts are dirty, though the save cleared it", m.isDirty());
        after.save(m);
        NpcSpawns back = read(s).spawns();
        same("all three npcs again", 3, back.count());
        check(
                "each where it stood",
                at(back, 3200, 3200) != null
                        && at(back, 3201, 3200) != null
                        && at(back, 3202, 3200) != null
                        && at(back, 3203, 3200) == null);
        check("the one never touched keeps its line", spawnsText(s).contains(lines(SPAWNS).get(2)));
        check("and a third save has nothing to write", read(s).save(read(s).spawns()) == 0);
        delete(s);
    }

    // --- a real server ---------------------------------------------------------------------

    /**
     * The server's game cache (read only) with a temp copy of its data/npcs: one game cache npc
     * removed and another moved, then read back through removed.json as the server reads it.
     */
    private static void realServer(Path server, Path view) throws Exception {
        if (server == null
                || !Files.isDirectory(server.resolve(".data/cache/game"))
                || view == null) {
            skipped.add("real server: pass the server folder and the packed view's toml root");
            return;
        }
        Defs defs = com.ucm.Caches.npcs(com.ucm.toml.CachePaths.from(view));
        IntFunction<String> nameOf =
                id -> {
                    Defs.Def d = defs.get(id);
                    return d == null ? null : d.name;
                };
        Path npcs = Files.createTempDirectory("ucm-spawns-real");
        try (Stream<Path> files = Files.list(server.resolve("data/npcs"))) {
            for (Path f : files.toList())
                if (Files.isRegularFile(f)) Files.copy(f, npcs.resolve(f.getFileName()));
        }
        Path game = server.resolve(".data/cache/game"),
                sym = server.resolve(".data/symbols/npc.sym");
        ServerSpawns spawns = ServerSpawns.read(game, npcs, sym, nameOf);
        NpcSpawns n = spawns.spawns();
        int before = n.count();
        check("the real npcs read (" + before + ")", before > 1000);
        check("an unchanged save writes no file", spawns.save(n) == 0);

        // Two named game cache npcs standing alone on their tiles, on the same level.
        List<NpcSpawns.Spawn> lone = new ArrayList<>();
        for (NpcSpawns.Spawn sp : n.all()) {
            String uid = n.field(sp, "uid");
            String name = nameOf.apply(sp.id);
            if (uid == null
                    || !uid.startsWith("c")
                    || name == null
                    || name.isBlank()
                    || name.equals("null")) continue;
            long same =
                    n.all().stream().filter(o -> o.x == sp.x && o.y == sp.y && o.z == sp.z).count();
            if (same == 1 && at(n, sp.x + 3, sp.y) == null) lone.add(sp);
            if (lone.size() == 2) break;
        }
        NpcSpawns.Spawn gone = lone.get(0), moved = lone.get(1);
        int gx = gone.x, gy = gone.y, mx = moved.x, my = moved.y, mid = moved.id;
        n.remove(gone);
        n.moveTo(at(n, mx, my), mx + 3, my);
        same("a removal and a move write both files", 2, spawns.save(n));

        NpcSpawns back = spawns.again().spawns();
        same("read back, one fewer npc", before - 1, back.count());
        check("the removed npc is gone", at(back, gx, gy) == null);
        NpcSpawns.Spawn there = at(back, mx + 3, my);
        check(
                "the moved npc stands on its new tile, by spawns.json",
                there != null
                        && there.id == mid
                        && String.valueOf(back.field(there, "uid")).startsWith("s"));
        check("and is not on its old one", at(back, mx, my) == null);
        check(
                "and wanders, as the game cache's npc did",
                there != null && "1".equals(back.field(there, "walkRange")));
        delete(npcs);
        bySymbol(server, nameOf);
    }

    /**
     * removed.json's rules by symbol name ({@code npcs}), for npcs with no in-game name: the
     * server's own are honoured, and taking such an npc out writes one.
     */
    @SuppressWarnings("unchecked")
    private static void bySymbol(Path server, IntFunction<String> nameOf) throws Exception {
        Path game = server.resolve(".data/cache/game"),
                sym = server.resolve(".data/symbols/npc.sym");
        Map<String, Integer> ids = new java.util.HashMap<>();
        Map<Integer, String> symbolOf = new java.util.HashMap<>();
        for (String line : Files.readAllLines(sym)) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                int id = Integer.parseInt(line.substring(0, tab).trim());
                ids.put(line.substring(tab + 1).trim(), id);
                symbolOf.putIfAbsent(id, line.substring(tab + 1).trim());
            } catch (NumberFormatException ignored) {
                // not a symbol line
            }
        }
        Path npcs = Files.createTempDirectory("ucm-spawns-symbol");
        try (Stream<Path> files = Files.list(server.resolve("data/npcs"))) {
            for (Path f : files.toList())
                if (Files.isRegularFile(f)) Files.copy(f, npcs.resolve(f.getFileName()));
        }
        ServerSpawns spawns = ServerSpawns.read(game, npcs, sym, nameOf);
        NpcSpawns n = spawns.spawns();

        // The server's own rules by symbol: nothing from the game cache is left where one points.
        List<?> rules =
                (List<?>)
                        com.ucm.packed.JsonText.plain(
                                com.ucm.packed.JsonText.parse(
                                        Files.readString(npcs.resolve("removed.json"))));
        int bySymbol = 0, left = 0;
        for (Object o : rules) {
            Map<String, Object> rule = (Map<String, Object>) o;
            if (!(rule.get("npcs") instanceof List<?> names)) continue;
            bySymbol++;
            List<?> box = (List<?>) rule.get("area");
            int level = rule.get("level") == null ? 0 : ((Number) rule.get("level")).intValue();
            for (Object s : names) {
                Integer id = ids.get(String.valueOf(s));
                for (NpcSpawns.Spawn sp : n.all()) {
                    if (id != null
                            && sp.id == id
                            && sp.z == level
                            && String.valueOf(n.field(sp, "uid")).startsWith("c")
                            && sp.x >= ((Number) box.get(0)).intValue()
                            && sp.x <= ((Number) box.get(2)).intValue()
                            && sp.y >= ((Number) box.get(1)).intValue()
                            && sp.y <= ((Number) box.get(3)).intValue()) left++;
                }
            }
        }
        if (bySymbol == 0) skipped.add("removed.json has no rules by symbol name to check against");
        else
            same("the server's " + bySymbol + " rules by symbol name take their npcs out", 0, left);

        // A game cache npc with no in-game name but a symbol, alone on its tile, taken out.
        NpcSpawns.Spawn unnamed = null;
        for (NpcSpawns.Spawn sp : n.all()) {
            String name = nameOf.apply(sp.id);
            if (!String.valueOf(n.field(sp, "uid")).startsWith("c")
                    || !(name == null || name.isBlank() || name.equals("null"))
                    || !symbolOf.containsKey(sp.id)) continue;
            if (n.all().stream().filter(o -> o.x == sp.x && o.y == sp.y && o.z == sp.z).count()
                    == 1) {
                unnamed = sp;
                break;
            }
        }
        if (unnamed == null) {
            skipped.add("no unnamed game cache npc with a symbol, alone on its tile, to take out");
        } else {
            int x = unnamed.x, y = unnamed.y, z = unnamed.z, before = n.count();
            String symbol = symbolOf.get(unnamed.id);
            n.remove(unnamed);
            same("an npc with no in-game name is taken out, not refused", 1, spawns.save(n));
            String text = Files.readString(npcs.resolve("removed.json"));
            check(
                    "by its symbol name (" + symbol + ")",
                    text.contains(
                            "\"npcs\": [\""
                                    + symbol
                                    + "\"], \"area\": ["
                                    + x
                                    + ", "
                                    + y
                                    + ", "
                                    + x
                                    + ", "
                                    + y
                                    + "]"));
            NpcSpawns back = spawns.again().spawns();
            same("read back, one fewer npc", before - 1, back.count());
            check(
                    "and it is gone",
                    back.all().stream().noneMatch(o -> o.x == x && o.y == y && o.z == z));
        }
        delete(npcs);
    }

    // --- plumbing --------------------------------------------------------------------------

    private static void delete(Path dir) throws Exception {
        try (Stream<Path> all = Files.walk(dir)) {
            for (Path p : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private static void check(String what, boolean ok) {
        if (ok) passed++;
        else failures.add(what);
    }

    private static void same(String what, Object expected, Object actual) {
        if (expected.equals(actual)) passed++;
        else failures.add(what + ": expected <" + expected + "> but was <" + actual + ">");
    }
}
