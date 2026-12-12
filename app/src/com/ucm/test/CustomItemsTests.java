package com.ucm.test;

import com.ucm.item.ItemToml;
import com.ucm.packed.CustomItems;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Saving Item Manager edits into a server's customs/items (CustomItems).
 *
 * <p>java -cp out;..\lib\* com.ucm.test.CustomItemsTests ["&lt;server folder&gt;"]
 *
 * <p>The optional check proves the port of the server's packing: given a server folder (the
 * server's own, with customs/items, .data/symbols and the client cache its last start built), every
 * custom item is opened as the server built it and saved unchanged, which must find nothing to
 * write. The cases below use small hand-made items, so they run anywhere.
 */
public final class CustomItemsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        aGameItemBecomesANewCustomItem();
        aCustomItemChangesInPlaceAndOnlyThere();
        aNewInventoryModelKeepsTheEditsView();
        paramsKeepTheNamesTheFileUses();
        whatTheFormatCannotSayIsRefused();
        tradeableSaves();
        anItemMadeStackableSaves();
        aMissingModelIsRefused();
        aFileNewerThanTheViewIsRefused();
        newIdsAreChecked();
        anEditOfAGameItemIsNoCustomItem();
        realServer(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a small game ---------------------------------------------------------------------

    private static final int WHIP = 100, BOOTS = 200;
    private static final Set<Integer> MODELS = Set.of(500, 501, 502, 600, 601);

    /**
     * An item definition as the cache holds it: name, inventory model, zoom, recolours, worn model,
     * params.
     */
    private static byte[] item(
            String name,
            int model,
            int zoom,
            int[][] recolours,
            int male,
            Map<Integer, Integer> params) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(2);
        b.writeBytes((name + "\0").getBytes(StandardCharsets.ISO_8859_1));
        b.write(44);
        int32(b, model);
        b.write(4);
        b.write(zoom >> 8);
        b.write(zoom);
        b.write(5);
        b.write(0);
        b.write(200);
        if (recolours.length > 0) {
            b.write(40);
            b.write(recolours.length);
            for (int[] r : recolours) {
                b.write(r[0] >> 8);
                b.write(r[0]);
                b.write(r[1] >> 8);
                b.write(r[1]);
            }
        }
        if (male >= 0) {
            b.write(45);
            int32(b, male);
            b.write(0);
        }
        b.write(35);
        b.writeBytes("Wield\0".getBytes(StandardCharsets.ISO_8859_1));
        b.write(65); // tradeable
        if (!params.isEmpty()) {
            b.write(249);
            b.write(params.size());
            for (Map.Entry<Integer, Integer> p : params.entrySet()) {
                b.write(0);
                b.write(p.getKey() >> 16);
                b.write(p.getKey() >> 8);
                b.write(p.getKey());
                int32(b, p.getValue());
            }
        }
        b.write(0);
        return b.toByteArray();
    }

    private static void int32(ByteArrayOutputStream b, int v) {
        b.write(v >> 24);
        b.write(v >> 16);
        b.write(v >> 8);
        b.write(v);
    }

    private static final Map<Integer, byte[]> ITEMS = new HashMap<>();

    static {
        ITEMS.put(WHIP, item("Whip", 500, 840, new int[][] {{10, 20}}, 501, Map.of(10, 82)));
        ITEMS.put(BOOTS, item("Boots", 600, 900, new int[0][], 601, Map.of()));
    }

    private static final CustomItems.Game GAME =
            new CustomItems.Game() {
                @Override
                public byte[] item(int id) {
                    return ITEMS.get(id);
                }

                @Override
                public boolean hasModel(int id) {
                    return MODELS.contains(id);
                }
            };

    /** A server's customs/items and .data/symbols, in a temp folder. */
    private static Path[] server() throws Exception {
        Path root = Files.createTempDirectory("ucm-customitems");
        Path items = root.resolve("customs").resolve("items"), symbols = root.resolve("symbols");
        Files.createDirectories(items);
        Files.createDirectories(symbols);
        Files.writeString(symbols.resolve("obj.sym"), WHIP + "\twhip\n" + BOOTS + "\tboots\n");
        Files.writeString(symbols.resolve("param.sym"), "10\tmelee_strength\n");
        return new Path[] {items, symbols};
    }

    /** The item as the view shows it: what the server built (or the game item itself). */
    private static String view(int id, byte[] bytes) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.ucm.packed.PackedView")
                        .getDeclaredMethod("itemToml", int.class, byte[].class);
        m.setAccessible(true);
        return (String) m.invoke(null, id, bytes);
    }

    private static String edit(String toml, String... keyValues) {
        ItemToml t = ItemToml.parse(toml);
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] == null) t.removeKey(keyValues[i]);
            else t.setRaw(keyValues[i], keyValues[i + 1]);
        }
        return t.serialize();
    }

    // --- cases ----------------------------------------------------------------------------

    private static void aGameItemBecomesANewCustomItem() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        CustomItems.Result r =
                CustomItems.save(
                        s[0],
                        s[1],
                        GAME,
                        WHIP,
                        whip,
                        edit(whip, "name", "\"Gold whip\"", "cost", "500"),
                        null);
        same("a game item saved becomes custom item 60000, the first new id", 60000, r.id);
        same("in a file of its own, named by id and name", "60000 gold-whip.json", r.file);
        Map<String, Object> f = fields(s[0].resolve(r.file));
        same("copying the game item by its symbol name", "whip", f.get("copyFrom"));
        same(
                "holding what changed and nothing else",
                List.of("id", "copyFrom", "name", "cost"),
                new ArrayList<>(f.keySet()));
        check(
                "and the result is the item as the server will build it",
                ItemToml.parse(r.toml).getString("name").equals("Gold whip"));
        CustomItems.Result next =
                CustomItems.save(s[0], s[1], GAME, WHIP, whip, edit(whip, "cost", "9"), null);
        same("the next new item takes the next id", 60001, next.id);
    }

    /**
     * The server's "edit" entries change a cache item where it is and have no "id". Reading the
     * folder refused them, so every save, duplicate and next id failed with "an item without an
     * id".
     */
    private static void anEditOfAGameItemIsNoCustomItem() throws Exception {
        Path[] s = server();
        String file =
                "[\n"
                        + "  { \"edit\": \"boots\", \"inventoryOps\": [\"Wear\", null, null, null,"
                        + " null], \"clearSubOps\": true },\n"
                        + "  { \"edit\": "
                        + WHIP
                        + ", \"inventoryOps\": [\"Wield\", null, null, null, null] },\n"
                        + "  { \"id\": 59000, \"copyFrom\": \"boots\", \"name\": \"Fast boots\","
                        + " \"cost\": 75000 }\n"
                        + "]\n";
        Path json = s[0].resolve("menus.json");
        Files.writeString(json, file);
        same(
                "the next free id steps over the edits",
                60000,
                CustomItems.nextFreeId(s[0], s[1], GAME));
        same("an edited game item is no custom item", null, CustomItems.fileOf(s[0], BOOTS));
        same(
                "a custom item beside the edits is found",
                "menus.json",
                CustomItems.fileOf(s[0], 59000));
        String whip = view(WHIP, ITEMS.get(WHIP));
        CustomItems.Result r =
                CustomItems.save(
                        s[0], s[1], GAME, WHIP, whip, edit(whip, "name", "\"Gold whip\""), null);
        same("a game item still saves as a new custom item", 60000, r.id);
        same("in a file of its own", "60000 gold-whip.json", r.file);
        String built = built(s, 59000);
        CustomItems.save(s[0], s[1], GAME, 59000, built, edit(built, "cost", "80000"), null);
        same(
                "a custom item beside the edits changes in place, the edits byte for byte",
                file.replace("75000", "80000"),
                Files.readString(json));
    }

    private static void aCustomItemChangesInPlaceAndOnlyThere() throws Exception {
        Path[] s = server();
        String file =
                "[\n"
                        + "  { \"comment\": \"kept as it is\",\n"
                        + "    \"id\": 59000, \"copyFrom\": \"boots\",\n"
                        + "    \"name\": \"Fast boots\",\n"
                        + "    \"cost\": 75000 },\n"
                        + "  {\n"
                        + "    \"id\": 59001,\n"
                        + "    \"copyFrom\": "
                        + WHIP
                        + ",\n    \"name\": \"Other\"\n  }\n]\n";
        Path json = s[0].resolve("mine.json");
        Files.writeString(json, file);
        String built = built(s, 59000);
        CustomItems.Result r =
                CustomItems.save(
                        s[0], s[1], GAME, 59000, built, edit(built, "cost", "80000"), null);
        check(
                "a custom item saves in place",
                !r.created && r.id == 59000 && r.file.equals("mine.json"));
        same(
                "changing only the edited value, the rest of the file byte for byte",
                file.replace("75000", "80000"),
                Files.readString(json));
        built = built(s, 59000);
        CustomItems.save(s[0], s[1], GAME, 59000, built, edit(built, "stackable", "true"), null);
        check(
                "a field the item did not have is added after its last one, on a new line with its"
                        + " indent",
                Files.readString(json).contains("\"cost\": 80000,\n    \"stackable\": true }"));
        Files.writeString(
                json, "[{ \"id\": 59000, \"copyFrom\": \"boots\", \"name\": \"Fast boots\" }]");
        built = built(s, 59000);
        CustomItems.save(s[0], s[1], GAME, 59000, built, edit(built, "cost", "7"), null);
        same(
                "and on the same line where the object is on one line",
                "[{ \"id\": 59000, \"copyFrom\": \"boots\", \"name\": \"Fast boots\", \"cost\": 7"
                        + " }]",
                Files.readString(json));
    }

    private static void aNewInventoryModelKeepsTheEditsView() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        CustomItems.Result r =
                CustomItems.save(
                        s[0], s[1], GAME, WHIP, whip, edit(whip, "inventory_model", "502"), null);
        Map<String, Object> f = fields(s[0].resolve(r.file));
        check(
                "a new inventory model writes the view the edit has, which the server would"
                        + " otherwise reset",
                Integer.valueOf(840).equals(f.get("zoom2d"))
                        && Integer.valueOf(200).equals(f.get("xan2d")));
        check(
                "and the recolours, which the server drops for new models",
                f.get("recolours") instanceof List<?>);
        same(
                "so the item comes out with the edit's zoom",
                840,
                ItemToml.parse(r.toml).getInt("zoom2d"));
    }

    private static void paramsKeepTheNamesTheFileUses() throws Exception {
        Path[] s = server();
        Files.writeString(
                s[0].resolve("w.json"),
                "[{ \"id\": 59100, \"copyFrom\": \"whip\", \"params\": { \"melee_strength\": 90 }"
                        + " }]");
        String built = built(s, 59100);
        CustomItems.save(
                s[0],
                s[1],
                GAME,
                59100,
                built,
                edit(built, "params", "{ 10 = \"int(95)\" }"),
                null);
        check(
                "a param the file names is changed under that name",
                Files.readString(s[0].resolve("w.json")).contains("{ \"melee_strength\": 95 }"));
    }

    private static void whatTheFormatCannotSayIsRefused() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        refused(
                "a param of the copied item cannot be taken away",
                () ->
                        CustomItems.save(
                                s[0], s[1], GAME, WHIP, whip, edit(whip, "params", null), null),
                "a param");
        check("and nothing is written", names(s[0]).isEmpty());
        check(
                "the Item Manager locks Members, and not Tradeable or Stackable",
                !CustomItems.canSay("members")
                        && CustomItems.canSay("is_tradeable")
                        && CustomItems.canSay("stackable"));
    }

    /**
     * Tradeable is the file's "tradeable" (the server's CustomItems.kt, 2026-12), and comes out of
     * the build as edited.
     */
    private static void tradeableSaves() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        CustomItems.Result r =
                CustomItems.save(
                        s[0], s[1], GAME, WHIP, whip, edit(whip, "is_tradeable", "false"), null);
        check(
                "an untradeable copy writes \"tradeable\": false",
                Files.readString(s[0].resolve(r.file)).contains("\"tradeable\": false"));
        check("and builds without the flag", ItemToml.parse(r.toml).getRaw("is_tradeable") == null);
        String built = r.toml;
        CustomItems.Result back =
                CustomItems.save(
                        s[0], s[1], GAME, r.id, built, edit(built, "is_tradeable", "true"), null);
        check(
                "made tradeable again in place",
                !back.created
                        && Files.readString(s[0].resolve(back.file))
                                .contains("\"tradeable\": true"));
        check(
                "and builds with it",
                "true".equals(ItemToml.parse(back.toml).getRaw("is_tradeable")));
    }

    /**
     * The decoder zeroes a stackable item's weight; comparing it refused every item made stackable,
     * naming weight.
     */
    private static void anItemMadeStackableSaves() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        // A real item carries its weight into the edit (the fixture whip has none, so it is given
        // one).
        String heavy = edit(whip, "weight", "450");
        refused(
                "without stackable, a weight the format cannot say is still refused",
                () -> CustomItems.save(s[0], s[1], GAME, WHIP, whip, heavy, null),
                "weight");
        CustomItems.Result r =
                CustomItems.save(
                        s[0], s[1], GAME, WHIP, whip, edit(heavy, "stackable", "true"), null);
        check(
                "making an item stackable saves, its weight notwithstanding",
                r.fields.contains("stackable"));
    }

    private static void aMissingModelIsRefused() throws Exception {
        Path[] s = server();
        String whip = view(WHIP, ITEMS.get(WHIP));
        refused(
                "a model in neither the cache nor customs/models is refused, as the server stops on"
                        + " it",
                () ->
                        CustomItems.save(
                                s[0],
                                s[1],
                                GAME,
                                WHIP,
                                whip,
                                edit(whip, "inventory_model", "999"),
                                null),
                "Model 999");
    }

    private static void aFileNewerThanTheViewIsRefused() throws Exception {
        Path[] s = server();
        Files.writeString(
                s[0].resolve("w.json"),
                "[{ \"id\": 59200, \"copyFrom\": \"whip\", \"name\": \"Old\" }]");
        String opened = built(s, 59200);
        Files.writeString(
                s[0].resolve("w.json"),
                "[{ \"id\": 59200, \"copyFrom\": \"whip\", \"name\": \"Changed by hand\" }]");
        refused(
                "an item whose file changed since the server built it is refused, not overwritten"
                        + " with the older view",
                () ->
                        CustomItems.save(
                                s[0], s[1], GAME, 59200, opened, edit(opened, "cost", "5"), null),
                "changed since");
    }

    private static void newIdsAreChecked() throws Exception {
        Path[] s = server();
        Files.writeString(s[0].resolve("w.json"), "[{ \"id\": 59300, \"copyFrom\": \"whip\" }]");
        String whip = view(WHIP, ITEMS.get(WHIP));
        refused(
                "an id below 30000 is refused",
                () -> CustomItems.save(s[0], s[1], GAME, WHIP, whip, whip, 25000),
                "30000");
        refused(
                "an id that is a custom item already is refused",
                () -> CustomItems.save(s[0], s[1], GAME, WHIP, whip, whip, 59300),
                "already a custom item");
        ITEMS.put(30500, ITEMS.get(BOOTS));
        refused(
                "an id that is a game item is refused",
                () -> CustomItems.save(s[0], s[1], GAME, WHIP, whip, whip, 30500),
                "game item");
        ITEMS.remove(30500);
        CustomItems.Result r =
                CustomItems.save(s[0], s[1], GAME, 59300, built(s, 59300), built(s, 59300), 59301);
        Map<String, Object> f = fields(s[0].resolve(r.file));
        same("a copy of a custom item copies what it copies", "whip", f.get("copyFrom"));
    }

    /** Every custom item of a real server, opened as it built it and saved unchanged. */
    private static void realServer(Path server) throws Exception {
        if (server == null) {
            skipped.add(
                    "no server folder given - custom items not checked against a server's own"
                            + " build");
            return;
        }
        Path copy = Files.createTempDirectory("ucm-customitems-real");
        try (Stream<Path> st = Files.list(server.resolve("customs/items"))) {
            for (Path p : st.toList()) Files.copy(p, copy.resolve(p.getFileName()));
        }
        Path symbols = server.resolve(".data/symbols");
        try (com.ucm.cache.Js5Cache cache =
                com.ucm.cache.Js5Cache.open(server.resolve(".data/cache/client"))) {
            Map<Integer, byte[]> items = cache.files(2, 10);
            CustomItems.Game game =
                    new CustomItems.Game() {
                        @Override
                        public byte[] item(int id) {
                            return items.get(id);
                        }

                        @Override
                        public boolean hasModel(int id) {
                            return true;
                        }
                    };
            List<String> bad = new ArrayList<>();
            int n = 0;
            List<Path> files;
            try (Stream<Path> st = Files.list(copy)) {
                files = st.filter(p -> p.toString().endsWith(".json")).toList();
            }
            for (Path file : files) {
                for (Object o : (List<?>) asList(file)) {
                    // An edit of a cache item (slayer_ring_menus.json) is no custom item:
                    // CustomItems steps over it too.
                    if (((Map<?, ?>) o).containsKey("edit")) continue;
                    int id = ((Number) ((Map<?, ?>) o).get("id")).intValue();
                    // One added since the server last started is not in its cache yet: nothing to
                    // compare against.
                    if (items.get(id) == null) {
                        skipped.add(
                                "custom item "
                                        + id
                                        + ": not built by the server yet (start it once)");
                        continue;
                    }
                    String built = view(id, items.get(id)); // what the server built
                    String before = Files.readString(file);
                    try {
                        CustomItems.Result r =
                                CustomItems.save(copy, symbols, game, id, built, built, null);
                        if (!r.fields.isEmpty() || !Files.readString(file).equals(before))
                            bad.add(id + ": an unchanged save wrote " + r.fields);
                        CustomItems.save(
                                copy,
                                symbols,
                                game,
                                id,
                                built,
                                edit(built, "name", "\"Renamed by UCM\""),
                                null);
                        long lines = diffLines(before, Files.readString(file));
                        if (lines != 1) bad.add(id + ": a name change changed " + lines + " lines");
                        Files.writeString(file, before);
                    } catch (CustomItems.Refused e) {
                        bad.add(id + ": " + e.getMessage());
                    }
                    n++;
                }
            }
            same(
                    "all "
                            + n
                            + " custom items of the server, as it built them: an unchanged save"
                            + " writes nothing, a name change one line",
                    List.of(),
                    bad);
        }
    }

    // --- helpers --------------------------------------------------------------------------

    /** The view of custom item [id] as the server builds it from the folder now. */
    private static String built(Path[] s, int id) throws Exception {
        java.lang.reflect.Method read =
                Class.forName("com.ucm.packed.CustomItems$Symbols")
                        .getDeclaredMethod("read", Path.class);
        read.setAccessible(true);
        Object symbols = read.invoke(null, s[1]);
        java.lang.reflect.Method fieldsById =
                CustomItems.class.getDeclaredMethod("fieldsById", Path.class, symbols.getClass());
        fieldsById.setAccessible(true);
        Map<?, ?> all = (Map<?, ?>) fieldsById.invoke(null, s[0], symbols);
        java.lang.reflect.Method build =
                CustomItems.class.getDeclaredMethod(
                        "build", int.class, Map.class, symbols.getClass(), CustomItems.Game.class);
        build.setAccessible(true);
        return (String) build.invoke(null, id, all.get(id), symbols, GAME);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Path file) throws Exception {
        Object root = asList(file);
        return (Map<String, Object>) ((List<?>) root).get(0);
    }

    private static Object asList(Path file) throws Exception {
        java.lang.reflect.Method parse =
                Class.forName("com.ucm.packed.JsonText").getDeclaredMethod("parse", String.class);
        parse.setAccessible(true);
        Object node = parse.invoke(null, Files.readString(file));
        java.lang.reflect.Method plain =
                CustomItems.class.getDeclaredMethod("plain", node.getClass());
        plain.setAccessible(true);
        Object value = plain.invoke(null, node);
        return value instanceof List<?> ? value : List.of(value);
    }

    private static long diffLines(String a, String b) {
        String[] x = a.split("\n", -1), y = b.split("\n", -1);
        if (x.length != y.length) return -1;
        long n = 0;
        for (int i = 0; i < x.length; i++) if (!x[i].equals(y[i])) n++;
        return n;
    }

    private static List<String> names(Path folder) throws Exception {
        try (Stream<Path> st = Files.list(folder)) {
            return st.map(p -> p.getFileName().toString()).toList();
        }
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void refused(String what, Action action, String says) {
        try {
            action.run();
            failures.add(what + " - it was saved");
            System.out.println("  FAIL  " + what + " - it was saved");
        } catch (CustomItems.Refused e) {
            check(
                    what + (e.getMessage().contains(says) ? "" : " - said: " + e.getMessage()),
                    e.getMessage().contains(says));
        } catch (Exception e) {
            failures.add(what + " - " + e);
            System.out.println("  FAIL  " + what + " - " + e);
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
                        + (java.util.Objects.equals(expected, actual)
                                ? ""
                                : " - expected " + expected + ", got " + actual),
                java.util.Objects.equals(expected, actual));
    }
}
