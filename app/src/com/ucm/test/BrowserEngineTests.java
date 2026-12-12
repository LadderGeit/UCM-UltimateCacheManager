package com.ucm.test;

import com.ucm.engine.Json;
import com.ucm.model.ModelEncoder;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.render.Models3D;
import com.ucm.render.Raster;
import com.ucm.render.Surface3D;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

/**
 * The Browser's engine side, spoken to the way the shell speaks to it, against a cache this suite
 * makes and throws away: objects, an npc, an item and a sprite, over two models it encodes itself.
 *
 * <p>It also holds {@link Models3D#lit} to {@link Models3D#draw}: the lit model the Browser sends,
 * rasterised the way {@code draw} rasterises, has to come out the same picture to the pixel - it is
 * the Swing preview's lighting, moved to the graphics card, and nothing else.
 */
public final class BrowserEngineTests {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static int nextId = 1;
    private static final List<Map<String, Object>> events = new ArrayList<>();

    private static final short BLUE = 0x2A6B, RED = 0x6D40, GREEN = 0x0C50;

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
        Path dir = Files.createTempDirectory("ucm-browser");
        Path toml = dir.resolve("data/cache/toml");
        makeCache(toml);
        Path other = dir.resolve("other/data/cache/toml");
        Files.createDirectories(other.resolve("0_jagex/object"));
        Files.writeString(other.resolve("0_jagex/object/7.toml"), "id = 7\nname = \"Elsewhere\"\n");
        String node = "ucm-browser-test-" + ProcessHandle.current().pid();

        lightingMatchesTheRenderer();
        posesAsTheClientPoses(toml);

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
            run(from, to, dir, toml, other);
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
    private static void run(BufferedReader from, BufferedWriter to, Path dir, Path toml, Path other)
            throws Exception {
        check(
                "with no cache set, the Browser says so",
                Boolean.FALSE.equals(
                        result(ask(from, to, "browser.state", Map.of())).get("hasCache")));
        check(
                "and listing is refused with a reason",
                error(ask(from, to, "browser.list", Map.of("kind", "OBJECTS")))
                        .contains("No cache set"));

        useCache(from, to, toml);
        Map<String, Object> st = result(ask(from, to, "browser.state", Map.of()));
        check("a cache set in Settings is followed", Boolean.TRUE.equals(st.get("hasCache")));
        same("it opens on objects the first time", "OBJECTS", st.get("kind"));

        Map<String, Object> list = result(ask(from, to, "browser.list", Map.of("kind", "OBJECTS")));
        same(
                "the ids come at once, patch-only ones included",
                List.of(1L, 2L, 3L, 4L),
                Json.list(list, "ids"));
        check(
                "the names are read behind them the first time",
                Boolean.TRUE.equals(list.get("indexing")) && list.get("names") == null);
        list = namesOf(from, to, "OBJECTS");
        same(
                "then the names arrive, in step with the ids",
                List.of("Test crate", "Mud patch", "", "Patched chest"),
                Json.list(list, "names"));
        check(
                "and the engine said when they were there",
                events.stream().anyMatch(e -> "browser.names".equals(e.get("event"))));
        check(
                "the index is kept on disk for next time, in the engine's home",
                Files.walk(dir.resolve("home")).anyMatch(p -> p.toString().contains("objects")));

        Map<String, Object> npcs = namesOf(from, to, "NPCS");
        same("npcs are listed the same way", List.of("Test guard"), Json.list(npcs, "names"));
        same(
                "the list shown last is the one to open on",
                "NPCS",
                result(ask(from, to, "browser.state", Map.of())).get("kind"));
        Map<String, Object> sprites =
                result(ask(from, to, "browser.list", Map.of("kind", "SPRITES")));
        check(
                "sprites list by id, with no names to read",
                Json.list(sprites, "ids").contains(5L)
                        && sprites.get("names") == null
                        && Boolean.FALSE.equals(sprites.get("indexing")));
        check(
                "a kind it does not know is refused",
                error(ask(from, to, "browser.list", Map.of("kind", "SHOPS")))
                        .contains("not SHOPS"));

        // --- what one entry is ------------------------------------------------------------
        Map<String, Object> crate = detail(from, to, "OBJECTS", 1);
        same("an object is named", "Test crate", crate.get("title"));
        same("its models are listed", List.of(100L), Json.list(crate, "models"));
        same("its actions, without the empty ones", List.of("Search"), Json.list(crate, "actions"));
        same("its recolours are counted", 1L, num(crate, "recolours"));
        check(
                "and where it is read from",
                "0_jagex".equals(crate.get("layer"))
                        && String.valueOf(crate.get("path")).endsWith("1.toml"));
        same(
                "a patch-only object is read from the patch layer",
                "1_patches",
                detail(from, to, "OBJECTS", 4).get("layer"));
        Map<String, Object> unnamed = detail(from, to, "OBJECTS", 3);
        check(
                "an unnamed one says so",
                "(unnamed)".equals(unnamed.get("title"))
                        && Boolean.FALSE.equals(unnamed.get("named")));
        Map<String, Object> guard = detail(from, to, "NPCS", 1);
        same("an npc has its combat level", 21L, num(guard, "combatLevel"));
        same("its idle animation", 900L, num(guard, "animation"));
        same(
                "and its scale, width, height, depth, when it is not life size",
                List.of(64L, 128L, 64L),
                Json.list(guard, "scale"));
        Map<String, Object> chest = detail(from, to, "OBJECTS", 4);
        same(
                "an object's model_size is read as width, height, depth",
                List.of(128L, 256L, 128L),
                Json.list(chest, "scale"));
        check("and its reflection is said", Boolean.TRUE.equals(chest.get("mirrored")));
        Map<String, Object> gem = detail(from, to, "ITEMS", 10);
        check(
                "an item has no size or models to misreport",
                "Test gem".equals(gem.get("title"))
                        && !gem.containsKey("size")
                        && !gem.containsKey("models"));
        same(
                "a sprite has its size",
                List.of(12L, 8L),
                Json.list(detail(from, to, "SPRITES", 5), "size"));

        // --- pictures ---------------------------------------------------------------------
        Map<String, Object> shot = preview(from, to, "OBJECTS", 1, 300, 300);
        same("an object is sent as a lit model", "model", shot.get("type"));
        Map<String, Object> model = Json.obj(shot, "model");
        same("every face of it", 6L, num(model, "faces"));
        int[] hueSat = ints(String.valueOf(model.get("hueSat")));
        check(
                "with the definition's recolour applied",
                hueSat[1] == (GREEN & 0xFF80) && hueSat[0] == (BLUE & 0xFF80));
        // Flat shading is not checked here: the encoder only writes a face's
        // flat flag for a textured model, so this one loses it on the way to
        // disk. lightingMatchesTheRenderer covers it on the model as built.
        float[] shade = floats(String.valueOf(model.get("shade")));
        boolean lit = true;
        short[] colours = {BLUE, GREEN, BLUE, GREEN, BLUE, BLUE}; // face 1 and 3 recoloured
        for (int f = 0; f < 6; f++) {
            int base = colours[f] & 0x7F;
            for (int j = 0; j < 3; j++) {
                float s = shade[f * 3 + j];
                lit &= s >= base * 0.55f - 0.01f && s <= base + 0.01f;
            }
        }
        check(
                "each corner is the colour's own lightness, lit between the ambient floor and full",
                lit);
        same(
                "the part-transparent face keeps its transparency",
                120,
                ints(String.valueOf(model.get("clear")))[1]);
        check("a solid model is not a decal", Boolean.FALSE.equals(model.get("decal")));
        check(
                "a model with no height is a decal",
                Boolean.TRUE.equals(
                        Json.obj(preview(from, to, "OBJECTS", 2, 300, 300), "model").get("decal")));
        same(
                "a definition with no models has nothing to show",
                "none",
                preview(from, to, "OBJECTS", 3, 300, 300).get("type"));
        Map<String, Object> guardShot = preview(from, to, "NPCS", 1, 300, 300);
        same(
                "an npc's preview names the animation it is posed in",
                900L,
                num(guardShot, "animation"));
        // This model went through the encoder, which does not keep vertex
        // groups, so there is nothing to pose - and it says so rather than pretend.
        check("and says whether it could be", Boolean.FALSE.equals(guardShot.get("posed")));
        float[] guardAt = floats(String.valueOf(Json.obj(guardShot, "model").get("positions")));
        check(
                "an npc is drawn at its own proportions: half as wide, as tall",
                extent(guardAt, 0) == 60 && extent(guardAt, 1) == 110);
        Map<String, Object> chestModel =
                Json.obj(preview(from, to, "OBJECTS", 4, 300, 300), "model");
        float[] chestAt = floats(String.valueOf(chestModel.get("positions")));
        check(
                "an object at its model_size: twice as tall",
                extent(chestAt, 1) == 220 && extent(chestAt, 0) == 120);
        check("and reflected", Boolean.TRUE.equals(chestModel.get("mirrored")));
        // An item is the model its icon is drawn from, as the Item Manager's view takes it.
        Map<String, Object> gemShot = preview(from, to, "ITEMS", 10, 300, 300);
        same("an item is sent as the model its icon is drawn from", "item", gemShot.get("type"));
        Map<String, Object> gemMesh = Json.obj(gemShot, "mesh");
        check(
                "every face of it, for the item view to light",
                num(gemMesh, "faceCount") == 6
                        && num(gemMesh, "vertexCount") == 5
                        && gemMesh.get("vertices") != null
                        && gemMesh.get("normals") != null);
        same(
                "with the icon's own framing, so it opens looking like the icon",
                900L,
                num(gemMesh, "zoom2d"));
        Map<String, Object> tables = result(ask(from, to, "browser.itemTables", Map.of()));
        check(
                "and the client's colour and sine tables to draw it with",
                Base64.getDecoder().decode(String.valueOf(tables.get("palette"))).length
                                == 65536 * 4
                        && Base64.getDecoder().decode(String.valueOf(tables.get("sine"))).length
                                == 2048 * 4);
        Map<String, Object> sprite = preview(from, to, "SPRITES", 5, 300, 300);
        check(
                "a sprite is itself, at its own size",
                "sprite".equals(sprite.get("type"))
                        && num(sprite, "w") == 12
                        && num(sprite, "h") == 8);
        String palette =
                String.valueOf(result(ask(from, to, "browser.palette", Map.of())).get("palette"));
        same(
                "the palette is all 65,536 colours",
                65536 * 4,
                Base64.getDecoder().decode(palette).length);

        // --- another cache --------------------------------------------------------------------
        useCache(from, to, other);
        same(
                "pointed at another cache, it lists that one",
                List.of(7L),
                Json.list(result(ask(from, to, "browser.list", Map.of("kind", "OBJECTS"))), "ids"));
        same(
                "with that cache's names",
                List.of("Elsewhere"),
                Json.list(namesOf(from, to, "OBJECTS"), "names"));
    }

    /**
     * The first frame of a sequence, read and applied as the client applies it: a skeleton whose
     * second transform moves vertex group 1, and a frame that moves it 20 along x. The origin
     * before it is left out of the frame, as the client leaves it out, and put back.
     */
    private static void posesAsTheClientPoses(Path toml) throws Exception {
        ModelDefinition m = pyramid();
        m.packedVertexGroups = new int[] {0, 0, 0, 0, 1}; // the apex moves
        check(
                "a model is posed in the first frame of its sequence",
                com.ucm.model.Poses.pose(m, toml, 900));
        same(
                "and the frame moves the vertices its skeleton says",
                List.of(20, -110, 0),
                List.of(m.vertexX[4], m.vertexY[4], m.vertexZ[4]));
        same("and nothing else", -60, m.vertexX[0]);
        ModelDefinition bare = pyramid();
        check(
                "a model with no vertex groups is left as it is",
                !com.ucm.model.Poses.pose(bare, toml, 900) && bare.vertexX[4] == 0);
        ModelDefinition none = pyramid();
        none.packedVertexGroups = new int[] {0, 0, 0, 0, 1};
        check(
                "a sequence the cache does not have is left alone",
                !com.ucm.model.Poses.pose(none, toml, 901) && none.vertexX[4] == 0);
    }

    /** Models3D.lit rasterised as draw() rasterises it: the same picture, pixel for pixel. */
    private static void lightingMatchesTheRenderer() {
        // Life size, then scaled unevenly and mirrored, as an object's
        // model_size and reflection draw it.
        record Case(String what, ModelDefinition m, int x, int h, int z, boolean mirrored) {}
        for (Case c :
                new Case[] {
                    new Case("a solid model", pyramid(), 128, 128, 128, false),
                    new Case("a decal", flat(), 128, 128, 128, false),
                    new Case(
                            "a solid model, scaled unevenly and mirrored,",
                            pyramid(),
                            100,
                            160,
                            150,
                            true),
                    new Case("a decal, scaled unevenly and mirrored,", flat(), 100, 160, 150, true)
                }) {
            ModelDefinition m = c.m();
            int differ = 0, drawnPixels = 0;
            for (int[] angle :
                    new int[][] {{250, 20}, {40, 60}, {160, -30}, {300, 85}, {70, -80}}) {
                Surface3D.Camera cam = new Surface3D.Camera();
                cam.yaw = angle[0];
                cam.pitch = angle[1];
                Surface3D.Projector pr =
                        Surface3D.projector(
                                cam, 200, 200, 200 / (2.4 * Math.max(1, Models3D.radius(m))) * 1.2);
                List<int[]> recolours = List.<int[]>of(new int[] {RED, GREEN});
                Raster want = new Raster(200, 200);
                want.clear(0);
                Models3D.draw(
                        want,
                        m,
                        pr,
                        0,
                        0,
                        0,
                        c.x(),
                        c.h(),
                        c.z(),
                        0,
                        recolours,
                        null,
                        null,
                        0,
                        0,
                        null,
                        c.mirrored());
                Models3D.Lit lit =
                        Models3D.lit(m, recolours, null, null, c.x(), c.h(), c.z(), c.mirrored());
                Raster got = new Raster(200, 200);
                got.clear(0);
                double[] q = new double[3];
                for (int f = 0; f < lit.faces; f++) {
                    double[] sx = new double[3], sy = new double[3], sz = new double[3];
                    for (int j = 0; j < 3; j++) {
                        pr.project(
                                lit.positions[f * 9 + j * 3],
                                lit.positions[f * 9 + j * 3 + 1],
                                lit.positions[f * 9 + j * 3 + 2],
                                q);
                        sx[j] = q[0];
                        sy[j] = q[1];
                        sz[j] = q[2];
                    }
                    // The side a decal keeps, turned over by a reflection - the shader's rule.
                    double turn =
                            (sx[1] - sx[0]) * (sy[2] - sy[0]) - (sy[1] - sy[0]) * (sx[2] - sx[0]);
                    if (lit.decal && (lit.mirrored ? turn <= 0 : turn >= 0)) continue;
                    double bias =
                            lit.priority[f] * Models3D.Lit.PRIORITY_PIXELS * pr.depthPerPixel();
                    got.hslTriangle(
                            0,
                            sx[0],
                            sy[0],
                            sz[0] - bias,
                            lit.shade[f * 3],
                            sx[1],
                            sy[1],
                            sz[1] - bias,
                            lit.shade[f * 3 + 1],
                            sx[2],
                            sy[2],
                            sz[2] - bias,
                            lit.shade[f * 3 + 2],
                            lit.hueSat[f],
                            Models3D.PALETTE,
                            1 - lit.clear[f] / 255.0);
                }
                for (int i = 0; i < 200 * 200; i++) {
                    if ((want.pixels[i] & 0xFFFFFF) != 0) drawnPixels++;
                    if (want.pixels[i] != got.pixels[i]) differ++;
                }
            }
            check(
                    c.what()
                            + " lit for the graphics card draws as the renderer draws it ("
                            + differ
                            + " of "
                            + drawnPixels
                            + " pixels differ)",
                    differ == 0 && drawnPixels > 0);
        }
    }

    // --- the cache ----------------------------------------------------------------------------

    private static void makeCache(Path toml) throws Exception {
        Path stock = toml.resolve("0_jagex"), patch = toml.resolve("1_patches");
        Files.createDirectories(stock.resolve("model"));
        Files.write(stock.resolve("model/100.bin"), ModelEncoder.encode(pyramid()));
        Files.write(stock.resolve("model/101.bin"), ModelEncoder.encode(flat()));
        write(
                stock.resolve("object/1.toml"),
                "id = 1\n"
                        + "name = \"Test crate\"\n"
                        + "actions = [\n"
                        + "    \"Search\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "    \"\",\n"
                        + "]\n"
                        + "models = [[100, -1]]\n"
                        + "recolor = [\n"
                        + "    ["
                        + RED
                        + ", "
                        + GREEN
                        + "],\n]\n");
        write(
                stock.resolve("object/2.toml"),
                "id = 2\nname = \"Mud patch\"\nmodels = [[101, 22]]\n");
        write(stock.resolve("object/3.toml"), "id = 3\n");
        write(
                patch.resolve("object/4.toml"),
                "id = 4\n"
                        + "name = \"Patched chest\"\n"
                        + "models = [[100, -1]]\n"
                        + "model_size = [\n"
                        + "    128,\n"
                        + "    128,\n"
                        + "    256,\n"
                        + "]\n"
                        + "rotated = true\n");
        write(
                stock.resolve("npc/1.toml"),
                "id = 1\n"
                        + "name = \"Test guard\"\n"
                        + "combat_level = 21\n"
                        + "models = [100]\n"
                        + "seq_idle = 900\n"
                        + "scale_width = 64\n");

        // An idle: sequence 900's first frame is file 1 of frame group 50, on
        // skeleton 7 - an origin and a move, both over vertex group 1. The frame
        // moves it 20 along x and leaves the origin out, as the client does.
        write(
                stock.resolve("seq/900.toml"),
                "id = 900\nframe_ids = [\n\t[\n\t50,\n\t1,\n\t10,\n],\n]\n");
        binary(stock.resolve("binary/0"), 50, 1, new byte[] {0, 7, 2, 0, 1, (byte) (20 + 64)});
        binary(stock.resolve("binary/1"), 7, 0, new byte[] {2, 0, 1, 1, 1, 1, 1});
        write(
                stock.resolve("item/10.toml"),
                "id = 10\nname = \"Test gem\"\ninventory_model = 100\nzoom2d = 900\n");
        Path sprite = stock.resolve("sprite/5");
        Files.createDirectories(sprite);
        BufferedImage img = new BufferedImage(12, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 12; x++) img.setRGB(x, y, 0xFF000000 | (x * 20) << 16 | (y * 30));
        ImageIO.write(img, "png", sprite.resolve("0.png").toFile());
        Files.writeString(
                sprite.resolve("meta.toml"),
                "id = 5\nname = 0\nsize = [12, 8]\nsprites = [\n    [0, [0, 0]],\n]\n");
    }

    /** An uncompressed archive holding one file, with its sidecar. */
    private static void binary(Path index, int archive, int fileId, byte[] file) throws Exception {
        Files.createDirectories(index);
        byte[] container = new byte[5 + file.length];
        container[4] = (byte) file.length;
        System.arraycopy(file, 0, container, 5, file.length);
        Files.write(index.resolve(archive + ".bin"), container);
        Files.writeString(
                index.resolve(archive + ".meta"),
                "crc = 0\n\n[meta]\nid = "
                        + archive
                        + "\nname_hash = 0\nrevision = 1\n\n[[files]]\nid = "
                        + fileId
                        + "\n");
    }

    private static void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    /**
     * Four sides and a two-triangle base; one side flat-shaded, one see-through, one raised in
     * priority.
     */
    private static ModelDefinition pyramid() {
        ModelDefinition m = new ModelDefinition();
        m.id = 100;
        m.vertexCount = 5;
        m.vertexX = new int[] {-60, 60, 60, -60, 0};
        m.vertexY = new int[] {0, 0, 0, 0, -110};
        m.vertexZ = new int[] {-60, -60, 60, 60, 0};
        m.faceCount = 6;
        m.faceIndices1 = new int[] {0, 1, 2, 3, 0, 0};
        m.faceIndices2 = new int[] {1, 2, 3, 0, 2, 3};
        m.faceIndices3 = new int[] {4, 4, 4, 4, 1, 2};
        m.faceColors = new short[] {BLUE, RED, BLUE, RED, BLUE, BLUE};
        m.faceRenderTypes = new byte[] {1, 0, 0, 0, 0, 0};
        m.faceTransparencies = new byte[] {0, 120, 0, 0, 0, 0};
        m.faceRenderPriorities = new byte[] {0, 0, 3, 0, 0, 0};
        return m;
    }

    /** A patch on the ground: every vertex at one height. */
    private static ModelDefinition flat() {
        ModelDefinition m = new ModelDefinition();
        m.id = 101;
        m.vertexCount = 4;
        m.vertexX = new int[] {-64, 64, 64, -64};
        m.vertexY = new int[] {0, 0, 0, 0};
        m.vertexZ = new int[] {-64, -64, 64, 64};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 0};
        m.faceIndices2 = new int[] {1, 2};
        m.faceIndices3 = new int[] {2, 3};
        m.faceColors = new short[] {RED, RED};
        return m;
    }

    // --- talking to the engine
    // ---------------------------------------------------------------------

    private static void useCache(BufferedReader from, BufferedWriter to, Path toml)
            throws Exception {
        Map<String, Object> settings = result(ask(from, to, "settings.get", Map.of()));
        settings.put("cache", toml.toString());
        settings.putIfAbsent("worlds", List.of());
        ask(from, to, "settings.save", settings);
    }

    /** The list once its names are in, asking again while they are read. */
    private static Map<String, Object> namesOf(BufferedReader from, BufferedWriter to, String kind)
            throws Exception {
        for (int i = 0; i < 100; i++) {
            Map<String, Object> list = result(ask(from, to, "browser.list", Map.of("kind", kind)));
            if (list.get("names") != null) return list;
            Thread.sleep(100);
        }
        throw new AssertionError("the " + kind + " names never arrived");
    }

    private static Map<String, Object> detail(
            BufferedReader from, BufferedWriter to, String kind, int id) throws Exception {
        return result(ask(from, to, "browser.detail", Map.of("kind", kind, "id", id)));
    }

    private static Map<String, Object> preview(
            BufferedReader from, BufferedWriter to, String kind, int id, int w, int h)
            throws Exception {
        return result(
                ask(from, to, "browser.preview", Map.of("kind", kind, "id", id, "w", w, "h", h)));
    }

    /** How far corners spread along one axis (0 x, 1 y, 2 z), in whole units. */
    private static long extent(float[] positions, int axis) {
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (int i = axis; i < positions.length; i += 3) {
            lo = Math.min(lo, positions[i]);
            hi = Math.max(hi, positions[i]);
        }
        return Math.round(hi - lo);
    }

    private static int[] ints(String b64) {
        ByteBuffer b =
                ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[b.remaining() / 4];
        b.asIntBuffer().get(out);
        return out;
    }

    private static float[] floats(String b64) {
        ByteBuffer b =
                ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[b.remaining() / 4];
        b.asFloatBuffer().get(out);
        return out;
    }

    private static BufferedImage decode(String dataUri) throws Exception {
        return ImageIO.read(
                new ByteArrayInputStream(
                        Base64.getDecoder().decode(dataUri.substring(dataUri.indexOf(',') + 1))));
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

    /** A reply by id; events that arrive in between are kept for the checks that ask about them. */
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
            if (got.get("event") != null) {
                events.add(got);
                continue;
            }
            return got;
        }
    }
}
