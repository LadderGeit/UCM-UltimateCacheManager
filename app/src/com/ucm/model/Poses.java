package com.ucm.model;

import com.ucm.GameUnits;
import com.ucm.cache.CacheBytes;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.Container;
import com.ucm.model.rl.InputStream;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.toml.Layers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A model put into the first frame of an animation - the way the client draws anything that has
 * one.
 *
 * <p>The client never draws an npc as its bare model: it is always somewhere in its idle animation,
 * and an object with an animation likewise. For most humanoids the difference is a shift of the
 * arms; for some it is the whole shape. The aberrant spectre's bare model is an upright column the
 * width of its robe; its idle bends it forward and narrows it, which is the creature people know. A
 * preview without this looks bloated next to the game.
 *
 * <p>What is read, and from where:
 *
 * <ul>
 *   <li>the sequence ({@code seq/<id>.toml}): its first {@code frame_ids} entry, a frame group and
 *       a file in it;
 *   <li>the frame (binary index 0, that group, that file): which transforms of its skeleton move,
 *       and by how much - {@code FrameLoader};
 *   <li>the skeleton, or framemap (binary index 1, the id the frame names): each transform's type
 *       and the vertex groups it moves - {@code FramemapLoader}.
 * </ul>
 *
 * The transforms themselves are the client's, already in {@link ModelDefinition#animate}. A
 * sequence driven by the newer skeletal system has no {@code frame_ids} and is left bare rather
 * than guessed at.
 */
public final class Poses {

    /** A frame starts with its skeleton's id (two bytes) and how many transforms it names (one). */
    private static final int FRAME_HEADER = 3;

    /** Transform types in a skeleton: the origin the others turn and scale about, and a scale. */
    private static final int ORIGIN = 0, SCALE = 3;

    /** A frame's flag bits: which of a transform's x, y and z it writes. */
    private static final int HAS_X = 1, HAS_Y = 2, HAS_Z = 4;

    /** An animation's frame_ids entry: frame group, frame file and length. */
    private static final int FRAME_FIELDS = 3;

    private Poses() {}

    private static final Pattern NUMBER = Pattern.compile("-?\\d+");

    /** A skeleton: each transform's type, and the vertex groups it moves. */
    static final class Framemap {
        final int[] types;
        final int[][] groups;

        Framemap(byte[] data) {
            InputStream in = new InputStream(data);
            int length = in.readUnsignedByte();
            types = new int[length];
            groups = new int[length][];
            for (int i = 0; i < length; i++) types[i] = in.readUnsignedByte();
            for (int i = 0; i < length; i++) groups[i] = new int[in.readUnsignedByte()];
            for (int i = 0; i < length; i++) {
                for (int j = 0; j < groups[i].length; j++) groups[i][j] = in.readUnsignedByte();
            }
        }
    }

    /** One transform a frame applies, and by how much on each axis. */
    record Step(int transform, int dx, int dy, int dz) {}

    /** One frame: the transforms it applies, in order. */
    static List<Step> steps(byte[] frame, Framemap map) throws IOException {
        InputStream flags = new InputStream(frame);
        InputStream values = new InputStream(frame);
        flags.readUnsignedShort(); // the skeleton's id
        int count = flags.readUnsignedByte();
        values.skip(FRAME_HEADER + count);
        if (count > map.types.length)
            throw new IOException("frame names more transforms than its skeleton has");
        List<Step> out = new ArrayList<>();
        int last = -1;
        for (int i = 0; i < count; i++) {
            int which = flags.readUnsignedByte();
            if (which <= 0) continue;
            // A transform other than an origin needs the origin before it; the
            // frame leaves it out when it is zero, and it is put back here.
            if (map.types[i] != ORIGIN) {
                for (int j = i - 1; j > last; j--) {
                    if (map.types[j] == ORIGIN) {
                        out.add(new Step(j, 0, 0, 0));
                        break;
                    }
                }
            }
            // A scale left alone is 128ths of itself.
            int unset = map.types[i] == SCALE ? GameUnits.LIFE_SIZE : 0;
            int x = (which & HAS_X) != 0 ? values.readShortSmart() : unset;
            int y = (which & HAS_Y) != 0 ? values.readShortSmart() : unset;
            int z = (which & HAS_Z) != 0 ? values.readShortSmart() : unset;
            out.add(new Step(i, x, y, z));
            last = i;
        }
        if (values.getOffset() != frame.length)
            throw new IOException("frame did not read to its end");
        return out;
    }

    /**
     * Puts a model in the first frame of a sequence. The model is changed in place, so it must be a
     * copy of its own - never one a cache hands out to others.
     *
     * @return whether it was posed; false leaves the model as it was
     */
    public static boolean pose(ModelDefinition model, Path tomlRoot, int sequence) {
        if (model == null || tomlRoot == null || sequence < 0 || !model.hasVertexGroups())
            return false;
        try {
            int[] first = firstFrame(tomlRoot, sequence);
            return first != null && poseFrame(model, tomlRoot, first[0], first[1]);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Puts a model in one frame, {@code frame_ids}' group and file, from its rest pose. The model
     * is changed in place, as for {@link #pose}.
     *
     * @return whether it was posed; false leaves the model as it was
     */
    public static boolean poseFrame(ModelDefinition model, Path tomlRoot, int group, int file) {
        if (model == null || tomlRoot == null || !model.hasVertexGroups()) return false;
        try {
            byte[] frame = archiveFile(tomlRoot, CacheIndex.FRAMES, group, file);
            if (frame == null || frame.length < FRAME_HEADER) return false;
            int mapId = CacheBytes.u16(frame, 0);
            byte[] mapData = archiveFile(tomlRoot, CacheIndex.FRAME_MAPS, mapId, -1);
            if (mapData == null) return false;
            Framemap map = new Framemap(mapData);
            List<Step> steps = steps(frame, map);
            model.computeAnimationTables();
            model.resetAnim();
            for (Step s : steps)
                model.animate(
                        map.types[s.transform()],
                        map.groups[s.transform()],
                        s.dx(),
                        s.dy(),
                        s.dz());
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Every frame of a sequence as {group, file, length in client ticks of 20 ms}, in order; empty
     * when it has none (a skeletal one, or none at all).
     */
    public static List<int[]> frames(Path tomlRoot, int sequence) {
        List<int[]> out = new ArrayList<>();
        if (tomlRoot == null || sequence < 0) return out;
        try {
            for (Path dir : Layers.dirs(tomlRoot, "seq")) {
                Path file = dir.resolve(sequence + ".toml");
                if (!Files.isRegularFile(file)) continue;
                String text = Files.readString(file, StandardCharsets.UTF_8);
                int at = text.indexOf("frame_ids");
                if (at < 0) return out;
                // The whole array, however it is laid out: from its bracket to the one that closes
                // it.
                int open = text.indexOf('[', at), end = -1;
                for (int i = open, depth = 0; open >= 0 && i < text.length(); i++) {
                    if (text.charAt(i) == '[') {
                        depth++;
                    } else if (text.charAt(i) == ']' && --depth == 0) {
                        end = i;
                        break;
                    }
                }
                Matcher n = NUMBER.matcher(text);
                n.region(at, end < 0 ? text.length() : end);
                List<Integer> values = new ArrayList<>();
                while (n.find()) values.add(Integer.parseInt(n.group()));
                for (int i = 0; i + FRAME_FIELDS - 1 < values.size(); i += FRAME_FIELDS)
                    out.add(new int[] {values.get(i), values.get(i + 1), values.get(i + 2)});
                return out;
            }
        } catch (IOException | RuntimeException e) {
            out.clear();
        }
        return out;
    }

    /** The first {@code frame_ids} entry of a sequence, as {group, file}, or null. */
    static int[] firstFrame(Path tomlRoot, int sequence) throws IOException {
        for (Path dir : Layers.dirs(tomlRoot, "seq")) {
            Path file = dir.resolve(sequence + ".toml");
            if (!Files.isRegularFile(file)) continue;
            String text = Files.readString(file, StandardCharsets.UTF_8);
            int at = text.indexOf("frame_ids");
            if (at < 0) return null;
            Matcher n = NUMBER.matcher(text);
            n.region(at, text.length());
            if (!n.find()) return null;
            int group = Integer.parseInt(n.group());
            if (!n.find()) return null;
            return new int[] {group, Integer.parseInt(n.group())};
        }
        return null;
    }

    /**
     * One file of an unpacked binary archive, from the first layer that has the archive: by its id
     * in the sidecar, or the only file when {@code fileId} is -1.
     */
    static byte[] archiveFile(Path tomlRoot, int index, int archive, int fileId)
            throws IOException {
        for (Path dir : Layers.dirs(tomlRoot, "binary")) {
            Path bin = dir.resolve(String.valueOf(index)).resolve(archive + ".bin");
            if (!Files.isRegularFile(bin)) continue;
            byte[][] files =
                    Container.files(
                            Container.payload(Files.readAllBytes(bin)), Container.fileCount(bin));
            if (fileId < 0) return files[0];
            List<Integer> ids = new ArrayList<>();
            boolean inFiles = false;
            for (String line :
                    Files.readAllLines(
                            bin.resolveSibling(archive + ".meta"), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (t.equals("[[files]]")) {
                    inFiles = true;
                } else if (inFiles && t.startsWith("id")) {
                    ids.add(Integer.parseInt(t.substring(t.indexOf('=') + 1).trim()));
                    inFiles = false;
                }
            }
            int at = ids.indexOf(fileId);
            return at >= 0 && at < files.length ? files[at] : null;
        }
        return null;
    }
}
