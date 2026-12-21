package com.ucm.test;

import com.ucm.drops.ServerDropFile;
import com.ucm.drops.ServerDropFile.Section;
import com.ucm.drops.ServerDropRates;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A server's wiki-format drop tables (ServerDropFile, ServerDropRates).
 *
 * <p>java -cp out;..\lib\* com.ucm.test.ServerDropsTests ["&lt;server data/drops folder&gt;"]
 *
 * <p>The optional check reads every file of a real data/drops and asks that it comes back byte for
 * byte, and that changing an entry to itself, removing and re-inserting it, and moving it away and
 * back each leave the file exactly as it was. The chances were checked against the server's own
 * DropTables (433 of 448 per-item numbers over 7 tables at 1x and 5x, the rest the share of a
 * shared table the comparison left out; 2026-11-28); the cases below pin the rules.
 */
public final class ServerDropsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    private static final String SAMPLE =
            String.join(
                    "\r\n",
                    "{",
                    "  \"source\": \"https://oldschool.runescape.wiki/w/Test\",",
                    "  \"npcs\": [\"goblin\"],",
                    "  \"main\": {",
                    "    \"rolls\": 1,",
                    "    \"drops\": [",
                    "      {\"obj\": \"coins\", \"rate\": \"1/2\", \"amount\": \"5-10\"},",
                    "      {\"obj\": \"bones\", \"rate\": \"1/4\"},",
                    "      {\"obj\": \"dragon_spear\", \"rate\": \"1/512\"}",
                    "    ]",
                    "  },",
                    "  \"tertiary\": [",
                    "    {\"clue\": \"easy\", \"rate\": \"1/128\"}",
                    "  ]",
                    "}",
                    "");

    public static void main(String[] args) throws Exception {
        aFileComesBackAsItWas();
        anEditChangesItsOwnLine();
        aSectionTheFileLacksIsMade();
        removingAndMovingKeepTheLayout();
        aHandWrittenEntryKeepsItsStyle();
        ratesReadAsTheWikiWritesThem();
        theServersRollingRules();
        namedTables();
        raids();
        realFolder(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    private static void aFileComesBackAsItWas() {
        ServerDropFile f = ServerDropFile.of("monsters/Test", SAMPLE);
        check("a CRLF file is written back byte for byte", SAMPLE.equals(f.fileText()));
        same(
                "its sections are the monster's",
                List.of(Section.ALWAYS, Section.PREROLL, Section.MAIN, Section.TERTIARY),
                f.sections());
        same("and its main table reads", 3, f.entries(Section.MAIN).size());
    }

    private static void anEditChangesItsOwnLine() {
        ServerDropFile f = ServerDropFile.of("monsters/Test", SAMPLE);
        Map<String, Object> e = f.entries(Section.MAIN).get(1);
        f.setEntry(Section.MAIN, 1, ServerDropFile.with(e, "rate", "1/8"));
        same(
                "changing a rate changes that line and nothing else",
                SAMPLE.replace(
                        "{\"obj\": \"bones\", \"rate\": \"1/4\"}",
                        "{\"obj\": \"bones\", \"rate\": \"1/8\"}"),
                f.fileText());
        f.setEntry(
                Section.MAIN,
                1,
                ServerDropFile.with(f.entries(Section.MAIN).get(1), "amount", "2-3"));
        check(
                "a new key goes where the converter puts it, after the rate",
                f.fileText()
                        .contains("{\"obj\": \"bones\", \"rate\": \"1/8\", \"amount\": \"2-3\"}"));
        f.setEntry(
                Section.MAIN,
                1,
                ServerDropFile.with(f.entries(Section.MAIN).get(1), "noted", true));
        check(
                "and noted after the amount",
                f.fileText().contains("\"amount\": \"2-3\", \"noted\": true}"));
    }

    private static void aSectionTheFileLacksIsMade() {
        ServerDropFile f = ServerDropFile.of("monsters/Test", SAMPLE);
        Map<String, Object> ashes = new LinkedHashMap<>();
        ashes.put("obj", "ashes");
        f.insertEntry(Section.ALWAYS, 0, ashes);
        same(
                "an always drop in a file with none makes the section",
                List.of(ashes),
                f.entries(Section.ALWAYS));
        check(
                "written as the converter lays a list out, CRLF kept",
                f.fileText().contains("\"always\": [\r\n    {\"obj\": \"ashes\"}\r\n  ]")
                        && !f.fileText().replace("\r\n", "").contains("\n"));
        f.insertEntry(Section.PREROLL, 0, ashes);
        check(
                "a pre-roll goes inside main",
                f.entries(Section.PREROLL).size() == 1
                        && f.top().get("main") instanceof Map<?, ?> m
                        && m.containsKey("preroll"));
    }

    private static void removingAndMovingKeepTheLayout() {
        ServerDropFile f = ServerDropFile.of("monsters/Test", SAMPLE);
        Map<String, Object> last = f.entries(Section.MAIN).get(2);
        f.removeEntry(Section.MAIN, 2);
        f.insertEntry(Section.MAIN, 99, last);
        same(
                "removing the last entry and adding it back leaves the file as it was",
                SAMPLE,
                f.fileText());
        f.moveEntry(Section.MAIN, 0, Section.MAIN, 3);
        same(
                "moving the first to the end puts it last",
                "coins",
                f.entries(Section.MAIN).get(2).get("obj"));
        f.moveEntry(Section.MAIN, 2, Section.MAIN, 0);
        same("and moving it back leaves the file as it was", SAMPLE, f.fileText());
        f.moveEntry(Section.TERTIARY, 0, Section.MAIN, 99);
        check(
                "moving the only tertiary drop empties that list, as []",
                f.fileText().contains("\"tertiary\": []")
                        && f.entries(Section.MAIN).get(3).containsKey("clue"));
    }

    private static void aHandWrittenEntryKeepsItsStyle() {
        String file =
                String.join(
                        "\n",
                        "{",
                        "  \"npcs\": [\"x\"],",
                        "  \"always\": [",
                        "    {",
                        "      \"obj\": \"bones\",",
                        "      \"amount\": 2",
                        "    }",
                        "  ],",
                        "  \"main\": {\"rolls\": 1, \"drops\": []}",
                        "}",
                        "");
        ServerDropFile f = ServerDropFile.of("bosses/Hand", file);
        f.setEntry(
                Section.ALWAYS,
                0,
                ServerDropFile.with(f.entries(Section.ALWAYS).get(0), "amount", 3));
        same(
                "an entry written a key a line stays that way",
                file.replace("\"amount\": 2", "\"amount\": 3"),
                f.fileText());
        Map<String, Object> ashes = new LinkedHashMap<>();
        ashes.put("obj", "ashes");
        f.insertEntry(Section.ALWAYS, 1, ashes);
        check(
                "and one added beside it takes its style",
                f.fileText().contains("    },\n    {\n      \"obj\": \"ashes\"\n    }"));
    }

    private static void ratesReadAsTheWikiWritesThem() {
        same("5/128", 5 / 128.0, ServerDropRates.rate("5/128"));
        same("with a thousands comma", 1 / 2500.0, ServerDropRates.rate("1/2,500"));
        same("with a decimal denominator", 1 / 128.5, ServerDropRates.rate("1/128.5"));
        for (String bad : new String[] {"lots", "3/2", "0/5", "1/0"}) {
            try {
                ServerDropRates.rate(bad);
                failures.add("\"" + bad + "\" was taken as a rate");
            } catch (NumberFormatException e) {
                check("\"" + bad + "\" is not a rate", true);
            }
        }
        same("1 in N", "1 in 128", ServerDropRates.oneIn(1 / 128.0));
        same("thousands grouped", "1 in 2,500", ServerDropRates.oneIn(1 / 2500.0));
    }

    private static ServerDropRates.Entry item(double rate, int origin) {
        return new ServerDropRates.Entry(rate, "item", null, 1, origin);
    }

    private static void theServersRollingRules() {
        List<ServerDropRates.Entry> main = List.of(item(0.5, 0), item(0.25, 1), item(1 / 512.0, 2));
        ServerDropRates.Chances wiki =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 0);
        same(
                "at the wiki's rates the table rolls nothing 1/4 of the time",
                0.75 + 1 / 512.0,
                wiki.main[0] + wiki.main[1] + wiki.main[2],
                1e-12);
        ServerDropRates.Chances x5 =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 5);
        same("in game a rare drop is boosted by the drop rate", 5 / 512.0, x5.main[2], 1e-12);
        same(
                "and the commons share the rest in their proportions",
                (1 - 5 / 512.0) * 2 / 3,
                x5.main[0],
                1e-12);
        same("so the table never rolls nothing", 1.0, x5.main[0] + x5.main[1] + x5.main[2], 1e-12);
        ServerDropRates.Chances x1 =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 1);
        same("at 1x too", 1.0, x1.main[0] + x1.main[1] + x1.main[2], 1e-12);
        List<ServerDropRates.Entry> pre = List.of(item(0.6, 0), item(0.6, 1));
        ServerDropRates.Chances p =
                ServerDropRates.perKill(List.of(), pre, main, List.of(), 1, Map.of(), 1);
        same("a pre-roll over a whole roll is scaled down to one", 0.5, p.preroll[0], 1e-12);
        same("and leaves the main table nothing", 0.0, p.main[0], 1e-12);
        Map<String, List<ServerDropRates.Entry>> shared = new HashMap<>();
        shared.put("gems", List.of(item(0.5, 0), item(0.5, 1)));
        List<ServerDropRates.Entry> withTable =
                List.of(item(0.5, 0), new ServerDropRates.Entry(0.5, "table", "gems", 1, 1));
        ServerDropRates.Chances t =
                ServerDropRates.perKill(List.of(), List.of(), withTable, List.of(), 2, shared, 1);
        same(
                "a shared table rolled once counts as what it holds, here half the roll, twice a"
                        + " kill",
                1.0,
                t.main[1],
                1e-12);
        List<ServerDropRates.Entry> skipped = new ArrayList<>(main);
        skipped.set(1, null);
        ServerDropRates.Chances s =
                ServerDropRates.perKill(List.of(), List.of(), skipped, List.of(), 1, Map.of(), 1);
        check(
                "an entry the server skips has no chance and takes no share",
                Double.isNaN(s.main[1]) && Math.abs(s.main[0] - (1 - 1 / 512.0)) < 1e-12);
    }

    private static Map<String, Object> fields(String... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /**
     * A casket's own tables (Common 50%...): written a drop a line, edited by their place, rolled
     * at their share.
     */
    private static void namedTables() {
        ServerDropFile f =
                ServerDropFile.of(
                        "caskets/box",
                        String.join(
                                "\n",
                                "{",
                                "  \"items\": [\"box\"],",
                                "  \"rolls\": 1,",
                                "  \"main\": {",
                                "    \"drops\": []",
                                "  },",
                                "  \"tertiary\": []",
                                "}",
                                ""));
        Map<String, Object> common = fields("name", "Common", "rate", "50%");
        common.put("drops", new ArrayList<>());
        f.insertEntry(Section.MAIN, 99, common);
        Map<String, Object> rare = fields("name", "Rare", "rate", "50%");
        rare.put("drops", new ArrayList<>());
        f.insertEntry(Section.MAIN, 99, rare);
        f.insertEntry(Section.MAIN, 0, 0, fields("obj", "coins", "rate", "1/2"));
        f.insertEntry(Section.MAIN, 0, 99, fields("obj", "bones", "rate", "1/2"));
        same(
                "a table is written with its keys on one line and a drop a line",
                String.join(
                        "\n",
                        "{",
                        "  \"items\": [\"box\"],",
                        "  \"rolls\": 1,",
                        "  \"main\": {",
                        "    \"drops\": [",
                        "      {\"name\": \"Common\", \"rate\": \"50%\", \"drops\": [",
                        "        {\"obj\": \"coins\", \"rate\": \"1/2\"},",
                        "        {\"obj\": \"bones\", \"rate\": \"1/2\"}",
                        "      ]},",
                        "      {\"name\": \"Rare\", \"rate\": \"50%\", \"drops\": []}",
                        "    ]",
                        "  },",
                        "  \"tertiary\": []",
                        "}",
                        ""),
                f.fileText());
        same(
                "a table's drops read by its place",
                "bones",
                f.entries(Section.MAIN, 0).get(1).get("obj"));
        check("and it reads as a table", ServerDropFile.isTable(f.entries(Section.MAIN).get(0)));
        f.setTableField(Section.MAIN, 1, "rate", "8%");
        same(
                "its chance changes without touching the rest",
                "8%",
                f.entries(Section.MAIN).get(1).get("rate"));
        f.moveEntry(Section.MAIN, 0, 1, Section.MAIN, 1, 99);
        same(
                "a drop moves from one table to another",
                "bones",
                f.entries(Section.MAIN, 1).get(0).get("obj"));
        same("leaving the first its other", 1, f.entries(Section.MAIN, 0).size());
        f.moveEntry(Section.MAIN, 1, Section.MAIN, 0);
        same(
                "a table moved up keeps its drops",
                "Rare",
                f.entries(Section.MAIN).get(0).get("name"));
        same("and they come with it", "bones", f.entries(Section.MAIN, 0).get(0).get("obj"));
        check(
                "still written a drop a line",
                f.fileText()
                        .contains(
                                "      {\"name\": \"Rare\", \"rate\": \"8%\", \"drops\": [\n"
                                        + "        {\"obj\": \"bones\""));
        f.insertEntry(Section.MAIN, 99, fields("obj", "ashes", "rate", "1/8"));
        check(
                "a drop added after a table stays on one line",
                f.fileText().contains("      ]},\n      {\"obj\": \"ashes\", \"rate\": \"1/8\"}"));
        f.moveEntry(Section.MAIN, -1, 2, Section.MAIN, 1, 0);
        same(
                "a drop moves from the main table into a table after it",
                "ashes",
                f.entries(Section.MAIN, 1).get(0).get("obj"));
        try {
            f.moveEntry(Section.MAIN, -1, 0, Section.MAIN, 1, 0);
            failures.add("a table was moved into another");
        } catch (IllegalArgumentException e) {
            check("a table does not go inside another", true);
        }
        f.removeEntry(Section.MAIN, 0);
        same(
                "removing a table takes its drops",
                List.of("Common"),
                f.entries(Section.MAIN).stream().map(e -> e.get("name")).toList());

        same("a percentage is a rate", 0.08, ServerDropRates.rate("8%"));
        same("12.5% too", 0.125, ServerDropRates.rate("12.5 %"));
        // Common 63/64 with one drop, Rare 1/64 with four at a quarter each: 1/256 each, so boosted
        // in game.
        List<ServerDropRates.Entry> fourth =
                List.of(item(0.25, 0), item(0.25, 1), item(0.25, 2), item(0.25, 3));
        List<ServerDropRates.Entry> main =
                List.of(
                        new ServerDropRates.Entry(
                                63 / 64.0, "group", null, 1, 0, List.of(item(1, 0))),
                        new ServerDropRates.Entry(1 / 64.0, "group", null, 1, 1, fourth));
        ServerDropRates.Chances wiki =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 0);
        same(
                "a table's drop is its table's chance times its own",
                1 / 256.0,
                wiki.tables.get(1)[2]);
        same("and the table's own row is the chance it is picked", 1 / 64.0, wiki.main[1]);
        ServerDropRates.Chances x5 =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 5);
        same("in game a table's rare drop is boosted", 5 / 256.0, x5.tables.get(1)[0]);
        same("and the table with it", 20 / 256.0, x5.main[1]);
        same("the common table shares out the rest", 1 - 20 / 256.0, x5.tables.get(0)[0]);
        same("so a roll always gives something", 1.0, x5.main[0] + x5.main[1]);
        List<ServerDropRates.Entry> oneSkipped = new ArrayList<>(fourth);
        oneSkipped.set(3, null);
        ServerDropRates.Chances s =
                ServerDropRates.perKill(
                        List.of(),
                        List.of(),
                        List.of(new ServerDropRates.Entry(1, "group", null, 1, 0, oneSkipped)),
                        List.of(),
                        1,
                        Map.of(),
                        1);
        check("a drop the server skips in a table has no chance", Double.isNaN(s.tables.get(0)[3]));

        // As a box is first set up: five main drops at 1/128, and tables of 40%, 8% and 2% whose
        // rewards are all 1/128.
        List<ServerDropRates.Entry> box = new ArrayList<>();
        for (int i = 0; i < 5; i++) box.add(item(1 / 128.0, i));
        int[][] sizes = {{5, 0}, {4, 0}, {8, 0}};
        double[] chances = {0.40, 0.08, 0.02};
        for (int t = 0; t < 3; t++) {
            List<ServerDropRates.Entry> in = new ArrayList<>();
            for (int i = 0; i < sizes[t][0]; i++) in.add(item(1 / 128.0, i));
            box.add(new ServerDropRates.Entry(chances[t], "group", null, 1, 5 + t, in));
        }
        for (double boost : new double[] {0, 1}) {
            ServerDropRates.Chances b =
                    ServerDropRates.perKill(
                            List.of(), List.of(), box, List.of(), 1, Map.of(), boost);
            String at = boost == 0 ? " at the wiki's rates" : " in game";
            same("the main table's own drops share what the tables leave" + at, 0.10, b.main[0]);
            same("a table's rewards share it by their rates" + at, 0.08, b.tables.get(5)[0]);
            same("so the 8% table's four get 2% each" + at, 0.02, b.tables.get(6)[3]);
            same("and the 2% table's eight a quarter percent" + at, 0.0025, b.tables.get(7)[7]);
            same("a table's own row is its chance" + at, 0.40, b.main[5]);
        }
        ServerDropRates.Chances x5box =
                ServerDropRates.perKill(List.of(), List.of(), box, List.of(), 1, Map.of(), 5);
        same("at 5x a 1-in-400 reward is boosted", 0.0125, x5box.tables.get(7)[0]);

        ServerDropRates.Chances rolled =
                ServerDropRates.simulate(
                        List.of(),
                        List.of(),
                        box,
                        List.of(),
                        1,
                        1,
                        Map.of(),
                        5,
                        400_000,
                        new java.util.Random(3));
        same(
                "rolled 400,000 times, the main table's drop comes out as worked out",
                x5box.main[0],
                rolled.main[0],
                0.003);
        same("and the 40% table's", x5box.tables.get(5)[2], rolled.tables.get(5)[2], 0.003);
        same(
                "and the boosted very rare one",
                x5box.tables.get(7)[0],
                rolled.tables.get(7)[0],
                0.001);
        double all = 0;
        for (double d : rolled.main) all += d;
        same("one reward an open", 1.0, all, 1e-12);
    }

    /** A raid's rewards, and a mystery box that holds its uniques. */
    private static void raids() {
        String raid =
                String.join(
                        "\n",
                        "{",
                        "  \"raid\": \"Chambers of Xeric\",",
                        "  \"hard\": \"Challenge Mode\",",
                        "  \"uniques\": {",
                        "    \"about\": \"One of them\",",
                        "    \"drops\": [",
                        "      {\"obj\": \"scroll\", \"rate\": \"3/4\"},",
                        "      {\"obj\": \"bow\", \"rate\": \"1/4\", \"hard_rate\": \"1/2\"}",
                        "    ]",
                        "  },",
                        "  \"boxes\": {",
                        "    \"about\": \"On top\",",
                        "    \"drops\": []",
                        "  }",
                        "}",
                        "");
        ServerDropFile f = ServerDropFile.of("raids/Chambers_of_Xeric", raid);
        same("a raid is a kind of its own", "raid", f.kind());
        same(
                "with its four lists",
                List.of(Section.UNIQUES, Section.COMMON, Section.EXTRAS, Section.BOXES),
                f.sections());
        same("each saying how it is rolled", "One of them", f.about(Section.UNIQUES));
        same("or nothing when the file does not", null, f.about(Section.EXTRAS));
        f.setEntry(
                Section.UNIQUES,
                0,
                ServerDropFile.with(f.entries(Section.UNIQUES).get(0), "hard_rate", "1/2"));
        check(
                "a rate for the harder mode goes beside the normal one",
                f.fileText()
                        .contains(
                                "{\"obj\": \"scroll\", \"rate\": \"3/4\","
                                        + " \"hard_rate\": \"1/2\"},"));
        Map<String, Object> box = new LinkedHashMap<>();
        box.put("obj", "cox_box");
        box.put("rate", "1/100");
        f.insertEntry(Section.BOXES, 0, box);
        check(
                "a box added to an empty list gets a line of its own",
                f.fileText()
                        .contains(
                                "    \"drops\": [\n"
                                        + "      {\"obj\": \"cox_box\", \"rate\": \"1/100\"}\n"
                                        + "    ]"));

        check(
                "a box's table can be a raid's uniques",
                ServerDropFile.isRaid(Map.of("table", "raids/Chambers_of_Xeric")));
        check("a shared table is not", !ServerDropFile.isRaid(Map.of("table", "gem_drop_table")));
        // The engine gives the raid's uniques as the entry's children, as the server does.
        List<ServerDropRates.Entry> uniques =
                List.of(
                        new ServerDropRates.Entry(3 / 4.0, "item", null, 1, 0),
                        new ServerDropRates.Entry(1 / 4.0, "item", null, 1, 1));
        List<ServerDropRates.Entry> main =
                List.of(new ServerDropRates.Entry(1, "table", "raids/x", 1, 0, uniques));
        ServerDropRates.Chances c =
                ServerDropRates.perKill(List.of(), List.of(), main, List.of(), 1, Map.of(), 1);
        same("a box that is the raid's uniques gives one every open", 1.0, c.main[0], 1e-12);
        same("at the raid's own odds", 1 / 4.0, c.tables.get(0)[1], 1e-12);
    }

    /**
     * Every file of a real data/drops: read back, and four edits that must each undo themselves.
     */
    private static void realFolder(Path dir) throws Exception {
        if (dir == null) {
            skipped.add("no data/drops folder given - not checked against a server's own tables");
            return;
        }
        List<Path> files;
        try (Stream<Path> s = Files.walk(dir)) {
            files = s.filter(p -> p.toString().endsWith(".json")).toList();
        }
        List<String> bad = new ArrayList<>();
        int edits = 0;
        for (Path p : files) {
            String orig = Files.readString(p);
            ServerDropFile f = ServerDropFile.of(p.getFileName().toString(), orig);
            if (!f.fileText().equals(orig)) bad.add(p.getFileName() + " does not read back");
            for (Section s : f.sections()) {
                List<Map<String, Object>> es = f.entries(s);
                for (int i = 0; i < es.size(); i += Math.max(1, es.size() / 3)) {
                    edits++;
                    f.setEntry(s, i, es.get(i));
                    f.removeEntry(s, i);
                    f.insertEntry(s, i, es.get(i));
                    if (es.size() > 1) {
                        f.moveEntry(s, i, s, i == 0 ? 2 : 0);
                        f.moveEntry(s, i == 0 ? 1 : 0, s, i == 0 ? 0 : i + 1);
                    }
                    if (!f.fileText().equals(orig)) {
                        bad.add(p.getFileName() + " " + s + " " + i);
                        f.restore(orig);
                    }
                }
            }
        }
        same(
                "all "
                        + files.size()
                        + " files read back, and "
                        + edits
                        + " entries set, removed and re-added, moved and moved back,"
                        + " each leave the file as it was",
                List.of(),
                bad.subList(0, Math.min(5, bad.size())));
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

    private static void same(String what, double expected, double actual, double tolerance) {
        check(
                what
                        + (Math.abs(expected - actual) <= tolerance
                                ? ""
                                : " - expected " + expected + ", got " + actual),
                Math.abs(expected - actual) <= tolerance);
    }

    private static void same(String what, double expected, double actual) {
        same(what, expected, actual, 1e-12);
    }
}
