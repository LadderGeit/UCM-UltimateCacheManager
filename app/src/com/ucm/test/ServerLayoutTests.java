package com.ucm.test;

import com.ucm.packed.CustomItems;
import com.ucm.packed.CustomMaps;
import com.ucm.packed.CustomNpcs;
import com.ucm.packed.CustomObjects;
import com.ucm.packed.ServerLayout;
import com.ucm.packed.ServerSpawns;
import com.ucm.toml.NpcSpawns;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.stream.Stream;

/**
 * Where a packed cache's server keeps its files (ServerLayout): found where the default layout
 * keeps them, or set in Settings for a server laid out differently.
 *
 * <p>java -cp out;..\lib\* com.ucm.test.ServerLayoutTests
 *
 * <p>The defaults are checked against the helpers every editor used before the paths could be set
 * (CustomMaps, CustomItems, CustomNpcs, CustomObjects), whose own suites still pass through
 * ServerLayout. A server with every folder somewhere else is then read and saved into through its
 * set paths, and nothing is written where the defaults would have put it.
 */
public final class ServerLayoutTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static final IntFunction<String> NAME_OF = id -> Map.of(100, "Guard").get(id);

    public static void main(String[] args) throws Exception {
        theDefaultsAreTheStandardLayout();
        aServerFolderOrItsRepositoryFindsTheSame();
        withoutACustomsFolderNothingIsSaved();
        aCacheOnItsOwnHasNoServer();
        everySetPathIsUsed();
        aSetPathThatIsNotThereIsNotUsed();
        aServerLaidOutDifferentlyIsReadAndSavedWhereSet();
        pathsAreShownAsTheServerSeesThem();

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a throwaway server -----------------------------------------------------------------

    /** A folder that passes for a packed cache: Js5Cache.isCache looks for these two files. */
    private static void cache(Path dir) throws Exception {
        Files.createDirectories(dir);
        Files.write(dir.resolve("main_file_cache.dat2"), new byte[0]);
        Files.write(dir.resolve("main_file_cache.idx255"), new byte[0]);
    }

    /** The default layout: .data/cache/{client,game,vanilla}, .data/symbols, customs and data. */
    private static Path standardServer() throws Exception {
        Path s = Files.createTempDirectory("ucm-layout").toAbsolutePath().normalize();
        cache(s.resolve(".data/cache/client"));
        cache(s.resolve(".data/cache/game"));
        cache(s.resolve(".data/cache/vanilla"));
        Files.createDirectories(s.resolve(".data/symbols"));
        Files.createDirectories(s.resolve("customs"));
        Files.createDirectories(s.resolve("data/drops/caskets"));
        Files.createDirectories(s.resolve("data/npcs"));
        return s;
    }

    // --- cases ------------------------------------------------------------------------------

    private static void theDefaultsAreTheStandardLayout() throws Exception {
        Path s = standardServer();
        Path client = s.resolve(".data/cache/client");
        ServerLayout l = ServerLayout.of(s, Map.of());
        same("the client cache is found in the server folder", client, l.clientCache());
        same("the server folder is three up from it", s, l.server());
        same("the game cache is beside it", s.resolve(".data/cache/game"), l.gameCache());
        same("and the vanilla cache", s.resolve(".data/cache/vanilla"), l.vanillaCache());
        same("symbols are in .data/symbols", s.resolve(".data/symbols"), l.symbols());
        for (String kind : List.of("maps", "items", "npcs", "objects", "models", "interfaces")) {
            same("customs/" + kind, s.resolve("customs").resolve(kind), l.path(kind));
        }
        same("drop tables are data/drops", s.resolve("data/drops"), l.drops());
        same("mystery boxes are its caskets", s.resolve("data/drops/caskets"), l.caskets());
        same("spawns are in data/npcs", s.resolve("data/npcs"), l.npcData());
        same("combat is data/combat", s.resolve("data/combat"), l.combat());
        same("untradeables", s.resolve("data/items/untradeables.json"), l.untradeables());
        same("pets", s.resolve("data/pets/pets.json"), l.pets());

        // What every editor used before: the same paths.
        same("CustomMaps.folderFor", l.customMaps(), CustomMaps.folderFor(client));
        same("CustomMaps.vanillaFor", l.vanillaCache(), CustomMaps.vanillaFor(client));
        same("CustomItems.folderFor", l.customItems(), CustomItems.folderFor(client));
        same("CustomItems.symbolsFor", l.symbols(), CustomItems.symbolsFor(client));
        same("CustomNpcs.folderFor", l.customNpcs(), CustomNpcs.folderFor(client));
        same("CustomNpcs.gameCacheFor", l.gameCache(), CustomNpcs.gameCacheFor(client));
        same("CustomObjects.objectsFor", l.customObjects(), CustomObjects.objectsFor(client));
        same("CustomObjects.modelsFor", l.customModels(), CustomObjects.modelsFor(client));
        check("nothing is set", ServerLayout.KEYS.stream().noneMatch(k -> l.isSet(k.id())));
        same(
                "chosen as the cache itself, the same server",
                s,
                ServerLayout.of(client, Map.of()).server());
        same(
                "a delete searches data and customs",
                List.of(s.resolve("data"), s.resolve("customs")),
                l.searched());
        delete(s);
    }

    private static void aServerFolderOrItsRepositoryFindsTheSame() throws Exception {
        Path repo = Files.createTempDirectory("ucm-layout-repo").toAbsolutePath().normalize();
        Path s = repo.resolve("game-server");
        cache(s.resolve(".data/cache/client"));
        Files.createDirectories(s.resolve("customs"));
        ServerLayout l = ServerLayout.of(repo, Map.of());
        same(
                "a repository holding the server finds its cache",
                s.resolve(".data/cache/client"),
                l.clientCache());
        same("and the server folder in it, not the repository", s, l.server());
        same("and saves into its customs", s.resolve("customs/items"), l.customItems());
        delete(repo);
    }

    private static void withoutACustomsFolderNothingIsSaved() throws Exception {
        Path s = standardServer();
        Files.delete(s.resolve("customs"));
        ServerLayout l = ServerLayout.of(s, Map.of());
        check(
                "no customs folder: no custom folder to save into",
                l.customMaps() == null
                        && l.customItems() == null
                        && l.customNpcs() == null
                        && l.customInterfaces() == null);
        same("but the server's data is still read", s.resolve("data/drops"), l.drops());
        delete(s);
    }

    private static void aCacheOnItsOwnHasNoServer() throws Exception {
        Path c = Files.createTempDirectory("ucm-layout-cache").toAbsolutePath().normalize();
        cache(c);
        ServerLayout l = ServerLayout.of(c, Map.of());
        same("the cache is itself", c, l.clientCache());
        check("a cache on its own has no server", l.server() == null);
        check(
                "and nowhere to save",
                l.customMaps() == null
                        && l.customItems() == null
                        && l.npcData() == null
                        && l.drops() == null);
        check("so no server spawns are read", ServerSpawns.read(l, NAME_OF) == null);
        same("a missing path is named as the server would have it", "data/drops", l.where("drops"));
        delete(c);
    }

    private static void everySetPathIsUsed() throws Exception {
        Path s = standardServer();
        Path elsewhere = Files.createTempDirectory("ucm-layout-set").toAbsolutePath().normalize();
        Map<String, Path> set = new LinkedHashMap<>();
        for (ServerLayout.Key k : ServerLayout.KEYS) {
            // A file in a folder of its own, as untradeables.json is in data/items.
            Path p =
                    k.kind() == ServerLayout.Kind.FILE
                            ? elsewhere.resolve(k.id()).resolve(k.id() + ".json")
                            : elsewhere.resolve(k.id());
            switch (k.kind()) {
                case CACHE -> cache(p);
                case FOLDER -> Files.createDirectories(p);
                case FILE -> {
                    Files.createDirectories(p.getParent());
                    Files.writeString(p, "[]");
                }
                case SAVES -> {
                    /* its parent, elsewhere, is there: the first save makes it */
                }
            }
            set.put(k.id(), p);
        }
        ServerLayout l = ServerLayout.of(s, set);
        for (ServerLayout.Key k : ServerLayout.KEYS) {
            same(k.id() + " is where it was set", set.get(k.id()), l.path(k.id()));
            check(k.id() + " counts as set and there", l.isSet(k.id()) && l.present(k.id()));
        }
        same(
                "unset, the client cache would be found where it was",
                s.resolve(".data/cache/client"),
                l.found("client"));
        same("the client cache", elsewhere.resolve("client"), l.clientCache());
        same("the server", elsewhere.resolve("server"), l.server());
        same("the game cache", elsewhere.resolve("game"), l.gameCache());
        same("the vanilla cache", elsewhere.resolve("vanilla"), l.vanillaCache());
        same("symbols", elsewhere.resolve("symbols"), l.symbols());
        same("maps", elsewhere.resolve("maps"), l.customMaps());
        same("items", elsewhere.resolve("items"), l.customItems());
        same("npcs", elsewhere.resolve("npcs"), l.customNpcs());
        same("objects", elsewhere.resolve("objects"), l.customObjects());
        same("models", elsewhere.resolve("models"), l.customModels());
        same("interfaces", elsewhere.resolve("interfaces"), l.customInterfaces());
        same("drops", elsewhere.resolve("drops"), l.drops());
        same("npc spawns", elsewhere.resolve("npcData"), l.npcData());
        same("combat", elsewhere.resolve("combat"), l.combat());
        same("untradeables", set.get("untradeables"), l.untradeables());
        same("pets", set.get("pets"), l.pets());
        check(
                "a set server moves what is found from it",
                ServerLayout.of(s, Map.of("server", elsewhere.resolve("server")))
                        .npcData()
                        .equals(elsewhere.resolve("server/data/npcs")));
        check(
                "a delete also searches the set data and scripts folders",
                l.searched().contains(elsewhere.resolve("drops"))
                        && l.searched().contains(elsewhere.resolve("scripts")));
        delete(s);
        delete(elsewhere);
    }

    private static void aSetPathThatIsNotThereIsNotUsed() throws Exception {
        Path s = standardServer();
        Path gone = s.resolve("nowhere/at/all");
        ServerLayout l =
                ServerLayout.of(
                        s, Map.of("client", gone, "vanilla", gone, "drops", gone, "items", gone));
        check("a client cache that is not one is not read", l.clientCache() == null);
        check("nor a vanilla cache", l.vanillaCache() == null);
        check("nor a drop tables folder", l.drops() == null);
        check(
                "a save folder whose parent is not there is not saved into",
                l.customItems() == null && !l.present("items"));
        ServerLayout made = ServerLayout.of(s, Map.of("items", s.resolve("customs/new-items")));
        check(
                "one whose parent is there is, as the first save makes it",
                s.resolve("customs/new-items").equals(made.customItems()));
        delete(s);
    }

    /**
     * A server with nothing where the default layout keeps it: its cache in cache/client, its
     * custom npcs, spawns and symbols under content. With those paths set, its spawns are read, a
     * custom npc is placed by its symbol, and the save lands in its own spawns file; nothing
     * appears at data/npcs.
     */
    private static void aServerLaidOutDifferentlyIsReadAndSavedWhereSet() throws Exception {
        Path s = Files.createTempDirectory("ucm-layout-other").toAbsolutePath().normalize();
        cache(s.resolve("cache/client"));
        Path spawnsDir = s.resolve("content/world/npc-spawns");
        Path customNpcs = s.resolve("content/custom/npcs");
        Path names = s.resolve("content/names");
        Files.createDirectories(spawnsDir);
        Files.createDirectories(customNpcs);
        Files.createDirectories(names);
        Files.writeString(names.resolve("npc.sym"), "100\tguard\n");
        Files.writeString(
                customNpcs.resolve("60000 my guard.json"),
                "{\"id\": 60000, \"symbol\": \"my_guard\", \"copyFrom\": \"guard\"}\n");
        String spawnsText =
                "[\r\n"
                    + "  {\"npc\": \"guard\", \"x\": 3200, \"z\": 3200, \"level\": 0, \"facing\":"
                    + " \"south\"}\r\n"
                    + "]\r\n";
        Files.writeString(spawnsDir.resolve("spawns.json"), spawnsText);

        ServerLayout found = ServerLayout.of(s, Map.of());
        check(
                "found alone, its cache is not where the default layout's is",
                found.clientCache() == null);
        ServerLayout l =
                ServerLayout.of(
                        s,
                        Map.of(
                                "client",
                                s.resolve("cache/client"),
                                "npcData",
                                spawnsDir,
                                "npcs",
                                customNpcs,
                                "symbols",
                                names));
        same("with its cache set, the folder chosen is the server", s, l.server());
        same(
                "the game cache is looked for beside the set client cache",
                s.resolve("cache/game"),
                l.path("game"));
        check("no customs folder: maps stay read-only", l.customMaps() == null);
        same("but its custom npcs are where set", customNpcs, l.customNpcs());

        ServerSpawns spawns = ServerSpawns.read(l, NAME_OF);
        check(
                "its spawns are read from the set folder",
                spawns != null && spawns.spawns().count() == 1);
        same(
                "a new npc goes into the set spawns file",
                spawnsDir.resolve("spawns.json"),
                spawns.addedFile());
        NpcSpawns n = spawns.spawns();
        n.add(spawns.addedFile(), 60000, "", 3210, 3211, 0);
        check("the save writes one file", spawns.save(n) == 1);
        String after = Files.readString(spawnsDir.resolve("spawns.json"), StandardCharsets.UTF_8);
        check(
                "the custom npc is placed by the symbol in the set customs folder",
                after.contains("\"npc\": \"my_guard\""));
        check(
                "nothing is written where the defaults would have put it",
                !Files.exists(s.resolve("data")));
        check(
                "read back through the layout, both npcs stand",
                ServerSpawns.read(l, NAME_OF).spawns().count() == 2);
        List<Path> searched = l.searched();
        check(
                "a delete searches the set folders, each once",
                searched.contains(spawnsDir)
                        && searched.contains(customNpcs)
                        && searched.size() == 2);
        delete(s);
    }

    private static void pathsAreShownAsTheServerSeesThem() throws Exception {
        Path s = standardServer();
        Path outside = Files.createTempDirectory("ucm-layout-out").toAbsolutePath().normalize();
        ServerLayout l = ServerLayout.of(s, Map.of("items", outside.resolve("items")));
        same(
                "inside the server: relative, with forward slashes",
                "customs/npcs/60000 x.json",
                l.display(s.resolve("customs/npcs/60000 x.json")));
        same(
                "outside it: in full",
                outside.resolve("items/1 a.json").toString(),
                l.display(outside.resolve("items/1 a.json")));
        same("a folder by key", "data/npcs", l.where("npcData"));
        delete(s);
        delete(outside);
    }

    // --- helpers ----------------------------------------------------------------------------

    private static void delete(Path dir) throws Exception {
        if (!Files.exists(dir)) return;
        try (Stream<Path> all = Files.walk(dir)) {
            for (Path p : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private static void check(String what, boolean ok) {
        if (ok) passed++;
        else failures.add(what);
    }

    private static void same(String what, Object expected, Object actual) {
        if (expected == null ? actual == null : expected.equals(actual)) passed++;
        else failures.add(what + ": expected <" + expected + "> but was <" + actual + ">");
    }
}
