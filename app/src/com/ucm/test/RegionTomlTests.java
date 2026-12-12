package com.ucm.test;

import com.ucm.toml.RegionToml;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Headless checks for the region map format. Run with:
 *
 * <p>java -cp out com.ucm.test.RegionTomlTests [path/to/region.toml]
 *
 * <p>The property that matters is that parse then serialize returns the file unchanged. A map
 * region is 20,000-odd tile sections, so a serializer that reorders keys or drops a blank line
 * makes every future map edit land as a whole-file diff nobody can review - which is exactly the
 * situation this format was introduced to escape.
 */
public final class RegionTomlTests {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        roundTripSynthetic();
        blockedFlagSemantics();
        clearingLastFlagRemovesOpcode();
        objectsSurvive();
        anObjectBlocksEveryTileItCovers();
        blockedFlagsFollowAnObject();
        aSharedTileKeepsItsFlag();
        aTileHoldsOneOfEachSingleSlot();
        pastingFloorKeepsTheGround();
        aMinimapIconStaysWithItsObject();
        anIconCanBelongToAnNpc();

        if (args.length > 0) {
            roundTripReal(Path.of(args[0]));
        } else {
            System.out.println("(no region.toml given - skipping the real-file round trip)");
        }

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void roundTripSynthetic() {
        String text =
                String.join(
                        "\n",
                        "[0_0_0]",
                        "height = 34",
                        "attr = [50]",
                        "attr_underlay = [129]",
                        "",
                        "[26_51_0]",
                        "height = 34",
                        "attr_underlay = [129]",
                        "attr_overlay = 33",
                        "overlay = 2",
                        "objects = [{ id = 13709, attributes = 88 }]",
                        "");
        check("synthetic round trip", text.equals(RegionToml.parse(text).serialize()));
    }

    private static void blockedFlagSemantics() {
        // attr 50 is settings 1, bit 0 set. attr 53 is settings 4, bit 0 clear -
        // the distinction that had us chasing the wrong tiles for an afternoon.
        RegionToml region = RegionToml.parse("[1_2_0]\nattr = [50]\n");
        check("attr 50 reads as blocked", region.blocked(1, 2, 0));

        region = RegionToml.parse("[1_2_0]\nattr = [53]\n");
        check("attr 53 reads as not blocked", !region.blocked(1, 2, 0));

        region = RegionToml.parse("[1_2_0]\nheight = 1\n");
        check("no attr reads as not blocked", !region.blocked(1, 2, 0));
    }

    private static void clearingLastFlagRemovesOpcode() {
        RegionToml region = RegionToml.parse("[3_4_0]\nheight = 7\nattr = [50]\n");
        region.setBlocked(3, 4, 0, false);
        check("clearing the only flag drops attr", !region.serialize().contains("attr ="));

        // Other settings bits must survive: 53 is settings 4, and clearing bit 0
        // from it should leave 4 rather than wiping the opcode.
        region = RegionToml.parse("[3_4_0]\nattr = [53]\n");
        region.setBlocked(3, 4, 0, true);
        check("setting blocked keeps other bits", region.serialize().contains("attr = [54]"));
        region.setBlocked(3, 4, 0, false);
        check("clearing blocked keeps other bits", region.serialize().contains("attr = [53]"));
    }

    /**
     * A 2x2 object covers four tiles, anchored south-west.
     *
     * <p>The anchor is the part worth pinning. A loc is filed against one tile and the other three
     * are implied, so getting the direction wrong blocks a square the object is not on and leaves
     * one it is - which looks done and is not.
     */
    private static void anObjectBlocksEveryTileItCovers() {
        java.util.List<int[]> four = com.ucm.toml.Blocking.footprint(2, 2, 10, 20, 64);
        check("a 2x2 covers four tiles", four.size() == 4);
        check("anchored on its own tile", com.ucm.toml.Blocking.covers(four, 10, 20));
        check("reaching east", com.ucm.toml.Blocking.covers(four, 11, 20));
        check("and north", com.ucm.toml.Blocking.covers(four, 10, 21));
        check("and the corner between", com.ucm.toml.Blocking.covers(four, 11, 21));
        check(
                "and nothing south or west",
                !com.ucm.toml.Blocking.covers(four, 9, 20)
                        && !com.ucm.toml.Blocking.covers(four, 10, 19));

        check(
                "a 1x1 covers itself alone",
                com.ucm.toml.Blocking.footprint(1, 1, 0, 0, 64).size() == 1);
        // An object whose definition has not loaded still has to block the tile
        // it is standing on rather than nothing at all.
        check(
                "a size below one is read as one",
                com.ucm.toml.Blocking.footprint(0, 0, 5, 5, 64).size() == 1);
        check(
                "the region's edge clips the rest",
                com.ucm.toml.Blocking.footprint(3, 3, 63, 63, 64).size() == 1);
    }

    /**
     * Moving a blocked object takes its flags with it, and only its flags.
     *
     * <p>Three things have to hold at once and the third is the one that bites: the destination
     * gains the flags, the origin loses them, and an object that was never blocked does not
     * silently block four tiles on arrival. The flag is map data rather than something an object
     * owns, so inventing one is as wrong as dropping one.
     */
    private static void blockedFlagsFollowAnObject() {
        RegionToml region = blankRegion();
        for (int x = 10; x < 12; x++) {
            for (int y = 20; y < 22; y++) {
                region.setBlocked(x, y, 0, true);
            }
        }
        boolean moved = com.ucm.toml.Blocking.moveWith(region, 2, 2, 10, 20, 0, 30, 40, 0, 64);
        check("the move reports that it carried flags", moved);
        check(
                "the destination is blocked",
                region.blocked(30, 40, 0)
                        && region.blocked(31, 40, 0)
                        && region.blocked(30, 41, 0)
                        && region.blocked(31, 41, 0));
        check(
                "the tiles it stood on are clear",
                !region.blocked(10, 20, 0)
                        && !region.blocked(11, 20, 0)
                        && !region.blocked(10, 21, 0)
                        && !region.blocked(11, 21, 0));

        // A nudge of one square: the shared column must not be cleared on the
        // way past, or the object spends a moment standing on walkable ground.
        RegionToml nudge = blankRegion();
        for (int y = 20; y < 22; y++) {
            nudge.setBlocked(5, y, 0, true);
            nudge.setBlocked(6, y, 0, true);
        }
        com.ucm.toml.Blocking.moveWith(nudge, 2, 2, 5, 20, 0, 6, 20, 0, 64);
        check(
                "a one-square nudge keeps the overlap blocked",
                nudge.blocked(6, 20, 0) && nudge.blocked(6, 21, 0));
        check("and blocks the new column", nudge.blocked(7, 20, 0) && nudge.blocked(7, 21, 0));
        check("and clears the one it left", !nudge.blocked(5, 20, 0) && !nudge.blocked(5, 21, 0));

        // An unblocked object stays unblocked. This is the one that would be
        // noticed weeks later, as walls nobody placed.
        RegionToml quiet = blankRegion();
        boolean carried = com.ucm.toml.Blocking.moveWith(quiet, 2, 2, 1, 1, 0, 40, 40, 0, 64);
        check("an unblocked object carries nothing", !carried);
        check(
                "and blocks nothing where it lands",
                !quiet.blocked(40, 40, 0) && !quiet.blocked(41, 41, 0));

        // Across planes the origin clears even where the footprints overlap,
        // because they are different tiles.
        RegionToml storey = blankRegion();
        storey.setBlocked(8, 8, 0, true);
        com.ucm.toml.Blocking.moveWith(storey, 1, 1, 8, 8, 0, 8, 8, 1, 64);
        check("moving up a plane clears the old one", !storey.blocked(8, 8, 0));
        check("and blocks the new one", storey.blocked(8, 8, 1));
    }

    /** An empty region to set flags on. A text block, so the newline is a newline. */
    private static RegionToml blankRegion() {
        return RegionToml.parse(
                """
                [0_0_0]
                height = 0
                """);
    }

    /**
     * Moving one of two objects off a shared tile leaves the flag behind.
     *
     * <p>A wall through a tree's canopy, a stall against a fence: both objects may be why a square
     * was blocked, and nothing records which. Clearing it because one of them left takes the
     * other's collision with it and leaves a hole that is invisible until somebody walks through
     * it.
     *
     * <p>The exclusive tiles still clear, which is the half that makes this worth having rather
     * than just switching the behaviour off.
     */
    private static void aSharedTileKeepsItsFlag() {
        RegionToml region = blankRegion();
        for (int x = 10; x < 12; x++) {
            for (int y = 20; y < 22; y++) {
                region.setBlocked(x, y, 0, true);
            }
        }
        // Something else stands on the eastern column of that 2x2.
        com.ucm.toml.Blocking.Coverage other =
                (x, y, z) -> z == 0 && x == 11 && (y == 20 || y == 21);

        com.ucm.toml.Blocking.moveWith(region, 2, 2, 10, 20, 0, 40, 40, 0, 64, other);
        check(
                "a tile another object stands on keeps its flag",
                region.blocked(11, 20, 0) && region.blocked(11, 21, 0));
        check(
                "the tiles only this object held are cleared",
                !region.blocked(10, 20, 0) && !region.blocked(10, 21, 0));
        check(
                "and the destination is blocked",
                region.blocked(40, 40, 0)
                        && region.blocked(41, 40, 0)
                        && region.blocked(40, 41, 0)
                        && region.blocked(41, 41, 0));

        // Nothing else anywhere: the whole origin clears, as it did before.
        RegionToml alone = blankRegion();
        alone.setBlocked(3, 3, 0, true);
        com.ucm.toml.Blocking.moveWith(alone, 1, 1, 3, 3, 0, 9, 9, 0, 64, (x, y, z) -> false);
        check("with nothing else there the origin still clears", !alone.blocked(3, 3, 0));

        // A check that answers for a different plane must not hold the flag.
        RegionToml upstairs = blankRegion();
        upstairs.setBlocked(4, 4, 0, true);
        com.ucm.toml.Blocking.moveWith(upstairs, 1, 1, 4, 4, 0, 9, 9, 0, 64, (x, y, z) -> z == 1);
        check("coverage on another plane does not hold this one", !upstairs.blocked(4, 4, 0));
    }

    /**
     * Two of anything single-slotted is a region the client cannot open.
     *
     * <p>A tile has one wall, one wall decoration and one ground decoration. Nine tiles at home
     * ended up with two ground decorations each, and the result was not an ugly map - it was a
     * client that asserted during map loading and died on login, with a stack trace naming none of
     * it. Everything else about that file was valid: ids existed, types had models, terrain encoded
     * and round-tripped. This rule is the only thing that called it wrong, so it is the one worth
     * holding on to.
     */
    private static void aTileHoldsOneOfEachSingleSlot() {
        check(
                "walls are one to a tile",
                com.ucm.toml.TileSlots.slotOf(0) == com.ucm.toml.TileSlots.Slot.WALL
                        && com.ucm.toml.TileSlots.slotOf(3) == com.ucm.toml.TileSlots.Slot.WALL);
        check(
                "so are wall decorations",
                com.ucm.toml.TileSlots.slotOf(4) == com.ucm.toml.TileSlots.Slot.WALL_DECORATION
                        && com.ucm.toml.TileSlots.slotOf(8)
                                == com.ucm.toml.TileSlots.Slot.WALL_DECORATION);
        check(
                "and ground decorations",
                com.ucm.toml.TileSlots.slotOf(22) == com.ucm.toml.TileSlots.Slot.GROUND_DECORATION);
        check(
                "scenery is not, which is why it stacks",
                !com.ucm.toml.TileSlots.slotOf(10).single()
                        && !com.ucm.toml.TileSlots.slotOf(11).single());

        // Two ground decorations on one tile - the shape of the real failure.
        RegionToml region = blankRegion();
        RegionToml.Tile tile = region.tile(5, 6, 0);
        tile.objects.add(loc(6817, 88));
        check(
                "one ground decoration is fine",
                com.ucm.toml.TileSlots.clashes(region, 64, 4).isEmpty());
        check("a second one would clash", com.ucm.toml.TileSlots.wouldClash(tile, 22));
        check(
                "but scenery on the same tile would not",
                !com.ucm.toml.TileSlots.wouldClash(tile, 10));

        tile.objects.add(loc(13709, 88));
        java.util.List<com.ucm.toml.TileSlots.Clash> found =
                com.ucm.toml.TileSlots.clashes(region, 64, 4);
        check("two ground decorations are reported", found.size() == 1);
        check(
                "with the tile that carries them",
                found.get(0).x == 5 && found.get(0).y == 6 && found.get(0).plane == 0);
        check("and both ids", found.get(0).ids.contains(6817) && found.get(0).ids.contains(13709));

        // Scenery stacking must not be reported, or the warning cries wolf on
        // every ordinary map.
        RegionToml stacked = blankRegion();
        RegionToml.Tile many = stacked.tile(1, 1, 0);
        many.objects.add(loc(100, 40));
        many.objects.add(loc(101, 40));
        many.objects.add(loc(102, 44));
        check(
                "stacked scenery is not a clash",
                com.ucm.toml.TileSlots.clashes(stacked, 64, 4).isEmpty());
    }

    /** A loc with the given id and attributes byte (type above, rotation below). */
    private static RegionToml.Loc loc(int id, int attributes) {
        return new RegionToml.Loc(id, attributes);
    }

    /**
     * Pasting a floor changes the paint, not the ground.
     *
     * <p>Copying a patch of floor asks for its underlay, overlay and shape. Height came along with
     * it, so a texture lifted from level ground carved a step into whatever slope it was dropped on
     * - and undoing that by hand means remembering what the height used to be.
     */
    private static void pastingFloorKeepsTheGround() {
        RegionToml.Tile hillside = new RegionToml.Tile();
        hillside.height = 40;
        hillside.attrUnderlay = 1;
        hillside.overlay = 2;
        hillside.attrOverlay = 3;
        hillside.attr = 50;

        RegionToml.Tile copied = new RegionToml.Tile();
        copied.height = 12;
        copied.attrUnderlay = 106;
        copied.overlay = 10;
        copied.attrOverlay = 2;
        copied.attr = 53;

        RegionToml.pasteFloor(hillside, copied);
        check("the slope keeps its own height", hillside.height == 40);
        check("the underlay comes across", hillside.attrUnderlay == 106);
        check("so does the overlay", hillside.overlay == 10);
        check("and its shape", hillside.attrOverlay == 2);
        check("and the settings byte", hillside.attr == 53);

        // A tile the file never described has no height to keep, and leaving it
        // unset is a hole rather than "unchanged".
        RegionToml.Tile fresh = new RegionToml.Tile();
        RegionToml.pasteFloor(fresh, copied);
        check(
                "a tile with no height takes the copied one",
                fresh.height != null && fresh.height == 12);

        // A height of zero is a height, not a missing one.
        RegionToml.Tile atSeaLevel = new RegionToml.Tile();
        atSeaLevel.height = 0;
        RegionToml.pasteFloor(atSeaLevel, copied);
        check(
                "zero counts as a height and is kept",
                atSeaLevel.height != null && atSeaLevel.height == 0);

        RegionToml.pasteFloor(null, copied);
        RegionToml.pasteFloor(fresh, null);
        check("nulls are ignored rather than thrown", true);
    }

    /**
     * A linked minimap icon is found when it drifts, and follows when it moves.
     *
     * <p>An icon is not the thing it marks. The altar is object 409 with no icon at all; the prayer
     * symbol is object 2752 standing beside it. Nothing in the region file relates them, so moving
     * the altar leaves the icon behind - in this cache it ended up six tiles adrift, pointing at
     * empty paving.
     *
     * <p>An owner is not always an object either. A slayer symbol belongs to the slayer master
     * under it, and a master is an npc spawn in a different file, so the owner carries a kind and
     * the caller supplies the lookup.
     */
    private static void aMinimapIconStaysWithItsObject() {
        RegionToml region = blankRegion();
        region.tile(10, 10, 0).objects.add(loc(409, 40)); // the altar
        region.tile(11, 10, 0).objects.add(loc(2752, 90)); // its icon, beside it

        com.ucm.toml.MapIcons icons = com.ucm.toml.MapIcons.read(null);
        com.ucm.toml.MapIcons.Locator objects =
                (owner, nx, ny, z) ->
                        com.ucm.toml.MapIcons.placementOf(region, owner.id, nx, ny, z, 64);

        check("nothing is linked to begin with", icons.ownerOf(2752) == null);
        check(
                "and nothing is reported",
                icons.strays(region, 64, RegionToml.PLANES, objects).isEmpty());

        com.ucm.toml.MapIcons.Owner altar =
                new com.ucm.toml.MapIcons.Owner(com.ucm.toml.MapIcons.Kind.OBJECT, 409);
        icons.link(2752, altar);
        check("the link reads back", altar.equals(icons.ownerOf(2752)));
        check(
                "an icon beside its object is not adrift",
                icons.strays(region, 64, RegionToml.PLANES, objects).isEmpty());

        // The altar moves and the icon does not - the original failure.
        region.peek(10, 10, 0).objects.clear();
        region.tile(30, 30, 0).objects.add(loc(409, 40));
        java.util.List<com.ucm.toml.MapIcons.Stray> adrift =
                icons.strays(region, 64, RegionToml.PLANES, objects);
        check("an icon left behind is reported", adrift.size() == 1);
        check("with the icon's own tile", adrift.get(0).x == 11 && adrift.get(0).y == 10);
        check(
                "and where its object went",
                !adrift.get(0).ownerMissing() && adrift.get(0).ownerAt[0] == 30);

        // Companions are what a move takes along.
        RegionToml together = blankRegion();
        together.tile(20, 20, 0).objects.add(loc(409, 40));
        together.tile(21, 20, 0).objects.add(loc(2752, 90));
        check(
                "the icon counts as standing with its object",
                icons.companionsOf(together, altar, 20, 20, 0, 64).size() == 1);
        check(
                "an unrelated object collects nothing",
                icons.companionsOf(
                                together,
                                new com.ucm.toml.MapIcons.Owner(
                                        com.ucm.toml.MapIcons.Kind.OBJECT, 1234),
                                20,
                                20,
                                0,
                                64)
                        .isEmpty());

        // One that already wandered off is not dragged along by a later move.
        RegionToml apart = blankRegion();
        apart.tile(20, 20, 0).objects.add(loc(409, 40));
        apart.tile(40, 40, 0).objects.add(loc(2752, 90));
        check(
                "an icon already adrift is left where it is",
                icons.companionsOf(apart, altar, 20, 20, 0, 64).isEmpty());

        icons.unlink(2752);
        check("unlinking forgets it", icons.ownerOf(2752) == null);
    }

    /**
     * An icon can belong to an npc, and the two kinds do not collide.
     *
     * <p>A slayer symbol belongs to the slayer master standing under it. The master is a spawn in
     * the server's own json rather than an object on a tile, so the owner carries which kind it is
     * and the caller does the looking - the same reason {@code Blocking} is handed its coverage
     * check.
     *
     * <p>The last check is the one that matters: object 46 and npc 46 are different owners. Storing
     * a bare id would have made them the same.
     */
    private static void anIconCanBelongToAnNpc() {
        RegionToml region = blankRegion();
        region.tile(5, 5, 0).objects.add(loc(2761, 90)); // a slayer symbol

        com.ucm.toml.MapIcons icons = com.ucm.toml.MapIcons.read(null);
        com.ucm.toml.MapIcons.Owner master =
                new com.ucm.toml.MapIcons.Owner(com.ucm.toml.MapIcons.Kind.NPC, 8623);
        icons.link(2761, master);
        check("an npc owner reads back", master.equals(icons.ownerOf(2761)));

        // The master is standing right there.
        com.ucm.toml.MapIcons.Locator near =
                (owner, nx, ny, z) ->
                        owner.kind == com.ucm.toml.MapIcons.Kind.NPC && owner.id == 8623
                                ? new int[] {5, 6}
                                : null;
        check(
                "an icon by its npc is not adrift",
                icons.strays(region, 64, RegionToml.PLANES, near).isEmpty());

        // The master is across the region.
        com.ucm.toml.MapIcons.Locator far = (owner, nx, ny, z) -> new int[] {40, 40};
        java.util.List<com.ucm.toml.MapIcons.Stray> adrift =
                icons.strays(region, 64, RegionToml.PLANES, far);
        check("an icon away from its npc is reported", adrift.size() == 1);
        check(
                "and names the npc",
                adrift.get(0).owner.kind == com.ucm.toml.MapIcons.Kind.NPC
                        && adrift.get(0).owner.id == 8623);

        // The npc is not in this region at all.
        com.ucm.toml.MapIcons.Locator absent = (owner, nx, ny, z) -> null;
        check(
                "a missing npc reads as missing",
                icons.strays(region, 64, RegionToml.PLANES, absent).get(0).ownerMissing());

        check(
                "an object and an npc with the same id are different owners",
                !new com.ucm.toml.MapIcons.Owner(com.ucm.toml.MapIcons.Kind.OBJECT, 46)
                        .equals(
                                new com.ucm.toml.MapIcons.Owner(
                                        com.ucm.toml.MapIcons.Kind.NPC, 46)));
    }

    private static void objectsSurvive() {
        String text =
                "[5_6_0]\nobjects = [{ id = 1, attributes = 88 }, { id = 4000, attributes = 3 }]\n";
        RegionToml region = RegionToml.parse(text);
        RegionToml.Tile tile = region.peek(5, 6, 0);
        check("both objects parsed", tile != null && tile.objects.size() == 2);
        check("second object id", tile.objects.get(1).id == 4000);
        check("object type decoded", tile.objects.get(0).type() == 22);
        check("objects round trip", text.equals(region.serialize()));
    }

    private static void roundTripReal(Path path) throws Exception {
        if (!Files.isRegularFile(path)) {
            System.out.println("(no file at " + path + " - skipping)");
            return;
        }
        String text = Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        RegionToml region = RegionToml.parse(text);
        String back = region.serialize();

        check("real region round trips byte for byte", text.equals(back));
        if (!text.equals(back)) {
            int at = 0;
            while (at < text.length() && at < back.length() && text.charAt(at) == back.charAt(at)) {
                at++;
            }
            System.out.println("    first difference at char " + at);
            System.out.println("    expected: " + snippet(text, at));
            System.out.println("    actual:   " + snippet(back, at));
        }

        List<int[]> blocked = region.blockedTiles();
        System.out.println(
                "    " + blocked.size() + " blocked tiles across " + RegionToml.PLANES + " planes");
    }

    private static String snippet(String text, int at) {
        int from = Math.max(0, at - 30);
        int to = Math.min(text.length(), at + 30);
        return text.substring(from, to).replace("\n", "\\n");
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok   " + what);
        } else {
            failed++;
            System.out.println("  FAIL " + what);
        }
    }
}
