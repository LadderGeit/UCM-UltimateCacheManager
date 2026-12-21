package com.ucm.engine;

import com.ucm.FileNames;
import com.ucm.drops.ServerDropFile;
import com.ucm.drops.ServerDropFile.Section;
import com.ucm.drops.ServerDropRates;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The Drop Table Editor for a server whose tables are the wiki's ({@code <server>/data/drops},
 * {@link ServerDropFile}), while a packed cache is in use. The page is {@code serverdrops.js}; item
 * search and icons come from the {@link Drops} engine, which reads the packed cache's items then.
 *
 * <p>What the page shows for every entry is what the server does with it: its chance per kill at
 * the wiki's rate, its chance as the server rolls it at a drop rate ({@link ServerDropRates}), and
 * whether the server skips it and why, by the same rules as its {@code DropTables.load} (an item
 * name the cache does not know, an {@code obj} and {@code id} naming different items, a note an
 * item does not have, a {@code when} condition, a clue tier with no casket).
 *
 * <p>History is whole-file snapshots; "unsaved" is a comparison with the text on disk, so undoing
 * back to it clears it. Edits name an entry by its section and index in the document the page was
 * sent, with that document's version.
 */
final class ServerDrops {

    /** A simulated rate this many standard deviations from the expected one is flagged. */
    private static final double SIM_OFF_SDS = 4.5;

    /** Opens one simulation may roll. */
    private static final long MAX_SIMULATE = 10_000_000;

    /** Table shares a hair over 100% from rounding still count as 100%. */
    private static final double SHARE_SLACK = 1e-9;

    static final String EDITOR_ID = Drops.EDITOR_ID;
    private static final int MAX_UNDO = 100;
    private static final List<String> GROUPS =
            List.of("bosses", "slayer", "monsters", "raids", "tables", "caskets");
    private static final Map<String, String> CASKETS =
            Map.of(
                    "beginner",
                    "trail_reward_casket_beginner",
                    "easy",
                    "trail_reward_casket_easy",
                    "medium",
                    "trail_reward_casket_medium",
                    "hard",
                    "trail_reward_casket_hard",
                    "elite",
                    "trail_reward_casket_elite",
                    "master",
                    "trail_reward_casket_master");

    /**
     * The impling jars whose loot the impling tables are (the server's Hunter.kt): impling_dragon
     * is a dragon impling jar's.
     */
    private static final Map<String, String> IMPLING_JARS =
            Map.of(
                    "impling_baby",
                    "ii_captured_impling_1",
                    "impling_young",
                    "ii_captured_impling_2",
                    "impling_gourmet",
                    "ii_captured_impling_3",
                    "impling_earth",
                    "ii_captured_impling_4",
                    "impling_essence",
                    "ii_captured_impling_5",
                    "impling_eclectic",
                    "ii_captured_impling_6",
                    "impling_nature",
                    "ii_captured_impling_7",
                    "impling_magpie",
                    "ii_captured_impling_8",
                    "impling_ninja",
                    "ii_captured_impling_9",
                    "impling_dragon",
                    "ii_captured_impling_10");

    private static final String DEFAULT_RATE = "1/128";

    /** What a raid's mystery box starts at when it is added, as the server's own does. */
    private static final String BOX_RATE = "1/100";

    private Path folder;
    private ServerDropFile current;
    private String savedText;
    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();
    private int version;

    /**
     * The last simulation of the open table: what it counted, over how many opens, at which drop
     * rate, of which version.
     */
    private ServerDropRates.Chances sim;

    private long simOpens;
    private double simBoost;
    private int simVersion = -1;

    private Path symbolsDir;

    /** The layout the folders and symbols were read from. */
    private com.ucm.packed.ServerLayout layoutRead;

    /**
     * The server's customs/items, whose symbol names count as items' too, and how it looked when
     * last read.
     */
    private Path customItems;

    /** The server's customs/npcs, whose symbol names count as npcs' too. */
    private Path customNpcs;

    private String customStamp = "";
    private final Map<String, Integer> objs = new HashMap<>();
    private final Map<Integer, String> objNames = new HashMap<>();
    private final Map<String, Integer> npcs = new HashMap<>();
    private com.ucm.item.ItemCache items;

    /** For the header's picture: the view's npcs, their textures, and item icons. */
    private com.ucm.toml.Defs npcDefs;

    private com.ucm.render.GroundTextures textures;
    private com.ucm.item.ItemIcon icons;

    /** The view's item ids, read once: an entry naming any other is skipped by the server. */
    private java.util.Set<Integer> itemIds;

    /** The customs/items items by name; one the cache lacks gets in at the server's next start. */
    private Map<Integer, String> customNames = Map.of();

    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, Integer[]> notes = new HashMap<>();

    // --- where ---------------------------------------------------------------------------

    private void follow() {
        Path source = com.ucm.Settings.usePacked() ? PackedSource.source() : null;
        com.ucm.packed.ServerLayout l = source == null ? null : PackedSource.layout();
        Path now = l == null ? null : l.drops();
        // A path moved in Settings (the symbols, a customs folder) is read again too, not only
        // another drops folder.
        if (!java.util.Objects.equals(now, folder) || !java.util.Objects.equals(l, layoutRead)) {
            folder = now;
            layoutRead = l;
            current = null;
            undo.clear();
            redo.clear();
            customItems = l == null ? null : l.customItems();
            customNpcs = l == null ? null : l.customNpcs();
            customStamp = stamp(customItems) + "|" + stamp(customNpcs);
            readSymbols(l);
        } else if (!customStamp.equals(stamp(customItems) + "|" + stamp(customNpcs))) {
            // A custom item or npc was added or given a symbol since: the drop tables may name it.
            customStamp = stamp(customItems) + "|" + stamp(customNpcs);
            readSymbols(l);
        }
        if (items == null && source != null) {
            try {
                items = com.ucm.Caches.items(com.ucm.packed.PackedView.tomlRoot().toFile());
                itemIds = new java.util.HashSet<>(items.itemIds());
                npcDefs =
                        com.ucm.Caches.npcs(
                                com.ucm.toml.CachePaths.from(items.tomlRoot().toPath()));
                textures = com.ucm.render.GroundTextures.from(items.tomlRoot());
                icons = com.ucm.Caches.icons(com.ucm.packed.PackedView.tomlRoot().toFile());
            } catch (RuntimeException e) {
                items = null;
            }
        }
    }

    private void readSymbols(com.ucm.packed.ServerLayout l) {
        objs.clear();
        objNames.clear();
        npcs.clear();
        names.clear();
        notes.clear();
        stackables.clear();
        symbolsDir = l == null ? null : l.symbols();
        if (symbolsDir == null) return;
        read(symbolsDir.resolve("obj.sym"), objs);
        read(symbolsDir.resolve("npc.sym"), npcs);
        // The server adds customs/items' symbols to obj.sym's (SymLookup) and refuses one that
        // clashes.
        for (Map.Entry<String, Integer> e :
                com.ucm.packed.CustomItems.symbols(customItems).entrySet()) {
            objs.putIfAbsent(e.getKey(), e.getValue());
        }
        customNames = com.ucm.packed.CustomItems.names(customItems);
        for (Map.Entry<String, Integer> e : objs.entrySet())
            objNames.putIfAbsent(e.getValue(), e.getKey());
        // And customs/npcs' to npc.sym's: a drop table can name a new npc.
        try {
            for (com.ucm.packed.CustomNpcs.Entry e :
                    com.ucm.packed.CustomNpcs.load(customNpcs).values()) {
                if (e.fields.get("symbol") instanceof String s) npcs.putIfAbsent(s, e.id);
            }
        } catch (IOException | RuntimeException ignored) {
            // A folder the server cannot read names nothing here; the server stops on it with the
            // file named.
        }
    }

    /**
     * How many item files [folder] holds and when the newest changed: enough to tell a custom item
     * was added or edited.
     */
    private static String stamp(Path folder) {
        if (folder == null || !Files.isDirectory(folder)) return "";
        try (Stream<Path> s = Files.list(folder)) {
            long[] out = {0, 0};
            s.filter(p -> p.toString().endsWith(".json"))
                    .forEach(p -> {
                        out[0]++;
                        try {
                            out[1] = Math.max(out[1], Files.getLastModifiedTime(p).toMillis());
                        } catch (IOException ignored) {
                            // Counted, without a time.
                        }
                    });
            return out[0] + "@" + out[1];
        } catch (IOException e) {
            return "";
        }
    }

    private static void read(Path file, Map<String, Integer> into) {
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    into.put(
                            line.substring(tab + 1).trim(),
                            Integer.parseInt(line.substring(0, tab).trim()));
                } catch (NumberFormatException ignored) {
                    // Not a symbol line.
                }
            }
        } catch (IOException ignored) {
            // Without symbols, names show as written.
        }
    }

    private Path need() {
        follow();
        if (folder == null) {
            throw new Engine.Refused(
                    "No drop tables: the packed cache's server has no drop tables folder ("
                            + PackedSource.layout().where("drops")
                            + "). Set it under Settings > Cache > Server paths");
        }
        return folder;
    }

    // --- the list ------------------------------------------------------------------------

    synchronized Map<String, Object> state() throws IOException {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("packed", true);
        out.put("folder", folder == null ? null : folder.toString());
        List<Object> groups = new ArrayList<>();
        if (folder != null) {
            for (String g : GROUPS) {
                if (Files.isDirectory(folder.resolve(g)))
                    groups.add(Map.of("key", g, "count", names(g).size()));
            }
        }
        out.put("groups", groups);
        out.put("boost", boost());
        out.put("open", current == null ? null : current.name);
        out.put("dirty", dirty());
        return out;
    }

    synchronized Map<String, Object> list(String group) throws IOException {
        need();
        if (!GROUPS.contains(group)) throw new Engine.Refused("No such group of tables: " + group);
        return Map.of("group", group, "names", names(group));
    }

    private List<String> names(String group) throws IOException {
        Path dir = folder.resolve(group);
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".json"))
                    .map(n -> group + "/" + FileNames.without(n, FileNames.JSON))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }
    }

    private Path fileFor(String name) {
        Path f = folder.resolve(name + ".json").normalize();
        if (!f.startsWith(folder)) throw new Engine.Refused("Not a drop table: " + name);
        return f;
    }

    // --- the open file -------------------------------------------------------------------

    synchronized Map<String, Object> open(String name) throws IOException {
        need();
        Path f = fileFor(name);
        if (!Files.isRegularFile(f)) throw new Engine.Refused(name + " is not in data/drops");
        current = ServerDropFile.read(f, name);
        savedText = current.fileText();
        undo.clear();
        redo.clear();
        version++;
        return document();
    }

    private boolean dirty() {
        return current != null && !current.fileText().equals(savedText);
    }

    synchronized Map<String, Object> document() throws IOException {
        if (current == null) return null;
        Map<String, Object> top = current.top();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("version", version);
        doc.put("name", current.name);
        String bare = pretty(current.name.substring(current.name.indexOf('/') + 1));
        Integer opened = openedFrom();
        if (opened != null) {
            // The item that opens the table (an impling jar, a mystery box): its name, as the game
            // shows it.
            String itemName = nameFor(opened);
            doc.put("title", itemName != null && !itemName.isEmpty() ? itemName : bare);
            doc.put(
                    "item",
                    Map.of("symbol", objNames.getOrDefault(opened, tableName()), "id", opened));
        } else {
            doc.put("title", current.kind().equals("casket") ? bare + " reward casket" : bare);
        }
        boolean raid = current.kind().equals("raid");
        if (raid) {
            doc.put("title", String.valueOf(top.get("raid")));
            doc.put("hard", top.get("hard"));
            doc.put("points", usesPoints());
        }
        doc.put("file", fileFor(current.name).toString());
        doc.put("kind", current.kind());
        doc.put("source", top.get("source"));
        doc.put("dirty", dirty());
        doc.put("canUndo", !undo.isEmpty());
        doc.put("canRedo", !redo.isEmpty());
        doc.put("boost", boost());
        doc.put("box", isBox());
        Object rolls = current.rolls();
        doc.put("rolls", rolls == null ? null : String.valueOf(rolls));

        List<Object> npcList = new ArrayList<>();
        if (top.get("npcs") instanceof List<?> l) {
            for (Object n : l) {
                Integer id = npcs.get(String.valueOf(n));
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", String.valueOf(n));
                m.put("id", id);
                npcList.add(m);
            }
        }
        doc.put("npcs", npcList);
        if (raid) {
            int problems = raidSections(doc);
            doc.put("problems", problems);
            return doc;
        }

        // The entries as the maths takes them: null where the server skips one.
        Map<Section, List<Map<String, Object>>> entries = new LinkedHashMap<>();
        Map<Section, List<ServerDropRates.Entry>> math = new LinkedHashMap<>();
        Map<Section, List<String>> skips = new LinkedHashMap<>();
        for (Section s : Section.values()) {
            List<Map<String, Object>> list =
                    current.sections().contains(s) ? current.entries(s) : List.of();
            entries.put(s, list);
            List<ServerDropRates.Entry> m = new ArrayList<>();
            List<String> why = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                String skip = skipped(list.get(i));
                why.add(skip);
                m.add(skip == null ? entry(list.get(i), i) : null);
            }
            math.put(s, m);
            skips.put(s, why);
        }
        double rollsAvg = averageRolls(rolls);
        Map<String, List<ServerDropRates.Entry>> shared = sharedTables();
        boolean shared_ = current.kind().equals("shared");
        List<ServerDropRates.Entry> mainList =
                shared_ ? math.get(Section.SHARED) : math.get(Section.MAIN);
        ServerDropRates.Chances wiki =
                ServerDropRates.perKill(
                        math.get(Section.ALWAYS),
                        math.get(Section.PREROLL),
                        mainList,
                        math.get(Section.TERTIARY),
                        shared_ ? 1 : rollsAvg,
                        shared,
                        0);
        ServerDropRates.Chances game =
                shared_
                        ? wiki
                        : ServerDropRates.perKill(
                                math.get(Section.ALWAYS),
                                math.get(Section.PREROLL),
                                mainList,
                                math.get(Section.TERTIARY),
                                rollsAvg,
                                shared,
                                tableBoost());

        // A simulation shows only beside the table and drop rate it rolled.
        ServerDropRates.Chances sm =
                sim != null && simVersion == version && simBoost == tableBoost() && !shared_
                        ? sim
                        : null;
        doc.put("sim", sm == null ? null : Map.of("opens", simOpens, "boost", simBoost));
        List<Object> sections = new ArrayList<>();
        int problems = 0;
        for (Section s : current.sections()) {
            double[] w = chances(wiki, s),
                    g = chances(game, s),
                    sd = sm == null ? null : chances(sm, s);
            List<Object> rows = new ArrayList<>();
            List<Object> tables = new ArrayList<>();
            List<Map<String, Object>> list = entries.get(s);
            for (int i = 0; i < list.size(); i++) {
                if (s == Section.MAIN && isNamed(list.get(i))) {
                    // A named table is shown as a section of its own, under the main table; a
                    // raid's uniques are one the raid's own file holds.
                    Map<String, Object> t =
                            tableSection(
                                    list.get(i),
                                    i,
                                    wiki.tables.get(i),
                                    game.tables.get(i),
                                    w[i],
                                    g[i],
                                    sm == null ? null : sm.tables.get(i));
                    problems += (int) t.remove("problems");
                    tables.add(t);
                    continue;
                }
                Map<String, Object> row = row(s, i, list.get(i), skips.get(s).get(i), w[i], g[i]);
                if (sd != null) addSim(row, sd[i], g[i]);
                if (row.get("skipped") != null || row.get("problem") != null) problems++;
                rows.add(row);
            }
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("key", s.name());
            sec.put("label", s.label);
            sec.put("present", current.has(s));
            sec.put("about", about(s));
            sec.put("rows", rows);
            if (s == Section.MAIN) {
                sec.put("tables", tables);
                // The main table's own drops share what its named tables leave of 100% (the
                // server's flattenMain).
                String left = percent(Math.max(0, 1 - tableShare(list)));
                sec.put("share", tables.isEmpty() ? null : left);
                sec.put("free", left);
            }
            sections.add(sec);
        }
        doc.put("sections", sections);
        doc.put("problems", problems);
        return doc;
    }

    private static double[] chances(ServerDropRates.Chances c, Section s) {
        return switch (s) {
            case ALWAYS -> c.always;
            case PREROLL -> c.preroll;
            case TERTIARY -> c.tertiary;
            default -> c.main;
        };
    }

    /**
     * A named table of the main table as the page shows it: its name, its chance, and its drops as
     * rows of their own, each with its chance per kill. [index] is the table's place in the main
     * table, which its rows' edits name.
     */
    private Map<String, Object> tableSection(
            Map<String, Object> e,
            int index,
            double[] wiki,
            double[] game,
            double wikiAll,
            double gameAll,
            double[] simulated) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("table", index);
        boolean raid = ServerDropFile.isRaid(e);
        String link = raid ? String.valueOf(e.get("table")) : null;
        t.put(
                "name",
                raid
                        ? raidName(link) + " uniques"
                        : e.get("name") == null ? "Table" : String.valueOf(e.get("name")));
        t.put("link", link != null && Files.isRegularFile(fileFor(link)) ? link : null);
        t.put("raid", raid);
        t.put("rate", e.get("rate") == null ? "" : String.valueOf(e.get("rate")));
        List<Object> rows = new ArrayList<>();
        int problems = 0;
        List<Map<String, Object>> drops =
                raid ? raidUniques(link) : current.entries(Section.MAIN, index);
        for (int i = 0; i < drops.size(); i++) {
            String skip = skipped(drops.get(i));
            Map<String, Object> row =
                    row(Section.MAIN, index, i, drops.get(i), skip, at(wiki, i), at(game, i));
            if (simulated != null) addSim(row, at(simulated, i), at(game, i));
            if (skip != null || row.get("problem") != null) problems++;
            rows.add(row);
        }
        // Rates inside a table say how its rewards share it (five at 1/128: a fifth each), as the
        // server rolls them.
        t.put(
                "about",
                raid
                        ? drops.isEmpty()
                                ? "the raid has no uniques, so the server skips it"
                                : "at the raid's own odds, always the same as its chest's"
                        : drops.isEmpty()
                        ? "no rewards yet: in game its share goes to the other tables"
                        : "its rewards share it by their rates");
        t.put("wiki", ServerDropRates.oneIn(wikiAll));
        t.put("game", ServerDropRates.oneIn(gameAll));
        t.put("rows", rows);
        t.put("problems", problems);
        return t;
    }

    private static double at(double[] d, int i) {
        return d == null || i >= d.length ? Double.NaN : d[i];
    }

    /** Whether [e] is picked as a table of its own: a named table, or a raid's uniques. */
    private static boolean isNamed(Map<String, Object> e) {
        return ServerDropFile.isTable(e) || ServerDropFile.isRaid(e);
    }

    // --- raids ---------------------------------------------------------------------------

    /**
     * The open raid's lists for the page, and how many entries the server leaves out. One of the
     * uniques and of the normal loot is picked by rate, so their chance is their share of the list;
     * an extra's and a box's is its own rate. In the harder mode an entry without a rate for it
     * keeps its normal one (the server's RaidTable.Reward).
     */
    private int raidSections(Map<String, Object> doc) throws IOException {
        Map<String, String> boxTables = boxTables();
        List<Object> sections = new ArrayList<>();
        int problems = 0;
        for (Section s : current.sections()) {
            List<Map<String, Object>> list = current.entries(s);
            boolean picked = s == Section.UNIQUES || s == Section.COMMON;
            double normal = 0, hard = 0;
            for (Map<String, Object> e : list) {
                if (!picked || skipped(e) != null) continue;
                normal += rateOf(e, "rate");
                hard += hardRateOf(e);
            }
            List<Object> rows = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) {
                Map<String, Object> e = list.get(i);
                String skip = skipped(e);
                double n = rateOf(e, "rate"), h = hardRateOf(e);
                // One whose chance the raid works out is told in words, not as a number.
                boolean told = skip != null || e.get("chance") != null;
                double chance = told ? Double.NaN : picked ? share(n, normal) : n;
                double hardChance = told ? Double.NaN : picked ? share(h, hard) : h;
                Map<String, Object> row = row(s, i, e, skip, chance, hardChance);
                row.put("hardRate", e.get("hard_rate"));
                row.put("points", e.get("points"));
                row.put("chance", e.get("chance"));
                if (s == Section.BOXES)
                    row.put("link", boxTables.get(String.valueOf(e.get("obj"))));
                if (skip != null) problems++;
                rows.add(row);
            }
            Map<String, Object> sec = new LinkedHashMap<>();
            sec.put("key", s.name());
            sec.put("label", s.label);
            sec.put("present", current.has(s));
            String about = current.about(s);
            sec.put("about", about == null ? "" : about);
            sec.put("rows", rows);
            sections.add(sec);
        }
        doc.put("sections", sections);
        return problems;
    }

    private static double share(double rate, double total) {
        return total > 0 ? rate / total : 0;
    }

    /** [e]'s rate in the harder mode: its own for it, else the normal one. */
    private static double hardRateOf(Map<String, Object> e) {
        return rateOf(e, e.get("hard_rate") == null ? "rate" : "hard_rate");
    }

    /** The rate [key] of a raid's entry; 0 when it has none or it does not read: never given. */
    private static double rateOf(Map<String, Object> e, String key) {
        try {
            return e.get(key) == null ? 0 : ServerDropRates.rate(String.valueOf(e.get(key)));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Whether the open raid gives any of its normal loot by the raider's points. */
    private boolean usesPoints() {
        return current.entries(Section.COMMON).stream().anyMatch(e -> e.get("points") != null);
    }

    /** "raids/Chambers_of_Xeric" as the raid's file names it, or by the file when it is missing. */
    private String raidName(String link) {
        try {
            Object name = ServerDropFile.read(fileFor(link), link).top().get("raid");
            if (name != null) return String.valueOf(name);
        } catch (IOException | RuntimeException ignored) {
            // Named by its file below; a missing one is marked where it is used.
        }
        return pretty(link.substring(ServerDropFile.RAIDS.length()));
    }

    /** Raid [link]'s uniques ("raids/Chambers_of_Xeric") on disk; none when it has no file. */
    private List<Map<String, Object>> raidUniques(String link) {
        try {
            return ServerDropFile.read(fileFor(link), link).entries(Section.UNIQUES);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** Each mystery box's symbol with the casket table that opens it, as the server pairs them. */
    private Map<String, String> boxTables() throws IOException {
        Map<String, String> out = new HashMap<>();
        for (String name : names("caskets")) {
            try {
                Object opens = ServerDropFile.read(fileFor(name), name).top().get("items");
                if (opens instanceof List<?> l)
                    for (Object box : l) out.putIfAbsent(String.valueOf(box), name);
            } catch (RuntimeException ignored) {
                // A file that does not parse opens nothing.
            }
        }
        return out;
    }

    /** What the named tables in [list] add up to. */
    private static double tableShare(List<Map<String, Object>> list) {
        double sum = 0;
        for (Map<String, Object> e : list) {
            if (!isNamed(e)) continue;
            try {
                sum +=
                        e.get("rate") == null
                                ? 0
                                : ServerDropRates.rate(String.valueOf(e.get("rate")));
            } catch (NumberFormatException ex) {
                // a table whose chance does not read is picked never, as the server reads it as 0
                // too
            }
        }
        return sum;
    }

    /**
     * The simulated chance beside the worked-out one, and whether they are further apart than luck
     * explains: over 4.5 standard deviations of the count, the line the server's own DropTables
     * simulate draws.
     */
    private void addSim(Map<String, Object> row, double got, double want) {
        if (Double.isNaN(got)) return;
        row.put("sim", ServerDropRates.oneIn(got));
        if (Double.isNaN(want)) return;
        double n = simOpens;
        double sd = Math.sqrt(n * want * (want < 1 ? 1 - want : 1));
        row.put("simOff", Math.abs(got - want) * n > SIM_OFF_SDS * Math.max(sd, 1));
    }

    /**
     * Rolls the open table [count] times as the server does at the drop rate shown, counting what
     * drops ({@link ServerDropRates#simulate}); the document then carries the counts. A shared
     * table is not simulated: the server rolls one only where a monster names it.
     */
    synchronized Map<String, Object> simulate(Map<String, Object> p) throws IOException {
        if (current == null) throw new Engine.Refused("No table is open");
        if (current.kind().equals("raid"))
            throw new Engine.Refused(
                    "A raid's rewards depend on the party's points,"
                            + " so they are not simulated here");
        if (current.kind().equals("shared"))
            throw new Engine.Refused(
                    "A shared table is rolled where a monster names it: simulate that monster");
        long n = p.get("count") instanceof Number c ? c.longValue() : 0;
        if (n < 1 || n > MAX_SIMULATE)
            throw new Engine.Refused(
                    String.format(
                            java.util.Locale.ROOT, "Simulate 1 to %,d at a time", MAX_SIMULATE));
        int[] rolls = rollRange(current.rolls());
        sim =
                ServerDropRates.simulate(
                        mathOf(Section.ALWAYS),
                        mathOf(Section.PREROLL),
                        mathOf(Section.MAIN),
                        mathOf(Section.TERTIARY),
                        rolls[0],
                        rolls[1],
                        sharedTables(),
                        tableBoost(),
                        n,
                        new java.util.Random());
        simOpens = n;
        simBoost = tableBoost();
        simVersion = version;
        return document();
    }

    /** [s]'s entries as the maths takes them: null where the server skips one. */
    private List<ServerDropRates.Entry> mathOf(Section s) {
        List<Map<String, Object>> list =
                current.sections().contains(s) ? current.entries(s) : List.of();
        List<ServerDropRates.Entry> m = new ArrayList<>();
        for (int i = 0; i < list.size(); i++)
            m.add(skipped(list.get(i)) == null ? entry(list.get(i), i) : null);
        return m;
    }

    /** The main table's rolls as a range: 3 as 3 to 3, "2-4" as 2 to 4. */
    private static int[] rollRange(Object rolls) {
        if (rolls instanceof Integer i) return new int[] {i, i};
        String[] p = String.valueOf(rolls).split("-");
        try {
            int lo = Integer.parseInt(p[0].trim()), hi = Integer.parseInt(p[p.length - 1].trim());
            return new int[] {lo, Math.max(lo, hi)};
        } catch (NumberFormatException e) {
            return new int[] {1, 1};
        }
    }

    /** 0.08 as "8%", 0.125 as "12.5%". */
    private static String percent(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v * 100).replaceAll("\\.?0+$", "")
                + "%";
    }

    private String about(Section s) {
        return switch (s) {
            case ALWAYS -> "Every kill";
            case PREROLL -> "Rolled first on each main roll; a hit ends that roll";
            case MAIN ->
                    (current.kind().equals("casket")
                                    ? "Rolled " + current.rolls() + " times, one reward each"
                                    : "Rolled "
                                            + current.rolls()
                                            + (String.valueOf(current.rolls()).equals("1")
                                                    ? " time"
                                                    : " times")
                                            + " a kill, one drop each")
                            + tablesShare();
            case TERTIARY -> "Each rolled on its own, every kill";
            case SHARED -> "Rolled where a monster names this table, at these rates";
            case UNIQUES, COMMON, EXTRAS, BOXES -> "";
        };
    }

    /**
     * With named tables, how the main table's own drops come in: they share what the tables leave.
     */
    private String tablesShare() {
        List<Map<String, Object>> main = current.entries(Section.MAIN);
        if (main.stream().noneMatch(ServerDrops::isNamed)) return "";
        double named = tableShare(main);
        if (named > 1 + SHARE_SLACK)
            return "; the tables add up to "
                    + percent(named)
                    + ", scaled down to 100%, which leaves these none";
        return "; its drops share what the tables leave, by their rates";
    }

    private Map<String, Object> row(
            Section s, int index, Map<String, Object> e, String skip, double wiki, double game) {
        return row(s, -1, index, e, skip, wiki, game);
    }

    /** A row of [s], or of its named table [table] (-1: of [s] itself), whose edits name both. */
    private Map<String, Object> row(
            Section s,
            int table,
            int index,
            Map<String, Object> e,
            String skip,
            double wiki,
            double game) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("section", s.name());
        m.put("table", table);
        m.put("index", index);
        String kind = kindOf(e);
        m.put("kind", kind);
        Integer itemId = null;
        String label;
        switch (kind) {
            case "clue" -> {
                String tier = String.valueOf(e.get("clue")).toLowerCase();
                itemId = objs.get(CASKETS.getOrDefault(tier, ""));
                label = "Clue scroll (" + tier + ")";
                // The casket the server gives for it, whose own table the page can open.
                if (Files.isRegularFile(folder.resolve("caskets").resolve(tier + ".json")))
                    m.put("link", "caskets/" + tier);
            }
            case "table" -> {
                label = pretty(String.valueOf(e.get("table")));
                // The shared table it rolls, for the page to open; none when tables/ lacks it
                // (flagged below).
                if (!sharedTableMissing(String.valueOf(e.get("table"))))
                    m.put("link", "tables/" + e.get("table"));
                if (e.get("talisman") != null) m.put("talisman", String.valueOf(e.get("talisman")));
                if (e.get("rolls") != null) m.put("rolls", String.valueOf(e.get("rolls")));
            }
            case "nothing" -> label = "Nothing";
            case "talisman" -> label = "Talisman (as the table that names this one says)";
            case "group" -> label = "Table \"" + e.getOrDefault("name", "") + "\"";
            default -> {
                itemId = itemOf(e);
                boolean fresh = itemId != null && !inCache(itemId);
                // A custom item made since the server last packed its cache.
                m.put("fresh", fresh && customNames.containsKey(itemId));
                String name = itemId == null ? null : nameFor(itemId);
                label =
                        name != null && !name.isEmpty()
                                ? name
                                : e.get("obj") != null
                                        ? String.valueOf(e.get("obj"))
                                        : "item " + e.get("id");
            }
        }
        m.put("label", label);
        m.put("itemId", itemId);
        m.put("obj", e.get("obj"));
        m.put("id", e.get("id"));
        m.put("rate", e.get("rate") == null ? null : String.valueOf(e.get("rate")));
        m.put("amount", e.get("amount") == null ? null : String.valueOf(e.get("amount")));
        m.put("noted", Boolean.TRUE.equals(e.get("noted")));
        // Whether "noted" means anything for this item: one without a noted form (coins, arrows,
        // anything
        // stackable) is skipped by the server when noted, so the page greys the box out.
        m.put("canNote", itemId != null && kind.equals("item") && hasNote(itemId));
        m.put("stackable", itemId != null && kind.equals("item") && stackable(itemId));
        // A noted drop shows the note's own picture, as the game does.
        boolean shownNoted =
                itemId != null && Boolean.TRUE.equals(e.get("noted")) && hasNote(itemId);
        // One the cache does not have yet has no picture yet either.
        boolean drawn = itemId != null && inCache(itemId);
        m.put("iconId", shownNoted ? noteOf(itemId)[0] : drawn ? itemId : null);
        m.put("note", e.get("note"));
        m.put("when", e.get("when"));
        m.put("onKill", e.get("on_kill"));
        if (e.get("with") instanceof List<?> with) {
            List<String> labels = new ArrayList<>();
            for (Object w : with) {
                if (w instanceof Map<?, ?> wm) {
                    @SuppressWarnings("unchecked")
                    Integer wid = itemOf((Map<String, Object>) wm);
                    String n = wid == null ? null : nameFor(wid);
                    labels.add(n != null ? n : String.valueOf(wm.get("obj")));
                }
            }
            m.put("with", labels);
        }
        m.put("skipped", skip);
        String problem = null;
        if (kind.equals("table")
                && skip == null
                && sharedTableMissing(String.valueOf(e.get("table")))) {
            problem =
                    "There is no shared table \""
                            + e.get("table")
                            + "\" in tables/: the server rolls nothing for it";
        }
        m.put("problem", problem);
        m.put("wiki", ServerDropRates.oneIn(wiki));
        m.put("game", ServerDropRates.oneIn(game));
        m.put("wikiP", Double.isNaN(wiki) ? null : wiki);
        m.put("gameP", Double.isNaN(game) ? null : game);
        return m;
    }

    private static String kindOf(Map<String, Object> e) {
        if (ServerDropFile.isTable(e)) return "group";
        if (e.containsKey("clue")) return "clue";
        if (e.containsKey("nothing")) return "nothing";
        if (e.containsKey("table")) return "table";
        if (e.containsKey("talisman") && !e.containsKey("obj") && !e.containsKey("id"))
            return "talisman";
        return "item";
    }

    private static String pretty(String symbol) {
        String s = symbol.replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Why the server skips [e], as its DropTables.load decides; null when it rolls it. */
    private String skipped(Map<String, Object> e) {
        Object when = e.get("when");
        if (when != null)
            return "Has \"when\": \"" + when + "\", which the server does not roll here";
        switch (kindOf(e)) {
            case "clue" -> {
                String casket = CASKETS.get(String.valueOf(e.get("clue")).toLowerCase());
                if (casket == null || !objs.containsKey(casket))
                    return "No reward casket for this clue tier";
                return null;
            }
            case "table" -> {
                // A raid without a file, or with no uniques, is skipped (DropTables.entries).
                return ServerDropFile.isRaid(e)
                                && raidUniques(String.valueOf(e.get("table"))).isEmpty()
                        ? "There is no raid \"" + e.get("table") + "\" with uniques in it"
                        : null;
            }
            case "nothing", "talisman", "group" -> {
                return null;
            }
            default -> {
                Integer byName =
                        e.get("obj") == null ? null : objs.get(String.valueOf(e.get("obj")));
                Integer byId = e.get("id") instanceof Integer i ? i : null;
                if (e.get("obj") != null && byName == null)
                    return "The cache knows no item named \"" + e.get("obj") + "\"";
                if (byName != null && byId != null && !byName.equals(byId)) {
                    return "\"obj\" and \"id\" name different items ("
                            + byName
                            + " and "
                            + byId
                            + ")";
                }
                Integer id = byName != null ? byName : byId;
                if (id == null || (!inCache(id) && !customNames.containsKey(id)))
                    return "That item is not in the cache";
                if (Boolean.TRUE.equals(e.get("noted")) && !hasNote(id))
                    return "Noted, but the item has no note";
                return null;
            }
        }
    }

    /** Whether the packed cache has item [id]; true when it cannot be read. */
    private boolean inCache(int id) {
        return itemIds == null || itemIds.contains(id);
    }

    private Integer itemOf(Map<String, Object> e) {
        Integer byName = e.get("obj") == null ? null : objs.get(String.valueOf(e.get("obj")));
        if (byName != null) return byName;
        return e.get("id") instanceof Integer i ? i : null;
    }

    private boolean hasNote(int id) {
        Integer[] n = noteOf(id);
        if (n[0] == null || n[0] <= 0) return false;
        Integer[] note = noteOf(n[0]);
        return note[1] != null && note[1] != -1;
    }

    private final Map<Integer, Boolean> stackables = new HashMap<>();

    /** Whether an item stacks, from the view. */
    private boolean stackable(int id) {
        return stackables.computeIfAbsent(
                id,
                k -> {
                    if (items == null) return false;
                    try {
                        String raw = items.load(k).raw("stackable");
                        return raw != null && (raw.trim().equals("true") || raw.trim().equals("1"));
                    } catch (IOException | RuntimeException ex) {
                        return false;
                    }
                });
    }

    /** An item's noted_id and noted_template, from the view; nulls when unknown. */
    private Integer[] noteOf(int id) {
        return notes.computeIfAbsent(
                id,
                k -> {
                    if (items == null) return new Integer[2];
                    try {
                        com.ucm.item.ItemCache.ItemEntry e = items.load(k);
                        return new Integer[] {e.getInt("noted_id"), e.getInt("noted_template")};
                    } catch (IOException | RuntimeException ex) {
                        return new Integer[2];
                    }
                });
    }

    private String nameFor(int id) {
        if (items == null) return null;
        // A custom item the server has not packed yet goes by its own file.
        if (!inCache(id)) return customNames.get(id);
        return names.computeIfAbsent(
                id,
                k -> {
                    try {
                        return items.load(k).getString("name");
                    } catch (IOException | RuntimeException ex) {
                        return null;
                    }
                });
    }

    private ServerDropRates.Entry entry(Map<String, Object> e, int index) {
        double rate;
        try {
            rate = e.get("rate") == null ? 1 : ServerDropRates.rate(String.valueOf(e.get("rate")));
        } catch (NumberFormatException ex) {
            rate = 0;
        }
        int rolls = e.get("rolls") instanceof Integer r ? r : 1;
        List<ServerDropRates.Entry> children = null;
        Object drops =
                ServerDropFile.isRaid(e)
                        ? raidUniques(String.valueOf(e.get("table")))
                        : e.get("drops");
        if (drops instanceof List<?> l) {
            children = new ArrayList<>();
            for (int i = 0; i < l.size(); i++) {
                @SuppressWarnings("unchecked")
                Map<String, Object> d =
                        l.get(i) instanceof Map<?, ?> m
                                ? (Map<String, Object>) m
                                : new LinkedHashMap<>();
                children.add(skipped(d) == null ? entry(d, i) : null);
            }
        }
        return new ServerDropRates.Entry(
                rate,
                kindOf(e),
                e.get("table") == null ? null : String.valueOf(e.get("table")),
                rolls,
                index,
                children);
    }

    private static double averageRolls(Object rolls) {
        if (rolls instanceof Integer i) return i;
        String s = String.valueOf(rolls);
        try {
            String[] p = s.split("-");
            return p.length == 2
                    ? (Integer.parseInt(p[0].trim()) + Integer.parseInt(p[1].trim())) / 2.0
                    : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private Map<String, List<ServerDropRates.Entry>> sharedTables() throws IOException {
        Map<String, List<ServerDropRates.Entry>> out = new HashMap<>();
        Path dir = folder.resolve("tables");
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".json")).toList()) {
                String n = p.getFileName().toString();
                ServerDropFile f =
                        current.name.equals("tables/" + FileNames.without(n, FileNames.JSON))
                                ? current
                                : ServerDropFile.read(p, "tables/" + n);
                List<ServerDropRates.Entry> list = new ArrayList<>();
                List<Map<String, Object>> es = f.entries(Section.SHARED);
                for (int i = 0; i < es.size(); i++)
                    if (skipped(es.get(i)) == null) list.add(entry(es.get(i), i));
                out.put(FileNames.without(n, FileNames.JSON), list);
            }
        }
        return out;
    }

    private boolean sharedTableMissing(String table) {
        return !Files.isRegularFile(folder.resolve("tables").resolve(table + ".json"));
    }

    // --- edits ---------------------------------------------------------------------------

    synchronized Map<String, Object> edit(Map<String, Object> p) throws IOException {
        if (current == null) throw new Engine.Refused("No table is open");
        if (!(p.get("version") instanceof Number n) || n.intValue() != version) {
            throw new Engine.Refused("The table changed while that was on its way - try again");
        }
        String op = Json.str(p, "op");
        String before = current.fileText();
        try {
            switch (op == null ? "" : op) {
                case "set" ->
                        set(
                                section(p, "section"),
                                table(p, "table"),
                                index(p),
                                Json.str(p, "field"),
                                Json.str(p, "value"));
                case "item" -> {
                    Section s = section(p, "section");
                    int t = table(p, "table");
                    int i = index(p);
                    Map<String, Object> e = current.entries(s, t).get(i);
                    current.setEntry(s, t, i, itemFields(e, intOf(p, "itemId")));
                }
                case "add" -> {
                    Section s = section(p, "section");
                    Map<String, Object> e = itemFields(new LinkedHashMap<>(), intOf(p, "itemId"));
                    if (s != Section.ALWAYS)
                        e = ServerDropFile.with(e, "rate", firstRate(s, table(p, "table")));
                    Object at = p.get("index");
                    current.insertEntry(
                            s,
                            table(p, "table"),
                            at instanceof Number a ? a.intValue() : Integer.MAX_VALUE,
                            e);
                }
                case "remove" ->
                        current.removeEntry(section(p, "section"), table(p, "table"), index(p));
                case "move" -> {
                    Section from = section(p, "section"), to = section(p, "toSection");
                    Object at = p.get("toIndex");
                    current.moveEntry(
                            from,
                            table(p, "table"),
                            index(p),
                            to,
                            table(p, "toTable"),
                            at instanceof Number a ? a.intValue() : Integer.MAX_VALUE);
                }
                case "addTable" -> addTable(Json.str(p, "name"), Json.str(p, "rate"));
                case "addRaid" -> addRaid(Json.str(p, "raid"));
                case "tableSet" ->
                        setTable(intOf(p, "table"), Json.str(p, "field"), Json.str(p, "value"));
                case "rolls" -> current.setRolls(rollsValue(Json.str(p, "value")));
                default -> throw new Engine.Refused("Unknown edit: " + op);
            }
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException e) {
            current.restore(before);
            throw new Engine.Refused(
                    e.getMessage() == null ? "That edit does not fit this file" : e.getMessage());
        }
        if (!current.fileText().equals(before)) {
            undo.push(before);
            while (undo.size() > MAX_UNDO) undo.removeLast();
            redo.clear();
        }
        version++;
        return document();
    }

    /** A named table at the end of the main table, with no drops yet. */
    private void addTable(String name, String rate) {
        if (!current.sections().contains(Section.MAIN))
            throw new IllegalArgumentException("Only a main table holds tables of its own");
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("name", tableName(name));
        t.put("rate", chance(rate));
        t.put("drops", new ArrayList<>());
        current.insertEntry(Section.MAIN, Integer.MAX_VALUE, t);
    }

    /**
     * A raid's uniques as a table of the open mystery box's, at what its other tables leave of 100%
     * (all of it when they leave nothing: the tables are then scaled down together).
     */
    private void addRaid(String link) {
        if (!current.sections().contains(Section.MAIN))
            throw new IllegalArgumentException("Only a main table holds a raid's uniques");
        if (link == null || !link.startsWith(ServerDropFile.RAIDS) || raidUniques(link).isEmpty())
            throw new IllegalArgumentException("That raid has no uniques");
        double left = 1 - tableShare(current.entries(Section.MAIN));
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("table", link);
        t.put("rate", left > SHARE_SLACK ? percent(left) : "100%");
        current.insertEntry(Section.MAIN, Integer.MAX_VALUE, t);
    }

    /**
     * The rate a drop starts at when it is added to [s]: in a raid's list one is picked from, the
     * last one's, as likely as it; a box's own start; else the wiki's 1/128.
     */
    private String firstRate(Section s, int table) {
        if (s == Section.BOXES) return BOX_RATE;
        if (s != Section.UNIQUES && s != Section.COMMON) return DEFAULT_RATE;
        List<Map<String, Object>> list = current.entries(s, table);
        Object last = list.isEmpty() ? null : list.get(list.size() - 1).get("rate");
        return last == null ? DEFAULT_RATE : String.valueOf(last);
    }

    private void setTable(int table, String field, String value) {
        if (ServerDropFile.isRaid(current.entries(Section.MAIN).get(table))) {
            // A raid's uniques are an entry of one line: only its chance is this file's to set.
            if (!"rate".equals(field))
                throw new IllegalArgumentException("A raid's uniques go by the raid's name");
            set(Section.MAIN, -1, table, "rate", chance(value));
            return;
        }
        switch (field == null ? "" : field) {
            case "name" -> current.setTableField(Section.MAIN, table, "name", tableName(value));
            case "rate" -> current.setTableField(Section.MAIN, table, "rate", chance(value));
            default -> throw new IllegalArgumentException("Not a field of a table: " + field);
        }
    }

    private static String tableName(String v) {
        String s = v == null ? "" : v.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("A table needs a name");
        return s;
    }

    /** A table's chance as typed, once the server would read it: "8%" or "1/12". */
    private static String chance(String v) {
        String s = v == null ? "" : v.trim();
        try {
            ServerDropRates.rate(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "A table's chance is a percentage, such as 8%, or written as the wiki writes"
                            + " it, 1/12");
        }
        return s;
    }

    private static int table(Map<String, Object> p, String key) {
        return p.get(key) instanceof Number n ? n.intValue() : -1;
    }

    private void set(Section s, int table, int i, String field, String value) {
        Map<String, Object> e = current.entries(s, table).get(i);
        String v = value == null ? "" : value.trim();
        Map<String, Object> next =
                switch (field == null ? "" : field) {
                    case "points" -> {
                        if (v.isEmpty()) yield ServerDropFile.with(e, "points", null);
                        if (!v.matches("[\\d,]+") || Integer.parseInt(v.replace(",", "")) < 1)
                            throw new IllegalArgumentException(
                                    "The points for one of it is a number, 1 or more");
                        // By points or a set amount, not both: the server goes by the points.
                        yield ServerDropFile.with(
                                ServerDropFile.with(e, "amount", null),
                                "points",
                                Integer.parseInt(v.replace(",", "")));
                    }
                    case "rate", "hard_rate" -> {
                        if (s == Section.ALWAYS)
                            throw new IllegalArgumentException(
                                    "An always drop has no rate: it drops every kill");
                        String other = field.equals("rate") ? "hard_rate" : "rate";
                        // In a raid with a harder mode, an entry may have a rate for one only.
                        boolean hasHard = current.top().get("hard") != null;
                        if (v.isEmpty() && hasHard && e.get(other) != null)
                            yield ServerDropFile.with(e, field, null);
                        try {
                            ServerDropRates.rate(v);
                        } catch (NumberFormatException ex) {
                            throw new IllegalArgumentException(
                                    "A rate is written as the wiki writes it, a/b: 5/128, 1/2,500,"
                                            + " or as a percentage: 8%");
                        }
                        yield ServerDropFile.with(e, field, v);
                    }
                    case "amount" -> {
                        if (v.isEmpty() || v.equals("1"))
                            yield ServerDropFile.with(e, "amount", null);
                        if (v.matches("\\d+"))
                            yield ServerDropFile.with(e, "amount", Integer.parseInt(v));
                        if (v.matches("\\d+\\s*-\\s*\\d+")) {
                            String[] p = v.split("-");
                            int lo = Integer.parseInt(p[0].trim()),
                                    hi = Integer.parseInt(p[1].trim());
                            if (hi < lo)
                                throw new IllegalArgumentException(
                                        "The amount runs from the smaller number: "
                                                + hi
                                                + "-"
                                                + lo);
                            yield ServerDropFile.with(
                                    e, "amount", lo == hi ? (Object) lo : lo + "-" + hi);
                        }
                        throw new IllegalArgumentException(
                                "An amount is a number, or a range such as 2-4");
                    }
                    case "noted" -> {
                        Integer id = itemOf(e);
                        if (v.equals("true") && (id == null || !hasNote(id))) {
                            throw new IllegalArgumentException(
                                    (id != null && stackable(id) ? "A stackable item" : "This item")
                                            + " has no noted form, and the server skips a noted"
                                            + " drop of it");
                        }
                        yield ServerDropFile.with(
                                e, "noted", v.equals("true") ? Boolean.TRUE : null);
                    }
                    case "note" -> ServerDropFile.with(e, "note", v.isEmpty() ? null : v);
                    case "on_kill" -> {
                        if (v.isEmpty()) yield ServerDropFile.with(e, "on_kill", null);
                        if (!v.matches("\\d+") || Integer.parseInt(v) < 1)
                            throw new IllegalArgumentException(
                                    "On kill is a kill count, 1 or more");
                        yield ServerDropFile.with(e, "on_kill", Integer.parseInt(v));
                    }
                    default ->
                            throw new IllegalArgumentException(
                                    "Not a field this editor sets: " + field);
                };
        current.setEntry(s, table, i, next);
    }

    /**
     * [e] naming item [id]: by its symbol name where it has one (as the converter writes), else by
     * id.
     */
    private Map<String, Object> itemFields(Map<String, Object> e, int id) {
        String symbol = objNames.get(id);
        Map<String, Object> out = e;
        for (String k : List.of("clue", "table", "nothing", "talisman", "rolls"))
            out = ServerDropFile.with(out, k, null);
        if (symbol != null) {
            out = ServerDropFile.with(out, "obj", symbol);
            out = ServerDropFile.with(out, "id", null);
        } else {
            out = ServerDropFile.with(out, "obj", null);
            out = ServerDropFile.with(out, "id", id);
        }
        if (Boolean.TRUE.equals(out.get("noted")) && !hasNote(id))
            out = ServerDropFile.with(out, "noted", null);
        return out;
    }

    private static Object rollsValue(String v) {
        String s = v == null ? "" : v.trim();
        if (s.matches("\\d+") && Integer.parseInt(s) >= 1) return Integer.parseInt(s);
        if (s.matches("\\d+\\s*-\\s*\\d+")) return s.replace(" ", "");
        throw new IllegalArgumentException(
                "Rolls is a number, 1 or more (a casket takes a range, 2-4)");
    }

    private static Section section(Map<String, Object> p, String key) {
        try {
            return Section.valueOf(Json.str(p, key));
        } catch (RuntimeException e) {
            throw new Engine.Refused("No such section");
        }
    }

    private static int index(Map<String, Object> p) {
        return intOf(p, "index");
    }

    private static int intOf(Map<String, Object> p, String key) {
        if (!(p.get(key) instanceof Number n)) throw new Engine.Refused("Missing " + key);
        return n.intValue();
    }

    synchronized Map<String, Object> undo() throws IOException {
        if (current == null || undo.isEmpty()) return document();
        redo.push(current.fileText());
        current.restore(undo.pop());
        version++;
        return document();
    }

    synchronized Map<String, Object> redo() throws IOException {
        if (current == null || redo.isEmpty()) return document();
        undo.push(current.fileText());
        current.restore(redo.pop());
        version++;
        return document();
    }

    synchronized Map<String, Object> revert() throws IOException {
        if (current == null) return null;
        return open(current.name);
    }

    // --- saving --------------------------------------------------------------------------

    /** Writes the file, unless it changed on disk since it was opened and [force] is not given. */
    synchronized Map<String, Object> save(boolean force) throws IOException {
        if (current == null) throw new Engine.Refused("No table is open");
        Path f = fileFor(current.name);
        String onDisk = Files.isRegularFile(f) ? Files.readString(f, StandardCharsets.UTF_8) : "";
        if (!force && !onDisk.equals(savedText)) return Map.of("conflict", f.toString());
        Files.writeString(f, current.fileText(), StandardCharsets.UTF_8);
        savedText = current.fileText();
        version++;
        return Map.of(
                "said",
                "Saved data/drops/"
                        + current.name
                        + ".json  ·  the server reads it at its next start",
                "document",
                document());
    }

    synchronized Map<String, Object> source() {
        if (current == null) throw new Engine.Refused("No table is open");
        return Map.of(
                "file",
                fileFor(current.name).toString(),
                "text",
                current.fileText(),
                "dirty",
                dirty());
    }

    // --- the header's picture -------------------------------------------------------------

    private static final int PORTRAIT = 112;

    /** The open table's file name, without its group: "mystery_box" for caskets/mystery_box. */
    private String tableName() {
        return current.name.substring(current.name.indexOf('/') + 1);
    }

    /**
     * The item that opens the open casket table: the first item a mystery box table names in its
     * "items" list (as the server reads it), an impling table's jar, or the item a table is named
     * after by its symbol. Null for a clue tier's, which keeps its "reward casket" title.
     */
    private Integer openedFrom() {
        if (current == null || !current.kind().equals("casket")) return null;
        if (current.top().get("items") instanceof List<?> boxes) {
            for (Object box : boxes) {
                Integer id = objs.get(String.valueOf(box));
                if (id != null) return id;
            }
        }
        String name = tableName();
        if (CASKETS.containsKey(name.toLowerCase())) return null;
        return objs.get(IMPLING_JARS.getOrDefault(name.toLowerCase(), name));
    }

    /**
     * The open table's picture, as the TOML cache's editor draws one: the first of its npcs that
     * has a model, or a casket's own icon. A shared table has none.
     */
    synchronized Map<String, Object> portrait() throws IOException {
        if (current == null || items == null) return Map.of();
        java.awt.image.BufferedImage art = null;
        Map<String, Object> subject = null;
        Map<String, Object> top = current.top();
        if (current.kind().equals("raid")) {
            // Its rarest unique, the last of them where some are equally rare.
            Map<String, Object> rarest = null;
            for (Map<String, Object> e : current.entries(Section.UNIQUES))
                if (skipped(e) == null
                        && (rarest == null || rateOf(e, "rate") <= rateOf(rarest, "rate")))
                    rarest = e;
            Integer item = rarest == null ? null : itemOf(rarest);
            art = com.ucm.drops.DropArt.box(item, items, icons, PORTRAIT);
            if (art != null) subject = Drops.subject(Browser.Kind.ITEMS, List.of(item));
        } else if (current.kind().equals("casket")) {
            Integer opened = openedFrom();
            String tier = tableName().toLowerCase();
            Integer item = opened != null ? opened : objs.get(CASKETS.getOrDefault(tier, ""));
            // A box the server has not packed yet has no picture.
            if (item != null && !inCache(item)) item = null;
            art = com.ucm.drops.DropArt.box(item, items, icons, PORTRAIT);
            if (art != null) subject = Drops.subject(Browser.Kind.ITEMS, List.of(item));
        } else if (top.get("npcs") instanceof List<?> l) {
            List<Integer> ids = new ArrayList<>();
            for (Object n : l) {
                Integer id = npcs.get(String.valueOf(n));
                if (id != null) ids.add(id);
            }
            art = com.ucm.drops.DropArt.npc(ids, npcDefs, items, textures, PORTRAIT);
            subject = Drops.subject(Browser.Kind.NPCS, ids);
        }
        if (art == null) return Map.of();
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(art, "png", bytes);
        return Map.of(
                "image",
                "data:image/png;base64,"
                        + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()),
                "name",
                current.name,
                "subject",
                subject);
    }

    // --- the drop rate the in-game column shows --------------------------------------------

    private static double boost() {
        return com.ucm.Prefs.editor(EDITOR_ID).getDouble("serverDropRate", 1);
    }

    /**
     * The drop rate the open table is rolled at: a mystery box's is always 1, as the server never
     * boosts a box (Kronos-Ascenda's MysteryBoxes.BOX_RATE, docs/mystery-boxes.md); any other
     * table's is the one set above its columns.
     */
    private double tableBoost() {
        return isBox() ? 1 : boost();
    }

    /**
     * Whether the open table is a mystery box's: a casket table naming its boxes in an "items"
     * list, which is how the server finds them (DropTables.boxTables).
     */
    private boolean isBox() {
        return current != null
                && current.kind().equals("casket")
                && current.top().get("items") instanceof List<?>;
    }

    synchronized Map<String, Object> setBoost(Map<String, Object> p) throws IOException {
        if (p.get("rate") instanceof Number r) {
            com.ucm.Prefs.editor(EDITOR_ID)
                    .putDouble("serverDropRate", Math.max(1, Math.min(100, r.doubleValue())));
        }
        return current == null ? Map.of() : document();
    }
}
