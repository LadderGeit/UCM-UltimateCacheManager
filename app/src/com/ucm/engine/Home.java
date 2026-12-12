package com.ucm.engine;

import static com.ucm.engine.Encode.png;

import com.ucm.Caches;
import com.ucm.Settings;
import com.ucm.item.ItemIcon;
import com.ucm.render.MapRender;
import com.ucm.render.Terrain;
import com.ucm.toml.CachePaths;
import com.ucm.toml.FloorColours;
import com.ucm.toml.InterfaceLayers;
import com.ucm.toml.Layers;
import com.ucm.toml.ObjectDefs;
import com.ucm.toml.RegionToml;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;

/**
 * What the shell's home screen shows about the cache: how much of everything there is, and pictures
 * of it drawn from the cache itself - the map around the region last opened, the login screen as
 * players see it, a row of item icons. Nothing on that screen is decoration someone drew; it is the
 * cache.
 */
final class Home {

    /** Items shown on the Item Manager's card, if the cache has them. */
    private static final int[] SHOWCASE_ITEMS = {
        4151, 11802, 21295, 20997, 13652, 12817, 6570, 11832
    };

    /** The login screen picture's width on its card. */
    private static final int LOGIN_WIDTH = 560;

    /**
     * Drops shown on a drop table's card, spread from the most common to the rarest, and how many
     * tables of each group are looked through for them.
     */
    private static final int DROP_SAMPLES = 4, TABLES_PER_GROUP = 50;

    /** The map banner: centred on Lumbridge until a region has been opened. */
    private static final int DEFAULT_REGION_X = 50, DEFAULT_REGION_Y = 50;

    /**
     * Regions across and down, how many of them lie west of the centre, and pixels per tile. Six
     * across because the home screen shows it as a wide banner.
     */
    private static final int MAP_COLUMNS = 6, MAP_ROWS = 2, MAP_WEST = 2, MAP_CELL = 3;

    private static final int MAP_BACKGROUND = 0x0d0e10;

    private static final float JPEG_QUALITY = 0.88f;

    /** Drawn once per cache per session: the pictures take a second or two. */
    private static final Map<String, Map<String, Object>> ART = new ConcurrentHashMap<>();

    private Home() {}

    private static Path root() {
        File cache = Settings.cache();
        return cache == null ? null : CachePaths.from(cache.toPath()).tomlRoot();
    }

    // --- counts --------------------------------------------------------------------

    static Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        Path root = root();
        out.put("resolved", root != null);
        if (root == null) {
            return out;
        }
        out.put("server", serverName(root));
        out.put("layers", Layers.under(root).size());
        out.put("items", countFiles(root, "item"));
        out.put("npcs", countFiles(root, "npc"));
        out.put("objects", countFiles(root, "object"));
        out.put("regions", countDirs(root, "region"));

        // From a packed cache, the editors' own lists: the cache's interfaces with the server's
        // customs/interfaces,
        // and the server's data/drops. The TOML cache's interface and drop folders are that
        // cache's, and counted
        // here they described a different cache from the rest of the page (2026-11-28).
        boolean packed = PackedSource.inView(root);
        if (packed) {
            Path customs = PackedSource.customInterfaces();
            out.put(
                    "widgets",
                    InterfaceLayers.packed(
                                    root.toFile(),
                                    customs == null
                                            ? root.resolve("none").toFile()
                                            : customs.toFile())
                            .widgetNames()
                            .size());
            Path drops = serverDrops();
            out.put("dropTables", drops == null ? null : serverTableCount(drops));
            out.put("worlds", null);
        } else {
            File interfaces = Settings.interfaces();
            if (interfaces == null) {
                Path guess = root.resolve(Layers.DEFAULT_PATCH).resolve("interface");
                interfaces = Files.isDirectory(guess) ? guess.toFile() : null;
            }
            InterfaceLayers layers = interfaces == null ? null : InterfaceLayers.of(interfaces);
            out.put("widgets", layers == null ? null : layers.widgetNames().size());

            int tables = 0;
            int worlds = 0;
            for (int i = 0; i < Settings.WORLDS; i++) {
                File w = Settings.worldFolder(i);
                if (w != null && w.isDirectory()) {
                    worlds++;
                    tables += jsonFiles(w);
                }
            }
            out.put("worlds", worlds);
            out.put("dropTables", tables);
        }

        CachePaths paths = CachePaths.from(root);
        Path npcSpawns = paths.npcSpawnDir();
        Path itemSpawns = paths.itemSpawnDir();
        out.put("npcSpawnFiles", npcSpawns == null ? null : jsonFiles(npcSpawns.toFile()));
        out.put(
                "groundItems",
                itemSpawns == null ? null : com.ucm.toml.ItemSpawns.load(itemSpawns).count());
        return out;
    }

    /**
     * The server's folder name: the one that holds data/cache/toml, when it is laid out that way.
     */
    private static String serverName(Path root) {
        // UCM's view of a packed cache lives in its own app data, which names nothing: the folder
        // chosen does.
        if (com.ucm.Settings.packedCache() != null
                && root.toAbsolutePath()
                        .normalize()
                        .startsWith(
                                com.ucm.packed.PackedView.tomlRoot()
                                        .toAbsolutePath()
                                        .normalize())) {
            return com.ucm.Settings.packedCache().getName();
        }
        Path up = root;
        for (String expected : new String[] {"toml", "cache", "data"}) {
            if (up == null
                    || up.getFileName() == null
                    || !up.getFileName().toString().equalsIgnoreCase(expected)) {
                return root.getFileName() == null ? root.toString() : root.getFileName().toString();
            }
            up = up.getParent();
        }
        return up == null || up.getFileName() == null
                ? root.toString()
                : up.getFileName().toString();
    }

    /**
     * Distinct definition files of one kind across every layer - a patch and its stock copy count
     * once.
     */
    private static int countFiles(Path root, String kind) {
        Set<String> names = new HashSet<>();
        for (Path dir : Layers.dirs(root, kind)) {
            String[] listed = dir.toFile().list((d, n) -> n.endsWith(".toml"));
            if (listed != null) {
                names.addAll(List.of(listed));
            }
        }
        return names.size();
    }

    private static int countDirs(Path root, String kind) {
        Set<String> names = new HashSet<>();
        for (Path dir : Layers.dirs(root, kind)) {
            String[] listed = dir.toFile().list((d, n) -> new File(d, n).isDirectory());
            if (listed != null) {
                names.addAll(List.of(listed));
            }
        }
        return names.size();
    }

    /** A packed cache's server's data/drops, or null when it has none. */
    private static Path serverDrops() {
        return PackedSource.source() == null ? null : PackedSource.layout().drops();
    }

    /**
     * Every table file in a server's data/drops: monsters', shared and caskets, as its Drop Table
     * Editor lists them.
     */
    private static int serverTableCount(Path drops) {
        int n = 0;
        for (String group : new String[] {"bosses", "slayer", "monsters", "tables", "caskets"}) {
            n += jsonFiles(drops.resolve(group).toFile());
        }
        return n;
    }

    private static int jsonFiles(File dir) {
        String[] listed = dir.list((d, n) -> n.endsWith(".json"));
        return listed == null ? 0 : listed.length;
    }

    // --- pictures ---------------------------------------------------------------------

    static Map<String, Object> art() {
        Path root = root();
        if (root == null) {
            return Map.of();
        }
        return ART.computeIfAbsent(root.toString(), k -> draw(root));
    }

    private static Map<String, Object> draw(Path root) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            out.put("world", map(root));
        } catch (Exception | LinkageError ex) {
            System.err.println("[home] map: " + ex);
        }
        try {
            BufferedImage login = com.ucm.login.TitleScreen.open(root).render();
            if (login != null) {
                out.put("login", Map.of("image", jpeg(scaled(login, LOGIN_WIDTH))));
            }
        } catch (Exception | LinkageError ex) {
            System.err.println("[home] login: " + ex);
        }
        try {
            out.put("items", items(root));
        } catch (Exception | LinkageError ex) {
            System.err.println("[home] items: " + ex);
        }
        try {
            out.put("drops", drops());
        } catch (Exception | LinkageError ex) {
            System.err.println("[home] drops: " + ex);
        }
        return out;
    }

    /**
     * One real table's spread, from its commonest drop to its rarest: the Drop Table Editor's card
     * shows what the editor is for, on your own data. Abyssal demon when the first world has one -
     * a familiar table with a long tail - otherwise the first with enough drops to make the point.
     */
    private static Map<String, Object> drops() throws Exception {
        Path root = root();
        if (root != null && PackedSource.inView(root)) return serverDropsPreview(root);
        com.ucm.drops.DropPaths paths = com.ucm.drops.DropPaths.load(Drops.EDITOR_ID);
        if (paths.configured().isEmpty()) return null;
        com.ucm.drops.DropPaths.Slot world = paths.configured().get(0);
        List<String> names = paths.tableNames(world);
        List<String> order = new ArrayList<>();
        if (names.contains("Abyssal_demon")) order.add("Abyssal_demon");
        order.addAll(names);
        for (String name : order) {
            File f = paths.fileFor(world, name);
            if (f == null || !f.isFile()) continue;
            com.ucm.drops.DropTable t =
                    new com.ucm.drops.DropTable(
                            name, Files.readString(f.toPath(), StandardCharsets.UTF_8));
            List<com.ucm.drops.DropTable.Row> items = new ArrayList<>();
            for (com.ucm.drops.DropTable.Row r : t.rows()) {
                if (r.type == com.ucm.drops.DropTable.RowType.ITEM && r.chance > 0 && r.chance < 1)
                    items.add(r);
            }
            if (items.size() < DROP_SAMPLES) continue;
            items.sort((a, b) -> Double.compare(b.chance, a.chance));
            com.ucm.item.ItemCache cache =
                    com.ucm.Caches.items(root() == null ? null : root().toFile());
            List<Object> rows = new ArrayList<>();
            for (int k = 0; k < DROP_SAMPLES; k++) {
                com.ucm.drops.DropTable.Row r = items.get(sample(k, items.size()));
                String label = r.comment == null || r.comment.isBlank() ? null : r.comment.trim();
                if (cache != null && r.itemId != null) {
                    try {
                        String n = cache.load(r.itemId).getString("name");
                        if (n != null && !n.isBlank()) label = n;
                    } catch (Exception ignored) {
                        // the comment will do
                    }
                }
                rows.add(
                        Map.of(
                                "name",
                                label == null ? "item " + r.itemId : label,
                                "oneIn",
                                com.ucm.drops.DropTable.oneIn(r.chance),
                                "chance",
                                r.chance));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("table", name.replace('_', ' '));
            m.put("world", world.label());
            m.put("rows", rows);
            return m;
        }
        return null;
    }

    /**
     * The same from a packed cache's server: its own wiki-format tables, the main table's spread at
     * the wiki's rates. Abyssal demon when it has one.
     */
    private static Map<String, Object> serverDropsPreview(Path root) throws Exception {
        Path drops = serverDrops();
        if (drops == null) return null;
        List<Path> order = new ArrayList<>();
        Path demon = drops.resolve("slayer").resolve("Abyssal_demon_(Standard).json");
        if (Files.isRegularFile(demon)) order.add(demon);
        for (String group : new String[] {"slayer", "monsters", "bosses"}) {
            Path dir = drops.resolve(group);
            if (!Files.isDirectory(dir)) continue;
            try (java.util.stream.Stream<Path> s = Files.list(dir)) {
                s.filter(f -> f.toString().endsWith(".json"))
                        .sorted()
                        .limit(TABLES_PER_GROUP)
                        .forEach(order::add);
            }
        }
        Map<String, Integer> objs = new HashMap<>();
        Path symbols = PackedSource.symbols();
        if (symbols != null && Files.isRegularFile(symbols.resolve("obj.sym"))) {
            for (String line :
                    Files.readAllLines(symbols.resolve("obj.sym"), StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab > 0) {
                    try {
                        objs.put(
                                line.substring(tab + 1).trim(),
                                Integer.parseInt(line.substring(0, tab).trim()));
                    } catch (NumberFormatException ignored) {
                        // not a symbol line
                    }
                }
            }
        }
        com.ucm.item.ItemCache cache = com.ucm.Caches.items(root.toFile());
        for (Path f : order) {
            com.ucm.drops.ServerDropFile file =
                    com.ucm.drops.ServerDropFile.read(f, f.getFileName().toString());
            List<Map<String, Object>> main =
                    file.entries(com.ucm.drops.ServerDropFile.Section.MAIN);
            List<Object[]> items = new ArrayList<>(); // { name, chance }
            for (Map<String, Object> e : main) {
                if (e.get("obj") == null || e.get("rate") == null || e.containsKey("when"))
                    continue;
                double chance;
                try {
                    chance = com.ucm.drops.ServerDropRates.rate(String.valueOf(e.get("rate")));
                } catch (NumberFormatException ex) {
                    continue;
                }
                String name = String.valueOf(e.get("obj"));
                Integer id = objs.get(name);
                if (cache != null && id != null) {
                    try {
                        String n = cache.load(id).getString("name");
                        if (n != null && !n.isBlank()) name = n;
                    } catch (Exception ignored) {
                        // the symbol will do
                    }
                }
                items.add(new Object[] {name, chance});
            }
            if (items.size() < DROP_SAMPLES) continue;
            items.sort((a, b) -> Double.compare((double) b[1], (double) a[1]));
            List<Object> rows = new ArrayList<>();
            for (int k = 0; k < DROP_SAMPLES; k++) {
                Object[] r = items.get(sample(k, items.size()));
                double chance = (double) r[1];
                rows.add(
                        Map.of(
                                "name",
                                r[0],
                                "oneIn",
                                com.ucm.drops.DropTable.oneIn(chance),
                                "chance",
                                chance));
            }
            String table =
                    f.getFileName()
                            .toString()
                            .replace(".json", "")
                            .replace('_', ' ')
                            .replaceAll(" \\(.*\\)$", "");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("table", table);
            m.put("from", "from the server's data/drops");
            m.put("rows", rows);
            return m;
        }
        return null;
    }

    /**
     * The map around the region last opened in the World Editor - or around Lumbridge, for someone
     * who has not opened one - six regions across and two down, drawn the way the World Editor's
     * Map view draws them. Six across because the home screen shows it as a wide banner: a squarer
     * picture would be magnified to fill it, and a map drawn at three pixels a tile does not
     * survive being magnified.
     */
    private static Map<String, Object> map(Path root) throws Exception {
        int cx = DEFAULT_REGION_X;
        int cy = DEFAULT_REGION_Y;
        String last = com.ucm.Prefs.editor(World.EDITOR_ID).get(World.LAST_REGION, null);
        if (last != null) {
            Path folder = Path.of(last).getParent();
            String name = folder == null ? "" : folder.getFileName().toString();
            if (name.matches("\\d+_\\d+")) {
                String[] xy = name.split("_");
                cx = Integer.parseInt(xy[0]);
                cy = Integer.parseInt(xy[1]);
            }
        }
        int cols = MAP_COLUMNS;
        int rows = MAP_ROWS;
        int x0 = cx - MAP_WEST;
        int y0 = cy;
        int cell = MAP_CELL;
        int side = RegionToml.SIZE * cell;

        List<String> layers = Layers.byPriority(root);
        Map<Long, RegionToml> loaded = new HashMap<>();
        for (int dx = 0; dx < cols; dx++) {
            for (int dy = 0; dy < rows; dy++) {
                RegionToml r = region(root, layers, x0 + dx, y0 + dy);
                if (r != null) {
                    loaded.put(key(x0 + dx, y0 + dy), r);
                }
            }
        }
        if (loaded.isEmpty()) {
            return null;
        }
        FloorColours floors = FloorColours.near(root);
        ObjectDefs defs = ObjectDefs.near(root);
        Terrain.Neighbours around = (rx, ry) -> loaded.get(key(rx, ry));

        BufferedImage out = new BufferedImage(cols * side, rows * side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setColor(new java.awt.Color(MAP_BACKGROUND));
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        for (Map.Entry<Long, RegionToml> e : loaded.entrySet()) {
            int rx = (int) (e.getKey() >> Integer.SIZE);
            int ry = e.getKey().intValue();
            BufferedImage one =
                    new MapRender(e.getValue(), floors, defs, rx, ry, around)
                            .toImage(0, cell, defs != null);
            // North up: the higher region row is drawn first.
            g.drawImage(one, (rx - x0) * side, (rows - 1 - (ry - y0)) * side, null);
        }
        g.dispose();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("image", jpeg(out));
        m.put("centre", cx + "_" + cy);
        m.put("remembered", last != null);
        return m;
    }

    private static long key(int x, int y) {
        return ((long) x << Integer.SIZE) | Integer.toUnsignedLong(y);
    }

    /** The [k]th of {@link #DROP_SAMPLES} picks spread evenly over [size] sorted drops. */
    private static int sample(int k, int size) {
        return Math.round(k * (size - 1) / (float) (DROP_SAMPLES - 1));
    }

    /** A region as the game would load it: from the highest layer that has it. */
    private static RegionToml region(Path root, List<String> layers, int x, int y)
            throws Exception {
        for (String layer : layers) {
            Path file =
                    root.resolve(layer)
                            .resolve("region")
                            .resolve(x + "_" + y)
                            .resolve("region.toml");
            if (Files.isRegularFile(file)) {
                return RegionToml.parse(Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return null;
    }

    private static List<Object> items(Path root) {
        ItemIcon icons = Caches.icons(root.toFile());
        List<Object> out = new ArrayList<>();
        if (icons == null) {
            return out;
        }
        for (int id : SHOWCASE_ITEMS) {
            try {
                BufferedImage icon = icons.icon(id);
                if (icon != null && !blank(icon)) {
                    out.add(Map.of("id", id, "image", png(icon)));
                }
            } catch (Exception | LinkageError ex) {
                // An item this cache does not have: shown without it.
            }
        }
        return out;
    }

    private static boolean blank(BufferedImage img) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (com.ucm.render.Rgb.alpha(img.getRGB(x, y)) != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    // --- encoding ---------------------------------------------------------------------

    private static BufferedImage scaled(BufferedImage src, int width) {
        if (src.getWidth() <= width) {
            return src;
        }
        int height = Math.round(src.getHeight() * (width / (float) src.getWidth()));
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, width, height, null);
        g.dispose();
        return out;
    }

    /**
     * JPEG for the large pictures: a map is mostly texture, and PNG makes it five times the size.
     */
    private static String jpeg(BufferedImage img) throws Exception {
        BufferedImage rgb = img;
        if (img.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(img, 0, 0, null);
            g.dispose();
        }
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(JPEG_QUALITY);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
        return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray());
    }
}
