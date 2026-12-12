package com.ucm.test;

import com.ucm.item.CacheSpriteProvider;
import com.ucm.item.CacheTextureProvider;
import com.ucm.item.ItemCache;
import com.ucm.model.ObjExport;
import com.ucm.model.TextureImages;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;
import com.ucm.model.rl.RSTextureProvider;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

/**
 * Checks the OBJ exporter. Run with:
 *
 * <p>java -cp out com.ucm.test.ObjExportTests [pathToTomlRoot]
 *
 * <p>The failure that matters is a wrong index base or a wrong vertex order: either produces a file
 * that opens without complaint and renders as garbage. So the checks are structural - every face
 * index must land inside the vertex list, and the counts written must match the model that went in.
 */
public final class ObjExportTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        countsMatch();
        indicesAreOneBased();
        yIsFlipped();
        materialsAreDeduplicated();
        aTexturedMaterialPointsAtAnImage();
        if (args.length > 0) {
            everyRealModelExportsInRange(new File(args[0]));
            textureImagesComeOutOfTheCache(new File(args[0]));
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /**
     * A textured face's material has to point at an image, and a plain one must not - otherwise
     * Blender tints the whole model by whatever grey the texture marker colour happens to decode
     * to.
     */
    private static void aTexturedMaterialPointsAtAnImage() {
        ModelDefinition m = fixture();
        m.faceColors = new short[] {127, 41};
        m.faceTextures = new short[] {22, -1};

        ObjExport.Result r = ObjExport.write(m, "x.mtl");
        check(
                "the textured material names its image",
                r.mtl.contains("map_Kd " + ObjExport.imageName(22)));
        check(
                "and is white, so the image shows as itself",
                r.mtl.contains("newmtl c127t22")
                        && r.mtl.contains("Kd 1.000000 1.000000 1.000000"));
        check("the plain material has no image", count(r.mtl, "map_Kd") == 1);
        check(
                "the export reports which textures it needs",
                r.textureIds.size() == 1 && r.textureIds.get(0) == 22);
    }

    /**
     * The images themselves, out of a real cache - and the right way up.
     *
     * <p>The client indexes a texture by row from the top; OBJ measures v from the bottom. The
     * image is flipped rather than the coordinates, so the {@code vt} values stay exactly as
     * RuneScape means them. That flip is the one thing here that is easy to get backwards and
     * impossible to notice without looking, so it is checked against the provider's own pixels.
     */
    private static void textureImagesComeOutOfTheCache(File tomlRoot) throws Exception {
        ItemCache cache = new ItemCache(tomlRoot);
        CacheTextureProvider textures = new CacheTextureProvider(cache);
        if (textures.provide().length == 0) {
            System.out.println("  ..    no textures in this cache - skipped");
            return;
        }
        RSTextureProvider provider =
                new RSTextureProvider(textures, new CacheSpriteProvider(cache));

        int id = textures.provide()[0].getId();
        int[] pixels = provider.load(id);
        BufferedImage image = TextureImages.decode(provider, id);
        check(
                "texture " + id + " decodes to an image",
                image != null && pixels != null && image.getWidth() == image.getHeight());
        if (image == null || pixels == null) return;

        int size = image.getWidth();
        check(
                "the image is the size the provider gave (" + size + ")",
                size * size == pixels.length);

        boolean flipped = true;
        for (int y = 0; y < size && flipped; y++) {
            for (int x = 0; x < size; x++) {
                int want = pixels[(size - 1 - y) * size + x] & 0xFFFFFF;
                if ((image.getRGB(x, y) & 0xFFFFFF) != want) {
                    flipped = false;
                    break;
                }
            }
        }
        check("and is flipped top to bottom, for OBJ's v axis", flipped);

        File folder = Files.createTempDirectory("ucm-textures").toFile();
        try {
            TextureImages.Result written =
                    TextureImages.write(tomlRoot, java.util.List.of(id), folder);
            File png = new File(folder, ObjExport.imageName(id));
            check(
                    "writing it puts a readable png beside the model",
                    written.written == 1 && png.isFile() && ImageIO.read(png) != null);
        } finally {
            for (File f : folder.listFiles()) f.delete();
            folder.delete();
        }
    }

    /** A square: four vertices, two triangles, two colours. */
    private static ModelDefinition fixture() {
        ModelDefinition m = new ModelDefinition();
        m.id = 1;
        m.vertexCount = 4;
        m.vertexX = new int[] {0, 10, 10, 0};
        m.vertexY = new int[] {0, 0, 10, 10};
        m.vertexZ = new int[] {0, 0, 0, 0};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 0};
        m.faceIndices2 = new int[] {1, 2};
        m.faceIndices3 = new int[] {2, 3};
        m.faceColors = new short[] {100, 100};
        return m;
    }

    private static void countsMatch() {
        ObjExport.Result r = ObjExport.write(fixture(), "1.mtl");
        check("reports the vertex count", r.vertices == 4);
        check("reports the face count", r.faces == 2);
        check("writes one v line per vertex", count(r.obj, "\nv ") == 4);
        check("writes one f line per face", count(r.obj, "\nf ") == 2);
        check("references the mtl", r.obj.contains("mtllib 1.mtl"));
    }

    /**
     * OBJ counts from 1. Off by one here shifts every face by a vertex, which still opens and still
     * looks like a mesh - just the wrong one.
     */
    private static void indicesAreOneBased() {
        ObjExport.Result r = ObjExport.write(fixture(), null);
        check("first face is 1-based", r.obj.contains("f 1 2 3"));
        check("second face is 1-based", r.obj.contains("f 1 3 4"));
        check("no zero index", !r.obj.contains("f 0 "));
    }

    /** RS Y grows downward; without the flip the model imports upside down. */
    private static void yIsFlipped() {
        ModelDefinition m = fixture();
        m.vertexY = new int[] {0, 0, 10, 10};
        ObjExport.Result r = ObjExport.write(m, null);
        check("positive Y is negated", r.obj.contains("v 10 -10 0"));
        check("zero Y stays zero", r.obj.contains("v 0 0 0"));
    }

    private static void materialsAreDeduplicated() {
        ModelDefinition m = fixture();
        m.faceColors = new short[] {100, 100}; // both faces share a colour
        check("one material for one colour", ObjExport.write(m, null).materials == 1);

        m.faceColors = new short[] {100, 200};
        check("two materials for two colours", ObjExport.write(m, null).materials == 2);
    }

    /**
     * The real check: export every model in the cache and confirm no face references a vertex that
     * does not exist. Blender silently drops such faces, so a broken export looks like a model with
     * holes rather than an error.
     */
    private static void everyRealModelExportsInRange(File tomlRoot) throws Exception {
        List<File> files = new ArrayList<>();
        for (String layer : new String[] {"0_jagex", "1_patches"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids != null) {
                for (File f : kids) files.add(f);
            }
        }
        if (files.isEmpty()) {
            // The shared runner passes one path to every suite, and the others
            // want an interface folder. Nothing to export from there is not a
            // failure - say so and move on.
            System.out.println(
                    "  ..    no models under " + tomlRoot + " - skipped the real-model sweep");
            return;
        }

        ModelLoader loader = new ModelLoader();
        int exported = 0, bad = 0;
        for (File f : files) {
            int id;
            try {
                id = Integer.parseInt(f.getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition m;
            try {
                m = loader.load(id, Files.readAllBytes(f.toPath()));
            } catch (Exception | StackOverflowError ex) {
                continue; // decoder coverage is ModelTests' job
            }
            ObjExport.Result r = ObjExport.write(m, null);
            exported++;
            if (!indicesInRange(r.obj, r.vertices)) {
                bad++;
                if (bad <= 3) System.out.println("      out of range: " + f.getName());
            }
        }
        check("all " + exported + " exported models index real vertices", bad == 0);
    }

    /**
     * Every face index points at a vertex that exists, and every texture index at a {@code vt} that
     * exists.
     *
     * <p>A textured face is written {@code v/vt}, so both halves are checked - a UV index off the
     * end is exactly as broken as a vertex one. This check tripping is what caught the face format
     * changing at all, which is worth more than it being lenient about the form.
     */
    private static boolean indicesInRange(String obj, int vertices) {
        int uvs = count(obj, "\nvt ");
        for (String line : obj.split("\n")) {
            if (!line.startsWith("f ")) {
                continue;
            }
            for (String part : line.substring(2).trim().split("\\s+")) {
                String[] halves = part.split("/", -1);
                if (halves.length > 2 || !inRange(halves[0], vertices)) {
                    return false;
                }
                if (halves.length == 2 && !inRange(halves[1], uvs)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean inRange(String token, int limit) {
        try {
            int i = Integer.parseInt(token);
            return i >= 1 && i <= limit;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // --- harness -----------------------------------------------------------

    private static int count(String haystack, String needle) {
        int n = 0, i = 0;
        while ((i = haystack.indexOf(needle, i)) != -1) {
            n++;
            i += needle.length();
        }
        return n;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL  " + name);
        }
    }
}
