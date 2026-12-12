package com.ucm.packed;

import com.ucm.GameUnits;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.Js5Cache;
import com.ucm.cache.MapFormat;
import com.ucm.toml.DatMaps;
import com.ucm.toml.Layers;
import com.ucm.toml.RegionToml;

import net.runelite.cache.EntityOpsDefinition;
import net.runelite.cache.definitions.ItemDefinition;
import net.runelite.cache.definitions.NpcDefinition;
import net.runelite.cache.definitions.ObjectDefinition;
import net.runelite.cache.definitions.OverlayDefinition;
import net.runelite.cache.definitions.SequenceDefinition;
import net.runelite.cache.definitions.SpriteDefinition;
import net.runelite.cache.definitions.TextureDefinition;
import net.runelite.cache.definitions.UnderlayDefinition;
import net.runelite.cache.definitions.loaders.ItemLoader;
import net.runelite.cache.definitions.loaders.NpcLoader;
import net.runelite.cache.definitions.loaders.ObjectLoader;
import net.runelite.cache.definitions.loaders.OverlayLoader;
import net.runelite.cache.definitions.loaders.SequenceLoader;
import net.runelite.cache.definitions.loaders.SpriteLoader;
import net.runelite.cache.definitions.loaders.TextureLoader;
import net.runelite.cache.definitions.loaders.UnderlayLoader;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import javax.imageio.ImageIO;

/**
 * A packed game cache (revision 241, {@code main_file_cache.dat2}) as UCM reads a cache: a TOML
 * tree.
 *
 * <p>UCM's editors all read the TOML tree a cache packer builds from. So this builds that tree from
 * a packed cache, once, in UCM's local app data ({@code
 * %LOCALAPPDATA%/UCM/packed/cache/toml/0_jagex}), and every reader works on it unchanged. The cache
 * is the folder chosen in Settings, or, for a server folder, the cache that server builds at
 * startup ({@code .data/cache/client}), which carries its custom content: what players load. Its
 * files are opened read-only and never written.
 *
 * <p>It is a view, not a source: nothing written into it reaches the game, and the engine refuses
 * saves into it ({@code PackedSource}). The map library sits beside it in {@code
 * packed/cache/map_library} and is never touched by a rebuild.
 *
 * <p>Not in {@code ~/.ucm}, which holds the map icon links and the name index: a large rebuildable
 * cache belongs in local app data.
 *
 * <p>Only what UCM reads is written, in the keys TOML cache dumps use, so a definition reads the
 * same either way: names, options, sizes, models, recolours, scales, transforms, floors, textures,
 * sprites, animation frames, regions, and the raw containers of indexes 0, 1, 2, 10 (the title
 * screen's title.jpg) and 13 ({@code binary/}). Decoding is RuneLite's cache library ({@code
 * lib/runelite-cache-1.13.2.jar}), a build that reads revision 241.
 *
 * <p>Rebuilding redoes only the groups whose checksum changed since the last build ({@code
 * view.properties}); a change to this converter's {@link #FORMAT} redoes all.
 */
public final class PackedView {

    /** Bumped whenever what is written changes, so an old view is rebuilt whole. */
    static final int FORMAT = 3;

    /** How often each pass reports progress: every this many groups or files. */
    private static final class Every {
        static final int BINARY = 500, CONFIG = 1000, MODELS = 2000, SPRITES = 500, REGIONS = 200;

        private Every() {}
    }

    /** An item's zoom when its definition gives none, as RuneLite's ItemDefinition starts it. */
    private static final int ITEM_ZOOM_DEFAULT = 2000;

    /** An animation frame id: its frame set in the high bits, the frame in this many low ones. */
    private static final int FRAME_BITS = 16;

    /** Problems printed at the end of a command-line run. */
    private static final int PROBLEMS_SHOWN = 20;

    /** A region's folder name, x_y. */
    private static String regionName(int regionId) {
        return MapFormat.regionX(regionId) + "_" + MapFormat.regionY(regionId);
    }

    private static final int CONFIG = CacheIndex.CONFIG,
            UNDERLAY = CacheIndex.Config.UNDERLAYS,
            OVERLAY = CacheIndex.Config.OVERLAYS,
            OBJECT = CacheIndex.Config.OBJECTS,
            NPC = CacheIndex.Config.NPCS,
            ITEM = CacheIndex.Config.ITEMS,
            SEQ = CacheIndex.Config.ANIMATIONS;
    private static final int INTERFACES = CacheIndex.INTERFACES,
            MAPS = CacheIndex.MAPS,
            MODELS = CacheIndex.MODELS,
            SPRITES = CacheIndex.SPRITES,
            TEXTURES = CacheIndex.TEXTURES;

    /** Indexes copied as raw containers: frames, frame maps, config, binary files, fonts. */
    private static final int[] BINARY = {
        CacheIndex.FRAMES, CacheIndex.FRAME_MAPS, CONFIG, CacheIndex.BINARY, CacheIndex.FONTS
    };

    /** Progress for whoever started a build: what is being done, and how far. */
    public interface Progress {
        void step(String what, int done, int total);
    }

    private PackedView() {}

    /**
     * The folder the view lives in: holds {@code toml/} (rebuilt) and {@code map_library/} (kept).
     * Windows' local app data, the place for large data that can be rebuilt; elsewhere, beside
     * {@code ~/.ucm} rather than in it.
     */
    public static Path home() {
        String local = System.getenv("LOCALAPPDATA");
        Path base =
                local != null && !local.isBlank()
                        ? Path.of(local, "UCM")
                        : Path.of(System.getProperty("user.home"), ".ucm-data");
        return base.resolve("packed").resolve("cache");
    }

    public static Path tomlRoot() {
        return home().resolve("toml");
    }

    private static Path stock() {
        return tomlRoot().resolve(Layers.STOCK);
    }

    private static Path manifestFile() {
        return home().resolve("view.properties");
    }

    /**
     * The packed cache [chosen] stands for: the folder itself when it holds one, else the cache a
     * server in it builds at startup, {@code .data/cache/client}, in it or up to two folders down
     * (a repository holding the server). Null when there is none, as for a server that has not been
     * started on this machine yet.
     */
    public static Path source(Path chosen) {
        if (chosen == null) return null;
        if (Js5Cache.isCache(chosen)) return chosen;
        List<Path> places = new ArrayList<>(List.of(chosen));
        for (int depth = 0; depth < 2; depth++) {
            List<Path> next = new ArrayList<>();
            for (Path p : places) {
                Path cache = p.resolve(".data").resolve("cache").resolve("client");
                if (Js5Cache.isCache(cache)) return cache;
                try (var kids = Files.list(p)) {
                    kids.filter(Files::isDirectory)
                            .filter(k -> !k.getFileName().toString().startsWith("."))
                            .sorted()
                            .forEach(next::add);
                } catch (IOException ignored) {
                    // an unreadable folder holds nothing to find
                }
            }
            places = next;
        }
        for (Path p : places) {
            Path cache = p.resolve(".data").resolve("cache").resolve("client");
            if (Js5Cache.isCache(cache)) return cache;
        }
        return null;
    }

    /** Whether the view is missing or older than the server's cache, so a build has work to do. */
    public static boolean stale(Path chosen) throws IOException {
        Path source = source(chosen);
        if (source == null) return false;
        Properties done = readManifest();
        if (!String.valueOf(FORMAT).equals(done.getProperty("format"))
                || !source.toString().equals(done.getProperty("source"))) {
            return true;
        }
        try (Js5Cache cache = Js5Cache.open(source)) {
            for (int index : indexesUsed()) {
                for (Js5Cache.Group g : cache.table(index).groups.values()) {
                    if (!String.valueOf(g.crc).equals(done.getProperty(index + "/" + g.id)))
                        return true;
                }
            }
        }
        return false;
    }

    private static int[] indexesUsed() {
        return new int[] {
            CacheIndex.FRAMES,
            CacheIndex.FRAME_MAPS,
            CONFIG,
            INTERFACES,
            MAPS,
            MODELS,
            SPRITES,
            TEXTURES,
            CacheIndex.BINARY,
            CacheIndex.FONTS
        };
    }

    /** What a build did. */
    public static final class Result {
        public int written;
        public int unchanged;
        public final List<String> problems = new ArrayList<>();
    }

    /**
     * Builds or refreshes the view from the server folder [chosen]. Groups whose checksum is the
     * same as at the last build are skipped; a group that cannot be decoded is reported and
     * skipped, never half-written.
     */
    public static synchronized Result build(Path chosen, Progress progress) throws IOException {
        Path source = source(chosen);
        if (source == null) {
            throw new IOException(
                    "No packed cache in "
                            + chosen
                            + ": choose the cache folder (main_file_cache.dat2), or a server folder"
                            + " that builds .data/cache/client (after starting that server once)");
        }
        Properties done = readManifest();
        boolean whole =
                !String.valueOf(FORMAT).equals(done.getProperty("format"))
                        || !source.toString().equals(done.getProperty("source"));
        if (whole) {
            done.clear();
            deleteTree(tomlRoot());
        }
        Files.createDirectories(stock());
        Result result = new Result();
        try (Js5Cache cache = Js5Cache.open(source)) {
            Builder b = new Builder(cache, done, result, progress);
            b.binaries();
            b.config();
            b.interfaces();
            b.models();
            b.sprites();
            b.textures();
            b.regions();
        }
        done.setProperty("format", String.valueOf(FORMAT));
        done.setProperty("source", source.toString());
        writeManifest(done);
        return result;
    }

    // --- the build ------------------------------------------------------------------------

    private static final class Builder {
        private final Js5Cache cache;
        private final Properties done;
        private final Result result;
        private final Progress progress;

        Builder(Js5Cache cache, Properties done, Result result, Progress progress) {
            this.cache = cache;
            this.done = done;
            this.result = result;
            this.progress = progress == null ? (w, d, t) -> {} : progress;
        }

        /** Whether a group is the same as last time; records it as done when [write] succeeds. */
        private boolean unchanged(int index, Js5Cache.Group g) {
            return String.valueOf(g.crc).equals(done.getProperty(index + "/" + g.id));
        }

        private void mark(int index, Js5Cache.Group g) {
            done.setProperty(index + "/" + g.id, String.valueOf(g.crc));
        }

        void binaries() throws IOException {
            for (int index : BINARY) {
                Map<Integer, Js5Cache.Group> groups = cache.table(index).groups;
                Path dir = stock().resolve("binary").resolve(String.valueOf(index));
                Files.createDirectories(dir);
                int i = 0;
                for (Js5Cache.Group g : groups.values()) {
                    if (++i % Every.BINARY == 0)
                        progress.step(
                                "Animation frames, config and fonts (index " + index + ")",
                                i,
                                groups.size());
                    if (index != CONFIG && unchanged(index, g)) {
                        result.unchanged++;
                        continue;
                    }
                    byte[] raw = cache.container(index, g.id);
                    if (raw == null) continue;
                    Files.write(dir.resolve(g.id + ".bin"), raw);
                    StringBuilder meta = new StringBuilder();
                    meta.append("crc = ")
                            .append(g.crc)
                            .append("\n\n[meta]\nid = ")
                            .append(g.id)
                            .append("\nname_hash = ")
                            .append(g.nameHash)
                            .append("\nrevision = ")
                            .append(g.version)
                            .append('\n');
                    for (int f : g.fileIds)
                        meta.append("\n[[files]]\nid = ").append(f).append('\n');
                    Files.writeString(
                            dir.resolve(g.id + ".meta"), meta.toString(), StandardCharsets.UTF_8);
                    if (index != CONFIG) mark(index, g);
                    result.written++;
                }
            }
        }

        /** Index 2's archives that become TOML: floors, objects, npcs, items, animations. */
        void config() throws IOException {
            Map<Integer, Js5Cache.Group> groups = cache.table(CONFIG).groups;
            for (int archive : new int[] {UNDERLAY, OVERLAY, OBJECT, NPC, ITEM, SEQ}) {
                Js5Cache.Group g = groups.get(archive);
                if (g == null) continue;
                if (unchanged(CONFIG, g)) {
                    result.unchanged++;
                    continue;
                }
                Map<Integer, byte[]> files = cache.files(CONFIG, archive);
                switch (archive) {
                    case UNDERLAY -> underlays(files);
                    case OVERLAY -> overlays(files);
                    case OBJECT -> each("Objects", "object", files, PackedView::objectToml);
                    case NPC -> each("NPCs", "npc", files, PackedView::npcToml);
                    case ITEM -> each("Items", "item", files, PackedView::itemToml);
                    case SEQ -> each("Animations", "seq", files, PackedView::seqToml);
                    default -> {}
                }
                mark(CONFIG, g);
            }
            // The other config archives are only read raw (binary/2): marked so a rebuild knows
            // them.
            for (Js5Cache.Group g : groups.values()) mark(CONFIG, g);
        }

        private interface ToToml {
            String toml(int id, byte[] data) throws Exception;
        }

        private void each(String what, String folder, Map<Integer, byte[]> files, ToToml convert)
                throws IOException {
            Path dir = stock().resolve(folder);
            deleteTree(dir);
            Files.createDirectories(dir);
            int i = 0;
            for (Map.Entry<Integer, byte[]> e : files.entrySet()) {
                if (++i % Every.CONFIG == 0) progress.step(what, i, files.size());
                try {
                    Files.writeString(
                            dir.resolve(e.getKey() + ".toml"),
                            convert.toml(e.getKey(), e.getValue()),
                            StandardCharsets.UTF_8);
                    result.written++;
                } catch (Exception | StackOverflowError ex) {
                    result.problems.add(what + " " + e.getKey() + ": " + ex);
                }
            }
        }

        private void underlays(Map<Integer, byte[]> files) throws IOException {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<Integer, byte[]> e : files.entrySet()) {
                UnderlayDefinition u = new UnderlayLoader().load(e.getKey(), e.getValue());
                out.append(e.getKey()).append(" = ").append(u.getColor()).append('\n');
            }
            writeTile("underlay.toml", out);
        }

        private void overlays(Map<Integer, byte[]> files) throws IOException {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<Integer, byte[]> e : files.entrySet()) {
                OverlayDefinition o = new OverlayLoader().load(e.getKey(), e.getValue());
                List<String> parts = new ArrayList<>();
                // Black is 0, which is also what the decoder says for "no colour given". The client
                // draws an
                // untextured overlay of colour 0 black, but a missing primary reads in UCM as no
                // colour at all, so
                // the underlay showed through: the burnt ground around the home lava drew as grass.
                // Written for
                // every untextured overlay, as TOML dumps do; checked against one, 434 of 436
                // shared ids alike
                // (the other two changed colour between the revisions).
                if (o.getRgbColor() != 0 || o.getTexture() == -1)
                    parts.add("primary = " + o.getRgbColor());
                if (o.getSecondaryRgbColor() != -1)
                    parts.add("secondary = " + o.getSecondaryRgbColor());
                if (o.getTexture() != -1) parts.add("texture = " + o.getTexture());
                if (!o.isHideUnderlay()) parts.add("hide_underlay = false");
                out.append(e.getKey())
                        .append(" = { ")
                        .append(String.join(", ", parts))
                        .append(" }\n");
            }
            writeTile("overlay.toml", out);
        }

        private void writeTile(String name, StringBuilder text) throws IOException {
            Path dir = stock().resolve("tile");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(name), text.toString(), StandardCharsets.UTF_8);
            result.written++;
        }

        /**
         * Interfaces as the Interface Editor reads them, {@code interface/<id>.toml} ({@link
         * InterfaceToml}): the game's to look at and copy, and those the server packed from its
         * customs, which the editor takes from customs itself.
         */
        void interfaces() throws IOException {
            Map<Integer, Js5Cache.Group> groups = cache.table(INTERFACES).groups;
            Path dir = stock().resolve("interface");
            Files.createDirectories(dir);
            int i = 0;
            for (Js5Cache.Group g : groups.values()) {
                if (++i % 100 == 0) progress.step("Interfaces", i, groups.size());
                if (unchanged(INTERFACES, g)) {
                    result.unchanged++;
                    continue;
                }
                try {
                    Map<Integer, byte[]> files = cache.files(INTERFACES, g.id);
                    if (files != null)
                        Files.writeString(
                                dir.resolve(g.id + ".toml"),
                                InterfaceToml.decode(g.id, files),
                                StandardCharsets.UTF_8);
                    mark(INTERFACES, g);
                    result.written++;
                } catch (IOException | RuntimeException e) {
                    result.problems.add("Interface " + g.id + ": " + e.getMessage());
                }
            }
        }

        void models() throws IOException {
            Map<Integer, Js5Cache.Group> groups = cache.table(MODELS).groups;
            Path dir = stock().resolve("model");
            Files.createDirectories(dir);
            int i = 0;
            for (Js5Cache.Group g : groups.values()) {
                if (++i % Every.MODELS == 0) progress.step("Models", i, groups.size());
                if (unchanged(MODELS, g)) {
                    result.unchanged++;
                    continue;
                }
                try {
                    byte[] data = cache.group(MODELS, g.id);
                    if (data != null) Files.write(dir.resolve(g.id + ".bin"), data);
                    mark(MODELS, g);
                    result.written++;
                } catch (IOException e) {
                    result.problems.add("Model " + g.id + ": " + e.getMessage());
                }
            }
        }

        void sprites() throws IOException {
            Map<Integer, Js5Cache.Group> groups = cache.table(SPRITES).groups;
            Path root = stock().resolve("sprite");
            Files.createDirectories(root);
            int i = 0;
            for (Js5Cache.Group g : groups.values()) {
                if (++i % Every.SPRITES == 0) progress.step("Sprites", i, groups.size());
                if (unchanged(SPRITES, g)) {
                    result.unchanged++;
                    continue;
                }
                try {
                    SpriteDefinition[] frames =
                            new SpriteLoader().load(g.id, cache.group(SPRITES, g.id));
                    Path dir = root.resolve(String.valueOf(g.id));
                    deleteTree(dir);
                    Files.createDirectories(dir);
                    StringBuilder meta = new StringBuilder();
                    int w = frames.length == 0 ? 0 : frames[0].getMaxWidth(),
                            h = frames.length == 0 ? 0 : frames[0].getMaxHeight();
                    meta.append("id = ")
                            .append(g.id)
                            .append("\nname = ")
                            .append(Integer.toUnsignedString(g.nameHash))
                            .append("\nsize = [")
                            .append(w)
                            .append(", ")
                            .append(h)
                            .append("]\nsprites = [");
                    for (int f = 0; f < frames.length; f++) {
                        SpriteDefinition s = frames[f];
                        if (f > 0) meta.append(", ");
                        meta.append('[')
                                .append(f)
                                .append(", [")
                                .append(s.getOffsetX())
                                .append(", ")
                                .append(s.getOffsetY())
                                .append("]]");
                        if (s.getWidth() > 0 && s.getHeight() > 0 && s.getPixels() != null) {
                            BufferedImage img =
                                    new BufferedImage(
                                            s.getWidth(),
                                            s.getHeight(),
                                            BufferedImage.TYPE_INT_ARGB);
                            img.setRGB(
                                    0,
                                    0,
                                    s.getWidth(),
                                    s.getHeight(),
                                    s.getPixels(),
                                    0,
                                    s.getWidth());
                            ImageIO.write(img, "png", dir.resolve(f + ".png").toFile());
                        }
                    }
                    meta.append("]\n");
                    Files.writeString(
                            dir.resolve("meta.toml"), meta.toString(), StandardCharsets.UTF_8);
                    mark(SPRITES, g);
                    result.written++;
                } catch (Exception e) {
                    result.problems.add("Sprite " + g.id + ": " + e);
                }
            }
        }

        void textures() throws IOException {
            Js5Cache.Group g = cache.table(TEXTURES).groups.get(0);
            if (g == null) return;
            if (unchanged(TEXTURES, g)) {
                result.unchanged++;
                return;
            }
            progress.step("Textures", 0, 1);
            StringBuilder out = new StringBuilder();
            for (Map.Entry<Integer, byte[]> e : cache.files(TEXTURES, 0).entrySet()) {
                TextureDefinition t = new TextureLoader().load(e.getKey(), e.getValue());
                out.append(e.getKey())
                        .append(" = { sprites = ")
                        .append(list(t.getFileIds()))
                        .append(", animation_direction = ")
                        .append(t.animationDirection)
                        .append(", animation_speed = ")
                        .append(t.animationSpeed)
                        .append(", idk_0 = ")
                        .append(t.missingColor)
                        .append(", idk_1 = ")
                        .append(t.field1778 ? 1 : 0);
                if (t.field1780 != null) out.append(", idk_2 = ").append(list(t.field1780));
                if (t.field1781 != null) out.append(", idk_3 = ").append(list(t.field1781));
                if (t.field1786 != null) out.append(", idk_4 = ").append(list(t.field1786));
                out.append(" }\n");
            }
            Path dir = stock().resolve("texture");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("texture.toml"), out.toString(), StandardCharsets.UTF_8);
            mark(TEXTURES, g);
            result.written++;
        }

        /** Each map square as region/x_y/region.toml: terrain (file 0) and objects (file 1). */
        void regions() throws IOException {
            Map<Integer, Js5Cache.Group> groups = cache.table(MAPS).groups;
            Path root = stock().resolve("region");
            Files.createDirectories(root);
            int i = 0;
            for (Js5Cache.Group g : groups.values()) {
                if (++i % Every.REGIONS == 0) progress.step("Regions", i, groups.size());
                if (unchanged(MAPS, g)) {
                    result.unchanged++;
                    continue;
                }
                try {
                    Map<Integer, byte[]> files = cache.files(MAPS, g.id);
                    byte[] terrain = files == null ? null : files.get(CacheIndex.MAP_TERRAIN_FILE);
                    if (terrain != null && terrain.length > 0) {
                        byte[] objects = files.get(CacheIndex.MAP_OBJECTS_FILE);
                        RegionToml region =
                                DatMaps.decode(
                                        terrain,
                                        objects == null || objects.length == 0 ? null : objects);
                        Path dir = root.resolve(regionName(g.id));
                        Files.createDirectories(dir);
                        Files.writeString(
                                dir.resolve("region.toml"),
                                region.serialize(),
                                StandardCharsets.UTF_8);
                        result.written++;
                    }
                    mark(MAPS, g);
                } catch (Exception e) {
                    // Marked anyway: the same group fails the same way until the cache changes it
                    // (a cache can
                    // hold a stub square that is not a map).
                    result.problems.add("Region " + regionName(g.id) + ": " + e);
                    mark(MAPS, g);
                }
            }
        }
    }

    // --- definitions as TOML ------------------------------------------------------------------

    static String objectToml(int id, byte[] data) {
        ObjectDefinition o = new ObjectLoader().load(id, data);
        Toml t = new Toml(id);
        t.string("name", o.getName());
        t.ops("actions", o.getOps());
        if (o.getSizeX() != 1 || o.getSizeY() != 1)
            t.raw("size", "[" + o.getSizeX() + ", " + o.getSizeY() + "]");
        if (o.getObjectModels() != null) {
            StringBuilder m = new StringBuilder("[");
            for (int i = 0; i < o.getObjectModels().length; i++) {
                if (i > 0) m.append(", ");
                int type = o.getObjectTypes() == null ? -1 : o.getObjectTypes()[i];
                m.append('[').append(o.getObjectModels()[i]).append(", ").append(type).append(']');
            }
            t.raw("models", m.append(']').toString());
        }
        t.pairs("recolor", o.getRecolorToFind(), o.getRecolorToReplace());
        t.pairs("retexture", o.getRetextureToFind(), o.getTextureToReplace());
        // UCM reads model_size as width, depth, height.
        if (o.getModelSizeX() != GameUnits.LIFE_SIZE
                || o.getModelSizeY() != GameUnits.LIFE_SIZE
                || o.getModelSizeHeight() != GameUnits.LIFE_SIZE) {
            t.raw(
                    "model_size",
                    "["
                            + o.getModelSizeX()
                            + ", "
                            + o.getModelSizeY()
                            + ", "
                            + o.getModelSizeHeight()
                            + "]");
        }
        if (o.isRotated()) t.raw("rotated", "true");
        if (o.getMapAreaId() != -1) t.raw("map_icon", String.valueOf(o.getMapAreaId()));
        // Whether it blocks walking, as the server decides it (LocTypes.blockWalk): the interact
        // type, and a hollow
        // object (opcode 74) never blocks.
        int clip = o.isHollow() ? 0 : o.getInteractType();
        if (clip != 2) t.raw("clip", String.valueOf(clip));
        if (o.getWallOrDoor() == 1) t.raw("wall", "1");
        if (o.getAnimationID() != -1) t.raw("animation", String.valueOf(o.getAnimationID()));
        if (o.getCategory() > 0) t.raw("category", String.valueOf(o.getCategory()));
        t.transforms(o.getVarbitID(), o.getVarpID(), o.getConfigChangeDest(), "config");
        return t.toString();
    }

    static String npcToml(int id, byte[] data) {
        NpcDefinition n = new NpcLoader().load(id, data);
        Toml t = new Toml(id);
        t.string("name", n.name);
        t.ops("actions", n.ops);
        if (n.combatLevel != -1) t.raw("combat_level", String.valueOf(n.combatLevel));
        if (n.size != 1) t.raw("size", String.valueOf(n.size));
        if (n.models != null) t.raw("models", list(n.models));
        if (n.chatheadModels != null) t.raw("model_data", list(n.chatheadModels));
        t.pairs("replace_color", n.recolorToFind, n.recolorToReplace);
        t.pairs("replace_texture", n.retextureToFind, n.retextureToReplace);
        if (n.widthScale != GameUnits.LIFE_SIZE) t.raw("scale_width", String.valueOf(n.widthScale));
        if (n.heightScale != GameUnits.LIFE_SIZE)
            t.raw("scale_height", String.valueOf(n.heightScale));
        if (n.standingAnimation != -1) t.raw("seq_idle", String.valueOf(n.standingAnimation));
        if (n.walkingAnimation != -1) t.raw("seq_walk", String.valueOf(n.walkingAnimation));
        t.transforms(n.varbitId, n.varpIndex, n.configs, "npc");
        return t.toString();
    }

    static String itemToml(int id, byte[] data) {
        ItemDefinition i = new ItemLoader().load(id, data);
        Toml t = new Toml(id);
        t.string("name", i.name);
        if (i.examine != null) t.string("examine", i.examine);
        t.num("xan2d", i.xan2d, 0);
        t.num("yan2d", i.yan2d, 0);
        t.num("zan2d", i.zan2d, 0);
        t.num("cost", i.cost, 1);
        if (i.stackable != 0) t.raw("stackable", "true");
        t.num("inventory_model", i.inventoryModel, 0);
        if (i.members) t.raw("members", "true");
        t.num("zoom2d", i.zoom2d, ITEM_ZOOM_DEFAULT);
        t.num("x_offset2d", i.xOffset2d, 0);
        t.num("y_offset2d", i.yOffset2d, 0);
        t.ops("options", i.groundOps);
        if (i.interfaceOptions != null) t.strings("interface_options", i.interfaceOptions);
        t.num("male_model_0", i.maleModel0, -1);
        t.num("male_model_1", i.maleModel1, -1);
        t.num("male_model_2", i.maleModel2, -1);
        t.num("male_offset", i.maleOffset, 0);
        t.num("male_head_model_0", i.maleHeadModel, -1);
        t.num("male_head_model_1", i.maleHeadModel2, -1);
        t.num("female_model_0", i.femaleModel0, -1);
        t.num("female_model_1", i.femaleModel1, -1);
        t.num("female_model_2", i.femaleModel2, -1);
        t.num("female_offset", i.femaleOffset, 0);
        t.num("female_head_model_0", i.femaleHeadModel, -1);
        t.num("female_head_model_1", i.femaleHeadModel2, -1);
        t.pairs("replace_color", i.colorFind, i.colorReplace);
        t.pairs("replace_texture", i.textureFind, i.textureReplace);
        t.num("resize_x", i.resizeX, GameUnits.LIFE_SIZE);
        t.num("resize_y", i.resizeY, GameUnits.LIFE_SIZE);
        t.num("resize_z", i.resizeZ, GameUnits.LIFE_SIZE);
        t.num("ambient", i.ambient, 0);
        t.num("contrast", i.contrast, 0);
        t.num("team", i.team, 0);
        t.num("category", i.category, 0);
        if (i.countObj != null) t.raw("count_obj", list(i.countObj));
        if (i.countCo != null) t.raw("count_co", list(i.countCo));
        t.num("noted_id", i.notedID, -1);
        t.num("noted_template", i.notedTemplate, -1);
        t.num("placeholder_id", i.placeholderId, -1);
        t.num("placeholder_template_id", i.placeholderTemplateId, -1);
        t.num("bought_id", i.boughtId, -1);
        t.num("bought_template_id", i.boughtTemplateId, -1);
        t.num("weight", i.weight, 0);
        t.num("wear_pos_0", i.wearPos1, -1);
        t.num("wear_pos_1", i.wearPos2, -1);
        t.num("wear_pos_2", i.wearPos3, -1);
        if (i.tradeable) t.raw("is_tradeable", "true");
        t.num("shift_click_drop_index", i.shiftClickDropIndex, -2);
        t.params(i.params);
        return t.toString();
    }

    static String seqToml(int id, byte[] data) {
        SequenceDefinition s = new SequenceLoader().load(id, data);
        Toml t = new Toml(id);
        if (s.frameIDs != null && s.frameIDs.length > 0) {
            StringBuilder f = new StringBuilder("[");
            for (int i = 0; i < s.frameIDs.length; i++) {
                if (i > 0) f.append(", ");
                int length =
                        s.frameLengths != null && i < s.frameLengths.length ? s.frameLengths[i] : 0;
                f.append('[')
                        .append(s.frameIDs[i] >>> FRAME_BITS)
                        .append(", ")
                        .append(s.frameIDs[i] & (1 << FRAME_BITS) - 1)
                        .append(", ")
                        .append(length)
                        .append(']');
            }
            t.raw("frame_ids", f.append(']').toString());
        }
        t.num("left_hand_item", s.leftHandItem, -1);
        t.num("right_hand_item", s.rightHandItem, -1);
        return t.toString();
    }

    /** A definition's TOML, one key at a time, in the dump's syntax. */
    private static final class Toml {
        private final StringBuilder out = new StringBuilder();

        Toml(int id) {
            out.append("id = ").append(id).append('\n');
        }

        void raw(String key, String value) {
            out.append(key).append(" = ").append(value).append('\n');
        }

        void num(String key, int value, int skip) {
            if (value != skip) raw(key, String.valueOf(value));
        }

        void string(String key, String value) {
            if (value != null && !value.equals("null")) raw(key, quote(value));
        }

        void strings(String key, String[] values) {
            StringBuilder s = new StringBuilder("[\n");
            for (String v : values)
                s.append("    ").append(quote(v == null ? "" : v)).append(",\n");
            raw(key, s.append(']').toString());
        }

        /** Five option slots, empty strings for the unused ones; nothing when there are none. */
        void ops(String key, EntityOpsDefinition ops) {
            if (ops == null
                    || ops.ops == null
                    || ops.ops.stream().allMatch(o -> o == null || o.text == null)) return;
            String[] slots = new String[CustomObjects.OPTION_SLOTS];
            java.util.Arrays.fill(slots, "");
            for (int i = 0; i < ops.ops.size() && i < slots.length; i++) {
                EntityOpsDefinition.Op op = ops.ops.get(i);
                if (op != null && op.text != null) slots[i] = op.text;
            }
            strings(key, slots);
        }

        /**
         * Colour or texture pairs, one per line with the closing bracket on its own: UCM's reader
         * takes a list opened on this line as running until a line that starts with ']', so a
         * one-line list would swallow the keys after it.
         */
        void pairs(String key, short[] find, short[] replace) {
            if (find == null || replace == null || find.length == 0) return;
            StringBuilder s = new StringBuilder("[\n");
            for (int i = 0; i < find.length && i < replace.length; i++) {
                s.append("    [")
                        .append(Short.toUnsignedInt(find[i]))
                        .append(", ")
                        .append(Short.toUnsignedInt(replace[i]))
                        .append("],\n");
            }
            raw(key, s.append(']').toString());
        }

        void transforms(int varbit, int varp, int[] targets, String kind) {
            if (targets == null || targets.length == 0) return;
            String var = varbit != -1 ? "varbit = " + varbit : "varp = " + varp;
            raw("transforms", "{ " + var + ", transforms = " + list(targets) + " }");
        }

        void params(Map<Integer, Object> params) {
            if (params == null || params.isEmpty()) return;
            StringBuilder s = new StringBuilder("{ ");
            boolean first = true;
            for (Map.Entry<Integer, Object> e : new java.util.TreeMap<>(params).entrySet()) {
                if (!first) s.append(", ");
                first = false;
                Object v = e.getValue();
                s.append(e.getKey())
                        .append(" = ")
                        .append(
                                v instanceof String str
                                        ? quote("str(" + str + ")")
                                        : quote("int(" + v + ")"));
            }
            raw("params", s.append(" }").toString());
        }

        @Override
        public String toString() {
            return out.toString();
        }
    }

    private static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static String list(int[] values) {
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; values != null && i < values.length; i++) {
            if (i > 0) s.append(", ");
            s.append(values[i]);
        }
        return s.append(']').toString();
    }

    /**
     * {@code PackedView <cache or server folder>}: builds or refreshes the view and says what it
     * did.
     */
    public static void main(String[] args) throws IOException {
        long start = System.nanoTime();
        Result r =
                build(
                        Path.of(args[0]),
                        (what, n, total) -> System.out.println(what + " " + n + "/" + total));
        System.out.println(
                "written "
                        + r.written
                        + ", unchanged "
                        + r.unchanged
                        + ", problems "
                        + r.problems.size()
                        + ", "
                        + java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(
                                System.nanoTime() - start)
                        + " s");
        r.problems.stream().limit(PROBLEMS_SHOWN).forEach(s -> System.out.println("  " + s));
    }

    // --- files ----------------------------------------------------------------------------------

    private static Properties readManifest() throws IOException {
        Properties p = new Properties();
        if (Files.isRegularFile(manifestFile())) {
            try (InputStream in = Files.newInputStream(manifestFile())) {
                p.load(in);
            }
        }
        return p;
    }

    private static void writeManifest(Properties p) throws IOException {
        Files.createDirectories(home());
        try (OutputStream out = Files.newOutputStream(manifestFile())) {
            p.store(out, "UCM's view of a packed cache: the checksum of every group last written");
        }
    }

    /** Deletes a folder of the view; only ever called on paths under {@link #home()}. */
    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        if (!dir.toAbsolutePath().normalize().startsWith(home().toAbsolutePath().normalize())) {
            throw new IOException("Refusing to delete outside the packed cache view: " + dir);
        }
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList())
                Files.delete(p);
        }
    }
}
