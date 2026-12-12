package com.ucm.model.rl;

import java.util.List;

/**
 * Joins several models into one, as the client does for anything wearing more than one piece.
 *
 * <p>An item is a single {@code inventory_model}, so the item preview never needed this. An npc is
 * a list - a body, a head, a weapon - and an object can be several too. Rendering only the first
 * gives a headless torso, which looks like a broken model rather than a missing feature.
 *
 * <p>Vertex indices are per-model, so every face index is shifted by the number of vertices already
 * placed. Everything else is concatenation. Arrays that are optional in the format - transparency,
 * priorities, textures - are only allocated when at least one part actually has them, because the
 * renderer treats null as "this model has none" and an array of zeroes does not mean the same
 * thing.
 */
public final class ModelMerge {

    private ModelMerge() {}

    /** Null when there is nothing to draw; the single model itself when there is one. */
    public static ModelDefinition of(List<ModelDefinition> parts) {
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        if (parts.size() == 1) {
            return parts.get(0);
        }

        int vertices = 0;
        int faces = 0;
        int textures = 0;
        boolean anyTransparency = false;
        boolean anyPriorities = false;
        boolean anyRenderTypes = false;
        boolean anyFaceTextures = false;
        boolean anyTextureCoords = false;
        for (ModelDefinition p : parts) {
            vertices += p.vertexCount;
            faces += p.faceCount;
            textures += p.numTextureFaces;
            anyTransparency |= p.faceTransparencies != null;
            anyPriorities |= p.faceRenderPriorities != null;
            anyRenderTypes |= p.faceRenderTypes != null;
            anyFaceTextures |= p.faceTextures != null;
            anyTextureCoords |= p.textureCoords != null;
        }

        ModelDefinition out = new ModelDefinition();
        out.id = parts.get(0).id;
        out.vertexCount = vertices;
        out.vertexX = new int[vertices];
        out.vertexY = new int[vertices];
        out.vertexZ = new int[vertices];

        out.faceCount = faces;
        out.faceIndices1 = new int[faces];
        out.faceIndices2 = new int[faces];
        out.faceIndices3 = new int[faces];
        out.faceColors = new short[faces];
        if (anyTransparency) {
            out.faceTransparencies = new byte[faces];
        }
        if (anyPriorities) {
            out.faceRenderPriorities = new byte[faces];
        }
        if (anyRenderTypes) {
            out.faceRenderTypes = new byte[faces];
        }
        if (anyFaceTextures) {
            out.faceTextures = new short[faces];
            // -1 is "untextured"; zero would point every untextured face at
            // texture 0 and tile it across the whole model.
            java.util.Arrays.fill(out.faceTextures, (short) -1);
        }
        if (anyTextureCoords) {
            out.textureCoords = new byte[faces];
            java.util.Arrays.fill(out.textureCoords, (byte) -1);
        }

        out.numTextureFaces = textures;
        if (textures > 0) {
            out.texIndices1 = new short[textures];
            out.texIndices2 = new short[textures];
            out.texIndices3 = new short[textures];
            out.textureRenderTypes = new byte[textures];
        }

        // The vertex groups an animation moves, carried across as the client's
        // merge carries them - so a body, a head and a weapon pose as one. A
        // part without any leaves its vertices in group 0, as the client does.
        int[][] groups = new int[parts.size()][];
        boolean anyGroups = false;
        for (int i = 0; i < parts.size(); i++) {
            groups[i] = parts.get(i).vertexGroupIds();
            anyGroups |= groups[i] != null;
        }
        if (anyGroups) {
            out.packedVertexGroups = new int[vertices];
        }
        int part = 0;

        int vAt = 0;
        int fAt = 0;
        int tAt = 0;
        for (ModelDefinition p : parts) {
            System.arraycopy(p.vertexX, 0, out.vertexX, vAt, p.vertexCount);
            System.arraycopy(p.vertexY, 0, out.vertexY, vAt, p.vertexCount);
            System.arraycopy(p.vertexZ, 0, out.vertexZ, vAt, p.vertexCount);
            if (out.packedVertexGroups != null && groups[part] != null) {
                System.arraycopy(groups[part], 0, out.packedVertexGroups, vAt, p.vertexCount);
            }
            part++;

            for (int i = 0; i < p.faceCount; i++) {
                out.faceIndices1[fAt + i] = p.faceIndices1[i] + vAt;
                out.faceIndices2[fAt + i] = p.faceIndices2[i] + vAt;
                out.faceIndices3[fAt + i] = p.faceIndices3[i] + vAt;
                out.faceColors[fAt + i] = p.faceColors[i];
                if (out.faceTransparencies != null && p.faceTransparencies != null) {
                    out.faceTransparencies[fAt + i] = p.faceTransparencies[i];
                }
                if (out.faceRenderPriorities != null && p.faceRenderPriorities != null) {
                    out.faceRenderPriorities[fAt + i] = p.faceRenderPriorities[i];
                }
                if (out.faceRenderTypes != null && p.faceRenderTypes != null) {
                    out.faceRenderTypes[fAt + i] = p.faceRenderTypes[i];
                }
                if (out.faceTextures != null && p.faceTextures != null) {
                    out.faceTextures[fAt + i] = p.faceTextures[i];
                }
                if (out.textureCoords != null && p.textureCoords != null) {
                    out.textureCoords[fAt + i] = p.textureCoords[i];
                }
            }

            for (int i = 0; i < p.numTextureFaces; i++) {
                // Texture faces index vertices too, so they shift by the same
                // amount as the drawing faces do.
                out.texIndices1[tAt + i] = (short) (p.texIndices1[i] + vAt);
                out.texIndices2[tAt + i] = (short) (p.texIndices2[i] + vAt);
                out.texIndices3[tAt + i] = (short) (p.texIndices3[i] + vAt);
                if (p.textureRenderTypes != null) {
                    out.textureRenderTypes[tAt + i] = p.textureRenderTypes[i];
                }
            }

            vAt += p.vertexCount;
            fAt += p.faceCount;
            tAt += p.numTextureFaces;
        }
        return out;
    }
}
