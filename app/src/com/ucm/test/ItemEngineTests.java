package com.ucm.test;

import com.ucm.engine.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The Item Manager's engine side, spoken to the way the shell speaks to it, against a cache this
 * suite makes and throws away.
 *
 * <p>Unlike {@link EngineTests} this one saves, so nothing it touches is real: the engine runs with
 * a preferences node of its own and a home folder inside the temporary directory (which is where
 * the shared name index writes), and both are removed at the end.
 *
 * <p>What it holds the engine to is the Swing editor's rules: a patch is the whole definition and
 * the stock layer is never written; the equipment bonuses wait for Save and are not in the undo
 * history; a save over a file that changed since it was opened is refused until it is forced; a
 * copy never carries the keys that tie an item to another one; an edit against a stale document is
 * refused.
 */
public final class ItemEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + what);
        } else {
            failures.add(what);
            System.out.println("  FAIL  " + what);
        }
    }

    private static final String STOCK_100 =
            String.join(
                    "\n",
                    "id = 100",
                    "name = \"Test sword\"",
                    "cost = 250",
                    "inventory_model = 1",
                    "noted_id = 400",
                    "placeholder_id = 500",
                    "interface_options = [",
                    "\t\"\",",
                    "\t\"Wield\",",
                    "\t\"\",",
                    "\t\"\",",
                    "\t\"Drop\",",
                    "]",
                    "");

    private static final String STOCK_101 = "id = 101\nname = \"Plain thing\"\ncost = 1\n";

    private static final String ITEM_INFO =
            String.join(
                    "\n",
                    "[",
                    "  {",
                    "    \"name\": \"Test sword\",",
                    "    \"id\": 100,",
                    "    \"equip_slot\": 3,",
                    "    \"slash_attack_bonus\": 10,",
                    "    \"weight\": 1.5",
                    "  },",
                    "  {",
                    "    \"name\": \"Plain thing\",",
                    "    \"id\": 101",
                    "  }",
                    "]",
                    "");

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ucm-items");
        Path toml = dir.resolve("data/cache/toml");
        Path stock = toml.resolve("0_jagex/item");
        Files.createDirectories(stock);
        Files.writeString(stock.resolve("100.toml"), STOCK_100);
        Files.writeString(stock.resolve("101.toml"), STOCK_101);
        Path info = dir.resolve("data/items/item_info.json");
        Files.createDirectories(info.getParent());
        Files.writeString(info, ITEM_INFO);
        String node = "ucm-items-test-" + ProcessHandle.current().pid();

        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        javaExe,
                        "-Djava.awt.headless=true",
                        "-Ducm.prefs.node=" + node,
                        "-Duser.home=" + dir.resolve("home"),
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
            run(from, to, toml, info);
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
    private static void run(BufferedReader from, BufferedWriter to, Path toml, Path info)
            throws Exception {
        Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
        settings.put("cache", toml.toString());
        settings.putIfAbsent("worlds", List.of());
        settings.putIfAbsent("overrides", Map.of());
        ask(from, to, "settings.save", settings);

        Map<String, Object> st = result(ask(from, to, "items.state", Map.of()));
        check(
                "the engine follows the cache setting",
                Boolean.TRUE.equals(st.get("hasCache")) && num(st, "count") == 2);
        List<Object> ids = Json.list(result(ask(from, to, "items.list", Map.of())), "ids");
        check(
                "items.list gives every id",
                ids.size() == 2 && num(ids.get(0)) == 100 && num(ids.get(1)) == 101);

        Map<String, Object> doc = result(ask(from, to, "items.open", Map.of("id", 100)));
        check("an item opens with its name", "Test sword".equals(Json.str(doc, "name")));
        check(
                "a stock item says where edits will go",
                Boolean.FALSE.equals(doc.get("patched"))
                        && "1_patches/item/100.toml".equals(Json.str(doc, "writesTo")));
        check(
                "the option slots are read as the client indexes them",
                List.of("", "Wield", "", "", "Drop", "", "").equals(Json.list(doc, "options")));
        Map<String, Object> stats = Json.obj(doc, "stats");
        check(
                "equipment stats come from the server's file",
                stats != null && "Weapon".equals(Json.str(stats, "slot")));

        Map<String, Object> stale =
                ask(
                        from,
                        to,
                        "items.edit",
                        Map.of(
                                "version",
                                num(doc, "version") - 1,
                                "op",
                                "set",
                                "key",
                                "name",
                                "value",
                                "X"));
        check("an edit against an old document is refused", Json.str(stale, "error") != null);

        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of("op", "set", "key", "name", "value", "Test \"sword\" plus"));
        check(
                "a text field is written quoted, quotes escaped",
                "Test \"sword\" plus".equals(Json.str(doc, "name"))
                        && Boolean.TRUE.equals(doc.get("dirty")));
        Map<String, Object> bad =
                ask(
                        from,
                        to,
                        "items.edit",
                        Map.of(
                                "version",
                                num(doc, "version"),
                                "op",
                                "set",
                                "key",
                                "cost",
                                "value",
                                "abc"));
        check(
                "a number field refuses words",
                Json.str(bad, "error") != null && Json.str(bad, "error").contains("whole number"));

        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of(
                                "op",
                                "options",
                                "values",
                                List.of("", "Wield", "Inspect", "", "Drop", "", "")));
        check("options are written back", "Inspect".equals(Json.list(doc, "options").get(2)));
        doc = edit(from, to, doc, Map.of("op", "addRecolour", "from", 500));
        Map<String, Object> twice =
                ask(
                        from,
                        to,
                        "items.edit",
                        Map.of("version", num(doc, "version"), "op", "addRecolour", "from", 500));
        check("a colour is recoloured once", Json.str(twice, "error") != null);
        doc = edit(from, to, doc, Map.of("op", "recolour", "index", 0, "to", 900));
        check(
                "a recolour takes its replacement",
                List.of(List.of(500L, 900L)).equals(Json.list(doc, "recolours")));
        doc = result(ask(from, to, "items.undo", Map.of()));
        check(
                "undo takes it back",
                List.of(List.of(500L, 500L)).equals(Json.list(doc, "recolours")));
        doc = result(ask(from, to, "items.redo", Map.of()));
        check(
                "redo puts it back",
                List.of(List.of(500L, 900L)).equals(Json.list(doc, "recolours")));
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of(
                                "op",
                                "setRecolours",
                                "pairs",
                                List.of(List.of(500, 901), List.of(600, 700))));
        check(
                "setRecolours writes every pair at once",
                List.of(List.of(500L, 901L), List.of(600L, 700L))
                        .equals(Json.list(doc, "recolours")));
        Map<String, Object> twiceFrom =
                ask(
                        from,
                        to,
                        "items.edit",
                        Map.of(
                                "version",
                                num(doc, "version"),
                                "op",
                                "setRecolours",
                                "pairs",
                                List.of(List.of(500, 1), List.of(500, 2))));
        check(
                "setRecolours refuses a colour recoloured twice",
                Json.str(twiceFrom, "error") != null);
        doc = result(ask(from, to, "items.undo", Map.of()));
        check(
                "one undo takes the whole set back",
                List.of(List.of(500L, 900L)).equals(Json.list(doc, "recolours")));
        doc = edit(from, to, doc, Map.of("op", "addParams"));
        doc = edit(from, to, doc, Map.of("op", "addParam", "key", "14"));
        doc = edit(from, to, doc, Map.of("op", "setParam", "key", "14", "value", "7"));
        List<Object> params = Json.list(doc, "params");
        check(
                "a param keeps its int(...) wrapper",
                params.size() == 1
                        && "int(7)".equals(Json.str((Map<String, Object>) params.get(0), "raw")));

        doc = edit(from, to, doc, Map.of("op", "stat", "key", "slash_attack_bonus", "value", "25"));
        check("a bonus is held until Save", num(doc, "statsPending") == 1);
        boolean canUndoBefore = Boolean.TRUE.equals(doc.get("canUndo"));
        doc = result(ask(from, to, "items.undo", Map.of()));
        check(
                "undo leaves a pending bonus alone - it is the server's file",
                canUndoBefore && num(doc, "statsPending") == 1);
        doc = result(ask(from, to, "items.redo", Map.of()));

        String stockBefore = Files.readString(toml.resolve("0_jagex/item/100.toml"));
        Map<String, Object> saved = result(ask(from, to, "items.save", Map.of()));
        Path patch = toml.resolve("1_patches/item/100.toml");
        String written = Files.exists(patch) ? Files.readString(patch) : "";
        check(
                "save writes the patch",
                Files.exists(patch) && Json.list(saved, "written").size() == 2);
        check(
                "the patch is the whole definition, not the edits",
                written.contains("cost = 250")
                        && written.contains("noted_id = 400")
                        && written.contains("replace_color = [[500, 900]]")
                        && written.contains("name = \"Test \\\"sword\\\" plus\""));
        check(
                "the stock layer is never written",
                stockBefore.equals(Files.readString(toml.resolve("0_jagex/item/100.toml"))));
        String infoAfter = Files.readString(info);
        check(
                "the bonus reaches the server's file",
                infoAfter.contains("\"slash_attack_bonus\": 25"));
        check(
                "and nothing else in it moves",
                infoAfter
                        .replace("\"slash_attack_bonus\": 25", "\"slash_attack_bonus\": 10")
                        .equals(ITEM_INFO));
        doc = Json.obj(saved, "document");
        check(
                "after saving nothing is unsaved",
                Boolean.FALSE.equals(doc.get("dirty")) && Boolean.TRUE.equals(doc.get("patched")));

        // Someone else writes the file; this editor must not overwrite it unasked.
        Files.writeString(patch, written + "# changed by someone else\n");
        doc = edit(from, to, doc, Map.of("op", "set", "key", "cost", "value", "300"));
        Map<String, Object> conflict = result(ask(from, to, "items.save", Map.of()));
        check(
                "a file changed on disk is not overwritten unasked",
                conflict.get("conflict") != null
                        && Files.readString(patch).contains("# changed by someone else"));
        Map<String, Object> forced = result(ask(from, to, "items.save", Map.of("force", true)));
        check(
                "and is when asked",
                forced.get("document") != null && Files.readString(patch).contains("cost = 300"));

        Map<String, Object> next = result(ask(from, to, "items.nextFreeId", Map.of()));
        check("the next free id is above the highest", num(next, "id") == 102);
        result(ask(from, to, "items.saveAs", Map.of("id", 102)));
        String copy = Files.readString(toml.resolve("1_patches/item/102.toml"));
        check(
                "save as writes under the new id",
                copy.startsWith("id = 102") || copy.contains("\nid = 102"));
        check(
                "and leaves the links to another item behind",
                !copy.contains("noted_id") && !copy.contains("placeholder_id"));
        Map<String, Object> again = result(ask(from, to, "items.saveAs", Map.of("id", 102)));
        check("an existing file is not overwritten unasked", again.get("exists") != null);
        result(ask(from, to, "items.saveAs", Map.of("id", 102, "overwrite", true)));

        Map<String, Object> dup = result(ask(from, to, "items.duplicate", Map.of("id", 103)));
        String dupText = Files.readString(toml.resolve("1_patches/item/103.toml"));
        check(
                "duplicate copies into a new patch",
                num(dup, "id") == 103 && dupText.contains("Test \\\"sword\\\" plus"));
        check(
                "without the links either",
                !dupText.contains("noted_id") && !dupText.contains("placeholder_id"));

        doc = result(ask(from, to, "items.open", Map.of("id", 101)));
        doc = edit(from, to, doc, Map.of("op", "set", "key", "name", "value", "Changed"));
        doc = result(ask(from, to, "items.revert", Map.of()));
        check(
                "revert drops unsaved work",
                "Plain thing".equals(Json.str(doc, "name"))
                        && Boolean.FALSE.equals(doc.get("dirty")));
        check("an item with no stats has no stats card", doc.get("stats") == null);
        check("reverting wrote nothing", !Files.exists(toml.resolve("1_patches/item/101.toml")));
    }

    private static Map<String, Object> edit(
            BufferedReader from,
            BufferedWriter to,
            Map<String, Object> doc,
            Map<String, Object> change)
            throws Exception {
        Map<String, Object> p = new java.util.LinkedHashMap<>(change);
        p.put("version", num(doc, "version"));
        Map<String, Object> reply = ask(from, to, "items.edit", p);
        if (Json.str(reply, "error") != null)
            throw new AssertionError(change + ": " + Json.str(reply, "error"));
        return result(reply);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Map<String, Object> reply) {
        if (Json.str(reply, "error") != null) throw new AssertionError(Json.str(reply, "error"));
        return (Map<String, Object>) reply.get("result");
    }

    private static long num(Map<String, Object> m, String key) {
        return num(m.get(key));
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    /** A reply by id; events the engine sends in between (a name index finishing) are skipped. */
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
