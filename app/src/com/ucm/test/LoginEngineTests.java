package com.ucm.test;

import com.ucm.cache.Container;
import com.ucm.engine.Json;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;

/**
 * The Login Screen Editor's engine side, spoken to the way the shell speaks to it, against a cache
 * and a client jar this suite makes and throws away.
 *
 * <p>The engine runs with a preferences node and a home folder of its own, so the saved layout and
 * the remembered jar land in them and are removed at the end. Nothing here can reach a real cache
 * or a real client.
 *
 * <p>Three of these hold the editor to something the Swing one got wrong:
 *
 * <ul>
 *   <li>Words with a double quote in them come back with it, instead of an apostrophe.
 *   <li>Reset layout remembers what is already in the client jar, so edited words it put back to
 *       their defaults are offered for applying again.
 *   <li>A change that changes nothing is not a step for Undo.
 * </ul>
 */
public final class LoginEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;

    private static final int LOGO = 0xC03020,
            BOX = 0x2050A0,
            BOX_PATCHED = 0x30A050,
            BUTTON = 0x808080;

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
        boolean ok = java.util.Objects.equals(expected, actual);
        check(what + (ok ? "" : " - expected " + expected + ", got " + actual), ok);
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ucm-login");
        Path toml = dir.resolve("data/cache/toml");
        byte[] background = makeCache(toml);
        String node = "ucm-login-test-" + ProcessHandle.current().pid();

        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb =
                new ProcessBuilder(
                        javaExe,
                        "-Djava.awt.headless=true",
                        "-Ducm.prefs.node=" + node,
                        "-Duser.home=" + dir.resolve("home"),
                        "-cp",
                        System.getProperty("java.class.path"),
                        "com.ucm.engine.Engine");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process engine = pb.start();
        BufferedReader from =
                new BufferedReader(
                        new InputStreamReader(engine.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter to =
                new BufferedWriter(
                        new OutputStreamWriter(engine.getOutputStream(), StandardCharsets.UTF_8));
        try {
            from.readLine(); // ready
            run(from, to, dir, toml, background);
        } finally {
            to.close();
            engine.waitFor(10, TimeUnit.SECONDS);
            java.util.prefs.Preferences.userRoot().node(node).removeNode();
            try (Stream<Path> all = Files.walk(dir)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    @SuppressWarnings("unchecked")
    private static void run(
            BufferedReader from, BufferedWriter to, Path dir, Path toml, byte[] backgroundJpeg)
            throws Exception {
        Map<String, Object> none = result(ask(from, to, "login.open", Map.of()));
        check(
                "with no cache set, the screen says so rather than failing",
                Boolean.FALSE.equals(none.get("hasCache")));
        check(
                "and an edit is refused with a reason",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                num(none, "version"),
                                                "op",
                                                "move",
                                                "key",
                                                "LOGO:0",
                                                "x",
                                                1,
                                                "y",
                                                1)))
                        .contains("No cache set"));

        Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
        settings.put("cache", toml.toString());
        settings.putIfAbsent("worlds", List.of());
        ask(from, to, "settings.save", settings);

        Map<String, Object> doc = result(ask(from, to, "login.open", Map.of()));
        check(
                "a cache set in Settings is read on the next open",
                Boolean.TRUE.equals(doc.get("hasCache")));
        same(
                "the background is the cache's, at its own size",
                List.of(383L, 503L),
                doc.get("background"));
        same(
                "every piece the client draws is listed, the second button included",
                23,
                Json.list(doc, "pieces").size());
        same("the ones this cache has are counted", 9L, num(doc, "have"));
        same("only a patch that differs from stock counts as patched", 1L, num(doc, "patched"));
        check(
                "the layout is kept in the engine's home, not beside the cache",
                String.valueOf(doc.get("store")).startsWith(dir.resolve("home").toString()));
        Map<String, Object> box = piece(doc, "TITLEBOX:0");
        same(
                "the box is seeded centred",
                List.of(352L, 168L),
                List.of(num(box, "x"), num(box, "y")));
        same("the box's artwork comes from the patch layer", "1_patches", box.get("layer"));
        same(
                "the right-hand button is seeded beside its twin",
                List.of(541L, 271L),
                List.of(
                        num(piece(doc, "TITLEBUTTON:1"), "x"),
                        num(piece(doc, "TITLEBUTTON:1"), "y")));
        Map<String, Object> welcome = piece(doc, "TEXT_WELCOME:0");
        same(
                "text is measured in the cache's own font",
                List.of(120L, 12L),
                List.of(num(welcome, "w"), num(welcome, "h")));
        check(
                "a sprite this cache does not have is missing and hidden",
                Boolean.TRUE.equals(piece(doc, "MUTE:0").get("missing"))
                        && Boolean.FALSE.equals(piece(doc, "MUTE:0").get("shown")));

        Map<String, Object> images = result(ask(from, to, "login.images", Map.of()));
        check(
                "the background comes as a picture",
                String.valueOf(images.get("background")).startsWith("data:image/png;base64,"));
        same(
                "each sprite is sent once, however often it is placed",
                3,
                Json.obj(images, "sprites").size());
        List<Object> fonts = (List<Object>) ask(from, to, "login.fonts", Map.of()).get("result");
        check(
                "the fonts this cache has are sent to draw with",
                fonts.stream()
                                .filter(f ->
                                        Boolean.TRUE.equals(
                                                ((Map<String, Object>) f).get("available")))
                                .count()
                        == 2);

        // --- the layout, and Undo -------------------------------------------------------
        doc = edit(from, to, doc, Map.of("op", "move", "key", "TITLEBOX:0", "x", 10, "y", 20));
        box = piece(doc, "TITLEBOX:0");
        check(
                "a move lands, and is marked as a person's",
                num(box, "x") == 10
                        && num(box, "y") == 20
                        && Boolean.TRUE.equals(box.get("moved")));
        check(
                "and is saved as it is made",
                Files.readString(Path.of(String.valueOf(doc.get("store"))))
                        .contains("TITLEBOX:0 = [10, 20, true, true]"));
        long before = num(doc, "version");
        doc = edit(from, to, doc, Map.of("op", "move", "key", "TITLEBOX:0", "x", 10, "y", 20));
        same("a move to where it already is changes nothing", before, num(doc, "version"));
        doc = result(ask(from, to, "login.undo", Map.of()));
        same(
                "so Undo takes back the real move, not a no-op",
                352L,
                num(piece(doc, "TITLEBOX:0"), "x"));
        check(
                "and the undone position is saved too",
                Files.readString(Path.of(String.valueOf(doc.get("store"))))
                        .contains("TITLEBOX:0 = [352, 168, true, false]"));
        doc = result(ask(from, to, "login.redo", Map.of()));
        same("Redo puts it back", 10L, num(piece(doc, "TITLEBOX:0"), "x"));
        check(
                "an edit against an older version is refused",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                before - 1,
                                                "op",
                                                "move",
                                                "key",
                                                "TITLEBOX:0",
                                                "x",
                                                0,
                                                "y",
                                                0)))
                        .contains("changed underneath"));

        doc = edit(from, to, doc, Map.of("op", "shown", "key", "RUNES:0", "shown", false));
        check(
                "a piece the cache lacks cannot be shown",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                num(doc, "version"),
                                                "op",
                                                "shown",
                                                "key",
                                                "MUTE:0",
                                                "shown",
                                                true)))
                        .contains("not in this cache"));

        // --- words ------------------------------------------------------------------------
        String quoted = "Welcome to \"Gielinor\"";
        doc = edit(from, to, doc, Map.of("op", "text", "key", "TEXT_WELCOME:0", "text", quoted));
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of("op", "colour", "key", "TEXT_WELCOME:0", "colour", "ff0000"));
        doc = result(ask(from, to, "login.open", Map.of("reload", true)));
        welcome = piece(doc, "TEXT_WELCOME:0");
        same(
                "words keep their double quotes through a save and a fresh read",
                quoted,
                welcome.get("text"));
        same(
                "a changed colour travels as a tag on the words",
                "<col=ff0000>" + quoted + "</col>",
                welcome.get("clientText"));
        check(
                "and the line is waiting to be applied",
                Boolean.TRUE.equals(welcome.get("pending")) && num(doc, "pending") == 1);
        check(
                "a line break is refused, since the screen draws one line",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                num(doc, "version"),
                                                "op",
                                                "text",
                                                "key",
                                                "TEXT_WELCOME:0",
                                                "text",
                                                "a\nb")))
                        .contains("one line"));
        check(
                "a font the client does not have is refused",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                num(doc, "version"),
                                                "op",
                                                "font",
                                                "key",
                                                "TEXT_EXISTING_USER:0",
                                                "font",
                                                123)))
                        .contains("four fonts"));
        doc = edit(from, to, doc, Map.of("op", "font", "key", "TEXT_EXISTING_USER:0", "font", 494));
        same(
                "a font change is measured in the new font",
                10L,
                num(piece(doc, "TEXT_EXISTING_USER:0"), "h"));
        check(
                "a picture has no words to edit",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.edit",
                                        Map.of(
                                                "version",
                                                num(doc, "version"),
                                                "op",
                                                "text",
                                                "key",
                                                "LOGO:0",
                                                "text",
                                                "x")))
                        .contains("not words"));
        doc = edit(from, to, doc, Map.of("op", "move", "key", "TEXT_WELCOME:0", "x", 5, "y", 238));
        doc = edit(from, to, doc, Map.of("op", "centre", "key", "TEXT_WELCOME:0"));
        welcome = piece(doc, "TEXT_WELCOME:0");
        same(
                "Centre horizontally measures the edited words",
                (765 - num(welcome, "w")) / 2,
                num(welcome, "x"));

        // --- the client jar ---------------------------------------------------------------
        doc =
                edit(
                        from,
                        to,
                        doc,
                        Map.of("op", "text", "key", "TEXT_NEW_USER:0", "text", "Sign up"));
        doc = edit(from, to, doc, Map.of("op", "text", "key", "TEXT_WORLD:0", "text", "World 2"));
        Path jar = dir.resolve("client/lib/injected.jar");
        Files.createDirectories(jar.getParent());
        writeJar(
                jar,
                Map.of(
                        "a.class",
                        classWith("Welcome to RuneScape", "New User", "login"),
                        "b.class",
                        classWith("New User")));
        byte[] jarBefore = Files.readAllBytes(jar);
        same(
                "three lines are waiting",
                3L,
                num(result(ask(from, to, "login.clientJar", Map.of())), "pending"));
        Path notJar = dir.resolve("notes.txt");
        Files.writeString(notJar, "hello");
        check(
                "a file that is not a client jar is refused",
                error(ask(from, to, "login.scan", Map.of("jar", notJar.toString())))
                        .contains("does not look like a client jar"));
        Map<String, Object> plan =
                result(ask(from, to, "login.scan", Map.of("jar", jar.toString())));
        List<Object> lines = Json.list(plan, "lines");
        same(
                "the plan says what happens to each line",
                List.of("change", "ambiguous", "missing"),
                lines.stream().map(l -> ((Map<String, Object>) l).get("state")).toList());
        same("and how many are safe to change", 1L, num(plan, "safe"));
        check(
                "scanning writes nothing",
                java.util.Arrays.equals(jarBefore, Files.readAllBytes(jar)));
        check(
                "applying against a plan that is out of date is refused",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.apply",
                                        Map.of(
                                                "jar",
                                                jar.toString(),
                                                "version",
                                                num(plan, "version") - 1)))
                        .contains("changed since"));
        Map<String, Object> applied =
                result(
                        ask(
                                from,
                                to,
                                "login.apply",
                                Map.of("jar", jar.toString(), "version", num(plan, "version"))));
        same("only the safe line is written", 1L, num(applied, "changed"));
        check(
                "the original jar is kept beside it",
                applied.get("backup") != null
                        && java.util.Arrays.equals(
                                jarBefore,
                                Files.readAllBytes(
                                        Path.of(String.valueOf(applied.get("backup"))))));
        byte[] a = entry(jar, "a.class");
        check(
                "the jar now says the new words, tag and quotes included",
                contains(a, "<col=ff0000>" + quoted + "</col>")
                        && !contains(a, "Welcome to RuneScape"));
        check(
                "the line found twice is left alone",
                contains(a, "New User") && contains(entry(jar, "b.class"), "New User"));
        doc = Json.obj(applied, "document");
        check(
                "the applied line is no longer pending, the skipped ones still are",
                Boolean.FALSE.equals(piece(doc, "TEXT_WELCOME:0").get("pending"))
                        && num(doc, "pending") == 2);

        // --- reset --------------------------------------------------------------------------
        Map<String, Object> reset = result(ask(from, to, "login.reset", Map.of()));
        doc = Json.obj(reset, "document");
        welcome = piece(doc, "TEXT_WELCOME:0");
        same(
                "Reset layout puts the words back to the client's defaults",
                "Welcome to RuneScape",
                welcome.get("text"));
        same(
                "but remembers what the jar now says",
                "<col=ff0000>" + quoted + "</col>",
                welcome.get("inClient"));
        check("so putting the jar back is offered", Boolean.TRUE.equals(welcome.get("pending")));
        same("and positions go back to the seeds", 352L, num(piece(doc, "TITLEBOX:0"), "x"));
        doc = result(ask(from, to, "login.undo", Map.of()));
        same("Reset can be undone", quoted, piece(doc, "TEXT_WELCOME:0").get("text"));
        same("with the box back where it was moved", 10L, num(piece(doc, "TITLEBOX:0"), "x"));

        // --- export, and a reference screenshot ---------------------------------------------
        doc = edit(from, to, doc, Map.of("op", "move", "key", "LOGO:0", "x", 100, "y", 30));
        Path out = dir.resolve("shot");
        Map<String, Object> exported =
                result(ask(from, to, "login.export", Map.of("path", out.toString())));
        BufferedImage png = ImageIO.read(Path.of(String.valueOf(exported.get("file"))).toFile());
        check(
                "export adds the extension and writes the whole screen",
                png != null && png.getWidth() == 765 && png.getHeight() == 503);
        same("with the pieces drawn where they are", LOGO, png.getRGB(110, 35) & 0xFFFFFF);

        BufferedImage bg = ImageIO.read(new ByteArrayInputStream(backgroundJpeg));
        BufferedImage shot = blocks(900, 640, 7);
        Graphics2D g = shot.createGraphics();
        g.translate(37, 51);
        g.drawImage(bg, 0, 0, null);
        g.drawImage(bg, 383 - 1 + 383, 0, 383 - 1, 503, 0, 0, 383, 503, null);
        g.dispose();
        Path shotFile = dir.resolve("client.png");
        ImageIO.write(shot, "png", shotFile.toFile());
        Map<String, Object> ref =
                result(ask(from, to, "login.reference", Map.of("path", shotFile.toString())));
        same(
                "a screenshot is lined up by its background",
                List.of(37L, 51L),
                List.of(num(ref, "offsetX"), num(ref, "offsetY")));
        check(
                "and the part that is the screen comes back",
                String.valueOf(ref.get("image")).startsWith("data:image/png;base64,"));
        Path small = dir.resolve("small.png");
        ImageIO.write(blocks(400, 300, 3), "png", small.toFile());
        check(
                "a screenshot too small to hold the screen is refused",
                error(ask(from, to, "login.reference", Map.of("path", small.toString())))
                        .contains("smaller than"));
        Path other = dir.resolve("other.png");
        ImageIO.write(blocks(900, 640, 11), "png", other.toFile());
        check(
                "one that is not of the login screen is refused, not drawn",
                error(ask(from, to, "login.reference", Map.of("path", other.toString())))
                        .contains("Could not find"));

        // --- replacing artwork ------------------------------------------------------------------
        Path stockLogo = toml.resolve("0_jagex/sprite/498/0.png");
        byte[] stockBytes = Files.readAllBytes(stockLogo);
        Path newLogo = dir.resolve("logo.png");
        ImageIO.write(solid(50, 24, 0x00FF00), "png", newLogo.toFile());
        Map<String, Object> ask1 =
                result(
                        ask(
                                from,
                                to,
                                "login.replaceSprite",
                                Map.of("key", "LOGO:0", "path", newLogo.toString())));
        check(
                "replacing a sprite asks first, naming the sprite and the layer",
                String.valueOf(ask1.get("confirm")).contains("sprite 498")
                        && String.valueOf(ask1.get("confirm")).contains("1_patches")
                        && String.valueOf(ask1.get("confirm")).contains("50 × 24"));
        check(
                "and writes nothing until told to",
                !Files.exists(toml.resolve("1_patches/sprite/498")));
        Map<String, Object> done =
                result(
                        ask(
                                from,
                                to,
                                "login.replaceSprite",
                                Map.of(
                                        "key",
                                        "LOGO:0",
                                        "path",
                                        newLogo.toString(),
                                        "confirmed",
                                        true)));
        doc = Json.obj(done, "document");
        Map<String, Object> logo = piece(doc, "LOGO:0");
        check(
                "the new picture is read back from the patch layer",
                num(logo, "w") == 50
                        && "1_patches".equals(logo.get("layer"))
                        && Boolean.TRUE.equals(logo.get("overridden")));
        check(
                "the stock copy is untouched",
                java.util.Arrays.equals(stockBytes, Files.readAllBytes(stockLogo)));
        same(
                "its place on the screen survives the re-read",
                List.of(100L, 30L),
                List.of(num(logo, "x"), num(logo, "y")));
        ImageIO.write(solid(50, 24, 0x0000FF), "png", newLogo.toFile());
        done =
                result(
                        ask(
                                from,
                                to,
                                "login.replaceSprite",
                                Map.of(
                                        "key",
                                        "LOGO:0",
                                        "path",
                                        newLogo.toString(),
                                        "confirmed",
                                        true)));
        check(
                "replacing it again keeps the one it replaced",
                String.valueOf(done.get("message")).contains("previous kept as"));
        check(
                "a text piece has no sprite to replace",
                error(
                                ask(
                                        from,
                                        to,
                                        "login.replaceSprite",
                                        Map.of(
                                                "key",
                                                "TEXT_WELCOME:0",
                                                "path",
                                                newLogo.toString())))
                        .contains("not a sprite"));

        Path newBg = dir.resolve("bg.png");
        ImageIO.write(solid(383, 503, 0xE0C020), "png", newBg.toFile());
        byte[] stockBg = Files.readAllBytes(toml.resolve("0_jagex/binary/10/0.bin"));
        Map<String, Object> ask2 =
                result(ask(from, to, "login.replaceBackground", Map.of("path", newBg.toString())));
        check(
                "replacing the background warns that it is mirrored",
                String.valueOf(ask2.get("confirm")).contains("mirrored")
                        && !String.valueOf(ask2.get("confirm")).contains("expects 383"));
        result(
                ask(
                        from,
                        to,
                        "login.replaceBackground",
                        Map.of("path", newBg.toString(), "confirmed", true)));
        check(
                "the new background goes into the patch layer",
                Files.isRegularFile(toml.resolve("1_patches/binary/10/0.bin"))
                        && java.util.Arrays.equals(
                                stockBg,
                                Files.readAllBytes(toml.resolve("0_jagex/binary/10/0.bin"))));
        images = result(ask(from, to, "login.images", Map.of()));
        BufferedImage newRead = decode(String.valueOf(images.get("background")));
        int px = newRead.getRGB(100, 100);
        check(
                "and it is what the editor reads back",
                Math.abs(((px >> 16) & 0xFF) - 0xE0) < 12
                        && Math.abs(((px >> 8) & 0xFF) - 0xC0) < 12
                        && Math.abs((px & 0xFF) - 0x20) < 12);
        Path wrongSize = dir.resolve("wide.png");
        ImageIO.write(solid(500, 503, 0), "png", wrongSize.toFile());
        check(
                "a background of the wrong size is warned about",
                String.valueOf(
                                result(
                                                ask(
                                                        from,
                                                        to,
                                                        "login.replaceBackground",
                                                        Map.of("path", wrongSize.toString())))
                                        .get("confirm"))
                        .contains("expects 383"));
    }

    // --- the cache ------------------------------------------------------------------------------

    /**
     * Writes a two-layer cache with three sprites, two fonts and a background. Returns the
     * background jpeg.
     */
    private static byte[] makeCache(Path toml) throws Exception {
        Path stock = toml.resolve("0_jagex");
        Files.createDirectories(toml.resolve("1_patches"));
        sprite(stock, 498, "logo", solid(40, 20, LOGO));
        sprite(stock, 499, "titlebox", solid(60, 30, BOX));
        sprite(toml.resolve("1_patches"), 499, "titlebox", solid(60, 30, BOX_PATCHED));
        sprite(stock, 500, "titlebutton", solid(20, 10, BUTTON));
        font(stock, 496, "b12_full", 12);
        font(stock, 494, "p11_full", 10);

        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        ImageIO.write(blocks(383, 503, 1), "jpg", jpg);
        archive(stock.resolve("binary/10"), 0, Container.hash("title.jpg"), jpg.toByteArray());
        return jpg.toByteArray();
    }

    private static void sprite(Path layer, int id, String name, BufferedImage img)
            throws Exception {
        Path d = layer.resolve("sprite/" + id);
        Files.createDirectories(d);
        ImageIO.write(img, "png", d.resolve("0.png").toFile());
        Files.writeString(
                d.resolve("meta.toml"),
                "id = "
                        + id
                        + "\nname = "
                        + Container.hash(name)
                        + "\nsize = ["
                        + img.getWidth()
                        + ", "
                        + img.getHeight()
                        + "]\nsprites = [\n    [0, [0, 0]],\n]\n");
    }

    /** A font: a few glyphs, their offsets, and an advance of 6 for every character. */
    private static void font(Path layer, int id, String name, int height) throws Exception {
        Path d = layer.resolve("sprite/" + id);
        Files.createDirectories(d);
        StringBuilder meta =
                new StringBuilder(
                        "id = "
                                + id
                                + "\nname = "
                                + Container.hash(name)
                                + "\nsize = [6, "
                                + height
                                + "]\nsprites = [\n");
        for (char c : "AWe".toCharArray()) {
            ImageIO.write(solid(5, 8, 0xFFFFFF), "png", d.resolve((int) c + ".png").toFile());
            meta.append("    [").append((int) c).append(", [0, 2]],\n");
        }
        Files.writeString(d.resolve("meta.toml"), meta.append("]\n").toString());
        byte[] advance = new byte[256];
        java.util.Arrays.fill(advance, (byte) 6);
        archive(layer.resolve("binary/13"), id, 0, advance);
    }

    /** An uncompressed single-file archive and its sidecar. */
    private static void archive(Path index, int id, int nameHash, byte[] file) throws Exception {
        Files.createDirectories(index);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeByte(0);
        d.writeInt(file.length);
        d.write(file);
        Files.write(index.resolve(id + ".bin"), b.toByteArray());
        Files.writeString(
                index.resolve(id + ".meta"),
                "crc = 0\n\n[meta]\nid = "
                        + id
                        + "\nname_hash = "
                        + nameHash
                        + "\nrevision = 1\n\n[[files]]\nid = 0\n");
    }

    // --- the client
    // ---------------------------------------------------------------------------------

    /** The smallest class file the patcher reads: a header and a pool of strings. */
    private static byte[] classWith(String... strings) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52);
        d.writeShort(strings.length + 1);
        for (String s : strings) {
            d.writeByte(1);
            d.writeUTF(s);
        }
        for (int i = 0; i < 7; i++) d.writeShort(0); // flags, this, super, and no members
        return b.toByteArray();
    }

    private static void writeJar(Path jar, Map<String, byte[]> entries) throws Exception {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, byte[]> e : new java.util.TreeMap<>(entries).entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue());
                out.closeEntry();
            }
        }
    }

    private static byte[] entry(Path jar, String name) throws Exception {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getInputStream(zip.getEntry(name)).readAllBytes();
        }
    }

    private static boolean contains(byte[] data, String text) {
        byte[] want = text.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i + want.length <= data.length; i++) {
            for (int j = 0; j < want.length; j++) if (data[i + j] != want[j]) continue outer;
            return true;
        }
        return false;
    }

    // --- pictures
    // ---------------------------------------------------------------------------------------

    private static BufferedImage solid(int w, int h, int rgb) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(rgb));
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }

    /**
     * Blocks of colour on the jpeg grid, so a jpeg keeps them and a search has something to find.
     */
    private static BufferedImage blocks(int w, int h, long seed) {
        Random r = new Random(seed);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        for (int y = 0; y < h; y += 16) {
            for (int x = 0; x < w; x += 16) {
                g.setColor(new Color(r.nextInt(0xFFFFFF)));
                g.fillRect(x, y, 16, 16);
            }
        }
        g.dispose();
        return img;
    }

    private static BufferedImage decode(String dataUri) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(dataUri.substring(dataUri.indexOf(',') + 1));
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    // --- talking to the engine
    // ------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> piece(Map<String, Object> doc, String key) {
        for (Object o : Json.list(doc, "pieces")) {
            Map<String, Object> p = (Map<String, Object>) o;
            if (key.equals(p.get("key"))) return p;
        }
        return Map.of();
    }

    private static Map<String, Object> edit(
            BufferedReader from,
            BufferedWriter to,
            Map<String, Object> doc,
            Map<String, Object> change)
            throws Exception {
        Map<String, Object> p = new java.util.LinkedHashMap<>(change);
        p.put("version", num(doc, "version"));
        return result(ask(from, to, "login.edit", p));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Map<String, Object> reply) {
        if (Json.str(reply, "error") != null) throw new AssertionError(Json.str(reply, "error"));
        return (Map<String, Object>) reply.get("result");
    }

    private static String error(Map<String, Object> reply) {
        return String.valueOf(Json.str(reply, "error"));
    }

    private static long num(Map<String, Object> m, String key) {
        Object o = m.get(key);
        return o instanceof Number n ? n.longValue() : Long.MIN_VALUE;
    }

    /** A reply by id; events the engine sends in between are skipped. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> ask(
            BufferedReader from, BufferedWriter to, String method, Map<String, Object> params)
            throws Exception {
        int id = nextId++;
        to.write(Json.write(Map.of("id", id, "method", method, "params", params)) + "\n");
        to.flush();
        while (true) {
            String line = from.readLine();
            if (line == null) throw new AssertionError("the engine went away during " + method);
            Map<String, Object> got = (Map<String, Object>) Json.parse(line);
            if (got.get("event") != null) continue;
            return got;
        }
    }
}
