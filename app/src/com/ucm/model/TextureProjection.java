package com.ucm.model;

import com.ucm.GameUnits;
import com.ucm.model.rl.ModelDefinition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rebuilds a model's texture projections from per-corner UV coordinates.
 *
 * <p>RuneScape does not store UVs. It stores, per textured face, three vertices {@code P, M, N};
 * the texture's origin sits at P, its u axis runs to M and its v axis to N, and every pixel's
 * coordinate falls out of where it lands in that frame. Compact, and completely unlike every other
 * format.
 *
 * <p>Wavefront OBJ stores UVs, which is the only part of this that survives Blender - vertex
 * numbering does not, and neither does face order. So the exporter writes the UVs out and this
 * reads them back, solving for the P, M, N that reproduce them.
 *
 * <h2>The arithmetic</h2>
 *
 * For a face with corners A, B, C at UVs (uA,vA), (uB,vB), (uC,vC), the mapping is affine:
 *
 * <pre>
 *   X = P + u(M-P) + v(N-P)
 * </pre>
 *
 * Subtracting the first correspondence from the other two leaves a 2x2 system in the axis vectors,
 * which solves directly. P is then read back off any corner, and M and N are P plus the axes.
 *
 * <p>The result is three points, not three of the model's vertices - so they are appended. A
 * projection shared by several faces solves to the same points and is stored once, which is what
 * keeps a panel's texture spanning the panel rather than repeating on each of its triangles.
 */
public final class TextureProjection {

    private static final double NEAR_ZERO = 1e-9;

    private TextureProjection() {}

    /**
     * A UV triangle flatter than this cannot say where the axes point, and inverting it would
     * amplify rounding into nonsense.
     */
    private static final double MIN_UV_AREA = 1e-6;

    /**
     * How far outside the model a reconstructed point may sit, as a multiple of the model's own
     * size.
     *
     * <p>These points join the vertex list, and the bounding radius is measured over all of it - so
     * one thrown a long way off would inflate the model's bounds and change when the client culls
     * it. A face whose UVs put its origin out there keeps its own corners instead.
     */
    private static final double MAX_REACH = 1.5;

    /** What the rebuild managed, for the caller to report. */
    public static final class Result {
        public final int faces;
        public final int projections;
        public final int fellBackToOwnCorners;
        public final int addedVertices;

        Result(int faces, int projections, int fellBackToOwnCorners, int addedVertices) {
            this.faces = faces;
            this.projections = projections;
            this.fellBackToOwnCorners = fellBackToOwnCorners;
            this.addedVertices = addedVertices;
        }
    }

    /**
     * @param u per face, the three corner u coordinates - null for a face that had none
     * @param v the matching v coordinates
     */
    public static Result rebuild(ModelDefinition m, float[][] u, float[][] v) {
        if (m.faceTextures == null || u == null || v == null) {
            return new Result(0, 0, 0, 0);
        }

        Extent box = extent(m);
        double reach = Math.max(1, box.span()) * MAX_REACH;
        double cx = box.cx(), cy = box.cy(), cz = box.cz();

        List<int[]> triangles = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        List<int[]> extraVertices = new ArrayList<>();
        Map<String, Integer> vertexAt = new HashMap<>();

        byte[] coords = new byte[m.faceCount];
        java.util.Arrays.fill(coords, (byte) -1);
        int textured = 0, ownCorners = 0;

        // Solve every face first, then group faces that came out with the same
        // frame and snap each group once.
        //
        // Snapping per face would be the obvious order and is wrong: the search
        // optimises for the face it is given, so two faces sharing a projection
        // pick different roundings and stop being the same projection. On one
        // real model that turned 4 shared projections into 64, which is the
        // format's whole ceiling, and the faces past it lost their texture.
        Map<String, List<Integer>> groups = new java.util.LinkedHashMap<>();
        Map<String, double[][]> frames = new HashMap<>();

        for (int f = 0; f < m.faceCount; f++) {
            if (m.faceTextures[f] == -1) {
                continue;
            }
            textured++;
            if (f >= u.length
                    || u[f] == null
                    || v[f] == null
                    || u[f].length < GameUnits.CORNERS
                    || v[f].length < GameUnits.CORNERS) {
                ownCorners++;
                continue;
            }

            double[][] pmn = solve(m, f, u[f], v[f]);
            if (pmn == null || !within(pmn, cx, cy, cz, reach)) {
                ownCorners++; // -1 leaves the face mapped from itself
                continue;
            }
            String key = frameKey(pmn);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
            frames.putIfAbsent(key, pmn);
        }

        for (Map.Entry<String, List<Integer>> group : groups.entrySet()) {
            List<Integer> faces = group.getValue();
            double[][] snapped = snapToIntegers(frames.get(group.getKey()), m, faces, u, v);

            int[] triangle = new int[GameUnits.CORNERS];
            for (int k = 0; k < triangle.length; k++) {
                triangle[k] = vertexFor(snapped[k], m, extraVertices, vertexAt);
            }
            String key = triangle[0] + "," + triangle[1] + "," + triangle[2];
            Integer at = seen.get(key);
            if (at == null) {
                if (triangles.size() >= ModelEncoder.MAX_TEXTURE_TRIANGLES) {
                    ownCorners += faces.size();
                    continue;
                }
                at = triangles.size();
                triangles.add(triangle);
                seen.put(key, at);
            }
            for (int f : faces) {
                coords[f] = (byte) (int) at;
            }
        }

        if (triangles.isEmpty()) {
            m.textureCoords = null;
            m.numTextureFaces = 0;
            return new Result(textured, 0, ownCorners, 0);
        }

        appendVertices(m, extraVertices);
        m.textureCoords = coords;
        m.numTextureFaces = triangles.size();
        m.texIndices1 = new short[triangles.size()];
        m.texIndices2 = new short[triangles.size()];
        m.texIndices3 = new short[triangles.size()];
        m.textureRenderTypes = new byte[triangles.size()];
        for (int i = 0; i < triangles.size(); i++) {
            m.texIndices1[i] = (short) triangles.get(i)[0];
            m.texIndices2[i] = (short) triangles.get(i)[1];
            m.texIndices3[i] = (short) triangles.get(i)[2];
        }
        return new Result(textured, triangles.size(), ownCorners, extraVertices.size());
    }

    /** {@code {P, M, N}} in model space, or null if the UVs are degenerate. */
    private static double[][] solve(ModelDefinition m, int face, float[] u, float[] v) {
        int a = m.faceIndices1[face], b = m.faceIndices2[face], c = m.faceIndices3[face];

        double du1 = u[1] - u[0], dv1 = v[1] - v[0];
        double du2 = u[2] - u[0], dv2 = v[2] - v[0];
        double det = du1 * dv2 - dv1 * du2;
        if (Math.abs(det) < MIN_UV_AREA) {
            return null;
        }

        double[] d1 = {
            m.vertexX[b] - m.vertexX[a], m.vertexY[b] - m.vertexY[a], m.vertexZ[b] - m.vertexZ[a]
        };
        double[] d2 = {
            m.vertexX[c] - m.vertexX[a], m.vertexY[c] - m.vertexY[a], m.vertexZ[c] - m.vertexZ[a]
        };

        double[] axisU = new double[GameUnits.AXES], axisV = new double[GameUnits.AXES];
        for (int k = 0; k < axisU.length; k++) {
            axisU[k] = (dv2 * d1[k] - dv1 * d2[k]) / det;
            axisV[k] = (du1 * d2[k] - du2 * d1[k]) / det;
        }

        double[] p = {
            m.vertexX[a] - u[0] * axisU[0] - v[0] * axisV[0],
            m.vertexY[a] - u[0] * axisU[1] - v[0] * axisV[1],
            m.vertexZ[a] - u[0] * axisU[2] - v[0] * axisV[2]
        };
        double[] mm = {p[0] + axisU[0], p[1] + axisU[1], p[2] + axisU[2]};
        double[] nn = {p[0] + axisV[0], p[1] + axisV[1], p[2] + axisV[2]};

        // Deliberately not canonicalised any further.
        //
        // Sliding all three points along the frame's normal changes no UV, so
        // the offset is unconstrained and two faces sharing a projection can
        // come out with frames a few units apart. It is tempting to pin it -
        // against the face's plane, or the origin - and neither works, because
        // the axes themselves carry the same indeterminacy: a face only
        // constrains the mapping on its own plane, and a shared projection's
        // plane is generally not that. Recovering the shared frame needs
        // several faces solved together, and which faces share one is precisely
        // what is unknown here.
        //
        // So each face keeps its own frame. The mapping is right - that is what
        // shows - at the cost of more projections than the model started with.
        // Identical frames still merge, which covers the coplanar case.
        return new double[][] {p, mm, nn};
    }

    private static boolean within(double[][] pmn, double cx, double cy, double cz, double reach) {
        for (double[] point : pmn) {
            if (!Double.isFinite(point[0])
                    || !Double.isFinite(point[1])
                    || !Double.isFinite(point[2])) {
                return false;
            }
            if (Math.abs(point[0] - cx) > reach
                    || Math.abs(point[1] - cy) > reach
                    || Math.abs(point[2] - cz) > reach) {
                return false;
            }
        }
        return true;
    }

    /**
     * Rounds the three points to whole coordinates, choosing <em>which</em> rounding rather than
     * taking the nearest.
     *
     * <p>The frame has to land on integers - vertices have no fractional part - and rounding it
     * moves the mapping. How far depends on how long the axes are: half a unit of error on an axis
     * twenty units long is a fortieth of the texture, on one four units long it is an eighth.
     * Models where a texture repeats several times across a small face have exactly those short
     * axes, and nearest-rounding visibly shifts them.
     *
     * <p>So each point tries all eight roundings of its three coordinates and keeps whichever
     * reproduces the face's own UVs most closely. Twice round, since moving the origin changes
     * which axis rounding is best.
     */
    /**
     * Names a solved frame closely enough that two faces sharing a projection land on the same
     * name, and two with different projections do not.
     *
     * <p>Whole units: the frames come out of integer vertex positions, so genuinely different ones
     * differ by at least a unit, while the same one solved from two different faces differs only by
     * the rounding in the UVs the file carried.
     */
    private static String frameKey(double[][] pmn) {
        StringBuilder key = new StringBuilder();
        for (double[] point : pmn) {
            for (double axis : point) {
                key.append(Math.round(axis)).append(',');
            }
        }
        return key.toString();
    }

    private static double[][] snapToIntegers(
            double[][] pmn, ModelDefinition m, List<Integer> faces, float[][] u, float[][] v) {
        double[][] best = new double[GameUnits.CORNERS][];
        for (int k = 0; k < best.length; k++) {
            best[k] =
                    new double[] {
                        Math.round(pmn[k][0]), Math.round(pmn[k][1]), Math.round(pmn[k][2])
                    };
        }
        double bestError = error(best, m, faces, u, v);

        for (int pass = 0; pass < 2 && bestError > 0; pass++) {
            for (int k = 0; k < best.length; k++) {
                double[] keep = best[k];
                // Each axis rounded down or up: every combination of the three.
                for (int mask = 0; mask < 1 << GameUnits.AXES; mask++) {
                    double[] candidate = new double[GameUnits.AXES];
                    for (int axis = 0; axis < candidate.length; axis++) {
                        double value = pmn[k][axis];
                        candidate[axis] =
                                (mask & (1 << axis)) == 0 ? Math.floor(value) : Math.ceil(value);
                    }
                    best[k] = candidate;
                    double e = error(best, m, faces, u, v);
                    if (e < bestError) {
                        bestError = e;
                        keep = candidate;
                    }
                }
                best[k] = keep;
            }
        }
        return best;
    }

    /**
     * How far this frame's UVs sit from the ones its faces are meant to have.
     *
     * <p>The worst across the whole group, so the rounding chosen suits every face using the
     * projection rather than whichever one happened to be first. A sample is enough - the faces of
     * one projection sit on one plane, and a rounding that suits eight of them suits the rest.
     */
    private static double error(
            double[][] pmn, ModelDefinition m, List<Integer> faces, float[][] u, float[][] v) {
        double worst = 0;
        int checked = 0;
        for (int face : faces) {
            if (checked++ >= ERROR_SAMPLE) {
                break;
            }
            int[] corners = {m.faceIndices1[face], m.faceIndices2[face], m.faceIndices3[face]};
            for (int i = 0; i < corners.length; i++) {
                double[] uv =
                        uvOf(
                                pmn[0],
                                pmn[1],
                                pmn[2],
                                m.vertexX[corners[i]],
                                m.vertexY[corners[i]],
                                m.vertexZ[corners[i]]);
                if (uv == null) {
                    return Double.MAX_VALUE;
                }
                worst = Math.max(worst, Math.abs(uv[0] - u[face][i]));
                worst = Math.max(worst, Math.abs(uv[1] - v[face][i]));
            }
        }
        return worst;
    }

    /** Faces per projection consulted when choosing a rounding. */
    private static final int ERROR_SAMPLE = 8;

    /**
     * A point's texture coordinates in the frame {@code (P; M-P, N-P)}.
     *
     * <p>The same oblique projection {@code ModelDefinition} computes: the axes need not be
     * perpendicular, so each one is resolved against the normal of the other and the face's own
     * normal rather than by a plain dot product.
     */
    private static double[] uvOf(
            double[] p, double[] mm, double[] nn, double x, double y, double z) {
        double[] a = {mm[0] - p[0], mm[1] - p[1], mm[2] - p[2]};
        double[] b = {nn[0] - p[0], nn[1] - p[1], nn[2] - p[2]};
        double[] d = {x - p[0], y - p[1], z - p[2]};

        double[] normal = cross(a, b);
        double[] alongU = cross(b, normal);
        double du = dot(alongU, a);
        double[] alongV = cross(a, normal);
        double dv = dot(alongV, b);
        if (Math.abs(du) < NEAR_ZERO || Math.abs(dv) < NEAR_ZERO) {
            return null;
        }
        return new double[] {dot(alongU, d) / du, dot(alongV, d) / dv};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[] {
            a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]
        };
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    /** An existing vertex at that position if there is one, else a new one. */
    private static int vertexFor(
            double[] point, ModelDefinition m, List<int[]> extra, Map<String, Integer> at) {
        int x = (int) Math.round(point[0]);
        int y = (int) Math.round(point[1]);
        int z = (int) Math.round(point[2]);
        String key = x + "," + y + "," + z;

        Integer known = at.get(key);
        if (known != null) {
            return known;
        }
        for (int i = 0; i < m.vertexCount; i++) {
            if (m.vertexX[i] == x && m.vertexY[i] == y && m.vertexZ[i] == z) {
                at.put(key, i);
                return i;
            }
        }
        int index = m.vertexCount + extra.size();
        extra.add(new int[] {x, y, z});
        at.put(key, index);
        return index;
    }

    private static void appendVertices(ModelDefinition m, List<int[]> extra) {
        if (extra.isEmpty()) {
            return;
        }
        int n = m.vertexCount + extra.size();
        m.vertexX = java.util.Arrays.copyOf(m.vertexX, n);
        m.vertexY = java.util.Arrays.copyOf(m.vertexY, n);
        m.vertexZ = java.util.Arrays.copyOf(m.vertexZ, n);
        for (int i = 0; i < extra.size(); i++) {
            m.vertexX[m.vertexCount + i] = extra.get(i)[0];
            m.vertexY[m.vertexCount + i] = extra.get(i)[1];
            m.vertexZ[m.vertexCount + i] = extra.get(i)[2];
        }
        m.vertexCount = n;
    }

    /** {@code {maxSpan, maxSpan, centreX, centreY, centreZ}} */
    /** A model's largest side and its centre. */
    private record Extent(double span, double cx, double cy, double cz) {}

    private static Extent extent(ModelDefinition m) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (int i = 0; i < m.vertexCount; i++) {
            minX = Math.min(minX, m.vertexX[i]);
            maxX = Math.max(maxX, m.vertexX[i]);
            minY = Math.min(minY, m.vertexY[i]);
            maxY = Math.max(maxY, m.vertexY[i]);
            minZ = Math.min(minZ, m.vertexZ[i]);
            maxZ = Math.max(maxZ, m.vertexZ[i]);
        }
        if (m.vertexCount == 0) {
            return new Extent(1, 0, 0, 0);
        }
        double span = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        return new Extent(span, (minX + maxX) / 2.0, (minY + maxY) / 2.0, (minZ + maxZ) / 2.0);
    }
}
