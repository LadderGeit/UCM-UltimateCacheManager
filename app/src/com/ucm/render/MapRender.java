package com.ucm.render;

import com.ucm.cache.LocKind;
import com.ucm.cache.MapFormat;
import com.ucm.toml.FloorColours;
import com.ucm.toml.NpcSpawns;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Map;

/**
 * Draws a region as the game would lay it out from above.
 *
 * <p>Deliberately free of Swing: the panel hands it a {@link Graphics2D} and so can a {@link
 * BufferedImage}. That is what makes the view checkable without a screen - "it looks the same as
 * before" is not something you can act on, and rendering to a file settles it.
 */
public final class MapRender {

    private static final int GRID = RegionToml.SIZE;

    /**
     * Objects darken the ground and take a light outline rather than having colours of their own. A
     * tinted fill reads as terrain, and a dark fill alone disappears on the dark half of the
     * palette - the outline is what makes a building legible over grass, stone and water alike.
     */
    private static final Color SCENERY = new Color(0, 0, 0, 90);

    private static final Color SCENERY_EDGE = new Color(0xF2, 0xF4, 0xF7, 95);
    private static final Color ROOF = new Color(0, 0, 0, 45);
    private static final Color WALL = new Color(0x0d, 0x0e, 0x11);
    private static final Color NOTHING = new Color(0x14, 0x16, 0x1a);

    private final RegionToml region;
    private final FloorColours floors;
    private final ObjectDefs defs;

    /** Optional, because spawns come from the server data rather than the cache. */
    private NpcSpawns spawns;

    private com.ucm.toml.ItemSpawns items;
    private int baseX = -1;
    private int baseY = -1;

    /** The minimap's yellow. Fixed, so a dot always reads as a dot. */
    private static final Color NPC = new Color(0xFF, 0xD9, 0x33);

    /** And its red, which is what a ground item is on the client's minimap. */
    private static final Color ITEM = new Color(0xFF, 0x3B, 0x3B);

    /**
     * Npc spawns are placed in world coordinates, so drawing them needs to know where this region
     * starts. Without an origin the layer stays off rather than putting dots in arbitrary places.
     */
    public void setSpawns(NpcSpawns spawns, int baseX, int baseY) {
        this.spawns = spawns;
        this.baseX = baseX;
        this.baseY = baseY;
    }

    public void setItems(com.ucm.toml.ItemSpawns items) {
        this.items = items;
    }

    public MapRender(RegionToml region, FloorColours floors, ObjectDefs defs) {
        this(region, floors, defs, 0, 0, null);
    }

    /**
     * The same, able to see the regions around this one.
     *
     * <p>Only the underlay blend uses them, and only for the five tiles nearest each edge - but
     * that is enough to matter, because without them the two sides of a boundary blend different
     * sets of tiles and come out different colours. See {@link #blendedUnderlays}.
     */
    public MapRender(
            RegionToml region,
            FloorColours floors,
            ObjectDefs defs,
            int regionX,
            int regionY,
            Terrain.Neighbours neighbours) {
        this.region = region;
        this.floors = floors;
        this.defs = defs;
        this.regionX = regionX;
        this.regionY = regionY;
        this.neighbours = neighbours;
    }

    private final int regionX, regionY;
    private final Terrain.Neighbours neighbours;

    /** Regions already looked up, including the ones that were not there. */
    private final java.util.Map<Long, RegionToml> around = new java.util.HashMap<>();

    /**
     * One tile, from this region or from whichever one holds it.
     *
     * <p>{@code x} and {@code y} may fall outside this region: the blend below asks for tiles up to
     * five past each edge.
     */
    private RegionToml.Tile tileAt(int x, int y, int plane) {
        if (x >= 0 && x < GRID && y >= 0 && y < GRID) {
            return region.peek(x, y, plane);
        }
        if (neighbours == null) {
            return null;
        }
        int rx = regionX + Math.floorDiv(x, GRID);
        int ry = regionY + Math.floorDiv(y, GRID);
        long key = ((long) rx << Integer.SIZE) | Integer.toUnsignedLong(ry);
        RegionToml held = around.get(key);
        if (held == null && !around.containsKey(key)) {
            held = neighbours.at(rx, ry);
            around.put(key, held);
        }
        return held == null
                ? null
                : held.peek(Math.floorMod(x, GRID), Math.floorMod(y, GRID), plane);
    }

    /** Renders one plane at {@code cell} pixels per tile. */
    public BufferedImage toImage(int plane, int cell, boolean objects) {
        BufferedImage image =
                new BufferedImage(GRID * cell, GRID * cell, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        paint(g, plane, cell, objects);
        g.dispose();
        return image;
    }

    /**
     * Which planes' ground the client paints on one tile, in painting order.
     *
     * <p>Asking for plane 0 does not simply mean "draw plane 0". The client's map composites, and
     * on two kinds of tile the answer is two planes:
     *
     * <ul>
     *   <li>A <b>bridge</b> - bit 2 of the settings on plane 1 - is drawn as plane 0 and then the
     *       plane above it on top, so the deck is what you see rather than the water underneath.
     *       Without this a bridge renders as the river it crosses.
     *   <li>Where the plane above has bit 8 set, that plane is drawn over this one. This is how an
     *       upper floor shows through on the world map.
     * </ul>
     *
     * <p>And bits 8 or 16 on the tile itself mean this plane is not drawn at all, leaving only
     * whatever the rule above adds.
     *
     * <p>Deliberately not applied to {@link #ground} or {@link #groundColours}. Those feed the
     * surface view, where the point is to see the plane being edited: compositing there would mean
     * editing plane 0 while looking at the floor above it.
     */
    public int[] groundPlanes(int x, int y, int plane) {
        boolean bridged = region.bridge(x, y);
        int tileZ = plane + (bridged ? 1 : 0);
        if (tileZ >= RegionToml.PLANES) {
            return NO_PLANES;
        }
        int[] out = new int[MAX_GROUND_PLANES];
        int n = 0;
        if ((region.settings(x, y, plane)
                        & (MapFormat.SETTING_DRAWN_BELOW | MapFormat.SETTING_NOT_DRAWN))
                == 0) {
            if (plane == 0 && bridged) {
                out[n++] = 0;
            }
            out[n++] = tileZ;
        }
        if (tileZ < RegionToml.PLANES - 1
                && (region.settings(x, y, tileZ + 1) & MapFormat.SETTING_DRAWN_BELOW) != 0) {
            out[n++] = tileZ + 1;
        }
        return n == out.length ? out : java.util.Arrays.copyOf(out, n);
    }

    private static final int[] NO_PLANES = new int[0];

    /** A bridge's river, its deck, and a floor above drawn through: at most three planes. */
    private static final int MAX_GROUND_PLANES = 3;

    /** Item and npc dots: at least this many pixels, else this fraction of a cell plus one. */
    private static final int ITEM_DOT_MIN = 3,
            ITEM_DOT_CELLS = 4,
            NPC_DOT_MIN = 4,
            NPC_DOT_CELLS = 3;

    /** Wall lines: at least this thick, else this fraction of a cell. */
    private static final float WALL_LINE_MIN = 2f, WALL_LINE_CELLS = 6f;

    /** Fields of {@link JagexHsl#fromRgb}: weighted hue, saturation, lightness, the weight. */
    private static final int WEIGHTED_HUE = 0, SATURATION = 1, LIGHTNESS = 2, HUE_WEIGHT = 3;

    /** The plain hue's scale, once the weight is divided back out. */
    private static final int HUE_SCALE = 256;

    /** The single-plane answer, for when compositing is switched off. */
    private static final int[][] ONLY = {{0}, {1}, {2}, {3}};

    /**
     * Whether a tile declares any ground of its own.
     *
     * <p>Its <em>own</em> ids, not the blended colour. The blend reaches five tiles past this one,
     * so it answers with a perfectly good colour for tiles that hold nothing at all. The client
     * asks whether the tile has an underlay or an overlay and draws nothing when it has neither,
     * which is what leaves the black margins around a region's mapped area - and, on a bridge, what
     * lets the water below show through an empty deck tile.
     */
    private boolean hasGround(RegionToml.Tile tile) {
        return tile != null && (tile.attrUnderlay != null || tile.overlay != null);
    }

    /**
     * Ground, then footprints, then walls. Order matters: a wall painted before the building beside
     * it gets covered by it, and walls are the feature you navigate by.
     */
    public void paint(Graphics2D g, int plane, int cell, boolean objects) {
        paint(g, plane, cell, objects, objects, false);
    }

    /**
     * Objects, walls and npcs are separate switches. Walls are the structural outline you navigate
     * by and footprints are the clutter on top, so binding them together means losing the outline
     * to hide the clutter.
     */
    public void paint(
            Graphics2D g, int plane, int cell, boolean objects, boolean walls, boolean npcs) {
        paint(g, plane, cell, objects, walls, npcs, true);
    }

    /**
     * @param composite whether to follow the client's plane rule - see {@link #groundPlanes}. On
     *     means a bridge shows its deck and a floor above shows through, which is the map the game
     *     draws. Off means the chosen plane and nothing else, which is what someone editing plane 0
     *     under a building may want to see instead.
     *     <p>Only the compositing is switched. A tile that declares no ground of its own still
     *     draws nothing either way, because that is not a plane question - it is what leaves the
     *     black edge around a region.
     */
    public void paint(
            Graphics2D g,
            int plane,
            int cell,
            boolean objects,
            boolean walls,
            boolean npcs,
            boolean composite) {
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                boolean drew = false;
                for (int p : composite ? groundPlanes(x, y, plane) : ONLY[plane]) {
                    Color[][] underlays = blendedUnderlays(p);
                    RegionToml.Tile tile = region.peek(x, y, p);
                    // The client copies a plane's tile pixel by pixel and skips
                    // the transparent ones, so a plane with nothing here leaves
                    // the one below showing. Judged per tile rather than per
                    // pixel, which differs only where an upper plane has a
                    // part-covering overlay shape and no underlay of its own.
                    if (!hasGround(tile)) {
                        continue;
                    }
                    paintTile(
                            g, tile, underlays[x][y], x * cell, (GRID - 1 - y) * cell, cell, drew);
                    drew = true;
                }
                if (!drew) {
                    // Every plane declined it. Painted rather than left alone,
                    // because this may be drawing over a component rather than
                    // into a fresh image.
                    g.setColor(NOTHING);
                    g.fillRect(x * cell, (GRID - 1 - y) * cell, cell, cell);
                }
            }
        }
        if (objects) {
            paintFootprints(g, plane, cell);
        }
        if (walls) {
            paintWalls(g, plane, cell);
        }
        if (npcs) {
            paintNpcs(g, plane, cell);
        }
    }

    /**
     * One dot per spawn, drawn last so nothing hides them. Deliberately the same yellow the game's
     * minimap uses, so a spawn reads as a spawn without a key.
     */
    /**
     * Ground items, as the red dots the minimap marks them with.
     *
     * <p>Drawn a little smaller than an npc and after them, so a tile holding both still reads as
     * "an npc, and something on the floor" rather than one dot in an ambiguous colour.
     */
    public void paintItems(Graphics2D g, int plane, int cell) {
        if (items == null || baseX < 0) {
            return;
        }
        Object was = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int size = Math.max(ITEM_DOT_MIN, cell / ITEM_DOT_CELLS + 1);
        g.setColor(ITEM);
        for (com.ucm.toml.ItemSpawns.Spawn s : items.inRegion(baseX, baseY, plane)) {
            int x = s.x - baseX;
            int y = s.y - baseY;
            int px = x * cell + (cell - size) / 2;
            int py = (GRID - 1 - y) * cell + (cell - size) / 2;
            g.fillOval(px, py, size, size);
        }
        if (was != null) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, was);
        }
    }

    public void paintNpcs(Graphics2D g, int plane, int cell) {
        if (spawns == null || baseX < 0) {
            return;
        }
        // Antialiased and a touch larger, or a 4px oval renders as a square.
        Object was = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int size = Math.max(NPC_DOT_MIN, cell / NPC_DOT_CELLS + 1);
        g.setColor(NPC);
        for (NpcSpawns.Spawn s : spawns.inRegion(baseX, baseY, plane)) {
            int x = s.x - baseX;
            int y = s.y - baseY;
            int px = x * cell + (cell - size) / 2;
            int py = (GRID - 1 - y) * cell + (cell - size) / 2;
            g.fillOval(px, py, size, size);
        }
        if (was != null) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, was);
        }
    }

    /**
     * How far underlay colours bleed into each other. The client blends terrain over a
     * neighbourhood rather than painting each tile its own colour, which is why several underlays
     * look nothing like their stored value: 115 is a saturated purple used only along path and
     * building edges, and raw it turns every boundary in the region violet.
     */
    private static final int BLEND = 5;

    /**
     * The blend for each plane, kept separately.
     *
     * <p>One slot would do if the map only ever drew a single plane, but it composites two on any
     * bridge - see {@link #groundPlanes} - and a single slot would then rebuild the blend twice per
     * tile.
     */
    private final Color[][][] blended = new Color[RegionToml.PLANES][][];

    /** Overlay wins where it has a colour, else the blended underlay, as in game. */
    public Color groundColour(RegionToml.Tile tile) {
        return groundColour(tile, null);
    }

    /**
     * Every tile's ground colour on one plane, blended the way the client blends.
     *
     * <p>Exposed for the surface view, which has to agree with this one exactly - if the 3D view
     * invented its own colours then any disagreement between the two would be an open question
     * rather than a bug with an obvious owner. The per-tile {@link #groundColour(RegionToml.Tile)}
     * above deliberately does not blend, so it is not a substitute.
     */
    public Color[][] groundColours(int plane) {
        Color[][] underlays = blendedUnderlays(plane);
        Color[][] out = new Color[RegionToml.SIZE][RegionToml.SIZE];
        for (int x = 0; x < RegionToml.SIZE; x++) {
            for (int y = 0; y < RegionToml.SIZE; y++) {
                out[x][y] = groundColour(region.peek(x, y, plane), underlays[x][y]);
            }
        }
        return out;
    }

    private Color groundColour(RegionToml.Tile tile, Color underlay) {
        if (tile == null) {
            return null;
        }
        if (tile.overlay != null) {
            Color c = floors.overlay(tile.overlay - 1);
            if (c != null) {
                return c;
            }
        }
        if (underlay != null) {
            return underlay;
        }
        return tile.attrUnderlay != null
                ? floors.underlay(tile.attrUnderlay - MapFormat.UNDERLAY_BASE)
                : null;
    }

    /**
     * Everything the surface view needs to paint one tile's ground.
     *
     * <p>Per tile rather than per sub-cell. The sub-cell form below is a 512x512 grid of colours
     * that has to be walked in full every frame just to ask "is this tile one colour?", and it
     * cannot describe a texture at all - a texture is a property of the overlay, not of a quarter
     * of a tile.
     */
    public static final class Ground {
        /** What the tile is made of where the overlay does not cover it. */
        public final Color underlay;

        /** The overlay's flat colour, or null when it only has a texture. */
        public final Color overlay;

        /** The overlay's texture, or -1 when it paints a flat colour. */
        public final int overlayTexture;

        /** Which parts the overlay covers, or null when it covers all or none. */
        public final byte[] mask;

        /** True when the overlay covers the whole tile. */
        public final boolean allOverlay;

        /**
         * Where the split actually falls, as a line - see {@link TileShapes}.
         *
         * <p>The mask beside it says the same thing at a fixed resolution, which is what the flat
         * view wants and what a surface cannot use without showing teeth along every edge.
         */
        public final int[] shapeLine;

        Ground(Color underlay, Color overlay, int overlayTexture, byte[] mask, boolean allOverlay) {
            this(underlay, overlay, overlayTexture, mask, allOverlay, null);
        }

        Ground(
                Color underlay,
                Color overlay,
                int overlayTexture,
                byte[] mask,
                boolean allOverlay,
                int[] shapeLine) {
            this.shapeLine = shapeLine;
            this.underlay = underlay;
            this.overlay = overlay;
            this.overlayTexture = overlayTexture;
            this.mask = mask;
            this.allOverlay = allOverlay;
        }

        /** Nothing to draw at all - no underlay and no overlay. */
        public boolean empty() {
            return underlay == null && overlay == null && overlayTexture < 0;
        }

        /** The one colour this tile is, or null when it is more than one thing. */
        public Color flat() {
            if (mask != null) {
                return null;
            }
            if (allOverlay) {
                return overlayTexture >= 0 ? null : overlay;
            }
            return underlay;
        }
    }

    /** One {@link Ground} per tile on a plane. */
    public Ground[][] ground(int plane) {
        Color[][] underlays = blendedUnderlays(plane);
        int n = RegionToml.SIZE;
        Ground[][] out = new Ground[n][n];
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                Color under = underlays[x][y];
                if (under == null && tile != null && tile.attrUnderlay != null) {
                    under = floors.underlay(tile.attrUnderlay - MapFormat.UNDERLAY_BASE);
                }
                Color over = null;
                int texture = -1;
                boolean hasOverlay = tile != null && tile.overlay != null;
                if (hasOverlay) {
                    over = floors.overlay(tile.overlay - 1);
                    texture = floors.overlayTexture(tile.overlay - 1);
                }
                byte[] mask = hasOverlay && (over != null || texture >= 0) ? shapeMask(tile) : null;
                out[x][y] =
                        new Ground(
                                under,
                                over,
                                texture,
                                mask,
                                hasOverlay && mask == null && (over != null || texture >= 0),
                                mask == null ? null : shapeLine(tile));
            }
        }
        return out;
    }

    /**
     * Ground colour at sub-tile resolution, with overlay shapes resolved.
     *
     * <p>{@link #groundColours(int)} gives one colour per tile, which is wrong wherever an overlay
     * only covers part of one - a riverbank tile comes back entirely water, and a whole shoreline
     * of grass renders blue. This returns {@link #SUB}x{@link #SUB} entries per tile instead, so
     * the surface view can split the tiles that need it and leave the rest alone.
     */
    public Color[][] groundSubColours(int plane) {
        Color[][] underlays = blendedUnderlays(plane);
        int n = RegionToml.SIZE;
        Color[][] out = new Color[n * SUB][n * SUB];
        for (int x = 0; x < n; x++) {
            for (int y = 0; y < n; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                Color flat = groundColour(tile, underlays[x][y]);
                Color overlay =
                        tile != null && tile.overlay != null
                                ? floors.overlay(tile.overlay - 1)
                                : null;
                byte[] mask = overlay == null ? null : shapeMask(tile);
                Color under =
                        underlays[x][y] != null
                                ? underlays[x][y]
                                : (tile != null && tile.attrUnderlay != null
                                        ? floors.underlay(
                                                tile.attrUnderlay - MapFormat.UNDERLAY_BASE)
                                        : null);
                for (int sy = 0; sy < SUB; sy++) {
                    for (int sx = 0; sx < SUB; sx++) {
                        Color c;
                        if (mask == null) {
                            c = flat;
                        } else {
                            // Row-major with y as the slow axis, the same walk
                            // paintTile uses - the other order transposes every
                            // mask and mirrors each triangle across its diagonal.
                            //
                            // The row is read back to front because sy here counts
                            // northward in world coordinates, while the mask rows
                            // count down the screen - and down the screen is south,
                            // since paintTile places tiles with (GRID - 1 - y).
                            // Flipping the tile origin without also flipping the
                            // rows inside it mirrors every half-tile: the seam of a
                            // riverbank ends up on the wrong side of its own tile.
                            // Two flips, not one.
                            int row = SUB - 1 - sy;
                            // Falling back to the tile's flat colour rather than
                            // leaving null: a shaped tile with no underlay of its
                            // own would otherwise punch sub-cell holes straight
                            // through the surface, which reads as speckled dirt
                            // along every riverbank.
                            c =
                                    mask[row * SUB + sx] == 0
                                            ? (under != null ? under : flat)
                                            : overlay;
                        }
                        out[x * SUB + sx][y * SUB + sy] = c;
                    }
                }
            }
        }
        return out;
    }

    /**
     * Averages each tile's underlay with its neighbours, skipping tiles that have none so a region
     * edge does not darken.
     *
     * <p>Across the region boundary where the regions around this one can be reached. A tile on the
     * edge otherwise averages only the half of its box that falls inside, and the tile facing it
     * next door averages the other half, so the two come out different colours and the boundary
     * shows as a hard line through ground that is continuous in the game. Measured on the 48_54
     * seams: a step of 33 to 45 in summed rgb, against 3.9 between neighbouring tiles within a
     * region.
     *
     * <p>This removes the fringes - underlay 115 is a saturated purple used only along path and
     * building edges, and unblended it outlines every boundary in violet.
     *
     * <p>Averaged in hue/saturation/lightness, as the game does, rather than in RGB. Hue is
     * weighted by {@link JagexHsl}'s multiplier so a near-grey tile barely shifts a saturated
     * neighbour's colour, which is what keeps a path running through grass from tinting green along
     * its whole length.
     */
    private Color[][] blendedUnderlays(int plane) {
        if (blended[plane] != null) {
            return blended[plane];
        }
        // Converted once per tile: the box below reads every tile up to
        // (2 * BLEND + 1) squared times, and calculateHsl is not free.
        //
        // Over a grid padded by the blend radius, so the box around an edge tile
        // is whole. Index p holds tile p - BLEND, which is in a neighbouring
        // region wherever that falls outside this one.
        int span = GRID + 2 * BLEND;
        int[][] hue = new int[span][span];
        int[][] sat = new int[span][span];
        int[][] light = new int[span][span];
        boolean[][] has = new boolean[span][span];
        for (int px = 0; px < span; px++) {
            for (int py = 0; py < span; py++) {
                int x = px - BLEND, y = py - BLEND;
                RegionToml.Tile tile = tileAt(x, y, plane);
                if (tile == null || tile.attrUnderlay == null) {
                    continue;
                }
                Color raw = floors.underlay(tile.attrUnderlay - MapFormat.UNDERLAY_BASE);
                if (raw == null) {
                    continue;
                }
                int[] hsl = JagexHsl.fromRgb(raw.getRGB() & Rgb.MASK);
                // Divided by its own multiplier here, which undoes the weighting
                // fromRgb applies and leaves a plain 0-255 hue to average.
                //
                // This weights every tile in the box equally. Weighting by the
                // multiplier instead - so a near-grey tile drags a saturated
                // neighbour's hue less - is the more defensible thing to do and
                // is what this did until it was measured: the client averages
                // them flat, and matching it took 33_86 from 9.2 to exact on all
                // 3,859 of its underlay tiles. The reasonable-sounding version
                // was wrong.
                hue[px][py] = hsl[WEIGHTED_HUE] * HUE_SCALE / hsl[HUE_WEIGHT];
                sat[px][py] = hsl[SATURATION];
                light[px][py] = hsl[LIGHTNESS];
                has[px][py] = true;
            }
        }

        Color[][] out = new Color[GRID][GRID];
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                // A tile with neither an underlay nor an overlay is not drawn in the client at all
                // - its scene
                // builder skips it - so it gets no blended colour either. Given one, it drew as the
                // grass around
                // it, and a path tile whose overlay was taken off looked green here and was a hole
                // in game.
                RegionToml.Tile own = tileAt(x, y, plane);
                if (own == null || (own.attrUnderlay == null && own.overlay == null)) {
                    continue;
                }
                long hueTotal = 0, satTotal = 0, lightTotal = 0;
                int n = 0;
                // Not centred, and ten tiles across rather than eleven. The
                // client blends with a sliding window that adds column x+BLEND
                // and drops column x-BLEND before reading, which leaves
                // x-BLEND+1 .. x+BLEND standing - half a tile off centre. It
                // reads like an off-by-one in the client and may well be one,
                // but it is what draws the ground, so it is what this has to do.
                for (int dx = -BLEND + 1; dx <= BLEND; dx++) {
                    for (int dy = -BLEND + 1; dy <= BLEND; dy++) {
                        // Always in range now: the arrays carry the margin. A
                        // tile with no underlay is still skipped, whichever
                        // region it came from.
                        int sx = x + dx + BLEND;
                        int sy = y + dy + BLEND;
                        if (!has[sx][sy]) {
                            continue;
                        }
                        hueTotal += hue[sx][sy];
                        satTotal += sat[sx][sy];
                        lightTotal += light[sx][sy];
                        n++;
                    }
                }
                if (n == 0) {
                    continue;
                }
                out[x][y] =
                        new Color(
                                JagexHsl.toRgb(
                                        (int) (hueTotal / n),
                                        (int) (satTotal / n),
                                        (int) (lightTotal / n)));
            }
        }
        blended[plane] = out;
        return out;
    }

    /**
     * Sub-cells per tile side. The client uses 4; this is finer because the surface view draws
     * tiles far larger than a map thumbnail does, and the staircase that 4 leaves is the "teeth"
     * along every riverbank.
     */
    private static final int SHAPE_SCALE = 8;

    /**
     * How a partly-overlaid tile is split: 0 takes the underlay, 1 the overlay.
     *
     * <p>A tile is not always one colour. On a diagonal boundary it is part grass and part path,
     * and filling the whole tile with the overlay pushes the boundary a tile outward - which is why
     * a fenced lava field bled past its own fence.
     *
     * <p>Generated by the client's own shape generators rather than transcribed, because that is
     * 600 lines of procedural masks and this is the third format on this map that punished
     * guessing. The generators rasterise a straight line, so the resolution is ours to choose: the
     * client uses 4, which is right for a map thumbnail where a tile is four pixels wide, and
     * visibly toothed on a 3D surface where a tile is tens of pixels across.
     */
    private static final byte[][] TILE_SHAPES =
            flatten(com.ucm.model.rl.TileShapeGen.masks(SHAPE_SCALE));

    /** The generator hands back [shape][rotation][]; this file indexes them flat. */
    private static byte[][] flatten(byte[][][] byShape) {
        byte[][] out = new byte[byShape.length * MapFormat.ROTATIONS][];
        for (int shape = 0; shape < byShape.length; shape++) {
            for (int rotation = 0; rotation < MapFormat.ROTATIONS; rotation++) {
                out[shape * MapFormat.ROTATIONS + rotation] = byShape[shape][rotation];
            }
        }
        return out;
    }

    /** How many sub-cells a shaped tile is resolved into, per side. */
    public static final int SUB = SHAPE_SCALE;

    /**
     * The 4x4 split for a partly-overlaid tile, or null when it is one colour.
     *
     * <p>Pulled out of {@link #paintTile} so the surface view resolves shapes through exactly this
     * code. A second copy of the shape and rotation arithmetic is how the two views would end up
     * disagreeing about which half of a riverbank is water.
     */
    /** The dividing line for a tile's shape, or null when it has none. */
    public static int[] shapeLine(RegionToml.Tile tile) {
        if (tile == null || tile.attrOverlay == null) {
            return null;
        }
        SplitShape s = SplitShape.of(tile.attrOverlay);
        return s == null ? null : TileShapes.line(s.shape(), s.rotation());
    }

    public static byte[] shapeMask(RegionToml.Tile tile) {
        if (tile == null || tile.attrOverlay == null) {
            return null;
        }
        SplitShape s = SplitShape.of(tile.attrOverlay);
        return s == null ? null : TILE_SHAPES[(s.shape() - 1) * MapFormat.ROTATIONS + s.rotation()];
    }

    /**
     * The shape and rotation a split tile is drawn with: its stored shape counted from 1, 0 being a
     * tile the overlay fills whole. Shapes 9 to 11 are drawn as other shapes turned, as the cache
     * library's fixups do.
     */
    private record SplitShape(int shape, int rotation) {
        /** Stored shape: the shape it is drawn as, and how many quarter turns it adds. */
        private static final Map<Integer, SplitShape> DRAWN_AS =
                Map.of(9, new SplitShape(1, 1), 10, new SplitShape(1, 3), 11, new SplitShape(8, 3));

        /** Null for a tile with one colour: no overlay, or one that fills it. */
        static SplitShape of(int opcode) {
            int shape = MapFormat.overlayShape(opcode);
            int rotation = MapFormat.overlayRotation(opcode);
            if (shape <= 0) {
                return null;
            }
            SplitShape fix = DRAWN_AS.get(shape);
            return fix == null
                    ? new SplitShape(shape, rotation)
                    : new SplitShape(fix.shape(), MapFormat.rotation(rotation + fix.rotation()));
        }
    }

    /**
     * Paints one tile, split between underlay and overlay where its shape says so. Shape 0 is plain
     * underlay and shape 1 fills with the overlay; the rest consult the mask.
     */
    private void paintTile(
            Graphics2D g, RegionToml.Tile tile, Color underlay, int px, int py, int cell) {
        paintTile(g, tile, underlay, px, py, cell, false);
    }

    /**
     * @param composited true when a plane is already painted underneath, which makes this tile
     *     cover only what it actually holds. The client copies a plane's pixels and skips the
     *     transparent ones, so a tile with no underlay of its own lets the plane below show through
     *     wherever its overlay does not reach. A bridge's deck is the obvious case; without it the
     *     half of the tile the deck misses is painted flat instead of water.
     */
    private void paintTile(
            Graphics2D g,
            RegionToml.Tile tile,
            Color underlay,
            int px,
            int py,
            int cell,
            boolean composited) {
        int def = tile != null && tile.overlay != null ? tile.overlay - 1 : -1;
        // The map's colour, not the overlay's flat one: where an overlay has
        // only a texture the client paints that texture's average here, and this
        // view has no texture to draw instead.
        Color overlay = def >= 0 ? floors.overlayMap(def) : null;
        // An overlay can cover a tile and still have nothing to paint it with.
        // That is not the same as having no overlay: the client covers the tile
        // and draws nothing, leaving a hole rather than the ground underneath.
        boolean colourless = def >= 0 && overlay == null && floors.overlayIsColourless(def);

        // Null, anywhere below, means "leave whatever is already here".
        Color under =
                composited && (tile == null || tile.attrUnderlay == null)
                        ? null
                        : (underlay != null ? underlay : NOTHING);
        Color over = colourless ? (composited ? null : NOTHING) : overlay;

        if ((overlay == null && !colourless) || tile.attrOverlay == null) {
            if (under == null) {
                return;
            }
            g.setColor(under);
            g.fillRect(px, py, cell, cell);
            return;
        }

        byte[] mask = shapeMask(tile);
        if (mask == null) {
            if (over == null) {
                return;
            }
            g.setColor(over);
            g.fillRect(px, py, cell, cell);
            return;
        }

        // Row-major with y as the slow axis, matching the generators that
        // produced these masks. Walking x first transposes every mask, which
        // mirrors each triangle across its own diagonal.
        int idx = 0;
        for (int sy = 0; sy < SHAPE_SCALE; sy++) {
            for (int sx = 0; sx < SHAPE_SCALE; sx++) {
                Color c = mask[idx++] == 0 ? under : over;
                if (c == null) {
                    continue;
                }
                g.setColor(c);
                // Rounded from both edges so sub-cells tile exactly, whatever
                // the cell size, instead of leaving seams.
                int x0 = px + sx * cell / SHAPE_SCALE;
                int x1 = px + (sx + 1) * cell / SHAPE_SCALE;
                int y0 = py + sy * cell / SHAPE_SCALE;
                int y1 = py + (sy + 1) * cell / SHAPE_SCALE;
                g.fillRect(x0, y0, x1 - x0, y1 - y0);
            }
        }
    }

    private void paintFootprints(Graphics2D g, int plane, int cell) {
        paintFootprints(g, plane, cell, false);
    }

    /** As above; {@code blockingOnly} keeps the flags view to real obstructions. */
    public void paintFootprints(Graphics2D g, int plane, int cell, boolean blockingOnly) {
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                if (tile == null) {
                    continue;
                }
                for (RegionToml.Loc loc : tile.objects) {
                    int type = loc.type();
                    LocKind kind = LocKind.of(type);
                    if (kind != LocKind.SCENERY && kind != LocKind.ROOF) {
                        continue; // walls and decorations draw elsewhere
                    }
                    ObjectDefs.Def def = defs.get(loc.id);
                    if (blockingOnly && !def.blocks(type)) {
                        continue;
                    }
                    int w = def.widthAt(loc.rotation());
                    int h = def.heightAt(loc.rotation());
                    int px = x * cell;
                    int py = (GRID - h - y) * cell;

                    g.setColor(kind == LocKind.SCENERY ? SCENERY : ROOF);
                    g.fillRect(px, py, w * cell, h * cell);
                    g.setColor(SCENERY_EDGE);
                    g.drawRect(px, py, w * cell - 1, h * cell - 1);
                }
            }
        }
    }

    /**
     * Walls sit on a tile <em>edge</em>, not on the tile. You can stand on both sides of one, so
     * drawing them as filled tiles would claim two walkable tiles are blocked. Which edge comes
     * from the rotation.
     *
     * <p>Type 9 is the exception: it is a diagonal running corner to corner, and it does block the
     * tile it sits on. Drawing it as an edge - which is what lumping it in with types 0-3 does -
     * puts angled fences on the wrong line entirely.
     */
    public void paintWalls(Graphics2D g, int plane, int cell) {
        paintWalls(g, plane, cell, WALL);
    }

    /** As above, in a given colour, so a dark grid can draw them visibly. */
    public void paintWalls(Graphics2D g, int plane, int cell, Color colour) {
        paintWalls(g, plane, cell, colour, false);
    }

    /**
     * With {@code blockingOnly}, draws only walls a player cannot walk through.
     *
     * <p>The two views want different answers. A map is about what the place looks like, so a
     * decorative archway belongs on it; the flags view is about where movement stops, and drawing a
     * wall there that nothing blocks is a lie in the one view whose whole purpose is collision.
     */
    public void paintWalls(Graphics2D g, int plane, int cell, Color colour, boolean blockingOnly) {
        Stroke oldStroke = g.getStroke();
        Object oldHint = g.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setStroke(
                new BasicStroke(
                        Math.max(WALL_LINE_MIN, cell / WALL_LINE_CELLS),
                        BasicStroke.CAP_BUTT,
                        BasicStroke.JOIN_MITER));
        g.setColor(colour);

        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                if (tile == null) {
                    continue;
                }
                for (RegionToml.Loc loc : tile.objects) {
                    int type = loc.type();
                    if (blockingOnly && !defs.get(loc.id).blocks(type)) {
                        continue;
                    }
                    int px = x * cell;
                    int py = (GRID - 1 - y) * cell;

                    if (type == MapFormat.DIAGONAL_WALL) {
                        // Rotation picks which way the diagonal leans.
                        if ((loc.rotation() & 1) == 0) {
                            g.drawLine(px, py + cell, px + cell, py);
                        } else {
                            g.drawLine(px, py, px + cell, py + cell);
                        }
                    } else if (type <= MapFormat.LAST_WALL) {
                        switch (loc.rotation()) {
                            case 0 -> g.drawLine(px, py, px, py + cell);
                            case 1 -> g.drawLine(px, py, px + cell, py);
                            case 2 -> g.drawLine(px + cell, py, px + cell, py + cell);
                            default -> g.drawLine(px, py + cell, px + cell, py + cell);
                        }
                    }
                }
            }
        }
        g.setStroke(oldStroke);
        if (oldHint != null) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldHint);
        }
    }

    /** Counts, for checking a render without looking at it. */
    public int[] census(int plane) {
        int ground = 0, walls = 0, scenery = 0, roofs = 0, decor = 0;
        for (int x = 0; x < GRID; x++) {
            for (int y = 0; y < GRID; y++) {
                RegionToml.Tile tile = region.peek(x, y, plane);
                if (tile == null) {
                    continue;
                }
                if (groundColour(tile) != null) {
                    ground++;
                }
                for (RegionToml.Loc loc : tile.objects) {
                    switch (LocKind.of(loc.type())) {
                        case WALL -> walls++;
                        case WALL_DECORATION, SCENERY -> scenery++;
                        case ROOF -> roofs++;
                        case GROUND_DECORATION -> decor++;
                    }
                }
            }
        }
        return new int[] {ground, walls, scenery, roofs, decor};
    }
}
