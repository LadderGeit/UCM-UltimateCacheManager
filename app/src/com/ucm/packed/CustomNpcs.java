package com.ucm.packed;

import static com.ucm.cache.CacheBytes.readString;
import static com.ucm.cache.CacheBytes.skipString;
import static com.ucm.cache.CacheBytes.u16;
import static com.ucm.cache.CacheBytes.u8;

import com.ucm.GameUnits;
import com.ucm.cache.CacheBytes;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * A packed cache's server's new npcs, {@code customs/npcs}: each one a copy of a game npc under a
 * new id, with some of its fields changed. This is the port of that server's reader and patcher
 * (its CustomNpcs.kt): the same fields and checks, and the same patch of the copied definition, so
 * what the NPC Manager shows is what the server builds, and nothing it saves is a file the server
 * refuses.
 *
 * <p>A file holds one npc, or an array of them. Only the fields given change; the rest is the
 * copied npc's, in the client cache (what the game draws) and on the server (stats, params, and the
 * game cache's own opcodes).
 */
public final class CustomNpcs {

    /** Ids for new npcs, as the server takes them. */
    public static final int FIRST_ID = 60_000;

    public static final int LAST_ID = 65_534;

    /** Every field the server reads, in the order a new file lists them. */
    public static final List<String> FIELDS =
            List.of(
                    "id",
                    "copyFrom",
                    "symbol",
                    "comment",
                    "name",
                    "examine",
                    "options",
                    "models",
                    "chatheadModels",
                    "size",
                    "scale",
                    "combatLevel",
                    "recolours",
                    "retextures",
                    "stats",
                    "params",
                    "anims",
                    "aggressive",
                    "huntRange",
                    "wanderRange",
                    "combat",
                    "immunities",
                    "attributes");

    /**
     * The npc definition opcodes this class reads or writes by name (revision 241; the client's,
     * and the server's game cache's from 200). Every opcode's payload length is in [skip].
     */
    static final class Opcode {
        static final int END = 0;
        static final int MODELS_SHORT_IDS = 1;
        static final int NAME = 2;
        static final int EXAMINE = 3;
        static final int SIZE = 12;
        static final int STAND_ANIM = 13;
        static final int WALK_ANIM = 14;

        /** Walk, turn-around and the two side steps; its walk is the one the client uses. */
        static final int WALK_ANIMS = 17;

        /** The first of the option opcodes, one per slot. */
        static final int FIRST_OPTION = 30;

        static final int RECOLOURS = 40;
        static final int RETEXTURES = 41;
        static final int CHATHEAD_MODELS_SHORT_IDS = 60;
        static final int MODELS = 61;
        static final int CHATHEAD_MODELS = 62;
        static final int ATTACK = 74;
        static final int DEFENCE = 75;
        static final int STRENGTH = 76;
        static final int HITPOINTS = 77;
        static final int RANGED = 78;
        static final int MAGIC = 79;
        static final int COMBAT_LEVEL = 95;
        static final int WIDTH_SCALE = 97;
        static final int HEIGHT_SCALE = 98;
        static final int HEAD_ICONS = 102;
        static final int TRANSFORMS = 106;
        static final int TRANSFORMS_WITH_DEFAULT = 118;
        static final int WANDER_RANGE = 206;
        static final int HUNT_RANGE = 208;
        static final int HUNT_MODE = 209;

        /** The hunt mode as a short, where "none" is {@link CacheBytes#U16_MAX}. */
        static final int HUNT_MODE_SHORT = 216;

        static final int PARAMS = 249;

        private Opcode() {}
    }

    /** How many option slots an npc has. */
    public static final int OPTION_SLOTS = 5;

    /** Scale is in 128ths: this is life size. */
    public static final int LIFE_SIZE_SCALE = GameUnits.LIFE_SIZE;

    /** The level a definition that leaves a stat out gives it, except hitpoints. */
    private static final int DEFAULT_LEVEL = 1;

    private static final int DEFAULT_HITPOINTS = 10;

    /** The six levels, in the order the game lists them, and the opcode each is written under. */
    public static final Map<String, Integer> STAT_OPCODES =
            ordered(
                    "attack",
                    Opcode.ATTACK,
                    "strength",
                    Opcode.STRENGTH,
                    "defence",
                    Opcode.DEFENCE,
                    "hitpoints",
                    Opcode.HITPOINTS,
                    "ranged",
                    Opcode.RANGED,
                    "magic",
                    Opcode.MAGIC);

    /**
     * The animations the server keeps in params, by param id; stand and walk are the client's own
     * opcodes ({@link Opcode#STAND_ANIM}, {@link Opcode#WALK_ANIM}).
     */
    public static final Map<String, Integer> ANIM_PARAMS =
            ordered("attack", 65_500, "defend", 65_501, "death", 65_502);

    /**
     * The hunt mode an npc made aggressive gets when its game npc has none: rsmod's own for
     * monsters that hunt players.
     */
    static final int PLAYER_HUNT_MODE = 0;

    /**
     * Tiles an npc made aggressive sees players from when neither its file nor its game npc gives a
     * range.
     */
    public static final int DEFAULT_HUNT_RANGE = 4;

    /**
     * How far an npc wanders from its spawn when its definition does not say (the server's
     * default).
     */
    public static final int DEFAULT_WANDER_RANGE = 5;

    private CustomNpcs() {}

    public static final class Refused extends RuntimeException {
        public Refused(String message) {
            super(message);
        }
    }

    @SafeVarargs
    private static <V> Map<String, V> ordered(Object... pairs) {
        Map<String, V> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            @SuppressWarnings("unchecked")
            V v = (V) pairs[i + 1];
            out.put((String) pairs[i], v);
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    // --- where -------------------------------------------------------------------------------

    /** {@code <server>/customs/npcs} for the server that builds [packedSource], or null. */
    public static Path folderFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).customNpcs();
    }

    /**
     * {@code <server>/.data/cache/game}, the server's own cache beside the packed one: stats,
     * params, behaviour.
     */
    public static Path gameCacheFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).gameCache();
    }

    // --- names ---------------------------------------------------------------------------------

    /**
     * The names the server resolves: npcs (npc.sym and customs/npcs' symbols), params (param.sym)
     * and animations (seq.sym).
     */
    public static final class Symbols {
        public final Map<String, Integer> npcs = new HashMap<>();
        public final Map<Integer, String> npcNames = new HashMap<>();
        public final Map<String, Integer> params = new HashMap<>();
        public final Map<Integer, String> paramNames = new HashMap<>();
        public final Map<String, Integer> seqs = new HashMap<>();

        /** The game's own npc names, which a custom npc's symbol may not take. */
        public final Set<String> gameNpcs = new HashSet<>();

        public static Symbols read(Path symbolsDir, Path folder) throws IOException {
            Symbols s = new Symbols();
            if (symbolsDir != null) {
                readSym(symbolsDir.resolve("npc.sym"), s.npcs);
                readSym(symbolsDir.resolve("param.sym"), s.params);
                readSym(symbolsDir.resolve("seq.sym"), s.seqs);
            }
            s.gameNpcs.addAll(s.npcs.keySet());
            if (folder != null) {
                for (Entry e : load(folder).values()) {
                    if (e.fields.get("symbol") instanceof String name) s.npcs.put(name, e.id);
                }
            }
            for (Map.Entry<String, Integer> e : s.npcs.entrySet())
                s.npcNames.putIfAbsent(e.getValue(), e.getKey());
            for (Map.Entry<String, Integer> e : s.params.entrySet())
                s.paramNames.putIfAbsent(e.getValue(), e.getKey());
            return s;
        }

        private static void readSym(Path file, Map<String, Integer> into) throws IOException {
            if (!Files.isRegularFile(file)) return;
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
        }

        /** A param by its name or its number, or null. */
        public Integer param(String key) {
            try {
                return Integer.parseInt(key);
            } catch (NumberFormatException e) {
                return params.get(key);
            }
        }

        /** An animation as the file gives it, a sequence id or its name, or null when unknown. */
        public Integer seq(Object v) {
            if (v instanceof Number n) return n.intValue();
            return v instanceof String name ? seqs.get(name) : null;
        }
    }

    // --- reading the folder --------------------------------------------------------------------

    /** One custom npc: the file it is in, and its fields as the file has them. */
    public static final class Entry {
        public final int id;
        public final Path file;
        public final Map<String, Object> fields;

        Entry(int id, Path file, Map<String, Object> fields) {
            this.id = id;
            this.file = file;
            this.fields = fields;
        }
    }

    public static List<Path> jsonFiles(Path folder) throws IOException {
        if (folder == null || !Files.isDirectory(folder)) return List.of();
        try (Stream<Path> s = Files.walk(folder)) {
            return s.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    /**
     * Every custom npc in [folder] by id. A file the server could not read, or an npc given twice,
     * is refused.
     */
    public static Map<Integer, Entry> load(Path folder) throws IOException {
        Map<Integer, Entry> out = new TreeMap<>();
        for (Path file : jsonFiles(folder)) {
            JsonText.Node root;
            try {
                root = JsonText.parse(Files.readString(file, StandardCharsets.UTF_8));
            } catch (JsonText.Malformed e) {
                throw new Refused(
                        "customs/npcs/"
                                + file.getFileName()
                                + " is not JSON the server can read: "
                                + e.getMessage());
            }
            List<JsonText.Node> objects = root.array() != null ? root.array() : List.of(root);
            for (JsonText.Node o : objects) {
                if (o.object() == null) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> fields = (Map<String, Object>) JsonText.plain(o);
                if (!(fields.get("id") instanceof Integer id)) {
                    throw new Refused(
                            "customs/npcs/" + file.getFileName() + ": an npc without an \"id\"");
                }
                if (out.put(id, new Entry(id, file, fields)) != null) {
                    throw new Refused("Npc " + id + " is in customs/npcs twice. Remove one first.");
                }
            }
        }
        return out;
    }

    /** The first id after every custom npc, as the next new one. */
    public static int nextFreeId(Path folder) throws IOException {
        int next = FIRST_ID;
        for (int id : load(folder).keySet()) next = Math.max(next, id + 1);
        if (next > LAST_ID)
            throw new Refused("customs/npcs is full: every id up to " + LAST_ID + " is taken");
        return next;
    }

    /** The game npc [fields] copies, by id. */
    public static int copyFromOf(Map<String, Object> fields, Symbols symbols) {
        Object c = fields.get("copyFrom");
        if (c instanceof Number n) return n.intValue();
        Integer id = c instanceof String s ? symbols.npcs.get(s) : null;
        if (id == null) throw new Refused("customs/npcs: unknown copyFrom npc '" + c + "'");
        return id;
    }

    // --- what the server refuses ---------------------------------------------------------------

    /**
     * What the server would refuse in [fields], in its words, or null when it reads them. [others]
     * are the other custom npcs, whose symbols this one may not reuse.
     */
    public static String problem(
            Map<String, Object> fields, Symbols symbols, Map<Integer, Entry> others) {
        try {
            check(fields, symbols, others);
            return null;
        } catch (Refused e) {
            return e.getMessage();
        }
    }

    private static void check(Map<String, Object> f, Symbols symbols, Map<Integer, Entry> others) {
        for (String key : f.keySet())
            if (!FIELDS.contains(key))
                throw new Refused("\"" + key + "\" is not a field customs/npcs has");
        int id = intOf(f.get("id"), "id");
        if (id < FIRST_ID || id > LAST_ID)
            throw new Refused(
                    "A custom npc's id is " + FIRST_ID + " to " + LAST_ID + ", not " + id);
        int copyFrom = copyFromOf(f, symbols);
        if (copyFrom >= FIRST_ID && copyFrom <= LAST_ID)
            throw new Refused("copyFrom must be a game npc, not custom npc " + copyFrom);
        if (f.get("symbol") instanceof String symbol) {
            if (!symbol.matches("[a-z0-9_]+"))
                throw new Refused(
                        "A symbol is lower-case letters, digits and _, not \"" + symbol + "\"");
            if (symbols.gameNpcs.contains(symbol))
                throw new Refused("The symbol \"" + symbol + "\" is already a game npc's name");
            for (Entry e : others.values()) {
                if (e.id != id && symbol.equals(e.fields.get("symbol"))) {
                    throw new Refused(
                            "The symbol \"" + symbol + "\" is already custom npc " + e.id + "'s");
                }
            }
        }
        if (f.get("options") != null
                && listOf(f.get("options"), "options").size() != OPTION_SLOTS) {
            throw new Refused("\"options\" takes five slots (null for none)");
        }
        if (f.containsKey("models")) {
            List<?> models = listOf(f.get("models"), "models");
            if (models.isEmpty() || models.size() > CacheBytes.U8_MAX)
                throw new Refused("\"models\" takes 1 to " + CacheBytes.U8_MAX + " model ids");
            for (Object m : models)
                if (intOf(m, "model") < 0) throw new Refused("A model id is never negative");
        }
        if (f.containsKey("chatheadModels")
                && listOf(f.get("chatheadModels"), "chatheadModels").size() > CacheBytes.U8_MAX) {
            throw new Refused("At most " + CacheBytes.U8_MAX + " chathead models");
        }
        if (f.containsKey("scale")) {
            List<?> scale = listOf(f.get("scale"), "scale");
            if (scale.size() != 2) throw new Refused("\"scale\" is [width, height] in 128ths");
            for (Object v : scale) range(intOf(v, "scale"), 1, CacheBytes.U16_MAX, "scale");
        }
        if (f.containsKey("size"))
            range(intOf(f.get("size"), "size"), 1, CacheBytes.U8_MAX, "size");
        if (f.containsKey("combatLevel"))
            range(
                    intOf(f.get("combatLevel"), "combatLevel"),
                    0,
                    CacheBytes.U16_MAX,
                    "combat level");
        for (String key : List.of("recolours", "retextures")) {
            if (!f.containsKey(key)) continue;
            List<?> pairs = listOf(f.get(key), key);
            if (pairs.size() > CacheBytes.U8_MAX)
                throw new Refused("At most " + CacheBytes.U8_MAX + " " + key);
            for (Object p : pairs)
                if (listOf(p, key).size() != 2)
                    throw new Refused("Each of " + key + " is [from, to]");
        }
        if (f.get("stats") instanceof Map<?, ?> stats) {
            for (Map.Entry<?, ?> e : stats.entrySet()) {
                if (!STAT_OPCODES.containsKey(String.valueOf(e.getKey())))
                    throw new Refused("Unknown stat \"" + e.getKey() + "\"");
                range(
                        intOf(e.getValue(), "stat"),
                        0,
                        CacheBytes.U16_MAX,
                        String.valueOf(e.getKey()));
            }
        }
        if (f.get("params") instanceof Map<?, ?> params) {
            for (Object key : params.keySet()) {
                if (symbols.param(String.valueOf(key)) == null)
                    throw new Refused("Unknown param \"" + key + "\"");
            }
        }
        if (f.get("anims") instanceof Map<?, ?> anims) {
            for (Map.Entry<?, ?> e : anims.entrySet()) {
                String anim = String.valueOf(e.getKey());
                if (!anim.equals("stand")
                        && !anim.equals("walk")
                        && !ANIM_PARAMS.containsKey(anim)) {
                    throw new Refused(
                            "Unknown animation \""
                                    + anim
                                    + "\": they are stand, walk, attack, defend, death");
                }
                Integer seq = symbols.seq(e.getValue());
                if (seq == null)
                    throw new Refused(
                            "Unknown " + anim + " animation \"" + e.getValue() + "\" (not in seq.sym)");
                range(seq, 0, CacheBytes.U16_MAX, anim + " animation");
            }
        }
        for (String key : List.of("huntRange", "wanderRange"))
            if (f.containsKey(key)) range(intOf(f.get(key), key), 0, CacheBytes.U8_MAX, key);
        if (f.get("combat") instanceof Map<?, ?> combat) {
            if (!(combat.get("speed") instanceof Number n) || n.intValue() <= 0)
                throw new Refused("\"combat\" needs a speed, in ticks");
            if (!(combat.get("attacks") instanceof List<?> l) || l.isEmpty())
                throw new Refused("\"combat\" needs at least one attack");
        }
    }

    private static int intOf(Object v, String what) {
        if (v instanceof Number n) return n.intValue();
        throw new Refused("\"" + what + "\" is a number, not " + v);
    }

    private static List<?> listOf(Object v, String what) {
        if (v instanceof List<?> l) return l;
        throw new Refused("\"" + what + "\" is a list");
    }

    private static void range(int v, int lo, int hi, String what) {
        if (v < lo || v > hi) throw new Refused(what + " " + v + " is outside " + lo + ".." + hi);
    }

    // --- the definition ------------------------------------------------------------------------

    /**
     * [raw], a game npc's definition, with [fields] written over it, as the server writes it: the
     * original order, each changed opcode where it was (repeats collapsed to one), the rest after.
     * [server] adds what only the server reads (examine, behaviour, the animation params): the
     * client stops reading a definition at an opcode it does not know.
     */
    public static byte[] patch(
            byte[] raw, Map<String, Object> fields, boolean server, Symbols symbols) {
        List<Object[]> order = chunks(raw);
        Map<Integer, byte[]> first = new HashMap<>();
        for (Object[] c : order) first.putIfAbsent((Integer) c[0], (byte[]) c[1]);

        Map<Integer, byte[]> replaced = new LinkedHashMap<>();
        if (fields.get("name") instanceof String name)
            replaced.put(Opcode.NAME, CacheBytes.string(name));
        if (fields.get("options") instanceof List<?> ops) {
            for (int i = 0; i < OPTION_SLOTS && i < ops.size(); i++) {
                Object op = ops.get(i);
                replaced.put(
                        Opcode.FIRST_OPTION + i,
                        op instanceof String s && !s.isEmpty() ? CacheBytes.string(s) : null);
            }
        }
        if (fields.get("models") instanceof List<?> models) {
            replaced.put(Opcode.MODELS, intList(models));
            replaced.put(Opcode.MODELS_SHORT_IDS, null);
        }
        if (fields.get("chatheadModels") instanceof List<?> heads) {
            replaced.put(Opcode.CHATHEAD_MODELS, heads.isEmpty() ? null : intList(heads));
            replaced.put(Opcode.CHATHEAD_MODELS_SHORT_IDS, null);
        }
        if (fields.get("size") instanceof Number n)
            replaced.put(Opcode.SIZE, new byte[] {(byte) n.intValue()});
        if (fields.get("scale") instanceof List<?> scale && scale.size() == 2) {
            replaced.put(
                    Opcode.WIDTH_SCALE, CacheBytes.u16Bytes(((Number) scale.get(0)).intValue()));
            replaced.put(
                    Opcode.HEIGHT_SCALE, CacheBytes.u16Bytes(((Number) scale.get(1)).intValue()));
        }
        if (fields.get("combatLevel") instanceof Number n)
            replaced.put(Opcode.COMBAT_LEVEL, CacheBytes.u16Bytes(n.intValue()));
        if (fields.get("recolours") instanceof List<?> l)
            replaced.put(Opcode.RECOLOURS, l.isEmpty() ? null : pairList(l));
        if (fields.get("retextures") instanceof List<?> l)
            replaced.put(Opcode.RETEXTURES, l.isEmpty() ? null : pairList(l));
        if (fields.get("stats") instanceof Map<?, ?> stats) {
            for (Map.Entry<?, ?> e : stats.entrySet()) {
                Integer code = STAT_OPCODES.get(String.valueOf(e.getKey()));
                if (code != null)
                    replaced.put(code, CacheBytes.u16Bytes(((Number) e.getValue()).intValue()));
            }
        }
        // A HashMap as in the server's CustomNpcs.kt: new params are written in its order.
        Map<Integer, Object> params = new HashMap<>();
        if (fields.get("params") instanceof Map<?, ?> given) {
            for (Map.Entry<?, ?> e : given.entrySet()) {
                Integer key = symbols.param(String.valueOf(e.getKey()));
                if (key != null)
                    params.put(
                            key,
                            e.getValue() instanceof Number n
                                    ? (Object) n.intValue()
                                    : String.valueOf(e.getValue()));
            }
        }
        if (fields.get("anims") instanceof Map<?, ?> anims) {
            for (Map.Entry<?, ?> e : anims.entrySet()) {
                // A name nothing has keeps the game npc's animation, and problem() says which it is.
                Integer seq = symbols.seq(e.getValue());
                if (seq == null) continue;
                switch (String.valueOf(e.getKey())) {
                    case "stand" -> replaced.put(Opcode.STAND_ANIM, CacheBytes.u16Bytes(seq));
                    case "walk" -> {
                        replaced.put(Opcode.WALK_ANIM, CacheBytes.u16Bytes(seq));
                        byte[] walkAnims = first.get(Opcode.WALK_ANIMS);
                        if (walkAnims != null) {
                            // Its walk is its first short.
                            byte[] copy = walkAnims.clone();
                            System.arraycopy(
                                    CacheBytes.u16Bytes(seq), 0, copy, 0, CacheBytes.SHORT_BYTES);
                            replaced.put(Opcode.WALK_ANIMS, copy);
                        }
                    }
                    default -> {
                        Integer param = ANIM_PARAMS.get(String.valueOf(e.getKey()));
                        if (param != null) params.put(param, seq);
                    }
                }
            }
        }
        if (!server) params.keySet().removeAll(ANIM_PARAMS.values());
        if (!params.isEmpty()) {
            Map<Integer, Object> merged =
                    first.containsKey(Opcode.PARAMS)
                            ? CacheBytes.readParams(first.get(Opcode.PARAMS), new LinkedHashMap<>())
                            : new LinkedHashMap<>();
            merged.putAll(params);
            replaced.put(Opcode.PARAMS, paramBytes(merged));
        }
        if (server) {
            if (fields.get("examine") instanceof String examine)
                replaced.put(Opcode.EXAMINE, CacheBytes.string(examine));
            if (fields.get("wanderRange") instanceof Number n)
                replaced.put(Opcode.WANDER_RANGE, new byte[] {(byte) n.intValue()});
            Object aggressive = fields.get("aggressive");
            Integer huntRange = fields.get("huntRange") instanceof Number n ? n.intValue() : null;
            if (Boolean.TRUE.equals(aggressive)) {
                int range =
                        huntRange != null
                                ? huntRange
                                : gameHuntRange(first) > 0
                                        ? gameHuntRange(first)
                                        : DEFAULT_HUNT_RANGE;
                replaced.put(Opcode.HUNT_RANGE, new byte[] {(byte) range});
                if (!first.containsKey(Opcode.HUNT_MODE_SHORT)
                        && !first.containsKey(Opcode.HUNT_MODE))
                    replaced.put(Opcode.HUNT_MODE_SHORT, CacheBytes.u16Bytes(PLAYER_HUNT_MODE));
            } else if (Boolean.FALSE.equals(aggressive)) {
                for (int code :
                        new int[] {Opcode.HUNT_RANGE, Opcode.HUNT_MODE, Opcode.HUNT_MODE_SHORT})
                    replaced.put(code, null);
            } else if (huntRange != null) {
                replaced.put(Opcode.HUNT_RANGE, new byte[] {(byte) (int) huntRange});
            }
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Set<Integer> written = new HashSet<>();
        for (Object[] c : order) {
            int code = (Integer) c[0];
            if (replaced.containsKey(code)) {
                if (written.add(code) && replaced.get(code) != null) {
                    out.write(code);
                    out.writeBytes(replaced.get(code));
                }
            } else {
                out.write(code);
                out.writeBytes((byte[]) c[1]);
            }
        }
        for (Map.Entry<Integer, byte[]> e : replaced.entrySet()) {
            if (!written.contains(e.getKey()) && e.getValue() != null) {
                out.write(e.getKey());
                out.writeBytes(e.getValue());
            }
        }
        out.write(Opcode.END);
        return out.toByteArray();
    }

    /** The hunt range the game npc's own definition gives; 0 when it gives none. */
    private static int gameHuntRange(Map<Integer, byte[]> first) {
        byte[] range = first.get(Opcode.HUNT_RANGE);
        return range == null ? 0 : Byte.toUnsignedInt(range[0]);
    }

    /**
     * A definition as {opcode, payload} pairs, up to its 0 terminator, which must be its last byte.
     */
    static List<Object[]> chunks(byte[] raw) {
        ByteBuffer b = ByteBuffer.wrap(raw);
        List<Object[]> out = new ArrayList<>();
        while (true) {
            if (!b.hasRemaining()) throw new Refused("An npc definition with no end");
            int code = u8(b);
            if (code == Opcode.END) break;
            int start = b.position();
            skip(b, code);
            byte[] payload = new byte[b.position() - start];
            b.get(start, payload);
            out.add(new Object[] {code, payload});
        }
        if (b.hasRemaining())
            throw new Refused("An npc definition with " + b.remaining() + " byte(s) after its end");
        return out;
    }

    /**
     * Opcodes whose payload is a fixed number of bytes, by that number: with the tables after it,
     * every npc opcode of revision 241, client and game cache (the server's table).
     */
    private static final Map<Integer, Integer> FIXED_LENGTH =
            byLength(
                    0, List.of(93, 99, 107, 109, 111, 122, 123, 129, 130, 145, 147, 210),
                    1, List.of(12, 100, 101, 200, 201, 202, 205, 206, 207, 208, 209, 212),
                    2,
                            List.of(
                                    13, 14, 15, 16, 18, 42, 74, 75, 76, 77, 78, 79, 95, 97, 98, 103,
                                    114, 116, 124, 126, 146, 204, 211, 213, 214, 215, 216),
                    8, List.of(17, 115, 117));

    /** Opcodes whose payload is a count byte and that many entries, by each entry's length. */
    private static final Map<Integer, Integer> COUNTED =
            Map.of(1, 2, 60, 2, 40, 4, 41, 4, 61, 4, 62, 4);

    /** Opcodes whose payload is a string. */
    private static final Set<Integer> STRINGS = Set.of(2, 3, 30, 31, 32, 33, 34);

    /** Game-cache opcodes whose payload is a number of bytes and then a string, by that number. */
    private static final Map<Integer, Integer> BYTES_THEN_STRING = Map.of(251, 2, 252, 13, 253, 15);

    /**
     * The game-cache opcode whose payload is a count byte and one more entry than it says, of
     * {@link #COUNTED_PLUS_ONE_ENTRY} bytes each.
     */
    private static final int COUNTED_PLUS_ONE = 203;

    private static final int COUNTED_PLUS_ONE_ENTRY = 5;

    /** Bytes before {@link Opcode#TRANSFORMS}' list: its varbit and varp. */
    private static final int TRANSFORM_HEADER = 2 * CacheBytes.SHORT_BYTES;

    /** {@link Opcode#TRANSFORMS_WITH_DEFAULT} also gives the default npc. */
    private static final int TRANSFORM_WITH_DEFAULT_HEADER = 3 * CacheBytes.SHORT_BYTES;

    /**
     * In a head icon entry, a sprite id is an int when its first byte is negative, else a short;
     * its index is one byte when below this, else a short (the cache's "smart" numbers).
     */
    private static final int SMART_BYTE_LIMIT = 0x80;

    private static Map<Integer, Integer> byLength(Object... lengthsAndOpcodes) {
        Map<Integer, Integer> out = new HashMap<>();
        for (int i = 0; i < lengthsAndOpcodes.length; i += 2) {
            for (Object code : (List<?>) lengthsAndOpcodes[i + 1])
                out.put((Integer) code, (Integer) lengthsAndOpcodes[i]);
        }
        return out;
    }

    /** Moves [b] past opcode [code]'s payload. */
    private static void skip(ByteBuffer b, int code) {
        Integer fixed = FIXED_LENGTH.get(code);
        Integer entry = COUNTED.get(code);
        Integer prefix = BYTES_THEN_STRING.get(code);
        if (fixed != null) {
            CacheBytes.skip(b, fixed);
        } else if (entry != null) {
            CacheBytes.skip(b, entry * u8(b));
        } else if (STRINGS.contains(code)) {
            skipString(b);
        } else if (prefix != null) {
            CacheBytes.skip(b, prefix);
            skipString(b);
        } else if (code == COUNTED_PLUS_ONE) {
            CacheBytes.skip(b, COUNTED_PLUS_ONE_ENTRY * (u8(b) + 1));
        } else if (code == Opcode.TRANSFORMS || code == Opcode.TRANSFORMS_WITH_DEFAULT) {
            CacheBytes.skip(
                    b,
                    code == Opcode.TRANSFORMS_WITH_DEFAULT
                            ? TRANSFORM_WITH_DEFAULT_HEADER
                            : TRANSFORM_HEADER);
            CacheBytes.skip(b, CacheBytes.SHORT_BYTES * (u8(b) + 1));
        } else if (code == Opcode.HEAD_ICONS) {
            int slots = u8(b);
            for (int i = 0; i < Integer.SIZE - Integer.numberOfLeadingZeros(slots); i++) {
                if ((slots & (1 << i)) == 0) continue;
                CacheBytes.skip(
                        b, b.get(b.position()) < 0 ? CacheBytes.INT_BYTES : CacheBytes.SHORT_BYTES);
                CacheBytes.skip(
                        b,
                        Byte.toUnsignedInt(b.get(b.position())) < SMART_BYTE_LIMIT
                                ? Byte.BYTES
                                : CacheBytes.SHORT_BYTES);
            }
        } else if (code == Opcode.PARAMS) {
            CacheBytes.skipParams(b);
        } else {
            throw new Refused(
                    "An npc definition with opcode " + code + ", which revision 241 does not have");
        }
    }

    /** A count byte and that many model ids, as ints. */
    private static byte[] intList(List<?> ids) {
        ByteBuffer b = ByteBuffer.allocate(Byte.BYTES + CacheBytes.INT_BYTES * ids.size());
        b.put((byte) ids.size());
        for (Object id : ids) b.putInt(((Number) id).intValue());
        return b.array();
    }

    /** A count byte and that many [from, to] pairs of shorts. */
    private static byte[] pairList(List<?> pairs) {
        ByteBuffer b = ByteBuffer.allocate(Byte.BYTES + 2 * CacheBytes.SHORT_BYTES * pairs.size());
        b.put((byte) pairs.size());
        for (Object p : pairs) {
            List<?> pair = (List<?>) p;
            b.putShort((short) ((Number) pair.get(0)).intValue());
            b.putShort((short) ((Number) pair.get(1)).intValue());
        }
        return b.array();
    }

    private static byte[] paramBytes(Map<Integer, Object> params) {
        if (params.size() > CacheBytes.U8_MAX)
            throw new Refused("At most " + CacheBytes.U8_MAX + " params");
        return CacheBytes.paramBytes(params);
    }

    // --- what the server reads -----------------------------------------------------------------

    /**
     * An npc as a definition says it: the client's (its look) or the server's (its NpcTypes: stats,
     * params, behaviour), whichever bytes are decoded.
     */
    public static final class ServerDef {
        public String name = "null";
        public String examine;
        public final String[] options = new String[OPTION_SLOTS];
        public int size = 1;
        public int combatLevel = -1;

        /**
         * By [STAT_OPCODES]' names; a level the definition leaves out is the server's default (1,
         * hitpoints 10).
         */
        public final Map<String, Integer> stats = new LinkedHashMap<>();

        public final Map<Integer, Object> params = new LinkedHashMap<>();
        public int huntRange;
        public Integer huntMode;
        public int wanderRange = DEFAULT_WANDER_RANGE;
        public int standAnim = -1;
        public int walkAnim = -1;
        public int[] models = new int[0];
        public int[] chatheadModels = new int[0];
        public final List<int[]> recolours = new ArrayList<>();
        public final List<int[]> retextures = new ArrayList<>();
        public int widthScale = LIFE_SIZE_SCALE;
        public int heightScale = LIFE_SIZE_SCALE;
    }

    public static ServerDef decode(byte[] bytes) {
        ServerDef d = new ServerDef();
        for (String stat : STAT_OPCODES.keySet())
            d.stats.put(stat, stat.equals("hitpoints") ? DEFAULT_HITPOINTS : DEFAULT_LEVEL);
        for (Object[] c : chunks(bytes)) {
            int code = (Integer) c[0];
            ByteBuffer b = ByteBuffer.wrap((byte[]) c[1]);
            switch (code) {
                case Opcode.MODELS_SHORT_IDS, Opcode.CHATHEAD_MODELS_SHORT_IDS -> {
                    int[] ids = new int[u8(b)];
                    for (int i = 0; i < ids.length; i++) ids[i] = u16(b);
                    if (code == Opcode.MODELS_SHORT_IDS) d.models = ids;
                    else d.chatheadModels = ids;
                }
                case Opcode.MODELS, Opcode.CHATHEAD_MODELS -> {
                    int[] ids = new int[u8(b)];
                    for (int i = 0; i < ids.length; i++) ids[i] = b.getInt();
                    if (code == Opcode.MODELS) d.models = ids;
                    else d.chatheadModels = ids;
                }
                case Opcode.RECOLOURS, Opcode.RETEXTURES -> {
                    List<int[]> into = code == Opcode.RECOLOURS ? d.recolours : d.retextures;
                    into.clear();
                    for (int i = u8(b); i > 0; i--) into.add(new int[] {u16(b), u16(b)});
                }
                case Opcode.WIDTH_SCALE -> d.widthScale = u16(b);
                case Opcode.HEIGHT_SCALE -> d.heightScale = u16(b);
                case Opcode.NAME -> d.name = readString(b);
                case Opcode.EXAMINE -> d.examine = readString(b);
                case Opcode.SIZE -> d.size = u8(b);
                case Opcode.STAND_ANIM -> d.standAnim = u16(b);
                case Opcode.WALK_ANIM, Opcode.WALK_ANIMS -> d.walkAnim = u16(b);
                case Opcode.ATTACK,
                        Opcode.DEFENCE,
                        Opcode.STRENGTH,
                        Opcode.HITPOINTS,
                        Opcode.RANGED,
                        Opcode.MAGIC -> {
                    for (Map.Entry<String, Integer> e : STAT_OPCODES.entrySet()) {
                        if (e.getValue() == code) d.stats.put(e.getKey(), u16(b));
                    }
                }
                case Opcode.COMBAT_LEVEL -> d.combatLevel = u16(b);
                case Opcode.WANDER_RANGE -> d.wanderRange = u8(b);
                case Opcode.HUNT_RANGE -> d.huntRange = u8(b);
                case Opcode.HUNT_MODE -> d.huntMode = u8(b);
                case Opcode.HUNT_MODE_SHORT -> {
                    int mode = u16(b);
                    d.huntMode = mode == CacheBytes.U16_MAX ? null : mode;
                }
                case Opcode.PARAMS ->
                        d.params.putAll(
                                CacheBytes.readParams((byte[]) c[1], new LinkedHashMap<>()));
                default -> {
                    if (code >= Opcode.FIRST_OPTION && code < Opcode.FIRST_OPTION + OPTION_SLOTS)
                        d.options[code - Opcode.FIRST_OPTION] = readString(b);
                    // Anything else is not something the NPC Manager shows.
                }
            }
        }
        return d;
    }

    // --- writing -------------------------------------------------------------------------------

    /**
     * A new file for [fields] in [folder], {@code <id> <name>.json}, its fields in [FIELDS]' order.
     * Refused when the id is taken.
     */
    public static Path create(Path folder, Map<String, Object> fields) throws IOException {
        return create(folder, fields, fields.get("name") instanceof String n ? n : "npc");
    }

    /** The same, the file named after [label]: the copied npc's name when the copy keeps it. */
    public static Path create(Path folder, Map<String, Object> fields, String label)
            throws IOException {
        int id = intOf(fields.get("id"), "id");
        if (load(folder).containsKey(id))
            throw new Refused("Npc " + id + " is already in customs/npcs");
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (String key : FIELDS) if (fields.containsKey(key)) ordered.put(key, fields.get(key));
        for (Map.Entry<String, Object> e : fields.entrySet())
            ordered.putIfAbsent(e.getKey(), e.getValue());
        String nl = System.lineSeparator();
        StringBuilder text = new StringBuilder("{").append(nl);
        int i = 0;
        for (Map.Entry<String, Object> e : ordered.entrySet()) {
            text.append("  ")
                    .append(JsonText.quote(e.getKey()))
                    .append(": ")
                    .append(JsonText.write(e.getValue()))
                    .append(++i < ordered.size() ? "," : "")
                    .append(nl);
        }
        text.append("}").append(nl);
        Files.createDirectories(folder);
        Path file = folder.resolve(id + " " + slug(label) + ".json");
        for (int n = 2; Files.exists(file); n++)
            file = folder.resolve(id + " " + slug(label) + "-" + n + ".json");
        Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        return file;
    }

    /**
     * Writes [after] over npc [id] in [file] where it differs from [before]: each changed field set
     * where it is, a new one added after the last, a dropped one removed. The rest of the file
     * stays exactly as it was.
     */
    public static void update(
            Path file, int id, Map<String, Object> before, Map<String, Object> after)
            throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Set<String> keys = new java.util.LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (String key : keys) {
            if (Objects.equals(before.get(key), after.get(key))
                    && before.containsKey(key) == after.containsKey(key)) continue;
            JsonText.Node object = objectFor(JsonText.parse(text), id);
            text =
                    after.containsKey(key)
                            ? JsonText.set(text, object, key, JsonText.write(after.get(key)))
                            : JsonText.remove(text, object, key);
        }
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static JsonText.Node objectFor(JsonText.Node root, int id) {
        List<JsonText.Node> objects = root.array() != null ? root.array() : List.of(root);
        for (JsonText.Node o : objects) {
            if (o.object() != null
                    && o.object().get("id") != null
                    && Integer.valueOf(id).equals(o.object().get("id").integer())) return o;
        }
        throw new Refused("Npc " + id + " is no longer in its file");
    }

    /** [name] as a file name and symbol part: lower case, words joined by [joiner]. */
    public static String slug(String name, String joiner) {
        String s =
                name.toLowerCase(Locale.ROOT)
                        .replaceAll("<[^>]*>", "")
                        .replaceAll("[^a-z0-9]+", joiner);
        s =
                s.replaceAll(
                        "^"
                                + java.util.regex.Pattern.quote(joiner)
                                + "+|"
                                + java.util.regex.Pattern.quote(joiner)
                                + "+$",
                        "");
        return s.isEmpty() ? "npc" : s;
    }

    private static String slug(String name) {
        return slug(name, "-");
    }
}
