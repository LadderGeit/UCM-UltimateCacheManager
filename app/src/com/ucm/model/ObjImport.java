package com.ucm.model;

import com.ucm.GameUnits;
import com.ucm.model.rl.ModelDefinition;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads a Wavefront OBJ back into a {@link ModelDefinition}.
 *
 * <p>The inverse of {@link ObjExport}, and it undoes the same two conversions: Y is negated again
 * (OBJ grows up, RS grows down) and indices go back to 0-based.
 *
 * <p>Face colour comes from the {@code usemtl} name. {@link ObjExport} writes materials called
 * {@code c<hsl>}, where the number is the original RS colour, so a file that has been through
 * Blender keeps its colours as long as the material names survive. Anything else - a mesh modelled
 * from scratch, or one whose materials were renamed - falls back to a default colour, because RS
 * stores HSL and an arbitrary MTL gives no way back to it.
 */
public final class ObjImport {

    private static final String USE_MATERIAL = "usemtl ";

    private ObjImport() {}

    /** Mid-grey, used when a face's material name is not one of ours. */
    public static final short DEFAULT_COLOUR = 8226;

    public static final class Result {
        public final ModelDefinition model;

        /** Faces whose colour could not be recovered from the material name. */
        public final int uncolouredFaces;

        /** Faces that were dropped for referencing a vertex that does not exist. */
        public final int droppedFaces;

        /**
         * Per face: did its colour come from a material name, or is it the fallback? Lets the
         * caller put the original colours back on the faces that lost theirs without overwriting
         * any that were deliberately changed.
         */
        public final boolean[] recovered;

        /**
         * How many textured faces had no usable UVs and were left mapped from their own corners.
         * Non-zero means the file predates the exporter writing texture coordinates, and the
         * original mapping is gone.
         */
        public final int facesWithoutUvs;

        Result(
                ModelDefinition model,
                int uncolouredFaces,
                int droppedFaces,
                boolean[] recovered,
                int facesWithoutUvs) {
            this.recovered = recovered;
            this.facesWithoutUvs = facesWithoutUvs;
            this.model = model;
            this.uncolouredFaces = uncolouredFaces;
            this.droppedFaces = droppedFaces;
        }
    }

    public static Result parse(int modelId, String obj) {
        List<int[]> vertices = new ArrayList<>();
        List<int[]> faces = new ArrayList<>();
        List<Short> colours = new ArrayList<>();

        short current = DEFAULT_COLOUR;
        int uncoloured = 0, dropped = 0;
        short currentTexture = -1;
        List<Short> textures = new ArrayList<>();
        List<float[]> uvs = new ArrayList<>(); // every vt in the file
        List<int[]> faceUv = new ArrayList<>(); // the three vt per face, or null

        for (String rawLine : obj.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }

            if (line.startsWith("v ")) {
                String[] p = split(line);
                if (p.length < 1 + GameUnits.AXES) continue;
                // Negate Y back: OBJ up is RS down.
                vertices.add(new int[] {round(p[1]), -round(p[2]), round(p[3])});
            } else if (line.startsWith("vt ")) {
                String[] p = split(line);
                if (p.length < 1 + GameUnits.UV) continue;
                uvs.add(new float[] {parseFloat(p[1]), parseFloat(p[2])});
            } else if (line.startsWith(USE_MATERIAL)) {
                String material = line.substring(USE_MATERIAL.length()).trim();
                current = colourOf(material);
                currentTexture = textureOf(material);
            } else if (line.startsWith("f ")) {
                String[] p = split(line);
                if (p.length < 1 + GameUnits.CORNERS) continue;
                // A quad or ngon becomes a fan of triangles. Blender can export
                // these even from an all-triangle mesh if anything was joined.
                int[] idx = new int[p.length - 1];
                int[] uvIdx = new int[p.length - 1];
                boolean ok = true;
                for (int i = 1; i < p.length; i++) {
                    int v = faceIndex(p[i], vertices.size());
                    if (v < 0) {
                        ok = false;
                        break;
                    }
                    idx[i - 1] = v;
                    uvIdx[i - 1] = uvIndex(p[i], uvs.size());
                }
                if (!ok) {
                    dropped++;
                    continue;
                }
                for (int i = 1; i + 1 < idx.length; i++) {
                    faces.add(new int[] {idx[0], idx[i], idx[i + 1]});
                    colours.add(current);
                    textures.add(currentTexture);
                    boolean haveUv = uvIdx[0] >= 0 && uvIdx[i] >= 0 && uvIdx[i + 1] >= 0;
                    faceUv.add(haveUv ? new int[] {uvIdx[0], uvIdx[i], uvIdx[i + 1]} : null);
                    if (current == DEFAULT_COLOUR) uncoloured++;
                }
            }
        }

        ModelDefinition m = new ModelDefinition();
        m.id = modelId;
        m.vertexCount = vertices.size();
        m.vertexX = new int[m.vertexCount];
        m.vertexY = new int[m.vertexCount];
        m.vertexZ = new int[m.vertexCount];
        for (int i = 0; i < m.vertexCount; i++) {
            int[] v = vertices.get(i);
            m.vertexX[i] = v[0];
            m.vertexY[i] = v[1];
            m.vertexZ[i] = v[2];
        }

        m.faceCount = faces.size();
        m.faceIndices1 = new int[m.faceCount];
        m.faceIndices2 = new int[m.faceCount];
        m.faceIndices3 = new int[m.faceCount];
        m.faceColors = new short[m.faceCount];
        for (int i = 0; i < m.faceCount; i++) {
            int[] f = faces.get(i);
            m.faceIndices1[i] = f[0];
            m.faceIndices2[i] = f[1];
            m.faceIndices3[i] = f[2];
            m.faceColors[i] = colours.get(i);
        }

        boolean anyTexture = false;
        for (short t : textures) {
            if (t != -1) {
                anyTexture = true;
                break;
            }
        }
        if (anyTexture) {
            m.faceTextures = new short[m.faceCount];
            for (int i = 0; i < m.faceCount; i++) {
                m.faceTextures[i] = textures.get(i);
            }
        }

        // Turn the UVs back into RS's three-vertex projections. Only meaningful
        // once the faces know which texture they carry, hence after the block
        // above.
        TextureProjection.Result rebuilt = null;
        if (anyTexture) {
            float[][] u = new float[m.faceCount][];
            float[][] v = new float[m.faceCount][];
            for (int i = 0; i < m.faceCount && i < faceUv.size(); i++) {
                int[] t = faceUv.get(i);
                if (t == null) continue;
                u[i] = new float[GameUnits.CORNERS];
                v[i] = new float[GameUnits.CORNERS];
                for (int k = 0; k < GameUnits.CORNERS; k++) {
                    float[] uv = uvs.get(t[k]);
                    u[i][k] = uv[0];
                    v[i][k] = uv[1];
                }
            }
            rebuilt = TextureProjection.rebuild(m, u, v);
        }

        boolean[] recovered = new boolean[m.faceCount];
        for (int i = 0; i < m.faceCount; i++) {
            recovered[i] = colours.get(i) != DEFAULT_COLOUR;
        }
        return new Result(
                m,
                uncoloured,
                dropped,
                recovered,
                rebuilt == null ? 0 : rebuilt.fellBackToOwnCorners);
    }

    /**
     * {@code c12} -> 12. Anything else keeps the default.
     *
     * <p>Blender appends {@code .001}, {@code .002} and so on when a material name is already
     * taken, which it will be for anyone who imports the same model twice into one file. The suffix
     * is its bookkeeping, not part of the name, so it is stripped before the number is read -
     * without this, a second import silently turns every face grey.
     */
    private static short colourOf(String material) {
        String name = stripDuplicateSuffix(material);
        if (name.length() > 1 && name.charAt(0) == 'c') {
            int end = name.indexOf('t', 1);
            if (end < 0) {
                end = name.length();
            }
            try {
                return (short) Integer.parseInt(name.substring(1, end));
            } catch (NumberFormatException ignored) {
                // not one of ours
            }
        }
        return DEFAULT_COLOUR;
    }

    /** {@code c127t22} -> 22. No {@code t} part means the face is untextured. */
    private static short textureOf(String material) {
        String name = stripDuplicateSuffix(material);
        int t = name.indexOf('t', 1);
        if (t < 0) {
            return -1;
        }
        try {
            return (short) Integer.parseInt(name.substring(t + 1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    /**
     * The texture-coordinate index out of {@code 12/3} or {@code 12/3/4}.
     *
     * @return a 0-based index, or -1 when the token has no UV part
     */
    private static int uvIndex(String token, int count) {
        int first = token.indexOf('/');
        if (first < 0) {
            return -1;
        }
        int second = token.indexOf('/', first + 1);
        String part = second < 0 ? token.substring(first + 1) : token.substring(first + 1, second);
        if (part.isEmpty()) {
            return -1;
        }
        try {
            int i = Integer.parseInt(part);
            if (i < 0) {
                i = count + i; // negative counts back from the end
            } else {
                i--; // OBJ counts from 1
            }
            return i >= 0 && i < count ? i : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static float parseFloat(String s) {
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String stripDuplicateSuffix(String material) {
        int dot = material.lastIndexOf('.');
        return dot > 0 && isDigits(material.substring(dot + 1))
                ? material.substring(0, dot)
                : material;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * One OBJ face vertex, which may be {@code 12}, {@code 12/3} or {@code 12/3/4} - only the
     * position index matters here. Negative indices count back from the end of the vertex list.
     *
     * @return a 0-based index, or -1 when it is out of range
     */
    private static int faceIndex(String token, int vertexCount) {
        String s = token;
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        int v;
        try {
            v = Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
        int zeroBased = v > 0 ? v - 1 : vertexCount + v;
        return zeroBased >= 0 && zeroBased < vertexCount ? zeroBased : -1;
    }

    private static int round(String s) {
        return (int) Math.round(Double.parseDouble(s));
    }

    private static String[] split(String line) {
        return line.split("\\s+");
    }
}
