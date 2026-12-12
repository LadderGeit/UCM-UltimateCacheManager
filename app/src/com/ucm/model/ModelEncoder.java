package com.ucm.model;

import com.ucm.cache.CacheBytes;
import com.ucm.model.rl.ModelDefinition;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes a {@link ModelDefinition} back out in the old (317-style) RS model format - the one {@code
 * ModelLoader.decodeOldFormat} reads.
 *
 * <p>The old format is chosen deliberately: it is what the models in this cache already use, and
 * the client reads it.
 *
 * <p>Textures, flat shading, per-face transparency and render priorities are written when the model
 * has them. None of them survives Wavefront OBJ, so they arrive here by way of {@link ModelMerge},
 * which copies them off the model being replaced.
 *
 * <p><b>Still not preserved:</b> vertex groups (animation skins). A model encoded here is static -
 * fine for scenery, not for a player or NPC.
 *
 * <h2>Layout</h2>
 *
 * Data is written in the order the decoder computes its offsets in, with an 18-byte footer at the
 * end recording the section sizes. Sections in brackets are present only when the footer says so,
 * and the decoder's offset arithmetic depends on them being in exactly this order:
 *
 * <pre>
 *   vertex flags         vertexCount bytes
 *   face compression     faceCount bytes
 *   [face priorities]    faceCount bytes
 *   [face texture flags] faceCount bytes
 *   [face transparency]  faceCount bytes
 *   face index data      variable
 *   face colours         faceCount * 2 bytes   (texture id on a textured face)
 *   [texture triangles]  textureCount * 6 bytes
 *   vertex X / Y / Z     variable, delta encoded
 *   footer               18 bytes
 * </pre>
 *
 * <h2>How a textured face is written</h2>
 *
 * The colour slot carries the texture id instead of a colour - the decoder moves it to {@code
 * faceTextures} and puts 127 in the colour. Which texture triangle projects it is packed into the
 * top six bits of the face's flag byte, so the format can address only {@value
 * #MAX_TEXTURE_TRIANGLES} of them.
 */
public final class ModelEncoder {

    private ModelEncoder() {}

    /** Largest face count the client will decode before truncating. */
    public static final int FACE_LIMIT = 6500;

    /**
     * Texture triangles the old format can address.
     *
     * <p>Six bits of a face's flag byte hold the index, so a model needing more projections than
     * this cannot say which is which. Past the limit the texture is dropped from those faces rather
     * than pointed somewhere wrong.
     */
    public static final int MAX_TEXTURE_TRIANGLES = 64;

    /** A vertex's flag bits: which of its x, y and z deltas are written. */
    private static final int HAS_X = 1, HAS_Y = 2, HAS_Z = 4;

    /** A face's flag bits: flat shaded, textured, and where its texture triangle's index starts. */
    private static final int FLAT = 1, TEXTURED = 2, TEXTURE_SHIFT = 2;

    /** Face compression type 1: all three indices written as deltas. */
    private static final int ALL_DELTAS = 1;

    /** The footer's priority byte when every face has its own priority. */
    private static final int PER_FACE_PRIORITIES = CacheBytes.U8_MAX;

    /**
     * A short smart: one byte for -64..63, biased up by 64; otherwise two, biased up by 16384, with
     * the high bit set to say so.
     */
    private static final int SMALL_BIAS = 64, LARGE_BIAS = 16384, LARGE_FLAG = 0x8000;

    public static byte[] encode(ModelDefinition m) {
        if (m.vertexCount > CacheBytes.U16_MAX || m.faceCount > CacheBytes.U16_MAX) {
            throw new IllegalArgumentException(
                    "model too large for the format: "
                            + m.vertexCount
                            + " vertices, "
                            + m.faceCount
                            + " faces");
        }

        Buf vertexFlags = new Buf();
        Buf vertexX = new Buf();
        Buf vertexY = new Buf();
        Buf vertexZ = new Buf();

        int prevX = 0, prevY = 0, prevZ = 0;
        for (int i = 0; i < m.vertexCount; i++) {
            int dx = m.vertexX[i] - prevX;
            int dy = m.vertexY[i] - prevY;
            int dz = m.vertexZ[i] - prevZ;

            // A zero delta is not written at all; the flag bit says so. That is
            // where most of the format's compression comes from.
            int flags = 0;
            if (dx != 0) {
                flags |= HAS_X;
                vertexX.shortSmart(dx);
            }
            if (dy != 0) {
                flags |= HAS_Y;
                vertexY.shortSmart(dy);
            }
            if (dz != 0) {
                flags |= HAS_Z;
                vertexZ.shortSmart(dz);
            }
            vertexFlags.u8(flags);

            prevX = m.vertexX[i];
            prevY = m.vertexY[i];
            prevZ = m.vertexZ[i];
        }

        // Which optional sections exist. Each one the footer declares also
        // shifts every offset after it, so this is decided once up front.
        boolean perFacePriorities =
                m.faceRenderPriorities != null && m.faceRenderPriorities.length >= m.faceCount;
        boolean transparency =
                m.faceTransparencies != null && m.faceTransparencies.length >= m.faceCount;
        TexturePlan textures = TexturePlan.of(m);
        // One flag byte per face: bit 0 flat shading, bit 1 textured. It was
        // written only for textured models, so an untextured one lost every
        // flat face and came back smooth all over - a crate with rounded
        // corners. Written now whenever either bit has something to say; a
        // model with neither is byte-for-byte what it was.
        boolean faceFlags = textures.any || anyFlat(m);

        Buf compression = new Buf();
        Buf faceData = new Buf();
        Buf faceColors = new Buf();
        Buf facePriorities = new Buf();
        Buf faceTextureFlags = new Buf();
        Buf faceAlphas = new Buf();

        // Type 1 states all three indices as deltas, so it is valid for any
        // triangle. Types 2-4 are smaller but only apply when a face shares
        // vertices with the previous one in a particular pattern; using type 1
        // throughout trades a little size for an encoder that cannot be wrong.
        int prev3 = 0;
        for (int i = 0; i < m.faceCount; i++) {
            int a = m.faceIndices1[i];
            int b = m.faceIndices2[i];
            int c = m.faceIndices3[i];

            compression.u8(ALL_DELTAS);
            faceData.shortSmart(a - prev3);
            faceData.shortSmart(b - a);
            faceData.shortSmart(c - b);
            prev3 = c;

            short colour = m.faceColors != null && i < m.faceColors.length ? m.faceColors[i] : 0;

            if (faceFlags) {
                int flags = 0;
                if (flat(m, i)) {
                    flags |= FLAT;
                }
                int coord = textures.coordOf[i];
                if (coord >= 0) {
                    flags |= TEXTURED | (coord << TEXTURE_SHIFT);
                    // The decoder reads the texture id out of the colour slot.
                    colour = m.faceTextures[i];
                }
                faceTextureFlags.u8(flags);
            }
            faceColors.u16(colour);

            if (perFacePriorities) {
                facePriorities.u8(m.faceRenderPriorities[i]);
            }
            if (transparency) {
                faceAlphas.u8(m.faceTransparencies[i]);
            }
        }

        Buf textureIndices = new Buf();
        for (int[] triangle : textures.triangles) {
            for (int corner : triangle) textureIndices.u16(corner);
        }

        Buf out = new Buf();
        out.raw(vertexFlags);
        out.raw(compression);
        if (perFacePriorities) out.raw(facePriorities);
        if (faceFlags) out.raw(faceTextureFlags);
        if (transparency) out.raw(faceAlphas);
        out.raw(faceData);
        out.raw(faceColors);
        out.raw(textureIndices);
        out.raw(vertexX);
        out.raw(vertexY);
        out.raw(vertexZ);

        // Footer, read from the end by the decoder. The remaining zeroes are
        // the vertex-group sections, which this encoder does not emit.
        out.u16(m.vertexCount);
        out.u16(m.faceCount);
        out.u8(textures.triangles.size());
        out.u8(faceFlags ? 1 : 0);
        out.u8(perFacePriorities ? PER_FACE_PRIORITIES : m.priority);
        out.u8(transparency ? 1 : 0);
        out.u8(0); // has packed transparency vertex groups
        out.u8(0); // has packed vertex groups
        out.u16(vertexX.size());
        out.u16(vertexY.size());
        out.u16(vertexZ.size());
        out.u16(faceData.size());

        return out.toArray();
    }

    /**
     * Whether a face is flat-shaded: bit 0 of its render type, the bit the renderers read, so a
     * render type from a newer format that also carries other bits keeps its flat shading.
     */
    private static boolean flat(ModelDefinition m, int face) {
        return m.faceRenderTypes != null
                && face < m.faceRenderTypes.length
                && (m.faceRenderTypes[face] & 1) != 0;
    }

    private static boolean anyFlat(ModelDefinition m) {
        for (int i = 0; i < m.faceCount; i++) {
            if (flat(m, i)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Which texture triangle each face projects through, and the list of them.
     *
     * <p>Two things make this more than a copy. The decoder normalises a face's projection to -1
     * when the triangle happens to be the face's own three corners - the newer formats can say "use
     * my own corners", and most textured faces do. The old format cannot: the index is not
     * optional. So any face left at -1 gets a triangle synthesised for it here, naming exactly
     * those corners, which decodes back to the same projection.
     *
     * <p>The other is the ceiling. Six bits of the face's flag byte hold the index, so only {@value
     * #MAX_TEXTURE_TRIANGLES} triangles are reachable. Identical triangles are shared, which
     * usually keeps a model well inside it; a face that still cannot be pointed anywhere is written
     * untextured rather than at a triangle belonging to something else.
     */
    private static final class TexturePlan {
        final List<int[]> triangles;
        final int[] coordOf;
        final boolean any;

        private TexturePlan(List<int[]> triangles, int[] coordOf, boolean any) {
            this.triangles = triangles;
            this.coordOf = coordOf;
            this.any = any;
        }

        static TexturePlan of(ModelDefinition m) {
            int[] coords = new int[m.faceCount];
            Arrays.fill(coords, -1);
            List<int[]> triangles = new ArrayList<>();
            if (m.faceTextures == null) {
                return new TexturePlan(triangles, coords, false);
            }

            Map<String, Integer> seen = new HashMap<>();
            boolean anyTextured = false;

            for (int f = 0; f < m.faceCount; f++) {
                if (f >= m.faceTextures.length || m.faceTextures[f] == -1) {
                    continue;
                }
                int[] triangle = triangleFor(m, f);
                if (triangle == null) {
                    continue;
                }
                String key = triangle[0] + "," + triangle[1] + "," + triangle[2];
                Integer at = seen.get(key);
                if (at == null) {
                    if (triangles.size() >= MAX_TEXTURE_TRIANGLES) {
                        continue; // out of indices; this face loses its texture
                    }
                    at = triangles.size();
                    triangles.add(triangle);
                    seen.put(key, at);
                }
                coords[f] = at;
                anyTextured = true;
            }
            return new TexturePlan(triangles, coords, anyTextured);
        }

        /** The three vertices a face's texture is projected from. */
        private static int[] triangleFor(ModelDefinition m, int face) {
            int coord =
                    m.textureCoords != null && face < m.textureCoords.length
                            ? m.textureCoords[face]
                            : -1;
            if (coord < 0) {
                // "Use my own corners" - written out explicitly.
                return new int[] {m.faceIndices1[face], m.faceIndices2[face], m.faceIndices3[face]};
            }
            if (m.texIndices1 == null
                    || coord >= m.texIndices1.length
                    || coord >= m.texIndices2.length
                    || coord >= m.texIndices3.length) {
                return null;
            }
            return new int[] {
                Short.toUnsignedInt(m.texIndices1[coord]),
                Short.toUnsignedInt(m.texIndices2[coord]),
                Short.toUnsignedInt(m.texIndices3[coord])
            };
        }
    }

    // --- byte buffer ---------------------------------------------------------

    private static final class Buf {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();

        /** [v]'s low byte; {@code write} drops the rest. */
        void u8(int v) {
            b.write(v);
        }

        void u16(int v) {
            b.writeBytes(CacheBytes.u16Bytes(v));
        }

        /**
         * The format's variable-width signed value: one byte when it fits in -64..63, otherwise two
         * with the high bit set. Mirrors {@code InputStream.readShortSmart}.
         */
        void shortSmart(int v) {
            if (v >= -SMALL_BIAS && v < SMALL_BIAS) {
                u8(v + SMALL_BIAS);
            } else if (v >= -LARGE_BIAS && v < LARGE_BIAS) {
                u16(v + LARGE_BIAS + LARGE_FLAG);
            } else {
                throw new IllegalArgumentException(
                        "value out of range for the model format: "
                                + v
                                + " (the mesh is too large or too far from the origin)");
            }
        }

        void raw(Buf other) {
            byte[] a = other.toArray();
            b.write(a, 0, a.length);
        }

        int size() {
            return b.size();
        }

        byte[] toArray() {
            return b.toByteArray();
        }
    }
}
