package com.ucm.toml;

import com.ucm.cache.MapFormat;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Map packs: several regions in one file, as RSPSi exports them and as servers take their custom
 * maps.
 *
 * <p>Two layouts, both big-endian, both made of the same per-region record:
 *
 * <ul>
 *   <li><b>RSPSi</b>: the region count, then for each region its objects id, terrain id, x and y
 *       within the set, the objects (length, bytes) and the terrain (length, bytes).
 *   <li><b>TPK1</b>: the four bytes {@code TPK1}, the count, and the same records with one flags
 *       byte (always 0) after x and y.
 * </ul>
 *
 * Both ids are the region id, {@code x << 8 | y}; the x and y within the set are 0, 1, ... from its
 * south-west region. The two halves are the same streams loose {@code .dat} files hold ({@link
 * DatMaps}), terrain in the current format with one 0 byte after the tiles, as revision 241 stores
 * it.
 *
 * <p>Measured on two real packs (2026-11-28): both TPK1, one of a single region and one of four,
 * whose regions sit at 0,0 0,1 1,0 1,1.
 */
public final class PackMaps {

    public static final String EXTENSION = ".pack";

    private static final int TPK1 = 0x54504B31;
    private static final int MAX_REGIONS = 4096;
    private static final int MAX_PART = 16 * 1024 * 1024;

    /** One region to write: where it goes and what it holds. */
    public static final class Region {
        public final int regionX;
        public final int regionY;
        public final RegionToml map;

        public Region(int regionX, int regionY, RegionToml map) {
            this.regionX = regionX;
            this.regionY = regionY;
            this.map = map;
        }
    }

    private PackMaps() {}

    public static boolean isPack(Path p) {
        return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    /**
     * Every region of a pack as a map the library can take, named after the file ("12342 home.pack"
     * gives "home 48_54") and knowing its own region. A file that is not a pack, or a region whose
     * halves are not map data, is reported in [skipped] rather than half-imported.
     */
    static void read(Path file, List<DatMaps.Found> into, List<String> skipped) throws IOException {
        String fileName = file.getFileName().toString();
        ByteBuffer in = ByteBuffer.wrap(Files.readAllBytes(file));
        List<DatMaps.Found> found = new ArrayList<>();
        try {
            int header = in.getInt();
            boolean tpk1 = header == TPK1;
            int count = tpk1 ? in.getInt() : header;
            if (count < 1 || count > MAX_REGIONS) {
                skipped.add(
                        fileName + " - not a map pack (it says it holds " + count + " regions)");
                return;
            }
            String label =
                    DatMaps.cleanLabel(
                            fileName.substring(0, fileName.length() - EXTENSION.length()));
            for (int i = 0; i < count; i++) {
                int objectsId = in.getInt();
                int terrainId = in.getInt();
                in.getInt(); // x within the set: the region id already says where it goes
                in.getInt(); // y within the set
                if (tpk1 && in.get() != 0) {
                    skipped.add(
                            fileName + " - region " + (i + 1) + " has flags this does not know");
                    return;
                }
                byte[] objects = part(in);
                byte[] terrain = part(in);
                int region = MapFormat.regionIdOf(terrainId);
                if (MapFormat.regionIdOf(objectsId) != region) {
                    skipped.add(fileName + " - region " + (i + 1) + " names two different regions");
                    return;
                }
                DatMaps.Input t =
                        terrain.length == 0
                                ? null
                                : new DatMaps.Input(
                                        region + " " + label + " terrain (" + fileName + ")",
                                        terrain);
                DatMaps.Input o =
                        objects.length == 0
                                ? null
                                : new DatMaps.Input(
                                        region + " " + label + " objects (" + fileName + ")",
                                        objects);
                if ((t != null && !t.kind.terrain())
                        || (o != null && o.kind != DatMaps.Kind.LANDSCAPE)) {
                    skipped.add(
                            fileName + " - region " + region + " is not map data this can read");
                    continue;
                }
                int rx = MapFormat.regionX(region), ry = MapFormat.regionY(region);
                String name =
                        (label.isEmpty() ? "map" : label)
                                + " "
                                + rx
                                + "_"
                                + ry
                                + (t == null ? " (objects only)" : "");
                found.add(new DatMaps.Found(name, t, o, rx, ry));
            }
            if (in.hasRemaining()) {
                skipped.add(
                        fileName
                                + " - "
                                + in.remaining()
                                + " bytes after the last region: not a pack this can read");
                return;
            }
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            skipped.add(fileName + " - cut short: not a whole map pack");
            return;
        }
        into.addAll(found);
    }

    private static byte[] part(ByteBuffer in) {
        int length = in.getInt();
        if (length < 0 || length > MAX_PART || length > in.remaining())
            throw new IllegalArgumentException();
        byte[] out = new byte[length];
        in.get(out);
        return out;
    }

    /**
     * [regions] as a TPK1 pack, the layout the server's own packs use. Each region's x and y within
     * the set count from the set's south-west region.
     */
    public static byte[] write(List<Region> regions) throws IOException {
        if (regions.isEmpty()) throw new IllegalArgumentException("No regions to pack");
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        Set<Integer> ids = new HashSet<>();
        for (Region r : regions) {
            if (r.regionX < 0
                    || r.regionX >= MapFormat.REGIONS_PER_AXIS
                    || r.regionY < 0
                    || r.regionY >= MapFormat.REGIONS_PER_AXIS) {
                throw new IllegalArgumentException("Not a region: " + r.regionX + "_" + r.regionY);
            }
            if (!ids.add(MapFormat.regionId(r.regionX, r.regionY))) {
                throw new IllegalArgumentException(
                        "Two maps for region " + r.regionX + "_" + r.regionY);
            }
            minX = Math.min(minX, r.regionX);
            minY = Math.min(minY, r.regionY);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(TPK1);
        out.writeInt(regions.size());
        for (Region r : regions) {
            int id = MapFormat.regionId(r.regionX, r.regionY);
            byte[] objects = DatMaps.encodeObjects(r.map);
            byte[] tiles = DatMaps.encodeTerrain(r.map, false);
            out.writeInt(id);
            out.writeInt(id);
            out.writeInt(r.regionX - minX);
            out.writeInt(r.regionY - minY);
            out.writeByte(0);
            out.writeInt(objects.length);
            out.write(objects);
            out.writeInt(tiles.length + 1);
            out.write(tiles);
            out.writeByte(0); // revision 241 ends its terrain with one 0 byte after the tiles
        }
        out.flush();
        return bytes.toByteArray();
    }
}
