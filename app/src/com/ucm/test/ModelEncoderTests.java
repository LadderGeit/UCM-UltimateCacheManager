package com.ucm.test;

import com.ucm.model.ModelEncoder;
import com.ucm.model.ModelMerge;
import com.ucm.model.ObjExport;
import com.ucm.model.ObjImport;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks that an encoded model decodes back to the same geometry. Run with:
 *
 * <p>java -cp out com.ucm.test.ModelEncoderTests [pathToTomlRoot]
 *
 * <p>A binary writer you have not seen survive a round trip is a guess. Byte equality with the
 * original file is the wrong bar - the format allows several encodings of the same mesh and this
 * encoder deliberately picks the simple one - so the property tested is that the client's own
 * decoder reads back exactly the vertices, faces and colours that went in.
 */
public final class ModelEncoderTests {

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        encodesATriangle();
        survivesNegativeAndLargeCoordinates();
        objRoundTripsThroughBlenderShapedText();
        importDropsBadFaces();
        importTriangulatesQuads();
        mergeRefusesWhenTheFacesDoNotLineUp();
        theMaterialNameCarriesTheTexture();
        oldObjFilesAreRepairedFromTheMarkerColour();
        flatShadingSurvivesWithoutTextures();
        if (args.length > 0) {
            everyRealModelRoundTrips(new File(args[0]));
            aTexturedModelKeepsItsTexturesThroughBlender(new File(args[0]));
            theTextureMappingSurvivesTheRoundTrip(new File(args[0]));
            aModelSurvivesEverythingBlenderDoesToIt(new File(args[0]));
        }

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    /**
     * Face order is the only correspondence between the model that went to Blender and the one that
     * came back. Once the counts differ there is none, and a merge that guessed would put textures
     * on the wrong faces.
     */
    private static void mergeRefusesWhenTheFacesDoNotLineUp() {
        ModelDefinition source = triangle();
        source.faceTextures = new short[] {42};
        source.textureCoords = new byte[] {-1};

        ModelDefinition fresh = triangle();
        fresh.faceCount = 0; // Blender deleted a face

        ModelMerge.Carried carried = ModelMerge.carryOver(fresh, source);
        check("merge refuses when the face count changed", carried.skipped != null);
        check("merge carries nothing when it refuses", !carried.anything());
        check("merge says why", carried.skipped != null && carried.skipped.contains("face count"));
    }

    /**
     * The texture id has to travel in the material name, because that is the only thing that stays
     * attached to a face when Blender moves it.
     */
    private static void theMaterialNameCarriesTheTexture() {
        ModelDefinition m = triangle();
        m.faceColors = new short[] {127};
        m.faceTextures = new short[] {22};
        m.textureCoords = new byte[] {-1};

        ObjExport.Result exported = ObjExport.write(m, null);
        check(
                "export names a textured face for its texture",
                exported.obj.contains("usemtl c127t22"));

        ObjImport.Result parsed = ObjImport.parse(m.id, exported.obj);
        check(
                "import reads the texture back off the name",
                parsed.model.faceTextures != null && parsed.model.faceTextures[0] == 22);
        check("import reads the colour back too", parsed.model.faceColors[0] == 127);

        // Blender renames a material it has seen before. The suffix is its
        // bookkeeping and must not be read as part of the number.
        ObjImport.Result renamed =
                ObjImport.parse(m.id, exported.obj.replace("usemtl c127t22", "usemtl c127t22.002"));
        check(
                "Blender's duplicate-name suffix is ignored",
                renamed.model.faceTextures != null
                        && renamed.model.faceTextures[0] == 22
                        && renamed.model.faceColors[0] == 127);
    }

    /**
     * An OBJ exported before textures were named still says which faces were textured - they wear
     * colour 127 - just not with what. When the model being replaced uses one texture throughout,
     * that is enough.
     */
    private static void oldObjFilesAreRepairedFromTheMarkerColour() {
        ModelDefinition source = twoTriangles();
        source.faceColors = new short[] {127, 41};
        source.faceTextures = new short[] {22, -1};

        ModelDefinition fresh = twoTriangles();
        fresh.faceColors = new short[] {127, 41}; // as an old export would read back

        ModelMerge.Carried carried = ModelMerge.carryOver(fresh, source, null);
        check(
                "an old OBJ gets its texture deduced",
                carried.texturedFaces == 1 && carried.inferredTextures);
        check(
                "the deduced texture is the right one",
                fresh.faceTextures != null
                        && fresh.faceTextures[0] == 22
                        && fresh.faceTextures[1] == -1);

        // Two different textures leave no way to tell which face wanted which.
        ModelDefinition ambiguous = twoTriangles();
        ambiguous.faceColors = new short[] {127, 127};
        ambiguous.faceTextures = new short[] {22, 23};
        ModelDefinition blank = twoTriangles();
        blank.faceColors = new short[] {127, 127};
        ModelMerge.Carried refused = ModelMerge.carryOver(blank, ambiguous, null);
        check(
                "it refuses to guess when the model uses more than one texture",
                refused.texturedFaces == 0 && blank.faceTextures == null);
    }

    /**
     * Flat shading is bit 0 of a face's flag byte, which the old format keeps in the same section
     * as textures. The encoder wrote that section only for textured models, so an untextured one
     * re-imported from Blender came back smooth all over - a crate with rounded edges.
     */
    private static void flatShadingSurvivesWithoutTextures() {
        ModelDefinition m = twoTriangles();
        m.faceRenderTypes = new byte[] {1, 0};
        ModelDefinition back = reload(m);
        check(
                "an untextured model keeps its flat face",
                back.faceRenderTypes != null
                        && back.faceRenderTypes[0] == 1
                        && back.faceRenderTypes[1] == 0);
        check(
                "and gains no textures for it",
                back.faceTextures == null && back.textureCoords == null);
        check("and keeps its colours", back.faceColors[0] == 41 && back.faceColors[1] == 41);

        // The footer's fourth field says whether the flag section is there.
        ModelDefinition plain = twoTriangles();
        byte[] bytes = ModelEncoder.encode(plain);
        check(
                "a model with no flat face and no texture still writes no flag section",
                bytes[bytes.length - 18 + 5] == 0 && reload(plain).faceRenderTypes == null);

        ModelDefinition both = twoTriangles();
        both.faceRenderTypes = new byte[] {0, 1};
        both.faceTextures = new short[] {22, -1};
        ModelDefinition back2 = reload(both);
        check(
                "a textured model keeps its texture and its flat face",
                back2.faceTextures != null
                        && back2.faceTextures[0] == 22
                        && back2.faceTextures[1] == -1
                        && back2.faceRenderTypes != null
                        && back2.faceRenderTypes[1] == 1
                        && back2.faceRenderTypes[0] == 0);

        // A newer format's render type can carry other bits beside the flat one.
        ModelDefinition newer = twoTriangles();
        newer.faceRenderTypes = new byte[] {3, 0};
        ModelDefinition back3 = reload(newer);
        check(
                "a render type with more bits than flat keeps its flat shading",
                back3.faceRenderTypes != null && back3.faceRenderTypes[0] == 1);
    }

    /** Two triangles sharing an edge, for the per-face tests. */
    private static ModelDefinition twoTriangles() {
        ModelDefinition m = triangle();
        m.vertexCount = 4;
        m.vertexX = new int[] {0, 40, 0, 40};
        m.vertexY = new int[] {0, 0, -30, -30};
        m.vertexZ = new int[] {0, 0, 25, 25};
        m.faceCount = 2;
        m.faceIndices1 = new int[] {0, 1};
        m.faceIndices2 = new int[] {1, 3};
        m.faceIndices3 = new int[] {2, 2};
        m.faceColors = new short[] {41, 41};
        return m;
    }

    /** Reverses the vertex list, rewriting the faces to match. */
    private static void reverseVertices(ModelDefinition m) {
        int n = m.vertexCount;
        int[] x = new int[n], y = new int[n], z = new int[n];
        for (int i = 0; i < n; i++) {
            x[i] = m.vertexX[n - 1 - i];
            y[i] = m.vertexY[n - 1 - i];
            z[i] = m.vertexZ[n - 1 - i];
        }
        m.vertexX = x;
        m.vertexY = y;
        m.vertexZ = z;
        for (int f = 0; f < m.faceCount; f++) {
            m.faceIndices1[f] = n - 1 - m.faceIndices1[f];
            m.faceIndices2[f] = n - 1 - m.faceIndices2[f];
            m.faceIndices3[f] = n - 1 - m.faceIndices3[f];
        }
    }

    /**
     * The whole point, on a real model and through the thing that actually breaks: Blender groups
     * faces by material on the way out, so the faces come back in a different order. Every one must
     * still carry the texture it left with.
     */
    private static void aTexturedModelKeepsItsTexturesThroughBlender(File tomlRoot)
            throws Exception {
        ModelLoader loader = new ModelLoader();
        File chosen = null;
        ModelDefinition original = null;
        for (String layer : new String[] {"0_jagex", "1_patches"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids == null) continue;
            for (File f : kids) {
                int id;
                try {
                    id = Integer.parseInt(f.getName().replace(".bin", ""));
                } catch (NumberFormatException e) {
                    continue;
                }
                ModelDefinition m;
                try {
                    m = loader.load(id, Files.readAllBytes(f.toPath()));
                } catch (Exception | StackOverflowError ex) {
                    continue;
                }
                if (texturedFaces(m) > 4
                        && projectionsNeeded(m) <= ModelEncoder.MAX_TEXTURE_TRIANGLES) {
                    chosen = f;
                    original = m;
                    break;
                }
            }
            if (chosen != null) break;
        }
        if (original == null) {
            System.out.println("  ..    no textured model found - skipped");
            return;
        }

        String blenderish = groupFacesByMaterial(ObjExport.write(original, null).obj);
        ObjImport.Result parsed = ObjImport.parse(original.id, blenderish);
        ModelMerge.carryOver(parsed.model, original, parsed.recovered);
        ModelDefinition back = loader.load(original.id, ModelEncoder.encode(parsed.model));

        check(
                chosen.getName() + ": the reordering really did move the faces",
                !sameFaceOrder(original, parsed.model));
        check(
                chosen.getName()
                        + ": "
                        + texturedFaces(original)
                        + " textured faces survive the reordering",
                texturedFaces(back) == texturedFaces(original));
        check(
                chosen.getName() + ": every face keeps the texture it left with",
                texturesMatchByGeometry(original, back));
    }

    /**
     * Rewrites an OBJ the way Blender writes one: all the faces of one material together, so the
     * file has one {@code usemtl} run per material.
     */
    private static String groupFacesByMaterial(String obj) {
        java.util.Map<String, java.util.List<String>> byMaterial = new java.util.LinkedHashMap<>();
        StringBuilder head = new StringBuilder();
        String current = "";
        for (String line : obj.split("\n")) {
            if (line.startsWith("usemtl ")) {
                current = line.substring(7).trim();
            } else if (line.startsWith("f ")) {
                byMaterial.computeIfAbsent(current, k -> new java.util.ArrayList<>()).add(line);
            } else {
                head.append(line).append('\n');
            }
        }
        StringBuilder out = new StringBuilder(head);
        for (java.util.Map.Entry<String, java.util.List<String>> e : byMaterial.entrySet()) {
            out.append("usemtl ").append(e.getKey()).append('\n');
            for (String f : e.getValue()) out.append(f).append('\n');
        }
        return out.toString();
    }

    private static boolean sameFaceOrder(ModelDefinition a, ModelDefinition b) {
        for (int i = 0; i < a.faceCount; i++) {
            if (a.faceIndices1[i] != b.faceIndices1[i]) return false;
        }
        return true;
    }

    /**
     * Faces are compared by the corners they join rather than by index, since the whole point is
     * that the indices moved.
     */
    private static boolean texturesMatchByGeometry(ModelDefinition a, ModelDefinition b) {
        java.util.Map<String, Short> want = new java.util.HashMap<>();
        for (int i = 0; i < a.faceCount; i++) {
            want.put(faceKey(a, i), a.faceTextures == null ? -1 : a.faceTextures[i]);
        }
        for (int i = 0; i < b.faceCount; i++) {
            Short expected = want.get(faceKey(b, i));
            short got = b.faceTextures == null ? -1 : b.faceTextures[i];
            if (expected == null || expected != got) {
                return false;
            }
        }
        return true;
    }

    private static String faceKey(ModelDefinition m, int f) {
        int[] v = {m.faceIndices1[f], m.faceIndices2[f], m.faceIndices3[f]};
        java.util.Arrays.sort(v);
        return v[0] + "," + v[1] + "," + v[2];
    }

    /**
     * The mapping itself, not just which texture: RS names three vertices to project from, Blender
     * cannot carry that, so it goes out as UV coordinates and is solved back on the way in. This
     * checks the answer by recomputing the UVs from the rebuilt projection and comparing them with
     * the original.
     *
     * <p>Without this the textures come back attached to the right faces but mapped from each
     * face's own corners, which makes a panel's texture repeat on each of its triangles.
     */
    private static void theTextureMappingSurvivesTheRoundTrip(File tomlRoot) throws Exception {
        ModelLoader loader = new ModelLoader();
        File[] files =
                new File(tomlRoot, "0_jagex/model")
                        .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
        if (files == null || files.length == 0) {
            System.out.println("  ..    no models - skipped the UV sweep");
            return;
        }

        int tried = 0, bad = 0, degraded = 0;
        double worst = 0;
        String worstFile = "";
        for (File f : files) {
            if (tried >= 250) break;
            int id;
            try {
                id = Integer.parseInt(f.getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition original;
            try {
                original = loader.load(id, Files.readAllBytes(f.toPath()));
            } catch (Exception | StackOverflowError ex) {
                continue;
            }
            if (texturedFaces(original) == 0) continue;
            // Past the ceiling some faces are meant to fall back; not this test's subject.
            if (projectionsNeeded(original) > ModelEncoder.MAX_TEXTURE_TRIANGLES) continue;
            tried++;

            ModelDefinition back;
            ObjImport.Result parsed;
            try {
                parsed = ObjImport.parse(id, ObjExport.write(original, null).obj);
                back = loader.load(id, ModelEncoder.encode(parsed.model));
            } catch (Exception | StackOverflowError ex) {
                bad++;
                continue;
            }

            // A model that leans on "map from my own corners" needs one explicit
            // projection per face here, and the old format addresses only 64.
            // Those faces are meant to fall back; the mapping of everything else
            // is what this is about.
            if (parsed.facesWithoutUvs > 0
                    || parsed.model.numTextureFaces >= ModelEncoder.MAX_TEXTURE_TRIANGLES) {
                degraded++;
                continue;
            }

            // A twentieth of one tile. The frame has to land on whole
            // coordinates - vertices have no fractional part - and on a face
            // where the texture repeats several times the axes are only a few
            // units long, so half a unit of rounding is a few percent of a
            // tile. Measured worst across the cache is 0.031; everything else
            // is under 0.02.
            double error = worstUvDifference(original, back);
            if (error > worst) {
                worst = error;
                worstFile = f.getName();
            }
            if (error > 0.05) {
                bad++;
                if (bad <= 3) {
                    System.out.printf("      %s: UVs off by %.4f%n", f.getName(), error);
                }
            }
        }
        check(
                String.format(
                        java.util.Locale.ROOT,
                        "the texture mapping of all %d sampled models survives (worst %.4f on %s)",
                        tried - degraded,
                        worst,
                        worstFile),
                tried - degraded > 20 && bad == 0);
        System.out.println(
                "      ("
                        + degraded
                        + " of "
                        + tried
                        + " needed more projections than the format can address, or had a face "
                        + "whose UVs do not define a plane)");
    }

    /**
     * The real journey, simulated in full: Blender merges duplicate vertices, regroups faces by
     * material, and renames every material it has seen before. All three at once, on real models,
     * and the texture mapping has to come out the other side.
     */
    private static void aModelSurvivesEverythingBlenderDoesToIt(File tomlRoot) throws Exception {
        ModelLoader loader = new ModelLoader();
        File[] files =
                new File(tomlRoot, "0_jagex/model")
                        .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
        if (files == null) return;

        int tried = 0, lostTextures = 0, badMapping = 0, overTheCeiling = 0;
        double worst = 0;
        String worstFile = "";
        for (File f : files) {
            if (tried >= 60) break;
            int id;
            try {
                id = Integer.parseInt(f.getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition original;
            try {
                original = loader.load(id, Files.readAllBytes(f.toPath()));
            } catch (Exception | StackOverflowError ex) {
                continue;
            }
            if (texturedFaces(original) == 0) continue;
            tried++;

            ModelDefinition back;
            ObjImport.Result parsed;
            try {
                String mangled = throughBlender(ObjExport.write(original, null).obj);
                parsed = ObjImport.parse(id, mangled);
                back = loader.load(id, ModelEncoder.encode(parsed.model));
            } catch (Exception | StackOverflowError ex) {
                lostTextures++;
                continue;
            }

            // Solving each face separately yields a frame per face where the
            // model had one shared between many - see TextureProjection - and
            // the format addresses only 64 of them. Cache-wide that costs 8% of
            // textured faces on 6% of models; those are the ones counted here
            // rather than failed.
            if (parsed.model.numTextureFaces >= ModelEncoder.MAX_TEXTURE_TRIANGLES
                    || parsed.facesWithoutUvs > 0) {
                overTheCeiling++;
                continue;
            }

            if (texturedFaces(back) != texturedFaces(original)) {
                lostTextures++;
                if (lostTextures <= 3) {
                    System.out.println(
                            "      "
                                    + f.getName()
                                    + ": "
                                    + texturedFaces(original)
                                    + " textured faces became "
                                    + texturedFaces(back));
                }
                continue;
            }
            double error = uvDifferenceByGeometry(original, back);
            if (error > worst) {
                worst = error;
                worstFile = f.getName();
            }
            if (error > 0.05) {
                badMapping++;
                if (badMapping <= 3) {
                    System.out.printf("      %s: mapping off by %.4f%n", f.getName(), error);
                }
            }
        }
        check(
                "all "
                        + (tried - overTheCeiling)
                        + " models keep every textured face through Blender"
                        + (lostTextures > 0 ? " (" + lostTextures + " did not)" : ""),
                tried - overTheCeiling > 10 && lostTextures == 0);
        System.out.println(
                "      ("
                        + overTheCeiling
                        + " of "
                        + tried
                        + " needed more projections than the format can address)");
        check(
                String.format(
                        java.util.Locale.ROOT,
                        "and keep the mapping too (worst %.4f on %s)",
                        worst,
                        worstFile),
                badMapping == 0);
    }

    /**
     * An OBJ as Blender would rewrite it: duplicate vertices welded, faces grouped by material,
     * materials suffixed as already-taken names are.
     */
    private static String throughBlender(String obj) {
        java.util.List<String> vertices = new java.util.ArrayList<>();
        java.util.List<String> uvs = new java.util.ArrayList<>();
        java.util.Map<String, Integer> weldedTo = new java.util.LinkedHashMap<>();
        java.util.List<Integer> remap = new java.util.ArrayList<>();
        java.util.LinkedHashMap<String, java.util.List<String>> byMaterial =
                new java.util.LinkedHashMap<>();
        String material = "";

        for (String line : obj.split("\n")) {
            if (line.startsWith("v ")) {
                String at = line.substring(2).trim();
                Integer already = weldedTo.get(at);
                if (already == null) {
                    already = weldedTo.size();
                    weldedTo.put(at, already);
                    vertices.add(line);
                }
                remap.add(already);
            } else if (line.startsWith("vt ")) {
                uvs.add(line);
            } else if (line.startsWith("usemtl ")) {
                material = line.substring(7).trim() + ".002";
            } else if (line.startsWith("f ")) {
                StringBuilder face = new StringBuilder("f");
                for (String token : line.substring(2).trim().split("\\s+")) {
                    String[] halves = token.split("/");
                    face.append(' ').append(remap.get(Integer.parseInt(halves[0]) - 1) + 1);
                    if (halves.length > 1) face.append('/').append(halves[1]);
                }
                byMaterial
                        .computeIfAbsent(material, k -> new java.util.ArrayList<>())
                        .add(face.toString());
            }
        }

        StringBuilder out = new StringBuilder();
        for (String v : vertices) out.append(v).append('\n');
        for (String t : uvs) out.append(t).append('\n');
        for (java.util.Map.Entry<String, java.util.List<String>> e : byMaterial.entrySet()) {
            out.append("usemtl ").append(e.getKey()).append('\n');
            for (String face : e.getValue()) out.append(face).append('\n');
        }
        return out.toString();
    }

    /**
     * UV difference between two models whose faces are in different orders, matched on the corners
     * each face joins rather than on its index.
     */
    private static double uvDifferenceByGeometry(ModelDefinition a, ModelDefinition b) {
        a.computeTextureUVCoordinates();
        b.computeTextureUVCoordinates();
        // A list per key, not one entry. Models routinely carry coincident
        // faces - the two sides of a thin panel - which share their corners and
        // not their mapping. Keeping only one would compare half of them
        // against their twin's UVs and call a correct round trip broken.
        java.util.Map<String, java.util.List<float[]>> want = new java.util.HashMap<>();
        for (int f = 0; f < a.faceCount; f++) {
            if (a.faceTextures == null || a.faceTextures[f] == -1) continue;
            if (a.faceTextureUCoordinates[f] == null) continue;
            float[] uv = new float[6];
            for (int k = 0; k < 3; k++) {
                uv[k * 2] = a.faceTextureUCoordinates[f][k];
                uv[k * 2 + 1] = a.faceTextureVCoordinates[f][k];
            }
            want.computeIfAbsent(cornerKey(a, f), k -> new java.util.ArrayList<>()).add(uv);
        }

        double worst = 0;
        for (int f = 0; f < b.faceCount; f++) {
            if (b.faceTextures == null || b.faceTextures[f] == -1) continue;
            java.util.List<float[]> candidates = want.get(cornerKey(b, f));
            if (candidates == null || b.faceTextureUCoordinates[f] == null) {
                return Double.MAX_VALUE;
            }
            // Whichever of the coincident faces this one came from, it must
            // match that one closely; the best fit is the honest comparison.
            double best = Double.MAX_VALUE;
            for (float[] uv : candidates) {
                double error = 0;
                for (int k = 0; k < 3; k++) {
                    error = Math.max(error, Math.abs(uv[k * 2] - b.faceTextureUCoordinates[f][k]));
                    error =
                            Math.max(
                                    error,
                                    Math.abs(uv[k * 2 + 1] - b.faceTextureVCoordinates[f][k]));
                }
                best = Math.min(best, error);
            }
            worst = Math.max(worst, best);
        }
        return worst;
    }

    /** A face named by where its corners are, since the indices will have moved. */
    private static String cornerKey(ModelDefinition m, int f) {
        String[] at = {
            corner(m, m.faceIndices1[f]), corner(m, m.faceIndices2[f]), corner(m, m.faceIndices3[f])
        };
        java.util.Arrays.sort(at);
        return at[0] + "|" + at[1] + "|" + at[2];
    }

    private static String corner(ModelDefinition m, int v) {
        return m.vertexX[v] + "," + m.vertexY[v] + "," + m.vertexZ[v];
    }

    /** The largest difference in any corner's UV, after a round trip. */
    private static double worstUvDifference(ModelDefinition a, ModelDefinition b) {
        a.computeTextureUVCoordinates();
        b.computeTextureUVCoordinates();
        double worst = 0;
        for (int f = 0; f < a.faceCount; f++) {
            if (a.faceTextures == null || a.faceTextures[f] == -1) continue;
            float[] ua = a.faceTextureUCoordinates[f], va = a.faceTextureVCoordinates[f];
            float[] ub = f < b.faceCount ? b.faceTextureUCoordinates[f] : null;
            float[] vb = f < b.faceCount ? b.faceTextureVCoordinates[f] : null;
            if (ua == null || ub == null || vb == null) {
                return Double.MAX_VALUE; // the face lost its mapping entirely
            }
            for (int k = 0; k < 3; k++) {
                worst = Math.max(worst, Math.abs(ua[k] - ub[k]));
                worst = Math.max(worst, Math.abs(va[k] - vb[k]));
            }
        }
        return worst;
    }

    private static int texturedFaces(ModelDefinition m) {
        if (m.faceTextures == null) return 0;
        int n = 0;
        for (short t : m.faceTextures) if (t != -1) n++;
        return n;
    }

    private static ModelDefinition triangle() {
        ModelDefinition m = new ModelDefinition();
        m.id = 7;
        m.vertexCount = 3;
        m.vertexX = new int[] {0, 40, 0};
        m.vertexY = new int[] {0, 0, -30};
        m.vertexZ = new int[] {0, 0, 25};
        m.faceCount = 1;
        m.faceIndices1 = new int[] {0};
        m.faceIndices2 = new int[] {1};
        m.faceIndices3 = new int[] {2};
        m.faceColors = new short[] {12345};
        return m;
    }

    private static void encodesATriangle() {
        ModelDefinition in = triangle();
        ModelDefinition out = reload(in);
        check("triangle: vertex count", out.vertexCount == 3);
        check("triangle: face count", out.faceCount == 1);
        check("triangle: geometry", sameGeometry(in, out));
        check("triangle: colour", out.faceColors[0] == 12345);
    }

    /**
     * Deltas are written with a variable-width signed encoding, so the boundary between its one-
     * and two-byte forms is where an encoder goes wrong.
     */
    private static void survivesNegativeAndLargeCoordinates() {
        ModelDefinition m = triangle();
        m.vertexX = new int[] {-1000, 63, 64}; // spans the 1/2-byte boundary
        m.vertexY = new int[] {0, -64, -65};
        m.vertexZ = new int[] {5000, -5000, 0};
        check("wide coordinates round-trip", sameGeometry(m, reload(m)));
    }

    /** The path a real edit takes: export, edit externally, import, encode. */
    private static void objRoundTripsThroughBlenderShapedText() {
        ModelDefinition in = triangle();
        ObjExport.Result obj = ObjExport.write(in, "7.mtl");
        ObjImport.Result back = ObjImport.parse(7, obj.obj);
        check("obj: vertex count survives", back.model.vertexCount == 3);
        check("obj: face count survives", back.model.faceCount == 1);
        check("obj: geometry survives", sameGeometry(in, back.model));
        check("obj: colour recovered from material name", back.model.faceColors[0] == 12345);
        check("obj: nothing reported uncoloured", back.uncolouredFaces == 0);
        check("obj: encodes after import", sameGeometry(in, reload(back.model)));
    }

    private static void importDropsBadFaces() {
        String obj = "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\nf 1 2 99\n";
        ObjImport.Result r = ObjImport.parse(1, obj);
        // A face pointing at a vertex that does not exist would crash the
        // client, so it is dropped and counted rather than written out.
        check("import: keeps the good face", r.model.faceCount == 1);
        check("import: reports the dropped one", r.droppedFaces == 1);
    }

    private static void importTriangulatesQuads() {
        String obj = "v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf 1 2 3 4\n";
        ObjImport.Result r = ObjImport.parse(1, obj);
        check("import: quad becomes two triangles", r.model.faceCount == 2);
    }

    /**
     * The check that matters: take every model in the cache, re-encode it, and require the decoder
     * to read back identical geometry.
     */
    private static void everyRealModelRoundTrips(File tomlRoot) throws Exception {
        List<File> files = new ArrayList<>();
        for (String layer : new String[] {"0_jagex", "1_patches"}) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids != null) {
                for (File f : kids) files.add(f);
            }
        }
        if (files.isEmpty()) {
            System.out.println(
                    "  ..    no models under " + tomlRoot + " - skipped the real-model sweep");
            return;
        }

        ModelLoader loader = new ModelLoader();
        int tried = 0, mismatched = 0, errored = 0;
        int lostColourUnderTexture = 0, overTheTriangleCeiling = 0, lostTextures = 0, lostFlat = 0;
        for (File f : files) {
            int id;
            try {
                id = Integer.parseInt(f.getName().replace(".bin", ""));
            } catch (NumberFormatException e) {
                continue;
            }
            ModelDefinition original;
            try {
                original = loader.load(id, Files.readAllBytes(f.toPath()));
            } catch (Exception | StackOverflowError ex) {
                continue; // decoder coverage is ModelTests' job
            }
            if (original.vertexCount == 0 || original.faceCount == 0) {
                continue;
            }
            tried++;
            try {
                ModelDefinition again = loader.load(id, ModelEncoder.encode(original));
                if (!sameGeometry(original, again)) {
                    mismatched++;
                    if (mismatched <= 3) System.out.println("      mismatch: " + f.getName());
                }
                // The old format keeps a texture id in the slot a colour would
                // occupy, so a face cannot have both. Models from the newer
                // formats can, and lose the colour here. Counted rather than
                // failed - but only when that is the ONLY thing that moved.
                if (!sameColours(original, again)) {
                    if (colourLossIsConfinedToTexturedFaces(original, again)) {
                        lostColourUnderTexture++;
                    } else {
                        mismatched++;
                        if (mismatched <= 3) {
                            System.out.println(
                                    "      colours moved on untextured faces: " + f.getName());
                        }
                    }
                }
                if (!sameFlatFaces(original, again)) {
                    lostFlat++;
                    if (lostFlat <= 3)
                        System.out.println("      flat shading lost: " + f.getName());
                }
                if (!sameTextures(original, again)) {
                    if (projectionsNeeded(original) > ModelEncoder.MAX_TEXTURE_TRIANGLES) {
                        overTheTriangleCeiling++;
                    } else {
                        lostTextures++;
                        if (lostTextures <= 3) {
                            System.out.println(
                                    "      textures lost with room to spare: " + f.getName());
                        }
                    }
                }
            } catch (Exception | StackOverflowError ex) {
                errored++;
                if (errored <= 3) System.out.println("      " + f.getName() + ": " + ex);
            }
        }
        check(
                "all "
                        + tried
                        + " real models re-encode to identical geometry"
                        + (mismatched > 0 ? " (" + mismatched + " differed)" : "")
                        + (errored > 0 ? " (" + errored + " errored)" : ""),
                mismatched == 0 && errored == 0);
        check(
                "no model loses textures while under the triangle ceiling"
                        + (lostTextures > 0 ? " (" + lostTextures + " did)" : ""),
                lostTextures == 0);
        check(
                "every model keeps its flat-shaded faces"
                        + (lostFlat > 0 ? " (" + lostFlat + " lost some)" : ""),
                lostFlat == 0);
        System.out.println(
                "      ("
                        + lostColourUnderTexture
                        + " kept the texture but not the colour beneath it; "
                        + overTheTriangleCeiling
                        + " needed more than "
                        + ModelEncoder.MAX_TEXTURE_TRIANGLES
                        + " projections)");
    }

    /**
     * Whether the same faces are flat-shaded - bit 0 of the render type, the one renderers read.
     */
    private static boolean sameFlatFaces(ModelDefinition a, ModelDefinition b) {
        for (int i = 0; i < a.faceCount; i++) {
            boolean fa = a.faceRenderTypes != null && (a.faceRenderTypes[i] & 1) != 0;
            boolean fb = b.faceRenderTypes != null && (b.faceRenderTypes[i] & 1) != 0;
            if (fa != fb) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether every colour that changed belongs to a face carrying a texture.
     *
     * <p>That difference is the format doing what it must; a colour moving on an untextured face
     * would be a real encoder bug, and the two must not be allowed to hide behind one another.
     */
    private static boolean colourLossIsConfinedToTexturedFaces(
            ModelDefinition a, ModelDefinition b) {
        for (int i = 0; i < a.faceCount; i++) {
            if (a.faceColors[i] == b.faceColors[i]) {
                continue;
            }
            boolean textured = b.faceTextures != null && b.faceTextures[i] != -1;
            if (!textured || b.faceColors[i] != 127) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameTextures(ModelDefinition a, ModelDefinition b) {
        for (int i = 0; i < a.faceCount; i++) {
            short x = a.faceTextures == null ? -1 : a.faceTextures[i];
            short y = b.faceTextures == null ? -1 : b.faceTextures[i];
            if (x != y) {
                return false;
            }
        }
        return true;
    }

    /** Distinct texture projections a model asks for, shared ones counted once. */
    private static int projectionsNeeded(ModelDefinition m) {
        if (m.faceTextures == null) {
            return 0;
        }
        java.util.Set<String> distinct = new java.util.HashSet<>();
        for (int i = 0; i < m.faceCount; i++) {
            if (m.faceTextures[i] == -1) {
                continue;
            }
            int coord = m.textureCoords == null ? -1 : m.textureCoords[i];
            distinct.add(
                    coord >= 0
                            ? "t" + coord
                            : m.faceIndices1[i]
                                    + ","
                                    + m.faceIndices2[i]
                                    + ","
                                    + m.faceIndices3[i]);
        }
        return distinct.size();
    }

    // --- comparison ----------------------------------------------------------

    private static ModelDefinition reload(ModelDefinition m) {
        try {
            return new ModelLoader().load(m.id, ModelEncoder.encode(m));
        } catch (RuntimeException e) {
            failures.add("encode threw: " + e);
            System.out.println("  FAIL  encode threw: " + e);
            return new ModelDefinition();
        }
    }

    private static boolean sameGeometry(ModelDefinition a, ModelDefinition b) {
        if (a.vertexCount != b.vertexCount || a.faceCount != b.faceCount) {
            return false;
        }
        for (int i = 0; i < a.vertexCount; i++) {
            if (a.vertexX[i] != b.vertexX[i]
                    || a.vertexY[i] != b.vertexY[i]
                    || a.vertexZ[i] != b.vertexZ[i]) {
                return false;
            }
        }
        for (int i = 0; i < a.faceCount; i++) {
            if (a.faceIndices1[i] != b.faceIndices1[i]
                    || a.faceIndices2[i] != b.faceIndices2[i]
                    || a.faceIndices3[i] != b.faceIndices3[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameColours(ModelDefinition a, ModelDefinition b) {
        if (a.faceColors == null || b.faceColors == null) {
            return a.faceColors == b.faceColors;
        }
        for (int i = 0; i < a.faceCount; i++) {
            if (a.faceColors[i] != b.faceColors[i]) {
                return false;
            }
        }
        return true;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL  " + name);
        }
    }
}
