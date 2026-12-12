/*
 * NOT vendored. Everything else in this package is RuneLite code kept verbatim
 * (BSD 2-Clause); this file is UltimateCacheManager's own.
 *
 * It lives here rather than in com.ucm.item because Model, Graphics3D and
 * ItemSpriteFactory.getModel are package-private, and reaching them by widening
 * the vendored classes would be a bigger change to borrowed code than adding one
 * file beside them.
 */
package com.ucm.model.rl;

import com.ucm.GameUnits;
import com.ucm.render.Rgb;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;

/**
 * Draws an item through the client's own rasteriser, at any size and any angle.
 *
 * <p>{@link ItemSpriteFactory} answers one question exactly - what does this look like in an
 * inventory slot - and answers it at 36x32 because that is the slot. Two things the editor needs
 * are outside that: a view you can turn, and a large view that is still the real pixels rather than
 * a blown-up thumbnail. Both are the same render with a different camera, so both are here.
 *
 * <p>What this is <em>not</em> is a second renderer. The model preparation ({@link
 * ItemSpriteFactory#getModel}) and the rasteriser ({@link Graphics3D}) are the client's, untouched
 * - which is the entire point, because it is what brings textures with it. Only the camera is ours.
 *
 * <h2>What it leaves out</h2>
 *
 * The factory also composites the noted-item scroll, placeholder ghosts, borders and drop shadows
 * over the model. Those are 36x32 sprite overlays and do not scale, so they are not drawn here. For
 * the true slot icon, overlays included, use {@code ItemIcon} - this is for looking at the model
 * itself.
 */
public final class ModelRasteriser {

    /** What the client adds to an item's own ambient and contrast before lighting it. */
    private static final int AMBIENT_BASE = 64, CONTRAST_BASE = 768;

    /** The camera stands at least this many radii out, so no vertex passes behind it. */
    private static final int CAMERA_RADII = 2;

    /** How much of the smaller side of the view a model fills at zoom 1, and the least zoom. */
    private static final double FILL = 0.42, MIN_ZOOM = 0.02;

    /** The client's own icon geometry: a 36x32 slot with the camera at (16, 16). */
    private static final int ICON_WIDTH = 36;

    private static final int ICON_HEIGHT = 32;
    private static final int ICON_CENTRE_X = 16;
    private static final int ICON_CENTRE_Y = 16;

    /** {@code Graphics3D.Rasterizer3D_zoom}'s default, which the icon relies on. */
    private static final int ICON_ZOOM = 512;

    private final ItemProvider items;
    private final ModelProvider models;
    private final Graphics3D graphics;
    private final RSTextureProvider textureProvider;

    private int[] buffer = new int[0];

    /**
     * The lit model, kept between frames.
     *
     * <p>Not an optimisation to skip lightly: every {@link Model} allocates roughly twelve
     * megabytes of sorting tables in its constructor, so building one per repaint would turn a drag
     * into a stream of large allocations. It survives rotation because the client bakes lighting
     * into the model once and passes the angles to the draw call, so turning the item costs
     * nothing.
     */
    private String litKey;

    private Model lit;

    /** Item, revision and angles that {@link #lit} was last lit for. */
    private String viewLitKey;

    /** The model with recolours and textures applied but not yet lit. */
    private ModelDefinition prepared;

    private String preparedKey;

    public ModelRasteriser(
            ItemProvider items,
            ModelProvider models,
            SpriteProvider sprites,
            TextureProvider textures) {
        this.items = items;
        this.models = models;
        this.textureProvider = new RSTextureProvider(textures, sprites);
        textureProvider.brightness = JagexColor.BRIGHTNESS_MAX;
        this.graphics = new Graphics3D(textureProvider);
        this.graphics.setBrightness(JagexColor.BRIGHTNESS_MAX);
    }

    // --- for a graphics card ------------------------------------------------

    /**
     * An item's model as the client would light it, for drawing somewhere else.
     *
     * <p>The desktop shell turns the model on the graphics card rather than through this
     * rasteriser. What it needs is everything {@link #freeLook} starts from: the definition with
     * the item's resize, recolours and textures applied, its normals and texture mapping, the two
     * lighting numbers, and the radius the view is fitted to. The lighting itself is left to the
     * caller, because the free view relights on every angle - see {@link #litForView} - and doing
     * that where the drawing happens saves a round trip per frame.
     *
     * @return null when the item has no model the client can draw
     */
    public Mesh mesh(int itemId) throws IOException {
        ItemDefinition item = items.provide(itemId);
        ModelDefinition def = ItemSpriteFactory.prepare(models, item);
        if (def == null || def.vertexCount == 0 || def.faceCount == 0) return null;
        def.computeNormals();
        def.computeTextureUVCoordinates();

        int ambient = item.ambient + AMBIENT_BASE, contrast = item.contrast + CONTRAST_BASE;
        // Measured exactly as freeLook measures it, so the page frames the
        // item where this rasteriser would.
        Model lit =
                ItemSpriteFactory.light(
                        def,
                        ambient,
                        contrast,
                        ItemSpriteFactory.GAME_LIGHT[0],
                        ItemSpriteFactory.GAME_LIGHT[1],
                        ItemSpriteFactory.GAME_LIGHT[2]);
        lit.calculateBoundsCylinder();
        int radius = Math.max(1, Math.max(lit.radius, magnitude3d(lit)));
        return new Mesh(
                def, ambient, contrast, item.xan2d, item.yan2d, item.zan2d, item.zoom2d, radius);
    }

    /** What {@link #mesh} hands out. Arrays are the definition's own; do not change them. */
    public static final class Mesh {
        public final ModelDefinition def;
        public final int ambient, contrast;
        public final int xan2d, yan2d, zan2d, zoom2d;
        public final int radius;

        Mesh(
                ModelDefinition def,
                int ambient,
                int contrast,
                int xan2d,
                int yan2d,
                int zan2d,
                int zoom2d,
                int radius) {
            this.def = def;
            this.ambient = ambient;
            this.contrast = contrast;
            this.xan2d = xan2d;
            this.yan2d = yan2d;
            this.zan2d = zan2d;
            this.zoom2d = zoom2d;
            this.radius = radius;
        }
    }

    /** The client's sine table, 2048 steps to a turn, scaled by 65536. */
    public static int[] sine() {
        return Graphics3D.SINE.clone();
    }

    /** And its cosine table. */
    public static int[] cosine() {
        return Graphics3D.COSINE.clone();
    }

    /** The colour table this rasteriser draws with: 65,536 packed HSL to RGB. */
    public int[] palette() {
        return graphics.colorPalette;
    }

    /** A texture's texels as this rasteriser samples them, unscrolled, or null. */
    public int[] texture(int id) {
        return id < 0 ? null : textureProvider.loadBase(id);
    }

    /**
     * Whether a texture draws its zero texels. When false the client leaves them out, which is how
     * a texture has holes.
     */
    public boolean textureOpaque(int id) {
        TextureDefinition def = textureProvider.definition(id);
        return def != null && def.field1778;
    }

    /** {@code {direction, speed}} for a texture that scrolls, or {@code {0, 0}}. */
    public int[] textureScroll(int id) {
        TextureDefinition def = textureProvider.definition(id);
        return def == null
                ? new int[] {0, 0}
                : new int[] {def.animationDirection, def.animationSpeed};
    }

    /** Drops the cached model, for when the cache folder changes. */
    public void invalidate() {
        litKey = null;
        lit = null;
        preparedKey = null;
        prepared = null;
    }

    /**
     * The inventory icon's exact framing, drawn {@code scale} times larger.
     *
     * <p>At {@code scale = 1} this is the same image {@link ItemSpriteFactory} produces, and {@code
     * TextureTests} holds it to that. Larger scales move the camera plane out by the same factor,
     * so the result is the same view at a higher resolution - not the 36x32 icon magnified.
     *
     * @param revision anything that changes when the item does; the lit model is cached against it
     */
    public BufferedImage iconFraming(int itemId, String revision, int scale) throws IOException {
        if (scale < 1) scale = 1;
        ItemDefinition item = items.provide(itemId);
        Model model = lit(itemId, revision, item);
        if (model == null) return null;
        return draw(
                model,
                item,
                item.yan2d,
                item.xan2d,
                item.zan2d,
                item.zoom2d,
                ICON_ZOOM * scale,
                ICON_WIDTH * scale,
                ICON_HEIGHT * scale,
                ICON_CENTRE_X * scale,
                ICON_CENTRE_Y * scale,
                false,
                1);
    }

    /**
     * The item turned by {@code yaw} and {@code pitch} on top of its own orientation, sized to fill
     * the given panel.
     *
     * <p>The fit is computed from the model's bounding radius, which does not change as the model
     * turns - fitting the rotated silhouette instead makes the item appear to zoom in and out while
     * being dragged.
     *
     * <p>Note the lighting turns with the item rather than following the camera. That is the
     * client's behaviour: shading is baked into the model once, so an item lit from its own left
     * stays lit from its own left however you hold it.
     *
     * <p>Unlike {@link #iconFraming}, this pins the model's measured centre rather than the
     * client's assumed one - see {@link #draw}. A slot icon is framed once and never moves; a view
     * you drag has to turn in place.
     */
    public BufferedImage freeLook(
            int itemId,
            String revision,
            int yaw,
            int pitch,
            double userZoom,
            int panX,
            int panY,
            int width,
            int height)
            throws IOException {
        ItemDefinition item = items.provide(itemId);
        Model model =
                litForView(
                        itemId,
                        revision,
                        item,
                        wrap(item.yan2d + yaw),
                        wrap(item.xan2d + pitch),
                        item.zan2d);
        if (model == null || width < 1 || height < 1) return null;

        model.calculateBoundsCylinder();
        // The cylinder radius is measured for an upright model, so it does not
        // bound a tipped one. Free look can point any axis at the camera, so
        // the distance has to come from the largest extent in any direction -
        // otherwise a tall model tipped on its side reaches the camera plane
        // and the perspective divide hits z == 0.
        int radius = Math.max(1, Math.max(model.radius, magnitude3d(model)));

        // Everything below is in scaled units - see Model.renderScale. Scaling
        // the geometry and the camera together leaves the picture alone and
        // buys back the precision the client's fixed-point rotation throws away.
        int scale = precisionScale(radius);
        int scaledRadius = radius * scale;

        // Far enough out that no vertex can pass behind the camera, where the
        // perspective divide would fold the model inside out.
        int distance = Math.max(item.zoom2d, radius * CAMERA_RADII) * scale;

        // Scale the lens rather than the camera distance, so the amount of
        // perspective stays put while the item grows.
        double fill = Math.min(width, height) * FILL;
        int rasterZoom =
                (int) Math.max(1, fill * distance / scaledRadius * Math.max(MIN_ZOOM, userZoom));

        // Pan moves the camera's centre rather than the finished image. Shifting
        // the image afterwards would drag a panel-sized picture across a
        // panel-sized hole, clipping one edge and baring the other.
        return draw(
                model,
                item,
                wrap(item.yan2d + yaw),
                wrap(item.xan2d + pitch),
                item.zan2d,
                distance,
                rasterZoom,
                width,
                height,
                width / 2 + panX,
                height / 2 + panY,
                true,
                scale);
    }

    /**
     * How far to scale the geometry up so fixed-point truncation stops showing.
     *
     * <p>Aims for a bounding radius of a couple of thousand units, which puts the truncation well
     * below anything the eye can find. The ceiling is what {@link Model} can bin: it sorts faces
     * into an array of 6000 depth slots and draws nothing at all if the diameter overruns it, so
     * the scaled diameter is held well inside that.
     *
     * <p>Big models come back at 1 and are left exactly as the client has them - they were never
     * the ones with the problem.
     */
    public static int precisionScale(int radius) {
        return Math.max(1, MAX_SCALED_RADIUS / Math.max(1, radius));
    }

    /**
     * Spare pixels past the end of the raster buffer.
     *
     * <p>The rasteriser's alpha-254 case smears sideways with {@code pixels[i++] = pixels[i]} - it
     * reads the pixel after the one it writes. On the last pixel of the buffer that read is one
     * past the end, and the exception takes the whole render with it: the item simply vanishes as
     * soon as it is drawn larger than the panel. The client got away with it because its buffer had
     * room after the viewport; this one is allocated to the panel exactly, so the room has to be
     * asked for.
     *
     * <p>A row rather than a single int, since nothing here costs anything and the next read-ahead
     * someone ports will not be one pixel either. {@code Rasterizer2D} sizes everything from the
     * width and height it is handed, never from the array length, so the extra is inert.
     */
    private static final int BUFFER_SLACK = 4096;

    /** Half of a diameter that comfortably clears Model's 6000 depth slots. */
    public static final int MAX_SCALED_RADIUS = 2400;

    // --- picking ------------------------------------------------------------

    /**
     * The face under a pixel of the most recent render, or -1 for background.
     *
     * <p>Deliberately not a second projection. {@link Model#projectAndDraw} leaves every vertex's
     * screen position behind in {@code modelViewport*}, so this reads the exact numbers the
     * rasteriser drew with. Working them out again - even from the same inputs - would be a slow
     * drift waiting to happen, and a click landing on the neighbouring face is the kind of wrong
     * that looks like the user misclicked.
     *
     * <p>Only called on a click, so the cost never lands on a drag.
     *
     * @return an index into the {@code ModelDefinition}'s faces, which {@code
     *     ItemSpriteFactory.light} keeps in the original order
     */
    /**
     * Where the last render put one of the model's vertices, and where it took that vertex from in
     * model space.
     *
     * <p>Exists for the grid test. {@link Projection} reproduces the client's vertex loop in
     * floating point, and a grid drawn from a projection that has drifted from the geometry would
     * look plausible and be wrong. The only check worth making is against the numbers the
     * rasteriser actually drew.
     *
     * @return {@code {modelX, modelY, modelZ, screenX, screenY}}, or null when nothing has been
     *     rendered or the index is out of range
     */
    public int[] lastVertexScreen(int index) {
        Model m = lit;
        if (m == null || index < 0 || index >= m.verticesCount) return null;
        return new int[] {
            m.verticesX[index],
            m.verticesY[index],
            m.verticesZ[index],
            m.modelViewportYs[index],
            m.modelViewportXs[index]
        };
    }

    /**
     * The depth the last render gave each vertex, in the order the model holds them. Companion to
     * {@link #lastVertexScreen}, for tools that need to work out what was in front of what.
     */
    public int[] lastVertexDepths() {
        Model m = lit;
        if (m == null) return new int[0];
        return java.util.Arrays.copyOf(m.modelViewportZs, m.verticesCount);
    }

    /**
     * The depth each face was ordered by in the last render - the same key the painter's algorithm
     * sorted on - or {@code Integer.MIN_VALUE} for a face that was not drawn at all.
     */
    public int[] lastFaceDepths() {
        Model m = lit;
        if (m == null) return new int[0];
        int[] out = new int[m.indicesCount];
        int[] xs = m.modelViewportYs, ys = m.modelViewportXs, zs = m.modelViewportZs;
        for (int f = 0; f < m.indicesCount; f++) {
            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            long winding =
                    (long) (xs[a] - xs[b]) * (ys[c] - ys[b])
                            - (long) (xs[c] - xs[b]) * (ys[a] - ys[b]);
            boolean drawn = m.doubleSided ? winding != 0 : winding > 0;
            out[f] =
                    !drawn
                            ? Integer.MIN_VALUE
                            : m.sortByFarthestCorner
                                    ? Math.max(zs[a], Math.max(zs[b], zs[c]))
                                    : (zs[a] + zs[b] + zs[c]) / GameUnits.CORNERS;
        }
        return out;
    }

    /** How many vertices the last render had. */
    public int lastVertexCount() {
        return lit == null ? 0 : lit.verticesCount;
    }

    public int faceAt(int screenX, int screenY) {
        Model m = lit;
        if (m == null) return -1;

        int best = -1;
        int bestDepth = Integer.MAX_VALUE;
        for (int f = 0; f < m.indicesCount; f++) {
            if (m.faceColors3[f] == -2) continue; // the rasteriser skips these

            int a = m.indices1[f], b = m.indices2[f], c = m.indices3[f];
            int ax = m.modelViewportYs[a], ay = m.modelViewportXs[a];
            int bx = m.modelViewportYs[b], by = m.modelViewportXs[b];
            int cx = m.modelViewportYs[c], cy = m.modelViewportXs[c];

            // The rasteriser's own winding test, so a back face that was never
            // drawn cannot be picked through the front of the model - and, when
            // the render was double-sided, so that one that WAS drawn can be.
            long winding = (long) (ax - bx) * (cy - by) - (long) (cx - bx) * (ay - by);
            if (m.doubleSided ? winding == 0 : winding <= 0) continue;
            if (!contains(ax, ay, bx, by, cx, cy, screenX, screenY)) continue;

            int depth =
                    (m.modelViewportZs[a] + m.modelViewportZs[b] + m.modelViewportZs[c])
                            / GameUnits.CORNERS;
            if (depth < bestDepth) {
                bestDepth = depth;
                best = f;
            }
        }
        return best;
    }

    /**
     * True when the point is inside the triangle, whichever way it is wound.
     *
     * <p>Testing all three edges against one fixed sign looks equivalent and is not: the faces that
     * survive the rasteriser's winding filter come out negatively oriented under this edge
     * function, so a fixed {@code >= 0} test rejects every visible face and picking silently finds
     * nothing anywhere. Asking only that the three agree is both correct and hard to get backwards.
     */
    private static boolean contains(
            int ax, int ay, int bx, int by, int cx, int cy, int px, int py) {
        long ab = edge(ax, ay, bx, by, px, py);
        long bc = edge(bx, by, cx, cy, px, py);
        long ca = edge(cx, cy, ax, ay, px, py);
        return (ab >= 0 && bc >= 0 && ca >= 0) || (ab <= 0 && bc <= 0 && ca <= 0);
    }

    /** Long arithmetic: a vertex close to the camera can project a long way out. */
    private static long edge(int x0, int y0, int x1, int y1, int px, int py) {
        return (long) (x1 - x0) * (py - y0) - (long) (y1 - y0) * (px - x0);
    }

    // --- the render ---------------------------------------------------------

    /**
     * @param pinCentre put the model's <em>measured</em> centre on the camera axis instead of the
     *     one the client assumes.
     *     <p>The client places a model by its {@code modelHeight}, which is {@code max(-vertexY)} -
     *     so it takes the geometry to hang from y = 0 and puts the middle at {@code -modelHeight /
     *     2}. Most item models do. Some do not: the cannon stand (item 8) is a piece of a larger
     *     assembly and sits well off its own origin, so the assumed centre misses the real one by a
     *     long way.
     *     <p>That costs the icon nothing - it is drawn at one fixed angle, so a model sitting high
     *     in its frame just sits high. But pitch is a camera rotation applied after this offset, so
     *     any error between the assumed centre and the real one becomes a radius: drag to tilt and
     *     the item swings through an arc instead of turning on the spot. On item 8 that is 106px of
     *     vertical travel.
     *     <p>So: false for the icon, which must stay bit-for-bit what the game draws, and true for
     *     the view you can drag.
     */
    private BufferedImage draw(
            Model model,
            ItemDefinition item,
            int yan,
            int xan,
            int zan,
            int distance,
            int rasterZoom,
            int width,
            int height,
            int centreX,
            int centreY,
            boolean pinCentre,
            int renderScale) {
        if (buffer.length < width * height + BUFFER_SLACK) {
            buffer = new int[width * height + BUFFER_SLACK];
        }
        graphics.setRasterBuffer(buffer, width, height);
        graphics.reset();
        graphics.setRasterClipping();
        graphics.setOffset(centreX, centreY);
        graphics.rasterGouraudLowRes = false;
        graphics.Rasterizer3D_zoom = rasterZoom;

        // Straight from ItemSpriteFactory: the camera leans back by the pitch,
        // so an item keeps its footing on screen however far it is tipped.
        // Long: renderScale can put distance in the tens of thousands, and a
        // sine is 16 bits, so the product leaves int well behind.
        int lean = (int) (((long) distance * Graphics3D.SINE[xan]) >> GameUnits.TRIG_SHIFT);
        int back = (int) (((long) distance * Graphics3D.COSINE[xan]) >> GameUnits.TRIG_SHIFT);

        model.calculateBoundsCylinder();
        // The dragged view is for inspecting a model, not for reproducing what
        // the game shows - see Model.doubleSided. The slot icons keep the
        // client's culling, because those have to match it exactly.
        model.doubleSided = pinCentre;
        model.sortByFarthestCorner = pinCentre;
        // Set every time rather than only when it changes: the lit model is
        // cached and shared, so an icon drawn after a free look would otherwise
        // inherit the free look's scale.
        model.renderScale = renderScale;

        // Where the model is placed. The icon keeps the client's arithmetic
        // untouched; the draggable view puts the measured centre on the axis.
        if (pinCentre) {
            // Force the rotation-invariant bounds before projecting.
            //
            // calculateBoundsCylinder measures about the model's ORIGIN and
            // assumes it stands upright: radius comes from the horizontal
            // extent and the height above origin, diameter adds the part below.
            // projectAndDraw bins each face by depth into
            // facesByDistance[avgZ + radius] and only draws bins below
            // diameter - so once the view is free to tip the model onto its
            // side, the depth span outgrows that range and the faces beyond it
            // are dropped without a sound. That is the item vanishing at
            // certain angles until it is dragged back.
            //
            // Measuring instead from the model's origin in every direction
            // gives a bound that is the same at every rotation, so nothing can
            // ever fall outside it.
            useRotationInvariantBounds(model);

            int[] c = rotatedCentre(model, yan, zan, renderScale);
            lastProjection =
                    new Projection(
                            yan,
                            zan,
                            xan,
                            -c[0],
                            lean - c[1],
                            back - c[2],
                            rasterZoom,
                            centreX,
                            centreY,
                            renderScale);
            // The model's own units, NOT model.radius - that one has been
            // multiplied by renderScale for the depth bins. Everything public
            // here speaks model units, Projection included, and it applies the
            // scale itself; handing out a scaled radius makes any caller that
            // feeds it back through Projection wrong by the square of it.
            lastRadius = magnitude3d(model);
            // Nothing but lean/back survives here, and those cancel exactly, so
            // the centre projects to the panel centre at every angle.
            //
            // The 2d offsets are dropped deliberately. They are icon framing -
            // and the client adds yOffset2d to the depth as well as the height,
            // so under a camera pitch they do not cancel either: they become a
            // second arc on top of the first. Inventory mode still shows them
            // exactly as the game applies them.
            model.projectAndDraw(graphics, 0, yan, zan, xan, -c[0], lean - c[1], back - c[2]);
        } else {
            model.projectAndDraw(
                    graphics,
                    0,
                    yan,
                    zan,
                    xan,
                    item.xOffset2d,
                    model.modelHeight / 2 + lean + item.yOffset2d,
                    back + item.yOffset2d);
        }

        return toImage(width, height);
    }

    /**
     * How much slack to leave at each end of the depth range.
     *
     * <p>The bin is an average of three vertices plus the radius, and both the radius and the
     * magnitude are rounded up independently, so a face at the very edge can land one past the last
     * bin. Two bins of headroom costs nothing and removes the whole class of off-by-one.
     */
    private static final int DEPTH_PAD = 2;

    /**
     * The camera of the most recent free-look render, for drawing the ground grid in the same
     * space. Null until one has happened, and left alone by the icon path, which has no grid.
     */
    private Projection lastProjection;

    /** Bounding radius of the model that projection was built for. */
    private int lastRadius;

    public Projection lastProjection() {
        return lastProjection;
    }

    public int lastRadius() {
        return lastRadius;
    }

    /**
     * Replaces the upright cylinder bounds with ones measured in every direction, and pads them.
     *
     * <p>{@code projectAndDraw} would compute the same 3D magnitude itself if the bounds were left
     * uncomputed, but it offers nowhere to add the headroom - hence doing it here and marking the
     * bounds as already done.
     */
    static void useRotationInvariantBounds(Model model) {
        int mag = magnitude3d(model) * model.renderScale;
        model.XYZMag = mag;
        model.radius = mag + DEPTH_PAD;
        model.diameter = model.radius * 2;
        model.boundsType = 2; // "already measured this way" - do not recompute
    }

    /**
     * The furthest any vertex sits from the model's origin, in any direction.
     *
     * <p>Unlike the cylinder radius this does not care which way is up, so it still bounds the
     * model once free look has tipped it over.
     */
    static int magnitude3d(Model model) {
        long worst = 0;
        for (int i = 0; i < model.verticesCount; i++) {
            long x = model.verticesX[i], y = model.verticesY[i], z = model.verticesZ[i];
            worst = Math.max(worst, x * x + y * y + z * z);
        }
        return (int) Math.sqrt((double) worst);
    }

    /**
     * The centre of the model's bounding box, turned by the same rotations {@code projectAndDraw}
     * is about to apply to every vertex.
     *
     * <p>Rotation happens about the model's origin and before the offset, so the offset cannot
     * change what the model turns about - it can only decide where the turned model lands. Rotating
     * the centre by hand first is what lets a plain translation put it on the axis and keep it
     * there.
     *
     * <p>The order and the fixed-point shifts mirror the vertex loop exactly: xy (zan) first, then
     * xz (yan). Getting either wrong shows up as the item drifting off centre as it turns, which is
     * the thing this exists to stop.
     */
    private static int[] rotatedCentre(Model model, int yan, int zan, int scale) {
        if (model.verticesCount <= 0) return new int[] {0, 0, 0};

        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (int i = 0; i < model.verticesCount; i++) {
            int x = model.verticesX[i], y = model.verticesY[i], z = model.verticesZ[i];
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
        // Scaled BEFORE the rotation, not after.
        //
        // This is the point the model is pinned to, and the rotation below
        // truncates. Scaling afterwards would leave it quantised to whole model
        // units while the geometry it is pinning turns at renderScale times
        // that precision - so the picture snaps sideways by a whole unit
        // whenever the truncation tips over. On a key filling the panel that is
        // about six pixels, and it reads as the view juddering every few
        // pixels of drag.
        long x = (long) (minX + maxX) * scale / 2;
        long y = (long) (minY + maxY) * scale / 2;
        long z = (long) (minZ + maxZ) * scale / 2;

        if (zan != 0) {
            long sin = Graphics3D.SINE[zan], cos = Graphics3D.COSINE[zan];
            long tmp = y * sin + x * cos >> GameUnits.TRIG_SHIFT;
            y = y * cos - x * sin >> GameUnits.TRIG_SHIFT;
            x = tmp;
        }
        if (yan != 0) {
            long sin = Graphics3D.SINE[yan], cos = Graphics3D.COSINE[yan];
            long tmp = z * sin + x * cos >> GameUnits.TRIG_SHIFT;
            z = z * cos - x * sin >> GameUnits.TRIG_SHIFT;
            x = tmp;
        }
        return new int[] {(int) x, (int) y, (int) z};
    }

    /** Transparent where nothing was drawn, matching the client's own sprites. */
    /**
     * The raster buffer as an image, opaque where anything was drawn.
     *
     * <p>Written straight into the image's own backing array. The obvious version - build a second
     * int[], then setRGB - copies every pixel three times and goes through the generic colour-model
     * path on the way; at a panel-sized render that was most of the cost of a frame, and the churn
     * showed up as a stutter while dragging rather than as a slower average.
     *
     * <p>Still a fresh image each call, deliberately. Handing back a reused one would be a little
     * faster again and would quietly break any caller that holds two renders at once to compare
     * them.
     */
    private BufferedImage toImage(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < pixels.length; i++) {
            int rgb = buffer[i];
            pixels[i] = rgb == 0 ? 0 : rgb | Rgb.OPAQUE;
        }
        return img;
    }

    private Model lit(int itemId, String revision, ItemDefinition item) throws IOException {
        String key = itemId + "@" + revision;
        if (key.equals(litKey)) return lit;
        lit = ItemSpriteFactory.getModel(models, item);
        litKey = lit == null ? null : key;
        viewLitKey = null; // `lit` is now the game's lighting, not a view's
        return lit;
    }

    /**
     * The model lit as if the light were fixed to the camera rather than to the item.
     *
     * <p>The client bakes its shading once, from a light at a fixed place in the model's own space.
     * Turn the item and the shading turns with it - so a flat face keeps whatever brightness it was
     * given, and at some angles a flat top reads as a slope pointing away from you. Right for the
     * game, where an item is only ever seen from one angle, and wrong for a view whose whole
     * purpose is looking at the shape from other ones.
     *
     * <p>So the light is put back where the viewer expects it: the direction is turned by the
     * inverse of the view's rotation, which leaves it fixed relative to the camera. Flat stays flat
     * however the item is held.
     *
     * <p>The slot previews and the icons keep the game's lighting - those exist to show what the
     * game shows.
     */
    private Model litForView(
            int itemId, String revision, ItemDefinition item, int yan, int xan, int zan)
            throws IOException {
        String key = itemId + "@" + revision;
        // Lighting depends on the angles and on nothing else about the view, so
        // panning and zooming re-light a model that has not changed. Both drag
        // the mouse, so both were paying for a whole pass over every vertex on
        // every frame for a picture that only moved. Turning the item still
        // misses this, as it must - the light is fixed to the camera, so a new
        // angle really is new shading.
        String viewKey = key + "@" + yan + "," + xan + "," + zan;
        if (viewKey.equals(viewLitKey) && lit != null) {
            return lit;
        }
        if (!key.equals(preparedKey)) {
            prepared = ItemSpriteFactory.prepare(models, item);
            preparedKey = prepared == null ? null : key;
        }
        if (prepared == null) {
            return null;
        }

        int[] direction = ItemSpriteFactory.GAME_LIGHT.clone();
        // Undone in the reverse of the order the vertex loop applies them:
        // pitch last means pitch is undone first.
        unrotatePitch(direction, xan);
        unrotateXZ(direction, yan);
        unrotateXY(direction, zan);

        lit =
                ItemSpriteFactory.light(
                        prepared,
                        item.ambient + AMBIENT_BASE,
                        item.contrast + CONTRAST_BASE,
                        direction[0],
                        direction[1],
                        direction[2]);
        litKey = null; // this one is angle-specific; do not let lit() reuse it
        viewLitKey = lit == null ? null : viewKey;
        return lit;
    }

    private static void unrotateXY(int[] v, int angle) {
        int a = wrap(-angle);
        int sin = Graphics3D.SINE[a], cos = Graphics3D.COSINE[a];
        int x = v[1] * sin + v[0] * cos >> GameUnits.TRIG_SHIFT;
        v[1] = v[1] * cos - v[0] * sin >> GameUnits.TRIG_SHIFT;
        v[0] = x;
    }

    private static void unrotateXZ(int[] v, int angle) {
        int a = wrap(-angle);
        int sin = Graphics3D.SINE[a], cos = Graphics3D.COSINE[a];
        int x = v[2] * sin + v[0] * cos >> GameUnits.TRIG_SHIFT;
        v[2] = v[2] * cos - v[0] * sin >> GameUnits.TRIG_SHIFT;
        v[0] = x;
    }

    private static void unrotatePitch(int[] v, int angle) {
        int a = wrap(-angle);
        int sin = Graphics3D.SINE[a], cos = Graphics3D.COSINE[a];
        int y = v[1] * cos - v[2] * sin >> GameUnits.TRIG_SHIFT;
        v[2] = v[1] * sin + v[2] * cos >> GameUnits.TRIG_SHIFT;
        v[1] = y;
    }

    /** Angles are 11-bit and the client's sine tables are indexed, not modular. */
    private static int wrap(int angle) {
        return Math.floorMod(angle, GameUnits.FULL_TURN);
    }
}
