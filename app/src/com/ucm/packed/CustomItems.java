package com.ucm.packed;

import static com.ucm.cache.CacheBytes.i32Bytes;
import static com.ucm.cache.CacheBytes.skip;
import static com.ucm.cache.CacheBytes.skipString;
import static com.ucm.cache.CacheBytes.string;
import static com.ucm.cache.CacheBytes.u16;
import static com.ucm.cache.CacheBytes.u16Bytes;
import static com.ucm.cache.CacheBytes.u8;

import com.ucm.cache.CacheBytes;
import com.ucm.item.ItemFields;
import com.ucm.item.ItemToml;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Saving Item Manager edits into a server's {@code customs/items}, the JSON the server turns into
 * items in its client cache at startup.
 *
 * <p>The server owns the format; this follows its {@code CustomItems.kt} (read 2026-11-28). An item
 * there is always a new one, id 30000 or above, that copies an existing item ({@code copyFrom}, an
 * id or a symbol name) and changes some of it: name, examine, cost, stackable, wear position,
 * options, params (merged over the copy's), the inventory model and its 2D view, one worn model per
 * sex (plus an offset), the chathead models, recolours and lighting. A game item itself cannot be
 * changed. So saving a game item makes a new custom item copying it, and saving a custom item
 * changes its JSON in place.
 *
 * <p>The server patches the copied item's opcodes, and some fields pull others with them: a new
 * inventory model resets the 2D view to the client's default, new models drop the copy's recolours
 * and lighting, and any worn model replaces all of the copy's worn models. So this does not guess
 * which fields to write. It builds the item exactly as the server would ({@link #patch}, a port of
 * {@code patchDef} and {@code applyLook}), decodes it as the view does, and compares that with the
 * edit; any field that comes out different is written explicitly, and anything still different
 * after that is something the format cannot say (tradeable, members, a param taken away, a second
 * model part), and the save is refused naming it. After writing, the files are read again and the
 * item rebuilt; if it does not come out as edited, the file goes back as it was.
 *
 * <p>A JSON file is changed only where a field changes: {@link JsonText} keeps the rest of a
 * hand-written file as it was.
 */
public final class CustomItems {

    /**
     * The ids the server takes; new items go from 60000 up, as its error message asks, clear of
     * OSRS's.
     */
    public static final int MIN_ID = 30000;

    private static final int FIRST_NEW_ID = 60000;

    /**
     * The item definition opcodes this class writes by name (revision 241; the client's, and the
     * server's game cache's from 200). Every opcode's payload length is in [skipPayload].
     */
    public static final class Opcode {
        public static final int END = 0;
        static final int INVENTORY_MODEL_SHORT_ID = 1;
        public static final int NAME = 2;
        static final int EXAMINE = 3;
        static final int ZOOM_2D = 4;
        static final int XAN_2D = 5;
        static final int YAN_2D = 6;
        static final int X_OFFSET_2D = 7;
        static final int Y_OFFSET_2D = 8;
        static final int STACKABLE = 11;
        static final int COST = 12;
        static final int WEARPOS = 13;

        /** Marks an item not tradeable, in the server's CustomItems.kt. */
        static final int NOT_TRADEABLE = 15;

        /** Marks an item not tradeable in the server's game cache (its ObjTypes). */
        public static final int SERVER_NOT_TRADEABLE = 206;

        /** The worn models with short ids: male and female, first and second, and the third. */
        static final List<Integer> WORN_MODELS_SHORT_IDS =
                List.of(23, 24, 25, 26, 78, 79, 90, 91, 92, 93);

        static final int FIRST_GROUND_OPTION = 30;
        static final int FIRST_INVENTORY_OPTION = 35;
        static final int RECOLOURS = 40;
        static final int RETEXTURES = 41;
        static final int SUBOPS = 43;
        static final int INVENTORY_MODEL = 44;

        /** The worn models with int ids, from the male model and its offset to the last head. */
        static final int FIRST_WORN_MODEL = 45;

        static final int LAST_WORN_MODEL = 54;
        static final int MALE_MODEL = 45;
        static final int FEMALE_MODEL = 48;
        static final int MALE_HEAD_MODEL = 51;
        static final int FEMALE_HEAD_MODEL = 53;

        /** Lists the item on the Grand Exchange. */
        static final int GRAND_EXCHANGE = 65;

        static final int ZAN_2D = 95;

        /** The note and placeholder links, which a custom item never keeps. */
        static final List<Integer> LINKS = List.of(97, 98, 148, 149);

        static final int AMBIENT = 113;
        static final int CONTRAST = 114;

        /** A count short and that many shorts. */
        static final int SHORT_LIST = 161;

        /** A count byte and that many shorts. */
        static final int SERVER_SHORT_LIST = 200;

        static final int PARAMS = 249;

        private Opcode() {}
    }

    /** Option slots on the ground, and in the inventory. */
    static final int OPTION_SLOTS = 5;

    /**
     * Rounds of fitting an edit's fields to what the server builds: each round can pull in fields
     * the last one changed, and the chains in practice are two long.
     */
    private static final int SETTLE_ROUNDS = 4;

    /**
     * Opcodes whose payload is a fixed number of bytes, by that number; with [skipPayload]'s
     * special cases, the server's {@code skipPayload} from its {@code ObjTypes.decodeOne}.
     */
    private static final Map<Integer, Integer> FIXED_LENGTH =
            byLength(
                    0, List.of(11, 15, 16, 65, 160, 206, 251),
                    1, List.of(13, 14, 27, 42, 113, 114, 115, 208, 212),
                    2,
                            List.of(
                                    1, 4, 5, 6, 7, 8, 24, 26, 75, 78, 79, 90, 91, 92, 93, 94, 95,
                                    97, 98, 99, 110, 111, 112, 139, 140, 148, 149, 204, 205, 207,
                                    209, 210, 211),
                    3, List.of(23, 25),
                    4,
                            List.of(
                                    12, 44, 46, 47, 49, 50, 51, 52, 53, 54, 100, 101, 102, 103, 104,
                                    105, 106, 107, 108, 109, 201, 202, 203),
                    5, List.of(45, 48));

    /** Opcodes whose payload is a string. */
    private static final Set<Integer> STRINGS =
            Set.of(2, 3, 9, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39);

    /** A recolour or retexture entry: two shorts. */
    private static final int PAIR_BYTES = 2 * CacheBytes.SHORT_BYTES;

    /** {@link Opcode#SUBOPS} starts with the option index it belongs to. */
    private static final int SUBOPS_HEADER = Byte.BYTES;

    private static Map<Integer, Integer> byLength(Object... lengthsAndOpcodes) {
        Map<Integer, Integer> out = new HashMap<>();
        for (int i = 0; i < lengthsAndOpcodes.length; i += 2) {
            for (Object code : (List<?>) lengthsAndOpcodes[i + 1])
                out.put((Integer) code, (Integer) lengthsAndOpcodes[i]);
        }
        return out;
    }

    /**
     * What the item's own TOML says that is not compared: the id, and the links the server drops
     * from a copy.
     */
    private static final Set<String> IGNORED =
            Set.of("id", "noted_id", "noted_template", "placeholder_id", "placeholder_template_id");

    /** The view's TOML defaults ({@code PackedView.itemToml}): a missing key means this. */
    private static final Map<String, String> DEFAULTS = new HashMap<>();

    static {
        for (String k :
                List.of(
                        "xan2d",
                        "yan2d",
                        "zan2d",
                        "inventory_model",
                        "x_offset2d",
                        "y_offset2d",
                        "male_offset",
                        "female_offset",
                        "ambient",
                        "contrast",
                        "team",
                        "category",
                        "weight")) DEFAULTS.put(k, "0");
        for (String k :
                List.of(
                        "male_model_0",
                        "male_model_1",
                        "male_model_2",
                        "female_model_0",
                        "female_model_1",
                        "female_model_2",
                        "male_head_model_0",
                        "male_head_model_1",
                        "female_head_model_0",
                        "female_head_model_1",
                        "bought_id",
                        "bought_template_id",
                        "wear_pos_0",
                        "wear_pos_1",
                        "wear_pos_2")) DEFAULTS.put(k, "-1");
        for (String k : List.of("resize_x", "resize_y", "resize_z")) DEFAULTS.put(k, "128");
        DEFAULTS.put("cost", "1");
        DEFAULTS.put("zoom2d", "2000");
        DEFAULTS.put("shift_click_drop_index", "-2");
    }

    /** The item's TOML keys the JSON can set, and the JSON field each one is. */
    private static final Map<String, String> FIELDS = new LinkedHashMap<>();

    static {
        FIELDS.put("name", "name");
        FIELDS.put("examine", "examine");
        FIELDS.put("cost", "cost");
        FIELDS.put("stackable", "stackable");
        FIELDS.put("is_tradeable", "tradeable");
        FIELDS.put("wear_pos_0", "wearpos");
        FIELDS.put("options", "groundOps");
        FIELDS.put("interface_options", "inventoryOps");
        FIELDS.put("params", "params");
        FIELDS.put("inventory_model", "inventoryModel");
        FIELDS.put("zoom2d", "zoom2d");
        FIELDS.put("xan2d", "xan2d");
        FIELDS.put("yan2d", "yan2d");
        FIELDS.put("zan2d", "zan2d");
        FIELDS.put("x_offset2d", "xOffset2d");
        FIELDS.put("y_offset2d", "yOffset2d");
        FIELDS.put("male_model_0", "maleModel");
        FIELDS.put("male_offset", "maleOffset");
        FIELDS.put("female_model_0", "femaleModel");
        FIELDS.put("female_offset", "femaleOffset");
        FIELDS.put("male_head_model_0", "maleHeadModel");
        FIELDS.put("female_head_model_0", "femaleHeadModel");
        FIELDS.put("replace_color", "recolours");
        FIELDS.put("ambient", "ambient");
        FIELDS.put("contrast", "contrast");
    }

    /**
     * Whether the server's JSON has a field for the item TOML key [key]. One it has none for
     * (members) cannot be saved, so the Item Manager locks it rather than refusing the save
     * afterwards.
     */
    public static boolean canSay(String key) {
        return FIELDS.containsKey(key);
    }

    /** The words the Item Manager and the view use for keys, for refusals people can read. */
    private static final Map<String, String> LABELS =
            Map.ofEntries(
                    Map.entry("is_tradeable", "Tradeable"),
                    Map.entry("members", "Members"),
                    Map.entry("params", "a param"),
                    Map.entry("male_model_1", "a second male model part"),
                    Map.entry("male_model_2", "a third male model part"),
                    Map.entry("female_model_1", "a second female model part"),
                    Map.entry("female_model_2", "a third female model part"),
                    Map.entry("male_head_model_1", "a second male head model"),
                    Map.entry("female_head_model_1", "a second female head model"),
                    Map.entry("replace_texture", "retextures"),
                    Map.entry("interface_options", "the inventory options"),
                    Map.entry("options", "the ground options"),
                    Map.entry("replace_color", "the recolours"),
                    Map.entry("inventory_model", "Model"),
                    Map.entry("male_model_0", "Male model"),
                    Map.entry("female_model_0", "Female model"),
                    Map.entry("stackable", "Stackable"),
                    Map.entry("cost", "Cost"),
                    Map.entry("name", "Name"));

    /**
     * A save the server would not take, or that would not come out as edited. The message says why.
     */
    public static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    /**
     * The server's client cache, for the items the custom ones copy and the models they may use.
     */
    public interface Game {
        /** An item's definition as the cache holds it, or null. */
        byte[] item(int id) throws IOException;

        boolean hasModel(int id) throws IOException;
    }

    /** What a save did. */
    public static final class Result {
        public final int id;

        /** The JSON file, relative to customs/items. */
        public final String file;

        public final boolean created;

        /**
         * The item as the server will build it, in the view's TOML, for the view to show before the
         * next start.
         */
        public final String toml;

        /** The fields written (JSON names). */
        public final List<String> fields;

        Result(int id, String file, boolean created, String toml, List<String> fields) {
            this.id = id;
            this.file = file;
            this.created = created;
            this.toml = toml;
            this.fields = fields;
        }
    }

    private CustomItems() {}

    // --- where ------------------------------------------------------------------------------

    /**
     * {@code <server>/customs/items} for a server's client cache ({@code
     * <server>/.data/cache/client}), or null.
     */
    public static Path folderFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).customItems();
    }

    /**
     * {@code <server>/.data/symbols}, where the names {@code copyFrom} and params may use are
     * listed.
     */
    public static Path symbolsFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).symbols();
    }

    // --- reading the folder ------------------------------------------------------------------

    /** One custom item: where it is written, and its fields as the file has them. */
    private static final class Def {
        final int id;
        final Path file;
        final Map<String, Object> fields;

        Def(int id, Path file, Map<String, Object> fields) {
            this.id = id;
            this.file = file;
            this.fields = fields;
        }
    }

    /**
     * The names the server resolves: items (the cache's and the customs' own symbols) and params.
     */
    static final class Symbols {
        final Map<String, Integer> objs = new HashMap<>();
        final Map<Integer, String> objNames = new HashMap<>();
        final Map<String, Integer> params = new HashMap<>();

        static Symbols read(Path dir) throws IOException {
            Symbols s = new Symbols();
            if (dir != null) {
                read(dir.resolve("obj.sym"), s.objs);
                read(dir.resolve("param.sym"), s.params);
            }
            for (Map.Entry<String, Integer> e : s.objs.entrySet())
                s.objNames.putIfAbsent(e.getValue(), e.getKey());
            return s;
        }

        private static void read(Path file, Map<String, Integer> into) throws IOException {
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
    }

    private static List<Path> jsonFiles(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> s = Files.list(folder)) {
            return s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
    }

    private static Map<Integer, Def> load(Path folder, Symbols symbols) throws IOException {
        Map<Integer, Def> out = new LinkedHashMap<>();
        for (Path file : jsonFiles(folder)) {
            JsonText.Node root;
            try {
                root = JsonText.parse(Files.readString(file, StandardCharsets.UTF_8));
            } catch (JsonText.Malformed e) {
                throw new Refused(
                        "customs/items/"
                                + file.getFileName()
                                + " is not JSON the server can read: "
                                + e.getMessage());
            }
            List<JsonText.Node> objects = root.array() != null ? root.array() : List.of(root);
            for (JsonText.Node o : objects) {
                if (o.object() == null) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> fields = (Map<String, Object>) plain(o);
                // An "edit" changes a cache item where it is (the server's CustomItems.kt, for one
                // a menu change to an item the game already has). It has no "id" and is no custom
                // item, so
                // it is stepped over; refusing it made every save in the folder fail with "an item
                // without an id".
                if (fields.containsKey("edit")) continue;
                Object id = fields.get("id");
                if (!(id instanceof Integer i))
                    throw new Refused(
                            "customs/items/" + file.getFileName() + ": an item without an \"id\"");
                Object symbol = fields.get("symbol");
                if (symbol instanceof String s) symbols.objs.put(s, i);
                if (out.put(i, new Def(i, file, fields)) != null) {
                    throw new Refused(
                            "Item " + i + " is in customs/items twice. Remove one first.");
                }
            }
        }
        return out;
    }

    /**
     * The {@code symbol} names customs/items gives its items, name to id, which the server adds to
     * obj.sym's (its SymLookup), so drop tables and scripts can name them. Empty when [folder] is
     * missing or cannot be read.
     */
    public static Map<String, Integer> symbols(Path folder) {
        Symbols s = new Symbols();
        try {
            if (folder != null) load(folder, s);
        } catch (IOException | RuntimeException e) {
            // The server refuses such a folder too; the names are then unknown here.
        }
        return s.objs;
    }

    /**
     * The custom items in [folder], id to name (an empty one for a file that gives none), whether
     * or not the server has packed them yet. Empty when [folder] is missing or cannot be read.
     */
    public static Map<Integer, String> names(Path folder) {
        Map<Integer, String> out = new HashMap<>();
        try {
            if (folder != null)
                for (Def d : load(folder, new Symbols()).values())
                    out.put(d.id, d.fields.get("name") instanceof String s ? s : "");
        } catch (IOException | RuntimeException e) {
            // As symbols(): the server refuses such a folder too.
        }
        return out;
    }

    /**
     * The file in [folder] that holds custom item [id], relative to it, or null when [id] is not a
     * custom item.
     */
    public static String fileOf(Path folder, int id) {
        try {
            Def d = load(folder, new Symbols()).get(id);
            return d == null ? null : folder.relativize(d.file).toString().replace('\\', '/');
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Custom item [id]'s file in [folder], or null when [id] is not a custom item. */
    public static Path fileFor(Path folder, int id) {
        try {
            Def d = load(folder, new Symbols()).get(id);
            return d == null ? null : d.file;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The custom items in [folder] that copy item [id] by its number (one copying it by symbol
     * names it in its file).
     */
    public static List<Integer> copying(Path folder, int id) {
        List<Integer> out = new ArrayList<>();
        try {
            for (Def d : load(folder, new Symbols()).values()) {
                if (d.id != id && Integer.valueOf(id).equals(d.fields.get("copyFrom")))
                    out.add(d.id);
            }
        } catch (IOException | RuntimeException e) {
            // A folder the server cannot read either: the delete's own read says so.
        }
        return out;
    }

    /**
     * The {@code symbol} custom item [id] has in its file, or null when it has none or is no custom
     * item.
     */
    public static String symbolOf(Path folder, int id) {
        try {
            Def d = load(folder, new Symbols()).get(id);
            return d != null && d.fields.get("symbol") instanceof String s ? s : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * A symbol for an item called [name] that no item has yet, the cache's (obj.sym in
     * [symbolsDir]) or a custom one: the name in lower case with underscores ("Donator Mystery box"
     * is donator_mystery_box), numbered when taken. The server stops at startup on a custom symbol
     * that is a cache item's name, so a taken one is never offered.
     */
    public static String freeSymbol(Path folder, Path symbolsDir, String name) throws IOException {
        Symbols symbols = Symbols.read(symbolsDir);
        load(folder, symbols);
        String base = slug(name == null ? "" : name).replace('-', '_');
        String symbol = base;
        for (int n = 2; symbols.objs.containsKey(symbol); n++) symbol = base + "_" + n;
        return symbol;
    }

    /**
     * [text], the file of custom item [id], with the item's {@code symbol} set to [symbol]; nothing
     * else changes.
     */
    public static String withSymbol(String text, int id, String symbol) {
        return JsonText.set(
                text, objectFor(JsonText.parse(text), id), "symbol", JsonText.quote(symbol));
    }

    /**
     * Whether the server lets item [id] be traded, as its CustomItems.mergeServerDefs works it out:
     * a custom item's own "tradeable", else the cache item it copies, which [cacheItem] answers
     * (null when unknown). A custom item copying another custom item has no server definition at
     * all, so null too.
     */
    public static Boolean serverTradeable(
            Path folder,
            Path symbolsDir,
            int id,
            java.util.function.IntFunction<Boolean> cacheItem) {
        try {
            Symbols symbols = Symbols.read(symbolsDir);
            Map<Integer, Def> defs = load(folder, symbols);
            Def d = defs.get(id);
            if (d == null) return cacheItem.apply(id);
            if (d.fields.get("tradeable") instanceof Boolean b) return b;
            int base = copyFromOf(d.fields, symbols);
            return defs.containsKey(base) ? null : cacheItem.apply(base);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Every custom item's fields by id, as the files have them (for checks against a server's
     * build).
     */
    static Map<Integer, Map<String, Object>> fieldsById(Path folder, Symbols symbols)
            throws IOException {
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (Def d : load(folder, symbols).values()) out.put(d.id, d.fields);
        return out;
    }

    /**
     * A node as plain values: Integer for whole numbers, LinkedHashMap and ArrayList for
     * containers.
     */
    private static Object plain(JsonText.Node n) {
        return JsonText.plain(n);
    }

    // --- saving -----------------------------------------------------------------------------

    /**
     * The first id a new custom item can take: from 60000, above every custom item, clear of the
     * cache's.
     */
    public static int nextFreeId(Path folder, Path symbolsDir, Game game) throws IOException {
        Map<Integer, Def> defs = load(folder, Symbols.read(symbolsDir));
        int id = FIRST_NEW_ID;
        for (int used : defs.keySet()) id = Math.max(id, used + 1);
        while (game.item(id) != null && !defs.containsKey(id)) id++;
        return id;
    }

    /**
     * Saves item [id] as edited ([editedToml], the Item Manager's complete text) where
     * [originalToml] is what it was when opened. A custom item changes in place unless [newId] is
     * given; a game item, or any item with [newId], becomes a new custom item ([newId], or the next
     * free id when null).
     */
    public static Result save(
            Path folder,
            Path symbolsDir,
            Game game,
            int id,
            String originalToml,
            String editedToml,
            Integer newId)
            throws IOException {
        Symbols symbols = Symbols.read(symbolsDir);
        Map<Integer, Def> defs = load(folder, symbols);
        Def existing = defs.get(id);
        Map<String, String> original = semantic(originalToml), edited = semantic(editedToml);

        // What the file says now has to be what was opened; else the view is older than the file,
        // and writing
        // the view's values back would undo someone's change to it.
        if (existing != null) {
            Map<String, String> built =
                    semantic(build(existing.id, existing.fields, symbols, game));
            List<String> stale = clientDifferences(built, original);
            if (!stale.isEmpty()) {
                throw new Refused(
                        "customs/items/"
                                + existing.file.getFileName()
                                + " has changed since the server last built its"
                                + " cache ("
                                + label(stale.get(0))
                                + "), so UCM is showing an older item. Restart the server, or"
                                + " change the file itself.");
            }
        }

        boolean creating = existing == null || newId != null;
        int target;
        Map<String, Object> fields;
        if (creating) {
            target = newId != null ? newId : nextFreeId(folder, symbolsDir, game);
            if (target < MIN_ID)
                throw new Refused(
                        "A custom item's id is "
                                + MIN_ID
                                + " or above; "
                                + target
                                + " is a game item's range");
            if (defs.containsKey(target))
                throw new Refused("Item " + target + " is already a custom item. Pick another id.");
            if (game.item(target) != null)
                throw new Refused("Item " + target + " is a game item. Pick another id.");
            fields = new LinkedHashMap<>();
            fields.put("id", target);
            if (existing != null) {
                // A copy of a custom item copies what that one copies, with its changes: the server
                // reads the
                // copied item from the cache as it is being built, before or after the other custom
                // item.
                for (Map.Entry<String, Object> e : existing.fields.entrySet()) {
                    if (!e.getKey().equals("id")
                            && !e.getKey().equals("symbol")
                            && !e.getKey().equals("comment")) {
                        fields.put(e.getKey(), e.getValue());
                    }
                }
            } else {
                String symbol = symbols.objNames.get(id);
                fields.put("copyFrom", symbol != null ? symbol : (Object) id);
            }
        } else {
            target = id;
            fields = new LinkedHashMap<>(existing.fields);
        }

        // The edit's own changes first, then whatever the server's rules pull with them.
        ItemToml edit = ItemToml.parse(editedToml);
        Set<String> written = new LinkedHashSet<>();
        for (String key : differences(original, edited)) {
            if (FIELDS.containsKey(key))
                setFrom(edit, key, fields, written, symbols, game, copyFromOf(fields, symbols));
        }
        List<String> left = List.of();
        for (int round = 0; round < SETTLE_ROUNDS; round++) {
            left = clientDifferences(semantic(build(target, fields, symbols, game)), edited);
            boolean moved = false;
            for (String key : left) {
                if (FIELDS.containsKey(key)
                        && setFrom(
                                edit,
                                key,
                                fields,
                                written,
                                symbols,
                                game,
                                copyFromOf(fields, symbols))) {
                    moved = true;
                }
            }
            if (!moved) break;
        }
        if (!left.isEmpty()) {
            List<String> names = left.stream().map(CustomItems::label).distinct().toList();
            throw new Refused(
                    "The server's custom items cannot say "
                            + String.join(", ", names)
                            + (creating ? " for a new item" : " for this item")
                            + ", so it would not come out as edited. Undo "
                            + (names.size() == 1 ? "that" : "those")
                            + " change"
                            + (names.size() == 1 ? "" : "s")
                            + ", then save.");
        }
        for (String model :
                List.of(
                        "inventoryModel",
                        "maleModel",
                        "femaleModel",
                        "maleHeadModel",
                        "femaleHeadModel")) {
            if (fields.get(model) instanceof Integer m && !game.hasModel(m)) {
                throw new Refused(
                        "Model "
                                + m
                                + " is neither in the cache nor in customs/models, and the server"
                                + " stops at startup on an item that uses one. Add the model, or"
                                + " pick another.");
            }
        }

        // Write: a field at a time into the file that holds the item, or a new file of its own.
        Path file;
        byte[] before;
        if (creating) {
            // The README's order: id, copyFrom, then the fields as the server's table lists them.
            Map<String, Object> ordered = new LinkedHashMap<>();
            ordered.put("id", fields.get("id"));
            ordered.put("copyFrom", fields.get("copyFrom"));
            for (String field : FIELDS.values())
                if (fields.containsKey(field)) ordered.put(field, fields.get(field));
            for (Map.Entry<String, Object> e : fields.entrySet())
                ordered.putIfAbsent(e.getKey(), e.getValue());
            fields = ordered;
            file =
                    fresh(
                            folder,
                            target
                                    + " "
                                    + slug(String.valueOf(fields.getOrDefault("name", "item")))
                                    + ".json");
            before = null;
            StringBuilder text = new StringBuilder("[\n  {\n");
            int i = 0;
            for (Map.Entry<String, Object> e : fields.entrySet()) {
                text.append("    ")
                        .append(JsonText.quote(e.getKey()))
                        .append(": ")
                        .append(JsonText.write(e.getValue()))
                        .append(++i < fields.size() ? ",\n" : "\n");
            }
            text.append("  }\n]\n");
            Files.createDirectories(folder);
            Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
        } else {
            file = existing.file;
            before = Files.readAllBytes(file);
            String text = new String(before, StandardCharsets.UTF_8);
            for (String key : written) {
                JsonText.Node object = objectFor(JsonText.parse(text), target);
                text = JsonText.set(text, object, key, JsonText.write(fields.get(key)));
            }
            Files.writeString(file, text, StandardCharsets.UTF_8);
        }

        // Read back as the server reads it.
        try {
            Def again = load(folder, Symbols.read(symbolsDir)).get(target);
            if (again == null)
                throw new Refused(
                        "Not saved: item "
                                + target
                                + " could not be read back. The file is as it was.");
            String toml = build(target, again.fields, symbols, game);
            if (!clientDifferences(semantic(toml), edited).isEmpty()
                    || (written.contains("tradeable")
                            && !java.util.Objects.equals(
                                    again.fields.get("tradeable"), fields.get("tradeable")))) {
                throw new Refused(
                        "Not saved: read back as the server reads it, item "
                                + target
                                + " came out different. The file"
                                + " is as it was.");
            }
            return new Result(
                    target,
                    folder.relativize(file).toString().replace('\\', '/'),
                    creating,
                    toml,
                    new ArrayList<>(creating ? fields.keySet() : written));
        } catch (RuntimeException | IOException e) {
            if (before == null) Files.deleteIfExists(file);
            else Files.write(file, before);
            throw e;
        }
    }

    private static JsonText.Node objectFor(JsonText.Node root, int id) {
        List<JsonText.Node> objects = root.array() != null ? root.array() : List.of(root);
        for (JsonText.Node o : objects) {
            JsonText.Node idNode = o.object() == null ? null : o.object().get("id");
            if (idNode != null && Integer.valueOf(id).equals(idNode.integer())) return o;
        }
        throw new Refused("Item " + id + " is no longer in its file");
    }

    private static Path fresh(Path folder, String name) {
        Path p = folder.resolve(name);
        for (int n = 2; Files.exists(p); n++)
            p = folder.resolve(name.replace(".json", " (" + n + ").json"));
        return p;
    }

    private static String slug(String name) {
        String s =
                name.toLowerCase(Locale.ROOT)
                        .replaceAll("<[^>]*>", "")
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("^-|-$", "");
        return s.isEmpty() ? "item" : s;
    }

    private static String label(String key) {
        return LABELS.getOrDefault(key, key.replace('_', ' '));
    }

    private static int copyFromOf(Map<String, Object> fields, Symbols symbols) {
        Object c = fields.get("copyFrom");
        if (c instanceof Integer i) return i;
        Integer id = c instanceof String s ? symbols.objs.get(s) : null;
        if (id == null) throw new Refused("customs/items: unknown copyFrom item '" + c + "'");
        return id;
    }

    /**
     * Sets the JSON field for [key] from the edit. False when it was already set to that, or the
     * edit's value is one the JSON cannot hold (a model of -1).
     */
    private static boolean setFrom(
            ItemToml edit,
            String key,
            Map<String, Object> fields,
            Set<String> written,
            Symbols symbols,
            Game game,
            int copyFrom)
            throws IOException {
        String field = FIELDS.get(key);
        Object value =
                switch (key) {
                    case "name", "examine" -> edit.getString(key);
                    case "stackable", "is_tradeable" ->
                            "true".equals(norm(String.valueOf(edit.getRaw(key))))
                                    || "1".equals(norm(String.valueOf(edit.getRaw(key))));
                    case "options", "interface_options" -> {
                        List<String> slots = opsOf(edit.getRaw(key));
                        List<Object> out = new ArrayList<>();
                        for (int i = 0; i < OPTION_SLOTS; i++)
                            out.add(
                                    i < slots.size() && !slots.get(i).isEmpty()
                                            ? slots.get(i)
                                            : null);
                        yield out;
                    }
                    case "replace_color" -> {
                        List<Object> out = new ArrayList<>();
                        for (int[] pair : edit.getPairs(key)) out.add(List.of(pair[0], pair[1]));
                        yield out;
                    }
                    case "params" -> paramsField(edit, fields, symbols, game, copyFrom);
                    default -> {
                        Integer v = edit.getInt(key);
                        int n = v != null ? v : Integer.parseInt(DEFAULTS.getOrDefault(key, "0"));
                        if (field.endsWith("Model") && (n < 0 || n > CacheBytes.U16_MAX))
                            yield null;
                        yield n;
                    }
                };
        if (value == null || value.equals(fields.get(field))) return false;
        fields.put(field, value);
        written.add(field);
        return true;
    }

    /**
     * The params that differ from the copied item's, under the names the file already uses for
     * them.
     */
    private static Map<String, Object> paramsField(
            ItemToml edit, Map<String, Object> fields, Symbols symbols, Game game, int copyFrom)
            throws IOException {
        Map<Integer, Object> wanted = params(edit.getRaw("params"));
        Map<Integer, Object> base = params(semanticTomlParams(game, copyFrom));
        Map<Integer, String> names = new HashMap<>();
        if (fields.get("params") instanceof Map<?, ?> m) {
            for (Object k : m.keySet()) {
                Integer pid = paramId(String.valueOf(k), symbols);
                if (pid != null) names.put(pid, String.valueOf(k));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Object> e : new TreeMap<>(wanted).entrySet()) {
            if (e.getValue().equals(base.get(e.getKey())) && !names.containsKey(e.getKey()))
                continue;
            out.put(names.getOrDefault(e.getKey(), String.valueOf(e.getKey())), e.getValue());
        }
        return out;
    }

    private static String semanticTomlParams(Game game, int copyFrom) throws IOException {
        byte[] raw = game.item(copyFrom);
        return raw == null
                ? null
                : ItemToml.parse(PackedView.itemToml(copyFrom, raw)).getRaw("params");
    }

    private static Integer paramId(String key, Symbols symbols) {
        try {
            return Integer.parseInt(key);
        } catch (NumberFormatException e) {
            return symbols.params.get(key);
        }
    }

    /** Params from the TOML's {@code { 1 = "int(82)", 2 = "str(x)" }}: Integer or String values. */
    private static Map<Integer, Object> params(String raw) {
        Map<Integer, Object> out = new HashMap<>();
        if (raw == null) return out;
        for (Map.Entry<String, String> e : ItemFields.parseParams(raw).entrySet()) {
            String v = e.getValue().trim();
            String inner = ItemFields.paramInner(v);
            boolean string = v.replace("\"", "").startsWith("str(");
            try {
                out.put(
                        Integer.parseInt(e.getKey()),
                        string ? inner : (Object) Integer.parseInt(inner.trim()));
            } catch (NumberFormatException ex) {
                out.put(Integer.parseInt(e.getKey()), inner);
            }
        }
        return out;
    }

    // --- building as the server builds ---------------------------------------------------------

    /** Custom item [id] from [fields], as the server packs it and the view shows it. */
    static String build(int id, Map<String, Object> fields, Symbols symbols, Game game)
            throws IOException {
        int copyFrom = copyFromOf(fields, symbols);
        byte[] base = game.item(copyFrom);
        if (base == null)
            throw new Refused(
                    "Item " + id + " copies item " + copyFrom + ", which is not in the cache");
        return PackedView.itemToml(id, patch(base, fields, symbols));
    }

    /** The server's {@code patchDef}: the copied item's opcodes, with the fields' replacements. */
    static byte[] patch(byte[] raw, Map<String, Object> f, Symbols symbols) {
        ByteBuffer in = ByteBuffer.wrap(raw);
        List<Object[]> order = new ArrayList<>();
        Map<Integer, List<byte[]>> chunks = new LinkedHashMap<>();
        while (in.hasRemaining()) {
            int code = u8(in);
            if (code == Opcode.END) break;
            int start = in.position();
            skipPayload(in, code);
            byte[] payload = new byte[in.position() - start];
            System.arraycopy(raw, start, payload, 0, payload.length);
            order.add(new Object[] {code, payload});
            chunks.computeIfAbsent(code, k -> new ArrayList<>()).add(payload);
        }
        HashMap<Integer, byte[]> replaced = new HashMap<>();
        if (f.get("name") instanceof String s) replaced.put(Opcode.NAME, string(s));
        if (f.get("examine") instanceof String s) replaced.put(Opcode.EXAMINE, string(s));
        if (f.get("cost") instanceof Integer v) replaced.put(Opcode.COST, i32Bytes(v));
        if (f.get("stackable") instanceof Boolean b)
            replaced.put(Opcode.STACKABLE, b ? new byte[0] : null);
        // The server's CustomItems.kt: an item is tradeable unless NOT_TRADEABLE marks it not (the
        // Mystery box and the Fire cape carry it); GRAND_EXCHANGE lists it on the Grand Exchange,
        // which coins, tradeable, lack. Untradeable drops the listing too, and tradeable leaves it
        // as the copied item has it.
        if (Boolean.TRUE.equals(f.get("tradeable"))) replaced.put(Opcode.NOT_TRADEABLE, null);
        if (Boolean.FALSE.equals(f.get("tradeable"))) {
            replaced.put(Opcode.NOT_TRADEABLE, new byte[0]);
            replaced.put(Opcode.GRAND_EXCHANGE, null);
        }
        if (f.get("wearpos") instanceof Integer v)
            replaced.put(Opcode.WEARPOS, new byte[] {v.byteValue()});
        ops(f.get("groundOps"), Opcode.FIRST_GROUND_OPTION, replaced);
        ops(f.get("inventoryOps"), Opcode.FIRST_INVENTORY_OPTION, replaced);
        if (f.get("params") instanceof Map<?, ?> overrides) {
            HashMap<Integer, Object> existing =
                    chunks.containsKey(Opcode.PARAMS)
                            ? CacheBytes.readParams(
                                    chunks.get(Opcode.PARAMS).get(0), new HashMap<>())
                            : new HashMap<>();
            for (Map.Entry<?, ?> e : overrides.entrySet()) {
                Integer pid = paramId(String.valueOf(e.getKey()), symbols);
                if (pid == null)
                    throw new Refused("customs/items: unknown param '" + e.getKey() + "'");
                existing.put(
                        pid,
                        e.getValue() instanceof String s
                                ? s
                                : (Object) ((Number) e.getValue()).intValue());
            }
            replaced.put(Opcode.PARAMS, CacheBytes.paramBytes(existing));
        }
        for (int code : Opcode.LINKS) replaced.put(code, null);
        look(f, replaced);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Set<Integer> written = new java.util.HashSet<>();
        for (Object[] chunk : order) {
            int code = (int) chunk[0];
            if (replaced.containsKey(code)) {
                if (!written.add(code)) continue;
                byte[] r = replaced.get(code);
                if (r != null) {
                    out.write(code);
                    out.writeBytes(r);
                }
            } else {
                out.write(code);
                out.writeBytes((byte[]) chunk[1]);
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

    private static void ops(Object list, int first, Map<Integer, byte[]> replaced) {
        if (!(list instanceof List<?> l)) return;
        for (int i = 0; i < OPTION_SLOTS; i++) {
            Object op = i < l.size() ? l.get(i) : null;
            replaced.put(first + i, op instanceof String s ? string(s) : null);
        }
    }

    /** The server's {@code applyLook}. */
    private static void look(Map<String, Object> f, Map<Integer, byte[]> replaced) {
        Integer inventoryModel = f.get("inventoryModel") instanceof Integer i ? i : null;
        Integer male = f.get("maleModel") instanceof Integer i ? i : null;
        Integer female = f.get("femaleModel") instanceof Integer i ? i : null;
        Integer maleHead = f.get("maleHeadModel") instanceof Integer i ? i : null;
        Integer femaleHead = f.get("femaleHeadModel") instanceof Integer i ? i : null;
        boolean worn = male != null || female != null || maleHead != null || femaleHead != null;
        if (inventoryModel != null)
            for (int code :
                    new int[] {
                        Opcode.INVENTORY_MODEL_SHORT_ID,
                        Opcode.INVENTORY_MODEL,
                        Opcode.ZOOM_2D,
                        Opcode.XAN_2D,
                        Opcode.YAN_2D,
                        Opcode.X_OFFSET_2D,
                        Opcode.Y_OFFSET_2D,
                        Opcode.ZAN_2D
                    }) replaced.put(code, null);
        if (inventoryModel != null || worn) {
            replaced.put(Opcode.AMBIENT, null);
            replaced.put(Opcode.CONTRAST, null);
        }
        if (inventoryModel != null) replaced.put(Opcode.INVENTORY_MODEL, i32Bytes(inventoryModel));
        short2(f, "zoom2d", Opcode.ZOOM_2D, replaced);
        short2(f, "xan2d", Opcode.XAN_2D, replaced);
        short2(f, "yan2d", Opcode.YAN_2D, replaced);
        short2(f, "xOffset2d", Opcode.X_OFFSET_2D, replaced);
        short2(f, "yOffset2d", Opcode.Y_OFFSET_2D, replaced);
        short2(f, "zan2d", Opcode.ZAN_2D, replaced);
        if (worn) {
            for (int code : Opcode.WORN_MODELS_SHORT_IDS) replaced.put(code, null);
            for (int code = Opcode.FIRST_WORN_MODEL; code <= Opcode.LAST_WORN_MODEL; code++)
                replaced.put(code, null);
            int maleOffset = f.get("maleOffset") instanceof Integer v ? v : 0;
            int femaleOffset = f.get("femaleOffset") instanceof Integer v ? v : 0;
            if (male != null)
                replaced.put(
                        Opcode.MALE_MODEL, concat(i32Bytes(male), new byte[] {(byte) maleOffset}));
            if (female != null)
                replaced.put(
                        Opcode.FEMALE_MODEL,
                        concat(i32Bytes(female), new byte[] {(byte) femaleOffset}));
            if (maleHead != null) replaced.put(Opcode.MALE_HEAD_MODEL, i32Bytes(maleHead));
            if (femaleHead != null) replaced.put(Opcode.FEMALE_HEAD_MODEL, i32Bytes(femaleHead));
        }
        if (inventoryModel != null || worn) {
            replaced.put(Opcode.RECOLOURS, null);
            replaced.put(Opcode.RETEXTURES, null);
        }
        if (f.get("recolours") instanceof List<?> list) {
            if (list.isEmpty()) {
                replaced.put(Opcode.RECOLOURS, null);
            } else {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                b.write(list.size());
                for (Object pair : list) {
                    List<?> p = (List<?>) pair;
                    b.writeBytes(u16Bytes(((Number) p.get(0)).intValue()));
                    b.writeBytes(u16Bytes(((Number) p.get(1)).intValue()));
                }
                replaced.put(Opcode.RECOLOURS, b.toByteArray());
            }
        }
        if (f.get("ambient") instanceof Integer v)
            replaced.put(Opcode.AMBIENT, new byte[] {v.byteValue()});
        if (f.get("contrast") instanceof Integer v)
            replaced.put(Opcode.CONTRAST, new byte[] {v.byteValue()});
    }

    private static void short2(
            Map<String, Object> f, String key, int code, Map<Integer, byte[]> replaced) {
        if (f.get(key) instanceof Integer v) replaced.put(code, u16Bytes(v));
    }

    /**
     * The server's {@code skipPayload}: each item opcode's length, from its {@code
     * ObjTypes.decodeOne}.
     */
    private static void skipPayload(ByteBuffer b, int code) {
        if (!skipKnown(b, code))
            throw new Refused(
                    "The copied item has opcode "
                            + code
                            + ", which the server does not know either");
    }

    /**
     * Skips [code]'s payload as the server's item decoder does. False, with nothing read, when it
     * is not an opcode the server knows.
     */
    public static boolean skipKnown(ByteBuffer b, int code) {
        Integer fixed = FIXED_LENGTH.get(code);
        if (fixed != null) {
            skip(b, fixed);
        } else if (STRINGS.contains(code)) {
            skipString(b);
        } else if (code == Opcode.RECOLOURS || code == Opcode.RETEXTURES) {
            skip(b, u8(b) * PAIR_BYTES);
        } else if (code == Opcode.SUBOPS) {
            skip(b, SUBOPS_HEADER);
            while (u8(b) != CacheBytes.STRING_END) skipString(b);
        } else if (code == Opcode.SHORT_LIST) {
            skip(b, u16(b) * CacheBytes.SHORT_BYTES);
        } else if (code == Opcode.SERVER_SHORT_LIST) {
            skip(b, u8(b) * CacheBytes.SHORT_BYTES);
        } else if (code == Opcode.PARAMS) {
            CacheBytes.skipParams(b);
        } else {
            return false;
        }
        return true;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    // --- comparing ----------------------------------------------------------------------------

    /**
     * An item's TOML as what it means: each key's value with the spacing taken out, defaults and
     * false flags dropped, option lists as five slots, params as a sorted map. The Item Manager and
     * the view write the same item in different layouts; this is where they agree.
     */
    static Map<String, String> semantic(String toml) {
        ItemToml t = ItemToml.parse(toml);
        Map<String, String> out = new TreeMap<>();
        for (String key : t.keys()) {
            if (IGNORED.contains(key)) continue;
            String raw = t.getRaw(key);
            if (raw == null) continue;
            String v;
            if (key.equals("options") || key.equals("interface_options")) {
                List<String> slots = new ArrayList<>(opsOf(raw));
                while (slots.size() > OPTION_SLOTS && slots.get(slots.size() - 1).isEmpty())
                    slots.remove(slots.size() - 1);
                while (slots.size() < OPTION_SLOTS) slots.add("");
                if (slots.stream().allMatch(String::isEmpty)) continue;
                v = String.join("|", slots);
            } else if (key.equals("params")) {
                Map<Integer, Object> p = params(raw);
                if (p.isEmpty()) continue;
                v = new TreeMap<>(p).toString();
            } else {
                v = norm(raw);
            }
            if (v.equals("false") || v.equals(DEFAULTS.get(key)) || v.equals("[]")) continue;
            out.put(key, v);
        }
        // A stackable item weighs nothing: the decoder zeroes it on load (RuneLite's
        // ItemLoader.post, as the
        // client does), so the item the server builds has none while the edit still has the old
        // one. Compared,
        // that refused every item made stackable, blaming its weight.
        String stackable = out.get("stackable");
        if ("true".equals(stackable) || "1".equals(stackable)) out.remove("weight");
        return out;
    }

    private static final Pattern QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static List<String> opsOf(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        Matcher m = QUOTED.matcher(raw);
        while (m.find()) out.add(m.group(1).replace("\\\"", "\"").replace("\\\\", "\\"));
        return out;
    }

    /** A raw TOML value without the whitespace outside strings, and without trailing commas. */
    private static String norm(String raw) {
        StringBuilder sb = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' && (i == 0 || raw.charAt(i - 1) != '\\')) quoted = !quoted;
            if (!quoted && Character.isWhitespace(c)) continue;
            sb.append(c);
        }
        return sb.toString().replace(",]", "]").replace(",}", "}");
    }

    /** The keys whose values differ between [a] and [b]. */
    /**
     * The differences between [a] and [b] that the client cache can show: all but Tradeable. The
     * view reads Tradeable from the Grand Exchange listing (opcode 65), and the Item Manager opens
     * a packed item with the server's own flag instead (engine/Items.open), which differ for the
     * Mystery box: tradeable on the server, and never listed. So a Tradeable edit is written from
     * the edit and read back from the file, not compared with the client's build.
     */
    static List<String> clientDifferences(Map<String, String> a, Map<String, String> b) {
        List<String> out = new ArrayList<>(differences(a, b));
        out.remove("is_tradeable");
        return out;
    }

    static List<String> differences(Map<String, String> a, Map<String, String> b) {
        Set<String> keys = new java.util.TreeSet<>(a.keySet());
        keys.addAll(b.keySet());
        List<String> out = new ArrayList<>();
        for (String k : keys) if (!java.util.Objects.equals(a.get(k), b.get(k))) out.add(k);
        return out;
    }
}
