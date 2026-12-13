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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The Shop Manager's engine side, spoken to the way the shell speaks to it, against a server folder
 * this suite makes and throws away.
 *
 * <p>Like {@link ItemEngineTests} it saves, so the engine runs with a preferences node of its own
 * and a home folder inside the temporary directory, both removed at the end.
 *
 * <p>What it holds the engine to: a folder of shop files is edited with no cache and no links file,
 * and then nothing asks about links; a server's data/shops brings its links file and symbols; an
 * edit changes only its own line; undo takes back a link with the shop edit it came with; an npc
 * already linked is refused; a save over a file changed on disk is refused until forced; a new shop
 * is written like its neighbours; deleting a shop takes it out of every link.
 */
public final class ShopsEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;

    private static final String ARMOUR =
            String.join(
                    "\r\n",
                    "{",
                    "  \"title\": \"Horvik's Armour\",",
                    "  \"currency\": \"coins\",",
                    "  \"currencyLabel\": \"coins\",",
                    "  \"items\": [",
                    "    {\"item\": \"bronze_full_helm\", \"price\": 44, \"stock\": 100},",
                    "    {\"item\": \"mystery_thing\", \"price\": 5, \"stock\": 100},",
                    "    {\"item\": \"bronze_med_helm\", \"stock\": 100}",
                    "  ]",
                    "}",
                    "");

    private static final String RUNES =
            String.join(
                    "\r\n",
                    "{",
                    "  \"title\": \"Runes\",",
                    "  \"currency\": \"coins\",",
                    "  \"currencyLabel\": \"coins\",",
                    "  \"items\": []",
                    "}",
                    "");

    private static final String LINKS =
            String.join(
                    "\n",
                    "[",
                    "  {\"npcs\": [\"horvik\"], \"greeting\": \"Armour.\", \"shops\": [{\"shop\":"
                            + " \"armour\"}], \"comment\": \"a keeper\"}",
                    "]",
                    "");

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ucm-shops");
        Path server = dir.resolve("server");
        Path shops = server.resolve("data/shops");
        Files.createDirectories(shops);
        Files.writeString(shops.resolve("armour.json"), ARMOUR);
        Files.writeString(shops.resolve("runes.json"), RUNES);
        Files.writeString(server.resolve("data/shop-links.json"), LINKS);
        Path sym = server.resolve(".data/symbols");
        Files.createDirectories(sym);
        Files.writeString(
                sym.resolve("obj.sym"),
                "1139\tbronze_med_helm\n1155\tbronze_full_helm\n314\tfeather\n");
        Files.writeString(sym.resolve("npc.sym"), "2882\thorvik\n2883\tzeke\n");
        Files.writeString(sym.resolve("loc.sym"), "4875\tfood_stall\n");
        // A script that opens one shop by name and builds another's from a fixed start, as
        // Grace.kt and SkillTasks.kt do.
        Path scripts = server.resolve("src/main/kotlin/content");
        Files.createDirectories(scripts);
        Files.writeString(
                scripts.resolve("Masters.kt"),
                "fun open(kind: String) { openShop(\"ru$kind\"); say(\"armour, anyone?\") }\n");
        Files.writeString(scripts.resolve("Keeper.kt"), "fun talk() = openShop(\"armour\")\n");
        Path plain = dir.resolve("plain");
        Files.createDirectories(plain);
        Files.writeString(plain.resolve("general.json"), RUNES.replace("\r\n", "\n"));
        String node = "ucm-shops-test-" + ProcessHandle.current().pid();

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
            Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
            settings.put("cache", null);
            settings.putIfAbsent("worlds", List.of());
            settings.putIfAbsent("overrides", Map.of());
            ask(from, to, "settings.save", settings);
            plainFolder(from, to, plain);
            serverFolder(from, to, server, shops);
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

    /** Any folder of shop files, with no cache, no server and no links file. */
    private static void plainFolder(BufferedReader from, BufferedWriter to, Path plain)
            throws Exception {
        Map<String, Object> st = result(ask(from, to, "shops.state", Map.of()));
        check("with no folder, the state says so", st.get("folder") == null);
        check(
                "and listing asks for one",
                Json.str(ask(from, to, "shops.list", Map.of()), "error") != null);
        st = result(ask(from, to, "shops.chooseFolder", Map.of("path", plain.toString())));
        check(
                "a chosen folder is used, without links",
                plain.toString().equals(Json.str(st, "folder"))
                        && Boolean.FALSE.equals(st.get("links"))
                        && Boolean.FALSE.equals(st.get("fromServer")));
        List<Object> list = Json.list(result(ask(from, to, "shops.list", Map.of())), "shops");
        check("its shops are listed", list.size() == 1);
        Map<String, Object> doc = result(ask(from, to, "shops.open", Map.of("name", "general")));
        check(
                "a shop opens with no links panel",
                doc.get("links") == null && doc.get("code") == null);
        doc = edit(from, to, doc, Map.of("op", "top", "field", "title", "value", "General Store"));
        check("an edit makes it unsaved", Boolean.TRUE.equals(doc.get("dirty")));
        Map<String, Object> saved = result(ask(from, to, "shops.save", Map.of()));
        String text = Files.readString(plain.resolve("general.json"));
        check(
                "and it saves, LF kept",
                text.contains("\"title\": \"General Store\",\n") && !text.contains("\r"));
        check("the save says what it wrote", Json.str(saved, "said").startsWith("Saved "));
        check(
                "a linking edit is refused without a links file",
                Json.str(
                                ask(
                                        from,
                                        to,
                                        "shops.edit",
                                        Map.of(
                                                "version",
                                                num(
                                                        saved.get("document") instanceof Map<?, ?> m
                                                                ? m.get("version")
                                                                : null),
                                                "op",
                                                "linkNew",
                                                "kind",
                                                "npc",
                                                "id",
                                                1)),
                                "error")
                        != null);
    }

    /** A server's data/shops, which brings its links file and its symbols. */
    @SuppressWarnings("unchecked")
    private static void serverFolder(
            BufferedReader from, BufferedWriter to, Path server, Path shops) throws Exception {
        Map<String, Object> st =
                result(ask(from, to, "shops.chooseFolder", Map.of("path", shops.toString())));
        check(
                "a server's data/shops brings its links file",
                Boolean.TRUE.equals(st.get("links")) && Boolean.TRUE.equals(st.get("hasSymbols")));
        List<Object> list = Json.list(result(ask(from, to, "shops.list", Map.of())), "shops");
        Map<String, Object> armour = (Map<String, Object>) list.get(0);
        check(
                "the list says who opens each shop",
                "armour".equals(armour.get("name")) && num(armour, "links") == 1);
        Map<String, Object> runes = (Map<String, Object>) list.get(1);
        check(
                "a script naming a shop in quotes opens it, and words in a sentence do not",
                num(armour, "code") == 1);
        check("so does one building its name from a fixed start", num(runes, "code") == 1);
        check(
                "a shop a script opens cannot be deleted",
                Json.str(ask(from, to, "shops.delete", Map.of("name", "runes")), "error") != null
                        && Files.exists(shops.resolve("runes.json")));

        Map<String, Object> doc = result(ask(from, to, "shops.open", Map.of("name", "armour")));
        List<Object> items = Json.list(doc, "items");
        check(
                "an item the symbols know is resolved",
                num((Map<String, Object>) items.get(0), "itemId") == 1155
                        && ((Map<String, Object>) items.get(0)).get("problem") == null);
        check(
                "an item they do not know is one the server skips",
                String.valueOf(((Map<String, Object>) items.get(1)).get("problem"))
                        .contains("skips"));
        check(
                "an item without a price stops the shop loading",
                String.valueOf(((Map<String, Object>) items.get(2)).get("problem"))
                        .contains("cannot load"));
        Map<String, Object> links = Json.obj(doc, "links");
        List<Object> entries = Json.list(links, "entries");
        check("the shop's link is shown", entries.size() == 1);
        Map<String, Object> npc =
                (Map<String, Object>)
                        Json.list((Map<String, Object>) entries.get(0), "npcs").get(0);
        check("its npc is named by symbol and id", num(npc, "id") == 2882);

        Map<String, Object> stale =
                ask(
                        from,
                        to,
                        "shops.edit",
                        Map.of("version", num(doc, "version") - 1, "op", "remove", "index", 0));
        check("an edit against an old document is refused", Json.str(stale, "error") != null);

        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of("op", "item", "index", 2, "field", "price", "value", "1,200"));
        check(
                "a price is set, written as a plain number",
                num((Map<String, Object>) Json.list(doc, "items").get(2), "price") == 1200);
        check(
                "a price that is not a whole number is refused",
                Json.str(
                                ask(
                                        from,
                                        to,
                                        "shops.edit",
                                        Map.of(
                                                "version", num(doc, "version"),
                                                "op", "item",
                                                "index", 0,
                                                "field", "price",
                                                "value", "lots")),
                                "error")
                        != null);
        doc = edit(from, to, doc, Map.of("op", "add", "index", 99, "itemId", 314));
        Map<String, Object> added = (Map<String, Object>) Json.list(doc, "items").get(3);
        check(
                "an added item is named by symbol, with the shop's usual stock",
                "feather".equals(added.get("symbol")) && num(added, "stock") == 100);

        Map<String, Object> taken =
                ask(
                        from,
                        to,
                        "shops.edit",
                        Map.of(
                                "version",
                                num(doc, "version"),
                                "op",
                                "linkNew",
                                "kind",
                                "npc",
                                "id",
                                2882));
        check(
                "an npc another link has is refused",
                String.valueOf(Json.str(taken, "error")).contains("already opens"));
        doc = edit(from, to, doc, Map.of("op", "linkNew", "kind", "loc", "id", 4875));
        entries = Json.list(Json.obj(doc, "links"), "entries");
        check("an object links the shop", entries.size() == 2);
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of(
                                "op",
                                "linkSet",
                                "entry",
                                1,
                                "field",
                                "locOption",
                                "value",
                                "Browse"));
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of(
                                "op",
                                "linkSet",
                                "entry",
                                1,
                                "field",
                                "locOption",
                                "value",
                                "Steal-from"));

        doc = result(ask(from, to, "shops.undo", Map.of()));
        doc = result(ask(from, to, "shops.undo", Map.of()));
        check("undo takes the link back", Json.list(Json.obj(doc, "links"), "entries").size() == 1);
        doc = result(ask(from, to, "shops.redo", Map.of()));
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of(
                                "op",
                                "linkSet",
                                "entry",
                                1,
                                "field",
                                "locOption",
                                "value",
                                "Steal-from"));

        Map<String, Object> saved = result(ask(from, to, "shops.save", Map.of()));
        String shop = Files.readString(shops.resolve("armour.json"));
        String linksText = Files.readString(server.resolve("data/shop-links.json"));
        check(
                "the shop saves, its edits on their own lines",
                shop.equals(
                        ARMOUR.replace(
                                "{\"item\": \"bronze_med_helm\", \"stock\": 100}",
                                "{\"item\": \"bronze_med_helm\", \"stock\": 100, \"price\":"
                                        + " 1200},\r\n    {\"item\": \"feather\", \"price\":"
                                        + " 1, \"stock\": 100}")));
        check(
                "the links file saves with the new link, LF kept",
                linksText.equals(
                        LINKS.replace(
                                "\"comment\": \"a keeper\"}\n",
                                "\"comment\": \"a keeper\"},\n  {\"locs\": [\"food_stall\"],"
                                        + " \"locOption\": \"Steal-from\", \"shops\": [{\"shop\":"
                                        + " \"armour\"}]}\n")));
        check("the save names both files", Json.str(saved, "said").contains(" and "));
        doc = (Map<String, Object>) saved.get("document");

        Files.writeString(shops.resolve("armour.json"), shop.replace("Horvik's", "Someone's"));
        doc = edit(from, to, doc, Map.of("op", "remove", "index", 3));
        Map<String, Object> conflict = result(ask(from, to, "shops.save", Map.of()));
        check("a save over a changed file is refused", conflict.get("conflict") != null);
        result(ask(from, to, "shops.save", Map.of("force", true)));
        check(
                "until it is forced",
                !Files.readString(shops.resolve("armour.json")).contains("feather"));

        doc =
                result(
                        ask(
                                from,
                                to,
                                "shops.create",
                                Map.of("name", "feathers", "title", "Feathers")));
        check(
                "a new shop is open and not yet on disk",
                Boolean.TRUE.equals(doc.get("isNew"))
                        && !Files.exists(shops.resolve("feathers.json")));
        Map<String, Object> dupe =
                ask(from, to, "shops.create", Map.of("name", "runes", "title", "X"));
        check("a name already taken is refused", Json.str(dupe, "error") != null);
        doc = edit(from, to, doc, Map.of("op", "linkNew", "kind", "npc", "id", 2883));
        result(ask(from, to, "shops.save", Map.of()));
        String made = Files.readString(shops.resolve("feathers.json"));
        check(
                "and it is written like its neighbours, CRLF",
                made.startsWith("{\r\n  \"title\": \"Feathers\",\r\n  \"currency\": \"coins\","));

        Map<String, Object> plan =
                result(ask(from, to, "shops.deletePlan", Map.of("name", "feathers")));
        check("deleting says which links lose it", Json.list(plan, "links").size() == 1);
        result(ask(from, to, "shops.delete", Map.of("name", "feathers")));
        check(
                "and deleting removes the file and its link",
                !Files.exists(shops.resolve("feathers.json"))
                        && !Files.readString(server.resolve("data/shop-links.json"))
                                .contains("zeke"));
    }

    private static Map<String, Object> edit(
            BufferedReader from,
            BufferedWriter to,
            Map<String, Object> doc,
            Map<String, Object> change)
            throws Exception {
        Map<String, Object> p = new LinkedHashMap<>(change);
        p.put("version", num(doc, "version"));
        Map<String, Object> reply = ask(from, to, "shops.edit", p);
        if (Json.str(reply, "error") != null)
            throw new AssertionError(change + ": " + Json.str(reply, "error"));
        return result(reply);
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

    /** A reply by id; events the engine sends in between are skipped. */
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
