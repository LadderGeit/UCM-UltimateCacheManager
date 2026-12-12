package com.ucm.model;

import com.ucm.model.rl.ModelDefinition;

/**
 * Puts back the parts of a model that a trip through Wavefront OBJ cannot carry.
 *
 * <p>OBJ describes geometry and a material per face. RuneScape models carry four things beyond that
 * - which texture each face uses, how the texture is projected onto it, per-face transparency, and
 * render priority - and none of them has an OBJ equivalent. Exporting and re-importing therefore
 * returns a model that is the right shape and the right colours and has lost its textures, which is
 * exactly what happened to the elven crystal chest: 26 textured faces became 0.
 *
 * <p>Which texture a face uses now travels in the material name - see {@link ObjExport} - because
 * <b>Blender reorders faces</b>, grouping them by material. Measured on a real round trip, only 6
 * of 184 faces came back at the index they left from. Anything restored by position lands on the
 * wrong face.
 *
 * <p>So this class only puts back what the material name cannot hold: per-face transparency and
 * render priority. Both are copied by index, and only when the order can be shown to be intact -
 * every face still carrying the colour the source had there. When it is not, they are left alone
 * and the caller is told why, which is better than decorating the wrong faces.
 *
 * <p>Texture <em>projection</em> - the three vertices a texture is mapped from - is not carried at
 * all. It names vertices, and Blender renumbers those; with the faces reordered as well there is
 * nothing left to match on. The encoder gives each textured face its own corners instead, which
 * needs no correspondence and is what the format does when no projection is named.
 */
public final class ModelMerge {

    private ModelMerge() {}

    /** What was recovered, for the import dialog to report honestly. */
    public static final class Carried {
        /** Faces the OBJ itself brought back textured, via the material name. */
        public final int texturedFaces;

        public final int colours;
        public final boolean transparency;
        public final boolean priorities;

        /** True when the textures were deduced rather than read off the file. */
        public final boolean inferredTextures;

        /** Null when there was nothing to explain; otherwise what was left out. */
        public final String skipped;

        Carried(
                int texturedFaces,
                boolean inferredTextures,
                int colours,
                boolean transparency,
                boolean priorities,
                String skipped) {
            this.inferredTextures = inferredTextures;
            this.texturedFaces = texturedFaces;
            this.colours = colours;
            this.transparency = transparency;
            this.priorities = priorities;
            this.skipped = skipped;
        }

        public boolean anything() {
            return texturedFaces > 0 || colours > 0 || transparency || priorities;
        }
    }

    private static final Carried NOTHING = new Carried(0, false, 0, false, false, null);

    /**
     * Copies everything OBJ dropped from {@code source} onto {@code fresh}.
     *
     * @param fresh the model just parsed out of the OBJ; modified in place
     * @param source the model being replaced, or null if there was not one
     */
    public static Carried carryOver(ModelDefinition fresh, ModelDefinition source) {
        return carryOver(fresh, source, null);
    }

    /**
     * @param recovered per face, whether the OBJ supplied a usable colour. Faces where it did not
     *     take the original's colour back rather than staying the import's grey placeholder. Null
     *     leaves colours alone.
     */
    public static Carried carryOver(
            ModelDefinition fresh, ModelDefinition source, boolean[] recovered) {
        int textured = texturedFaces(fresh);
        if (source == null) {
            return new Carried(textured, false, 0, false, false, null);
        }

        boolean inferred = false;
        if (textured == 0) {
            textured = inferTexturesFromTheMarkerColour(fresh, source);
            inferred = textured > 0;
        }

        if (source.faceCount != fresh.faceCount) {
            return new Carried(
                    textured,
                    inferred,
                    0,
                    false,
                    false,
                    "the face count changed ("
                            + source.faceCount
                            + " to "
                            + fresh.faceCount
                            + "), so nothing could be matched to the model being replaced");
        }
        if (!orderIsIntact(fresh, source)) {
            // Blender groups faces by material on the way out. Copying by index
            // now would put one face's transparency on another's.
            return new Carried(
                    textured,
                    inferred,
                    0,
                    false,
                    false,
                    "the faces came back in a different order, so per-face "
                            + "transparency and priority were left out");
        }

        int colours = 0;
        if (recovered != null && source.faceColors != null && fresh.faceColors != null) {
            for (int i = 0; i < fresh.faceCount && i < recovered.length; i++) {
                if (!recovered[i] && i < source.faceColors.length) {
                    fresh.faceColors[i] = source.faceColors[i];
                    colours++;
                }
            }
        }

        boolean priorities = false;
        if (source.faceRenderPriorities != null) {
            fresh.faceRenderPriorities = source.faceRenderPriorities.clone();
            priorities = true;
        }
        fresh.priority = source.priority;

        boolean transparency = false;
        if (source.faceTransparencies != null) {
            fresh.faceTransparencies = source.faceTransparencies.clone();
            transparency = true;
        }
        if (source.faceRenderTypes != null) {
            fresh.faceRenderTypes = source.faceRenderTypes.clone();
        }
        return new Carried(textured, inferred, colours, transparency, priorities, null);
    }

    /**
     * Whether the faces are still where they were.
     *
     * <p>Checked against the colours, which is the one per-face value both models are known to
     * agree on when nothing has moved - the OBJ carries it in the material name. If every face
     * still holds the colour the source has at that index, nothing was reordered.
     */
    private static boolean orderIsIntact(ModelDefinition fresh, ModelDefinition source) {
        if (fresh.faceColors == null || source.faceColors == null) {
            return false;
        }
        for (int i = 0; i < fresh.faceCount; i++) {
            if (i >= fresh.faceColors.length
                    || i >= source.faceColors.length
                    || fresh.faceColors[i] != source.faceColors[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Recovers textures from an OBJ written before the exporter learned to name them - {@code c127}
     * rather than {@code c127t22}.
     *
     * <p>127 is not an ordinary colour: it is what the decoder puts on a face whose colour slot was
     * taken by a texture id, so a face wearing it was textured. That identifies <em>which</em>
     * faces but not with what, so this only runs when the model being replaced uses a single
     * texture throughout and marks exactly as many faces as the file does. Both together leave one
     * possible answer; either alone would be a guess, and a guess here paints the wrong faces.
     */
    private static int inferTexturesFromTheMarkerColour(
            ModelDefinition fresh, ModelDefinition source) {
        if (source.faceTextures == null || fresh.faceColors == null) {
            return 0;
        }
        short only = -1;
        int inSource = 0;
        for (short t : source.faceTextures) {
            if (t == -1) {
                continue;
            }
            if (only != -1 && t != only) {
                return 0; // more than one texture; cannot tell them apart
            }
            only = t;
            inSource++;
        }
        if (only == -1) {
            return 0;
        }

        int marked = 0;
        for (int i = 0; i < fresh.faceCount; i++) {
            if (fresh.faceColors[i] == TEXTURE_MARKER_COLOUR) marked++;
        }
        if (marked == 0 || marked != inSource) {
            return 0;
        }

        fresh.faceTextures = new short[fresh.faceCount];
        for (int i = 0; i < fresh.faceCount; i++) {
            fresh.faceTextures[i] = fresh.faceColors[i] == TEXTURE_MARKER_COLOUR ? only : -1;
        }
        return marked;
    }

    /** The colour a decoded model wears where a texture id used to be. */
    private static final short TEXTURE_MARKER_COLOUR = 127;

    private static int texturedFaces(ModelDefinition m) {
        if (m.faceTextures == null) {
            return 0;
        }
        int n = 0;
        for (short t : m.faceTextures) {
            if (t != -1) n++;
        }
        return n;
    }
}
