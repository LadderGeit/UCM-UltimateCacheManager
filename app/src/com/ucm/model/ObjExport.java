package com.ucm.model;

import com.ucm.GameUnits;
import com.ucm.item.RsHsl;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.render.Rgb;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Writes a decoded model out as Wavefront OBJ, so it can be opened in Blender.
 *
 * <p>Export only. Getting a model back into the cache means implementing the encoder - vertex delta
 * compression, the face index modes, the footer - and that is a separate job. This half is enough
 * to look at a model, count what is really in it, and decide whether it is worth saving.
 *
 * <p>Two conversions matter:
 *
 * <ul>
 *   <li><b>Y is inverted.</b> RuneScape's Y grows downward, OBJ's grows up, so every Y is negated.
 *       Without this the model loads upside down.
 *   <li><b>Indices are 1-based.</b> OBJ counts vertices from 1; the model counts from 0.
 * </ul>
 *
 * <p>Face colours are RS HSL shorts, not RGB, so they are converted through {@link RsHsl} and
 * emitted as an MTL material per distinct colour. A viewer without the MTL still shows correct
 * geometry.
 *
 * <h2>Why the texture id is in the material name</h2>
 *
 * <p>A textured face is written as {@code c127t22} - colour 127, texture 22. It looks like a hack
 * and is the only thing that works: Blender <b>reorders faces</b>, grouping them by material to
 * keep its {@code usemtl} runs short. So face 40 on the way out is not face 40 on the way back, and
 * anything the importer tries to restore by position lands on the wrong face. The material name
 * travels with the face wherever Blender puts it.
 */
public final class ObjExport {

    private ObjExport() {}

    /** An OBJ file and the MTL that goes with it. */
    public static final class Result {
        public final String obj;
        public final String mtl;
        public final int vertices;
        public final int faces;
        public final int materials;

        /**
         * Cache texture ids this model uses, in first-seen order.
         *
         * <p>The MTL points at {@link #imageName} for each of them. Writing the images is the
         * caller's job - it needs the cache, and this class only knows about one model.
         */
        public final java.util.List<Integer> textureIds;

        Result(
                String obj,
                String mtl,
                int vertices,
                int faces,
                int materials,
                java.util.List<Integer> textureIds) {
            this.obj = obj;
            this.mtl = mtl;
            this.vertices = vertices;
            this.faces = faces;
            this.materials = materials;
            this.textureIds = textureIds;
        }
    }

    /** What the MTL calls the image for a texture, so the caller writes it there. */
    public static String imageName(int textureId) {
        return "texture_" + textureId + ".png";
    }

    /**
     * @param model a decoded model
     * @param mtlName file name the OBJ should reference, e.g. {@code "46579.mtl"}
     */
    public static Result write(ModelDefinition model, String mtlName) {
        StringBuilder obj = new StringBuilder();
        obj.append("# exported by Ultimate Cache Manager\n");
        obj.append("# model ")
                .append(model.id)
                .append("  vertices ")
                .append(model.vertexCount)
                .append("  faces ")
                .append(model.faceCount)
                .append('\n');
        if (mtlName != null) {
            obj.append("mtllib ").append(mtlName).append('\n');
        }
        obj.append("o model_").append(model.id).append('\n');

        for (int i = 0; i < model.vertexCount; i++) {
            // Negate Y: RS grows downward, OBJ grows up.
            obj.append("v ")
                    .append(model.vertexX[i])
                    .append(' ')
                    .append(-model.vertexY[i])
                    .append(' ')
                    .append(model.vertexZ[i])
                    .append('\n');
        }

        // Texture coordinates, three per textured face. RS has no UVs of its
        // own - it names three vertices and derives them - but that naming does
        // not survive Blender, and UVs do. See TextureProjection, which turns
        // them back into the three vertices on the way in.
        int[] uvAt = new int[model.faceCount];
        java.util.Arrays.fill(uvAt, -1);
        int uvCount = 0;
        if (model.faceTextureUCoordinates != null && model.faceTextureVCoordinates != null) {
            for (int f = 0; f < model.faceCount; f++) {
                float[] u =
                        f < model.faceTextureUCoordinates.length
                                ? model.faceTextureUCoordinates[f]
                                : null;
                float[] v =
                        f < model.faceTextureVCoordinates.length
                                ? model.faceTextureVCoordinates[f]
                                : null;
                if (u == null
                        || v == null
                        || u.length < GameUnits.CORNERS
                        || v.length < GameUnits.CORNERS) {
                    continue;
                }
                uvAt[f] = uvCount;
                for (int k = 0; k < GameUnits.CORNERS; k++) {
                    obj.append(String.format(Locale.ROOT, "vt %.6f %.6f%n", u[k], v[k]));
                    uvCount++;
                }
            }
        }

        // One material per distinct colour-and-texture pairing, in first-seen
        // order, so the MTL stays small however many faces share one.
        Map<String, short[]> materials = new LinkedHashMap<>(); // name -> {hsl, texture}
        java.util.List<Integer> textureIds = new java.util.ArrayList<>();
        String current = null;
        for (int f = 0; f < model.faceCount; f++) {
            if (model.faceColors != null && f < model.faceColors.length) {
                short hsl = model.faceColors[f];
                short texture = textureOf(model, f);
                String name = materialName(model, f, hsl);
                materials.putIfAbsent(name, new short[] {hsl, texture});
                if (texture != -1 && !textureIds.contains((int) texture)) {
                    textureIds.add((int) texture);
                }
                if (!name.equals(current)) {
                    obj.append("usemtl ").append(name).append('\n');
                    current = name;
                }
            }
            // OBJ indices start at 1.
            int uv = uvAt[f];
            if (uv < 0) {
                obj.append("f ")
                        .append(model.faceIndices1[f] + 1)
                        .append(' ')
                        .append(model.faceIndices2[f] + 1)
                        .append(' ')
                        .append(model.faceIndices3[f] + 1)
                        .append('\n');
            } else {
                obj.append("f ")
                        .append(model.faceIndices1[f] + 1)
                        .append('/')
                        .append(uv + 1)
                        .append(' ')
                        .append(model.faceIndices2[f] + 1)
                        .append('/')
                        .append(uv + 2)
                        .append(' ')
                        .append(model.faceIndices3[f] + 1)
                        .append('/')
                        .append(uv + 3)
                        .append('\n');
            }
        }

        StringBuilder mtl = new StringBuilder("# exported by Ultimate Cache Manager\n");
        for (Map.Entry<String, short[]> e : materials.entrySet()) {
            short hsl = e.getValue()[0];
            short texture = e.getValue()[1];
            mtl.append("newmtl ").append(e.getKey()).append('\n');

            if (texture != -1) {
                // White, so the image shows as itself. A textured face's colour
                // slot holds the texture id rather than a colour - the decoder
                // leaves 127 behind - so tinting by it would mean nothing.
                mtl.append("Kd 1.000000 1.000000 1.000000\n");
                mtl.append("map_Kd ").append(imageName(texture)).append('\n');
            } else {
                int rgb = RsHsl.toRgb(Short.toUnsignedInt(hsl));
                mtl.append(
                        String.format(
                                Locale.ROOT,
                                "Kd %.6f %.6f %.6f%n",
                                Rgb.red(rgb) / (double) Rgb.CHANNEL_MAX,
                                Rgb.green(rgb) / (double) Rgb.CHANNEL_MAX,
                                Rgb.blue(rgb) / (double) Rgb.CHANNEL_MAX));
            }
        }

        return new Result(
                obj.toString(),
                mtl.toString(),
                model.vertexCount,
                model.faceCount,
                materials.size(),
                textureIds);
    }

    /** {@code c41} for a plain face, {@code c127t22} when it carries a texture. */
    private static String materialName(ModelDefinition model, int face, short hsl) {
        String name = "c" + Short.toUnsignedInt(hsl);
        short texture = textureOf(model, face);
        if (texture != -1) {
            name += "t" + Short.toUnsignedInt(texture);
        }
        return name;
    }

    private static short textureOf(ModelDefinition model, int face) {
        return model.faceTextures != null && face < model.faceTextures.length
                ? model.faceTextures[face]
                : -1;
    }
}
