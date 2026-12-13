package com.ucm.packed;

import static com.ucm.cache.CacheBytes.skip;
import static com.ucm.cache.CacheBytes.skipString;
import static com.ucm.cache.CacheBytes.string;
import static com.ucm.cache.CacheBytes.u8;

import com.ucm.cache.CacheBytes;
import com.ucm.drops.ServerDropFile;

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
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A model file made into a new object of a packed cache's server: the model into the server's
 * {@code customs/models}, the object into {@code customs/objects}.
 *
 * <p>The server owns both formats; this follows its {@code CustomModels.kt} and {@code
 * CustomLocs.kt} (read 2026-11-30):
 *
 * <ul>
 *   <li>a model is {@code <id> <label>.dat}, id 64000 to 65535, the bytes packed as they are - and
 *       it must decode as the revision 241 client decodes it, or the server stops: a type 2 or 3
 *       model from an older cache needs a 0 byte, the face-offsets flag, before its footer, which
 *       {@link #clientModel} adds;
 *   <li>a new object is id 65000 to 65534 and starts as a copy of a vanilla object ({@code
 *       copyFrom}), with name, options, size, models and walkable written over it, and an optional
 *       {@code symbol} for scripts.
 * </ul>
 *
 * <p>The object is also built here as the server will build it ({@link #patch}, a port of its
 * {@code patch}), so UCM's view can show it, and the World Editor place it, before the server's
 * next start packs it.
 */
public final class CustomObjects {

    public static final int FIRST_MODEL = 64_000, LAST_MODEL = 65_535;
    public static final int FIRST_OBJECT = 65_000, LAST_OBJECT = 65_534;

    /**
     * The object (loc) definition opcodes this class writes by name (revision 241). Every opcode's
     * payload length is in [skipPayload].
     */
    static final class Opcode {
        static final int END = 0;

        /** Model ids as shorts, each with its shape. */
        static final int MODELS_WITH_SHAPES = 1;

        static final int NAME = 2;

        /** Model ids as shorts, no shape. */
        static final int MODELS_SHORT_IDS = 5;

        /** Model ids as ints, each with its shape. */
        static final int MODELS_INT_WITH_SHAPES = 6;

        /** Model ids as ints, no shape. */
        static final int MODELS = 7;

        static final int SIZE_X = 14;
        static final int SIZE_Y = 15;

        /** Players walk through it. */
        static final int WALKABLE = 17;

        /** Blocks movement but not projectiles. */
        static final int BLOCKS_MOVEMENT_ONLY = 27;

        static final int FIRST_OPTION = 30;
        static final int RECOLOURS = 40;
        static final int RETEXTURES = 41;

        /** The varbit transforms, without and with a default object. */
        static final int TRANSFORMS = 77;

        static final int TRANSFORMS_WITH_DEFAULT = 92;

        /** Ambient sounds: a header, then a count byte and that many shorts. */
        static final int AMBIENT_SOUNDS = 79;

        static final int HOLLOW = 74;
        static final int PARAMS = 249;

        private Opcode() {}
    }

    /** How many option slots an object has. */
    public static final int OPTION_SLOTS = 5;

    /** Opcodes whose payload is a fixed number of bytes, by that number. */
    private static final Map<Integer, Integer> FIXED_LENGTH =
            byLength(
                    0, List.of(17, 18, 21, 22, 23, 27, 62, 64, 73, 74, 89, 90, 94),
                    1, List.of(14, 15, 19, 28, 29, 39, 69, 75, 81, 91, 95, 96),
                    2, List.of(24, 42, 61, 65, 66, 67, 68, 70, 71, 72, 82),
                    4, List.of(78),
                    6, List.of(93));

    /** Opcodes whose payload is a count byte and that many entries, by each entry's length. */
    private static final Map<Integer, Integer> COUNTED =
            Map.of(1, 3, 5, 2, 6, 5, 7, 4, 40, 4, 41, 4);

    /** Opcodes whose payload is a string. */
    private static final Set<Integer> STRINGS = Set.of(2, 3, 30, 31, 32, 33, 34);

    /** Game-cache opcodes whose payload is a number of bytes and then a string, by that number. */
    private static final Map<Integer, Integer> BYTES_THEN_STRING = Map.of(100, 2, 101, 13, 102, 15);

    /** Bytes before {@link Opcode#TRANSFORMS}' list: its varbit and varp. */
    private static final int TRANSFORM_HEADER = 2 * CacheBytes.SHORT_BYTES;

    /** {@link Opcode#TRANSFORMS_WITH_DEFAULT} also gives the default object. */
    private static final int TRANSFORM_WITH_DEFAULT_HEADER = 3 * CacheBytes.SHORT_BYTES;

    /** Bytes before {@link Opcode#AMBIENT_SOUNDS}' list: its sound settings. */
    private static final int AMBIENT_SOUNDS_HEADER = 6;

    /**
     * Model files. Shorter than {@link #MODEL_MIN_LENGTH} is not a model; a type 2 or 3 model ends
     * in a footer marked by its last two bytes, {@link #FOOTER_MARK} and the type's own byte.
     */
    private static final int MODEL_MIN_LENGTH = 19;

    private static final int FOOTER_MARK = 0xFF;
    private static final int TYPE_2_MARK = 0xFE;
    private static final int TYPE_3_MARK = 0xFD;
    private static final int TYPE_2_FOOTER = 23;
    private static final int TYPE_3_FOOTER = 26;

    private static Map<Integer, Integer> byLength(Object... lengthsAndOpcodes) {
        Map<Integer, Integer> out = new HashMap<>();
        for (int i = 0; i < lengthsAndOpcodes.length; i += 2) {
            for (Object code : (List<?>) lengthsAndOpcodes[i + 1])
                out.put((Integer) code, (Integer) lengthsAndOpcodes[i]);
        }
        return out;
    }

    private static final Pattern SYMBOL = Pattern.compile("[a-z0-9_]+");
    private static final Pattern LEADING_ID = Pattern.compile("^(\\d+)");

    private CustomObjects() {}

    /** Something the server would not take, or that this will not do; the message says why. */
    public static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    /** The server's client cache, as these need it. */
    public interface Game {
        /** An object's definition as the cache holds it, or null. */
        byte[] object(int id) throws IOException;

        boolean hasModel(int id) throws IOException;
    }

    /**
     * What the new object is: its name, the vanilla object it copies, and what it changes of that.
     */
    public static final class Spec {
        public String name;
        public int copyFrom = -1;

        /** Five slots, null for none; null for the copy's own. */
        public String[] options;

        /** Width and length in tiles; null for the copy's own. */
        public int[] size;

        /** Null for the copy's own. */
        public Boolean walkable;

        /** For scripts; null for none. */
        public String symbol;
    }

    /** What was made, and the view's copy of the object as the server will build it. */
    public static final class Result {
        public final int objectId, modelId;

        /** Relative to customs/objects and customs/models. */
        public final String objectFile, modelFile;

        public final byte[] model;
        public final String viewToml;

        Result(
                int objectId,
                int modelId,
                String objectFile,
                String modelFile,
                byte[] model,
                String viewToml) {
            this.objectId = objectId;
            this.modelId = modelId;
            this.objectFile = objectFile;
            this.modelFile = modelFile;
            this.model = model;
            this.viewToml = viewToml;
        }
    }

    // --- where ---------------------------------------------------------------------------------

    /** {@code <server>/customs/objects} for a server's client cache, or null. */
    public static Path objectsFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).customObjects();
    }

    /** {@code <server>/customs/models} for a server's client cache, or null. */
    public static Path modelsFor(Path packedSource) {
        return ServerLayout.defaults(packedSource).customModels();
    }

    // --- the model -----------------------------------------------------------------------------

    /**
     * [data] as the revision 241 client reads it: as it is, or - for a type 2 or 3 model from an
     * older cache, which the client reads one byte short - with the 0 face-offsets byte the
     * server's README describes put before its 23 or 26-byte footer. Refused when neither reads:
     * the server would stop on it, and a client that drew it would crash.
     */
    public static byte[] clientModel(byte[] data) {
        if (data == null || data.length < MODEL_MIN_LENGTH)
            throw new Refused("That is not a model: it is too short");
        String why = unreadable(data);
        if (why == null) return data;
        int last = Byte.toUnsignedInt(data[data.length - 1]);
        int prev = Byte.toUnsignedInt(data[data.length - 2]);
        if (prev == FOOTER_MARK && (last == TYPE_2_MARK || last == TYPE_3_MARK)) {
            int footer = last == TYPE_2_MARK ? TYPE_2_FOOTER : TYPE_3_FOOTER;
            byte[] fixed = new byte[data.length + 1];
            System.arraycopy(data, 0, fixed, 0, data.length - footer);
            System.arraycopy(data, data.length - footer, fixed, data.length - footer + 1, footer);
            if (unreadable(fixed) == null) return fixed;
        }
        throw new Refused(
                "The revision 241 client cannot read this model ("
                        + why
                        + "), so the server would stop on it");
    }

    /**
     * Why the revision 241 decoder cannot read [data], or null when it can: RuneLite's, which is
     * the client's.
     */
    private static String unreadable(byte[] data) {
        try {
            var m = new net.runelite.cache.definitions.loaders.ModelLoader().load(0, data);
            return m.faceCount > 0 && m.vertexCount > 0 ? null : "it has no faces";
        } catch (RuntimeException | StackOverflowError e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Every model id customs/models uses, from the numbers its file names start with. */
    static Set<Integer> modelIds(Path dir) throws IOException {
        Set<Integer> out = new TreeSet<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                Matcher m = LEADING_ID.matcher(p.getFileName().toString());
                if (m.find()
                        && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dat"))
                    out.add(Integer.parseInt(m.group(1)));
            }
        }
        return out;
    }

    /** The first model id from 64000 that customs/models and the cache both leave free. */
    public static int nextModelId(Path modelsDir, Game game) throws IOException {
        Set<Integer> used = modelIds(modelsDir);
        for (int id = FIRST_MODEL; id <= LAST_MODEL; id++) {
            if (!used.contains(id) && !game.hasModel(id)) return id;
        }
        throw new Refused(
                "Every custom model id, " + FIRST_MODEL + " to " + LAST_MODEL + ", is taken");
    }

    // --- the objects files ---------------------------------------------------------------------

    private static List<Path> jsonFiles(Path dir) throws IOException {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p ->
                            p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    /** Each object in a file, as plain values: one object, or an array of them. */
    private static List<Map<?, ?>> objectsIn(Path file) throws IOException {
        Object v;
        try {
            v = JsonText.plain(JsonText.parse(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (JsonText.Malformed e) {
            throw new Refused(
                    "customs/objects/"
                            + file.getFileName()
                            + " is not JSON the server can read: "
                            + e.getMessage());
        }
        List<Map<?, ?>> out = new ArrayList<>();
        if (v instanceof Map<?, ?> m) out.add(m);
        if (v instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add(m);
        return out;
    }

    /** Every object id customs/objects names. */
    static Set<Integer> objectIds(Path dir) throws IOException {
        Set<Integer> out = new HashSet<>();
        for (Path f : jsonFiles(dir))
            for (Map<?, ?> o : objectsIn(f)) if (o.get("id") instanceof Integer i) out.add(i);
        return out;
    }

    /**
     * The symbols customs/objects gives its new objects, with their ids: the server adds them to
     * loc.sym's, so data files (the shop links) can name a new object.
     */
    public static Map<String, Integer> symbolIds(Path dir) throws IOException {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (Path f : jsonFiles(dir))
            for (Map<?, ?> o : objectsIn(f))
                if (o.get("symbol") instanceof String s && o.get("id") instanceof Integer i)
                    out.put(s, i);
        return out;
    }

    /** The symbols customs/objects gives its new objects. */
    public static Set<String> symbols(Path dir) throws IOException {
        Set<String> out = new HashSet<>();
        for (Path f : jsonFiles(dir))
            for (Map<?, ?> o : objectsIn(f)) if (o.get("symbol") instanceof String s) out.add(s);
        return out;
    }

    /** The first new object id from 65000 that customs/objects and the cache both leave free. */
    public static int nextObjectId(Path objectsDir, Game game) throws IOException {
        Set<Integer> used = objectIds(objectsDir);
        for (int id = FIRST_OBJECT; id <= LAST_OBJECT; id++) {
            if (!used.contains(id) && game.object(id) == null) return id;
        }
        throw new Refused(
                "Every new object id, " + FIRST_OBJECT + " to " + LAST_OBJECT + ", is taken");
    }

    /** The files a new object can be added to: those holding an array, by name. */
    public static List<String> files(Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        for (Path f : jsonFiles(dir)) {
            try {
                if (JsonText.parse(Files.readString(f, StandardCharsets.UTF_8)).array() != null)
                    out.add(f.getFileName().toString());
            } catch (JsonText.Malformed ignored) {
                // Not a file to add to; the server says what is wrong with it at its start.
            }
        }
        return out;
    }

    /** Lower case, words joined by dashes: a file name's label from an object's name. */
    public static String slug(String name) {
        String s =
                name == null
                        ? ""
                        : name.toLowerCase(Locale.ROOT)
                                .replaceAll("<[^>]*>", "")
                                .replaceAll("[^a-z0-9]+", "-")
                                .replaceAll("^-|-$", "");
        return s.isEmpty() ? "object" : s;
    }

    // --- making it -----------------------------------------------------------------------------

    /**
     * Makes the object: [model] (a model file's bytes, [label] for its file name) into
     * customs/models at the next free id, and [spec] as a new object at the next free id, added to
     * [file] in customs/objects (made when it is not there). [locSymbols] are the cache's own
     * object symbol names, which a new symbol must not repeat.
     */
    public static Result make(
            Path objectsDir,
            Path modelsDir,
            Set<String> locSymbols,
            Game game,
            byte[] model,
            String label,
            Spec spec,
            String file)
            throws IOException {
        String name = spec.name == null ? "" : spec.name.trim();
        if (name.isEmpty()) throw new Refused("Give the object a name");
        if (spec.copyFrom < 0 || spec.copyFrom >= FIRST_OBJECT) {
            throw new Refused(
                    "Choose the game object to start from: the server makes a new object as a copy"
                            + " of a game one");
        }
        byte[] base = game.object(spec.copyFrom);
        if (base == null)
            throw new Refused("There is no object " + spec.copyFrom + " in the cache to copy");
        if (spec.size != null
                && (spec.size.length != 2
                        || spec.size[0] < 1
                        || spec.size[0] > CacheBytes.U8_MAX
                        || spec.size[1] < 1
                        || spec.size[1] > CacheBytes.U8_MAX)) {
            throw new Refused("A size is two whole numbers, 1 to " + CacheBytes.U8_MAX);
        }
        if (spec.options != null && spec.options.length != OPTION_SLOTS)
            throw new Refused("Options are five slots");
        String symbol = spec.symbol == null || spec.symbol.isBlank() ? null : spec.symbol.trim();
        if (symbol != null) {
            if (!SYMBOL.matcher(symbol).matches())
                throw new Refused("A symbol is lower case letters, digits and _: " + symbol);
            if (locSymbols.contains(symbol))
                throw new Refused(
                        "The cache already has an object called "
                                + symbol
                                + "; choose another symbol");
            if (symbols(objectsDir).contains(symbol))
                throw new Refused(
                        "customs/objects already gives the symbol " + symbol + " to an object");
        }
        String fileName = file == null || file.isBlank() ? slug(name) + ".json" : file.trim();
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".json")) fileName += ".json";
        if (fileName.contains("/") || fileName.contains("\\") || fileName.startsWith(".")) {
            throw new Refused("A customs/objects file is a name, not a path: " + fileName);
        }
        byte[] bytes = clientModel(model);

        int modelId = nextModelId(modelsDir, game);
        int objectId = nextObjectId(objectsDir, game);

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("comment", "Made in UCM from the model " + label);
        entry.put("id", objectId);
        entry.put("copyFrom", spec.copyFrom);
        if (symbol != null) entry.put("symbol", symbol);
        entry.put("name", name);
        if (spec.options != null) {
            List<Object> ops = new ArrayList<>();
            for (String o : spec.options) ops.add(o == null || o.isBlank() ? null : o);
            entry.put("options", ops);
        }
        if (spec.size != null) entry.put("size", List.of(spec.size[0], spec.size[1]));
        if (spec.walkable != null) entry.put("walkable", spec.walkable);
        entry.put("models", List.of(modelId));

        // Built first, as the server will, so nothing is written for an object that does not come
        // out.
        String[] options = null;
        if (spec.options != null) {
            options = new String[OPTION_SLOTS];
            for (int i = 0; i < OPTION_SLOTS; i++)
                options[i] =
                        spec.options[i] == null || spec.options[i].isBlank()
                                ? null
                                : spec.options[i];
        }
        byte[] built =
                patch(base, objectId, name, options, spec.size, new int[] {modelId}, spec.walkable);
        String toml = PackedView.objectToml(objectId, built);

        Files.createDirectories(modelsDir);
        Files.createDirectories(objectsDir);
        String modelName = modelId + " " + slug(label.replaceAll("(?i)\\.dat$", "")) + ".dat";
        Path modelPath = modelsDir.resolve(modelName);
        Path objectsPath = objectsDir.resolve(fileName);
        byte[] before = Files.isRegularFile(objectsPath) ? Files.readAllBytes(objectsPath) : null;
        String text = before == null ? "[\n]\n" : new String(before, StandardCharsets.UTF_8);
        boolean crlf = text.contains("\r\n");
        String next;
        try {
            next = JsonText.append(text.replace("\r\n", "\n"), ServerDropFile.inline(entry));
        } catch (JsonText.Malformed e) {
            throw new Refused(
                    "customs/objects/"
                            + fileName
                            + " does not hold an array of objects, so nothing can be added to it");
        }
        Files.write(modelPath, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
        try {
            Files.writeString(
                    objectsPath, crlf ? next.replace("\n", "\r\n") : next, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(modelPath);
            throw e;
        }
        return new Result(objectId, modelId, fileName, modelName, bytes, toml);
    }

    // --- the server's patch --------------------------------------------------------------------

    /**
     * The server's {@code CustomLocs.patch}: [raw]'s opcodes with the changed fields written first
     * and the ones they replace dropped. Changed fields go at the front because the server's own
     * decoder stops at the first opcode it does not model.
     */
    static byte[] patch(
            byte[] raw,
            int id,
            String name,
            String[] options,
            int[] size,
            int[] models,
            Boolean walkable) {
        List<Object[]> front = new ArrayList<>();
        Set<Integer> replaced = new HashSet<>();
        if (name != null) {
            front.add(new Object[] {Opcode.NAME, string(name)});
            replaced.add(Opcode.NAME);
        }
        if (options != null) {
            for (int i = 0; i < options.length; i++) {
                replaced.add(Opcode.FIRST_OPTION + i);
                if (options[i] != null)
                    front.add(new Object[] {Opcode.FIRST_OPTION + i, string(options[i])});
            }
        }
        if (size != null) {
            front.add(new Object[] {Opcode.SIZE_X, new byte[] {(byte) size[0]}});
            front.add(new Object[] {Opcode.SIZE_Y, new byte[] {(byte) size[1]}});
            replaced.add(Opcode.SIZE_X);
            replaced.add(Opcode.SIZE_Y);
        }
        if (models != null) {
            ByteBuffer b = ByteBuffer.allocate(Byte.BYTES + CacheBytes.INT_BYTES * models.length);
            b.put((byte) models.length);
            for (int m : models) b.putInt(m);
            front.add(new Object[] {Opcode.MODELS, b.array()});
            replaced.addAll(
                    List.of(
                            Opcode.MODELS_WITH_SHAPES,
                            Opcode.MODELS_SHORT_IDS,
                            Opcode.MODELS_INT_WITH_SHAPES,
                            Opcode.MODELS));
        }
        if (walkable != null) {
            replaced.addAll(List.of(Opcode.WALKABLE, Opcode.BLOCKS_MOVEMENT_ONLY, Opcode.HOLLOW));
            if (walkable) front.add(new Object[] {Opcode.WALKABLE, new byte[0]});
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Object[] f : front) {
            out.write((int) f[0]);
            out.writeBytes((byte[]) f[1]);
        }
        for (Object[] chunk : chunks(raw, id)) {
            if (replaced.contains((int) chunk[0])) continue;
            out.write((int) chunk[0]);
            out.writeBytes((byte[]) chunk[1]);
        }
        out.write(Opcode.END);
        return out.toByteArray();
    }

    /**
     * A definition as (opcode, payload) pairs up to its 0 terminator, which must be its last byte.
     */
    private static List<Object[]> chunks(byte[] raw, int id) {
        ByteBuffer buf = ByteBuffer.wrap(raw);
        List<Object[]> out = new ArrayList<>();
        while (true) {
            if (!buf.hasRemaining())
                throw new Refused("Object " + id + ": its definition has no terminator");
            int code = u8(buf);
            if (code == Opcode.END) break;
            int start = buf.position();
            skipPayload(buf, code, id);
            byte[] payload = new byte[buf.position() - start];
            System.arraycopy(raw, start, payload, 0, payload.length);
            out.add(new Object[] {code, payload});
        }
        if (buf.hasRemaining())
            throw new Refused(
                    "Object " + id + ": " + buf.remaining() + " byte(s) after its terminator");
        return out;
    }

    /** The server's payload length of every loc opcode in revision 241. */
    private static void skipPayload(ByteBuffer b, int code, int id) {
        Integer fixed = FIXED_LENGTH.get(code);
        Integer entry = COUNTED.get(code);
        Integer prefix = BYTES_THEN_STRING.get(code);
        if (fixed != null) {
            skip(b, fixed);
        } else if (entry != null) {
            skip(b, entry * u8(b));
        } else if (STRINGS.contains(code)) {
            skipString(b);
        } else if (prefix != null) {
            skip(b, prefix);
            skipString(b);
        } else if (code == Opcode.TRANSFORMS || code == Opcode.TRANSFORMS_WITH_DEFAULT) {
            skip(
                    b,
                    code == Opcode.TRANSFORMS_WITH_DEFAULT
                            ? TRANSFORM_WITH_DEFAULT_HEADER
                            : TRANSFORM_HEADER);
            skip(b, (u8(b) + 1) * CacheBytes.SHORT_BYTES);
        } else if (code == Opcode.AMBIENT_SOUNDS) {
            skip(b, AMBIENT_SOUNDS_HEADER);
            skip(b, CacheBytes.SHORT_BYTES * u8(b));
        } else if (code == Opcode.PARAMS) {
            CacheBytes.skipParams(b);
        } else {
            throw new Refused(
                    "Object "
                            + id
                            + ": opcode "
                            + code
                            + " is one the server does not know, so it would not copy it");
        }
    }

    /** The cache's own object symbol names, from {@code loc.sym} (tab-separated id and name). */
    public static Set<String> locSymbols(Path symbolsDir) throws IOException {
        Set<String> out = new HashSet<>();
        Path f = symbolsDir == null ? null : symbolsDir.resolve("loc.sym");
        if (f == null || !Files.isRegularFile(f)) return out;
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab > 0) out.add(line.substring(tab + 1).trim());
        }
        return out;
    }

    /**
     * For the page: an object's name, size, options and whether it blocks, decoded as the client
     * decodes it.
     */
    public static Map<String, Object> describe(int id, byte[] raw) {
        net.runelite.cache.definitions.ObjectDefinition o =
                new net.runelite.cache.definitions.loaders.ObjectLoader().load(id, raw);
        Map<String, Object> out = new HashMap<>();
        out.put("id", id);
        out.put("name", o.getName());
        out.put("size", List.of(o.getSizeX(), o.getSizeY()));
        List<String> ops = new ArrayList<>(java.util.Collections.nCopies(OPTION_SLOTS, ""));
        net.runelite.cache.EntityOpsDefinition actions = o.getOps();
        if (actions != null && actions.ops != null) {
            for (int i = 0; i < actions.ops.size() && i < OPTION_SLOTS; i++) {
                var op = actions.ops.get(i);
                if (op != null && op.text != null) ops.set(i, op.text);
            }
        }
        out.put("options", ops);
        out.put("walkable", o.isHollow() || o.getInteractType() == 0);
        return out;
    }
}
