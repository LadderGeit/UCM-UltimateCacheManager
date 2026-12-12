package com.ucm.test;

import com.ucm.cache.PackedCache;
import com.ucm.toml.RegionToml;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks the reader that answers "did my edit actually get packed". Run with:
 *
 * <p>java -cp out com.ucm.test.PackedCacheTests path/to/cache/toml
 *
 * <p>The load-bearing assertion is that every location archive decodes to exactly the end of its
 * payload. Nothing else proves the decode is right: the coordinates are masked out of whatever bits
 * the reader happened to consume, so a wrong decode still yields plausible tiles on plausible
 * planes and a count in the right ballpark. Ending on the last byte is the only thing that cannot
 * happen by accident, and it is checked across every archive in the cache rather than one
 * hand-picked region.
 */
public final class PackedCacheTests {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        File tomlRoot = args.length > 0 ? new File(args[0]) : null;
        // Before anything that needs a cache, because these two do not.
        bzip2MatchesAKnownStream();
        theAreaTableYieldsRealIcons(tomlRoot);

        File dir = PackedCache.near(tomlRoot);
        if (dir == null) {
            System.out.println(
                    "  no packed cache beside " + tomlRoot + " - pass the toml root to check one");
            System.out.println(passed + " passed, " + failed + " failed");
            return;
        }
        PackedCache cache = PackedCache.open(dir);
        check("the cache opens", cache != null);

        theNameHashMatchesTheCaches();
        everyMapArchiveDecodesToItsLastByte(cache);
        aRegionsTomlMatchesWhatWasPacked(cache, tomlRoot);
        duplicateNamesAreReportedRatherThanHidden(cache);
        cache.close();

        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    /**
     * The hash is the cache's own, and getting it wrong resolves a name to nothing at all - which
     * reads as "your region is not in the cache".
     */
    private static void theNameHashMatchesTheCaches() {
        check(
                "l48_54 hashes to the value the cache stores",
                PackedCache.hash("l48_54") == -1153234610);
        check("m48_54 hashes to its own value", PackedCache.hash("m48_54") == -1124605459);
        check("the empty name hashes to zero", PackedCache.hash("") == 0);
    }

    /** The invariant that makes every other answer here trustworthy. */
    private static void everyMapArchiveDecodesToItsLastByte(PackedCache cache) throws Exception {
        Map<Integer, List<Integer>> names = cache.namesIn(PackedCache.MAPS);
        List<Integer> locationGroups = new ArrayList<>();
        for (int x = 0; x < 100; x++) {
            for (int y = 0; y < 256; y++) {
                List<Integer> found = names.get(PackedCache.hash("l" + x + "_" + y));
                if (found != null) {
                    locationGroups.addAll(found);
                }
            }
        }
        check("the cache names its map archives", locationGroups.size() > 100);

        int clean = 0;
        int dirty = 0;
        int unreadable = 0;
        int objects = 0;
        for (int group : locationGroups) {
            try {
                PackedCache.Locations at = cache.locations(group);
                if (at.clean) {
                    clean++;
                    objects += at.objects.size();
                } else {
                    dirty++;
                }
            } catch (Exception e) {
                unreadable++;
            }
        }
        System.out.println(
                "  scanned "
                        + locationGroups.size()
                        + " location archives: "
                        + clean
                        + " decoded to the last byte, "
                        + dirty
                        + " did not, "
                        + unreadable
                        + " could not be read, "
                        + objects
                        + " objects in total");
        check(
                "every location archive decodes to its last byte"
                        + (dirty == 0 ? "" : " - " + dirty + " did not"),
                dirty == 0);
        check("none of them fail to read", unreadable == 0);
        check("and they hold a plausible number of objects", objects > 10000);
    }

    /**
     * The question the tool exists to answer, asked of a region whose toml is the source the packer
     * read.
     */
    private static void aRegionsTomlMatchesWhatWasPacked(PackedCache cache, File tomlRoot)
            throws Exception {
        int checked = 0;
        int agreed = 0;
        List<String> disagreed = new ArrayList<>();
        for (String layer : new String[] {"1_patches"}) {
            File regions = new File(new File(tomlRoot, layer), "region");
            String[] names = regions.list();
            if (names == null) {
                continue;
            }
            java.util.Arrays.sort(names);
            for (String name : names) {
                if (checked >= 12) {
                    break;
                }
                File file = new File(new File(regions, name), "region.toml");
                String[] parts = name.split("_");
                if (!file.isFile() || parts.length != 2) {
                    continue;
                }
                int rx, ry;
                try {
                    rx = Integer.parseInt(parts[0]);
                    ry = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
                RegionToml region =
                        RegionToml.parse(
                                new String(
                                                Files.readAllBytes(file.toPath()),
                                                StandardCharsets.UTF_8)
                                        .replace("\r\n", "\n"));
                PackedCache.Report report = cache.verify(rx, ry, region);
                if (report.unreadable != null) {
                    continue;
                }
                checked++;
                if (report.matches()) {
                    agreed++;
                } else {
                    disagreed.add(
                            name
                                    + " ("
                                    + report.missing.size()
                                    + " missing, "
                                    + report.extra.size()
                                    + " extra)");
                }
            }
        }
        System.out.println(
                "  compared "
                        + checked
                        + " patched regions against the cache: "
                        + agreed
                        + " matched"
                        + (disagreed.isEmpty() ? "" : ", differing: " + disagreed));
        check("there were patched regions to compare", checked > 0);
        // Not "all of them match" - a region can legitimately be ahead of the
        // last pack, which is the very thing this tool is for reporting. What
        // has to hold is that the comparison runs and mostly agrees, because a
        // broken reader disagrees with everything.
        check(
                "most of them match what was packed"
                        + (disagreed.isEmpty() ? "" : " - " + disagreed),
                agreed * 2 >= checked);
    }

    /**
     * Two archives under one name is a state this cache gets into, and which one a client picks
     * then decides what the world looks like. The reader hands back all of them rather than the
     * first.
     */
    private static void duplicateNamesAreReportedRatherThanHidden(PackedCache cache)
            throws Exception {
        Map<Integer, List<Integer>> names = cache.namesIn(PackedCache.MAPS);
        int shared = 0;
        for (List<Integer> groups : names.values()) {
            if (groups.size() > 1) {
                shared++;
            }
        }
        System.out.println("  names carried by more than one archive: " + shared);
        check(
                "the reader keeps every archive a name resolves to",
                cache.groupsNamed(PackedCache.MAPS, "l48_54").size()
                        == names.getOrDefault(PackedCache.hash("l48_54"), List.of()).size());
        check(
                "a name nothing carries resolves to nothing",
                cache.groupsNamed(PackedCache.MAPS, "l999_999").isEmpty());
    }

    /**
     * The bzip2 decoder, against streams a real bzip2 produced.
     *
     * <p>Hand-written, because Java has no bzip2 and the app carries no dependencies - so nothing
     * but a fixed vector says whether it is right. A wrong Huffman table or a botched inverse BWT
     * still yields bytes; only comparing them to a stream somebody else compressed catches it.
     *
     * <p>Both cases are the header-less form the cache stores: {@code BZh1} is stripped, because
     * that is what the reader has to cope with.
     */
    private static void bzip2MatchesAKnownStream() {
        String plain = "The area table says which sprite an icon draws.";
        byte[] want = plain.getBytes(StandardCharsets.UTF_8);
        byte[] body =
                hex(
                        "314159265359579362410000049380400104003e65dca0200031"
                                + "4c989906460d40f4434d1a0a184f09c096851051c58df6afae953b86bea2"
                                + "bdf3665c991f17724538509057936241");
        try {
            check(
                    "a short stream decodes byte for byte",
                    java.util.Arrays.equals(
                            com.ucm.cache.Bzip2.decompress(body, want.length), want));
        } catch (Exception e) {
            check("a short stream decodes byte for byte - " + e, false);
        }

        // Long runs, a zero fill and every byte value: RLE1, RLE2 and a full
        // 256-symbol alphabet, none of which the sentence above exercises.
        byte[] mixed = new byte[300 + 6 + 64 + 256 * 3];
        int at = 0;
        for (int i = 0; i < 300; i++) {
            mixed[at++] = 'a';
        }
        for (int i = 0; i < 3; i++) {
            mixed[at++] = 'b';
            mixed[at++] = 'c';
        }
        at += 64;
        for (int i = 0; i < 3; i++) {
            for (int v = 0; v < 256; v++) {
                mixed[at++] = (byte) v;
            }
        }
        try {
            byte[] got = com.ucm.cache.Bzip2.decompress(hex(MIXED_STREAM), mixed.length);
            check(
                    "runs, a zero fill and all 256 values survive the round trip",
                    java.util.Arrays.equals(got, mixed));
        } catch (Exception e) {
            check("runs, a zero fill and all 256 values survive - " + e, false);
        }

        try {
            com.ucm.cache.Bzip2.decompress(hex("deadbeefdeadbeef"), 16);
            check("nonsense is refused rather than decoded", false);
        } catch (Exception e) {
            check("nonsense is refused rather than decoded", true);
        }
    }

    /** The second vector, as bzip2 wrote it. */
    private static final String MIXED_STREAM =
            "31415926535972090b960000967fffffffffffffffffffffffffffffffff"
                    + "ffffffffffffffffffffffffffffffffffb0016000efff55544130230000"
                    + "9809813000d32131300260023312300000004c0993099309e80000000260"
                    + "00098098260046980984cd024c0013000130000000000000000000000000"
                    + "000000000000000000000000000000012600098000980000000000000000"
                    + "0000000000000000000000000000000000000001110503e1020a1a0a0465"
                    + "1a46df22388ea3c8fa4090be57cc912469224a9324e94252952569625a97"
                    + "25e98262f9d324cd344d5364dd387d09ca749da227a9f3e94fd405054250"
                    + "d445154651d485254a42296854321298855354e7d4a7aa0a8beb54953551"
                    + "5555957561595695b7d8ae2baaf2beb02c2b12c6b22cab33ed7dcb3ad087"
                    + "51d170f070225051302120d69808c3ef7e0b52d6b62dab72deb82e2b92e6"
                    + "ba2eabb2eebc2f2bd2f6be2fabf2fec0302c1306c230ac33f161d886258a"
                    + "62d8c7e4c6b1cfcd8f64191649fa326ca3f56559665d987ec8a6659a66d9"
                    + "c6759e67da0685a268da4695a669da86a5aa6adac6b5ae6bdb06c5b26cdb"
                    + "46d5b66ddb87eedcb74ddb78deb7cdfb80e0b84e1b88e2b8ce3b90e4bf87"
                    + "29cb731cd739cf741fcba2e93a6ea3aafe9d675dd8765da76ddc775de77d"
                    + "fdbfc781febc2f13c6f23caf33ceff9e87a5ea7adffbd8f6b2b168a7b9ef"
                    + "7c1f117724538509072090b960";

    /**
     * The chain from an object's icon to its picture.
     *
     * <p>Four steps that each look fine in isolation - container, bzip2, group split, area
     * definition - and the only end-to-end proof is that a known icon lands on artwork of the size
     * the sprite meta claims. Area 21 is the altar's, the one that started this.
     */
    private static void theAreaTableYieldsRealIcons(File tomlRoot) {
        if (tomlRoot == null || !tomlRoot.isDirectory()) {
            System.out.println("  no toml root given - skipping the area table");
            return;
        }
        com.ucm.cache.AreaSprites areas = com.ucm.cache.AreaSprites.open(tomlRoot.toPath());
        check("the area table reads", areas.loaded());
        java.awt.image.BufferedImage altar = areas.icon(21);
        check("area 21 has artwork", altar != null);
        if (altar != null) {
            check(
                    "and it is the 15px icon the sprite meta describes",
                    altar.getWidth() == 15 && altar.getHeight() == 15);
        }
        int drawn = 0;
        for (int i = 0; i < 1100; i++) {
            if (areas.icon(i) != null) {
                drawn++;
            }
        }
        System.out.println("  areas resolving to artwork: " + drawn);
        check("most of the table resolves, not a handful", drawn > 300);
        check("an area past the end resolves to nothing", areas.icon(99999) == null);
    }

    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("  FAIL  " + what);
        }
    }
}
