package com.ucm.test;

import com.ucm.packed.ShopFile;
import com.ucm.packed.ShopLinks;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A server's shop files and its shop links file (ShopFile, ShopLinks), edited in place.
 *
 * <p>java -cp out;..\lib\* com.ucm.test.ShopFileTests ["&lt;server data folder&gt;"]
 *
 * <p>The optional check reads every file of a real data/shops (and data/shop-links.json when there
 * is one) and asks that it comes back byte for byte, and that setting a price to itself, removing
 * an item and putting it back, and moving one away and back each leave the file exactly as it was.
 */
public final class ShopFileTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    private static final String SAMPLE =
            String.join(
                    "\r\n",
                    "{",
                    "  \"title\": \"Horvik's Armour\",",
                    "  \"currency\": \"coins\",",
                    "  \"currencyLabel\": \"coins\",",
                    "  \"items\": [",
                    "    {\"item\": \"bronze_full_helm\", \"name\": \"Bronze full helm\","
                        + " \"price\": 44, \"stock\": 100},",
                    "    {\"item\": \"bronze_med_helm\", \"name\": \"Bronze med helm\", \"price\":"
                        + " 24, \"stock\": 100},",
                    "    {\"id\": 1155, \"price\": 60, \"stock\": 100, \"x-custom\": true}",
                    "  ]",
                    "}",
                    "");

    private static final String LINKS =
            String.join(
                    "\r\n",
                    "[",
                    "  {\"npcs\": [\"horvik\"], \"greeting\": \"Armour.\", \"shops\":"
                            + " [{\"shop\": \"armour\"}]},",
                    "  {\"locs\": [\"weapon_stall\"], \"npcs\": [\"weapon_keeper\"], \"shops\":"
                            + " [{\"shop\": \"weapons\", \"name\": \"Weapons\"}], \"calls\":"
                            + " [\"Swords!\"]}",
                    "]",
                    "");

    public static void main(String[] args) throws Exception {
        aFileComesBackAsItWas();
        anEditChangesItsOwnLine();
        aMissingTopKeyGoesBeforeTheItems();
        itemsAreAddedRemovedAndMoved();
        aNewShopIsLaidOutAsTheServersAre();
        aNewItemFollowsItsNeighbours();
        aBrokenFileSaysWhy();
        linksReadAndEdit();
        realFolder(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void aFileComesBackAsItWas() {
        ShopFile f = ShopFile.of("armour", SAMPLE);
        check("a CRLF shop is written back byte for byte", SAMPLE.equals(f.fileText()));
        check("it is read as a shop", f.problem() == null && f.crlf());
        same("its items", 3, f.size());
        same("its title", "Horvik's Armour", f.topText(ShopFile.TITLE));
        same("an item by id", 1155, f.entries().get(2).get(ShopFile.ID));
    }

    private static void anEditChangesItsOwnLine() {
        ShopFile f = ShopFile.of("armour", SAMPLE);
        f.setItem(1, ShopFile.PRICE, 30);
        same(
                "a price changes only its own line",
                List.of(
                        "    {\"item\": \"bronze_med_helm\", \"name\": \"Bronze med helm\","
                            + " \"price\": 30, \"stock\": 100},"),
                changedLines(SAMPLE, f.fileText()));
        f.setItem(2, ShopFile.STOCK, 5);
        check(
                "a key UCM does not know is kept",
                f.fileText().contains("\"stock\": 5, \"x-custom\": true}"));
        f.setTop(ShopFile.TITLE, "Horvik's \"Fine\" Armour");
        check(
                "a title is written quoted, quotes escaped",
                f.fileText().contains("\"title\": \"Horvik's \\\"Fine\\\" Armour\",\r\n"));
        f.setItem(0, ShopFile.NAME, null);
        check(
                "removing a note leaves the rest of the item",
                f.fileText()
                        .contains(
                                "{\"item\": \"bronze_full_helm\", \"price\": 44, \"stock\":"
                                    + " 100},"));
    }

    private static void aMissingTopKeyGoesBeforeTheItems() {
        ShopFile f = ShopFile.of("armour", SAMPLE);
        f.setTop(ShopFile.COMMENT, "Sold at home");
        same(
                "a comment the file lacks goes on its own line before the items",
                List.of("  \"comment\": \"Sold at home\","),
                changedLines(SAMPLE, f.fileText()));
        f.setTop(ShopFile.COMMENT, null);
        check("and taking it out gives the file back", SAMPLE.equals(f.fileText()));
    }

    private static void itemsAreAddedRemovedAndMoved() {
        ShopFile f = ShopFile.of("armour", SAMPLE);
        String second =
                "{\"item\": \"bronze_med_helm\", \"name\": \"Bronze med helm\", \"price\": 24,"
                    + " \"stock\": 100}";
        f.removeItem(1);
        same("an item is removed with its line", 2, f.size());
        f.insertItem(
                1,
                ordered(
                        "item",
                        "bronze_med_helm",
                        "name",
                        "Bronze med helm",
                        "price",
                        24,
                        "stock",
                        100));
        check("and put back as it was, the file is as it was", SAMPLE.equals(f.fileText()));
        f.removeItem(2);
        f.insertItem(
                Integer.MAX_VALUE,
                ordered("id", 1155, "price", 60, "stock", 100, "x-custom", true));
        check("the last item removed and added at the end", SAMPLE.equals(f.fileText()));
        f.moveItem(0, 3);
        same(
                "a move puts the first item last",
                "bronze_full_helm",
                f.entries().get(2).get(ShopFile.ITEM));
        check("its text kept as written", f.fileText().contains(second + ",\r\n    {\"id\""));
        f.moveItem(2, 0);
        check("and moved back, the file is as it was", SAMPLE.equals(f.fileText()));
        for (int i = 0; i < 3; i++) f.removeItem(0);
        check("an emptied list stays a list", f.problem() == null && f.size() == 0);
    }

    private static void aNewShopIsLaidOutAsTheServersAre() {
        ShopFile f = ShopFile.create("new_shop", "New Shop", "coins", "coins", true);
        same(
                "a new shop's file",
                "{\r\n"
                    + "  \"title\": \"New Shop\",\r\n"
                    + "  \"currency\": \"coins\",\r\n"
                    + "  \"currencyLabel\": \"coins\",\r\n"
                    + "  \"items\": []\r\n"
                    + "}\r\n",
                f.fileText());
        f.insertItem(0, ordered("item", "coins", "price", 1, "stock", 100));
        same(
                "its first item opens the list onto lines of their own",
                "{\r\n"
                    + "  \"title\": \"New Shop\",\r\n"
                    + "  \"currency\": \"coins\",\r\n"
                    + "  \"currencyLabel\": \"coins\",\r\n"
                    + "  \"items\": [\r\n"
                    + "    {\"item\": \"coins\", \"price\": 1, \"stock\": 100}\r\n"
                    + "  ]\r\n"
                    + "}\r\n",
                f.fileText());
        f.insertItem(1, ordered("item", "feather", "price", 2, "stock", 100));
        check(
                "and the next one goes beneath it",
                f.fileText().contains("\"stock\": 100},\r\n    {\"item\": \"feather\""));
        check(
                "an LF folder's new shop is LF",
                !ShopFile.create("x", "X", "coins", "coins", false).fileText().contains("\r"));
    }

    private static void aNewItemFollowsItsNeighbours() {
        ShopFile f = ShopFile.of("armour", SAMPLE);
        same(
                "by symbol, without a note when the last item has none",
                ordered("item", "rune_full_helm", "price", 21120, "stock", 100),
                f.newItem("rune_full_helm", 1163, "Rune full helm", 21120, 100));
        f.removeItem(2);
        same(
                "with a name when the last item has one",
                ordered("item", "rune_full_helm", "name", "Rune full helm", "price", 5, "stock", 9),
                f.newItem("rune_full_helm", 1163, "Rune full helm", 5, 9));
        same(
                "by id when it has no symbol",
                ordered("id", 1163, "name", "Rune full helm", "price", 5, "stock", 9),
                f.newItem(null, 1163, "Rune full helm", 5, 9));
    }

    private static void aBrokenFileSaysWhy() {
        check("invalid JSON", ShopFile.of("x", "{\"title\": ").problem() != null);
        check("a list is not a shop", ShopFile.of("x", "[]").problem() != null);
        check(
                "nor an object without items",
                ShopFile.of("x", "{\"title\": \"X\"}").problem() != null);
        boolean refused;
        try {
            ShopFile.of("x", "[]").setTop(ShopFile.TITLE, "Y");
            refused = false;
        } catch (IllegalStateException e) {
            refused = true;
        }
        check("and is not edited", refused);
    }

    private static void linksReadAndEdit() {
        ShopLinks l = ShopLinks.of(LINKS);
        check("a links file is written back byte for byte", LINKS.equals(l.fileText()));
        same("its entries", 2, l.size());
        same("an entry's shops", List.of("weapons"), ShopLinks.shopsOf(l.entries().get(1)));
        same(
                "an entry's npcs",
                List.of("weapon_keeper"),
                ShopLinks.strings(l.entries().get(1), ShopLinks.NPCS));

        l.set(1, ShopLinks.GREETING, "Sharp ones!");
        same(
                "a greeting the entry lacks goes before its shops, on the same line",
                List.of(
                        "  {\"locs\": [\"weapon_stall\"], \"npcs\": [\"weapon_keeper\"],"
                            + " \"greeting\": \"Sharp ones!\", \"shops\": [{\"shop\": \"weapons\","
                            + " \"name\": \"Weapons\"}], \"calls\": [\"Swords!\"]}"),
                changedLines(LINKS, l.fileText()));
        l.set(1, ShopLinks.GREETING, null);
        check("and taking it out gives the file back", LINKS.equals(l.fileText()));

        l.set(0, ShopLinks.NPCS, List.of("horvik", "horvik_shop"));
        check(
                "a list is written inline",
                l.fileText().contains("{\"npcs\": [\"horvik\", \"horvik_shop\"], \"greeting\""));
        l.set(1, ShopLinks.CALLS, List.of());
        check("an emptied list takes its key out", !l.fileText().contains("calls"));
        l.restore(LINKS);

        Map<String, Object> e = new LinkedHashMap<>();
        e.put(ShopLinks.SHOPS, List.of(Map.of(ShopLinks.SHOP, "new_shop")));
        e.put(ShopLinks.NPCS, List.of("bob"));
        l.add(e);
        check(
                "a new entry is its own line at the end, keys in the file's order",
                l.fileText()
                        .endsWith(
                                "[\"Swords!\"]},\r\n  {\"npcs\": [\"bob\"], \"shops\":"
                                        + " [{\"shop\": \"new_shop\"}]}\r\n]\r\n"));
        l.remove(2);
        check("and removed, the file is as it was", LINKS.equals(l.fileText()));

        ShopLinks empty = ShopLinks.of("[]\r\n");
        empty.add(e);
        same(
                "an empty file's first entry opens it",
                "[\r\n  {\"npcs\": [\"bob\"], \"shops\": [{\"shop\": \"new_shop\"}]}\r\n]\r\n",
                empty.fileText());
        empty.remove(0);
        same("and its last closes it again", "[]\r\n", empty.fileText());
        check("an object is not a links file", ShopLinks.of("{}").problem() != null);
    }

    private static void realFolder(Path data) throws Exception {
        if (data == null) {
            skipped.add("a real data/shops (pass the server's data folder)");
            return;
        }
        Path shops = data.resolve("shops");
        int files = 0;
        List<String> bad = new ArrayList<>();
        try (Stream<Path> s = Files.list(shops)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                files++;
                String text = Files.readString(p, StandardCharsets.UTF_8);
                String name = p.getFileName().toString();
                ShopFile f = ShopFile.of(name, text);
                if (f.problem() != null) {
                    bad.add(name + ": " + f.problem());
                    continue;
                }
                if (!text.equals(f.fileText())) bad.add(name + ": not read back as it was");
                if (f.size() == 0) continue;
                Map<String, Object> first = f.entries().get(0);
                f.setItem(0, ShopFile.PRICE, first.get(ShopFile.PRICE));
                if (!text.equals(f.fileText()))
                    bad.add(name + ": a price set to itself changed it");
                String title = f.topText(ShopFile.TITLE);
                f.setTop(ShopFile.TITLE, title);
                if (!text.equals(f.fileText()))
                    bad.add(name + ": its title set to itself changed it");
                int last = f.size() - 1;
                Map<String, Object> end = f.entries().get(last);
                f.removeItem(last);
                f.insertItem(last, end);
                if (!text.equals(f.fileText()))
                    bad.add(name + ": its last item removed and put back changed it");
                if (f.size() > 1) {
                    f.moveItem(0, f.size());
                    f.moveItem(f.size() - 1, 0);
                    if (!text.equals(f.fileText()))
                        bad.add(name + ": a move away and back changed it");
                }
            }
        }
        same(
                "every real shop file reads, and comes back as it was (" + files + ")",
                List.of(),
                bad);

        Path links = data.resolve("shop-links.json");
        if (!Files.isRegularFile(links)) {
            skipped.add("a real shop-links.json (the server has none yet)");
            return;
        }
        String text = Files.readString(links, StandardCharsets.UTF_8);
        ShopLinks l = ShopLinks.of(text);
        check("the real links file reads", l.problem() == null);
        check("and comes back as it was", text.equals(l.fileText()));
        if (l.size() > 0) {
            Map<String, Object> e = l.entries().get(0);
            for (String key : List.of(ShopLinks.NPCS, ShopLinks.LOCS, ShopLinks.SHOPS)) {
                if (e.get(key) != null) l.set(0, key, e.get(key));
            }
            check(
                    "its first entry's lists set to themselves change nothing",
                    text.equals(l.fileText()));
        }
    }

    // --- helpers ---------------------------------------------------------------------------

    /** The lines of [after] that [before] does not have, in order. */
    private static List<String> changedLines(String before, String after) {
        List<String> old = List.of(before.split("\r?\n"));
        List<String> out = new ArrayList<>();
        for (String line : after.split("\r?\n")) if (!old.contains(line)) out.add(line);
        return out;
    }

    private static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static void check(String what, boolean ok) {
        if (ok) passed++;
        else failures.add(what);
    }

    private static void same(String what, Object expected, Object actual) {
        if (expected.equals(actual)) passed++;
        else failures.add(what + ": expected " + expected + ", got " + actual);
    }
}
