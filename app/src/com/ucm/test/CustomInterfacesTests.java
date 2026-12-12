package com.ucm.test;

import com.ucm.packed.InterfaceToml;
import com.ucm.toml.EditSession;
import com.ucm.toml.InterfaceLayers;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Interfaces from a server's packed cache (InterfaceToml) and its customs/interfaces
 * (InterfaceLayers.packed).
 *
 * <p>java -cp out;..\lib\* com.ucm.test.CustomInterfacesTests ["&lt;server folder&gt;"]
 *
 * <p>The optional check is the one that proves the codec: given a server folder, every interface in
 * its client cache is decoded, and every one the server could pack encodes back to the cache's own
 * bytes; and every file in its customs/interfaces opens in UCM's editor unchanged and encodes as
 * the server encodes it.
 */
public final class CustomInterfacesTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();
    private static final List<String> skipped = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        aComponentComesBackAsItsBytes();
        whatTheServerRefusesIsRefusedHereToo();
        modelsAndLinesAreReadForDrawing();
        aCrlfFileReadsItsFieldsAndKeepsItsEndings();
        customFilesWinByIdAndKeepTheirNames();
        realServer(args.length > 0 ? Path.of(args[0]) : null);

        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String s : skipped) System.out.println("  SKIP " + s);
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // --- hand-made components -------------------------------------------------------------

    private static final class If3 {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();

        If3(int type, int x, int y, int w, int h, int parent, boolean hidden) {
            b.write(0xFF);
            b.write(type);
            s(0);
            s(x);
            s(y);
            s(w);
            s(h);
            b.write(0);
            b.write(0);
            b.write(0);
            b.write(0);
            s(parent < 0 ? 0xFFFF : parent);
            b.write(hidden ? 1 : 0);
        }

        If3 s(int v) {
            b.write(v >> 8);
            b.write(v);
            return this;
        }

        If3 i(int v) {
            b.write(v >> 24);
            b.write(v >> 16);
            b.write(v >> 8);
            b.write(v);
            return this;
        }

        If3 u8(int v) {
            b.write(v);
            return this;
        }

        If3 str(String v) {
            b.writeBytes(v.getBytes(StandardCharsets.ISO_8859_1));
            b.write(0);
            return this;
        }

        /**
         * The common tail: click mask, op base, actions, drag, target verb, then [hooks] (18
         * listener slots) and no triggers.
         */
        byte[] tail(String[] actions, int clickScript) {
            u8(0).u8(0).u8(2); // click mask 2
            str("");
            u8(actions.length);
            for (String a : actions) str(a);
            u8(0).u8(0).u8(0);
            str("");
            for (int l = 0; l < 18; l++) {
                if (l == 11
                        && clickScript
                                > 0) { // on_click: script, the component itself, a number, a text
                    u8(4);
                    u8(0).i(clickScript);
                    u8(0).i(-2147483645);
                    u8(0).i(7);
                    u8(1).str("hi");
                } else {
                    u8(0);
                }
            }
            u8(0).u8(0).u8(0);
            return b.toByteArray();
        }
    }

    private static Map<Integer, byte[]> sample() {
        byte[] layer = new If3(0, 0, 0, 200, 100, -1, false).s(0).s(0).u8(0).tail(new String[0], 0);
        byte[] text =
                new If3(4, 5, -3, 100, 20, 0, true)
                        .s(495)
                        .str("Hello \"there\"")
                        .u8(0)
                        .u8(1)
                        .u8(0)
                        .u8(1)
                        .i(0xFFFFFF)
                        .tail(new String[] {"Select", "Info"}, 44);
        byte[] sprite =
                new If3(5, 10, 10, 36, 32, 0, false)
                        .i(40101)
                        .s(0)
                        .u8(0)
                        .u8(0)
                        .u8(1)
                        .i(3355443)
                        .u8(0)
                        .u8(0)
                        .tail(new String[0], 0);
        byte[] rect =
                new If3(3, 0, 0, 10, 10, 0, false).i(0x112233).u8(1).u8(128).tail(new String[0], 0);
        return Map.of(0, layer, 1, text, 2, sprite, 3, rect);
    }

    // --- cases ----------------------------------------------------------------------------

    private static void aComponentComesBackAsItsBytes() {
        Map<Integer, byte[]> files = sample();
        String toml = InterfaceToml.decode(900, files);
        Map<Integer, byte[]> again = InterfaceToml.encode(toml, 900);
        boolean same = again.size() == files.size();
        for (Map.Entry<Integer, byte[]> e : files.entrySet())
            same &= Arrays.equals(e.getValue(), again.get(e.getKey()));
        check(
                "Layer, Text, Sprite and Rectangle decode to TOML that encodes back to the same"
                        + " bytes",
                same);
        check(
                "the component's own id is written as id in a hook",
                toml.contains("on_click = \"44(id, 7, \\\"hi\\\")\""));
        check("and a hidden component says so", toml.contains("hidden = true"));
    }

    private static void whatTheServerRefusesIsRefusedHereToo() {
        String base = InterfaceToml.decode(900, sample());
        refused(
                "a gap in the component ids",
                base.replace("[3]", "[4]").replace("[3.", "[4."),
                "without gaps");
        refused(
                "two kinds on one component",
                base + "\n[3.cs2.Layer]\nscroll_width = 0\n",
                "exactly one");
        refused(
                "a field the server does not know",
                base.replace("[2.cs2.Sprite]", "[2.cs2.Sprite]\nmagic = 1"),
                "unknown field magic");
        refused(
                "a list over two lines",
                base.replace(
                        "actions = [\"Select\", \"Info\"]", "actions = [\"Select\",\n\"Info\"]"),
                "one line");
        refused("an old-style cs1 component", base.replace("[3.cs2]", "[3.cs1]"), "cs1");
    }

    private static void modelsAndLinesAreReadForDrawing() {
        If3 model = new If3(6, 0, 0, 50, 50, -1, false);
        model.i(13369).s(0).s(0).s(100).s(0).s(0).s(756).s(3453).u8(0).s(0);
        String toml = InterfaceToml.decode(901, Map.of(0, model.tail(new String[0], 0)));
        check(
                "a Model component is written in the dump's fields, for drawing",
                toml.contains("[0.cs2.Model]")
                        && toml.contains("id = 13369")
                        && toml.contains("zoom = 756")
                        && toml.contains("animation = 3453"));
        refused("and is not something the server packs", toml, "Model component");
    }

    /**
     * A file git checked out on Windows: CRLF throughout. Read as it was, every field came out
     * missing.
     */
    private static void aCrlfFileReadsItsFieldsAndKeepsItsEndings() {
        String crlf = InterfaceToml.decode(900, sample()).replace("\n", "\r\n");
        com.ucm.toml.TomlFile doc = com.ucm.toml.TomlFile.parse(crlf);
        same(
                "a CRLF file's fields read as numbers",
                200,
                com.ucm.toml.TomlFile.getInt(doc.block(0).text, 0, "", "width"));
        same(
                "and its sprite",
                40101,
                com.ucm.toml.TomlFile.getInt(doc.block(2).text, 2, ".cs2.Sprite", "sprite"));
        check("and it is written back byte for byte, CRLF kept", crlf.equals(doc.serialize()));
        doc.block(0).text = com.ucm.toml.TomlFile.setRaw(doc.block(0).text, 0, "", "width", "300");
        check(
                "an edit keeps every line CRLF",
                !doc.serialize().replace("\r\n", "").contains("\n")
                        && doc.serialize().contains("width = 300\r\n"));
    }

    private static void customFilesWinByIdAndKeepTheirNames() throws Exception {
        Path root = Files.createTempDirectory("ucm-ifaces");
        Path stock = root.resolve("view").resolve("0_jagex").resolve("interface");
        Path custom = root.resolve("customs").resolve("interfaces");
        Files.createDirectories(stock);
        Files.createDirectories(custom);
        String toml = InterfaceToml.decode(900, sample());
        Files.writeString(stock.resolve("5.toml"), toml);
        Files.writeString(stock.resolve("1103.toml"), toml);
        Files.writeString(custom.resolve("1103 drop-viewer.toml"), toml);
        InterfaceLayers layers =
                InterfaceLayers.packed(root.resolve("view").toFile(), custom.toFile());
        same(
                "the server's custom interface wins its id",
                InterfaceLayers.CUSTOMS,
                layers.layerOf("1103.toml"));
        same(
                "and is read from its own file",
                "1103 drop-viewer.toml",
                layers.fileFor("1103.toml").getName());
        same(
                "which is where it saves",
                "1103 drop-viewer.toml",
                layers.targetFor("1103.toml").getName());
        same("a game interface is the stock one", "0_jagex", layers.layerOf("5.toml"));
        same(
                "a new id saves as <id>.toml, which the server reads",
                custom.resolve("1104.toml").toFile(),
                layers.targetFor("1104.toml"));
        same(
                "the custom list is the server's",
                List.of("1103.toml"),
                layers.widgetNamesIn(InterfaceLayers.CUSTOMS));

        // The view is the cache the server built: its own interfaces are there too, beside the
        // game's.
        Files.writeString(stock.resolve("1101.toml"), toml);
        InterfaceLayers known =
                InterfaceLayers.packed(
                        root.resolve("view").toFile(), custom.toFile(), java.util.Set.of(5));
        same(
                "with the vanilla cache's ids, only the game's are vanilla",
                List.of("5.toml"),
                known.widgetNamesIn("0_jagex"));
        same(
                "an interface the server packs from its own files is the server's",
                InterfaceLayers.PACKED_ELSEWHERE,
                known.layerOf("1101.toml"));
        check(
                "and is marked as not saved here",
                known.packedElsewhere("1101.toml") && !known.packedElsewhere("1103.toml"));
        same(
                "it reads as the server built it",
                stock.resolve("1101.toml").toFile(),
                known.fileFor("1101.toml"));
        same("1103 is listed once, as custom", InterfaceLayers.CUSTOMS, known.layerOf("1103.toml"));
    }

    /** A real server: every client cache interface, and every customs/interfaces file. */
    private static void realServer(Path server) throws Exception {
        if (server == null) {
            skipped.add(
                    "no server folder given - interfaces not checked against a server's own cache");
            return;
        }
        int decoded = 0, packable = 0;
        List<String> bad = new ArrayList<>();
        try (com.ucm.cache.Js5Cache cache =
                com.ucm.cache.Js5Cache.open(server.resolve(".data/cache/client"))) {
            for (com.ucm.cache.Js5Cache.Group g : cache.table(3).groups.values()) {
                Map<Integer, byte[]> files = cache.files(3, g.id);
                String toml;
                try {
                    toml = InterfaceToml.decode(g.id, files);
                    decoded++;
                } catch (RuntimeException e) {
                    bad.add(g.id + ": " + e.getMessage());
                    continue;
                }
                Map<Integer, byte[]> again;
                try {
                    again = InterfaceToml.encode(toml, g.id);
                } catch (InterfaceToml.Refused e) {
                    continue;
                }
                packable++;
                for (Map.Entry<Integer, byte[]> e : files.entrySet()) {
                    if (!Arrays.equals(e.getValue(), again.get(e.getKey())))
                        bad.add(g.id + ":" + e.getKey() + " encodes differently");
                }
            }
        }
        same(
                "every interface of the server's client cache decodes ("
                        + decoded
                        + "), and the "
                        + packable
                        + " the server could pack encode back to its bytes",
                List.of(),
                bad);
        List<String> customs = new ArrayList<>();
        try (Stream<Path> s = Files.list(server.resolve("customs/interfaces"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".toml")).toList()) {
                EditSession session = EditSession.open(p.toFile());
                int id = Integer.parseInt(p.getFileName().toString().split("[ .]")[0]);
                try {
                    InterfaceToml.encode(session.doc().serialize(), id);
                    if (!session.roundTrips())
                        customs.add(p.getFileName() + " does not open unchanged");
                } catch (InterfaceToml.Refused e) {
                    customs.add(p.getFileName() + ": " + e.getMessage());
                }
            }
        }
        same(
                "every file in customs/interfaces opens in the editor unchanged and encodes as the"
                        + " server encodes it",
                List.of(),
                customs);
    }

    // --- helpers --------------------------------------------------------------------------

    private static void refused(String what, String toml, String says) {
        try {
            InterfaceToml.encode(toml, 900);
            failures.add(what + " - it encoded");
            System.out.println("  FAIL  " + what + " - it encoded");
        } catch (InterfaceToml.Refused e) {
            check(
                    what
                            + " is refused"
                            + (e.getMessage().contains(says) ? "" : " - said: " + e.getMessage()),
                    e.getMessage().contains(says));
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
