package com.ucm.drops;

import com.ucm.render.Rgb;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * The picture at the top of a drop table: the npc it belongs to, or the box it opens.
 *
 * <p>Shared by the Swing editor and the desktop shell's engine, so both draw the same portrait from
 * the same code rather than two copies drifting apart.
 */
public final class DropArt {

    /** An npc is drawn at this many times its final size, then scaled down. */
    private static final int SUPERSAMPLE = 3;

    /**
     * The npc's camera: three-quarters off its front (yaw 0), slightly above, and the frame this
     * many of the model's radii across, so the whole figure fits with a little room.
     */
    private static final double NPC_YAW = 315, NPC_PITCH = 15, NPC_FRAME = 2.1;

    /** An item is drawn this many times its inventory size before being trimmed and fitted. */
    private static final int ITEM_SCALE = 4;

    private DropArt() {}

    /**
     * The first of these npcs that has a model, three-quarters on, trimmed and scaled to fill a
     * {@code size} square.
     *
     * <p>A portrait, not a viewer: it never turns, never zooms, and is drawn at the angle npcs are
     * drawn at everywhere else in the app.
     *
     * @return null when none of them has a model
     */
    public static BufferedImage npc(
            List<Integer> ids,
            com.ucm.toml.Defs npcDefs,
            com.ucm.item.ItemCache itemCache,
            com.ucm.render.GroundTextures textures,
            int size) {
        if (npcDefs == null || itemCache == null || ids.isEmpty()) return null;
        for (int id : ids) {
            com.ucm.toml.Defs.Def def = npcDefs.get(id);
            if (def == null || def.models.isEmpty()) continue;

            List<com.ucm.model.rl.ModelDefinition> parts = new ArrayList<>();
            for (int mid : def.models) {
                com.ucm.model.rl.ModelDefinition m = itemCache.model(mid);
                if (m != null) parts.add(m);
            }
            com.ucm.model.rl.ModelDefinition merged = com.ucm.model.rl.ModelMerge.of(parts);
            if (merged == null || merged.faceCount == 0) continue;

            BufferedImage shot = drawNpc(merged, def, textures, size);
            if (shot != null) return shot;
        }
        return null;
    }

    /**
     * One npc, three-quarters on and slightly above, drawn large and trimmed to what it actually
     * covers.
     *
     * <p>Rendered at three times the size and scaled down rather than drawn small: a 34px figure
     * rasterised directly loses its head to a single pixel row.
     */
    private static BufferedImage drawNpc(
            com.ucm.model.rl.ModelDefinition model,
            com.ucm.toml.Defs.Def def,
            com.ucm.render.GroundTextures textures,
            int size) {
        int big = size * SUPERSAMPLE;
        com.ucm.render.Surface3D.Camera camera = new com.ucm.render.Surface3D.Camera();
        // Front is yaw 0, and this is three-quarters off it.
        //
        // Established by rendering the ancient wizard at 260px across the whole
        // circle and looking for his face: at 0 you get his face, beard and the
        // V of his robe; at 180 you get the back of the same robe, whose pale
        // panel is easy to mistake for a front at icon size. That mistake put
        // this at 150 - a back three-quarter view - twice.
        camera.yaw = NPC_YAW;
        camera.pitch = NPC_PITCH;

        double radius = 1;
        for (int i = 0; i < model.vertexCount; i++) {
            double x = model.vertexX[i], y = model.vertexY[i], z = model.vertexZ[i];
            radius = Math.max(radius, Math.sqrt(x * x + y * y + z * z));
        }
        com.ucm.render.Surface3D.Projector p =
                com.ucm.render.Surface3D.projector(camera, big, big, big / (NPC_FRAME * radius));

        com.ucm.render.Raster frame = new com.ucm.render.Raster(big, big);
        frame.clear(0);
        com.ucm.render.Models3D.draw(
                frame,
                model,
                p,
                0,
                0,
                0,
                def.scaleWidth,
                def.scaleHeight,
                def.scaleWidth,
                0,
                def.recolours,
                def.retextures,
                textures,
                0,
                0,
                null,
                false);

        BufferedImage drawn = frame.image();
        Rectangle ink = inkBounds(drawn);
        return ink == null ? null : fit(drawn, ink, size);
    }

    /**
     * The box, from the item's own inventory icon.
     *
     * <p>The icon rather than a turned model on purpose: an inventory icon is what a box looks like
     * to a player, drawn through the item's own recolours - so a box that is a recoloured copy of
     * another comes out the colour it will actually be. Drawn at four times icon size and scaled
     * down, for the same reason the npc is.
     *
     * @return null when there is no item to draw
     */
    public static BufferedImage box(
            Integer itemId,
            com.ucm.item.ItemCache itemCache,
            com.ucm.item.ItemIcon itemIcons,
            int size) {
        if (itemId == null || itemIcons == null || itemCache == null) return null;
        try {
            com.ucm.item.ItemCache.ItemEntry entry = itemCache.load(itemId);
            if (entry == null) return null;
            BufferedImage shot = itemIcons.large(itemId, entry, ITEM_SCALE);
            if (shot == null) return null;
            Rectangle ink = opaqueBounds(shot);
            return ink == null ? null : fit(shot, ink, size);
        } catch (Exception ex) {
            return null;
        }
    }

    /** Trimmed and scaled to the box, so a tall npc and a squat one both fill it. */
    private static BufferedImage fit(BufferedImage src, Rectangle ink, int size) {
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        double scale = Math.min(size / (double) ink.width, size / (double) ink.height);
        int w = Math.max(1, (int) Math.round(ink.width * scale));
        int h = Math.max(1, (int) Math.round(ink.height * scale));
        g.drawImage(
                src.getSubimage(ink.x, ink.y, ink.width, ink.height),
                (size - w) / 2,
                (size - h) / 2,
                w,
                h,
                null);
        g.dispose();
        return out;
    }

    /**
     * What an item icon covers, by alpha. Separate from {@link #inkBounds}, which calls black empty
     * because the npc render clears to black; an item icon is transparent where there is nothing,
     * and a box may be black.
     */
    private static Rectangle opaqueBounds(BufferedImage img) {
        int minX = img.getWidth(), maxX = -1, minY = img.getHeight(), maxY = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (Rgb.alpha(img.getRGB(x, y)) == 0) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        return maxX < 0 ? null : new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    /** The rectangle a render actually covers, or null when it covers nothing. */
    private static Rectangle inkBounds(BufferedImage img) {
        int minX = img.getWidth(), maxX = -1, minY = img.getHeight(), maxY = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if ((img.getRGB(x, y) & Rgb.MASK) == 0) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        return maxX < 0 ? null : new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }
}
