package com.ucm.render;

import com.ucm.GameUnits;
import com.ucm.cache.LocKind;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.toml.RegionToml;

import java.util.List;

/**
 * The objects standing on a region: walls, roofs, and eventually the rest.
 *
 * <p>A tile's {@code objects} entry packs an id with a type and a rotation. The type is not
 * decoration - it decides both which of the object's models is drawn and where the thing sits, and
 * the two go together. A wall definition carries a straight run and a corner piece under different
 * types, and the tile asks for one of them by name.
 *
 * <p>Rotation is a quarter turn, and the client's own units are used rather than degrees so it can
 * be handed straight to the same rotation npcs use. Zero is south for the same reason: an unrotated
 * model is already facing that way.
 */
public final class Locs3D {

    /** Ids from here up are objects in the picking buffer. */
    public static final int ID_BASE = Npcs3D.ID_BASE + 4096;

    /** What kind of thing a type is, which is what the toggles switch on. */
    public enum Kind {
        WALL,
        DECORATION,
        SCENERY,
        ROOF,
        GROUND
    }

    /**
     * Which family an object type belongs to.
     *
     * <p>The client's own banding. Worth naming rather than testing inline: the numbers say nothing
     * on their own, and "type &lt;= 3" scattered through the code is how one of these bands quietly
     * gains a member.
     */
    /**
     * How far a wall decoration is pushed into its tile, in world units.
     *
     * <p>A decoration's model is authored flush with the tile boundary, and so is the wall it
     * belongs to - both start at 64 units from the tile centre. Placed as stored, the decoration
     * therefore ends up buried in the half of the wall that faces away from the tile, which for a
     * building means the window is inside it. Measured on the wall at 13,33: the wall occupies 48
     * to 64, the window 56 to 64, and the outdoor side is the one at 48.
     *
     * <p>Eighteen clears a standard sixteen-unit wall with two units to spare, which is what stops
     * the two faces trading pixels. Of 0, 8, 16 and 24 tried, only a displacement past the wall put
     * the window outdoors and left the indoor face clean.
     *
     * <p>A displacement rather than a depth bias, and rather than a half turn. A depth bias settles
     * the flush faces the same way from either side, so the window starts showing indoors as well;
     * a half turn moves the model a whole tile and leaves it floating in front of the wall.
     */
    private static final double DECORATION_IN = 18.0;

    /**
     * Splitting the drawing between workers: not below these, at most this many bands, each at
     * least this tall.
     */
    private static final int MIN_SPLIT_OBJECTS = 200, MIN_SPLIT_HEIGHT = 200;

    private static final int MAX_BANDS = 16, MIN_BAND_HEIGHT = 64;

    public static Kind kindOf(int type) {
        return switch (LocKind.of(type)) {
            case WALL -> Kind.WALL;
            case WALL_DECORATION -> Kind.DECORATION;
            case SCENERY -> Kind.SCENERY;
            case ROOF -> Kind.ROOF;
            case GROUND_DECORATION -> Kind.GROUND;
        };
    }

    /** One object, ready to draw. */
    public static final class Placed {
        public final ModelDefinition model;
        public final int tileX, tileY;
        public final int width, height;

        /** Client angle units, 0..2047. */
        public final int facing;

        public final List<int[]> recolours;
        public final Kind kind;
        public final int index;

        /**
         * The plane the object is stored on, which is not always the one it is drawn at - see
         * {@code RegionToml.bridge}. Kept so the model sits on the ground it was built for rather
         * than the ground it appears over.
         */
        public final int plane;

        /** The definition's opcode 62 - see {@code Defs.Def.rotated}. */
        public final boolean mirrored;

        /** {@code model_size}, in 128ths - see {@code Defs.Def.modelSizeX}. */
        public final int scaleX, scaleHeight, scaleZ;

        /** The cache entry this object came from, for editing. Null in previews. */
        public final RegionToml.Loc loc;

        /**
         * Pulled down from a storey above the plane being drawn.
         *
         * <p>Gated by the Roofs toggle whatever its own kind is. A building's roof is not one kind
         * of object: on region 48_54 the plane above the ground floor holds 86 roof pieces and also
         * 199 walls, 36 decorations and 14 pieces of scenery, all of them part of the same
         * roofline. Filtering that by {@link Kind#ROOF} drew the tiles and left out the gables,
         * which is the half-a-roof this exists to fix.
         *
         * <p>Not final only because the one place that knows sets it after construction; the five
         * chained constructors below would otherwise all grow a parameter that means nothing to any
         * of their other callers.
         */
        public boolean fromAbove;

        /**
         * The ground item this stands for, or null for a region object.
         *
         * <p>Items are not in the region file, so {@link #loc} is null for them - and an editor
         * with only that to go on cannot tell a ground item from an object whose entry it has lost,
         * which is how Remove came to quietly do nothing to a box lying on the floor.
         *
         * <p>Set after construction for the same reason as {@code fromAbove}: five chained
         * constructors would otherwise carry a parameter that means nothing to any of their other
         * callers.
         */
        public com.ucm.toml.ItemSpawns.Spawn item;

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int width,
                int height,
                int facing,
                List<int[]> recolours,
                Kind kind) {
            this(index, model, tileX, tileY, width, height, facing, recolours, kind, 0);
        }

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int width,
                int height,
                int facing,
                List<int[]> recolours,
                Kind kind,
                int plane) {
            this(index, model, tileX, tileY, width, height, facing, recolours, kind, plane, false);
        }

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int width,
                int height,
                int facing,
                List<int[]> recolours,
                Kind kind,
                int plane,
                boolean mirrored) {
            this(
                    index,
                    model,
                    tileX,
                    tileY,
                    width,
                    height,
                    facing,
                    recolours,
                    kind,
                    plane,
                    mirrored,
                    GameUnits.LIFE_SIZE,
                    GameUnits.LIFE_SIZE,
                    GameUnits.LIFE_SIZE);
        }

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int width,
                int height,
                int facing,
                List<int[]> recolours,
                Kind kind,
                int plane,
                boolean mirrored,
                int scaleX,
                int scaleHeight,
                int scaleZ) {
            this(
                    index,
                    model,
                    tileX,
                    tileY,
                    width,
                    height,
                    facing,
                    recolours,
                    kind,
                    plane,
                    mirrored,
                    scaleX,
                    scaleHeight,
                    scaleZ,
                    null);
        }

        public Placed(
                int index,
                ModelDefinition model,
                int tileX,
                int tileY,
                int width,
                int height,
                int facing,
                List<int[]> recolours,
                Kind kind,
                int plane,
                boolean mirrored,
                int scaleX,
                int scaleHeight,
                int scaleZ,
                RegionToml.Loc loc) {
            this.scaleX = scaleX <= 0 ? GameUnits.LIFE_SIZE : scaleX;
            this.scaleHeight = scaleHeight <= 0 ? GameUnits.LIFE_SIZE : scaleHeight;
            this.scaleZ = scaleZ <= 0 ? GameUnits.LIFE_SIZE : scaleZ;
            this.mirrored = mirrored;
            this.plane = plane;
            this.index = index;
            this.model = model;
            this.tileX = tileX;
            this.tileY = tileY;
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
            this.facing = facing;
            this.recolours = recolours;
            this.kind = kind;
            this.loc = loc;
        }
    }

    private Locs3D() {}

    /** Draws the objects whose kind is wanted, into a frame already holding the ground. */
    public static void draw(
            Raster frame,
            Terrain terrain,
            List<Placed> objects,
            Surface3D.Camera camera,
            int plane,
            int width,
            int height,
            java.util.Set<Kind> kinds,
            GroundTextures textures) {
        if (frame == null) {
            return;
        }
        draw(
                frame,
                terrain,
                objects,
                Surface3D.projector(camera, width, height),
                plane,
                width,
                height,
                kinds,
                textures,
                0);
    }

    /**
     * The same, through a projector the caller built and into an id slot.
     *
     * <p>What a neighbouring region uses: its projector is this one translated, so its objects land
     * beside these rather than among them, and its ids are shifted clear of theirs so a click can
     * tell the two apart. Both are the identity for the region being edited.
     */
    public static void draw(
            Raster frame,
            Terrain terrain,
            List<Placed> objects,
            Surface3D.Projector p,
            int plane,
            int width,
            int height,
            java.util.Set<Kind> kinds,
            GroundTextures textures,
            int idOffset) {
        if (frame == null || terrain == null || objects == null || objects.isEmpty()) {
            return;
        }
        java.util.List<Ready> ready = place(terrain, objects, p, plane, kinds, width);
        if (ready.isEmpty()) {
            return;
        }
        int bands = bandsFor(ready.size(), height);
        if (bands <= 1) {
            drawBand(frame, terrain, ready, p, textures, 0, height, idOffset);
            return;
        }
        parallel(frame, terrain, ready, p, width, height, textures, bands, idOffset);
    }

    /**
     * One object worked out far enough to say where it lands on screen.
     *
     * <p>Everything here used to be recomputed inside every band - a terrain lookup, a rotation, a
     * projection, per object per band - only for seven bands out of eight to throw the answer away.
     * It does not depend on the band, so it is done once.
     */
    private static final class Ready {
        final Placed loc;
        final double originX, originY, originZ;
        final double lift;

        /** The bounding sphere on screen: centre row, and how far it reaches. */
        final double centreY, extent;

        Ready(
                Placed loc,
                double originX,
                double originY,
                double originZ,
                double lift,
                double centreY,
                double extent) {
            this.loc = loc;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.lift = lift;
            this.centreY = centreY;
            this.extent = extent;
        }
    }

    /**
     * Where every object of the wanted kinds lands, dropping those off frame.
     *
     * <p>The horizontal test happens here for good: an object off the side of the frame is off it
     * for every band. Only the vertical one is left for the bands, because that is the one that
     * differs between them.
     */
    private static java.util.List<Ready> place(
            Terrain terrain,
            List<Placed> objects,
            Surface3D.Projector p,
            int plane,
            java.util.Set<Kind> kinds,
            int width) {
        int n = RegionToml.SIZE;
        double depthPerPixel = p.depthPerPixel();
        double scale = p.scale();
        java.util.List<Ready> out = new java.util.ArrayList<>();
        double[] at = new double[GameUnits.AXES];
        for (Placed loc : objects) {
            // Anything carried down from a storey above answers to the Roofs
            // toggle rather than to its own kind, so a roofline made of walls
            // and gables comes and goes in one piece.
            if (kinds != null && !kinds.contains(loc.fromAbove ? Kind.ROOF : loc.kind)) {
                continue;
            }
            // A rotated footprint swaps its sides, the same way the flat view's
            // widthAt/heightAt do, or a two-by-one bench sits across the wrong
            // pair of tiles half the time.
            boolean turned = (loc.facing / GameUnits.QUARTER_TURN) % 2 == 1;
            double w = turned ? loc.height : loc.width;
            double h = turned ? loc.width : loc.height;

            double tx = loc.tileX + w / 2.0;
            double ty = loc.tileY + h / 2.0;

            // A wall decoration is moved through its wall to the face it
            // belongs on - see DECORATION_IN.
            double outX = 0, outZ = 0;
            if (loc.kind == Kind.DECORATION) {
                // Inward is +x before the facing is applied, the model being
                // authored against the west edge of its tile.
                double a = GameUnits.radians(loc.facing);
                outX = Math.cos(a) * DECORATION_IN;
                outZ = Math.sin(a) * DECORATION_IN;
            }

            double originX = (tx - n / 2.0) * Surface3D.TILE + outX;
            double originZ = (n / 2.0 - ty) * Surface3D.TILE + outZ;
            // The ground directly under where the model is put, rather than at
            // one corner of the tile it stands on. An object is placed at the
            // middle of its footprint but used to take its height from a
            // corner, so on any slope it stood at a height belonging to a point
            // it was not at - sunk into the hill at the high corner, hovering
            // over it at the low one. Measured on 48_54: 13.5% of objects more
            // than one height step out, 3.7% more than thirty units, the worst
            // 156 - well over a tile's width.
            //
            // groundAt interpolates the same two triangles the surface itself
            // draws, so this is not close to the ground, it is exactly on it.
            double originY = -groundAt(terrain, originX, originZ, loc.plane, n);

            // A bounding sphere, which the orthographic projection turns into a
            // circle of exactly radius * scale - no perspective to widen it -
            // so the test is tight without needing a margin.
            double worstScale =
                    Math.max(loc.scaleX, Math.max(loc.scaleHeight, loc.scaleZ))
                            / (double) GameUnits.LIFE_SIZE;
            double reach = Models3D.radius(loc.model) * worstScale * scale;
            // The sphere is centred on the placement origin, and two kinds move
            // their geometry after that: a wall decoration is pushed through its
            // wall by DECORATION_IN, and a ground decoration is bent onto the
            // terrain. Both leave the sphere, so the band test - which is the
            // only test tight enough to notice - gets their displacement back
            // as slack.
            double slack =
                    (loc.kind == Kind.DECORATION || loc.kind == Kind.GROUND)
                            ? DECORATION_IN * scale + Surface3D.TILE * scale
                            : 0;
            p.project(originX, originY, originZ, at);
            if (at[0] + reach < 0 || at[0] - reach > width) {
                continue;
            }
            // Anything lying flat on the floor is coplanar with it and would
            // otherwise come out speckled. Lifted a pixel and a half in depth,
            // the same measure the tile grid uses, for the same reason.
            //
            // Asking the kind alone was not enough. A ground decoration is
            // type 22 and was covered; the Wilderness Ditch is a flat plate
            // filed as ordinary scenery, so it fought the ground along every
            // tile of the ditch. The geometry knows, and the type does not.
            double lift =
                    loc.kind == Kind.GROUND || Models3D.flat(loc.model)
                            ? depthPerPixel * LIFT_PIXELS
                            : 0;
            out.add(new Ready(loc, originX, originY, originZ, lift, at[1], reach + slack));
        }
        return out;
    }

    /**
     * How many workers this frame is worth splitting between.
     *
     * <p>Not for a handful of objects: a band costs a thread hand-off and its own pass over the
     * object list, which is more than drawing forty models. Capped at the machine's cores because
     * bands beyond that only take turns.
     */
    private static int bandsFor(int objects, int height) {
        if (!Threads.parallel() || objects < MIN_SPLIT_OBJECTS || height < MIN_SPLIT_HEIGHT) {
            return 1;
        }
        return Math.max(
                1,
                Math.min(
                        Runtime.getRuntime().availableProcessors(),
                        Math.min(MAX_BANDS, height / MIN_BAND_HEIGHT)));
    }

    /**
     * The frame split into horizontal strips, one per worker.
     *
     * <p>Each worker holds a view of the same frame clipped to its own rows, so no two of them can
     * write the same pixel and the depth test stays a plain read-then-write with no locking. The
     * work is divided by <em>screen area</em> rather than by object because the objects have to be
     * drawn in the frame's shared depth buffer, and dividing the list instead would have several
     * threads meeting over the same pixels.
     *
     * <p>Each band also culls to its own rows before transforming anything, so a model is only
     * transformed by the one or two bands it actually covers - without that, every band would
     * transform every model and the duplicated work would eat most of what the threads gain.
     */
    private static void parallel(
            Raster frame,
            Terrain terrain,
            List<Ready> ready,
            Surface3D.Projector p,
            int width,
            int height,
            GroundTextures textures,
            int bands,
            int idOffset) {
        java.util.List<java.util.concurrent.Callable<Void>> work = new java.util.ArrayList<>(bands);
        int step = (height + bands - 1) / bands;
        for (int i = 0; i < bands; i++) {
            int y0 = i * step;
            int y1 = Math.min(height, y0 + step);
            if (y0 >= y1) {
                continue;
            }
            Raster view = frame.band(y0, y1);
            work.add(() -> {
                drawBand(view, terrain, ready, p, textures, y0, y1, idOffset);
                return null;
            });
        }
        Threads.runAll(work);
    }

    /** Every object that reaches these rows, drawn into a view of just them. */
    private static void drawBand(
            Raster frame,
            Terrain terrain,
            List<Ready> ready,
            Surface3D.Projector p,
            GroundTextures textures,
            int y0,
            int y1,
            int idOffset) {
        for (Ready r : ready) {
            // The only test left to make: everything else about where this
            // object sits was settled before the bands were handed out.
            if (r.centreY + r.extent < y0 || r.centreY - r.extent > y1) {
                continue;
            }
            drawOne(frame, terrain, r, p, textures, idOffset);
        }
    }

    private static void drawOne(
            Raster frame,
            Terrain terrain,
            Ready r,
            Surface3D.Projector p,
            GroundTextures textures,
            int idOffset) {
        Placed loc = r.loc;
        // A ground decoration follows the land; everything else stands on it.
        // Nearly a quarter of them here lie on a tile whose corners differ, so
        // placed rigidly at the one height in the middle a path or a rug sinks
        // into the hill at its high end. Bending it is what the client does, and
        // it only makes sense for things authored flat against the floor - a
        // bench contoured the same way would come out warped.
        int n = RegionToml.SIZE;
        Models3D.Contour contour =
                loc.kind == Kind.GROUND
                        ? (wx, wz) -> groundAt(terrain, wx, wz, loc.plane, n)
                        : null;
        // The lift again, as a hint a capture keeps: see TriangleSink. The same
        // test place() uses, since r.lift itself is zero seen from straight above.
        frame.liftHint(loc.kind == Kind.GROUND || Models3D.flat(loc.model) ? LIFT_PIXELS : 0);
        Models3D.draw(
                frame,
                loc.model,
                p,
                r.originX,
                r.originY,
                r.originZ,
                loc.scaleX,
                loc.scaleHeight,
                loc.scaleZ,
                loc.facing,
                loc.recolours,
                textures,
                idOffset + ID_BASE + loc.index,
                r.lift,
                contour,
                loc.mirrored);
        frame.liftHint(0);
    }

    /** How far a flat object is lifted off the floor, in depth-per-pixel units. */
    public static final double LIFT_PIXELS = 1.5;

    /**
     * Ground height at a world point, interpolated across the tile's corners.
     *
     * <p>The inverse of the mapping {@code Surface3D} lays the grid out with: {@code wx = (x - n/2)
     * * TILE} and {@code wz = (n/2 - y) * TILE}, so y runs back the other way here as it does
     * everywhere else in this view.
     */
    private static double groundAt(Terrain terrain, double wx, double wz, int z, int n) {
        double fx = wx / Surface3D.TILE + n / 2.0;
        double fy = n / 2.0 - wz / Surface3D.TILE;
        int ix = (int) Math.floor(fx), iy = (int) Math.floor(fy);
        double dx = fx - ix, dy = fy - iy;
        // A decoration on the region's edge has vertices hanging over the side,
        // and cornerHeight only guards its top end - below zero it indexes
        // straight off the array. Clamped here rather than there because the
        // edge corners genuinely belong to the neighbour, which cornerHeight
        // knows how to ask for and this does not.
        double h00 = terrain.cornerHeight(edge(ix), edge(iy), z);
        double h10 = terrain.cornerHeight(edge(ix + 1), edge(iy), z);
        double h01 = terrain.cornerHeight(edge(ix), edge(iy + 1), z);
        double h11 = terrain.cornerHeight(edge(ix + 1), edge(iy + 1), z);
        // Interpolate the same two triangles the surface itself draws, split
        // along the (x,y)-(x+1,y+1) diagonal. A bilinear patch sits off that
        // surface on a tile whose corners are not coplanar, so a contoured
        // decal would sink below the ground it is meant to lie on - gaps along
        // every slope. Matching the surface puts the decal exactly on it, and
        // the lift in drawOne is then enough to keep it in front everywhere.
        if (dx >= dy) {
            return h00 + (h10 - h00) * dx + (h11 - h10) * dy;
        }
        return h00 + (h11 - h01) * dx + (h01 - h00) * dy;
    }

    /** Corner indices run 0..SIZE inclusive - the north and east edges included. */
    private static int edge(int v) {
        return v < 0 ? 0 : Math.min(v, RegionToml.SIZE);
    }
}
