package com.ucm.test;

import com.ucm.model.rl.ModelDefinition;
import com.ucm.render.GroundTextures;
import com.ucm.render.Locs3D;
import com.ucm.render.Models3D;
import com.ucm.render.Raster;
import com.ucm.render.Surface3D;
import com.ucm.render.Terrain;
import com.ucm.toml.RegionToml;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

/**
 * Three ways a model can be drawn wrong that all look like something else.
 *
 * <p>java -cp out com.ucm.test.SceneTests "&lt;cache-toml-root&gt;"
 *
 * <p>Each of these shipped, each came back as a different complaint, and none of them throws or
 * drops geometry. The picture is simply wrong in a way that is easy to explain away as the renderer
 * being old.
 *
 * <ol>
 *   <li><b>Zero texels.</b> A texture sheet is a sprite drawn over palette entry zero, and zero
 *       means transparent - every branch of the client's textured scanline reads {@code if ((var3 =
 *       var1[...]) != 0)}. The leaf sheets are 23% and 22% zero, because a leaf is a shape cut out
 *       of an empty background, so painting that background opaque puts a black fringe around every
 *       tree.
 *   <li><b>Face priority.</b> Coplanar faces differ in depth only by rounding, so a depth buffer
 *       alone decides them by noise and re-decides as the camera moves. That is a rug whose pattern
 *       crawls.
 *   <li><b>Contouring.</b> A ground decoration is authored flat and belongs to the land under it;
 *       pinned to one height it cuts into the hill. Nearly a quarter of the ground decorations at
 *       home sit on a tile whose corners differ.
 * </ol>
 */
public final class SceneTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        aFullyTransparentSheetPaintsNothing();
        anOpaqueSheetStillPaints();
        aSkippedTexelLeavesNoInvisibleWall();
        aHigherPriorityFaceWinsWhereCoplanar();
        depthPerPixelStillTracksZoom();
        aMirroredModelIsNotCulled();
        mirroringReflectsTheModel();
        unprojectUndoesProject();
        theTwoGroundAxesScaleIndependently();
        cullingKeepsWhatOverlapsTheFrame();
        aRoofPulledDownIgnoresItsOwnKind();
        aFaceTheClientHidesIsNotDrawn();

        String root = args.length > 0 ? args[0] : "";
        if (!root.isBlank()) {
            Terrain terrain = load(root);
            if (terrain == null) {
                System.out.println("  skip  no region under " + root);
            } else {
                aTexturedModelNeedsItsTextures(root);
                everyModelAnObjectListsIsDrawn(root);
                aWindowShowsOnlyOnItsOwnSideOfTheWall(root);
                aGroundDecorationBendsToTheTile(terrain);
                sceneryStandsOnOneHeight(terrain);
                aDecorationOnTheRegionEdgeDoesNotThrow(terrain);
                theBridgeDeckShowsInTheGroundView(root);
            }
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) {
            System.out.println("  FAILED: " + f);
        }
        if (!failures.isEmpty()) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------- texels ---

    /**
     * An object draws every model its type asks for, not the first one.
     *
     * <p>Objects are not always one mesh. The home portal is {@code [[11233, -1], [12636, -1]]} -
     * the purple disc and the rock it stands in - and taking the first put a sphere in the air with
     * its plinth missing. The place-an-object preview never had it wrong, because that builds from
     * the whole list; only the scene took one.
     *
     * <p>The second check is the one that makes this safe to change. A wall files a straight run
     * and a corner under different types and must still pick <em>one</em> of them, so the new
     * lookup has to agree with the old on its first element for every definition and every type -
     * 1.3 million pairs across this cache, and nothing that drew correctly before may move.
     */
    private static void everyModelAnObjectListsIsDrawn(String root) {
        com.ucm.toml.Defs objs =
                com.ucm.Caches.objects(com.ucm.toml.CachePaths.from(java.nio.file.Path.of(root)));
        if (objs == null) {
            check("object definitions to check model selection against", false);
            return;
        }
        com.ucm.toml.Defs.Def portal = objs.get(15478);
        if (portal == null) {
            check("the home portal is in this cache", false);
            return;
        }
        java.util.List<Integer> both = portal.modelsFor(10);
        check("the portal lists two models", both.size() == 2);
        check("the disc is one of them", both.contains(11233));
        check("and the rock it stands in is the other", both.contains(12636));
        check("the single-model answer is still the first", portal.modelFor(10) == both.get(0));

        int pairs = 0;
        int several = 0;
        int disagreed = 0;
        for (int id : objs.ids()) {
            com.ucm.toml.Defs.Def d = objs.get(id);
            if (d == null) {
                continue;
            }
            for (int type = 0; type <= 22; type++) {
                java.util.List<Integer> many = d.modelsFor(type);
                int one = d.modelFor(type);
                pairs++;
                if (many.size() > 1) {
                    several++;
                }
                boolean agrees = many.isEmpty() ? one < 0 : many.get(0) == one;
                if (!agrees) {
                    disagreed++;
                }
            }
        }
        check(
                "every definition and type agrees with the old lookup (" + pairs + " pairs)",
                disagreed == 0);
        check("and some of them list more than one model", several > 0);
    }

    /**
     * A textured model drawn with no texture source comes out white.
     *
     * <p>Not a bug in the drawing - it is what has to happen. A textured face carries a colour the
     * client ignores, so with nothing to sample there is only that colour to fall back on, and on
     * most models it is near-white.
     *
     * <p>Pinned here because it is the failure that keeps coming back, and it comes back silently:
     * nothing throws, nothing logs, a tree simply arrives as a white shape. The Browser hit it, and
     * the place-an-object dialog hit it again later by building a preview without passing textures
     * through. Anything that draws a model has to hand these over; this is the test that says what
     * happens when it does not.
     */
    private static void aTexturedModelNeedsItsTextures(String root) {
        java.io.File dir = new java.io.File(root);
        com.ucm.item.ItemCache cache = com.ucm.Caches.items(dir);
        GroundTextures textures = GroundTextures.from(dir);
        if (cache == null || textures == null) {
            check("a cache to draw a textured model from", false);
            return;
        }
        // The magic tree: 104 of its 537 faces carry a texture.
        com.ucm.model.rl.ModelDefinition model = cache.model(7978);
        if (model == null || model.faceTextures == null) {
            check("the magic tree's model has textured faces", false);
            return;
        }
        int textured = 0;
        for (int t : model.faceTextures) {
            if (t >= 0) textured++;
        }
        check("the magic tree's model has textured faces", textured > 0);
        double without = whiteShare(model, null);
        double with = whiteShare(model, textures);
        check("without textures a textured model paints white", without > 2.0);
        check("with them it does not", with < 0.5);
        check("and the textures are what made the difference", without > with * 4);
    }

    /** Share of drawn pixels that are near-white, from a fixed viewpoint. */
    private static double whiteShare(
            com.ucm.model.rl.ModelDefinition model, GroundTextures textures) {
        int w = 160, h = 160;
        Surface3D.Camera cam = new Surface3D.Camera();
        cam.pitch = 60;
        cam.yaw = 30;
        cam.zoom = 3;
        Surface3D.Projector at = Surface3D.projector(cam, w, h);
        double[] centre = at.project(0, 0, 0);
        cam.panX = w / 2.0 - centre[0];
        cam.panY = h / 2.0 - centre[1];
        Surface3D.Projector p = Surface3D.projector(cam, w, h);

        Raster frame = new Raster(w, h);
        Models3D.draw(
                frame, model, p, 0, 0, 0, 128, 128, 128, 0, null, textures, 7, 0, null, false);
        int drawn = 0;
        int white = 0;
        for (int i = 0; i < w * h; i++) {
            int q = frame.pixels[i];
            if ((q >>> 24) == 0) {
                continue;
            }
            drawn++;
            if (((q >> 16) & 0xFF) > 235 && ((q >> 8) & 0xFF) > 235 && (q & 0xFF) > 235) {
                white++;
            }
        }
        return drawn == 0 ? 0 : 100.0 * white / drawn;
    }

    private static void aFullyTransparentSheetPaintsNothing() {
        Raster frame = blank(64, 64);
        frame.texturedTriangle(
                7,
                2,
                2,
                10,
                0,
                0,
                1,
                60,
                2,
                10,
                1,
                0,
                1,
                2,
                60,
                10,
                0,
                1,
                1,
                new int[64 * 64],
                64,
                1);
        check("a fully transparent sheet paints nothing", frame.pixels[12 * 64 + 12] == 0);
    }

    private static void anOpaqueSheetStillPaints() {
        Raster frame = blank(64, 64);
        int[] sheet = new int[64 * 64];
        Arrays.fill(sheet, 0x3399CC);
        frame.texturedTriangle(
                7, 2, 2, 10, 0, 0, 1, 60, 2, 10, 1, 0, 1, 2, 60, 10, 0, 1, 1, sheet, 64, 1);
        check("an opaque sheet still paints", frame.pixels[12 * 64 + 12] != 0);
    }

    /**
     * The half that matters more. Skipping only the colour and still claiming the depth would leave
     * an invisible wall standing in front of everything behind the tree - no fringe, but the scene
     * quietly loses whatever the empty part of a leaf sheet happens to cover.
     */
    private static void aSkippedTexelLeavesNoInvisibleWall() {
        Raster frame = blank(64, 64);
        frame.texturedTriangle(
                7,
                2,
                2,
                10,
                0,
                0,
                1,
                60,
                2,
                10,
                1,
                0,
                1,
                2,
                60,
                10,
                0,
                1,
                1,
                new int[64 * 64],
                64,
                1);
        frame.triangle(9, 2, 2, 500, 60, 2, 500, 2, 60, 500, 0xFF4444);
        // The far triangle's own colour, not merely "something" - painting the
        // empty texel black would leave a non-zero pixel here too, and the test
        // would pass while the scene behind every tree was being eaten.
        check(
                "a skipped texel leaves no invisible wall",
                (frame.pixels[12 * 64 + 12] & 0xFFFFFF) == 0xFF4444);
    }

    // ------------------------------------------------------------ priority ---

    /**
     * Two faces in exactly the same plane, the second at a higher priority.
     *
     * <p>Asserted against a render of the top face alone rather than against a colour literal, so
     * the test does not have to know the brightness curve or the lighting to say which of the two
     * won.
     */
    private static void aHigherPriorityFaceWinsWhereCoplanar() {
        Surface3D.Camera cam = new Surface3D.Camera();
        cam.zoom = 8;
        Surface3D.Projector p = Surface3D.projector(cam, 128, 128);

        Raster both = blank(128, 128);
        Models3D.draw(both, coplanarPair(true), p, 0, 0, 0, 128, 128, 0, null, null, 3, 0);

        Raster topOnly = blank(128, 128);
        Models3D.draw(topOnly, coplanarPair(false), p, 0, 0, 0, 128, 128, 0, null, null, 3, 0);

        int drawn = 0, agree = 0;
        for (int i = 0; i < 128 * 128; i++) {
            int a = topOnly.pixels[i];
            if (a == 0) {
                continue;
            }
            drawn++;
            if (both.pixels[i] == a) {
                agree++;
            }
        }
        check(
                "a higher priority face wins where it is coplanar ("
                        + agree
                        + "/"
                        + drawn
                        + " pixels)",
                drawn > 200 && agree == drawn);
    }

    /**
     * The bias is a depth offset and depth per pixel changes with zoom, so it has to be expressed
     * in pixels. Fixed in world units it is useless zoomed out and punches decals through walls
     * zoomed in - the same mistake the tile grid made before it grew {@code depthPerPixel}.
     */
    private static void depthPerPixelStillTracksZoom() {
        Surface3D.Camera near = new Surface3D.Camera();
        near.zoom = 16;
        Surface3D.Camera far = new Surface3D.Camera();
        far.zoom = 1;
        double a = Surface3D.projector(near, 800, 600).depthPerPixel();
        double b = Surface3D.projector(far, 800, 600).depthPerPixel();
        check("depth per pixel still tracks zoom", b > a * 4);
    }

    /** Two identical triangles; the second is the one that must show. */
    private static ModelDefinition coplanarPair(boolean includeBase) {
        ModelDefinition m = new ModelDefinition();
        m.id = 1;
        m.vertexCount = 3;
        m.vertexX = new int[] {-300, 300, -300};
        m.vertexY = new int[] {0, 0, 0};
        m.vertexZ = new int[] {-300, -300, 300};
        int n = includeBase ? 2 : 1;
        m.faceCount = n;
        m.faceIndices1 = new int[n];
        m.faceIndices2 = new int[n];
        m.faceIndices3 = new int[n];
        m.faceColors = new short[n];
        m.faceRenderPriorities = new byte[n];
        for (int i = 0; i < n; i++) {
            m.faceIndices1[i] = 0;
            m.faceIndices2[i] = 1;
            m.faceIndices3[i] = 2;
        }
        // Wildly different hues, so a wrong winner cannot pass by coincidence.
        if (includeBase) {
            m.faceColors[0] = (short) 0x1040;
            m.faceRenderPriorities[0] = 0;
            m.faceColors[1] = (short) 0x7BC0;
            m.faceRenderPriorities[1] = 3;
        } else {
            m.faceColors[0] = (short) 0x7BC0;
            m.faceRenderPriorities[0] = 3;
        }
        return m;
    }

    // ------------------------------------------------------------- mirror ---

    /**
     * A mirrored model must still appear.
     *
     * <p>A reflection reverses winding, and the usual consequence is that a mirrored model vanishes
     * rather than looking wrong. It survives here only because this rasteriser is two-sided - the
     * barycentric signs cancel against a negative area - which is an implementation detail, not a
     * guarantee. If back-face culling is ever added, this is the test that says so, and the fix is
     * to swap two indices per face.
     */
    private static void aMirroredModelIsNotCulled() {
        Surface3D.Camera cam = new Surface3D.Camera();
        cam.zoom = 8;
        Surface3D.Projector p = Surface3D.projector(cam, 128, 128);

        Raster plain = blank(128, 128);
        Models3D.draw(plain, chiral(), p, 0, 0, 0, 128, 128, 0, null, null, 3, 0, null, false);
        Raster flipped = blank(128, 128);
        Models3D.draw(flipped, chiral(), p, 0, 0, 0, 128, 128, 0, null, null, 3, 0, null, true);

        check("a mirrored model still draws", painted(plain) > 100 && painted(flipped) > 100);
    }

    /**
     * And that it is really a reflection.
     *
     * <p>Straight down with no yaw, the model's z axis runs up the screen, so mirroring z is
     * exactly a vertical flip of the picture. An L is used rather than a symmetric shape, because a
     * square is its own mirror image and would pass this whatever the flag did.
     */
    private static void mirroringReflectsTheModel() {
        int w = 160, h = 160;
        Surface3D.Camera cam = new Surface3D.Camera();
        cam.pitch = 90;
        cam.yaw = 0;
        cam.zoom = 8;
        Surface3D.Projector p = Surface3D.projector(cam, w, h);
        double[] centre = p.project(0, 0, 0);
        cam.panX = w / 2.0 - centre[0];
        cam.panY = h / 2.0 - centre[1];
        Surface3D.Projector aimed = Surface3D.projector(cam, w, h);

        Raster plain = blank(w, h);
        Models3D.draw(plain, chiral(), aimed, 0, 0, 0, 128, 128, 0, null, null, 3, 0, null, false);
        Raster flipped = blank(w, h);
        Models3D.draw(flipped, chiral(), aimed, 0, 0, 0, 128, 128, 0, null, null, 3, 0, null, true);

        int same = 0, drawn = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int a = plain.pixels[y * w + x];
                if (a == 0) {
                    continue;
                }
                drawn++;
                // The same pixel reflected about the frame's middle row.
                int mirroredY = h - 1 - y;
                if (flipped.pixels[mirroredY * w + x] == a) {
                    same++;
                }
            }
        }
        check(
                "mirroring reflects the model (" + same + "/" + drawn + " pixels)",
                drawn > 200 && same > drawn * 0.9);
    }

    /**
     * One right triangle: chiral, and wound one way only.
     *
     * <p>Both properties are load-bearing. Symmetric geometry is its own mirror image and would
     * pass the reflection test whatever the flag did; geometry containing faces of both windings
     * keeps drawing when the winding swap is removed, because whichever half was being culled
     * starts surviving. A shape with a single winding disappears entirely, which is what the bug
     * does.
     */
    private static ModelDefinition chiral() {
        ModelDefinition m = new ModelDefinition();
        m.id = 3;
        m.vertexCount = 3;
        m.vertexX = new int[] {-200, 200, -200};
        m.vertexY = new int[] {0, 0, 0};
        m.vertexZ = new int[] {-200, -200, 300};
        m.faceCount = 1;
        m.faceIndices1 = new int[] {0};
        m.faceIndices2 = new int[] {1};
        m.faceIndices3 = new int[] {2};
        m.faceColors = new short[] {(short) 0x2BC0};
        return m;
    }

    /**
     * A roofline is not one kind of object.
     *
     * <p>On region 48_54 the plane above the ground floor carries 86 roof-typed locs and, in the
     * same rooflines, 199 walls, 36 decorations and 14 pieces of scenery. Gating what comes down
     * from above on {@link Locs3D.Kind#ROOF} therefore drew the tiles and dropped the gables - half
     * a roof, or on a building whose roof is made entirely of walls, none of it.
     *
     * <p>So anything carried down from a storey above answers to the Roofs toggle whatever its own
     * kind is, and a wall on this plane still answers to Walls.
     */
    private static void aRoofPulledDownIgnoresItsOwnKind() {
        int w = 200, h = 200;
        Terrain flat = Terrain.of(RegionToml.parse(""), 0, 0);

        Surface3D.Camera cam = new Surface3D.Camera();
        cam.pitch = 90;
        cam.yaw = 0;
        cam.zoom = 24;
        Surface3D.Projector aim = Surface3D.projector(cam, w, h);
        int n = RegionToml.SIZE;
        double[] centre = aim.project(world(32.5, n), 0, world(n, 32.5));
        cam.panX = w / 2.0 - centre[0];
        cam.panY = h / 2.0 - centre[1];

        Locs3D.Placed carried =
                new Locs3D.Placed(0, flatPlate(), 32, 32, 1, 1, 0, null, Locs3D.Kind.WALL);
        carried.fromAbove = true;
        Locs3D.Placed here =
                new Locs3D.Placed(0, flatPlate(), 32, 32, 1, 1, 0, null, Locs3D.Kind.WALL);

        Raster roofsOn = blank(w, h);
        Locs3D.draw(
                roofsOn,
                flat,
                List.of(carried),
                cam,
                0,
                w,
                h,
                EnumSet.of(Locs3D.Kind.ROOF),
                (GroundTextures) null);
        check("a wall carried down from above draws under the Roofs toggle", painted(roofsOn) > 0);

        Raster roofsOff = blank(w, h);
        Locs3D.draw(
                roofsOff,
                flat,
                List.of(carried),
                cam,
                0,
                w,
                h,
                EnumSet.of(Locs3D.Kind.WALL),
                (GroundTextures) null);
        check("and not under Walls, which is this plane's own toggle", painted(roofsOff) == 0);

        Raster ownPlane = blank(w, h);
        Locs3D.draw(
                ownPlane,
                flat,
                List.of(here),
                cam,
                0,
                w,
                h,
                EnumSet.of(Locs3D.Kind.WALL),
                (GroundTextures) null);
        check("a wall on this plane still answers to Walls", painted(ownPlane) > 0);

        Raster notRoof = blank(w, h);
        Locs3D.draw(
                notRoof,
                flat,
                List.of(here),
                cam,
                0,
                w,
                h,
                EnumSet.of(Locs3D.Kind.ROOF),
                (GroundTextures) null);
        check("and is not dragged in by Roofs", painted(notRoof) == 0);
    }

    private static int painted(Raster frame) {
        int n = 0;
        for (int px : frame.pixels) {
            if (px != 0) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------- camera ---

    /**
     * Turning the camera needs to know what is under the middle of the view.
     *
     * <p>A yaw rotates the scene about the world origin, which is the middle of the region and
     * rarely what you are looking at, so the pan has to be corrected by re-projecting a pivot. That
     * is only as good as the unprojection, and an unprojection that is subtly wrong shows up as a
     * slow drift while dragging rather than as anything obviously broken.
     *
     * <p>Checked across pitch and yaw because the inversion divides by {@code sinP}, which is where
     * it would give out.
     */
    private static void unprojectUndoesProject() {
        double worst = 0;
        String where = "";
        for (double pitch : new double[] {5, 25, 55, 89}) {
            for (double yaw : new double[] {0, 37, 90, 214, 359}) {
                Surface3D.Camera cam = new Surface3D.Camera();
                cam.pitch = pitch;
                cam.yaw = yaw;
                cam.zoom = 3;
                cam.panX = 40;
                cam.panY = -25;
                Surface3D.Projector p = Surface3D.projector(cam, 800, 600);
                for (double[] w :
                        new double[][] {{0, 0, 0}, {1500, 300, -900}, {-2200, -140, 3000}}) {
                    double[] s = p.project(w[0], w[1], w[2]);
                    double[] back = p.unproject(s[0], s[1], w[1]);
                    double d = Math.max(Math.abs(back[0] - w[0]), Math.abs(back[2] - w[2]));
                    if (d > worst) {
                        worst = d;
                        where = "pitch " + (int) pitch + " yaw " + (int) yaw;
                    }
                }
            }
        }
        check(
                "unproject undoes project (worst "
                        + String.format("%.4f", worst)
                        + " units, "
                        + where
                        + ")",
                worst < 0.01);
    }

    /**
     * Objects stretch one ground axis without the other.
     *
     * <p>Npcs scale both together and write {@code scale_width}; objects write {@code model_size}
     * and can differ per axis. Scaling both by the same number would leave a hedge looking like a
     * bush - the right height, the wrong footprint - which is easy to look at and not notice.
     */
    private static void theTwoGroundAxesScaleIndependently() {
        Surface3D.Camera cam = new Surface3D.Camera();
        cam.pitch = 90;
        cam.yaw = 0;
        cam.zoom = 6;
        Surface3D.Projector p = Surface3D.projector(cam, 200, 200);
        double[] centre = p.project(0, 0, 0);
        cam.panX = 100 - centre[0];
        cam.panY = 100 - centre[1];
        Surface3D.Projector aimed = Surface3D.projector(cam, 200, 200);

        int[] wide = extent(aimed, 256, 128);
        int[] deep = extent(aimed, 128, 256);
        // Straight down, x runs across the frame and z runs up it, so stretching
        // one axis has to widen exactly one of the two.
        check(
                "the two ground axes scale independently"
                        + " (x-stretch "
                        + wide[0]
                        + "x"
                        + wide[1]
                        + ", z-stretch "
                        + deep[0]
                        + "x"
                        + deep[1]
                        + ")",
                wide[0] > deep[0] && deep[1] > wide[1]);
    }

    /** Drawn width and height in pixels of the plate at the given axis scales. */
    private static int[] extent(Surface3D.Projector p, int scaleX, int scaleZ) {
        Raster frame = blank(200, 200);
        Models3D.draw(
                frame,
                flatPlate(),
                p,
                0,
                0,
                0,
                scaleX,
                128,
                scaleZ,
                0,
                null,
                null,
                3,
                0,
                null,
                false);
        int minX = 200, maxX = -1, minY = 200, maxY = -1;
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 200; x++) {
                if (frame.pixels[y * 200 + x] == 0) {
                    continue;
                }
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
            }
        }
        return new int[] {maxX - minX, maxY - minY};
    }

    // ------------------------------------------------------------ culling ---

    /**
     * The cull has to be conservative, and its failure mode is quiet.
     *
     * <p>Objects are skipped by a bounding sphere about their origin, which is what makes turning
     * and zooming affordable. A radius that is even slightly too small does not throw or corrupt
     * anything - things near the edge of the frame simply stop being drawn, and only while the
     * camera is in the wrong place, which is the hardest kind of bug to catch by looking.
     *
     * <p>Checked where it matters: an object whose origin is outside the frame but whose geometry
     * reaches into it must still be drawn.
     */
    private static void cullingKeepsWhatOverlapsTheFrame() {
        int w = 240, h = 240;
        Terrain flat = null;
        int worstMissing = 0;
        int checked = 0;
        // Walk a wide model across the left edge, origin outside, body inside.
        for (int step = 0; step < 24; step++) {
            Surface3D.Camera cam = new Surface3D.Camera();
            cam.pitch = 60;
            cam.yaw = 0;
            cam.zoom = 4;
            cam.panX = -step * 18;
            Surface3D.Projector p = Surface3D.projector(cam, w, h);

            ModelDefinition m = flatPlate();
            int reach = Surface3D.TILE * 3;
            m.vertexX = new int[] {-reach, reach, reach, -reach};
            m.vertexZ = new int[] {-reach, -reach, reach, reach};

            // What the renderer would decide.
            double radius = Models3D.radius(m);
            double[] at = p.project(0, 0, 0);
            double pix = radius * p.scale();
            boolean culled =
                    at[0] + pix < 0 || at[0] - pix > w || at[1] + pix < 0 || at[1] - pix > h;

            // The truth: does any vertex actually land on the frame?
            boolean onScreen = false;
            double[] q = new double[3];
            for (int i = 0; i < m.vertexCount; i++) {
                p.project(m.vertexX[i], -m.vertexY[i], m.vertexZ[i], q);
                if (q[0] >= 0 && q[0] <= w && q[1] >= 0 && q[1] <= h) {
                    onScreen = true;
                    break;
                }
            }
            checked++;
            if (culled && onScreen) {
                worstMissing++;
            }
        }
        check(
                "culling never drops something that overlaps the frame ("
                        + checked
                        + " positions, "
                        + worstMissing
                        + " wrong)",
                worstMissing == 0);
    }

    /**
     * A window belongs to one face of one wall, and only that face.
     *
     * <p>Two things can go wrong and they look opposite. Left exactly flush with its wall the
     * window flickers, because two coplanar faces are decided by rounding. Pushed towards the
     * camera in depth to settle that, it stops flickering and starts appearing on the inside wall
     * as well, because a camera-facing bias cannot tell the two sides apart. Only a geometric
     * offset along the wall's own normal is one-sided.
     *
     * <p>So the test is not "is it visible" - a bias that shows it from both sides scores better on
     * that than the correct fix does. It is whether visibility matches the side the camera is
     * standing on.
     */
    private static void aWindowShowsOnlyOnItsOwnSideOfTheWall(String root) throws Exception {
        Scene scene = Scene.at(root, 13, 33, 3362);
        if (scene == null) {
            System.out.println("  skip  no window at 13,33 in this cache");
            return;
        }
        int w = 300, h = 240;
        int n = RegionToml.SIZE;

        // A decoration is authored against the west edge of its tile and is then
        // pushed through the wall into the tile, so the face you see it from is
        // the one pointing at the tile centre: +x turned by its own facing.
        double facing = scene.facing / 2048.0 * 2 * Math.PI;
        double outX = Math.cos(facing);
        double outZ = Math.sin(facing);

        int shownInside = 0, missedOutside = 0, judged = 0;
        Raster keep = null;
        // Zoom matters: a depth-based bias is measured in pixels, and the
        // depth a pixel is worth grows as you zoom out - which is exactly
        // when such a bias grows large enough to push a decoration through
        // the wall it belongs to. Tested zoomed out as well as in.
        for (double zoom : new double[] {3, 8, 22}) {
            for (int yaw = 0; yaw < 360; yaw += 10) {
                for (int pitch = 15; pitch <= 45; pitch += 15) {
                    double yr = Math.toRadians(yaw);
                    // Which way the viewer lies, in the same frame the offset uses.
                    double side = outX * -Math.sin(yr) + outZ * Math.cos(yr);
                    if (Math.abs(side) < 0.4) {
                        continue; // edge-on; either answer is defensible
                    }

                    Surface3D.Camera cam = new Surface3D.Camera();
                    cam.zoom = zoom;
                    cam.yaw = yaw;
                    cam.pitch = pitch;
                    Surface3D.Projector aim = Surface3D.projector(cam, w, h);
                    double wx = (13.5 - n / 2.0) * Surface3D.TILE;
                    double wz = (n / 2.0 - 33.5) * Surface3D.TILE;
                    double[] c = aim.project(wx, -scene.terrain.tileHeight(13, 33, 0) - 160, wz);
                    cam.panX = w / 2.0 - c[0];
                    cam.panY = h / 2.0 - c[1];

                    keep =
                            Surface3D.render(
                                    scene.terrain,
                                    scene.ground,
                                    0,
                                    cam,
                                    scene.textures,
                                    w,
                                    h,
                                    0xFF14161A,
                                    true,
                                    keep);
                    Locs3D.draw(
                            keep,
                            scene.terrain,
                            scene.objects,
                            cam,
                            0,
                            w,
                            h,
                            EnumSet.allOf(Locs3D.Kind.class),
                            scene.textures);
                    int pix = 0;
                    for (int i = 0; i < w * h; i++) {
                        if (keep.idAt[i] == Locs3D.ID_BASE + scene.wanted) {
                            pix++;
                        }
                    }
                    // Zoomed far enough out the window is a couple of pixels of a
                    // building, and whether it survives rounding is not the question
                    // being asked. Judged only where there is something to see.
                    double footprint =
                            2
                                    * Models3D.radius(scene.objects.get(scene.wanted).model)
                                    * Surface3D.projector(cam, w, h).scale();
                    if (footprint < 8) {
                        continue;
                    }
                    judged++;
                    if (side > 0 && pix == 0) {
                        missedOutside++;
                    } else if (side < 0 && pix > 0) {
                        shownInside++;
                    }
                }
            }
        }
        // Two conditions, and the first is the one that was reported: a window
        // must never be visible from behind its own wall. Anything that biases
        // depth towards the camera scores perfectly on the second condition and
        // fails this one, which is why both are here.
        //
        // The second is deliberately loose. Some of the misses are honest - at
        // low zoom a hedge in front of the window hides it, and this test cannot
        // tell that from the window losing to its own wall. What it can tell is
        // the difference between correcting for the flush faces and not:
        // measured, flush loses 103 of 234 cameras and the offset loses 39.
        check(
                "a window shows only on its own side of the wall ("
                        + judged
                        + " cameras, "
                        + shownInside
                        + " showed it through the wall, "
                        + missedOutside
                        + " lost it from outside)",
                judged > 60 && shownInside == 0 && missedOutside < judged / 4);
    }

    /** The objects of one tile, and what is needed to draw them. */
    private static final class Scene {
        Terrain terrain;
        com.ucm.render.MapRender.Ground[][] ground;
        GroundTextures textures;
        List<Locs3D.Placed> objects = new ArrayList<>();
        int wanted = -1;
        int facing;

        static Scene at(String rootS, int tx, int ty, int wantId) throws Exception {
            Path root = Paths.get(rootS);
            com.ucm.toml.CachePaths paths = com.ucm.toml.CachePaths.from(root);
            Path f = root.resolve("1_patches/region/48_54/region.toml");
            if (!Files.isRegularFile(f)) {
                f = root.resolve("0_jagex/region/48_54/region.toml");
            }
            if (!Files.isRegularFile(f) || !paths.resolved()) {
                return null;
            }
            RegionToml r =
                    RegionToml.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
            Path any = root.resolve("0_jagex/tile/underlay.toml");
            Scene s = new Scene();
            s.terrain = Terrain.of(r, 48, 54);
            s.ground =
                    new com.ucm.render.MapRender(
                                    r,
                                    com.ucm.toml.FloorColours.near(any),
                                    com.ucm.toml.ObjectDefs.near(any))
                            .ground(0);
            s.textures = GroundTextures.from(root.toFile());
            com.ucm.toml.Defs objs = com.ucm.toml.Defs.objects(paths);
            com.ucm.item.ItemCache cache = new com.ucm.item.ItemCache(root.toFile());
            // A block, not a single tile: one wall slab on its own cannot
            // occlude anything, so a window standing a little proud of it
            // peeks round the edge and looks like it is showing through.
            for (int x = tx - 3; x <= tx + 3; x++) {
                for (int y = ty - 3; y <= ty + 3; y++) {
                    RegionToml.Tile tile = r.peek(x, y, 0);
                    if (tile == null) {
                        continue;
                    }
                    for (RegionToml.Loc loc : tile.objects) {
                        com.ucm.toml.Defs.Def d = objs.get(loc.id);
                        if (d == null) {
                            continue;
                        }
                        int mid = d.modelFor(loc.type());
                        ModelDefinition m = mid < 0 ? null : cache.model(mid);
                        if (m == null) {
                            continue;
                        }
                        if (loc.id == wantId && x == tx && y == ty) {
                            s.wanted = s.objects.size();
                            s.facing = loc.rotation() * 512;
                        }
                        s.objects.add(
                                new Locs3D.Placed(
                                        s.objects.size(),
                                        m,
                                        x,
                                        y,
                                        d.width,
                                        d.height,
                                        loc.rotation() * 512,
                                        d.recolours,
                                        Locs3D.kindOf(loc.type()),
                                        0,
                                        d.rotated,
                                        d.modelSizeX,
                                        d.modelSizeHeight,
                                        d.modelSizeY));
                    }
                }
            }
            return s.wanted < 0 ? null : s;
        }
    }

    // ---------------------------------------------------------- contouring ---

    /**
     * A flat plate on the steepest tile in the region must reach the ground at both ends. Read out
     * of the depth buffer rather than computed, because the thing that broke was the wiring and not
     * the interpolation.
     *
     * <p>Straight down is the one camera where depth is a function of height alone, which is what
     * makes two points on the same tile comparable.
     */
    private static void aGroundDecorationBendsToTheTile(Terrain terrain) {
        int[] tile = steepest(terrain);
        double spread = cornerSpread(terrain, tile[0], tile[1]);
        double bend = depthSpreadAcross(terrain, tile[0], tile[1], Locs3D.Kind.GROUND);
        // Depth is height here, so a contoured plate spans very nearly the same
        // range its tile does. Half is a generous floor for the two sample
        // points sitting inside the corners rather than on them.
        check(
                "a ground decoration bends to the tile (corners "
                        + (int) spread
                        + ", plate "
                        + (int) bend
                        + ")",
                spread > 8 && bend > spread / 2);
    }

    /** And the opposite: a bench on a hill stands on it, it does not warp. */
    private static void sceneryStandsOnOneHeight(Terrain terrain) {
        int[] tile = steepest(terrain);
        double bend = depthSpreadAcross(terrain, tile[0], tile[1], Locs3D.Kind.SCENERY);
        check("scenery stands on one height and is not bent (" + (int) bend + ")", bend < 1.0);
    }

    /**
     * Contouring asks the terrain for the height under each vertex, and a decoration on the
     * region's rim has vertices hanging over the side.
     *
     * <p>{@code cornerHeight} guards its top end - the north and east corners genuinely belong to
     * the neighbouring region and it knows how to ask for them - but nothing below zero, where it
     * indexes straight off the array. Contouring was the first caller that could reach that, and
     * the crash is in the drawing path, so it takes down the whole view rather than one object.
     */
    private static void aDecorationOnTheRegionEdgeDoesNotThrow(Terrain terrain) {
        int last = RegionToml.SIZE - 1;
        int[][] rim = {{0, 0}, {last, 0}, {0, last}, {last, last}};
        String where = null;
        for (int[] at : rim) {
            try {
                // Three tiles across on a one-tile footprint, which is ordinary -
                // a model is free to overhang the tiles it occupies, and that
                // overhang is what reaches past the edge of the heightmap. A
                // plate the size of its own tile never can, and a test built on
                // one passes whether the guard is there or not.
                drawOversized(terrain, at[0], at[1]);
            } catch (RuntimeException ex) {
                where = at[0] + "," + at[1] + " " + ex.getClass().getSimpleName();
                break;
            }
        }
        check(
                "a decoration on the region edge draws" + (where == null ? "" : " - " + where),
                where == null);
    }

    /**
     * How much the drawn plate's depth varies between two points near opposite corners of its tile.
     * Zero when the model is rigid, the tile's own relief when it is contoured.
     */
    private static double depthSpreadAcross(Terrain terrain, int tx, int ty, Locs3D.Kind kind) {
        int n = RegionToml.SIZE;
        int w = 400, h = 400;
        List<Locs3D.Placed> one = new ArrayList<>();
        one.add(new Locs3D.Placed(0, flatPlate(), tx, ty, 1, 1, 0, null, kind));

        Surface3D.Camera cam = new Surface3D.Camera();
        cam.pitch = 90;
        cam.yaw = 0;
        cam.zoom = 24;
        Surface3D.Projector aim = Surface3D.projector(cam, w, h);
        double[] centre = aim.project(world(tx + 0.5, n), 0, world(n, ty + 0.5));
        cam.panX = w / 2.0 - centre[0];
        cam.panY = h / 2.0 - centre[1];

        Raster frame = blank(w, h);
        Locs3D.draw(frame, terrain, one, cam, 0, w, h, EnumSet.of(kind), (GroundTextures) null);

        Surface3D.Projector p = Surface3D.projector(cam, w, h);
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        // A fifth in from each corner - inside the plate, far enough apart to
        // see the slope.
        double[][] at = {{0.2, 0.2}, {0.8, 0.2}, {0.2, 0.8}, {0.8, 0.8}};
        for (double[] f : at) {
            double[] q = p.project(world(tx + f[0], n), 0, world(n, ty + f[1]));
            int px = (int) Math.round(q[0]);
            int py = (int) Math.round(q[1]);
            if (px < 0 || py < 0 || px >= w || py >= h) {
                continue;
            }
            double d = frame.depth[py * w + px];
            if (Double.isInfinite(d)) {
                continue;
            }
            lo = Math.min(lo, d);
            hi = Math.max(hi, d);
        }
        return hi < lo ? 0 : hi - lo;
    }

    private static double world(double tile, int n) {
        return (tile - n / 2.0) * Surface3D.TILE;
    }

    private static double world(int n, double tile) {
        return (n / 2.0 - tile) * Surface3D.TILE;
    }

    /** One tile of footprint, three tiles of model, drawn where it overhangs. */
    private static void drawOversized(Terrain terrain, int tx, int ty) {
        ModelDefinition plate = flatPlate();
        int reach = Surface3D.TILE * 3 / 2;
        plate.vertexX = new int[] {-reach, reach, reach, -reach};
        plate.vertexZ = new int[] {-reach, -reach, reach, reach};

        List<Locs3D.Placed> one = new ArrayList<>();
        one.add(new Locs3D.Placed(0, plate, tx, ty, 1, 1, 0, null, Locs3D.Kind.GROUND));
        Raster frame = blank(200, 200);
        Locs3D.draw(
                frame,
                terrain,
                one,
                new Surface3D.Camera(),
                0,
                200,
                200,
                EnumSet.of(Locs3D.Kind.GROUND),
                (GroundTextures) null);
    }

    /**
     * Render type 2 on an untextured face is the client's "hidden" (its lighting marks it -2 and
     * skips it). Drawn anyway, the bank chest's five such faces showed as white triangles inside
     * it.
     */
    private static void aFaceTheClientHidesIsNotDrawn() {
        ModelDefinition plate = flatPlate();
        plate.faceRenderTypes = new byte[] {0, 2};
        Models3D.Lit lit = Models3D.lit(plate, null, null, null);
        check(
                "an untextured face of render type 2 is left out, as the client hides it",
                lit.faces == 1);
        plate.faceRenderTypes = new byte[] {1, 3};
        check(
                "types 1 and 3 untextured are drawn",
                Models3D.lit(plate, null, null, null).faces == 2);
        plate.faceTextures = new short[] {-1, 5};
        check(
                "a textured face of type 3 is hidden, as the client's lighting hides it",
                Models3D.lit(plate, null, null, null).faces == 1);

        Surface3D.Camera camera = new Surface3D.Camera();
        camera.pitch = 89;
        plate.faceTextures = null;
        int[] ink = new int[2];
        for (int i = 0; i < 2; i++) {
            Raster frame = blank(120, 120);
            plate.faceRenderTypes = new byte[] {(byte) (i * 2), (byte) (i * 2)};
            Models3D.draw(
                    frame,
                    plate,
                    Surface3D.projector(camera, 120, 120, 1),
                    0,
                    0,
                    0,
                    128,
                    128,
                    128,
                    0,
                    null,
                    null,
                    null,
                    0,
                    0,
                    null,
                    false);
            ink[i] = inked(frame);
        }
        check(
                "the World Editor's draw paints the plate as type 0 ("
                        + ink[0]
                        + " pixels) and leaves it out as type 2",
                ink[0] > 1000 && ink[1] == 0);
    }

    private static int inked(Raster frame) {
        java.awt.image.BufferedImage img = frame.image();
        int n = 0;
        int ground = img.getRGB(0, 0);
        for (int y = 0; y < img.getHeight(); y++)
            for (int x = 0; x < img.getWidth(); x++) if (img.getRGB(x, y) != ground) n++;
        return n;
    }

    private static ModelDefinition flatPlate() {
        ModelDefinition m = new ModelDefinition();
        m.id = 2;
        int half = Surface3D.TILE / 2;
        m.vertexCount = 4;
        m.vertexX = new int[] {-half, half, half, -half};
        m.vertexY = new int[] {0, 0, 0, 0};
        m.vertexZ = new int[] {-half, -half, half, half};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 0};
        m.faceIndices2 = new int[] {1, 2};
        m.faceIndices3 = new int[] {2, 3};
        m.faceColors = new short[] {(short) 0x1040, (short) 0x1040};
        return m;
    }

    private static double cornerSpread(Terrain terrain, int x, int y) {
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int dx = 0; dx <= 1; dx++) {
            for (int dy = 0; dy <= 1; dy++) {
                double v = terrain.cornerHeight(x + dx, y + dy, 0);
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        }
        return hi - lo;
    }

    private static int[] steepest(Terrain terrain) {
        int[] best = {0, 0};
        double worst = -1;
        for (int x = 0; x < RegionToml.SIZE - 1; x++) {
            for (int y = 0; y < RegionToml.SIZE - 1; y++) {
                double s = cornerSpread(terrain, x, y);
                if (s > worst) {
                    worst = s;
                    best = new int[] {x, y};
                }
            }
        }
        return best;
    }

    private static Terrain load(String root) throws Exception {
        Path base = Paths.get(root);
        Path f = base.resolve("1_patches/region/48_54/region.toml");
        if (!Files.isRegularFile(f)) {
            f = base.resolve("0_jagex/region/48_54/region.toml");
        }
        if (!Files.isRegularFile(f)) {
            return null;
        }
        RegionToml r = RegionToml.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
        return Terrain.of(r, 48, 54);
    }

    /** The region itself, for the bridge rule, alongside the terrain {@link #load} returns. */
    private static RegionToml loadRegion(String root) throws Exception {
        Path base = Paths.get(root);
        Path f = base.resolve("1_patches/region/48_54/region.toml");
        if (!Files.isRegularFile(f)) {
            f = base.resolve("0_jagex/region/48_54/region.toml");
        }
        if (!Files.isRegularFile(f)) {
            return null;
        }
        return RegionToml.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8));
    }

    /**
     * The bridge rule: a deck is stored one plane up, so the ground view has to draw it over the
     * water beneath. Without it a bridge only appears when the editor is switched to the plane it
     * is stored on.
     *
     * <p>Asserted as a difference between two renders of the same ground view - with and without
     * the deck pass - rather than against a colour, so the test does not have to know what a bridge
     * deck is made of. The null-bridge path has to stay pixel-identical to the old renderer, or the
     * rule would be repainting ordinary regions too.
     */
    private static void theBridgeDeckShowsInTheGroundView(String root) throws Exception {
        RegionToml region = loadRegion(root);
        if (region == null) {
            System.out.println("  skip  no region under " + root);
            return;
        }
        Terrain terrain = Terrain.of(region, 48, 54);
        Path any = Paths.get(root).resolve("0_jagex/tile/underlay.toml");
        com.ucm.render.MapRender map =
                new com.ucm.render.MapRender(
                        region,
                        com.ucm.toml.FloorColours.near(any),
                        com.ucm.toml.ObjectDefs.near(any));
        com.ucm.render.MapRender.Ground[][] ground0 = map.ground(0);
        com.ucm.render.MapRender.Ground[][] ground1 = map.ground(1);

        boolean[][] bridge = new boolean[RegionToml.SIZE][RegionToml.SIZE];
        int bridged = 0;
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                if (region.bridge(x, y)) {
                    bridge[x][y] = true;
                    bridged++;
                }
            }
        }
        check("region 48_54 has bridged columns", bridged > 0);

        GroundTextures textures = GroundTextures.from(Paths.get(root).toFile());
        Surface3D.Camera cam = new Surface3D.Camera();
        int w = 640, h = 480;
        int bg = 0xFF14161A;

        Raster plain = Surface3D.render(terrain, ground0, 0, cam, textures, w, h, bg, false, null);
        Raster withDeck =
                Surface3D.render(
                        terrain, ground0, 0, cam, textures, w, h, bg, false, null, bridge, ground1);
        Raster nullBridge =
                Surface3D.render(
                        terrain, ground0, 0, cam, textures, w, h, bg, false, null, null, null);

        check("a bridge deck draws into the ground view", framesDiffer(plain, withDeck));
        check("no bridge info renders identically to before", !framesDiffer(plain, nullBridge));

        // The exchange's flags sit at the floor's own height (plane 1 height
        // 0/7), not a plane step up, so its "deck" must not be painted. Only
        // the exchange's own columns are asked for, to prove none of them paint.
        boolean[][] exchange = new boolean[RegionToml.SIZE][RegionToml.SIZE];
        int exchangeCount = 0;
        for (int x = 21; x <= 29; x++) {
            for (int y = 35; y <= 42; y++) {
                if (bridge[x][y]) {
                    exchange[x][y] = true;
                    exchangeCount++;
                }
            }
        }
        check("region 48_54 exchange has ground-level bridge columns", exchangeCount > 0);
        Raster exchangeFrame =
                Surface3D.render(
                        terrain, ground0, 0, cam, textures, w, h, bg, false, null, exchange,
                        ground1);
        check(
                "the exchange's ground-level bridge does not paint over the floor",
                !framesDiffer(plain, exchangeFrame));

        // The bridge's western end meets a cliff (plane 0 height 30, an
        // underlay with no overlay), so its deck sits at the cliff's height
        // and must still be drawn.
        boolean[][] cliff = new boolean[RegionToml.SIZE][RegionToml.SIZE];
        for (int y = 60; y <= 62; y++) {
            cliff[58][y] = bridge[58][y];
        }
        Raster cliffFrame =
                Surface3D.render(
                        terrain, ground0, 0, cam, textures, w, h, bg, false, null, cliff, ground1);
        check("the bridge's cliff end still draws its deck", framesDiffer(plain, cliffFrame));
    }

    /** True when any pixel differs between two same-sized frames. */
    private static boolean framesDiffer(Raster a, Raster b) {
        if (a.pixels.length != b.pixels.length) {
            return true;
        }
        for (int i = 0; i < a.pixels.length; i++) {
            if (a.pixels[i] != b.pixels[i]) {
                return true;
            }
        }
        return false;
    }

    /**
     * A frame ready to be drawn into.
     *
     * <p>The constructor allocates; {@code clear} is what puts depth at infinity. Skip it and the
     * depth test - {@code d >= depth[idx]} against a buffer of zeroes - rejects every triangle, and
     * the frame comes back empty with nothing having gone wrong.
     */
    private static Raster blank(int w, int h) {
        Raster frame = new Raster(w, h);
        frame.clear(0);
        return frame;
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
