package com.ucm.render;

import com.ucm.GameUnits;
import com.ucm.item.RsHsl;
import com.ucm.model.rl.ModelDefinition;

import java.util.List;

/**
 * One model, placed in the world and drawn into a frame.
 *
 * <p>Npcs and objects differ in where they stand and which model they pick, and in nothing else
 * once that is settled. This is the part that was the same: transform, recolour, texture, shade,
 * rasterise. It was written twice before textures arrived, and adding them twice is how one of the
 * two would have kept rendering fences as flat grey.
 */
public final class Models3D {

    /**
     * Direction towards the light, in world space, shared with the ground.
     *
     * <p>One light for the whole scene is the point. Shading a model by how much it faces the
     * <i>camera</i> - which is what this did - means every surface of every object is lit the same
     * regardless of which way it points, and the whole scene flattens out and shifts as you orbit.
     * A fixed direction is what gives a wall a bright side and a dark one, and it is most of the
     * difference between this looking like a diagram and looking like the game.
     */
    private static final double[] LIGHT = normalise(new double[] {-0.45, 1.0, -0.6});

    private static final double AMBIENT = 0.55;

    /**
     * The client's colour table, built once.
     *
     * <p>65,536 entries, one per packed HSL, each passed through the same gamma the client uses.
     * Brightness 0.8 is what the game ships with; it is the curve, more than any other single
     * number, that makes RuneScape's greens look like RuneScape's greens.
     */
    public static final int[] PALETTE =
            com.ucm.model.rl.JagexColor.createPalette(com.ucm.model.rl.JagexColor.BRIGHTNESS_LOW);

    /**
     * Depth pulled per level of face priority, in pixels.
     *
     * <p>The client has no depth buffer for models. It paints faces back to front, and where two of
     * them are coplanar - a pattern lying on the rug it belongs to - it uses the priority stored
     * per face to decide which paints last. Rug model 12529 is 88 faces at priority 3 over 4 at
     * priority 0, and it has 273 pairs of coplanar faces whose footprints overlap.
     *
     * <p>Resolving those with a depth buffer alone cannot work: coplanar faces differ in depth only
     * by floating-point rounding, so the winner of each pixel is decided by noise and flips as the
     * camera moves. That is the shimmer in the rug patterns.
     *
     * <p>This is not the client's algorithm. It is the priority expressed as a bias instead of an
     * ordering, which settles coplanar faces the same way while keeping the depth buffer that sorts
     * whole objects against each other - something the client does separately, per scene tile. A
     * fifth of a pixel is enormous next to the rounding it has to beat and invisible next to
     * anything else.
     */
    private static final double PRIORITY_BIAS = 0.2;

    /**
     * Which way a front face turns once projected.
     *
     * <p>Chosen by looking, not derived: it depends on the handedness of the projection and on
     * RuneScape’s y growing downward, and backwards it culls exactly the faces it should keep. Two
     * unrelated cases agree on this one. The plate marking the Wilderness Ditch faces the ground
     * and is not there in game; it goes. The rug in 50_54 had a face drawn over its own pattern,
     * hiding it behind a plain panel; that face goes too and the pattern appears. Across three busy
     * regions this moves between 0.03% and 0.21% of the drawn pixels, so it is not quietly deleting
     * scenery.
     */
    private static final double CULL_SIGN = -1;

    /** Below this a length or determinant counts as zero. */
    private static final double NEAR_ZERO = 1e-9;

    /**
     * Face render types: 0 is smooth, 1 flat; untextured faces of type 3 draw too, and type 2 never
     * does. Bit 0 is the client's "do not interpolate across this face".
     */
    private static final int SMOOTH_FACE = 0, FLAT_FACE = 1, UNTEXTURED_ONLY_FACE = 3;

    private static final int FLAT_BIT = 1;

    /** Numbers per face in the flat arrays: positions, shades and texture coordinates. */
    private static final int FACE_POSITIONS = GameUnits.CORNERS * GameUnits.AXES;

    private static final int FACE_UVS = GameUnits.CORNERS * GameUnits.UV;

    /**
     * Ground height at a point, for models that bend to the land under them.
     *
     * <p>A ground decoration is authored flat and the client bends it onto the tile. Placing it
     * rigidly at one height instead leaves a path or a rug cutting through the hill it lies on -
     * 367 of the 1,537 ground decorations at home sit on a tile whose corners differ, one of them
     * by 336 units.
     */
    public interface Contour {
        double heightAt(double worldX, double worldZ);
    }

    /**
     * How far a model reaches from its own origin, cached per model.
     *
     * <p>For deciding whether it can possibly touch the frame before paying to transform it.
     * Identity-keyed because the models are shared - one tree model stands in for every tree in the
     * region - so a few hundred entries cover a few thousand objects.
     *
     * <p>Reached from every render worker, so it has to be safe to write from several at once. It
     * was a plain map on the stated grounds that only the drawing thread touched it; once the
     * object pass split into bands that stopped being true, and a racing put is not merely a lost
     * cache entry - a torn read hands back the wrong radius, the band culls a model it should have
     * drawn, and a few pixels quietly go missing at a band boundary. That is exactly how this was
     * found.
     */
    private static final java.util.Map<ModelDefinition, Double> RADIUS = perModel();

    /**
     * A table of something worked out from a model, kept while the model is in use.
     *
     * <p>Weak keys, because every scene the World Editor builds makes models of its own. Held
     * strongly, each table kept every model ever drawn: an hour of editing across eleven regions
     * filled the engine's 2 GB with about 28,000 of them (0.6.6). ModelDefinition keeps Object's
     * equals and hashCode, so a WeakHashMap matches by identity, as the IdentityHashMap it replaces
     * did. Synchronized because the render workers share it, and a WeakHashMap tidies itself even
     * on a get.
     */
    private static <V> java.util.Map<ModelDefinition, V> perModel() {
        return java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    }

    /** Radius of the model's bounding sphere about its origin, in model units. */
    public static double radius(ModelDefinition model) {
        Double known = RADIUS.get(model);
        if (known != null) {
            return known;
        }
        double worst = 0;
        for (int i = 0; i < model.vertexCount; i++) {
            double x = model.vertexX[i], y = model.vertexY[i], z = model.vertexZ[i];
            worst = Math.max(worst, x * x + y * y + z * z);
        }
        double r = Math.sqrt(worst);
        RADIUS.put(model, r);
        return r;
    }

    /** Models already asked about, alongside {@link #RADIUS}. */
    private static final java.util.Map<ModelDefinition, Boolean> FLAT = perModel();

    /**
     * Whether the model has no height at all - every vertex on one plane.
     *
     * <p>645 of this cache’s 29,594 object models are like this: mud patches, tracks, swamp
     * bubbles, the plate that marks the Wilderness Ditch. They are decals, and placed at ground
     * height they are exactly coplanar with the terrain, which a depth buffer cannot separate - the
     * two speckle through each other in ragged patches.
     *
     * <p>The kind alone does not find them. A ground decoration is type 22 and was already lifted,
     * but the ditch is filed as ordinary scenery, type 10, and nothing about its type says it lies
     * flat. Its geometry does.
     */
    public static boolean flat(ModelDefinition model) {
        Boolean known = FLAT.get(model);
        if (known != null) {
            return known;
        }
        boolean level = true;
        for (int i = 0; i < model.vertexCount; i++) {
            if (model.vertexY[i] != model.vertexY[0]) {
                level = false;
                break;
            }
        }
        // A model with nothing in it is not a decal; leave it alone.
        boolean answer = level && model.vertexCount > 0 && model.faceCount > 0;
        FLAT.put(model, answer);
        return answer;
    }

    /**
     * Per-vertex working space, reused across draws.
     *
     * <p>Four arrays per model per frame, over a couple of thousand models, was about six megabytes
     * of garbage every frame for numbers that are dead by the time the model is drawn. Reused
     * instead - the renderer is single-threaded, and these never outlive one call.
     */
    /**
     * One set per thread.
     *
     * <p>These were static, on the stated grounds that the renderer is single-threaded. It is not
     * any more: the object pass draws bands of the frame in parallel, and two threads transforming
     * different models into one set of buffers would each read the other's vertices. Per-thread
     * keeps the "allocate nothing in the hot loop" property that the buffers exist for - a worker
     * reuses its own set for every model it ever draws.
     */
    private static final class Scratch {
        double[] sx = new double[0];
        double[] sy = new double[0];
        double[] sz = new double[0];
        double[] lit = new double[0];

        /** One projected point, so projecting a vertex allocates nothing. */
        final double[] point = new double[GameUnits.AXES];

        void reserve(int n) {
            if (sx.length >= n) {
                return;
            }
            sx = new double[n];
            sy = new double[n];
            sz = new double[n];
            lit = new double[n];
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private Models3D() {}

    /**
     * Unit vertex normals for a model, worked out once.
     *
     * <p>Rotating a vector does not change its length, so a normal that is unit length in model
     * space is still unit length however the object is turned. Normalising after the turn meant a
     * square root and three divisions for every vertex of every object on every frame.
     */
    /**
     * Shared across threads, so it cannot be a plain IdentityHashMap any more - two workers meeting
     * a model for the first time at the same moment would resize it underneath each other. The
     * value is derived from the model and identical whoever computes it, so a racing pair simply
     * both compute it and one wins; what has to be safe is the map itself.
     */
    private static final java.util.Map<ModelDefinition, double[]> NORMALS = perModel();

    private static double[] normalsOf(ModelDefinition model) {
        double[] known = NORMALS.get(model);
        if (known != null) {
            return known;
        }
        if (model.vertexNormals == null) {
            return null;
        }
        double[] out = new double[model.vertexCount * GameUnits.AXES];
        for (int i = 0; i < model.vertexCount; i++) {
            com.ucm.model.rl.VertexNormal vn = model.vertexNormals[i];
            if (vn == null) {
                continue;
            }
            double len =
                    Math.sqrt((double) vn.x * vn.x + (double) vn.y * vn.y + (double) vn.z * vn.z);
            if (len < NEAR_ZERO) {
                continue;
            }
            int at = i * GameUnits.AXES;
            out[at] = vn.x / len;
            out[at + 1] = vn.y / len;
            out[at + 2] = vn.z / len;
        }
        NORMALS.put(model, out);
        return out;
    }

    private static double[] normalise(double[] v) {
        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < NEAR_ZERO) {
            return new double[] {0, 1, 0};
        }
        return new double[] {v[0] / len, v[1] / len, v[2] / len};
    }

    /**
     * Draws a model standing at a world point.
     *
     * @param facing client angle units, 0..2047, zero facing south
     * @param scaleW ground scaling in 128ths; {@code 128} for life size
     * @param scaleH vertical scaling in 128ths
     * @param lift depth pulled towards the camera, for anything lying flat on the ground and
     *     otherwise tying with it for the same pixels
     */
    public static void draw(
            Raster frame,
            ModelDefinition model,
            Surface3D.Projector p,
            double originX,
            double originY,
            double originZ,
            int scaleW,
            int scaleH,
            int facing,
            List<int[]> recolours,
            GroundTextures textures,
            int id,
            double lift) {
        draw(
                frame, model, p, originX, originY, originZ, scaleW, scaleH, facing, recolours,
                textures, id, lift, null);
    }

    /** The same, bent onto the ground beneath it - see {@link Contour}. */
    public static void draw(
            Raster frame,
            ModelDefinition model,
            Surface3D.Projector p,
            double originX,
            double originY,
            double originZ,
            int scaleW,
            int scaleH,
            int facing,
            List<int[]> recolours,
            GroundTextures textures,
            int id,
            double lift,
            Contour contour) {
        draw(
                frame, model, p, originX, originY, originZ, scaleW, scaleH, facing, recolours,
                textures, id, lift, contour, false);
    }

    /**
     * The same, optionally mirrored - the object definition's opcode 62.
     *
     * <p>Flipped as it is transformed rather than by cloning the model: a mirrored model is shared
     * by every copy of the object, and cloning it would mean rebuilding geometry for hundreds of
     * objects every frame.
     */
    public static void draw(
            Raster frame,
            ModelDefinition model,
            Surface3D.Projector p,
            double originX,
            double originY,
            double originZ,
            int scaleW,
            int scaleH,
            int facing,
            List<int[]> recolours,
            GroundTextures textures,
            int id,
            double lift,
            Contour contour,
            boolean mirrored) {
        draw(
                frame, model, p, originX, originY, originZ, scaleW, scaleH, scaleW, facing,
                recolours, textures, id, lift, contour, mirrored);
    }

    /**
     * The same, with the two ground axes scaled independently.
     *
     * <p>Npcs scale both together; objects do not, and a hedge stretched on one axis is the
     * difference between a hedge and a bush.
     */
    public static void draw(
            Raster frame,
            ModelDefinition model,
            Surface3D.Projector p,
            double originX,
            double originY,
            double originZ,
            int scaleX,
            int scaleH,
            int scaleZ,
            int facing,
            List<int[]> recolours,
            GroundTextures textures,
            int id,
            double lift,
            Contour contour,
            boolean mirrored) {
        draw(
                frame, model, p, originX, originY, originZ, scaleX, scaleH, scaleZ, facing,
                recolours, null, textures, id, lift, contour, mirrored);
    }

    /**
     * The same, with the definition's texture swaps applied.
     *
     * <p>{@code retexture} is the texture-side twin of {@code replace_color}: one model serves
     * several definitions and the swap is what tells them apart. 681 of the cache's objects carry
     * one.
     */
    public static void draw(
            Raster frame,
            ModelDefinition model,
            Surface3D.Projector p,
            double originX,
            double originY,
            double originZ,
            int scaleX,
            int scaleH,
            int scaleZ,
            int facing,
            List<int[]> recolours,
            List<int[]> retextures,
            GroundTextures textures,
            int id,
            double lift,
            Contour contour,
            boolean mirrored) {
        if (frame == null || model == null || model.faceCount == 0 || model.vertexCount == 0) {
            return;
        }
        double sx0 = GameUnits.scale(scaleX);
        double sh = GameUnits.scale(scaleH);
        double sz0 = GameUnits.scale(scaleZ);
        double yaw = GameUnits.radians(facing);
        double sinF = Math.sin(yaw), cosF = Math.cos(yaw);

        // The client's own normals, averaged over the faces meeting at each
        // vertex. Cached on the model, so a model shared by three hundred
        // objects pays for this once.
        model.computeNormals();
        double[] unit = normalsOf(model);

        int count = model.vertexCount;
        Scratch scratch = SCRATCH.get();
        scratch.reserve(count);
        double[] sx = scratch.sx;
        double[] sy = scratch.sy;
        double[] sz = scratch.sz;
        double[] vlit = scratch.lit;
        final double[] POINT = scratch.point;
        for (int i = 0; i < count; i++) {
            // Models are Y-down: positive Y points at the floor, so up is -Y.
            double vx = model.vertexX[i] * sx0;
            double vy = -model.vertexY[i] * sh;
            double vz = model.vertexZ[i] * sz0 * (mirrored ? -1 : 1);

            // The client's rotation, in the client's frame where +z runs north.
            double rx = vx * cosF + vz * sinF;
            double northward = vz * cosF - vx * sinF;

            // This view's +z runs south, which is what puts north at the top.
            double wx = originX + rx;
            double wz = originZ - northward;
            double base = contour == null ? originY : -contour.heightAt(wx, wz);
            p.project(wx, base + vy, wz, POINT);
            sx[i] = POINT[0];
            sy[i] = POINT[1];
            sz[i] = POINT[2] - lift;

            vlit[i] = AMBIENT;
            if (unit != null) {
                // Through the same turn and the same axis flips the vertices
                // take, or a model's lighting rotates against the model.
                int at = i * GameUnits.AXES;
                double nx = unit[at];
                double ny = -unit[at + 1];
                double nz = unit[at + 2] * (mirrored ? -1 : 1);
                double nrx = nx * cosF + nz * sinF;
                double nnorth = nz * cosF - nx * sinF;
                // Unit length already, and turning does not change that, so there is
                // no square root to take per vertex per frame - see normalsOf.
                double outZ = -nnorth;
                double lambert = nrx * LIGHT[0] + ny * LIGHT[1] + outZ * LIGHT[2];
                vlit[i] = AMBIENT + (1 - AMBIENT) * Math.max(0, lambert);
            }
        }

        // The recolour path copies the whole colour array; most objects have no
        // recolours at all, and copying a quarter of a million shorts a frame to
        // change none of them is most of what it cost.
        short[] colours =
                recolours == null || recolours.isEmpty()
                        ? model.faceColors
                        : com.ucm.item.ItemRenderer.effectiveColours(model, recolours);
        // Same reasoning as the colours above: copying the array to change
        // nothing is most of what a swap-free model would cost.
        short[] faceTextures = model.faceTextures;
        if (faceTextures != null && retextures != null && !retextures.isEmpty()) {
            faceTextures = java.util.Arrays.copyOf(faceTextures, faceTextures.length);
            for (int[] pair : retextures) {
                short from = (short) pair[0], to = (short) pair[1];
                for (int i = 0; i < faceTextures.length; i++) {
                    if (faceTextures[i] == from) faceTextures[i] = to;
                }
            }
        }
        if (colours == null) {
            return;
        }
        boolean decal = flat(model);
        // A reflection reverses winding, so a mirrored model’s front faces turn
        // the other way. Nothing read winding until the cull below did, which is
        // why mirroring rendered nothing the moment it was added.
        double cullSign = mirrored ? -CULL_SIGN : CULL_SIGN;
        for (int f = 0; f < model.faceCount; f++) {
            // A reflection reverses winding, but nothing here reads it: the
            // rasteriser's barycentric signs cancel against a negative area, so
            // it draws both faces of everything. Swapping two indices per face
            // was measurably a no-op, so it is not done. Lighting is handled
            // where the normals are: a reflection transforms them by itself.
            int a = model.faceIndices1[f], b = model.faceIndices2[f], c = model.faceIndices3[f];
            if (a >= count || b >= count || c >= count) {
                continue;
            }
            // 255 is the cache's "invisible"; anything under it is a real
            // opacity, and treating the whole range as solid is what turns a
            // worn patch of floor into a black stain.
            int clear = clearOf(model, f);
            if (clear == GameUnits.FULLY_CLEAR
                    || !drawn(model, f, faceTextures == null ? -1 : faceTextures[f])) {
                continue;
            }
            double alpha = 1 - clear / (double) GameUnits.FULLY_CLEAR;
            // Flat where the model asks for it, smooth otherwise. Bit 0 of the
            // render type is the client's "do not interpolate across this face",
            // and honouring it keeps hard edges hard - a crate should have three
            // distinct sides, not one rounded one.
            boolean flat = flatFace(model, f);
            double la = vlit[a], lb = vlit[b], lc = vlit[c];
            if (flat) {
                double mean = (la + lb + lc) / GameUnits.CORNERS;
                la = lb = lc = mean;
            }

            // A decal is one plane and single sided. The client culls a face
            // by the winding of its projection, so a plate whose one side faces
            // the ground is simply not there when you look down at it; drawing
            // it anyway is what put a grey strip along the Wilderness Ditch.
            // Limited to flat models on purpose - a closed model hides its own
            // back faces behind the depth buffer, so culling those would only
            // risk losing geometry to a winding this does not otherwise read.
            if (decal) {
                double turn = (sx[b] - sx[a]) * (sy[c] - sy[a]) - (sy[b] - sy[a]) * (sx[c] - sx[a]);
                if (turn * cullSign <= 0) {
                    continue;
                }
            }

            // Coplanar faces are separated by their stored priority rather
            // than left to the rounding in their depths - see PRIORITY_BIAS.
            double bias = priorityOf(model, f) * PRIORITY_BIAS * p.depthPerPixel();
            double za = sz[a] - bias, zb = sz[b] - bias, zc = sz[c] - bias;
            // The same separation for a capture, which cannot bake it in: it is
            // worth a different depth at every camera - see TriangleSink.
            frame.priorityHint(priorityOf(model, f) * PRIORITY_BIAS);

            int texture = faceTextures == null ? -1 : faceTextures[f];
            int[] texels = texture < 0 || textures == null ? null : textures.texels(texture);
            if (texels != null) {
                drawTextured(
                        frame,
                        model,
                        f,
                        a,
                        b,
                        c,
                        sx,
                        sy,
                        sz,
                        za,
                        zb,
                        zc,
                        la,
                        lb,
                        lc,
                        texels,
                        textures.size(),
                        id,
                        alpha,
                        textures.offset(texture));
                continue;
            }
            // Lightness moves, hue and saturation do not - the client's way.
            int packed = colours[f] & RsHsl.MASK;
            int hueSat = packed & RsHsl.HUE_SATURATION_MASK;
            int baseLum = packed & RsHsl.LIGHTNESS_MASK;
            frame.hslTriangle(
                    id,
                    sx[a],
                    sy[a],
                    za,
                    baseLum * la,
                    sx[b],
                    sy[b],
                    zb,
                    baseLum * lb,
                    sx[c],
                    sy[c],
                    zc,
                    baseLum * lc,
                    hueSat,
                    PALETTE,
                    alpha);
        }
        frame.priorityHint(0); // nothing after this model inherits its last face's
    }

    /**
     * A model lit and coloured as {@link #draw} lights it standing at the origin facing south, life
     * size - which is how a preview draws it - for drawing somewhere else. The desktop shell's
     * Browser turns it on the graphics card.
     *
     * <p>Everything here is fixed by the model and the scene's one light, not by the camera, so it
     * is worked out once per model instead of once per frame. What a camera does decide is left to
     * whoever draws it: the projection, the cull of a decal's back (see {@link #flat}), and the
     * priority bias (see {@link #PRIORITY_BIAS}), which is in pixels.
     */
    public static final class Lit {
        /** Faces drawn, in model order - the order they are painted in. */
        public int faces;

        /** World space, the renderer's axes: y up, +z south. Nine per face. */
        public float[] positions;

        /**
         * Three per face. Lightness 0..127 for a coloured face, as {@code hslTriangle} interpolates
         * it; for a textured face the tint its texels are multiplied by.
         */
        public float[] shade;

        /** Texture coordinates, six per face; zero on a coloured face. */
        public float[] uvs;

        /** Hue and saturation bits of a coloured face; unused on a textured one. */
        public int[] hueSat;

        /** The texture a face samples, retextures applied, or -1 for a colour. */
        public int[] texture;

        /** The cache's transparency byte, 0 solid to 254. */
        public int[] clear;

        public int[] priority;

        /** A model with no height: single-sided, culled by its projected winding. */
        public boolean decal;

        /** Reflected, which turns a decal's kept side over - see draw's cullSign. */
        public boolean mirrored;

        /** Furthest vertex from the origin, at least 1. */
        public double radius;

        /** Depth pulled per level of face priority, in pixels - see PRIORITY_BIAS. */
        public static final double PRIORITY_PIXELS = PRIORITY_BIAS;
    }

    /** See {@link Lit}. The same steps as {@link #draw}, facing 0, life size, not mirrored. */
    public static Lit lit(
            ModelDefinition model,
            List<int[]> recolours,
            List<int[]> retextures,
            GroundTextures textures) {
        return lit(
                model,
                recolours,
                retextures,
                textures,
                GameUnits.LIFE_SIZE,
                GameUnits.LIFE_SIZE,
                GameUnits.LIFE_SIZE,
                false);
    }

    /**
     * The same, scaled and mirrored as {@link #draw} scales and mirrors: an object's {@code
     * model_size}, an npc's {@code scale_width} and {@code scale_height}, an object's reflection.
     * Uneven, they change the shape, not only the size.
     */
    public static Lit lit(
            ModelDefinition model,
            List<int[]> recolours,
            List<int[]> retextures,
            GroundTextures textures,
            int scaleX,
            int scaleH,
            int scaleZ,
            boolean mirrored) {
        double sx0 = GameUnits.scale(scaleX);
        double sh = GameUnits.scale(scaleH);
        double sz0 = GameUnits.scale(scaleZ);
        double flip = mirrored ? -1 : 1;
        // Nothing here goes through the per-model caches draw() uses. Those hold
        // every model they meet, which suits a region's few hundred shared ones;
        // a browser makes a fresh merged model for each definition picked, and
        // would pile them up for as long as the app stays open.
        Lit out = new Lit();
        double reach = 0;
        boolean level = model != null && model.vertexCount > 0;
        for (int i = 0; model != null && i < model.vertexCount; i++) {
            double x = model.vertexX[i] * sx0,
                    y = model.vertexY[i] * sh,
                    z = model.vertexZ[i] * sz0;
            reach = Math.max(reach, x * x + y * y + z * z);
            level &= model.vertexY[i] == model.vertexY[0];
        }
        out.radius = Math.max(1, Math.sqrt(reach));
        if (model == null || model.faceCount == 0 || model.vertexCount == 0) {
            out.positions = new float[0];
            out.shade = new float[0];
            out.uvs = new float[0];
            out.hueSat = new int[0];
            out.texture = new int[0];
            out.clear = new int[0];
            out.priority = new int[0];
            return out;
        }
        model.computeNormals();
        int count = model.vertexCount;
        double[] vlit = new double[count];
        for (int i = 0; i < count; i++) {
            vlit[i] = AMBIENT;
            com.ucm.model.rl.VertexNormal vn =
                    model.vertexNormals == null ? null : model.vertexNormals[i];
            double len =
                    vn == null
                            ? 0
                            : Math.sqrt(
                                    (double) vn.x * vn.x
                                            + (double) vn.y * vn.y
                                            + (double) vn.z * vn.z);
            if (model.vertexNormals != null && len >= NEAR_ZERO) {
                // normalsOf's unit normal, through draw's axis flips. Not
                // rescaled with the vertices: draw does not either.
                double nx = vn.x / len;
                double ny = -(vn.y / len);
                double outZ = -(vn.z / len * flip);
                double lambert = nx * LIGHT[0] + ny * LIGHT[1] + outZ * LIGHT[2];
                vlit[i] = AMBIENT + (1 - AMBIENT) * Math.max(0, lambert);
            } else if (model.vertexNormals != null) {
                // normalsOf leaves a zero-length normal at zero: lambert 0.
                vlit[i] = AMBIENT;
            }
        }
        short[] colours =
                recolours == null || recolours.isEmpty()
                        ? model.faceColors
                        : com.ucm.item.ItemRenderer.effectiveColours(model, recolours);
        short[] faceTextures = model.faceTextures;
        if (faceTextures != null && retextures != null && !retextures.isEmpty()) {
            faceTextures = java.util.Arrays.copyOf(faceTextures, faceTextures.length);
            for (int[] pair : retextures) {
                short from = (short) pair[0], to = (short) pair[1];
                for (int i = 0; i < faceTextures.length; i++) {
                    if (faceTextures[i] == from) faceTextures[i] = to;
                }
            }
        }
        out.decal = level && model.faceCount > 0;
        out.mirrored = mirrored;
        int n = model.faceCount;
        float[] pos = new float[n * FACE_POSITIONS],
                shade = new float[n * GameUnits.CORNERS],
                uvs = new float[n * FACE_UVS];
        int[] hueSat = new int[n], texture = new int[n], clear = new int[n], priority = new int[n];
        int k = 0;
        for (int f = 0; f < n && colours != null; f++) {
            int a = model.faceIndices1[f], b = model.faceIndices2[f], c = model.faceIndices3[f];
            if (a >= count || b >= count || c >= count) {
                continue;
            }
            int see = clearOf(model, f);
            if (see == GameUnits.FULLY_CLEAR
                    || !drawn(model, f, faceTextures == null ? -1 : faceTextures[f])) {
                continue;
            }
            double la = vlit[a], lb = vlit[b], lc = vlit[c];
            if (flatFace(model, f)) {
                double mean = (la + lb + lc) / GameUnits.CORNERS;
                la = lb = lc = mean;
            }
            int[] corners = {a, b, c};
            for (int j = 0; j < GameUnits.CORNERS; j++) {
                int v = corners[j];
                int at = k * FACE_POSITIONS + j * GameUnits.AXES;
                // Models are y-down and this view's +z runs south - see draw.
                pos[at] = (float) (model.vertexX[v] * sx0);
                pos[at + 1] = (float) (-model.vertexY[v] * sh);
                pos[at + 2] = (float) (-(model.vertexZ[v] * sz0 * flip));
            }
            int shadeAt = k * GameUnits.CORNERS;
            int tex = faceTextures == null ? -1 : faceTextures[f];
            int[] texels = tex < 0 || textures == null ? null : textures.texels(tex);
            if (texels != null) {
                // uvCache's numbers for this face, worked out without keeping them.
                int coord = model.textureCoords == null ? -1 : model.textureCoords[f];
                int origin = a, along = b, up = c;
                if (coord >= 0 && model.texIndices1 != null && coord < model.numTextureFaces) {
                    origin = model.texIndices1[coord];
                    along = model.texIndices2[coord];
                    up = model.texIndices3[coord];
                }
                if (origin >= count || along >= count || up >= count) {
                    continue; // drawTextured draws nothing for these
                }
                for (int j = 0; j < GameUnits.CORNERS; j++) {
                    double[] at = uv(model, origin, along, up, corners[j]);
                    int uvAt = k * FACE_UVS + j * GameUnits.UV;
                    uvs[uvAt] = (float) at[0];
                    uvs[uvAt + 1] = (float) at[1];
                }
                shade[shadeAt] = (float) la;
                shade[shadeAt + 1] = (float) lb;
                shade[shadeAt + 2] = (float) lc;
                texture[k] = tex;
            } else {
                int packed = colours[f] & RsHsl.MASK;
                int baseLum = packed & RsHsl.LIGHTNESS_MASK;
                hueSat[k] = packed & RsHsl.HUE_SATURATION_MASK;
                shade[shadeAt] = (float) (baseLum * la);
                shade[shadeAt + 1] = (float) (baseLum * lb);
                shade[shadeAt + 2] = (float) (baseLum * lc);
                texture[k] = -1;
            }
            clear[k] = see;
            priority[k] = priorityOf(model, f);
            k++;
        }
        out.faces = k;
        out.positions = java.util.Arrays.copyOf(pos, k * FACE_POSITIONS);
        out.shade = java.util.Arrays.copyOf(shade, k * GameUnits.CORNERS);
        out.uvs = java.util.Arrays.copyOf(uvs, k * FACE_UVS);
        out.hueSat = java.util.Arrays.copyOf(hueSat, k);
        out.texture = java.util.Arrays.copyOf(texture, k);
        out.clear = java.util.Arrays.copyOf(clear, k);
        out.priority = java.util.Arrays.copyOf(priority, k);
        return out;
    }

    /**
     * Whether the client draws face [f] at all. Its lighting (ItemSpriteFactory's port of it) draws
     * an untextured face of render type 0 (smooth), 1 (flat) or 3, a textured one only of type 0 or
     * 1, and hides the rest. The bank chest's five type 2 faces, untextured, drew here in their
     * placeholder white: the "white triangles" inside the chests at home.
     */
    static boolean drawn(ModelDefinition model, int f, int texture) {
        int type = model.faceRenderTypes == null ? SMOOTH_FACE : model.faceRenderTypes[f];
        return type == SMOOTH_FACE
                || type == FLAT_FACE
                || (type == UNTEXTURED_ONLY_FACE && texture < 0);
    }

    private static boolean flatFace(ModelDefinition model, int f) {
        return model.faceRenderTypes != null && (model.faceRenderTypes[f] & FLAT_BIT) != 0;
    }

    /** Face [f]'s transparency, 0 (opaque) to {@link GameUnits#FULLY_CLEAR}. */
    private static int clearOf(ModelDefinition model, int f) {
        return model.faceTransparencies == null
                ? 0
                : Byte.toUnsignedInt(model.faceTransparencies[f]);
    }

    private static int priorityOf(ModelDefinition model, int f) {
        return model.faceRenderPriorities == null
                ? 0
                : Byte.toUnsignedInt(model.faceRenderPriorities[f]);
    }

    /**
     * A textured face, mapped the way the client maps one.
     *
     * <p>A model does not store uv coordinates. It stores a <i>texture triangle</i> - three of its
     * own vertices - and the texture is understood to be pinned to it with the first at the origin
     * and the other two at the unit corners. Any face using that texture takes its uv from where
     * its corners fall in that triangle's plane, which is why one triangle can texture a whole run
     * of faces without repeating itself.
     *
     * <p>Solved in model space rather than after projection: rotation, scaling and translation are
     * all affine, and affine transforms leave these coefficients alone. Doing it after projection
     * would work too and cost three more transforms per face for the same answer.
     */
    private static void drawTextured(
            Raster frame,
            ModelDefinition model,
            int f,
            int a,
            int b,
            int c,
            double[] sx,
            double[] sy,
            double[] sz,
            double za,
            double zb,
            double zc,
            double la,
            double lb,
            double lc,
            int[] texels,
            int size,
            int id,
            double alpha,
            int scroll) {
        int coord = model.textureCoords == null ? -1 : model.textureCoords[f];
        int origin = a, along = b, up = c;
        if (coord >= 0 && model.texIndices1 != null && coord < model.numTextureFaces) {
            origin = model.texIndices1[coord];
            along = model.texIndices2[coord];
            up = model.texIndices3[coord];
        }
        if (origin >= model.vertexCount || along >= model.vertexCount || up >= model.vertexCount) {
            return;
        }
        // Solved once per model, not once per frame. The solve is in model
        // space and every transform applied after it is affine, so the answer
        // cannot change as the camera moves - and it was being redone three
        // times per textured face on every object, every frame.
        double[] cached = uvCache(model);
        int at = f * FACE_UVS, atB = at + GameUnits.UV, atC = atB + GameUnits.UV;
        frame.texturedTriangle(
                id,
                sx[a],
                sy[a],
                za,
                cached[at],
                cached[at + 1],
                la,
                sx[b],
                sy[b],
                zb,
                cached[atB],
                cached[atB + 1],
                lb,
                sx[c],
                sy[c],
                zc,
                cached[atC],
                cached[atC + 1],
                lc,
                texels,
                size,
                alpha,
                GroundTextures.offsetU(scroll),
                GroundTextures.offsetV(scroll));
    }

    /** Where a vertex falls in the texture triangle's own plane. */
    /**
     * Texture coordinates for every face of a model, worked out once.
     *
     * <p>Six numbers a face - u and v at each corner - keyed by model, so the one tree model
     * standing in for every tree in the region pays for this once rather than once per tree per
     * frame.
     */
    private static final java.util.Map<ModelDefinition, double[]> UVS = perModel();

    private static double[] uvCache(ModelDefinition model) {
        double[] known = UVS.get(model);
        if (known != null) {
            return known;
        }
        double[] out = new double[model.faceCount * FACE_UVS];
        for (int f = 0; f < model.faceCount; f++) {
            int a = model.faceIndices1[f], b = model.faceIndices2[f];
            int c = model.faceIndices3[f];
            int coord = model.textureCoords == null ? -1 : model.textureCoords[f];
            int origin = a, along = b, up = c;
            if (coord >= 0 && model.texIndices1 != null && coord < model.numTextureFaces) {
                origin = model.texIndices1[coord];
                along = model.texIndices2[coord];
                up = model.texIndices3[coord];
            }
            if (origin >= model.vertexCount
                    || along >= model.vertexCount
                    || up >= model.vertexCount
                    || a >= model.vertexCount
                    || b >= model.vertexCount
                    || c >= model.vertexCount) {
                continue;
            }
            double[] ua = uv(model, origin, along, up, a);
            double[] ub = uv(model, origin, along, up, b);
            double[] uc = uv(model, origin, along, up, c);
            int at = f * FACE_UVS;
            System.arraycopy(ua, 0, out, at, GameUnits.UV);
            System.arraycopy(ub, 0, out, at + GameUnits.UV, GameUnits.UV);
            System.arraycopy(uc, 0, out, at + 2 * GameUnits.UV, GameUnits.UV);
        }
        UVS.put(model, out);
        return out;
    }

    private static double[] uv(ModelDefinition m, int p, int q, int r, int v) {
        double e1x = m.vertexX[q] - m.vertexX[p];
        double e1y = m.vertexY[q] - m.vertexY[p];
        double e1z = m.vertexZ[q] - m.vertexZ[p];
        double e2x = m.vertexX[r] - m.vertexX[p];
        double e2y = m.vertexY[r] - m.vertexY[p];
        double e2z = m.vertexZ[r] - m.vertexZ[p];
        double dx = m.vertexX[v] - m.vertexX[p];
        double dy = m.vertexY[v] - m.vertexY[p];
        double dz = m.vertexZ[v] - m.vertexZ[p];

        double a = e1x * e1x + e1y * e1y + e1z * e1z;
        double b = e1x * e2x + e1y * e2y + e1z * e2z;
        double c = e2x * e2x + e2y * e2y + e2z * e2z;
        double d1 = dx * e1x + dy * e1y + dz * e1z;
        double d2 = dx * e2x + dy * e2y + dz * e2z;
        double det = a * c - b * b;
        if (Math.abs(det) < NEAR_ZERO) {
            return new double[] {0, 0};
        }
        return new double[] {(c * d1 - b * d2) / det, (a * d2 - b * d1) / det};
    }
}
