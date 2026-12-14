package com.ucm.cache;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The artwork behind an object's {@code map_icon}.
 *
 * <p>An object does not carry a picture. It carries an <em>area</em> id, and the area table says
 * which sprite that area draws on the minimap. The table is one archive - {@code binary/2/35.bin} -
 * holding a little file per area, and this walks the whole chain: container, bzip2, split into
 * files, read the one opcode that matters, then find the png the sprite tree already holds.
 *
 * <p>Nothing here throws at the caller. A cache with no area table, an unreadable archive or a
 * missing png all come back as "no icon", because the editor's job when it cannot find the picture
 * is to draw its own marker, not to stop.
 */
public final class AreaSprites {

    /** The index the area table lives in, and its archive inside that index. */
    private static final int CONFIG_INDEX = CacheIndex.CONFIG;

    private static final int AREA_ARCHIVE = CacheIndex.Config.AREAS;

    /** area id to sprite id; empty when the table could not be read. */
    private final Map<Integer, Integer> spriteOf;

    /** The sprite folders to look in, highest priority first. */
    private final Path[] spriteDirs;

    /** Decoded pngs, nulls included, so a miss is looked up once. */
    private final Map<Integer, BufferedImage> images = new HashMap<>();

    private AreaSprites(Map<Integer, Integer> spriteOf, Path[] spriteDirs) {
        this.spriteOf = spriteOf;
        this.spriteDirs = spriteDirs;
    }

    /** An empty table, for when there is no cache to read. */
    public static AreaSprites none() {
        return new AreaSprites(Map.of(), new Path[0]);
    }

    /**
     * Reads the area table under a toml root.
     *
     * <p>Patch layers win, the same way they do everywhere else: the first layer that has the
     * archive is the one used, rather than the two being merged. An area archive is a whole table,
     * not a per-entry override.
     */
    public static AreaSprites open(Path tomlRoot) {
        if (tomlRoot == null) {
            return none();
        }
        Path[] binaryDirs = com.ucm.toml.Layers.dirs(tomlRoot, "binary");
        Path[] spriteDirs = com.ucm.toml.Layers.dirs(tomlRoot, "sprite");
        for (Path dir : binaryDirs) {
            Path archive = dir.resolve(String.valueOf(CONFIG_INDEX)).resolve(AREA_ARCHIVE + ".bin");
            if (!Files.isRegularFile(archive)) {
                continue;
            }
            try {
                byte[] payload = Container.payload(Files.readAllBytes(archive));
                byte[][] files = Container.files(payload, Container.fileCount(archive));
                Map<Integer, Integer> out = new HashMap<>();
                for (int id = 0; id < files.length; id++) {
                    int sprite = spriteIn(files[id]);
                    if (sprite >= 0) {
                        out.put(id, sprite);
                    }
                }
                return new AreaSprites(out, spriteDirs);
            } catch (IOException | RuntimeException e) {
                // Try the next layer; a patch that has been mangled should not
                // hide the stock table underneath it.
            }
        }
        return new AreaSprites(Map.of(), spriteDirs);
    }

    /** Whether an area table was found at all. */
    public boolean loaded() {
        return !spriteOf.isEmpty();
    }

    /** The icon an area draws, or null when there is none to draw. */
    public BufferedImage icon(int areaId) {
        Integer sprite = spriteOf.get(areaId);
        if (sprite == null) {
            return null;
        }
        if (images.containsKey(sprite)) {
            return images.get(sprite);
        }
        BufferedImage img = readPng(sprite);
        images.put(sprite, img);
        return img;
    }

    /** Every area that draws an icon. */
    public Set<Integer> areas() {
        return spriteOf.keySet();
    }

    /** The png for a sprite, wherever the layers actually have one. */
    private BufferedImage readPng(int spriteId) {
        return Sprites.png(spriteDirs, spriteId, 0);
    }

    /**
     * The sprite an area definition names, or -1.
     *
     * <p>The whole definition has to be walked rather than peeked at: the opcodes are not written
     * in order - a real entry opens with 19, the category - so the only way to reach opcode 1 is to
     * know the width of every opcode that might come before it. An opcode this does not know ends
     * the walk, because from there the offsets mean nothing.
     */
    private static int spriteIn(byte[] def) {
        if (def == null || def.length == 0) {
            return -1;
        }
        ByteBuffer b = ByteBuffer.wrap(def);
        try {
            while (true) {
                int opcode = CacheBytes.u8(b);
                if (opcode == Opcode.END) {
                    return -1;
                }
                if (opcode == Opcode.SPRITE) {
                    return CacheBytes.nullableBigSmart(b);
                }
                if (Opcode.SMARTS.contains(opcode)) {
                    CacheBytes.nullableBigSmart(b);
                } else if (Opcode.STRINGS.contains(opcode)) {
                    CacheBytes.skipString(b);
                } else if (Opcode.FIXED.containsKey(opcode)) {
                    CacheBytes.skip(b, Opcode.FIXED.get(opcode));
                } else if (opcode == Opcode.SHAPE) {
                    int points = CacheBytes.u8(b);
                    CacheBytes.skip(b, points * Opcode.POINT_BYTES + Integer.BYTES);
                    CacheBytes.skip(b, CacheBytes.u8(b) * Integer.BYTES);
                    CacheBytes.skip(b, points);
                } else if (opcode != Opcode.NO_PAYLOAD) {
                    return -1;
                }
            }
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /**
     * Area definition opcodes, as RuneLite's {@code AreaLoader} reads them: only how wide each is,
     * which is all walking past them takes.
     */
    private static final class Opcode {
        static final int END = 0, SPRITE = 1, SHAPE = 15, NO_PAYLOAD = 16;

        /** A shape's point: an x and a y, two bytes each. */
        static final int POINT_BYTES = 2 * Short.BYTES;

        static final Set<Integer> SMARTS = Set.of(2, 18, 25);
        static final Set<Integer> STRINGS = Set.of(3, 10, 11, 12, 13, 14, 17);

        /** Opcode to the bytes it carries. */
        static final Map<Integer, Integer> FIXED =
                Map.ofEntries(
                        Map.entry(4, 3),
                        Map.entry(5, 3),
                        Map.entry(23, 3),
                        Map.entry(6, 1),
                        Map.entry(7, 1),
                        Map.entry(8, 1),
                        Map.entry(28, 1),
                        Map.entry(29, 1),
                        Map.entry(30, 1),
                        Map.entry(19, 2),
                        Map.entry(21, 4),
                        Map.entry(22, 4),
                        Map.entry(24, 4));

        private Opcode() {}
    }
}
