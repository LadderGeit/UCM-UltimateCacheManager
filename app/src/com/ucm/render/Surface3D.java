package com.ucm.render;

import com.ucm.GameUnits;
import com.ucm.item.RsHsl;
import com.ucm.toml.RegionToml;

import java.awt.Color;

/**
 * The region's ground, as a solid surface.
 *
 * <p>The first thing the 3D view draws. Two triangles per tile, cornered on {@link Terrain} heights
 * and coloured by the same blended ground colours the flat map view uses - deliberately the same,
 * via {@link MapRender#groundColours(int)}, so the two views can be diffed against each other tile
 * for tile. A surface that invented its own colours could only be judged by eye.
 *
 * <p><b>Orthographic, not perspective.</b> A perspective camera needs near-plane clipping for
 * triangles that cross behind the eye, which is a real amount of code to get subtly wrong, and it
 * distorts distances - unhelpful in something people will measure tiles with. Swapping the
 * projection later is confined to {@link #project}.
 */
public final class Surface3D {

    /** One tile is 128 units across, the same scale stored heights are in. */
    public static final int TILE = GameUnits.TILE;

    /**
     * Direction <i>towards</i> the light, not the direction light travels.
     *
     * <p>Worth stating because getting it backwards is silent: ground normals point up, so a
     * downward vector makes every dot product negative, every tile clamps to flat ambient, and the
     * region renders as a dark sheet with no relief at all - which looks like a terrain bug rather
     * than a sign flip.
     */
    private static final double[] LIGHT = normalise(new double[] {-0.45, 1.0, -0.6});

    /** Floor brightness for a face turned away, so nothing goes to pure black. */
    private static final double AMBIENT = 0.62;

    /** Below these a length, a slope's run or the pitch's sine counts as zero. */
    private static final double NEAR_ZERO = 1e-9, TINY = 1e-6;

    /**
     * The flattest the pitch is taken to be when working out depth per pixel, and the most that is.
     */
    private static final double MIN_TAN = 0.05, MAX_DEPTH_PER_PIXEL = 64;

    /**
     * Splitting the ground between workers: not below this height, at most this many bands, each at
     * least this tall.
     */
    private static final int MIN_SPLIT_HEIGHT = 200, MAX_BANDS = 16, MIN_BAND_HEIGHT = 64;

    /** A grid fainter than this is not drawn at all. */
    private static final double MIN_GRID_ALPHA = 0.01;

    /**
     * A region fits the frame at zoom 1 with this much room for the pitch foreshortening, and zoom
     * goes no lower than this.
     */
    public static final double FIT_MARGIN = 1.45;

    private static final double MIN_ZOOM = 0.05;

    /** The angle a region first opens at, in degrees. */
    private static final double DEFAULT_YAW = 45, DEFAULT_PITCH = 55;

    /** How the region is being looked at. Angles in degrees, for readability. */
    public static final class Camera {
        public double yaw = DEFAULT_YAW;
        public double pitch = DEFAULT_PITCH;
        public double zoom = 1.0;
        public double panX, panY;

        public Camera copy() {
            Camera c = new Camera();
            c.yaw = yaw;
            c.pitch = pitch;
            c.zoom = zoom;
            c.panX = panX;
            c.panY = panY;
            return c;
        }
    }

    private Surface3D() {}

    /**
     * The camera, resolved into something that can project a point.
     *
     * <p>Anything else drawn into the same frame - npcs now, objects later - has to use exactly
     * this projection, or it will not sit on the ground it is standing on. Handing out the resolved
     * form rather than the angles keeps that from being re-derived slightly differently somewhere
     * else.
     */
    public static final class Projector {
        private final double sinY, cosY, sinP, cosP, scale, cx, cy;

        /**
         * A world translation applied before projecting.
         *
         * <p>How a neighbouring region gets drawn beside this one. Every pass maps a tile to world
         * space as though its region were centred on the origin, so the region next door would land
         * exactly on top of this one. Shifting it here means none of that mapping has to learn
         * about neighbours - and because the projection is orthographic the offset is linear, so a
         * neighbour's depths stay comparable with this region's, which is what keeps its ground
         * from cutting through a hill.
         *
         * <p>Zero for the region being edited, which therefore draws exactly as it always did.
         */
        private final double offX, offZ;

        private Projector(Camera camera, int width, int height) {
            this(camera, width, height, fitScale(width, height, camera.zoom));
        }

        /**
         * The same camera at a scale the caller sets.
         *
         * <p>{@link #fitScale} sizes a whole region into the frame, which is the right answer for
         * the map and about three orders out for one model on a turntable. A model preview knows
         * its own bounding radius and can say how many pixels a unit is worth; everything else
         * about the projection - and therefore about what the renderer does with a textured face -
         * stays identical to the map's.
         */
        private Projector(Camera camera, int width, int height, double scale) {
            double yaw = Math.toRadians(camera.yaw);
            double pitch = Math.toRadians(camera.pitch);
            this.sinY = Math.sin(yaw);
            this.cosY = Math.cos(yaw);
            this.sinP = Math.sin(pitch);
            this.cosP = Math.cos(pitch);
            this.scale = scale;
            this.cx = width / 2.0 + camera.panX;
            this.cy = height / 2.0 + camera.panY;
            this.offX = 0;
            this.offZ = 0;
        }

        private Projector(Projector from, double offX, double offZ) {
            this.sinY = from.sinY;
            this.cosY = from.cosY;
            this.sinP = from.sinP;
            this.cosP = from.cosP;
            this.scale = from.scale;
            this.cx = from.cx;
            this.cy = from.cy;
            this.offX = offX;
            this.offZ = offZ;
        }

        /** The same camera and scale, drawing a world moved by {@code dx, dz}. */
        public Projector translated(double dx, double dz) {
            return new Projector(this, offX + dx, offZ + dz);
        }

        /** World point to {@code {screenX, screenY, depth}}. */
        public double[] project(double wx, double wy, double wz) {
            return Surface3D.project(wx, wy, wz, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
        }

        /**
         * The same, into a buffer the caller owns.
         *
         * <p>Called once per vertex, and a three-element array per vertex over two hundred thousand
         * vertices is several megabytes of garbage per frame for three numbers that are read
         * immediately and discarded.
         */
        public void project(double wx, double wy, double wz, double[] out) {
            wx += offX;
            wz += offZ;
            double rx = wx * cosY + wz * sinY;
            double rz = wz * cosY - wx * sinY;
            double ry = wy * cosP - rz * sinP;
            out[0] = cx + rx * scale;
            out[1] = cy - ry * scale;
            out[2] = -(wy * sinP + rz * cosP);
        }

        /**
         * Screen point back to the world, on the horizontal plane at {@code wy}.
         *
         * <p>Exact, because the projection is orthographic - there is no divide to undo. Turning
         * the camera needs this: a yaw rotates the scene about the world origin, so without knowing
         * which world point is under the middle of the view there is no way to keep it there, and
         * dragging swings whatever you were looking at off the screen.
         *
         * <p>Undefined looking straight along the ground; the pitch is clamped well short of that,
         * so {@code sinP} is never near zero.
         */
        public double[] unproject(double sx, double sy, double wy) {
            double rx = (sx - cx) / scale;
            double ry = (cy - sy) / scale;
            double sp = Math.abs(sinP) < TINY ? TINY : sinP;
            double rz = (wy * cosP - ry) / sp;
            // Back into the region's own frame, undoing the offset the forward
            // direction applies - so unprojecting a screen point through a
            // neighbour's projector names a tile of that neighbour.
            return new double[] {rx * cosY - rz * sinY - offX, wy, rx * sinY + rz * cosY - offZ};
        }

        /**
         * Screen point and depth back to the world, exactly.
         *
         * <p>The full inverse of {@link #project}, which {@link #unproject} is not: that one needs
         * the height, this one takes the depth instead, and with an orthographic camera those three
         * numbers pin the point down. It is how a capture turns the triangles the passes hand the
         * raster back into world geometry - see {@link TriangleSink}.
         */
        public double[] worldOf(double sx, double sy, double depth) {
            double rx = (sx - cx) / scale;
            double ry = (cy - sy) / scale;
            double wy = ry * cosP - depth * sinP;
            double rz = -ry * sinP - depth * cosP;
            double wx = rx * cosY - rz * sinY;
            double wz = rx * sinY + rz * cosY;
            return new double[] {wx - offX, wy, wz - offZ};
        }

        /** The camera as the graphics card needs it: rotation, centre, offset. */
        public double sinYaw() {
            return sinY;
        }

        public double cosYaw() {
            return cosY;
        }

        public double sinPitch() {
            return sinP;
        }

        public double cosPitch() {
            return cosP;
        }

        public double centreX() {
            return cx;
        }

        public double centreY() {
            return cy;
        }

        public double offsetX() {
            return offX;
        }

        public double offsetZ() {
            return offZ;
        }

        /** Screen pixels per world unit. */
        public double scale() {
            return scale;
        }

        /**
         * How much depth one screen pixel of ground is worth.
         *
         * <p>The number anything drawn <i>onto</i> the surface needs. A flat tile's depth changes
         * as it goes up the screen, at a rate set by the pitch and the zoom together: shallow
         * angles and low zoom stretch a lot of depth across very few pixels. A fixed bias cannot
         * serve both - two units is generous at full zoom and nowhere near enough with the whole
         * region in frame, which is exactly when the grid breaks up into patches.
         */
        public double depthPerPixel() {
            // Depth varies only along the pitched axis; across the screen it
            // does not vary at all. Guarded at the top end because the surface
            // goes edge-on as the pitch flattens and the rate runs away.
            double tan = Math.max(MIN_TAN, Math.abs(sinP));
            return Math.min(MAX_DEPTH_PER_PIXEL, Math.abs(cosP) / (tan * Math.max(TINY, scale)));
        }
    }

    public static Projector projector(Camera camera, int width, int height) {
        return new Projector(camera, width, height);
    }

    /** A projector at an explicit pixels-per-unit scale - see the constructor. */
    public static Projector projector(Camera camera, int width, int height, double scale) {
        return new Projector(camera, width, height, scale);
    }

    /**
     * How much of the picking id space each region on screen gets.
     *
     * <p>Every pass numbers what it draws from zero - tiles, then npcs, then objects - so two
     * regions drawn into one frame would hand out the same ids and a click could not say which of
     * them it landed on. Each region is given a slot of the id space instead, and its ids shifted
     * into it.
     *
     * <p>Sixteen million per slot is far more than a region can spend - the objects, the largest of
     * the three, run to a few thousand - and the region being edited is always slot zero, so its
     * ids are exactly what they were before neighbours existed and everything that decodes them is
     * untouched.
     */
    public static final int SLOT_SPAN = 1 << 24;

    /** Which region on screen an id was drawn by, or -1 for a miss. */
    public static int slotOf(int id) {
        return id < 0 ? -1 : id / SLOT_SPAN;
    }

    /** An id as the region that drew it numbered it, or -1 for a miss. */
    public static int localOf(int id) {
        return id < 0 ? -1 : id % SLOT_SPAN;
    }

    /** A tile's id in the picking buffer, and back again. */
    public static int idOf(int x, int y) {
        return x * RegionToml.SIZE + y;
    }

    public static int xOf(int id) {
        return id / RegionToml.SIZE;
    }

    public static int yOf(int id) {
        return id % RegionToml.SIZE;
    }

    /**
     * Draws the ground into a frame and hands it back, picking buffer and all.
     *
     * @param colours one entry per tile, from {@link MapRender#groundColours(int)}
     */
    public static Raster render(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            Camera camera,
            GroundTextures textures,
            int width,
            int height,
            int background) {
        return render(terrain, ground, plane, camera, textures, width, height, background, true);
    }

    public static Raster render(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            Camera camera,
            GroundTextures textures,
            int width,
            int height,
            int background,
            boolean grid) {
        return render(
                terrain, ground, plane, camera, textures, width, height, background, grid, null);
    }

    /**
     * The same, drawing into a frame the caller keeps.
     *
     * <p>A frame at this size is about seventeen megabytes of pixels, depth and ids. Allocating one
     * per rendered frame is most of the garbage the view produces, and it is all identical from one
     * frame to the next - only the contents change. Passing the last one back in reuses it.
     *
     * <p>A frame of the wrong size is replaced rather than resized.
     */
    public static Raster render(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            Camera camera,
            GroundTextures textures,
            int width,
            int height,
            int background,
            boolean grid,
            Raster reuse) {
        return render(
                terrain,
                ground,
                plane,
                camera,
                textures,
                width,
                height,
                background,
                grid,
                reuse,
                null,
                null);
    }

    /**
     * The renderer itself, with the bridge rule the game follows.
     *
     * <p>On a bridged column the surface you stand on is stored one plane up, so the ground view
     * has to draw both: the plane it is looking at (the water or floor under the bridge) and, on
     * top of it at the plane above's height, the deck. The client does exactly this - {@code if (z
     * == 0 && isBridge) drawTile(z); drawTile(z + 1)} in RuneLite's own map dumper - and without it
     * a bridge deck vanishes from the ground view and only shows when the editor is switched to the
     * plane it is stored on.
     *
     * @param bridgeTiles which columns are bridged, or null for no deck pass
     * @param bridgeGround the plane above's ground, or null for no deck pass
     */
    public static Raster render(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            Camera camera,
            GroundTextures textures,
            int width,
            int height,
            int background,
            boolean grid,
            Raster reuse,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround) {
        return render(
                terrain,
                ground,
                plane,
                camera,
                textures,
                width,
                height,
                background,
                grid,
                reuse,
                bridgeTiles,
                bridgeGround,
                0,
                0,
                0,
                true);
    }

    /**
     * The same, for a region sitting {@code offX, offZ} world units from the middle and numbering
     * its tiles from {@code idOffset}.
     *
     * <p>Zero, zero, zero and true for the region being edited, which therefore draws exactly as it
     * always has. A neighbour gets an offset putting it alongside, a slot of the id space of its
     * own, and {@code clear} false so it joins the frame the others are already in rather than
     * wiping them.
     */
    public static Raster render(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            Camera camera,
            GroundTextures textures,
            int width,
            int height,
            int background,
            boolean grid,
            Raster reuse,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround,
            double offX,
            double offZ,
            int idOffset,
            boolean clear) {
        Raster frame =
                reuse != null
                                && reuse.width == Math.max(1, width)
                                && reuse.height == Math.max(1, height)
                        ? reuse
                        : new Raster(width, height);
        if (clear) {
            frame.clear(background);
        }
        if (terrain == null || ground == null) {
            return frame;
        }

        int n = RegionToml.SIZE;
        double scale = fitScale(width, height, camera.zoom);
        double cx = width / 2.0 + camera.panX;
        double cy = height / 2.0 + camera.panY;
        double yaw = Math.toRadians(camera.yaw);
        double pitch = Math.toRadians(camera.pitch);
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);

        // Corner heights first: every tile shares three of its four corners with
        // a neighbour, so sampling per triangle would do the work four times over
        // and - worse - could disagree with itself at a shared corner and split
        // the surface open along the seam.
        double[][] corner = cornerHeights(terrain, n, plane);
        double[][] lit = lightGrid(corner, n);
        double[][][] base =
                projectGrid(corner, n, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
        double[][] px = base[0], py = base[1], pz = base[2];

        // A bridged column's deck, one plane up, drawn over the ground beneath
        // it. Skipped wholesale when nothing is bridged, so an ordinary region
        // pays nothing for the rule.
        double[][] dpx = null, dpy = null, dpz = null;
        double[][] dcorner = null, dlit = null;
        boolean[][] deckTiles = deckMask(terrain, ground, bridgeTiles, bridgeGround, plane, n);
        if (deckTiles != null) {
            dcorner = cornerHeights(terrain, n, plane + 1);
            dlit = lightGrid(dcorner, n);
            double[][][] deck =
                    projectGrid(dcorner, n, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
            dpx = deck[0];
            dpy = deck[1];
            dpz = deck[2];
        }

        // The ground in horizontal strips, one worker each - the same split the
        // object pass uses and for the same reason: a band writes only its own
        // rows, so nothing is shared and the depth test needs no locking.
        //
        // Worth splitting here more than it looks. The tile cull already skips
        // what is off the frame, so at a wide view this pass is cheap; zoomed
        // in it is the opposite, because the few tiles still on screen are the
        // ones covering all of it, and this becomes the most expensive pass in
        // the frame.
        int bands = groundBands(height);
        final double[][] fcorner = corner, flit = lit, fpx = px, fpy = py, fpz = pz;
        final double[][] fdcorner = dcorner, fdlit = dlit, fdpx = dpx, fdpy = dpy, fdpz = dpz;
        final boolean[][] fdeck = deckTiles;
        final MapRender.Ground[][] fground = ground, fbridgeGround = bridgeGround;
        if (bands <= 1) {
            drawTiles(
                    frame, fground, n, fcorner, flit, fpx, fpy, fpz, scale, cx, cy, sinY, cosY,
                    sinP, cosP, textures, width, height, null, 0, height, offX, offZ, idOffset);
            if (fdeck != null) {
                drawTiles(
                        frame,
                        fbridgeGround,
                        n,
                        fdcorner,
                        fdlit,
                        fdpx,
                        fdpy,
                        fdpz,
                        scale,
                        cx,
                        cy,
                        sinY,
                        cosY,
                        sinP,
                        cosP,
                        textures,
                        width,
                        height,
                        fdeck,
                        0,
                        height,
                        offX,
                        offZ,
                        idOffset);
            }
        } else {
            java.util.List<java.util.concurrent.Callable<Void>> work =
                    new java.util.ArrayList<>(bands);
            int step = (height + bands - 1) / bands;
            for (int i = 0; i < bands; i++) {
                int y0 = i * step;
                int y1 = Math.min(height, y0 + step);
                if (y0 >= y1) {
                    continue;
                }
                Raster view = frame.band(y0, y1);
                work.add(() -> {
                    drawTiles(
                            view, fground, n, fcorner, flit, fpx, fpy, fpz, scale, cx, cy, sinY,
                            cosY, sinP, cosP, textures, width, height, null, y0, y1, offX, offZ,
                            idOffset);
                    if (fdeck != null) {
                        drawTiles(
                                view,
                                fbridgeGround,
                                n,
                                fdcorner,
                                fdlit,
                                fdpx,
                                fdpy,
                                fdpz,
                                scale,
                                cx,
                                cy,
                                sinY,
                                cosY,
                                sinP,
                                cosP,
                                textures,
                                width,
                                height,
                                fdeck,
                                y0,
                                y1,
                                offX,
                                offZ,
                                idOffset);
                    }
                    return null;
                });
            }
            Threads.runAll(work);
        }

        if (grid) {
            Projector p = projector(camera, width, height);
            double depthPerPixel = p.depthPerPixel();
            double tilePixels = TILE * p.scale();
            drawGrid(frame, px, py, pz, n, depthPerPixel, tilePixels, null);
            if (dpx != null) {
                // The deck is higher, so it hides the ground's grid under it; a
                // second pass keeps the ruler across the deck as well.
                drawGrid(frame, dpx, dpy, dpz, n, depthPerPixel, tilePixels, deckTiles);
            }
        }
        return frame;
    }

    /**
     * Which of the bridged columns carry a real deck. Two shapes count.
     *
     * <p>A deck one whole plane step above the ground it spans is a bridge you can walk under. A
     * deck that sits at the ground's own height is still a deck when that ground is bare cliff (an
     * underlay with no overlay) - the bridge has climbed up to meet it - but not when the ground is
     * a floor, which is a multi-level build marking a column you walk over; painting that would
     * drape a stray sheet over the floor.
     */
    private static boolean[][] deckMask(
            Terrain terrain,
            MapRender.Ground[][] ground,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround,
            int plane,
            int n) {
        if (bridgeTiles == null || bridgeGround == null || plane + 1 >= RegionToml.PLANES) {
            return null;
        }
        boolean[][] deck = null;
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) {
                if (!bridgeTiles[x][y]) {
                    continue;
                }
                int floor = terrain.tileHeight(x, y, plane);
                int deckHeight = terrain.tileHeight(x, y, plane + 1);
                if (deckHeight <= floor - Terrain.PLANE_STEP
                        || (deckHeight == floor && openGround(ground[x][y]))) {
                    if (deck == null) {
                        deck = new boolean[n][n];
                    }
                    deck[x][y] = true;
                }
            }
        }
        return deck;
    }

    /**
     * Which tiles carry a bridge deck, or null when none do - the same rule the ground pass draws
     * decks by, for anything else that has to agree with it.
     */
    public static boolean[][] deckTiles(
            Terrain terrain,
            MapRender.Ground[][] ground,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround,
            int plane) {
        return deckMask(terrain, ground, bridgeTiles, bridgeGround, plane, RegionToml.SIZE);
    }

    /** True when the tile is bare ground - an underlay with no overlay on top. */
    private static boolean openGround(MapRender.Ground g) {
        return g != null && g.overlay == null && g.overlayTexture < 0;
    }

    /** The 65x65 corner heights for one plane. */
    private static double[][] cornerHeights(Terrain terrain, int n, int plane) {
        double[][] corner = new double[n + 1][n + 1];
        for (int x = 0; x <= n; x++) {
            for (int y = 0; y <= n; y++) {
                corner[x][y] = terrain.cornerHeight(x, y, plane);
            }
        }
        return corner;
    }

    /**
     * How lit every corner is, from the slope of the ground around it.
     *
     * <p>A corner's normal comes from its neighbours rather than from one triangle, so two faces
     * meeting at that corner agree about how bright it is. Without this each triangle takes a
     * single brightness from its own normal, and a heightfield turns into a field of visibly
     * different shades - which looks like the tiles are deformed rather than like the lighting is
     * blocky.
     */
    private static double[][] lightGrid(double[][] corner, int n) {
        double[][] lit = new double[n + 1][n + 1];
        for (int x = 0; x <= n; x++) {
            for (int y = 0; y <= n; y++) {
                // Central differences, clamped at the edges. Cache heights are
                // negative for up, so the sign flips on the way in.
                double hx0 = -corner[Math.max(0, x - 1)][y];
                double hx1 = -corner[Math.min(n, x + 1)][y];
                double hy0 = -corner[x][Math.max(0, y - 1)];
                double hy1 = -corner[x][Math.min(n, y + 1)];
                double spanX = (Math.min(n, x + 1) - Math.max(0, x - 1)) * TILE;
                double spanY = (Math.min(n, y + 1) - Math.max(0, y - 1)) * TILE;
                // wz runs opposite to y, so the z slope is negated.
                double[] normal =
                        normalise(
                                new double[] {
                                    -(hx1 - hx0) / Math.max(TINY, spanX),
                                    1,
                                    (hy1 - hy0) / Math.max(TINY, spanY)
                                });
                lit[x][y] = Raster.lightness(normal, LIGHT, AMBIENT);
            }
        }
        return lit;
    }

    /** Screen positions for every corner of one plane, once, for the same reason. */
    private static double[][][] projectGrid(
            double[][] corner,
            int n,
            double sinY,
            double cosY,
            double sinP,
            double cosP,
            double scale,
            double cx,
            double cy,
            double offX,
            double offZ) {
        double[][] px = new double[n + 1][n + 1];
        double[][] py = new double[n + 1][n + 1];
        double[][] pz = new double[n + 1][n + 1];
        for (int x = 0; x <= n; x++) {
            for (int y = 0; y <= n; y++) {
                double wx = (x - n / 2.0) * TILE;
                // North is up, as it is in the flat view, which draws its rows
                // bottom-up with (GRID - 1 - y). Without the flip here the two
                // views are mirror images of each other and every compass
                // bearing in the editor is wrong by a reflection.
                double wz = (n / 2.0 - y) * TILE;
                // Cache heights are negative for up; flip so up is +y here.
                double wy = -corner[x][y];
                double[] p = project(wx, wy, wz, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
                px[x][y] = p[0];
                py[x][y] = p[1];
                pz[x][y] = p[2];
            }
        }
        return new double[][][] {px, py, pz};
    }

    /** How many workers the ground is worth splitting between. */
    private static int groundBands(int height) {
        if (!Threads.parallel() || height < MIN_SPLIT_HEIGHT) {
            return 1;
        }
        return Math.max(
                1, Math.min(Threads.workers(), Math.min(MAX_BANDS, height / MIN_BAND_HEIGHT)));
    }

    /**
     * Draws one plane's ground, tile by tile. {@code where}, when not null, limits it to the marked
     * tiles - the deck of a bridge. {@code bandY0} and {@code bandY1} are the rows this call may
     * touch.
     */
    private static void drawTiles(
            Raster frame,
            MapRender.Ground[][] ground,
            int n,
            double[][] corner,
            double[][] lit,
            double[][] px,
            double[][] py,
            double[][] pz,
            double scale,
            double cx,
            double cy,
            double sinY,
            double cosY,
            double sinP,
            double cosP,
            GroundTextures textures,
            int width,
            int height,
            boolean[][] where,
            int bandY0,
            int bandY1,
            double offX,
            double offZ,
            int idOffset) {
        int sub2 = MapRender.SUB;
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) {
                if (where != null && !where[x][y]) {
                    continue;
                }
                // A region is 4,096 tiles and at any useful zoom most of them are
                // off the frame, where a shaped one still costs sixty-four little
                // triangles to reject a pixel at a time. The corners are already
                // projected, so this is four comparisons against each edge.
                double qx0 = px[x][y], qx1 = px[x + 1][y];
                double qx2 = px[x][y + 1], qx3 = px[x + 1][y + 1];
                if (qx0 < 0 && qx1 < 0 && qx2 < 0 && qx3 < 0) {
                    continue;
                }
                if (qx0 > width && qx1 > width && qx2 > width && qx3 > width) {
                    continue;
                }
                // Against this band's rows. Exact rather than padded, unlike the
                // object test: a tile's inside is a bilinear blend of the four
                // corners and the projection is orthographic, so every point of
                // it - subdivided and shaped included - lies within the corner
                // values. Nothing escapes the box the way a wall decoration
                // escapes its sphere.
                double qy0 = py[x][y], qy1 = py[x + 1][y];
                double qy2 = py[x][y + 1], qy3 = py[x + 1][y + 1];
                if (qy0 < bandY0 && qy1 < bandY0 && qy2 < bandY0 && qy3 < bandY0) {
                    continue;
                }
                if (qy0 > bandY1 && qy1 > bandY1 && qy2 > bandY1 && qy3 > bandY1) {
                    continue;
                }

                MapRender.Ground g = ground[x][y];
                if (g == null || g.empty()) {
                    continue; // nothing drawn is different from drawn black
                }
                int id = idOffset + idOf(x, y);

                // A whole tile of one texture: the commonest textured case, and
                // it stays on the cheap two-triangle path.
                if (g.mask == null && g.allOverlay && g.overlayTexture >= 0 && textures != null) {
                    int[] whole = textures.texels(g.overlayTexture);
                    if (whole != null) {
                        texturedTile(frame, id, x, y, px, py, pz, lit, whole, textures.size());
                        continue;
                    }
                }

                Color flat = g.flat();
                if (flat != null) {
                    // The common case by far - about 93% of tiles.
                    //
                    // Shaded through the client's palette rather than by
                    // multiplying rgb. Ground colours are stored as rgb and the
                    // client converts them to hsl before lighting them, because
                    // lighting means moving the lightness. Multiplying instead
                    // takes a slope's shadowed side towards black and flattens
                    // the whole field - lava loses its glow, grass loses its
                    // gradient, and the greens come out darker than the game's.
                    int packed = JagexHsl.pack637(flat.getRGB() & Rgb.MASK);
                    int hueSat = packed & RsHsl.HUE_SATURATION_MASK;
                    int baseLum = packed & RsHsl.LIGHTNESS_MASK;
                    frame.hslTriangle(
                            id,
                            px[x][y],
                            py[x][y],
                            pz[x][y],
                            baseLum * lit[x][y],
                            px[x + 1][y],
                            py[x + 1][y],
                            pz[x + 1][y],
                            baseLum * lit[x + 1][y],
                            px[x + 1][y + 1],
                            py[x + 1][y + 1],
                            pz[x + 1][y + 1],
                            baseLum * lit[x + 1][y + 1],
                            hueSat,
                            Models3D.PALETTE,
                            1);
                    frame.hslTriangle(
                            id,
                            px[x][y],
                            py[x][y],
                            pz[x][y],
                            baseLum * lit[x][y],
                            px[x + 1][y + 1],
                            py[x + 1][y + 1],
                            pz[x + 1][y + 1],
                            baseLum * lit[x + 1][y + 1],
                            px[x][y + 1],
                            py[x][y + 1],
                            pz[x][y + 1],
                            baseLum * lit[x][y + 1],
                            hueSat,
                            Models3D.PALETTE,
                            1);
                    continue;
                }
                // No base fill underneath any more. It existed to hide seams
                // left by rounding, and it brought a worse artefact with it: the
                // two big triangles describe a different surface from the
                // bilinear sub-grid on a tile whose corners are not coplanar -
                // by up to 70 depth units against a 4-unit bias, on 15% of the
                // shaped tiles in one region. At some camera angles the fill
                // won in bands and struck streaks of flat colour through every
                // riverbank. Continuous coordinates removed the seam, so the
                // thing that was covering it can go.
                fillShapedTile(
                        frame, id, g, x, y, sub2, textures, corner, lit, scale, cx, cy, sinY, cosY,
                        sinP, cosP, n, offX, offZ);
            }
        }
    }

    /**
     * A hairline along every tile boundary.
     *
     * <p>Two tiles of the same underlay are otherwise one continuous field of colour, and there is
     * no way to see where one ends - which matters in an editor, where the tile is the unit
     * everything is counted in. Drawn dark and at low alpha because it is a ruler, not a feature:
     * strong enough to count tiles along, weak enough to ignore while looking at the ground.
     *
     * <p>Full length lines rather than per-tile edges, so each boundary is drawn once instead of
     * twice - a line drawn twice at this alpha is visibly darker than its neighbours, and the grid
     * comes out plaid.
     */
    private static void drawGrid(
            Raster frame,
            double[][] px,
            double[][] py,
            double[][] pz,
            int n,
            double depthPerPixel,
            double tilePixels) {
        drawGrid(frame, px, py, pz, n, depthPerPixel, tilePixels, null);
    }

    /**
     * The same, drawn only across the marked tiles - the deck of a bridge - so a raised surface
     * keeps its ruler instead of burying it.
     */
    private static void drawGrid(
            Raster frame,
            double[][] px,
            double[][] py,
            double[][] pz,
            int n,
            double depthPerPixel,
            double tilePixels,
            boolean[][] on) {
        // Faded out as the tiles shrink, and gone once they are too small to
        // count along. A one-pixel line between nine-pixel tiles is an eighth of
        // the ground turned to mesh - at that point it has stopped being a ruler
        // and started being a texture over everything underneath it.
        double alpha =
                GRID_ALPHA
                        * Math.max(
                                0,
                                Math.min(
                                        1, (tilePixels - GRID_VANISH) / (GRID_FULL - GRID_VANISH)));
        if (alpha <= MIN_GRID_ALPHA) {
            return;
        }
        double bias = depthPerPixel * GRID_LIFT;
        for (int i = 0; i <= n; i++) {
            for (int j = 0; j < n; j++) {
                // A boundary segment belongs to the deck when either of the two
                // tiles it separates is marked; every segment is still drawn once.
                if (on == null || (i > 0 && on[i - 1][j]) || (i < n && on[i][j])) {
                    frame.line(
                            px[i][j],
                            py[i][j],
                            pz[i][j],
                            px[i][j + 1],
                            py[i][j + 1],
                            pz[i][j + 1],
                            GRID_LINE,
                            bias,
                            alpha);
                }
                if (on == null || (i > 0 && on[j][i - 1]) || (i < n && on[j][i])) {
                    frame.line(
                            px[j][i],
                            py[j][i],
                            pz[j][i],
                            px[j + 1][i],
                            py[j + 1][i],
                            pz[j + 1][i],
                            GRID_LINE,
                            bias,
                            alpha);
                }
            }
        }
    }

    /** The tile grid: a dark hairline, barely there. */
    private static final int GRID_LINE = 0x000000;

    private static final double GRID_ALPHA = 0.22;

    /** Tile size in pixels at which the grid reaches full strength. */
    private static final double GRID_FULL = 26;

    /** And below which it is not drawn at all. */
    private static final double GRID_VANISH = 11;

    /**
     * How far to lift the grid off the surface, in screen pixels of depth.
     *
     * <p>A line follows exactly the same corners the tiles do, so without a lift it ties with them
     * and loses, and the grid comes out in patches. Expressed in pixels rather than world units
     * because that is what the problem is measured in: the surface under one grid pixel spans a
     * pixel's worth of depth, so clearing a pixel and a half clears it at any pitch or zoom. A
     * fixed world-unit bias cannot - it was two units, which is fine zoomed in and about a fifth of
     * what is needed with the region in frame.
     */
    private static final double GRID_LIFT = 1.5;

    /** A whole tile drawn from a texture, uv running across it exactly once. */
    private static void texturedTile(
            Raster frame,
            int id,
            int x,
            int y,
            double[][] px,
            double[][] py,
            double[][] pz,
            double[][] lit,
            int[] texels,
            int size) {
        frame.texturedTriangle(
                id,
                px[x][y],
                py[x][y],
                pz[x][y],
                0,
                1,
                lit[x][y],
                px[x + 1][y],
                py[x + 1][y],
                pz[x + 1][y],
                1,
                1,
                lit[x + 1][y],
                px[x + 1][y + 1],
                py[x + 1][y + 1],
                pz[x + 1][y + 1],
                1,
                0,
                lit[x + 1][y + 1],
                texels,
                size);
        frame.texturedTriangle(
                id,
                px[x][y],
                py[x][y],
                pz[x][y],
                0,
                1,
                lit[x][y],
                px[x + 1][y + 1],
                py[x + 1][y + 1],
                pz[x + 1][y + 1],
                1,
                0,
                lit[x + 1][y + 1],
                px[x][y + 1],
                py[x][y + 1],
                pz[x][y + 1],
                0,
                0,
                lit[x][y + 1],
                texels,
                size);
    }

    /** Whichever colour covers most of the tile, for the fill behind the pieces. */
    private static Color commonest(Color[][] sub, int x, int y, int s) {
        java.util.Map<Color, Integer> counts = new java.util.HashMap<>();
        for (int sy = 0; sy < s; sy++) {
            for (int sx = 0; sx < s; sx++) {
                Color c = sub[x * s + sx][y * s + sy];
                if (c != null) {
                    counts.merge(c, 1, Integer::sum);
                }
            }
        }
        Color best = null;
        int most = 0;
        for (java.util.Map.Entry<Color, Integer> e : counts.entrySet()) {
            if (e.getValue() > most) {
                most = e.getValue();
                best = e.getKey();
            }
        }
        return best;
    }

    /** The tile's one colour, or null when its sub-cells disagree. */
    private static Color uniform(Color[][] sub, int x, int y, int s) {
        Color first = sub[x * s][y * s];
        for (int sy = 0; sy < s; sy++) {
            for (int sx = 0; sx < s; sx++) {
                Color c = sub[x * s + sx][y * s + sy];
                if (c == null ? first != null : !c.equals(first)) {
                    return null;
                }
            }
        }
        return first;
    }

    /**
     * A tile whose overlay only covers part of it, drawn as sub-cells.
     *
     * <p>Corner heights are interpolated across the tile so the pieces sit on the same surface the
     * whole tile would have, rather than forming a flat plate that cuts through sloping ground.
     */
    private static void fillShapedTile(
            Raster frame,
            int id,
            MapRender.Ground g,
            int tx,
            int ty,
            int s,
            GroundTextures textures,
            double[][] corner,
            double[][] lit,
            double scale,
            double cx,
            double cy,
            double sinY,
            double cosY,
            double sinP,
            double cosP,
            int n,
            double offX,
            double offZ) {
        int[] texels = textures == null ? null : textures.texels(g.overlayTexture);
        int texSize = textures == null ? 0 : textures.size();

        // The shape is a straight line, so cut the tile along it rather than
        // approximating it with a grid of little squares. A mask has to pick a
        // resolution and every resolution shows its own teeth along the edge;
        // the two clipped pieces have the edge exactly where the shape puts it,
        // at any zoom. Falls back to the sub-cells if a shape ever turns up
        // without a line.
        if (g.shapeLine != null) {
            for (int side = 0; side < 2; side++) {
                boolean over = side == 0;
                double[][] poly = TileShapes.clip(g.shapeLine, over);
                if (poly.length < GameUnits.CORNERS) {
                    continue;
                }
                boolean useTexture = over && texels != null;
                Color c = over ? g.overlay : g.underlay;
                if (c == null && !useTexture) {
                    // One side with nothing on it would punch a hole in the surface.
                    c = over ? g.underlay : g.overlay;
                }
                if (c == null && !useTexture) {
                    continue;
                }
                int packed = c == null ? 0 : JagexHsl.pack637(c.getRGB() & Rgb.MASK);
                int hueSat = packed & RsHsl.HUE_SATURATION_MASK;
                int baseLum = packed & RsHsl.LIGHTNESS_MASK;

                int m = poly.length;
                double[] vx = new double[m], vy = new double[m], vz = new double[m];
                double[] vl = new double[m];
                for (int i = 0; i < m; i++) {
                    double fx = poly[i][0], fy = poly[i][1];
                    double h =
                            corner[tx][ty] * (1 - fx) * (1 - fy)
                                    + corner[tx + 1][ty] * fx * (1 - fy)
                                    + corner[tx][ty + 1] * (1 - fx) * fy
                                    + corner[tx + 1][ty + 1] * fx * fy;
                    double wx = (tx + fx - n / 2.0) * TILE;
                    double wz = (n / 2.0 - (ty + fy)) * TILE;
                    double[] q =
                            project(wx, -h, wz, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
                    vx[i] = q[0];
                    vy[i] = q[1];
                    vz[i] = q[2];
                    vl[i] =
                            lit[tx][ty] * (1 - fx) * (1 - fy)
                                    + lit[tx + 1][ty] * fx * (1 - fy)
                                    + lit[tx][ty + 1] * (1 - fx) * fy
                                    + lit[tx + 1][ty + 1] * fx * fy;
                }
                // A fan: the pieces are convex, so this triangulates them.
                for (int i = 1; i + 1 < m; i++) {
                    if (useTexture) {
                        frame.texturedTriangle(
                                id,
                                vx[0],
                                vy[0],
                                vz[0],
                                poly[0][0],
                                1 - poly[0][1],
                                vl[0],
                                vx[i],
                                vy[i],
                                vz[i],
                                poly[i][0],
                                1 - poly[i][1],
                                vl[i],
                                vx[i + 1],
                                vy[i + 1],
                                vz[i + 1],
                                poly[i + 1][0],
                                1 - poly[i + 1][1],
                                vl[i + 1],
                                texels,
                                texSize);
                    } else {
                        frame.hslTriangle(
                                id,
                                vx[0],
                                vy[0],
                                vz[0],
                                baseLum * vl[0],
                                vx[i],
                                vy[i],
                                vz[i],
                                baseLum * vl[i],
                                vx[i + 1],
                                vy[i + 1],
                                vz[i + 1],
                                baseLum * vl[i + 1],
                                hueSat,
                                Models3D.PALETTE,
                                1);
                    }
                }
            }
            return;
        }
        double[][] qx = new double[s + 1][s + 1];
        double[][] qy = new double[s + 1][s + 1];
        double[][] qz = new double[s + 1][s + 1];
        double[][] ql = new double[s + 1][s + 1];
        for (int i = 0; i <= s; i++) {
            for (int j = 0; j <= s; j++) {
                double fx = i / (double) s, fy = j / (double) s;
                double h =
                        corner[tx][ty] * (1 - fx) * (1 - fy)
                                + corner[tx + 1][ty] * fx * (1 - fy)
                                + corner[tx][ty + 1] * (1 - fx) * fy
                                + corner[tx + 1][ty + 1] * fx * fy;
                double wx = (tx + fx - n / 2.0) * TILE;
                double wz = (n / 2.0 - (ty + fy)) * TILE;
                double[] p = project(wx, -h, wz, sinY, cosY, sinP, cosP, scale, cx, cy, offX, offZ);
                qx[i][j] = p[0];
                qy[i][j] = p[1];
                qz[i][j] = p[2];
                // Lighting comes from the tile's own corners, bilinearly, so a
                // split tile is lit exactly as the whole tile would have been.
                ql[i][j] =
                        lit[tx][ty] * (1 - fx) * (1 - fy)
                                + lit[tx + 1][ty] * fx * (1 - fy)
                                + lit[tx][ty + 1] * (1 - fx) * fy
                                + lit[tx + 1][ty + 1] * fx * fy;
            }
        }
        for (int sx = 0; sx < s; sx++) {
            for (int sy = 0; sy < s; sy++) {
                // The mask rows run down the screen, i.e. southward, while sy
                // counts north - the same two flips the flat view makes.
                boolean over = g.mask == null ? g.allOverlay : g.mask[(s - 1 - sy) * s + sx] != 0;
                boolean useTexture = over && texels != null;
                Color c = over ? g.overlay : g.underlay;
                if (c == null && !useTexture) {
                    // A shaped tile with nothing on one side would otherwise
                    // punch sub-cell holes straight through the surface.
                    c = over ? g.underlay : g.overlay;
                }
                if (c == null && !useTexture) {
                    continue;
                }
                int packed = c == null ? 0 : JagexHsl.pack637(c.getRGB() & Rgb.MASK);
                int hueSat = packed & RsHsl.HUE_SATURATION_MASK;
                int baseLum = packed & RsHsl.LIGHTNESS_MASK;
                if (useTexture) {
                    // uv spans the whole tile, so each piece samples the part of
                    // the texture it actually sits over and the pattern stays
                    // continuous across a split tile instead of restarting.
                    double ua = sx / (double) s, ub = (sx + 1) / (double) s;
                    double va = 1 - sy / (double) s, vb = 1 - (sy + 1) / (double) s;
                    frame.texturedTriangle(
                            id,
                            qx[sx][sy],
                            qy[sx][sy],
                            qz[sx][sy],
                            ua,
                            va,
                            ql[sx][sy],
                            qx[sx + 1][sy],
                            qy[sx + 1][sy],
                            qz[sx + 1][sy],
                            ub,
                            va,
                            ql[sx + 1][sy],
                            qx[sx + 1][sy + 1],
                            qy[sx + 1][sy + 1],
                            qz[sx + 1][sy + 1],
                            ub,
                            vb,
                            ql[sx + 1][sy + 1],
                            texels,
                            texSize);
                    frame.texturedTriangle(
                            id,
                            qx[sx][sy],
                            qy[sx][sy],
                            qz[sx][sy],
                            ua,
                            va,
                            ql[sx][sy],
                            qx[sx + 1][sy + 1],
                            qy[sx + 1][sy + 1],
                            qz[sx + 1][sy + 1],
                            ub,
                            vb,
                            ql[sx + 1][sy + 1],
                            qx[sx][sy + 1],
                            qy[sx][sy + 1],
                            qz[sx][sy + 1],
                            ua,
                            vb,
                            ql[sx][sy + 1],
                            texels,
                            texSize);
                    continue;
                }
                frame.hslTriangle(
                        id,
                        qx[sx][sy],
                        qy[sx][sy],
                        qz[sx][sy],
                        baseLum * ql[sx][sy],
                        qx[sx + 1][sy],
                        qy[sx + 1][sy],
                        qz[sx + 1][sy],
                        baseLum * ql[sx + 1][sy],
                        qx[sx + 1][sy + 1],
                        qy[sx + 1][sy + 1],
                        qz[sx + 1][sy + 1],
                        baseLum * ql[sx + 1][sy + 1],
                        hueSat,
                        Models3D.PALETTE,
                        1);
                frame.hslTriangle(
                        id,
                        qx[sx][sy],
                        qy[sx][sy],
                        qz[sx][sy],
                        baseLum * ql[sx][sy],
                        qx[sx + 1][sy + 1],
                        qy[sx + 1][sy + 1],
                        qz[sx + 1][sy + 1],
                        baseLum * ql[sx + 1][sy + 1],
                        qx[sx][sy + 1],
                        qy[sx][sy + 1],
                        qz[sx][sy + 1],
                        baseLum * ql[sx][sy + 1],
                        hueSat,
                        Models3D.PALETTE,
                        1);
            }
        }
    }

    /** Bilinear height inside a tile, for shading a sub-cell. */
    private static double qzHeight(double[][] corner, int tx, int ty, int i, int j, int s) {
        double fx = i / (double) s, fy = j / (double) s;
        return corner[tx][ty] * (1 - fx) * (1 - fy)
                + corner[tx + 1][ty] * fx * (1 - fy)
                + corner[tx][ty + 1] * (1 - fx) * fy
                + corner[tx + 1][ty + 1] * fx * fy;
    }

    private static void shadeAndFill(
            Raster frame,
            int id,
            int rgb,
            int ax,
            int ay,
            int bx,
            int by,
            int cx2,
            int cy2,
            double[][] corner,
            int[][] px,
            int[][] py,
            double[][] pz) {
        double[] normal =
                faceNormal(
                        ax * TILE,
                        -corner[ax][ay],
                        ay * TILE,
                        bx * TILE,
                        -corner[bx][by],
                        by * TILE,
                        cx2 * TILE,
                        -corner[cx2][cy2],
                        cy2 * TILE);
        int shaded = Raster.shade(rgb, normal, LIGHT, AMBIENT);
        frame.triangle(
                id,
                px[ax][ay],
                py[ax][ay],
                pz[ax][ay],
                px[bx][by],
                py[bx][by],
                pz[bx][by],
                px[cx2][cy2],
                py[cx2][cy2],
                pz[cx2][cy2],
                Rgb.OPAQUE | shaded);
    }

    /**
     * World point to screen. Yaw about the vertical, then pitch, then a straight orthographic drop.
     *
     * <p>Depth is negated on the way out, and that is not a detail. The camera looks down at the
     * world from above, so raising a point brings it nearer; the rotation above measures the
     * opposite way, and {@link Raster} keeps the <i>smaller</i> depth. Left alone, everything
     * standing on the ground sinks into it - and terrain alone gives nothing away, because a
     * heightfield seen from above hardly ever occludes itself. It cost an afternoon of invisible
     * npcs to notice.
     */
    private static double[] project(
            double wx,
            double wy,
            double wz,
            double sinY,
            double cosY,
            double sinP,
            double cosP,
            double scale,
            double cx,
            double cy,
            double offX,
            double offZ) {
        wx += offX;
        wz += offZ;
        double rx = wx * cosY + wz * sinY;
        double rz = wz * cosY - wx * sinY;
        double ry = wy * cosP - rz * sinP;
        double depth = -(wy * sinP + rz * cosP);
        return new double[] {cx + rx * scale, cy - ry * scale, depth};
    }

    /** Fits a whole region in the frame at zoom 1, so it opens looking sensible. */
    private static double fitScale(int width, int height, double zoom) {
        double span = RegionToml.SIZE * TILE * FIT_MARGIN;
        return Math.min(width, height) / span * Math.max(MIN_ZOOM, zoom);
    }

    private static double[] faceNormal(
            double ax,
            double ay,
            double az,
            double bx,
            double by,
            double bz,
            double cx,
            double cy,
            double cz) {
        double ux = bx - ax, uy = by - ay, uz = bz - az;
        double vx = cx - ax, vy = cy - ay, vz = cz - az;
        double[] n =
                normalise(new double[] {uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx});
        // Ground faces up; a normal pointing away just means the winding of that
        // half of the tile runs the other way, which is not a lighting decision.
        return n[1] < 0 ? new double[] {-n[0], -n[1], -n[2]} : n;
    }

    private static double[] normalise(double[] v) {
        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < NEAR_ZERO) {
            return new double[] {0, 1, 0};
        }
        return new double[] {v[0] / len, v[1] / len, v[2] / len};
    }
}
