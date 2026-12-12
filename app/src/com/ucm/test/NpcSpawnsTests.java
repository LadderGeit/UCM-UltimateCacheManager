package com.ucm.test;

import com.ucm.toml.NpcSpawns;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Headless checks for the npc spawn reader and its edits - add, remove, snapshot/restore - without
 * touching a real cache.
 */
public final class NpcSpawnsTests {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("spawns");
        Path f = dir.resolve("48_54.json");
        Files.writeString(
                f,
                "[\n"
                        + "  {\"name\": \"Man\", \"id\": 1, \"x\": 3072, \"y\": 3456, \"z\": 0},\n"
                        + "  {\"name\": \"Woman\", \"id\": 2, \"x\": 3073, \"y\": 3456, \"z\": 0}\n"
                        + "]\n");

        NpcSpawns s = NpcSpawns.load(dir);
        check("reads two spawns", s.count() == 2);
        check("reads the name field", "Man".equals(s.all().get(0).name));

        // Add to an existing file.
        NpcSpawns.Spawn added = s.add(f, 3, "Guard", 3074, 3456, 0);
        check("add returns the new spawn", added != null);
        check("add grows the list", s.count() == 3);
        check(
                "added spawn carries its fields",
                added != null
                        && added.id == 3
                        && added.x == 3074
                        && added.y == 3456
                        && "Guard".equals(added.name));

        // Add creates a brand new file.
        Path g = dir.resolve("50_50.json");
        NpcSpawns.Spawn fresh = s.add(g, 4, "Bob", 3200, 3200, 0);
        check("add creates a new file", fresh != null && s.count() == 4);

        // Snapshot / restore round trip.
        Map<Path, String> snap = s.snapshot();
        s.remove(fresh);
        check("remove drops one", s.count() == 3);
        s.restore(snap);
        check("restore brings it back", s.count() == 4);

        // Save writes the new file, and a reload reads it back.
        s.save();
        NpcSpawns again = NpcSpawns.load(dir);
        check("save + reload keeps everything", again.count() == 4);

        // A clean remove keeps the list valid afterwards.
        NpcSpawns.Spawn first = again.all().get(0);
        again.remove(first);
        check("remove on the reloaded list works", again.count() == 3);

        // Paste's copy: every field but the position, written the way the original writes it.
        Path shops = dir.resolve("Shops.json");
        Files.writeString(
                shops,
                "[\n"
                        + "  {\n"
                        + "    \"npcName\": \"Shop keeper\",\n"
                        + "    \"id\": \"506\",\n"
                        + "    \"x\": \"3212\",\n"
                        + "    \"y\": \"3247\",\n"
                        + "    \"direction\": \"NORTH\",\n"
                        + "    \"walkRange\": 2,\n"
                        + "    \"world\": \"1\",\n"
                        + "    \"shopOptions\": {\"trade\": 3}\n"
                        + "  }\n"
                        + "]\n");
        NpcSpawns withShop = NpcSpawns.load(dir);
        NpcSpawns.Spawn keeper = null;
        for (NpcSpawns.Spawn sp : withShop.all()) {
            if (sp.id == 506) {
                keeper = sp;
            }
        }
        String entry = keeper == null ? null : withShop.entry(keeper);
        check(
                "entry gives the whole block",
                entry != null
                        && entry.startsWith("{")
                        && entry.endsWith("}")
                        && entry.contains("shopOptions"));
        NpcSpawns.Spawn copy = withShop.addCopy(g, entry, 506, 3300, 3301, 1);
        check(
                "addCopy puts it where it is told, on the plane it is told",
                copy != null && copy.x == 3300 && copy.y == 3301 && copy.z == 1);
        String copied = copy == null ? "" : withShop.entry(copy);
        check(
                "keeping the direction, walk range, world and shop",
                copy != null
                        && "NORTH".equals(withShop.field(copy, "direction"))
                        && "2".equals(withShop.field(copy, "walkRange"))
                        && "1".equals(withShop.field(copy, "world"))
                        && copied.contains("\"shopOptions\": {\"trade\": 3}"));
        check(
                "its numbers quoted as the original's were",
                copied.contains("\"x\": \"3300\"") && copied.contains("\"y\": \"3301\""));
        check(
                "the original is left as it was",
                entry != null && entry.equals(withShop.entry(keeper)));

        // Paste, drag it into place, paste the next: the drag stays. Appending used to reparse the
        // file from
        // its text without the drag, and every npc dragged in it went back to where it was put
        // down.
        withShop.moveTo(copy, 3310, 3320);
        NpcSpawns.Spawn next = withShop.addCopy(g, entry, 506, 3302, 3301, 1);
        check(
                "a pasted npc dragged into place stays there when the next one is pasted",
                next != null
                        && at(withShop, 506, 3310, 3320) == 1
                        && at(withShop, 506, 3300, 3301) == 0);
        NpcSpawns.Spawn moved = null;
        for (NpcSpawns.Spawn sp : withShop.all()) {
            if (sp.id == 506 && sp.x == 3310) {
                moved = sp;
            }
        }
        if (moved != null) {
            withShop.moveTo(moved, 3311, 3321);
        }
        withShop.add(g, 7, "Guard", 3303, 3301, 0);
        check(
                "and when a new npc is added",
                at(withShop, 506, 3311, 3321) == 1 && at(withShop, 506, 3310, 3320) == 0);
        check(
                "the dragged entry's text says where it was dragged, its other fields kept",
                moved != null
                        && withShop.snapshot().get(g).contains("\"x\": \"3311\"")
                        && withShop.snapshot().get(g).contains("\"y\": \"3321\""));

        System.out.println();
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static int at(NpcSpawns s, int id, int x, int y) {
        int n = 0;
        for (NpcSpawns.Spawn sp : s.all()) {
            if (sp.id == id && sp.x == x && sp.y == y) {
                n++;
            }
        }
        return n;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL  " + name);
        }
    }
}
