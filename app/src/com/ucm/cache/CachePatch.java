package com.ucm.cache;

import com.ucm.FileNames;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;

/**
 * Writing artwork back into a cache, into the patch layer where it belongs.
 *
 * <p>Everything else in this app reads the cache. This is the one place that puts something in, and
 * it writes only into the patch layer - never into {@code 0_jagex}, which is the copy you need to
 * still have when a change turns out wrong.
 *
 * <h2>What a sprite needs</h2>
 *
 * <p>A folder of numbered pngs and a {@code meta.toml} carrying the sprite's id, the hash of its
 * name, its declared size and a per-frame offset. The name hash is the load-bearing one: it is how
 * anything finds the sprite by name, so a replacement that loses it becomes a sprite nothing can
 * look up.
 *
 * <h2>What an archive needs</h2>
 *
 * <p>A container - one byte of compression kind, the compressed length, the uncompressed length,
 * the body - and a sidecar giving its id, name hash, revision and a CRC.
 *
 * <p>The CRC rule was worked out from the cache rather than assumed, because getting it wrong
 * produces a cache that packs cleanly and then fails to load. Across all 33,327 binary archives
 * here it is one of exactly two forms and never anything else: where the container ends in a
 * two-byte version trailer the CRC covers everything before it, and where it does not the CRC
 * covers the whole container. Which form an archive uses is a property of the archive, so a
 * replacement copies whichever the original used.
 */
public final class CachePatch {

    private CachePatch() {}

    /** What a write did, so a caller can say so rather than guess. */
    public static final class Result {
        public final Path written;

        /** The copy taken of whatever was there before, or null if nothing was. */
        public final Path backup;

        public final String layer;

        Result(Path written, Path backup, String layer) {
            this.written = written;
            this.backup = backup;
            this.layer = layer;
        }
    }

    /** Which layer a patch is written into. */
    public static String targetLayer(Path tomlRoot) {
        return com.ucm.toml.Layers.patchTarget(tomlRoot);
    }

    // --- sprites ----------------------------------------------------------

    /**
     * Replaces one frame of a sprite.
     *
     * <p>The declared size follows the picture rather than being kept: a replacement of a different
     * size is a legitimate thing to want - a bigger logo, a wider button - and a meta still
     * claiming the old size would describe a sprite that no longer exists.
     */
    public static Result replaceSprite(Path tomlRoot, int spriteId, int frame, BufferedImage image)
            throws IOException {
        if (image == null) {
            throw new IOException("no image to write");
        }
        String layer = targetLayer(tomlRoot);
        Path dir = tomlRoot.resolve(layer).resolve("sprite").resolve(String.valueOf(spriteId));
        Files.createDirectories(dir);

        Path png = dir.resolve(frame + ".png");
        Path backup = backup(png);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!javax.imageio.ImageIO.write(image, "png", bytes)) {
            throw new IOException("could not encode that image as a png");
        }
        Files.write(png, bytes.toByteArray());

        writeSpriteMeta(tomlRoot, dir, spriteId, frame, image);
        Sprites.forget();
        com.ucm.render.CacheFont.forget();
        return new Result(png, backup, layer);
    }

    /**
     * The sidecar beside a replaced sprite.
     *
     * <p>Rewritten rather than edited, but the name hash is carried across from whichever layer
     * already had one. A patch folder that exists only because this wrote a png into it has no meta
     * to inherit from, and inventing a name hash there would be worse than leaving it zero.
     */
    private static void writeSpriteMeta(
            Path tomlRoot, Path dir, int spriteId, int frame, BufferedImage image)
            throws IOException {
        Path meta = dir.resolve("meta.toml");
        long name = existingNameHash(tomlRoot, spriteId);
        int frames = Math.max(frame + 1, countFrames(dir));
        StringBuilder out = new StringBuilder();
        out.append("id = ").append(spriteId).append('\n');
        out.append("name = ").append(name).append('\n');
        out.append("size = [")
                .append(image.getWidth())
                .append(", ")
                .append(image.getHeight())
                .append("]\n");
        out.append("sprites = [");
        for (int i = 0; i < frames; i++) {
            out.append(i == 0 ? "" : ", ").append('[').append(i).append(", [0, 0]]");
        }
        out.append("]\n");
        backup(meta);
        Files.writeString(meta, out.toString(), StandardCharsets.UTF_8);
    }

    private static int countFrames(Path dir) throws IOException {
        int n = 0;
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String leaf = f.getFileName().toString();
                if (leaf.endsWith(FileNames.PNG)
                        && FileNames.without(leaf, FileNames.PNG)
                                .chars()
                                .allMatch(Character::isDigit)) {
                    n++;
                }
            }
        }
        return Math.max(1, n);
    }

    /** The name hash a sprite already has, from any layer, or 0. */
    private static long existingNameHash(Path tomlRoot, int spriteId) {
        for (Path dir : Sprites.dirs(tomlRoot)) {
            Path meta = dir.resolve(String.valueOf(spriteId)).resolve("meta.toml");
            if (!Files.isRegularFile(meta)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(meta)) {
                    String text = line.trim();
                    if (!text.startsWith("name")) {
                        continue;
                    }
                    int eq = text.indexOf('=');
                    if (eq > 0) {
                        return Long.parseLong(text.substring(eq + 1).trim());
                    }
                }
            } catch (IOException | NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    // --- archives ---------------------------------------------------------

    /**
     * Replaces a single-file binary archive, such as the login background.
     *
     * <p>Written gzipped whatever the original used. The container says how it was compressed, so a
     * reader follows rather than assumes - and gzip is the one of the three the JDK can produce. An
     * archive that arrived bzip2 goes back gzip and nothing minds.
     *
     * @param contents the file's bytes, uncompressed
     */
    public static Result replaceArchive(Path tomlRoot, int index, int archiveId, byte[] contents)
            throws IOException {
        String layer = targetLayer(tomlRoot);
        Path dir = tomlRoot.resolve(layer).resolve("binary").resolve(String.valueOf(index));
        Files.createDirectories(dir);
        Path bin = dir.resolve(archiveId + ".bin");
        Path meta = dir.resolve(archiveId + ".meta");

        Source source = sourceOf(tomlRoot, index, archiveId);
        byte[] container = container(contents, source.revision, source.trailer);

        Path backup = backup(bin);
        backup(meta);
        Files.write(bin, container);

        CRC32 crc = new CRC32();
        crc.update(container, 0, source.trailer ? container.length - 2 : container.length);
        StringBuilder out = new StringBuilder();
        out.append("crc = ").append(crc.getValue()).append("\n\n");
        out.append("[meta]\n");
        out.append("id = ").append(archiveId).append('\n');
        out.append("name_hash = ").append(source.nameHash).append('\n');
        out.append("revision = ").append(source.revision).append("\n\n");
        out.append("[[files]]\n");
        out.append("id = 0\n");
        Files.writeString(meta, out.toString(), StandardCharsets.UTF_8);
        return new Result(bin, backup, layer);
    }

    /** What an existing archive says about itself, so a replacement can match. */
    private static final class Source {
        long nameHash;
        int revision = 1;

        /** Whether the container ends in a two-byte version. */
        boolean trailer = true;
    }

    private static Source sourceOf(Path tomlRoot, int index, int archiveId) {
        Source out = new Source();
        for (Path dir : com.ucm.toml.Layers.dirs(tomlRoot, "binary")) {
            Path meta = dir.resolve(String.valueOf(index)).resolve(archiveId + ".meta");
            Path bin = meta.resolveSibling(archiveId + ".bin");
            if (!Files.isRegularFile(meta)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(meta)) {
                    String text = line.trim();
                    int eq = text.indexOf('=');
                    if (eq < 0) {
                        continue;
                    }
                    String value = text.substring(eq + 1).trim();
                    if (text.startsWith("name_hash")) {
                        out.nameHash = Long.parseLong(value);
                    } else if (text.startsWith("revision")) {
                        out.revision = Integer.parseInt(value);
                    }
                }
                // Which CRC form this archive uses, decided by looking rather
                // than by guessing from the index number.
                if (Files.isRegularFile(bin)) {
                    byte[] data = Files.readAllBytes(bin);
                    CRC32 whole = new CRC32();
                    whole.update(data);
                    out.trailer = whole.getValue() != declaredCrc(meta);
                }
                return out;
            } catch (IOException | NumberFormatException e) {
                return out;
            }
        }
        return out;
    }

    private static long declaredCrc(Path meta) throws IOException {
        for (String line : Files.readAllLines(meta)) {
            String text = line.trim();
            if (text.startsWith("crc")) {
                int eq = text.indexOf('=');
                if (eq > 0) {
                    return Long.parseLong(text.substring(eq + 1).trim());
                }
            }
        }
        return -1;
    }

    /** Wraps bytes in a gzip container, with the version trailer if wanted. */
    private static byte[] container(byte[] contents, int revision, boolean trailer)
            throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(body)) {
            gz.write(contents);
        }
        byte[] compressed = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Container.GZIP);
        out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(compressed.length).array());
        out.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(contents.length).array());
        out.write(compressed, 0, compressed.length);
        if (trailer) {
            out.writeBytes(ByteBuffer.allocate(Short.BYTES).putShort((short) revision).array());
        }
        return out.toByteArray();
    }

    // --- keeping what was there -------------------------------------------

    /**
     * Copies a file aside before it is overwritten.
     *
     * <p>Not a setting and not skippable. These files are edited by hand, an overwrite is silent,
     * and "put the old logo back" is otherwise a question with no answer.
     *
     * @return where the copy went, or null when there was nothing to copy
     */
    private static Path backup(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        String stamp =
                new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
        Path to = file.resolveSibling(file.getFileName() + ".backup-" + stamp);
        Files.copy(file, to, StandardCopyOption.REPLACE_EXISTING);
        return to;
    }
}
