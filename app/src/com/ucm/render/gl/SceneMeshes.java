package com.ucm.render.gl;

import com.ucm.render.GroundTextures;
import com.ucm.render.Locs3D;
import com.ucm.render.MapRender;
import com.ucm.render.Npcs3D;
import com.ucm.render.Terrain;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * A region's triangles for a graphics card that is not this process's own.
 *
 * <p>The desktop shell draws the World Editor's 3D view in its page, with WebGL, from exactly what
 * {@link GpuRenderer} draws from: each pass captured once through {@link Capture} into a {@link
 * Mesh}. This hands the packed vertices out instead of uploading them, and keeps the textures they
 * refer to numbered the same way, so the page's shaders can be a line-for-line copy of the ones in
 * {@link GpuRenderer}.
 *
 * <p>One of these per open region: the texture layers it numbers are shared by every mesh it
 * captures, so a page that has been sent layers 0 to n can be sent only the ones after.
 */
public final class SceneMeshes {

    /** Bytes per vertex - see {@link Mesh#STRIDE} for the layout. */
    public static final int STRIDE = Mesh.STRIDE;

    /** One captured pass: its packed vertices, little-endian, and how many. */
    public record Captured(ByteBuffer data, int vertices) {}

    private final Textures textures = new Textures();

    public Captured ground(
            Terrain terrain,
            MapRender.Ground[][] ground,
            int plane,
            boolean[][] bridgeTiles,
            MapRender.Ground[][] bridgeGround,
            GroundTextures groundTextures) {
        return out(
                Capture.ground(
                        terrain,
                        ground,
                        plane,
                        bridgeTiles,
                        bridgeGround,
                        groundTextures,
                        textures));
    }

    public Captured objects(
            Terrain terrain,
            List<Locs3D.Placed> objects,
            int plane,
            Locs3D.Kind kind,
            GroundTextures groundTextures) {
        return out(Capture.objects(terrain, objects, plane, kind, groundTextures, textures));
    }

    public Captured npcs(
            Terrain terrain, List<Npcs3D.Placed> npcs, int plane, GroundTextures groundTextures) {
        return out(Capture.npcs(terrain, npcs, plane, groundTextures, textures));
    }

    private static Captured out(Mesh m) {
        return new Captured(m.data(), m.vertexCount());
    }

    /** How many texture layers the captures so far have numbered. */
    public int textureCount() {
        return textures.count();
    }

    /** The side of every layer, in texels, or -1 before the first. */
    public int textureSize() {
        return textures.size();
    }

    /** Layer {@code i}'s texels, as 0xRRGGBB. */
    public int[] texture(int i) {
        return textures.layer(i);
    }
}
