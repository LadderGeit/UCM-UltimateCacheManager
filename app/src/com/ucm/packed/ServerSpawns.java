package com.ucm.packed;

import com.ucm.cache.CacheBytes;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.Js5Cache;
import com.ucm.cache.MapFormat;
import com.ucm.drops.ServerDropFile;
import com.ucm.toml.NpcSpawns;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Where a packed cache's server places its npcs, for the World Editor to show and change.
 *
 * <p>The server owns these (its {@code NpcSpawns.kt}, read 2026-11-28 and again 2026-11-30), from
 * three places, in this order:
 *
 * <ul>
 *   <li>its game cache ({@code .data/cache/game}, beside the client cache), whose map index holds a
 *       group {@code n<x>_<z>} per map square: a count, then one int per npc (id, tile, level,
 *       facing);
 *   <li>less what {@code data/npcs/removed.json} takes out: npcs by in-game name ({@code names}) or
 *       by symbol name ({@code npcs}, for one with no name of its own) inside a box of tiles on a
 *       level;
 *   <li>plus {@code data/npcs/spawns.json}: npcs by symbol name, a tile, a facing word, and whether
 *       they wander.
 * </ul>
 *
 * <p>They are handed to the World Editor as the spawn files it already reads, in memory, each npc
 * carrying a {@code uid} saying where it came from, what it is and where it stood
 * ("c3080@3100,3500,0" from the game cache, "s..." from spawns.json; see {@link #uids}). Saving
 * works out what changed and writes it where the server reads it ({@link #save}): a spawns.json npc
 * is changed or taken out on its own line; a game cache npc, which the cache cannot lose, gets a
 * one-tile rule in removed.json, and a spawns.json line where it now stands when it was moved or
 * turned; a new npc is a spawns.json line. Both files keep the rest of their text as it was.
 */
public final class ServerSpawns {

    private static final int MAPS = CacheIndex.MAPS;

    /**
     * The client's facing order (the server's DIRECTIONS), as the compass letters the spawn files
     * use.
     */
    private static final String[] FACING = {"NW", "N", "NE", "W", "E", "SW", "S", "SE"};

    /** An npc with no facing of its own faces south. */
    private static final String DEFAULT_FACING = "S";

    /** Map squares along each axis of the world. */
    private static final int MAP_SQUARES = MapFormat.REGIONS_PER_AXIS;

    /** A removal's area: x and y of one corner, then of the other. */
    private static final int BOX_NUMBERS = 4;

    /**
     * A spawn in a map square's npc file, packed into an int: the npc id at the bottom, then the
     * tile's z and x within the square, the plane, and the facing at the top.
     */
    private static final class Spawn {
        static final int ID_BITS = 14, COORD_BITS = 6, PLANE_BITS = 2, FACING_BITS = 4;
        static final int Z_SHIFT = ID_BITS,
                X_SHIFT = Z_SHIFT + COORD_BITS,
                PLANE_SHIFT = X_SHIFT + COORD_BITS,
                FACING_SHIFT = PLANE_SHIFT + PLANE_BITS;

        static int field(int packed, int shift, int bits) {
            return packed >>> shift & (1 << bits) - 1;
        }

        private Spawn() {}
    }

    private static final Map<String, String> WORDS =
            Map.of(
                    "north-west",
                    "NW",
                    "north",
                    "N",
                    "north-east",
                    "NE",
                    "west",
                    "W",
                    "east",
                    "E",
                    "south-west",
                    "SW",
                    "south",
                    "S",
                    "south-east",
                    "SE");
    private static final Map<String, String> LETTERS = new HashMap<>();

    static {
        for (Map.Entry<String, String> e : WORDS.entrySet()) LETTERS.put(e.getValue(), e.getKey());
    }

    /** Why the World Editor does not write these the way it writes a TOML cache's spawn files. */
    private static final String ELSEWHERE =
            "The server's npcs are saved into its data/npcs files by the World Editor's Save";

    /** One npc as placed; [index] is its entry's place in spawns.json, -1 for the game cache's. */
    record Placed(int id, int x, int y, int level, String facing, boolean wander, int index) {}

    private final Path npcsDir;
    private final Path gameFile;
    private final IntFunction<String> nameOf;
    private final Map<Integer, String> symbolOf = new HashMap<>();
    private final List<Placed> fromCache;
    private final List<Placed> added;
    private final List<String> cacheUids;
    private final List<String> addedUids;
    private final NpcSpawns spawns;
    private final Path symbolFile;
    private final Path customNpcs;

    private ServerSpawns(
            Path npcsDir,
            Path gameFile,
            Path symbolFile,
            Path customNpcs,
            IntFunction<String> nameOf,
            Map<String, Integer> symbols,
            List<Placed> fromCache,
            List<Placed> added) {
        this.npcsDir = npcsDir;
        this.gameFile = gameFile;
        this.symbolFile = symbolFile;
        this.customNpcs = customNpcs;
        this.nameOf = nameOf;
        for (Map.Entry<String, Integer> e : symbols.entrySet())
            symbolOf.putIfAbsent(e.getValue(), e.getKey());
        this.fromCache = fromCache;
        this.added = added;
        cacheUids = uids(fromCache, "c");
        addedUids = uids(added, "s");
        Map<Path, String> texts = new LinkedHashMap<>();
        texts.put(gameFile, text(fromCache, cacheUids));
        texts.put(addedFile(), text(added, addedUids));
        this.spawns = NpcSpawns.inMemory(texts, ELSEWHERE);
    }

    /**
     * Each npc's uid: where it came from, what it is and where it stands, and a count for the same
     * npc on the same tile. Not its place in the list, which a save shifts: undo past a save
     * restores the texts from before it, and their uids must still name the same npcs in the files
     * read again. One a save moved no longer matches and comes back as a new npc where it was,
     * which is still where undo put it.
     */
    private static List<String> uids(List<Placed> placed, String prefix) {
        Map<String, Integer> seen = new HashMap<>();
        List<String> out = new ArrayList<>();
        for (Placed p : placed) {
            String key = prefix + p.id() + "@" + p.x() + "," + p.y() + "," + p.level();
            int n = seen.merge(key, 1, Integer::sum);
            out.add(n == 1 ? key : key + "#" + n);
        }
        return out;
    }

    /**
     * The npcs a server places, from the server folder that holds [packedSource] ({@code
     * <server>/.data/cache/client}); [nameOf] gives an npc id's in-game name, for the removals.
     * Null when [packedSource] is not inside a server.
     */
    public static ServerSpawns read(Path packedSource, IntFunction<String> nameOf) {
        return read(ServerLayout.defaults(packedSource), nameOf);
    }

    /**
     * The npcs a server laid out as [layout] places: its game cache's, its NPC spawns folder's
     * spawns.json and removed.json, named by its symbols and its custom npcs. Null when there is no
     * spawns folder to save into.
     */
    public static ServerSpawns read(ServerLayout layout, IntFunction<String> nameOf) {
        Path npcs = layout.npcData(), game = layout.path("game"), symbols = layout.symbols();
        if (npcs == null || game == null || symbols == null) return null;
        return read(game, npcs, symbols.resolve("npc.sym"), layout.customNpcs(), nameOf);
    }

    /**
     * The npcs from a game cache folder [game] (none when it is not a cache), the removed.json and
     * spawns.json in [npcs], and the symbol names in [symbolFile] and in the server's customs/npcs,
     * found from it.
     */
    public static ServerSpawns read(
            Path game, Path npcs, Path symbolFile, IntFunction<String> nameOf) {
        Path server = symbolFile.toAbsolutePath().normalize().getParent();
        for (int up = 0; up < 2 && server != null; up++) server = server.getParent();
        return read(
                game,
                npcs,
                symbolFile,
                server == null ? null : server.resolve("customs").resolve("npcs"),
                nameOf);
    }

    /** As above, with the custom npcs in [customNpcs] (null for none). */
    public static ServerSpawns read(
            Path game, Path npcs, Path symbolFile, Path customNpcs, IntFunction<String> nameOf) {
        List<Placed> cache = new ArrayList<>();
        if (Js5Cache.isCache(game)) {
            try {
                cache = gameCache(game);
            } catch (IOException | RuntimeException e) {
                cache = new ArrayList<>();
            }
        }
        Map<String, Integer> symbols = symbols(symbolFile, customNpcs);
        List<Removal> removals = removals(npcs.resolve("removed.json"), symbols);
        List<Placed> kept = new ArrayList<>();
        for (Placed p : cache) {
            String name = nameOf.apply(p.id());
            boolean gone = false;
            for (Removal r : removals) gone |= r.matches(name, p);
            if (!gone) kept.add(p);
        }
        return new ServerSpawns(
                npcs,
                game.resolve("npc spawns"),
                symbolFile,
                customNpcs,
                nameOf,
                symbols,
                kept,
                added(npcs.resolve("spawns.json"), symbols));
    }

    /** The npcs, as the World Editor reads and edits them. */
    public NpcSpawns spawns() {
        return spawns;
    }

    /** Where a new npc goes: spawns.json, as the World Editor names files. */
    public Path addedFile() {
        return npcsDir.resolve("spawns.json");
    }

    // --- saving ---------------------------------------------------------------------------

    /**
     * Writes what [now] changed into data/npcs/spawns.json and removed.json. Returns how many files
     * were written. Throws IllegalStateException, saying which npc, for one the server's files
     * cannot name.
     */
    public int save(NpcSpawns now) throws IOException {
        Map<String, NpcSpawns.Spawn> byUid = new LinkedHashMap<>();
        List<NpcSpawns.Spawn> fresh = new ArrayList<>();
        for (NpcSpawns.Spawn sp : now.all()) {
            String uid = now.field(sp, "uid");
            // A duplicate carries its original's uid: the first keeps it, the copy is new.
            if (uid == null || byUid.containsKey(uid)) fresh.add(sp);
            else byUid.put(uid, sp);
        }
        List<Map<String, Object>> rules = new ArrayList<>();
        List<Map<String, Object>> additions = new ArrayList<>();
        Map<Integer, NpcSpawns.Spawn> changed = new LinkedHashMap<>();
        List<Integer> deleted = new ArrayList<>();
        for (int i = 0; i < fromCache.size(); i++) {
            Placed p = fromCache.get(i);
            NpcSpawns.Spawn sp = byUid.remove(cacheUids.get(i));
            if (sp == null) {
                rules.add(rule(p, "Removed in UCM"));
            } else if (differs(p, sp, now)) {
                rules.add(rule(p, "Moved in UCM to " + sp.x + ", " + sp.y));
                additions.add(addition(sp, now, "Moved in UCM from the game cache"));
            }
        }
        for (int i = 0; i < added.size(); i++) {
            Placed p = added.get(i);
            NpcSpawns.Spawn sp = byUid.remove(addedUids.get(i));
            if (sp == null) deleted.add(p.index());
            else if (differs(p, sp, now)) changed.put(p.index(), sp);
        }
        for (NpcSpawns.Spawn sp : fresh) additions.add(addition(sp, now, "Added in UCM"));
        // A uid the files no longer hold came from texts read before a save, which undo put back:
        // the npc is
        // placed anew where it stands. One from the game cache wanders as it did there.
        for (Map.Entry<String, NpcSpawns.Spawn> left : byUid.entrySet()) {
            additions.add(addition(left.getValue(), now, "Put back in UCM"));
        }
        int files = 0;
        if (!changed.isEmpty() || !deleted.isEmpty() || !additions.isEmpty()) {
            writeAdded(changed, deleted, additions, now);
            files++;
        }
        if (!rules.isEmpty()) {
            appendRules(rules);
            files++;
        }
        return files;
    }

    /** Re-reads everything, after a save. */
    public ServerSpawns again() {
        return read(gameFile.getParent(), npcsDir, symbolFile, customNpcs, nameOf);
    }

    private static boolean differs(Placed p, NpcSpawns.Spawn sp, NpcSpawns now) {
        String facing = facingOf(now.field(sp, "direction"));
        String walk = now.field(sp, "walkRange");
        boolean wander = walk != null && !walk.isBlank() && !walk.trim().equals("0");
        return sp.x != p.x()
                || sp.y != p.y()
                || sp.z != p.level()
                || !facing.equals(p.facing())
                || wander != p.wander();
    }

    private static String facingOf(String letters) {
        String f = letters == null ? "S" : letters.trim().toUpperCase(Locale.ROOT);
        return LETTERS.containsKey(f) ? f : "S";
    }

    /**
     * A one-tile rule taking [p] out: by its in-game name, as the file's own rules mostly are, or
     * by its symbol name when it has none (a multi-npc), which the server reads as {@code npcs}.
     */
    private Map<String, Object> rule(Placed p, String why) {
        String name = nameOf.apply(p.id());
        boolean named = name != null && !name.isBlank() && !name.equals("null");
        String symbol = symbolOf.get(p.id());
        if (!named && symbol == null) {
            throw new IllegalStateException(
                    "npc "
                            + p.id()
                            + " at "
                            + p.x()
                            + ", "
                            + p.y()
                            + " has neither an in-game name nor a symbol name in"
                            + " .data/symbols/npc.sym, and removed.json takes npcs out by one of"
                            + " those. Put it back where it was, then save.");
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("comment", why + ": " + (named ? name : symbol) + " at " + p.x() + ", " + p.y());
        if (named) r.put("names", List.of(name));
        else r.put("npcs", List.of(symbol));
        r.put("area", List.of(p.x(), p.y(), p.x(), p.y()));
        r.put("level", p.level());
        return r;
    }

    /** A spawns.json line for [sp]: by symbol name, its tile, facing, and whether it wanders. */
    private Map<String, Object> addition(NpcSpawns.Spawn sp, NpcSpawns now, String comment) {
        String symbol = symbolOf.get(sp.id);
        if (symbol == null) {
            throw new IllegalStateException(
                    "npc "
                            + sp.id
                            + " at "
                            + sp.x
                            + ", "
                            + sp.y
                            + " has no symbol name in .data/symbols/npc.sym, which"
                            + " data/npcs/spawns.json names npcs by. Pick another npc, then save.");
        }
        String walk = now.field(sp, "walkRange");
        // A game cache npc's text carries a walk range for its wandering, so taking it away stops
        // it.
        boolean wander = walk != null && !walk.isBlank() && !walk.trim().equals("0");
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("npc", symbol);
        e.put("x", sp.x);
        e.put("z", sp.y);
        e.put("level", sp.z);
        e.put("facing", LETTERS.get(facingOf(now.field(sp, "direction"))));
        if (wander) e.put("wander", true);
        e.put("comment", comment);
        return e;
    }

    private void writeAdded(
            Map<Integer, NpcSpawns.Spawn> changed,
            List<Integer> deleted,
            List<Map<String, Object>> additions,
            NpcSpawns now)
            throws IOException {
        Path file = addedFile();
        String raw =
                Files.isRegularFile(file)
                        ? Files.readString(file, StandardCharsets.UTF_8)
                        : "[\n]\n";
        boolean crlf = raw.contains("\r\n");
        String text = raw.replace("\r\n", "\n");
        // Changed lines first, each a field at a time (positions are read again after every
        // splice).
        for (Map.Entry<Integer, NpcSpawns.Spawn> c : changed.entrySet()) {
            NpcSpawns.Spawn sp = c.getValue();
            String walk = now.field(sp, "walkRange");
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("x", sp.x);
            set.put("z", sp.y);
            set.put("level", sp.z);
            set.put("facing", LETTERS.get(facingOf(now.field(sp, "direction"))));
            set.put("wander", walk != null && !walk.isBlank() && !walk.trim().equals("0"));
            for (Map.Entry<String, Object> f : set.entrySet()) {
                JsonText.Node entry = JsonText.parse(text).array().get(c.getKey());
                JsonText.Node was = entry.object().get(f.getKey());
                Object old = was == null ? null : JsonText.plain(was);
                // Only what changed is written, so moving an npc leaves its other fields as they
                // were typed.
                // A missing "wander" means false, so false is not added where it was never written.
                if (old == null
                        ? Boolean.FALSE.equals(f.getValue())
                        : JsonText.write(old).equals(JsonText.write(f.getValue()))) continue;
                text = JsonText.set(text, entry, f.getKey(), JsonText.write(f.getValue()));
            }
        }
        // Then the deletions, from the end, so earlier indexes stay where they were.
        deleted.sort(java.util.Comparator.reverseOrder());
        for (int index : deleted) text = removeElement(text, index);
        for (Map<String, Object> a : additions)
            text = appendElement(text, ServerDropFile.inline(a));
        Files.createDirectories(file.getParent());
        Files.writeString(file, crlf ? text.replace("\n", "\r\n") : text, StandardCharsets.UTF_8);
    }

    private void appendRules(List<Map<String, Object>> rules) throws IOException {
        Path file = npcsDir.resolve("removed.json");
        String raw =
                Files.isRegularFile(file)
                        ? Files.readString(file, StandardCharsets.UTF_8)
                        : "[\n]\n";
        boolean crlf = raw.contains("\r\n");
        String text = raw.replace("\r\n", "\n");
        for (Map<String, Object> r : rules) text = appendElement(text, ServerDropFile.inline(r));
        Files.createDirectories(file.getParent());
        Files.writeString(file, crlf ? text.replace("\n", "\r\n") : text, StandardCharsets.UTF_8);
    }

    /** [text]'s top-level array with [entry] after its last element, at that element's indent. */
    private static String appendElement(String text, String entry) {
        JsonText.Node array = JsonText.parse(text);
        List<JsonText.Node> items = array.array();
        if (items.isEmpty())
            return text.substring(0, array.start)
                    + "[\n  "
                    + entry
                    + "\n]"
                    + text.substring(array.end);
        JsonText.Node last = items.get(items.size() - 1);
        return text.substring(0, last.end)
                + ",\n"
                + indentOf(text, last.start)
                + entry
                + text.substring(last.end);
    }

    /** [text]'s top-level array without element [index], and the separator before or after it. */
    private static String removeElement(String text, int index) {
        JsonText.Node array = JsonText.parse(text);
        List<JsonText.Node> items = array.array();
        JsonText.Node e = items.get(index);
        if (items.size() == 1)
            return text.substring(0, array.start) + "[]" + text.substring(array.end);
        if (index < items.size() - 1)
            return text.substring(0, e.start) + text.substring(items.get(index + 1).start);
        return text.substring(0, items.get(index - 1).end) + text.substring(e.end);
    }

    private static String indentOf(String text, int pos) {
        int line = text.lastIndexOf('\n', pos - 1) + 1;
        int i = line;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return text.substring(line, i);
    }

    // --- reading ---------------------------------------------------------------------------

    /**
     * Every map square's spawns in the game cache: groups named n<x>_<z>, found by their name hash.
     */
    static List<Placed> gameCache(Path dir) throws IOException {
        List<Placed> out = new ArrayList<>();
        try (Js5Cache cache = Js5Cache.open(dir)) {
            Map<Integer, Integer> byName = new HashMap<>();
            for (Js5Cache.Group g : cache.table(MAPS).groups.values()) byName.put(g.nameHash, g.id);
            for (int mx = 0; mx < MAP_SQUARES; mx++) {
                for (int mz = 0; mz < MAP_SQUARES; mz++) {
                    // The cache's name hash is Java's String.hashCode of the lower-case name.
                    Integer group = byName.get(("n" + mx + "_" + mz).hashCode());
                    if (group == null) continue;
                    Map<Integer, byte[]> files = cache.files(MAPS, group);
                    if (files == null || files.isEmpty()) continue;
                    ByteBuffer b = ByteBuffer.wrap(files.values().iterator().next());
                    if (b.remaining() < Short.BYTES) continue;
                    int count = CacheBytes.u16(b);
                    for (int i = 0; i < count && b.remaining() >= Integer.BYTES; i++) {
                        int packed = b.getInt();
                        int id = Spawn.field(packed, 0, Spawn.ID_BITS);
                        int localZ = Spawn.field(packed, Spawn.Z_SHIFT, Spawn.COORD_BITS);
                        int localX = Spawn.field(packed, Spawn.X_SHIFT, Spawn.COORD_BITS);
                        int level = Spawn.field(packed, Spawn.PLANE_SHIFT, Spawn.PLANE_BITS);
                        int facing = Spawn.field(packed, Spawn.FACING_SHIFT, Spawn.FACING_BITS);
                        out.add(
                                new Placed(
                                        id,
                                        mx * MapFormat.REGION_TILES + localX,
                                        mz * MapFormat.REGION_TILES + localZ,
                                        level,
                                        facing == 0
                                                ? DEFAULT_FACING
                                                : FACING[Math.min(FACING.length, facing) - 1],
                                        true,
                                        -1));
                    }
                }
            }
        }
        return out;
    }

    /**
     * One removed.json rule, as the server's: npcs called any of [names] (in-game, any capitals) or
     * one of [ids], in the box.
     */
    private record Removal(
            java.util.Set<String> names,
            java.util.Set<Integer> ids,
            int x1,
            int z1,
            int x2,
            int z2,
            int level) {
        boolean matches(String name, Placed p) {
            return (ids.contains(p.id())
                            || name != null && names.contains(name.toLowerCase(Locale.ROOT)))
                    && p.level() == level
                    && p.x() >= x1
                    && p.x() <= x2
                    && p.y() >= z1
                    && p.y() <= z2;
        }
    }

    /**
     * The rules in removed.json. A rule names npcs by in-game name ({@code names}) or by symbol
     * name ({@code npcs}, for an npc with no name of its own, such as a multi-npc), or both. A
     * symbol npc.sym lacks matches nothing here; the server stops on one.
     */
    private static List<Removal> removals(Path file, Map<String, Integer> symbols) {
        List<Removal> out = new ArrayList<>();
        for (Object o : array(file)) {
            if (!(o instanceof Map<?, ?> m)
                    || !(m.get("area") instanceof List<?> box)
                    || box.size() != BOX_NUMBERS) continue;
            java.util.Set<String> lower = new java.util.HashSet<>();
            if (m.get("names") instanceof List<?> names)
                for (Object n : names) lower.add(String.valueOf(n).toLowerCase(Locale.ROOT));
            java.util.Set<Integer> ids = new java.util.HashSet<>();
            if (m.get("npcs") instanceof List<?> npcs) {
                for (Object n : npcs) {
                    Integer id = symbols.get(String.valueOf(n));
                    if (id != null) ids.add(id);
                }
            }
            int a = num(box.get(0)), b = num(box.get(1)), c = num(box.get(2)), d = num(box.get(3));
            out.add(
                    new Removal(
                            lower,
                            ids,
                            Math.min(a, c),
                            Math.min(b, d),
                            Math.max(a, c),
                            Math.max(b, d),
                            m.get("level") == null ? 0 : num(m.get("level"))));
        }
        return out;
    }

    /**
     * spawns.json's npcs, each knowing its entry's index; ones whose name npc.sym lacks are left
     * out, as the server would stop.
     */
    private static List<Placed> added(Path file, Map<String, Integer> symbols) {
        List<Placed> out = new ArrayList<>();
        List<?> entries = array(file);
        for (int i = 0; i < entries.size(); i++) {
            if (!(entries.get(i) instanceof Map<?, ?> m)) continue;
            Integer id = symbols.get(String.valueOf(m.get("npc")));
            if (id == null || m.get("x") == null || m.get("z") == null) continue;
            String facing =
                    WORDS.getOrDefault(
                            String.valueOf(m.get("facing") == null ? "south" : m.get("facing")),
                            "S");
            out.add(
                    new Placed(
                            id,
                            num(m.get("x")),
                            num(m.get("z")),
                            m.get("level") == null ? 0 : num(m.get("level")),
                            facing,
                            Boolean.TRUE.equals(m.get("wander")),
                            i));
        }
        return out;
    }

    private static List<?> array(Path file) {
        if (!Files.isRegularFile(file)) return List.of();
        try {
            Object v =
                    JsonText.plain(JsonText.parse(Files.readString(file, StandardCharsets.UTF_8)));
            return v instanceof List<?> l ? l : List.of();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static int num(Object v) {
        return v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v).trim());
    }

    private static Map<String, Integer> symbols(Path file, Path customNpcs) {
        Map<String, Integer> out = new HashMap<>();
        if (!Files.isRegularFile(file)) return out;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    out.put(
                            line.substring(tab + 1).trim(),
                            Integer.parseInt(line.substring(0, tab).trim()));
                } catch (NumberFormatException ignored) {
                    // not a symbol line
                }
            }
        } catch (IOException ignored) {
            // no names: spawns.json's npcs are left out
        }
        // The server's new npcs (customs/npcs) are named by their symbols too (SymLookup), so
        // spawns.json can place them.
        if (customNpcs != null) {
            try {
                for (CustomNpcs.Entry e : CustomNpcs.load(customNpcs).values()) {
                    if (e.fields.get("symbol") instanceof String s) out.putIfAbsent(s, e.id);
                }
            } catch (IOException | RuntimeException ignored) {
                // A folder the server cannot read names nothing here; the server stops on it with
                // the file named.
            }
        }
        return out;
    }

    /**
     * The npcs as a spawn file the World Editor reads: id, tile (y is the server's z), level, name,
     * facing, a walk range for one that wanders by spawns.json, and the uid that says where it came
     * from.
     */
    private String text(List<Placed> placed, List<String> uids) {
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < placed.size(); i++) {
            Placed p = placed.get(i);
            String name = nameOf.apply(p.id());
            sb.append("  {\"uid\": ")
                    .append(JsonText.quote(uids.get(i)))
                    .append(", \"id\": ")
                    .append(p.id())
                    .append(", \"x\": ")
                    .append(p.x())
                    .append(", \"y\": ")
                    .append(p.y())
                    .append(", \"z\": ")
                    .append(p.level())
                    .append(", \"name\": ")
                    .append(JsonText.quote(name == null ? "" : name))
                    .append(", \"direction\": \"")
                    .append(p.facing())
                    .append('"');
            // A game cache npc wanders (Placed.wander is true for each), so it carries a walk range
            // like a
            // spawns.json one that wanders: the World Editor shows and edits whether it does from
            // this.
            if (p.wander()) sb.append(", \"walkRange\": 1");
            sb.append(i < placed.size() - 1 ? "},\n" : "}\n");
        }
        return sb.append("]\n").toString();
    }
}
