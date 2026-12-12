package com.ucm.toml;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Works out where everything lives from any one file inside the cache.
 *
 * <p>Every reader here previously walked up to the {@code toml} directory on its own. One resolver
 * means opening a region also tells the object browser, the npc browser and the spawn layer where
 * to look, instead of asking the user to point at four folders that are all derivable from the
 * first.
 *
 * <p>Layout, from a server checkout:
 *
 * <pre>
 *   data/cache/toml/0_jagex/object     definitions
 *   data/cache/toml/0_jagex/npc
 *   data/cache/toml/1_patches/...      overrides, checked first
 *   data/npcs/spawns/*.json            where npcs are placed
 * </pre>
 */
public final class CachePaths {

    private final Path tomlRoot;

    private CachePaths(Path tomlRoot) {
        this.tomlRoot = tomlRoot;
    }

    /**
     * Accepts a file or a directory anywhere at or under the cache. Returns a resolver whose
     * accessors may still be null, so callers degrade rather than refusing to open.
     */
    public static CachePaths from(Path anywhere) {
        if (anywhere == null) {
            return new CachePaths(null);
        }
        // Walking up finds it when given something inside the tree.
        for (Path at = anywhere.toAbsolutePath(); at != null; at = at.getParent()) {
            if (at.getFileName() != null && at.getFileName().toString().equals("toml")) {
                return new CachePaths(at);
            }
        }
        // Given the cache folder itself, the tree is one step down.
        Path down = anywhere.resolve("toml");
        return new CachePaths(Files.isDirectory(down) ? down : null);
    }

    public boolean resolved() {
        return tomlRoot != null;
    }

    public Path tomlRoot() {
        return tomlRoot;
    }

    /** Definition directories, patches first so an override wins. */
    public Path[] objectDirs() {
        return layered("object");
    }

    public Path[] npcDirs() {
        return layered("npc");
    }

    public Path[] itemDirs() {
        return layered("item");
    }

    public Path tileDir() {
        String stock = Layers.stock(tomlRoot);
        return stock == null ? null : tomlRoot.resolve(stock).resolve("tile");
    }

    private Path[] layered(String kind) {
        if (tomlRoot == null) {
            return new Path[0];
        }
        // Every layer this cache has, not the two the dump usually has: 1_pets
        // alone carries 173 npcs and 176 items that a two-name list never saw.
        return Layers.dirs(tomlRoot, kind);
    }

    /**
     * Spawn folders, which live outside the cache and belong to a server rather than to the dump.
     *
     * <p>A setting first, then the layout this dumper's server happens to use - {@code
     * data/cache/toml} up to {@code data}, then {@code npcs/spawns}. That derivation is one
     * server's shape, not a standard, so it is the fallback and not the rule: anything laid out
     * differently sets the folder in Settings instead of losing spawn support altogether.
     */
    public Path itemSpawnDir() {
        return spawnDir(com.ucm.Settings.itemSpawns(), "items");
    }

    public Path npcSpawnDir() {
        return spawnDir(com.ucm.Settings.npcSpawns(), "npcs");
    }

    private Path spawnDir(java.io.File configured, String kind) {
        if (configured != null && configured.isDirectory()) {
            return configured.toPath();
        }
        if (tomlRoot == null) {
            return null;
        }
        Path cache = tomlRoot.getParent();
        Path data = cache == null ? null : cache.getParent();
        if (data == null) {
            return null;
        }
        Path spawns = data.resolve(kind).resolve("spawns");
        return Files.isDirectory(spawns) ? spawns : null;
    }
}
