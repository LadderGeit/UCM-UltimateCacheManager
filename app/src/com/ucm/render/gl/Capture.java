package com.ucm.render.gl;

import com.ucm.render.GroundTextures;
import com.ucm.render.Locs3D;
import com.ucm.render.MapRender;
import com.ucm.render.Npcs3D;
import com.ucm.render.Raster;
import com.ucm.render.Surface3D;
import com.ucm.render.Terrain;
import com.ucm.render.Threads;
import com.ucm.toml.RegionToml;

import java.util.List;
import java.util.Set;

/**
 * A region's triangles, taken from the software passes rather than rebuilt.
 *
 * <p>Each pass is run once into a {@linkplain Raster#capturing capturing frame} through a camera
 * looking straight down, and what it hands the raster becomes a {@link Mesh}. Straight down for
 * three reasons:
 *
 * <ul>
 *   <li>Every depth bias the passes add - face priorities, the lift on flat objects, the grid's
 *       clearance - scales with how steeply depth runs across the screen, and looking straight down
 *       that is zero. The geometry comes out unbiased, and the biases travel as hints instead.
 *   <li>A one-sided decal is culled by its winding on screen, and every camera the editor allows
 *       looks down on the world, so this is the answer they would all give.
 *   <li>Height does not move anything sideways, so the frame only has to fit the region's
 *       footprint.
 * </ul>
 *
 * <p>The frame is huge - eight pixels to a world unit, a quarter of a million wide - so that the
 * few triangles the passes draw with rounded coordinates lose an eighth of a unit at most, and so
 * that nothing overhanging a region's edge is culled. A capturing frame stores no pixels, so its
 * size costs nothing.
 */
final class Capture {

    /** The capture frame's side, in pixels. */
    static final int SIDE = 1 << 18;

    /** Pixels per world unit in it. */
    static final double PIXELS_PER_UNIT = 8;

    /** A camera pitch looking straight down, in degrees. */
    private static final double STRAIGHT_DOWN = 90;

    private Capture() {}

    /** The straight-down camera, zoomed to {@link #PIXELS_PER_UNIT}. */
    private static Surface3D.Camera camera() {
        Surface3D.Camera c = new Surface3D.Camera();
        c.yaw = 0;
        c.pitch = STRAIGHT_DOWN;
        // fitScale is side / (region span * FIT_MARGIN) * zoom; solved for the scale.
        c.zoom = PIXELS_PER_UNIT * RegionToml.SIZE * Surface3D.TILE * Surface3D.FIT_MARGIN / SIDE;
        return c;
    }

    private static Surface3D.Projector projector() {
        return Surface3D.projector(camera(), SIDE, SIDE);
    }

    /** The ground for one plane, with a bridge deck where the plane above has one. */
    static Mesh ground(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround,
            GroundTextures groundTextures,
            Textures textures) {
        Mesh mesh = new Mesh(projector(), textures);
        run(() ->
                Surface3D.render(
                        terrain,
                        ground,
                        plane,
                        camera(),
                        groundTextures,
                        SIDE,
                        SIDE,
                        0,
                        false,
                        Raster.capturing(SIDE, SIDE, mesh),
                        bridgeTiles,
                        bridgeGround));
        return mesh;
    }

    /** The objects of one kind - kinds are separate meshes so toggling one is free. */
    static Mesh objects(
            Terrain terrain,
            List<Locs3D.Placed> objects,
            int plane,
            Locs3D.Kind kind,
            GroundTextures groundTextures,
            Textures textures) {
        Mesh mesh = new Mesh(projector(), textures);
        Raster frame = Raster.capturing(SIDE, SIDE, mesh);
        run(() ->
                Locs3D.draw(
                        frame,
                        terrain,
                        objects,
                        projector(),
                        plane,
                        SIDE,
                        SIDE,
                        Set.of(kind),
                        groundTextures,
                        0));
        return mesh;
    }

    static Mesh npcs(
            Terrain terrain,
            List<Npcs3D.Placed> npcs,
            int plane,
            GroundTextures groundTextures,
            Textures textures) {
        Mesh mesh = new Mesh(projector(), textures);
        Raster frame = Raster.capturing(SIDE, SIDE, mesh);
        run(() ->
                Npcs3D.draw(
                        frame, terrain, npcs, projector(), plane, SIDE, SIDE, groundTextures, 0));
        return mesh;
    }

    /**
     * One thread, so triangles are recorded in the order the pass draws them.
     *
     * <p>That order is what decides ties in depth and the look of overlapping see-through faces, so
     * a capture taken by eight workers at once would draw slightly differently every time.
     * Capturing is a one-off per region and cheap next to rasterising, so there is nothing to win
     * by threading it.
     */
    private static void run(Runnable pass) {
        boolean was = Threads.parallel();
        Threads.setParallel(false);
        try {
            pass.run();
        } finally {
            Threads.setParallel(was);
        }
    }
}
