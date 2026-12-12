package com.ucm.render;

import com.ucm.GameUnits;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.toml.RegionToml;

import java.util.List;

/**
 * Npc models standing on the surface, at the size the game draws them.
 *
 * <p>No fitting and no framing: unlike the browser's turntable, which scales a model to look good
 * in a box, a model here has to come out the size it really is next to the ground it stands on.
 * That means three things the preview never had to care about.
 *
 * <ul>
 *   <li><b>The cache's own scaling.</b> {@code scale_width} and {@code scale_height} are in 128ths,
 *       and about one npc in five sets one. Ignoring them draws every giant at the size of a man.
 *   <li><b>The feet, not the middle.</b> An npc model's origin is where it stands, so it is placed
 *       at ground height directly - centring it the way the preview does would bury it to the
 *       waist.
 *   <li><b>The tile centre.</b> A spawn names a tile, not a point, and a multi-tile npc is centred
 *       across its whole footprint.
 * </ul>
 */
public final class Npcs3D {

    /** Ids from here up are npcs in the picking buffer; below are tiles. */
    public static final int ID_BASE = RegionToml.SIZE * RegionToml.SIZE;

    /** One npc, ready to draw. */
    public static final class Placed {
        public final ModelDefinition model;

        /** Region-local tile, south-west corner of the footprint. */
        public final int tileX, tileY;

        /** Tiles across, for centring. */
        public final int size;

        /**
         * Facing, in the client's own angle units: 0..2047, zero is south.
         *
         * <p>Kept in client units rather than converted to degrees so it can be compared against
         * the server's {@code Direction} table without a rounding step in between. South is zero
         * because that is the way a model is built - a model with no rotation is already facing
         * south.
         */
        public final int facing;

        public final int scaleWidth, scaleHeight;
        public final List<int[]> recolours;

        /** Index into the caller's own list, so a pick can be resolved back. */
        public final int index;

        /**
         * The plane whose surface this npc stands on.
         *
         * <p>Not always the plane being viewed. On a bridged column what you stand on is stored one
         * level up, so an npc on the exchange platform belongs to plane 1 while being looked at on
         * plane 0. Reading the view plane instead put all six clerks 56 units into the floor.
         */
        public final int plane;

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int size,
                int facing,
                int scaleWidth,
                int scaleHeight,
                List<int[]> recolours) {
            this(index, model, tileX, tileY, size, facing, scaleWidth, scaleHeight, recolours, -1);
        }

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int size,
                int facing,
                int scaleWidth,
                int scaleHeight,
                List<int[]> recolours,
                int plane) {
            this.plane = plane;
            this.index = index;
            this.model = model;
            this.tileX = tileX;
            this.tileY = tileY;
            this.size = Math.max(1, size);
            this.facing = facing;
            this.scaleWidth = scaleWidth <= 0 ? GameUnits.LIFE_SIZE : scaleWidth;
            this.scaleHeight = scaleHeight <= 0 ? GameUnits.LIFE_SIZE : scaleHeight;
            this.recolours = recolours;
        }
    }

    private Npcs3D() {}

    /**
     * Draws every npc into a frame the surface has already been drawn into.
     *
     * <p>Same frame, same depth buffer, so an npc behind a rise is hidden by it without anything
     * having to sort them.
     */
    public static void draw(
            Raster frame,
            Terrain terrain,
            List<Placed> npcs,
            Surface3D.Camera camera,
            int plane,
            int width,
            int height,
            GroundTextures textures) {
        if (frame == null) {
            return;
        }
        draw(
                frame,
                terrain,
                npcs,
                Surface3D.projector(camera, width, height),
                plane,
                width,
                height,
                textures,
                0);
    }

    /** The same, through a caller's projector and into an id slot - see Locs3D. */
    public static void draw(
            Raster frame,
            Terrain terrain,
            List<Placed> npcs,
            Surface3D.Projector p,
            int plane,
            int width,
            int height,
            GroundTextures textures,
            int idOffset) {
        if (frame == null || terrain == null || npcs == null || npcs.isEmpty()) {
            return;
        }
        for (Placed npc : npcs) {
            drawOne(frame, terrain, npc, p, plane, textures, width, height, idOffset);
        }
    }

    private static void drawOne(
            Raster frame,
            Terrain terrain,
            Placed npc,
            Surface3D.Projector p,
            int plane,
            GroundTextures textures,
            int width,
            int height,
            int idOffset) {
        int n = RegionToml.SIZE;
        double half = npc.size / 2.0;
        double tx = npc.tileX + half;
        double ty = npc.tileY + half;

        // Ground under the middle of the footprint. Sampling one corner instead
        // leaves a big npc leaning off a slope.
        double ground =
                terrain.tileHeight(
                        Math.min(n - 1, npc.tileX + npc.size / 2),
                        Math.min(n - 1, npc.tileY + npc.size / 2),
                        npc.plane < 0 ? plane : npc.plane);

        // Off the frame, and not worth transforming - see Locs3D.
        double originX = (tx - n / 2.0) * Surface3D.TILE;
        double originZ = (n / 2.0 - ty) * Surface3D.TILE;
        double worstScale =
                Math.max(npc.scaleWidth, npc.scaleHeight) / (double) GameUnits.LIFE_SIZE;
        double reach = Models3D.radius(npc.model) * worstScale * p.scale();
        double[] at = p.project(originX, -ground, originZ);
        if (at[0] + reach < 0
                || at[0] - reach > width
                || at[1] + reach < 0
                || at[1] - reach > height) {
            return;
        }

        Models3D.draw(
                frame,
                npc.model,
                p,
                originX,
                -ground,
                originZ,
                npc.scaleWidth,
                npc.scaleHeight,
                npc.facing,
                npc.recolours,
                textures,
                idOffset + ID_BASE + npc.index,
                0);
    }
}
