package com.ucm.test;

import com.ucm.cache.Js5Cache;
import com.ucm.model.ModelEncoder;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.packed.CustomObjects;
import com.ucm.packed.JsonText;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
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
 * A model made into a new object of a server (CustomObjects): the model into customs/models, the
 * object into customs/objects, and the object built as the server builds it.
 *
 * <p>java -cp out;..\lib\* com.ucm.test.CustomObjectsTests ["&lt;server folder&gt;"]
 *
 * <p>The optional check rebuilds every object the server's customs/objects changes, from its
 * vanilla cache, with this port of the server's patch, and asks that it comes out byte for byte as
 * the server packed it into its client cache.
 */
public final class CustomObjectsTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    /** A stand-in cache: a well (100), a crate (101), and model 64000 already taken. */
    private static final Map<Integer, byte[]> OBJECTS = new HashMap<>();

    private static final CustomObjects.Game GAME =
            new CustomObjects.Game() {
                @Override
                public byte[] object(int id) {
                    return OBJECTS.get(id);
                }

                @Override
                public boolean hasModel(int id) {
                    return id < 64_000 || id == 64_000;
                }
            };

    public static void main(String[] args) throws Exception {
        OBJECTS.put(
                100,
                object("Well", new String[] {"Look-in", null, null, null, null}, 2, 1, 1234, true));
        OBJECTS.put(
                101,
                object(
                        "Crate",
                        new String[] {"Search", null, null, null, null},
                        1,
                        1,
                        1235,
                        false));

        theModelAsTheClientReadsIt();
        aWellFromAModel();
        theNextOneTakesTheNextIds();
        whatTheServerWouldRefuseIsRefused();
        anExistingFileKeepsItsLayout();
        realServer(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- a stand-in server ---------------------------------------------------------------------

    /** A loc definition: name, options, size, one model (opcode 5), and blocking or not (17). */
    private static byte[] object(
            String name, String[] ops, int w, int l, int model, boolean blocks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(5);
        out.write(1);
        out.write(model >> 8);
        out.write(model);
        out.write(2);
        out.writeBytes(name.getBytes(StandardCharsets.ISO_8859_1));
        out.write(0);
        out.write(14);
        out.write(w);
        out.write(15);
        out.write(l);
        if (!blocks) out.write(17);
        for (int i = 0; i < ops.length; i++) {
            if (ops[i] == null) continue;
            out.write(30 + i);
            out.writeBytes(ops[i].getBytes(StandardCharsets.ISO_8859_1));
            out.write(0);
        }
        out.write(0);
        return out.toByteArray();
    }

    private static byte[] model() {
        ModelDefinition m = new ModelDefinition();
        m.vertexCount = 4;
        m.vertexX = new int[] {-60, 60, 60, -60};
        m.vertexY = new int[] {0, 0, -80, -80};
        m.vertexZ = new int[] {0, 0, 0, 0};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 0};
        m.faceIndices2 = new int[] {1, 2};
        m.faceIndices3 = new int[] {2, 3};
        m.faceColors = new short[] {1000, 1000};
        return ModelEncoder.encode(m);
    }

    private static Path[] server() throws Exception {
        Path dir = Files.createTempDirectory("ucm-customobjects");
        Path objects = dir.resolve("customs/objects"), models = dir.resolve("customs/models");
        Files.createDirectories(objects);
        Files.createDirectories(models);
        return new Path[] {objects, models};
    }

    private static CustomObjects.Spec spec(String name, int copyFrom) {
        CustomObjects.Spec s = new CustomObjects.Spec();
        s.name = name;
        s.copyFrom = copyFrom;
        return s;
    }

    // --- cases ---------------------------------------------------------------------------------

    private static void theModelAsTheClientReadsIt() {
        byte[] m = model();
        check(
                "a model the revision 241 client reads is kept byte for byte",
                java.util.Arrays.equals(m, CustomObjects.clientModel(m)));
        refused(
                "a file that is not a model is refused",
                () -> CustomObjects.clientModel(new byte[40]),
                "cannot read");
        refused("an empty one too", () -> CustomObjects.clientModel(new byte[3]), "too short");
    }

    @SuppressWarnings("unchecked")
    private static void aWellFromAModel() throws Exception {
        Path[] s = server();
        CustomObjects.Spec spec = spec("Home well", 100);
        spec.symbol = "home_well";
        spec.size = new int[] {2, 2};
        CustomObjects.Result r =
                CustomObjects.make(
                        s[0], s[1], Set.of("well"), GAME, model(), "fixedwellb.dat", spec, null);
        same("the model takes the first free custom id (64000 is the cache's)", 64001, r.modelId);
        same("the object the first new id", 65000, r.objectId);
        same(
                "the model file is named as the server wants: <id> <label>.dat",
                "64001 fixedwellb.dat",
                r.modelFile);
        check(
                "and holds the model",
                java.util.Arrays.equals(model(), Files.readAllBytes(s[1].resolve(r.modelFile))));
        same("the object goes in a file named after it", "home-well.json", r.objectFile);
        List<Object> entries =
                (List<Object>)
                        JsonText.plain(
                                JsonText.parse(Files.readString(s[0].resolve(r.objectFile))));
        Map<String, Object> e = (Map<String, Object>) entries.get(0);
        same("as a new object copying the game one", 100, e.get("copyFrom"));
        same("with its id", 65000, e.get("id"));
        same("its symbol", "home_well", e.get("symbol"));
        same("its name", "Home well", e.get("name"));
        same("its size", List.of(2, 2), e.get("size"));
        same("and the model", List.of(64001), e.get("models"));
        check(
                "and nothing it does not change",
                !e.containsKey("options") && !e.containsKey("walkable"));
        check(
                "the view's copy is built as the server builds it: the name",
                r.viewToml.contains("name = \"Home well\""));
        check("the copy's options kept", r.viewToml.contains("\"Look-in\""));
        check(
                "the model, by opcode 7, with no shape",
                r.viewToml.contains("models = [[64001, -1]]"));
        check("the new size", r.viewToml.contains("size = [2, 2]"));
        check("and the id", r.viewToml.contains("id = 65000"));
    }

    private static void theNextOneTakesTheNextIds() throws Exception {
        Path[] s = server();
        CustomObjects.make(
                s[0], s[1], Set.of(), GAME, model(), "a.dat", spec("A", 101), "mine.json");
        CustomObjects.Spec b = spec("B", 101);
        b.walkable = true;
        b.options = new String[] {"Open", null, null, null, "Kick"};
        CustomObjects.Result r =
                CustomObjects.make(s[0], s[1], Set.of(), GAME, model(), "b.dat", b, "mine.json");
        same("the next model id", 64002, r.modelId);
        same("the next object id", 65001, r.objectId);
        String text = Files.readString(s[0].resolve("mine.json"));
        check(
                "both in the one file",
                text.contains("\"id\": 65000") && text.contains("\"id\": 65001"));
        check(
                "walkable written, and in the view's copy",
                text.contains("\"walkable\": true") && r.viewToml.contains("clip = 0"));
        check(
                "options written, null for an empty slot",
                text.contains("\"options\": [\"Open\", null, null, null, \"Kick\"]"));
        check(
                "and in the view's copy",
                r.viewToml.contains("\"Open\"")
                        && r.viewToml.contains("\"Kick\"")
                        && !r.viewToml.contains("\"Search\""));
    }

    private static void whatTheServerWouldRefuseIsRefused() throws Exception {
        Path[] s = server();
        refused(
                "a nameless object",
                () ->
                        CustomObjects.make(
                                s[0], s[1], Set.of(), GAME, model(), "a.dat", spec(" ", 100), null),
                "name");
        refused(
                "one copying nothing",
                () ->
                        CustomObjects.make(
                                s[0], s[1], Set.of(), GAME, model(), "a.dat", spec("A", -1), null),
                "start from");
        refused(
                "one copying an object the cache lacks",
                () ->
                        CustomObjects.make(
                                s[0], s[1], Set.of(), GAME, model(), "a.dat", spec("A", 999), null),
                "no object 999");
        refused(
                "one copying a new object",
                () ->
                        CustomObjects.make(
                                s[0],
                                s[1],
                                Set.of(),
                                GAME,
                                model(),
                                "a.dat",
                                spec("A", 65000),
                                null),
                "start from");
        CustomObjects.Spec sym = spec("A", 100);
        sym.symbol = "well";
        refused(
                "a symbol the cache has",
                () ->
                        CustomObjects.make(
                                s[0], s[1], Set.of("well"), GAME, model(), "a.dat", sym, null),
                "already has");
        CustomObjects.Spec bad = spec("A", 100);
        bad.symbol = "Home Well";
        refused(
                "a symbol that is not one",
                () -> CustomObjects.make(s[0], s[1], Set.of(), GAME, model(), "a.dat", bad, null),
                "lower case");
        CustomObjects.Spec big = spec("A", 100);
        big.size = new int[] {0, 2};
        refused(
                "a size of nothing",
                () -> CustomObjects.make(s[0], s[1], Set.of(), GAME, model(), "a.dat", big, null),
                "1 to 255");
        refused(
                "a path for a file",
                () ->
                        CustomObjects.make(
                                s[0],
                                s[1],
                                Set.of(),
                                GAME,
                                model(),
                                "a.dat",
                                spec("A", 100),
                                "../x.json"),
                "not a path");
        refused(
                "a model the client cannot read",
                () ->
                        CustomObjects.make(
                                s[0],
                                s[1],
                                Set.of(),
                                GAME,
                                new byte[64],
                                "a.dat",
                                spec("A", 100),
                                null),
                "cannot read");
        try (Stream<Path> files = Files.list(s[1])) {
            same("and nothing is written for any of them", 0L, files.count());
        }
        Files.writeString(
                s[0].resolve("one.json"), "{ \"id\": 11729, \"name\": \"Silk stall\" }\n");
        refused(
                "a file holding one object, not an array",
                () ->
                        CustomObjects.make(
                                s[0],
                                s[1],
                                Set.of(),
                                GAME,
                                model(),
                                "a.dat",
                                spec("A", 100),
                                "one.json"),
                "array");
        try (Stream<Path> files = Files.list(s[1])) {
            same("and its model is not left behind", 0L, files.count());
        }
        CustomObjects.Spec dup = spec("A", 100);
        dup.symbol = "my_well";
        CustomObjects.make(s[0], s[1], Set.of(), GAME, model(), "a.dat", dup, "x.json");
        CustomObjects.Spec again = spec("B", 100);
        again.symbol = "my_well";
        refused(
                "a symbol customs/objects gives already",
                () ->
                        CustomObjects.make(
                                s[0], s[1], Set.of(), GAME, model(), "b.dat", again, "x.json"),
                "already gives");
    }

    private static void anExistingFileKeepsItsLayout() throws Exception {
        Path[] s = server();
        String was =
                "[\r\n"
                    + "  { \"comment\": \"Home stalls\",\r\n"
                    + "    \"id\": 65004, \"copyFrom\": 11730, \"name\": \"Baker's stall\" }\r\n"
                    + "]\r\n";
        Files.writeString(s[0].resolve("home.json"), was);
        CustomObjects.Result r =
                CustomObjects.make(
                        s[0],
                        s[1],
                        Set.of(),
                        GAME,
                        model(),
                        "w.dat",
                        spec("Well", 100),
                        "home.json");
        String now = Files.readString(s[0].resolve("home.json"));
        same("an id the file uses already is skipped", 65000, r.objectId);
        check(
                "the file's own entries keep their text and CRLF",
                now.startsWith(was.substring(0, was.indexOf("\" }") + 3))
                        && now.contains("\r\n")
                        && !now.replace("\r\n", "").contains("\n"));
        check(
                "and the new one follows at the same indent",
                now.contains("},\r\n  {\"comment\": \"Made in UCM from the model w.dat\""));
        check(
                "the files listed are those holding an array",
                CustomObjects.files(s[0]).contains("home.json"));
    }

    // --- a real server -------------------------------------------------------------------------

    /**
     * Every object the server's customs/objects changes, rebuilt from vanilla with this port: as
     * the server packed it.
     */
    @SuppressWarnings("unchecked")
    private static void realServer(Path server) throws Exception {
        if (server == null
                || !Js5Cache.isCache(server.resolve(".data/cache/client"))
                || !Js5Cache.isCache(server.resolve(".data/cache/vanilla"))) {
            skipped.add(
                    "no server folder given - the port is not checked against a server's own"
                            + " build");
            return;
        }
        Method patch =
                CustomObjects.class.getDeclaredMethod(
                        "patch",
                        byte[].class,
                        int.class,
                        String.class,
                        String[].class,
                        int[].class,
                        int[].class,
                        Boolean.class);
        patch.setAccessible(true);
        int checked = 0, scaled = 0;
        List<String> bad = new ArrayList<>();
        try (Js5Cache client = Js5Cache.open(server.resolve(".data/cache/client"));
                Js5Cache vanilla = Js5Cache.open(server.resolve(".data/cache/vanilla"))) {
            Map<Integer, byte[]> built = client.files(2, 6), stock = vanilla.files(2, 6);
            List<Path> files;
            try (Stream<Path> st = Files.list(server.resolve("customs/objects"))) {
                files = st.filter(p -> p.toString().endsWith(".json")).toList();
            }
            for (Path f : files) {
                Object root = JsonText.plain(JsonText.parse(Files.readString(f)));
                List<Object> objects = root instanceof List<?> l ? (List<Object>) l : List.of(root);
                for (Object o : objects) {
                    Map<String, Object> e = (Map<String, Object>) o;
                    if (e.containsKey("scale")) {
                        scaled++;
                        continue;
                    } // not a field Use as object writes
                    int id = (Integer) e.get("id");
                    int from = e.get("copyFrom") instanceof Integer c ? c : id;
                    String[] ops = null;
                    if (e.get("options") instanceof List<?> l) {
                        ops = new String[5];
                        for (int i = 0; i < 5; i++)
                            ops[i] = l.get(i) instanceof String s && !s.isEmpty() ? s : null;
                    }
                    int[] size =
                            e.get("size") instanceof List<?> l
                                    ? new int[] {
                                        ((Number) l.get(0)).intValue(),
                                        ((Number) l.get(1)).intValue()
                                    }
                                    : null;
                    int[] models =
                            e.get("models") instanceof List<?> l
                                    ? l.stream().mapToInt(x -> ((Number) x).intValue()).toArray()
                                    : null;
                    byte[] ours =
                            (byte[])
                                    patch.invoke(
                                            null,
                                            stock.get(from),
                                            id,
                                            (String) e.get("name"),
                                            ops,
                                            size,
                                            models,
                                            (Boolean) e.get("walkable"));
                    if (!java.util.Arrays.equals(ours, built.get(id)))
                        bad.add(id + " (" + f.getFileName() + ")");
                    checked++;
                }
            }
        }
        System.out.println(
                "  real server: "
                        + checked
                        + " objects rebuilt and compared, "
                        + scaled
                        + " with a scale left out");
        same(
                "all "
                        + checked
                        + " objects of the server's customs/objects ("
                        + scaled
                        + " with a scale left out) rebuild byte for byte",
                List.of(),
                bad);
    }

    // --- plumbing ------------------------------------------------------------------------------

    private interface Action {
        Object run() throws Exception;
    }

    private static void refused(String what, Action a, String says) {
        try {
            a.run();
            failures.add(what + ": not refused");
        } catch (CustomObjects.Refused e) {
            if (e.getMessage().contains(says)) passed++;
            else failures.add(what + ": refused, but saying \"" + e.getMessage() + "\"");
        } catch (Exception e) {
            failures.add(what + ": " + e);
        }
    }

    private static void check(String what, boolean ok) {
        if (ok) passed++;
        else failures.add(what);
    }

    private static void same(String what, Object expected, Object actual) {
        if (java.util.Objects.equals(expected, actual)) passed++;
        else failures.add(what + ": expected <" + expected + "> but was <" + actual + ">");
    }
}
