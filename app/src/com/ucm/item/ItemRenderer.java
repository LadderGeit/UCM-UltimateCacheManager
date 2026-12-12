package com.ucm.item;

import com.ucm.GameUnits;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.render.Rgb;

import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Software renderer for item models: rotate, project, rasterise with a z-buffer.
 *
 * <p>One low-poly model at icon size is well inside what Java2D handles, so this needs no GPU.
 * Faces are flat-shaded from their own normal, and colours come from the model's packed HSL after
 * {@code replace_color} has been applied.
 *
 * <p>The camera uses the item's own {@code xan2d} / {@code yan2d} / {@code zan2d} / {@code zoom2d}
 * / offsets, so the orientation matches what the client shows. It is an approximation of the
 * client's icon pipeline rather than a reimplementation of it: shape, orientation and colour are
 * faithful, but do not treat it as pixel-exact against an in-game screenshot.
 *
 * <p>Never mutates the {@link ModelDefinition} it is handed - models are cached and shared, so
 * every transform works on copies.
 */
public final class ItemRenderer {

    private ItemRenderer() {}

    /** Angles in the item TOMLs are 11-bit: 0..2047 over a full turn. */
    private static final double ANGLE_STEP = Math.PI * 2 / GameUnits.FULL_TURN;

    /**
     * Direction from a surface towards the lamp: above, slightly to the left, and towards the
     * viewer. The Y sign follows the flip applied to model vertices - before that, this pointed the
     * light at the floor.
     */
    private static final double[] LIGHT = normalise(new double[] {-0.32, 0.66, -0.68});

    /** How lit an unlit face still is. Nothing in an icon should be pure black. */
    private static final double AMBIENT = 0.40;

    /** Pixels per (radius / zoom2d) unit, measured from a real client inventory. */
    private static final double SLOT_CONSTANT = 188.0;

    /** The lens: focal length in frame heights. */
    private static final double FOCAL = 1.4;

    /** How much of the frame an auto-fitted model fills, and the least zoom. */
    private static final double FILL = 0.42, MIN_ZOOM = 0.02;

    /** An item's x and y offsets are in half pixels. */
    private static final double OFFSET_SCALE = 0.5;

    /**
     * Below this a length counts as zero; a model's radius is never taken as smaller than the
     * other.
     */
    private static final double NEAR_ZERO = 1e-9, MIN_RADIUS = 1e-6;

    /** The zoom an item without a {@code zoom2d} of its own is drawn at. */
    public static final int DEFAULT_ZOOM = 1000;

    public static final class View {
        public int xan2d, yan2d, zan2d;
        public int zoom2d = DEFAULT_ZOOM;
        public int xOffset2d, yOffset2d;

        /** Extra yaw applied by dragging in the preview, on top of yan2d. */
        public int dragYaw, dragPitch;

        /** Scales the projection so an item always fills the panel sensibly. */
        public boolean autoFit = true;

        /**
         * Inventory sizing. The client does not fit each icon to its slot - it projects at a
         * distance driven by zoom2d, so a coin is small and a bow is large. Setting this uses
         * radius/zoom2d for the scale instead of auto-fit, which reproduces that relative sizing.
         */
        public boolean slotSizing;

        /**
         * Pixels per (radius / zoom2d) unit. Derived from measured icons in a real client inventory
         * - see com.ucm.test.SlotCalibration, which recomputes it from any item whose on-screen
         * width you can measure.
         */
        public double slotConstant = SLOT_CONSTANT;

        /** Wheel zoom, 1.0 being the auto-fitted size. */
        public double userZoom = 1.0;

        /** Pan in pixels, so zooming can keep a point under the cursor. */
        public double panX, panY;

        public void resetView() {
            dragYaw = dragPitch = 0;
            userZoom = 1.0;
            panX = panY = 0;
        }
    }

    /**
     * A render plus the face that produced each pixel, so a click on the image can be traced back
     * to the triangle - and therefore the colour - under it.
     */
    public static final class Result {
        public final BufferedImage image;
        private final int[] faces;
        private final int width, height;

        Result(BufferedImage image, int[] faces, int width, int height) {
            this.image = image;
            this.faces = faces;
            this.width = width;
            this.height = height;
        }

        /** Face index at a pixel, or -1 for background. */
        public int faceAt(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) return -1;
            return faces[y * width + x];
        }
    }

    public static BufferedImage render(
            ModelDefinition model,
            View view,
            List<int[]> recolours,
            List<int[]> retextures,
            int width,
            int height,
            int background) {
        return renderPicked(model, view, recolours, retextures, width, height, background).image;
    }

    /**
     * Flat-shaded, and blind to textures.
     *
     * <p>A textured face carries no colour of its own - the client stores the HSL value 127 on
     * every one of them, which is pure white - so anything drawn here that uses textures comes out
     * white. That is why the browsers and the world editor both go through {@code Models3D}, which
     * maps the texture properly; this one is kept for the item icon, whose models are untextured,
     * and for picking.
     */
    public static Result renderPicked(
            ModelDefinition model,
            View view,
            List<int[]> recolours,
            List<int[]> retextures,
            int width,
            int height,
            int background) {
        // One frame, shared by every triangle drawn into it. See Raster for why
        // this is not three arrays allocated here any more.
        com.ucm.render.Raster frame = new com.ucm.render.Raster(width, height);
        frame.clear(background);
        int[] pixels = frame.pixels;
        int[] faceAt = frame.idAt;

        if (model == null || model.vertexCount == 0 || model.faceCount == 0) {
            return new Result(frame.image(), faceAt, width, height);
        }

        short[] colours = applyRecolours(model, recolours);

        // --- transform to camera space -------------------------------------
        double pitch = (view.xan2d + view.dragPitch) * ANGLE_STEP;
        double yaw = (view.yan2d + view.dragYaw) * ANGLE_STEP;
        double roll = view.zan2d * ANGLE_STEP;

        double[] vx = new double[model.vertexCount];
        double[] vy = new double[model.vertexCount];
        double[] vz = new double[model.vertexCount];

        double sinP = Math.sin(pitch), cosP = Math.cos(pitch);
        double sinY = Math.sin(yaw), cosY = Math.cos(yaw);
        double sinR = Math.sin(roll), cosR = Math.cos(roll);

        for (int i = 0; i < model.vertexCount; i++) {
            // RuneScape models are Y-down: positive Y points at the floor. The
            // projection below treats Y as up, so flip it here rather than in
            // the projection, which would leave normals and the gizmo disagreeing.
            double x = model.vertexX[i], y = -model.vertexY[i], z = model.vertexZ[i];

            double rx = x * cosR - y * sinR; // roll, about Z
            double ry = x * sinR + y * cosR;
            x = rx;
            y = ry;

            double zx = x * cosY + z * sinY; // yaw, about Y
            double zz = z * cosY - x * sinY;
            x = zx;
            z = zz;

            double py = y * cosP - z * sinP; // pitch, about X
            double pz = y * sinP + z * cosP;
            y = py;
            z = pz;

            vx[i] = x;
            vy[i] = y;
            vz[i] = z;
        }

        // --- projection -----------------------------------------------------
        double distance = Math.max(1, view.zoom2d);
        double focal = height * FOCAL;
        double scale = 1.0;

        if (view.autoFit) {
            // Fit to the bounding *sphere* of the untransformed model, not to
            // the rotated silhouette. A silhouette changes size as the model
            // turns, which made the item appear to zoom in and out while being
            // dragged; the radius is rotation-invariant, so the fit holds still.
            double radius = radius(model);
            // leave a margin so nothing clips at the edges
            scale = (Math.min(width, height) * FILL) / (radius * focal / distance);
        }
        if (view.slotSizing) {
            double radius = radius(model);
            double wantedPx = view.slotConstant * radius / Math.max(1, view.zoom2d);
            scale = wantedPx / (radius * focal / distance);
        }
        scale *= Math.max(MIN_ZOOM, view.userZoom);

        double cx = width / 2.0 + view.xOffset2d * OFFSET_SCALE + view.panX;
        double cy = height / 2.0 + view.yOffset2d * OFFSET_SCALE + view.panY;

        int[] sx = new int[model.vertexCount];
        int[] sy = new int[model.vertexCount];
        double[] sz = new double[model.vertexCount];
        for (int i = 0; i < model.vertexCount; i++) {
            double depth = vz[i] + distance;
            if (depth < 1) depth = 1;
            sx[i] = (int) Math.round(cx + vx[i] * focal * scale / depth);
            sy[i] = (int) Math.round(cy - vy[i] * focal * scale / depth);
            sz[i] = depth;
        }

        // --- rasterise ------------------------------------------------------
        for (int f = 0; f < model.faceCount; f++) {
            int a = model.faceIndices1[f], b = model.faceIndices2[f], c = model.faceIndices3[f];
            if (a >= model.vertexCount || b >= model.vertexCount || c >= model.vertexCount)
                continue;

            // Fully transparent faces are skipped; RS stores 255 as invisible.
            if (model.faceTransparencies != null
                    && Byte.toUnsignedInt(model.faceTransparencies[f]) == GameUnits.FULLY_CLEAR)
                continue;

            int rgb = shade(RsHsl.toRgb(colours[f] & RsHsl.MASK), faceNormal(vx, vy, vz, a, b, c));
            frame.triangle(
                    f,
                    sx[a],
                    sy[a],
                    sz[a],
                    sx[b],
                    sy[b],
                    sz[b],
                    sx[c],
                    sy[c],
                    sz[c],
                    Rgb.OPAQUE | rgb);
        }

        return new Result(frame.image(), faceAt, width, height);
    }

    /** Face colours after recolouring, for resolving what a click landed on. */
    public static short[] effectiveColours(ModelDefinition model, List<int[]> recolours) {
        return applyRecolours(model, recolours);
    }

    /** Copies the face colours and applies {@code replace_color} substitutions. */
    private static short[] applyRecolours(ModelDefinition model, List<int[]> recolours) {
        short[] colours =
                model.faceColors == null
                        ? new short[model.faceCount]
                        : java.util.Arrays.copyOf(model.faceColors, model.faceColors.length);
        if (recolours == null) return colours;
        for (int[] pair : recolours) {
            short from = (short) pair[0], to = (short) pair[1];
            for (int i = 0; i < colours.length; i++) {
                if (colours[i] == from) colours[i] = to;
            }
        }
        return colours;
    }

    private static double[] faceNormal(double[] vx, double[] vy, double[] vz, int a, int b, int c) {
        double ax = vx[b] - vx[a], ay = vy[b] - vy[a], az = vz[b] - vz[a];
        double bx = vx[c] - vx[a], by = vy[c] - vy[a], bz = vz[c] - vz[a];
        return normalise(new double[] {ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx});
    }

    private static int shade(int rgb, double[] normal) {
        // Face winding is not consistent across RS models, so a normal may
        // point either way. Orient it towards the camera first - the side we
        // can see is by definition the side facing us - then light it.
        //
        // Taking abs() of the dot product instead, as this did, is robust to
        // winding but lights both sides equally: nothing reads as top-lit and
        // the model looks flat.
        double[] n = normal[2] > 0 ? new double[] {-normal[0], -normal[1], -normal[2]} : normal;
        return com.ucm.render.Raster.shade(rgb, n, LIGHT, AMBIENT);
    }

    /** The model's bounding sphere, which does not change as the model turns. */
    private static double radius(ModelDefinition model) {
        double radius = MIN_RADIUS;
        for (int i = 0; i < model.vertexCount; i++) {
            double x = model.vertexX[i], y = model.vertexY[i], z = model.vertexZ[i];
            radius = Math.max(radius, Math.sqrt(x * x + y * y + z * z));
        }
        return radius;
    }

    private static double[] normalise(double[] v) {
        double len = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (len < NEAR_ZERO) return new double[] {0, 0, 1};
        return new double[] {v[0] / len, v[1] / len, v[2] / len};
    }
}
