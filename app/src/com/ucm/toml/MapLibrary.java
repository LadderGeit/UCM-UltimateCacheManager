package com.ucm.toml;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/**
 * Maps kept on the shelf until they are wanted over a real region.
 *
 * <p>Lives in {@code cache/map_library}, beside the {@code toml} folder rather than inside it.
 * Everything inside the toml root that is not {@code 0_*} is a patch layer ({@link Layers}), so a
 * library in there would be read by the game and the editor as if its maps were already placed.
 *
 * <p>Each map is a folder holding an ordinary {@code region.toml}, which is why the map editor can
 * open one as it is, plus a {@code map.properties} saying where it came from and, once it has been
 * used, where it went.
 *
 * <p>Placing never touches the stock layer. It writes the region's patch file, which already
 * replaces the whole region, and a patch that was there before is copied into {@code _replaced}
 * first - so undoing a placement is deleting one file, or copying one back.
 */
public final class MapLibrary {

    /** The library folder's name, next to the cache's toml root. */
    public static final String FOLDER = "map_library";

    /** Where displaced patch files are kept. Underscored so it never lists as a map. */
    public static final String REPLACED = "_replaced";

    private static final String INFO = "map.properties";
    private static final String REGION = "region.toml";

    /** One map on the shelf. */
    public static final class Entry {
        public final Path folder;
        public final String name;
        public final String source;
        public final String imported;

        /** Where the files said they belong, or null. */
        public final String suggestedRegion;

        /** Every region this has been placed in, oldest first, comma-separated. */
        public final String placedIn;

        Entry(Path folder, Properties p) {
            this.folder = folder;
            this.name = p.getProperty("name", folder.getFileName().toString());
            this.source = p.getProperty("source", "");
            this.imported = p.getProperty("imported", "");
            this.suggestedRegion = emptyToNull(p.getProperty("suggestedRegion"));
            this.placedIn = p.getProperty("placedIn", "");
        }

        public Path regionFile() {
            return folder.resolve(REGION);
        }
    }

    private MapLibrary() {}

    /** The library for a cache, or null when there is no cache to put it beside. */
    public static Path root(Path tomlRoot) {
        if (tomlRoot == null || tomlRoot.getParent() == null) {
            return null;
        }
        return tomlRoot.getParent().resolve(FOLDER);
    }

    /**
     * The region a library map's files named, as {x, y}, or null when the file is not a library map
     * or its files did not say.
     */
    public static int[] suggestedRegion(Path regionFile) {
        if (regionFile == null
                || regionFile.getParent() == null
                || !Files.isRegularFile(regionFile.getParent().resolve(INFO))) {
            return null;
        }
        String s = readInfo(regionFile.getParent()).getProperty("suggestedRegion");
        if (s == null || !s.matches("\\d+_\\d+")) {
            return null;
        }
        String[] parts = s.split("_");
        return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    /** Every map, by name. Folders without a region.toml are not maps. */
    public static List<Entry> list(Path library) {
        List<Entry> out = new ArrayList<>();
        if (library == null || !Files.isDirectory(library)) {
            return out;
        }
        try (var stream = Files.list(library)) {
            for (Path dir : stream.toList()) {
                if (!Files.isDirectory(dir)
                        || dir.getFileName().toString().startsWith("_")
                        || !Files.isRegularFile(dir.resolve(REGION))) {
                    continue;
                }
                out.add(new Entry(dir, readInfo(dir)));
            }
        } catch (IOException ignored) {
            // An unreadable library lists as empty rather than failing the dialog.
        }
        out.sort(Comparator.comparing(e -> e.name.toLowerCase()));
        return out;
    }

    /** Adds imported maps. Returns the entries made, in the order given. */
    public static List<Entry> add(Path library, List<DatMaps.Found> maps) throws IOException {
        List<Entry> added = new ArrayList<>();
        Files.createDirectories(library);
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        for (DatMaps.Found f : maps) {
            Path dir = freeFolder(library, f.name);
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve(REGION), f.toRegion().serialize(), StandardCharsets.UTF_8);
            Properties p = new Properties();
            p.setProperty("name", dir.getFileName().toString());
            p.setProperty("source", f.sources());
            p.setProperty("imported", now);
            if (f.hasRegion()) {
                p.setProperty("suggestedRegion", f.regionX + "_" + f.regionY);
            }
            writeInfo(dir, p);
            added.add(new Entry(dir, p));
        }
        return added;
    }

    /**
     * Adds a map from its region text, as the World Editor keeps the region it has open: under
     * [name] (made unique), saying it is region [regionX]_[regionY].
     */
    public static Entry keep(
            Path library, String name, String regionText, int regionX, int regionY, String source)
            throws IOException {
        Files.createDirectories(library);
        Path dir = freeFolder(library, name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(REGION), regionText, StandardCharsets.UTF_8);
        Properties p = new Properties();
        p.setProperty("name", dir.getFileName().toString());
        p.setProperty("source", source == null ? "" : source);
        p.setProperty(
                "imported",
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        if (regionX >= 0 && regionY >= 0) {
            p.setProperty("suggestedRegion", regionX + "_" + regionY);
        }
        writeInfo(dir, p);
        return new Entry(dir, p);
    }

    /** What placing a map in a region would replace. */
    public enum Replaces {
        /** Nothing there at all - a new region. */
        NOTHING,
        /** Only the stock region, which stays in its layer untouched. */
        STOCK,
        /** A patch, which gets copied to {@code _replaced} first. */
        PATCH
    }

    /**
     * The patch file a placement writes.
     *
     * <p>Normally {@link Layers#DEFAULT_PATCH}. But layers apply in name order, so a region already
     * patched in a layer that outranks it - {@code 1_pets} does - would keep showing that copy, and
     * the placement would look like it did nothing. In that case the layer the game actually reads
     * is the one written.
     */
    public static Path patchFile(Path tomlRoot, int regionX, int regionY) {
        String name = regionX + "_" + regionY;
        String layer = Layers.DEFAULT_PATCH;
        for (String candidate : Layers.byPriority(tomlRoot)) {
            if (Files.isRegularFile(regionIn(tomlRoot, candidate, name))) {
                if (!Layers.isStock(candidate)) {
                    layer = candidate;
                }
                break;
            }
        }
        return regionIn(tomlRoot, layer, name);
    }

    private static Path regionIn(Path tomlRoot, String layer, String name) {
        return tomlRoot.resolve(layer).resolve("region").resolve(name).resolve(REGION);
    }

    public static Replaces wouldReplace(Path tomlRoot, int regionX, int regionY) {
        if (Files.isRegularFile(patchFile(tomlRoot, regionX, regionY))) {
            return Replaces.PATCH;
        }
        String name = regionX + "_" + regionY;
        for (String layer : Layers.byPriority(tomlRoot)) {
            if (Files.isRegularFile(regionIn(tomlRoot, layer, name))) {
                return Replaces.STOCK;
            }
        }
        return Replaces.NOTHING;
    }

    /**
     * Copies a map over a region's patch. Returns the backup of the patch it replaced, or null when
     * there was none.
     */
    public static Path place(Path tomlRoot, Entry entry, int regionX, int regionY)
            throws IOException {
        Path target = patchFile(tomlRoot, regionX, regionY);
        Path backup = null;
        if (Files.isRegularFile(target)) {
            Path replaced = entry.folder.getParent().resolve(REPLACED);
            Files.createDirectories(replaced);
            String stamp =
                    LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HHmmss"));
            backup = replaced.resolve(regionX + "_" + regionY + " " + stamp + ".toml");
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        boolean newFolder = !Files.isDirectory(target.getParent());
        Files.createDirectories(target.getParent());
        Files.copy(entry.regionFile(), target, StandardCopyOption.REPLACE_EXISTING);
        if (newFolder) {
            Layers.forget();
        }

        Properties p = readInfo(entry.folder);
        String region = regionX + "_" + regionY;
        String before = p.getProperty("placedIn", "");
        p.setProperty("placedIn", before.isEmpty() ? region : before + ", " + region);
        writeInfo(entry.folder, p);
        return backup;
    }

    /**
     * Says which region each map belongs in, or that it belongs nowhere yet.
     *
     * <p>A name that carries its place - "priff dono 34_51", or the import's "skilling island #2" -
     * is renamed to the new region, or moving a map would leave its name saying it is somewhere it
     * is not. Any other name is left as it was.
     *
     * <p>Done as a batch because two maps trading places trade names too, and one at a time the
     * first rename would find the other still holding its new name. Renamed maps step aside to a
     * temporary folder first.
     *
     * @param changes each map and its region as "x_y", or null to clear it
     * @return the folders that were renamed, old to new
     */
    public static java.util.Map<Path, Path> setSuggestedRegions(
            java.util.Map<Entry, String> changes) throws IOException {
        java.util.Map<Entry, String> finalNames = new java.util.LinkedHashMap<>();
        java.util.Map<Path, Path> origin = new java.util.HashMap<>();
        java.util.Map<Path, Path> moved = new java.util.LinkedHashMap<>();
        int n = 0;
        for (var change : changes.entrySet()) {
            Entry entry = change.getKey();
            String region = change.getValue();
            Properties p = readInfo(entry.folder);
            if (region == null) {
                p.remove("suggestedRegion");
            } else {
                p.setProperty("suggestedRegion", region);
            }
            writeInfo(entry.folder, p);
            String name = placeName(entry.name, entry.suggestedRegion, region);
            if (!name.equals(entry.name)) {
                Entry aside = rename(new Entry(entry.folder, p), "~moving " + n++);
                origin.put(aside.folder, entry.folder);
                finalNames.put(aside, name);
            }
        }
        for (var rename : finalNames.entrySet()) {
            Entry done = rename(rename.getKey(), rename.getValue());
            moved.put(origin.get(rename.getKey().folder), done.folder);
        }
        return moved;
    }

    /** What a map is called once it moves from {@code from} to {@code to}. */
    static String placeName(String name, String from, String to) {
        String base = setName(name);
        boolean tagged = from != null ? name.equals(base + " " + from) : name.matches(".*\\s#\\d+");
        if (!tagged || base.isEmpty()) {
            return name;
        }
        return to == null ? base : base + " " + to;
    }

    /**
     * The part of a map's name its set shares: "wilderness expanision 44_62" and "wilderness
     * expanision #138" are both "wilderness expanision".
     */
    public static String setName(String name) {
        return name.replaceAll("\\s+(#\\d+|\\d+_\\d+)(\\s+\\(\\d+\\))?$", "").trim();
    }

    /** Takes a map off the shelf. Placed copies are not touched. */
    public static void delete(Entry entry) throws IOException {
        try (var stream = Files.walk(entry.folder)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    /** Renames a map's folder and its recorded name together. */
    public static Entry rename(Entry entry, String name) throws IOException {
        Path dir = freeFolder(entry.folder.getParent(), name);
        Files.move(entry.folder, dir);
        Properties p = readInfo(dir);
        p.setProperty("name", dir.getFileName().toString());
        writeInfo(dir, p);
        return new Entry(dir, p);
    }

    /**
     * A folder name that is safe on Windows and not taken yet: "name", then "name (2)", and so on.
     */
    public static Path freeFolder(Path parent, String name) {
        String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (safe.isEmpty() || safe.startsWith("_")) {
            safe = "map " + safe;
        }
        Path dir = parent.resolve(safe);
        for (int n = 2; Files.exists(dir); n++) {
            dir = parent.resolve(safe + " (" + n + ")");
        }
        return dir;
    }

    private static Properties readInfo(Path dir) {
        Properties p = new Properties();
        Path file = dir.resolve(INFO);
        if (Files.isRegularFile(file)) {
            try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(in);
            } catch (IOException ignored) {
                // A missing or broken record still leaves a usable map.
            }
        }
        return p;
    }

    private static void writeInfo(Path dir, Properties p) throws IOException {
        try (Writer out = Files.newBufferedWriter(dir.resolve(INFO), StandardCharsets.UTF_8)) {
            p.store(out, "Map library entry - written by Ultimate Cache Manager");
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
