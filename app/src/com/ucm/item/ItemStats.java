package com.ucm.item;

import com.ucm.drops.DropJson;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Equipment bonuses, read and written in the server's {@code item_info.json}.
 *
 * <p>Not in the cache, and deliberately so: the cache says what an item looks like, and the server
 * decides what wearing it does. A whip's 82 slash is nowhere in {@code 4151.toml} and never will
 * be. So this reaches out of the cache folder to the server's own data - {@code data/cache/toml} up
 * two and back down into {@code data/items} - which is the same derivation {@code
 * Settings.npcSpawns} already makes for spawns, with the same escape hatch when a server is laid
 * out differently.
 *
 * <h2>Writing somebody else's file</h2>
 *
 * <p>This is the one place the item editor writes outside the cache, so it is careful about how.
 * Edits go through {@link DropJson}, which keeps the original text and replaces only the span of
 * the value being changed - the same machinery the drop editor uses to avoid reformatting 712
 * hand-maintained files, and which {@code DropTests} holds to a byte-identical round trip. Changing
 * one bonus therefore produces a one-line diff rather than a 25,652-entry one.
 *
 * <p>A bonus set back to zero has its key removed rather than written as {@code 0}. That is the
 * file's own convention - it omits what does not apply - and it is not only tidiness: the file is
 * already 5.2MB, and spelling out every zero on every equipable item would multiply that several
 * times over.
 *
 * <h2>Cost</h2>
 *
 * <p>25,652 entries, of which 4,392 are equipment. Parsing takes about 270ms and the parse tree
 * about 50MB, so the tree is dropped as soon as the numbers are out of it and made again on the
 * rare occasion something is saved. What is kept is a few thousand small maps. Loaded on first use
 * rather than at startup, because most sessions never look at an equipable item.
 */
public final class ItemStats {

    /** One editable number, and where it belongs on screen. */
    public static final class Stat {
        public final String group;
        public final String key;
        public final String label;

        /** Requirements are plain levels; bonuses are deltas and carry a sign. */
        public final boolean level;

        Stat(String group, String key, String label, boolean level) {
            this.group = group;
            this.key = key;
            this.label = label;
            this.level = level;
        }
    }

    public static final List<String> GROUPS = List.of("Attack", "Defence", "Other", "Requires");

    /**
     * The rows every equipable item shows, set or not.
     *
     * <p>Exactly the keys {@code item_info.java} declares, and no others. The file contains
     * near-misses - {@code ranged_defence_bonus} beside the 1,799 uses of {@code
     * range_defence_bonus}, {@code magic_strength_bonus} beside {@code magic_damage_bonus}, and two
     * misspelt requirements. It would be easy to accept those too, and wrong: Gson binds these to
     * field names, so a key the server does not declare is silently ignored and the bonus never
     * applies in game. Reading one here would make this panel disagree with the server about what
     * an item does, which is the one thing it must not do. A mis-keyed bonus shows as the zero the
     * game gives it.
     */
    public static final List<Stat> ROWS =
            List.of(
                    new Stat("Attack", "stab_attack_bonus", "Stab", false),
                    new Stat("Attack", "slash_attack_bonus", "Slash", false),
                    new Stat("Attack", "crush_attack_bonus", "Crush", false),
                    new Stat("Attack", "magic_attack_bonus", "Magic", false),
                    new Stat("Attack", "range_attack_bonus", "Ranged", false),
                    new Stat("Defence", "stab_defence_bonus", "Stab", false),
                    new Stat("Defence", "slash_defence_bonus", "Slash", false),
                    new Stat("Defence", "crush_defence_bonus", "Crush", false),
                    new Stat("Defence", "magic_defence_bonus", "Magic", false),
                    new Stat("Defence", "range_defence_bonus", "Ranged", false),
                    new Stat("Other", "melee_strength_bonus", "Strength", false),
                    new Stat("Other", "ranged_strength_bonus", "Ranged strength", false),
                    new Stat("Other", "magic_damage_bonus", "Magic damage", false),
                    new Stat("Other", "prayer_bonus", "Prayer", false),
                    new Stat("Requires", "attack_level", "Attack", true),
                    new Stat("Requires", "strength_level", "Strength", true),
                    new Stat("Requires", "defence_level", "Defence", true),
                    new Stat("Requires", "ranged_level", "Ranged", true),
                    new Stat("Requires", "magic_level", "Magic", true),
                    new Stat("Requires", "prayer_level", "Prayer", true));

    /** Skills an item only rarely needs, so they are not standing rows. */
    private static final List<String> OTHER_SKILLS =
            List.of(
                    "hitpoints",
                    "agility",
                    "slayer",
                    "hunter",
                    "mining",
                    "fishing",
                    "thieving",
                    "runecrafting",
                    "herblore",
                    "crafting",
                    "fletching",
                    "construction",
                    "smithing",
                    "cooking",
                    "firemaking",
                    "woodcutting",
                    "farming");

    /**
     * The rows to draw for one item: the standing set, plus any other skill it actually requires.
     *
     * <p>All twenty-three skills as standing rows would bury the handful that matter under nineteen
     * empty ones. A crystal harpoon that needs 71 Fishing still has to be able to say so, so the
     * ones that are set are added on the end rather than being unreachable.
     */
    public static List<Stat> rowsFor(Stats stats) {
        List<Stat> out = new ArrayList<>(ROWS);
        if (stats == null) {
            return out;
        }
        for (String skill : OTHER_SKILLS) {
            String key = skill + "_level";
            if (stats.value(key) != null) {
                out.add(
                        new Stat(
                                "Requires",
                                key,
                                Character.toUpperCase(skill.charAt(0)) + skill.substring(1),
                                true));
            }
        }
        return out;
    }

    /** What one equipable item does when worn. */
    public static final class Stats {
        public final int slot;
        public final String weaponType;
        public final boolean twoHanded;
        public final Double weight;
        private final Map<String, Integer> values;

        Stats(
                int slot,
                String weaponType,
                boolean twoHanded,
                Double weight,
                Map<String, Integer> values) {
            this.slot = slot;
            this.weaponType = weaponType;
            this.twoHanded = twoHanded;
            this.weight = weight;
            this.values = values;
        }

        /** Null when the item does not set this key at all, which reads as zero. */
        public Integer value(String key) {
            return values.get(key);
        }

        public Set<String> keys() {
            return new LinkedHashSet<>(values.keySet());
        }
    }

    /** The equipment slot's name, by the id the server writes. */
    public static String slotName(int slot) {
        return EquipmentSlot.nameOf(slot);
    }

    private final Map<Integer, Stats> byId;
    private final File source;

    private ItemStats(Map<Integer, Stats> byId, File source) {
        this.byId = byId;
        this.source = source;
    }

    /** Null when this item is not equipment, or when the file was not found. */
    public Stats of(int id) {
        return byId.get(id);
    }

    public boolean available() {
        return !byId.isEmpty();
    }

    /** The file the numbers came from, for saying so in the interface. */
    public File source() {
        return source;
    }

    public int size() {
        return byId.size();
    }

    // --- loading -------------------------------------------------------------

    /**
     * Where the stats live for a given cache, or null when nothing plausible is there.
     *
     * <p>An explicit setting wins. Otherwise the server's own layout is tried, which is right for
     * the one it was written against and costs a single {@code isFile} when it is not.
     */
    public static File fileFor(File tomlRoot) {
        File configured = com.ucm.Settings.itemStats();
        if (configured != null && configured.isFile()) {
            return configured;
        }
        if (tomlRoot == null) {
            return null;
        }
        File cache = tomlRoot.getParentFile();
        File data = cache == null ? null : cache.getParentFile();
        if (data == null) {
            return null;
        }
        File guess = new File(new File(data, "items"), "item_info.json");
        return guess.isFile() ? guess : null;
    }

    /** Empty rather than null when there is nothing to read - callers just ask. */
    public static ItemStats read(File tomlRoot) {
        return readFrom(fileFor(tomlRoot));
    }

    /**
     * The same, from a named file rather than a derived one.
     *
     * <p>Separate so the reading can be tested without a whole server tree around it, and without
     * {@link com.ucm.Settings} deciding the answer.
     */
    public static ItemStats readFrom(File file) {
        if (file == null) {
            return new ItemStats(Map.of(), null);
        }
        try {
            DropJson json = DropJson.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            Map<Integer, Stats> out = new LinkedHashMap<>();
            for (DropJson.Node entry : json.root().elements()) {
                Integer id = json.intOf(entry.get("id"));
                Integer slot =
                        entry.get("equip_slot") == null
                                ? null
                                : json.intOf(entry.get("equip_slot"));
                if (id == null || slot == null) {
                    continue; // not equipment; nothing to show
                }
                out.put(id, statsOf(json, entry, slot));
            }
            return new ItemStats(out, file);
        } catch (Exception | StackOverflowError e) {
            // A missing or malformed file costs one card in the sidebar, not a
            // dialog: the editor's job is the cache, and this is somebody
            // else's file that it is only borrowing.
            return new ItemStats(Map.of(), null);
        }
    }

    private static Stats statsOf(DropJson json, DropJson.Node e, int slot) {
        Map<String, Integer> values = new LinkedHashMap<>();
        for (Stat stat : ROWS) {
            read(json, e, stat.key, values);
        }
        for (String skill : OTHER_SKILLS) {
            read(json, e, skill + "_level", values);
        }

        Double weight = null;
        if (e.get("weight") != null) {
            try {
                weight = Double.valueOf(json.textOf(e.get("weight")).trim());
            } catch (NumberFormatException ignored) {
                weight = null;
            }
        }
        String weaponType =
                e.get("weapon_type") == null ? null : json.stringOf(e.get("weapon_type"));
        boolean twoHanded =
                e.get("two_handed") != null
                        && "true".equals(json.textOf(e.get("two_handed")).trim());
        return new Stats(slot, weaponType, twoHanded, weight, values);
    }

    /** A zero in the file means what an absent key means, so neither is kept. */
    private static void read(
            DropJson json, DropJson.Node e, String key, Map<String, Integer> into) {
        DropJson.Node n = e.get(key);
        if (n == null) {
            return;
        }
        Integer v = json.intOf(n);
        if (v != null && v != 0) {
            into.put(key, v);
        }
    }

    // --- writing -------------------------------------------------------------

    /**
     * Applies changed numbers to one entry, leaving the rest of the file alone.
     *
     * <p>The file is parsed again to do it, rather than the parse tree being held open for a
     * session that will probably never save: 270ms once, against 50MB for as long as the editor is
     * up.
     *
     * @param changes json key to value; zero removes the key, which is how this file says "does not
     *     apply"
     * @return false when there is nothing to write to - no file, or an id the file has no equipment
     *     entry for. Inventing an entry would mean choosing a slot nobody asked for, so it is left
     *     to the server's own data to say what is equipment.
     */
    public static boolean write(File file, int id, Map<String, Integer> changes) {
        if (file == null || changes == null || changes.isEmpty()) {
            return false;
        }
        try {
            DropJson json = DropJson.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8));
            DropJson.Node entry = null;
            for (DropJson.Node candidate : json.root().elements()) {
                Integer got = json.intOf(candidate.get("id"));
                if (got != null && got == id && candidate.get("equip_slot") != null) {
                    // Deliberately no break. Fourteen ids appear twice in this
                    // file and Gson keeps the last one it reads, so the last is
                    // the entry the server is actually using.
                    entry = candidate;
                }
            }
            if (entry == null) {
                return false;
            }
            for (Map.Entry<String, Integer> change : changes.entrySet()) {
                Integer v = change.getValue();
                if (v == null || v == 0) {
                    json.removeMember(entry, change.getKey());
                } else {
                    json.putMember(entry, change.getKey(), String.valueOf(v));
                }
            }
            if (!json.isDirty()) {
                return true; // asked for exactly what was there
            }
            Files.writeString(file.toPath(), json.serialize(), StandardCharsets.UTF_8);
            return true;
        } catch (Exception | StackOverflowError e) {
            return false;
        }
    }
}
