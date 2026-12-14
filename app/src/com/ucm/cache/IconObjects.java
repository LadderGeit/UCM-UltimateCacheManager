package com.ucm.cache;

import com.ucm.toml.Layers;
import com.ucm.toml.ObjectDefs;

import net.runelite.cache.definitions.ObjectDefinition;
import net.runelite.cache.definitions.loaders.ObjectLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Which object to place for each minimap icon, so an icon can be added by its picture.
 *
 * <p>An icon is an object whose definition names an area (see {@link AreaSprites}); there is no
 * such thing as placing an icon on its own. Most areas are carried by one object only, a few by
 * several (14 objects carry area 1053 in revision 241). The one taken is a marker where there is
 * one, an object with no name, like the prayer symbol's 2752: it stands for the icon and nothing
 * else, where a named one is a thing with options of its own. Among equals, the lowest id.
 *
 * <p>Read from the objects archive in one go where the cache has it ({@code binary/2/6.bin}, which
 * a packed cache's view keeps): 600 KB, against 63,353 definition files that took 44 seconds to
 * search one by one on Windows (measured 2026-12-14). A TOML cache without the archive is searched
 * file by file, once, by whoever asks.
 */
public final class IconObjects {

    private static final String OBJECTS_ARCHIVE =
            CacheIndex.CONFIG + "/" + CacheIndex.Config.OBJECTS + ".bin";

    /** The name the cache gives an object it does not name. */
    private static final String NO_NAME = "null";

    private IconObjects() {}

    /** Area id to the object to place for it; empty when the cache has no objects to read. */
    public static Map<Integer, Integer> read(Path tomlRoot, ObjectDefs defs) {
        Map<Integer, Integer> out = new HashMap<>();
        Map<Integer, Boolean> outNamed = new HashMap<>();
        if (tomlRoot == null) return out;
        for (Path dir : Layers.dirs(tomlRoot, "binary")) {
            Path archive = dir.resolve(OBJECTS_ARCHIVE);
            if (!Files.isRegularFile(archive)) continue;
            try {
                int[] ids = Container.fileIds(archive);
                byte[][] files =
                        Container.files(Container.payload(Files.readAllBytes(archive)), ids.length);
                ObjectLoader loader = new ObjectLoader();
                for (int i = 0; i < ids.length; i++) {
                    ObjectDefinition o = loader.load(ids[i], files[i]);
                    String name = o.getName();
                    offer(
                            out,
                            outNamed,
                            o.getMapAreaId(),
                            ids[i],
                            name != null && !name.isBlank() && !name.equals(NO_NAME));
                }
                return out;
            } catch (IOException | RuntimeException e) {
                // The next layer, or the definition files below.
                out.clear();
                outNamed.clear();
            }
        }
        for (Path dir : Layers.dirs(tomlRoot, "object")) {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    String n = f.getFileName().toString();
                    if (!n.endsWith(".toml")) continue;
                    int id;
                    try {
                        id = Integer.parseInt(n.substring(0, n.length() - ".toml".length()));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    ObjectDefs.Def def = defs.get(id);
                    offer(out, outNamed, def.mapIcon, id, !def.name.isBlank());
                }
            } catch (IOException e) {
                // A layer that cannot be listed offers nothing.
            }
        }
        return out;
    }

    private static void offer(
            Map<Integer, Integer> out,
            Map<Integer, Boolean> named,
            int area,
            int id,
            boolean hasName) {
        if (area < 0) return;
        Integer had = out.get(area);
        boolean better =
                had == null
                        || (named.get(area) && !hasName)
                        || (named.get(area) == hasName && id < had);
        if (better) {
            out.put(area, id);
            named.put(area, hasName);
        }
    }
}
