package com.ucm.drops;

import java.util.ArrayList;
import java.util.List;

/**
 * One NPC's drop file, as rows you can show and edit.
 *
 * <p>Sits on {@link DropJson}, so every edit is a span replacement and the comments naming the
 * items survive.
 *
 * <p><b>The rates are the point.</b> Editing this JSON by hand tells you a weight; it does not tell
 * you that an abyssal whip is 0.9% and a dagger is 0.02%. The numbers here follow {@code
 * LootTable.rollItems} exactly:
 *
 * <ul>
 *   <li>one table is chosen, weighted by table weight over the sum of them;
 *   <li>one item is then chosen inside it, weighted the same way;
 *   <li>so a weighted item is {@code (table / totalTables) * (item / totalItems)};
 *   <li>a <b>weight-0 item is not dead</b> - the roll adds it and carries on, so it drops whenever
 *       its table is chosen. Its chance is the table's;
 *   <li>guaranteed drops are 100%, and are rolled separately from the tables.
 * </ul>
 */
public final class DropTable {

    private static final int PERCENT = 100, TENTHS = 10, THOUSAND = 1_000, MILLION = 1_000_000;

    /** A boosted account's rates are multiplied by this, as the server does. */
    private static final double BOOSTED = 0.95;

    /** The server skips the halving for the npc named this, and for the npc with this id. */
    private static final String EXEMPT_NAME = "nex";

    private static final int EXEMPT_NPC = 319;

    /** What a row is. The header rows are context, not drops. */
    public enum RowType {
        GUARANTEED_HEADER,
        TABLE_HEADER,
        ITEM
    }

    public static final class Row {
        public final RowType type;

        /** Indent depth, for the tree look. */
        public final int depth;

        /** Table name for a header; item name from the trailing comment otherwise. */
        public final String label;

        public final DropJson.Node node;

        /** Null on header rows. */
        public final DropJson.Node id, min, max, weight;

        /** The item id as a value, for looking up its name and icon. Null on headers. */
        public Integer itemId;

        /** The trailing comment, which is usually the item's name. May be null. */
        public String comment;

        /** 0..1. Header rows carry the table's own share. */
        public final double chance;

        public final String broadcast;

        /** True when this item always drops with its table - a weight of 0. */
        public final boolean alwaysWithTable;

        /**
         * The rate as it reaches the server: the integer written to newDrops.
         *
         * <p>The in-game rate is derived from this rounded value, not from {@link #chance}, because
         * that is what {@code getPotentialDrops} reads.
         */
        public int rounded = 1;

        Row(
                RowType type,
                int depth,
                String label,
                DropJson.Node node,
                DropJson.Node id,
                DropJson.Node min,
                DropJson.Node max,
                DropJson.Node weight,
                double chance,
                String broadcast,
                boolean alwaysWithTable) {
            this.type = type;
            this.depth = depth;
            this.label = label;
            this.node = node;
            this.id = id;
            this.min = min;
            this.max = max;
            this.weight = weight;
            this.chance = chance;
            this.broadcast = broadcast;
            this.alwaysWithTable = alwaysWithTable;
        }
    }

    private final DropJson json;
    private final String name;

    public DropTable(String name, String text) {
        this.name = name;
        this.json = DropJson.parse(text);
    }

    public String name() {
        return name;
    }

    public DropJson json() {
        return json;
    }

    public boolean isDirty() {
        return json.isDirty();
    }

    public String serialize() {
        return json.serialize();
    }

    /**
     * What a table file is about.
     *
     * <p>The body is identical either way - {@code guaranteed}, {@code tables}, weights, the lot -
     * so everything below this line is shared. Only the key naming what the file applies to
     * differs, and with it the handful of npc-only extras the editor offers.
     *
     * <p>Named Subject rather than Kind because {@link DropJson.Kind} is the node type and the two
     * would read as the same thing.
     */
    public enum Subject {
        NPC("ids"),
        BOX("boxes");

        /** The member naming what the entry applies to. */
        public final String key;

        Subject(String key) {
            this.key = key;
        }
    }

    /**
     * Read from the file rather than passed in, so opening one just works.
     *
     * <p>A file with no entries at all reads as NPC, which is the harmless answer: an empty table
     * has nothing to key either way.
     */
    public Subject subject() {
        for (DropJson.Node entry : json.root().elements()) {
            if (entry.get(Subject.BOX.key) != null) return Subject.BOX;
        }
        return Subject.NPC;
    }

    /**
     * What this file applies to, as text: npc ids, or mystery box names.
     *
     * <p>Text for both because a box is named by its enum constant ({@code GWD_MBOX}) and an npc by
     * a number, and every caller that shows these wants to print them.
     */
    public List<String> keys() {
        Subject subject = subject();
        List<String> out = new ArrayList<>();
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node arr = entry.get(subject.key);
            if (arr == null) continue;
            for (DropJson.Node n : arr.elements()) {
                String v = subject == Subject.BOX ? json.stringOf(n) : json.textOf(n);
                if (v != null && !v.isBlank()) out.add(v);
            }
        }
        return out;
    }

    /**
     * The item this file's box <em>is</em>, when the file says so.
     *
     * <p>Optional, and only ever used to show the thing in the header. The server's loader builds a
     * {@code LootTable} and ignores members it has no field for, so carrying it costs nothing
     * there.
     *
     * <p>Deliberately not derived from the box name. This cache has two items called "Advanced
     * donator mystery box" (30447 and 30462) and two called "Donator mystery box" (30444 and
     * 30461); the enum picks one of each, and a name lookup would have no way to tell which - it
     * would just silently draw the wrong box.
     */
    public Integer itemId() {
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node n = entry.get("item");
            if (n != null) return json.intOf(n);
        }
        return null;
    }

    /** The NPC ids this file applies to, across all its entries. */
    public List<Integer> npcIds() {
        List<Integer> ids = new ArrayList<>();
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node arr = entry.get("ids");
            if (arr == null) continue;
            for (DropJson.Node n : arr.elements()) {
                Integer v = json.intOf(n);
                if (v != null) ids.add(v);
            }
        }
        return ids;
    }

    // --- structural edits ----------------------------------------------------

    /**
     * The array a row lives in, so it can be removed or moved within it.
     *
     * <p>Found by looking rather than remembered, because the rows are rebuilt from scratch after
     * every edit and a stored parent would go stale.
     */
    public DropJson.Node containerOf(Row row) {
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node g = entry.get("guaranteed");
            if (g != null && g.elements().contains(row.node)) return g;
            DropJson.Node found = findIn(entry.get("tables"), row.node);
            if (found != null) return found;
        }
        return null;
    }

    private DropJson.Node findIn(DropJson.Node tables, DropJson.Node target) {
        if (tables == null) return null;
        if (tables.elements().contains(target)) return tables;
        for (DropJson.Node t : tables.elements()) {
            DropJson.Node items = t.get("items");
            if (items != null && items.elements().contains(target)) return items;
            DropJson.Node deeper = findIn(t.get("tables"), target);
            if (deeper != null) return deeper;
        }
        return null;
    }

    /** The first entry in the file - the one edits are made against. */
    public DropJson.Node firstEntry() {
        return json.root().elements().isEmpty() ? null : json.root().elements().get(0);
    }

    public boolean hasGuaranteed() {
        DropJson.Node entry = firstEntry();
        return entry != null && entry.has("guaranteed");
    }

    /**
     * The guaranteed list, creating the key if the file has none.
     *
     * <p>Most tables have no {@code guaranteed} at all - 327 of 712 do - so adding one has to be
     * able to introduce the key, not just append to it.
     */
    public DropJson.Node guaranteedList(boolean createIfMissing) {
        DropJson.Node entry = firstEntry();
        if (entry == null) return null;
        DropJson.Node list = entry.get("guaranteed");
        if (list != null || !createIfMissing) return list;
        json.putMember(entry, "guaranteed", "[]");
        return null; // caller must rebase; the new node does not exist yet
    }

    /**
     * The table list, creating the key if the file has none.
     *
     * <p>The same two-pass shape as {@link #guaranteedList}: a file whose only content is a
     * guaranteed section has no {@code tables} key at all, and adding the first table has to be
     * able to introduce it.
     */
    public DropJson.Node tableList(boolean createIfMissing) {
        DropJson.Node entry = firstEntry();
        if (entry == null) return null;
        DropJson.Node list = entry.get("tables");
        if (list != null || !createIfMissing) return list;
        json.putMember(entry, "tables", "[]");
        return null; // caller must rebase; the new node does not exist yet
    }

    public void removeGuaranteed() {
        DropJson.Node entry = firstEntry();
        if (entry != null) json.removeMember(entry, "guaranteed");
    }

    /** A new item line, written the way the files already write them. */
    public static String newItemText(int id, int min, int max, int weight, String comment) {
        String text =
                String.format(
                        "{ \"id\": %d, \"min\": %d, \"max\": %d, \"weight\": %d }",
                        id, min, max, weight);
        return comment == null || comment.isEmpty() ? text : text + " //" + comment;
    }

    // --- the drop viewer's copy ----------------------------------------------

    /**
     * The flattened list the in-game drop viewer reads.
     *
     * <p>The viewer does not read these tables. It reads {@code npcs/drops/newDrops/<npcId>.json} -
     * a precomputed, weightless copy with one {@code dropRate} per drop - produced by {@code
     * LootTable.calculateAndSave}. Nothing in the server calls that, so the copies have been frozen
     * since they were generated in bulk and every table change since has been invisible in game.
     *
     * <p>This reproduces that method: guaranteed drops at rate 1, then every item at {@code ceil(1
     * / (tableShare * itemShare))}, in the same order, with the same fields. It deliberately does
     * <em>not</em> reproduce one thing - see {@link #viewerRate}.
     */
    public String viewerJson() {
        List<Integer> ids = npcIds();
        return viewerJsonFor(ids.isEmpty() ? -1 : ids.get(0), List.of(this));
    }

    /**
     * The viewer copy for one NPC, across every table that names it.
     *
     * <p>An NPC can be named by several entries and several files - 43 ids in the eco set are - and
     * {@code npc_drops} merges them with {@code LootTable.combine}, which concatenates the table
     * lists into one. {@code calculateAndSave} then divides by the sum of <em>all</em> those table
     * weights.
     *
     * <p>So the merge cannot be done by joining two finished outputs: each half would keep rates
     * worked out against its own total, and every rate would be too generous. The weights have to
     * be summed across the union first, which is what this does.
     */
    public static String viewerJsonFor(int npcId, List<DropTable> sources) {
        List<DropTable> owners = new ArrayList<>();
        List<DropJson.Node> entries = new ArrayList<>();
        for (DropTable source : sources) {
            for (DropJson.Node entry : source.json.root().elements()) {
                if (!source.applies(entry, npcId)) continue;
                DropJson.Node tables = entry.get("tables");
                if (tables == null || tables.elements().isEmpty()) continue;
                owners.add(source);
                entries.add(entry);
            }
        }

        int totalTableWeights = 0;
        for (int i = 0; i < entries.size(); i++) {
            DropTable owner = owners.get(i);
            for (DropJson.Node t : entries.get(i).get("tables").elements()) {
                Integer w = owner.json.intOf(t.get("weight"));
                totalTableWeights += w == null ? 0 : w;
            }
        }

        StringBuilder sb = new StringBuilder("[\n");
        Emitter out = new Emitter(sb);
        for (int i = 0; i < entries.size(); i++) {
            DropTable owner = owners.get(i);
            DropJson.Node guaranteed = entries.get(i).get("guaranteed");
            if (guaranteed == null) continue;
            for (DropJson.Node g : guaranteed.elements()) out.write(owner, g, 1);
        }
        for (int i = 0; i < entries.size(); i++) {
            DropTable owner = owners.get(i);
            for (DropJson.Node t : entries.get(i).get("tables").elements()) {
                DropJson.Node items = t.get("items");
                if (items == null) continue;
                Integer w = owner.json.intOf(t.get("weight"));
                // The server's arithmetic in the server's types. float, not
                // double: they disagree by one on about one drop in forty, and
                // matching means regenerating an unchanged table produces an
                // unchanged file rather than a diff nobody asked for.
                float tableProbability = (float) (w == null ? 0 : w) / totalTableWeights;

                double totalItemWeight = 0;
                for (DropJson.Node it : items.elements()) {
                    Integer iw = owner.json.intOf(it.get("weight"));
                    totalItemWeight += iw == null ? 0 : iw;
                }
                for (DropJson.Node it : items.elements()) {
                    Integer iw = owner.json.intOf(it.get("weight"));
                    out.write(
                            owner,
                            it,
                            viewerRate(iw == null ? 0 : iw, totalItemWeight, tableProbability));
                }
            }
        }
        // Gson collapses an empty list to "[]" rather than an empty block, and
        // writes no trailing newline. Both matter only because getting either
        // wrong marks every file as changed.
        if (out.wroteNothing()) return "[]";
        return sb.append("\n]").toString();
    }

    private boolean applies(DropJson.Node entry, int npcId) {
        if (npcId < 0) return true;
        DropJson.Node ids = entry.get("ids");
        if (ids == null) return false;
        for (DropJson.Node n : ids.elements()) {
            Integer v = json.intOf(n);
            if (v != null && v == npcId) return true;
        }
        return false;
    }

    /**
     * One drop's rate, as the viewer expresses it: one in this many.
     *
     * <p>Follows {@code calculateAndSave} exactly, including its float arithmetic, with one
     * deliberate exception. It divides by the item's weight without checking it, so a weight-0 item
     * - one the roll adds unconditionally alongside the weighted pick - comes out as 1 in
     * 2,147,483,647. That is not a rate, it is an overflowed infinity for something that drops
     * every time its table is chosen, so such an item takes its table's rate here instead.
     */
    private static int viewerRate(int itemWeight, double totalItemWeight, float tableProbability) {
        if (tableProbability <= 0) return Integer.MAX_VALUE;
        if (itemWeight == 0) return (int) Math.ceil(1.0f / tableProbability);
        if (totalItemWeight <= 0) return Integer.MAX_VALUE;
        double itemProbability = itemWeight / totalItemWeight;
        float itemChance = (float) (tableProbability * itemProbability);
        if (itemChance <= 0) return Integer.MAX_VALUE;
        double rate = Math.ceil(1.0 / itemChance);
        return rate >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rate;
    }

    /** Writes one drop in the shape {@code npc_drops_new.DropTable} expects. */
    private static final class Emitter {
        private final StringBuilder sb;
        private boolean first = true;

        Emitter(StringBuilder sb) {
            this.sb = sb;
        }

        boolean wroteNothing() {
            return first;
        }

        /**
         * Field order copied from the server's output, not from its source.
         *
         * <p>{@code calculateAndSave} fills a {@code HashMap} and lets Gson serialise it, so the
         * order on disk is hash order rather than the order the puts appear in: broadcast first
         * when present, then itemid, minAmount, dropRate, maxAmount. Writing them in the obvious
         * order instead rewrote all 1,384 files with no change of meaning - a diff that hides real
         * edits rather than showing them.
         */
        void write(DropTable owner, DropJson.Node item, int dropRate) {
            DropJson json = owner.json;
            Integer id = json.intOf(item.get("id"));
            if (id == null) return;
            if (!first) sb.append(",\n");
            first = false;
            String broadcast = json.stringOf(item.get("broadcast"));
            sb.append("  {\n");
            if (broadcast != null && !broadcast.isEmpty()) {
                sb.append("    \"broadcast\": \"").append(broadcast).append("\",\n");
            }
            sb.append("    \"itemid\": ")
                    .append(id)
                    .append(",\n")
                    .append("    \"minAmount\": ")
                    .append(orOne(json.intOf(item.get("min"))))
                    .append(",\n")
                    .append("    \"dropRate\": ")
                    .append(dropRate)
                    .append(",\n")
                    .append("    \"maxAmount\": ")
                    .append(orOne(json.intOf(item.get("max"))))
                    .append("\n  }");
        }
    }

    private static int orOne(Integer v) {
        return v == null ? 1 : v;
    }

    /**
     * True when the viewer copy would be empty anyway.
     *
     * <p>{@code calculateAndSave} returns without writing when there are no tables, so a
     * guaranteed-only table has no viewer copy. Matched here so the editor does not invent files
     * the server never would.
     */
    public boolean hasViewerContent() {
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node tables = entry.get("tables");
            if (tables != null && !tables.elements().isEmpty()) return true;
        }
        return false;
    }

    /** A guaranteed drop: no weight, because it always drops. */
    public static String newGuaranteedText(int id, int min, int max, String comment) {
        String text = String.format("{ \"id\": %d, \"min\": %d, \"max\": %d }", id, min, max);
        return comment == null || comment.isEmpty() ? text : text + " //" + comment;
    }

    /** A new, empty table. */
    public static String newTableText(String name, int weight, String indent) {
        return "{\n"
                + indent
                + "  \"name\": \""
                + name
                + "\",\n"
                + indent
                + "  \"weight\": "
                + weight
                + ",\n"
                + indent
                + "  \"items\": []\n"
                + indent
                + "}";
    }

    /** Every row, in file order, with chances already worked out. */
    public List<Row> rows() {
        return rows(0);
    }

    /**
     * The rows, with another table's weights counted into the denominator.
     *
     * <p>{@code npc_drops} merges every table naming the same NPC, so for a shared one the odds of
     * picking any given table are diluted by the tables in the other file. Ignoring that made those
     * rates read high - the editor was answering "if this file were the whole story", which for 43
     * npc ids it is not.
     *
     * @param extraTableWeight the table weights contributed by other files for the NPC being looked
     *     at, or 0 when this file is the only one
     */
    public List<Row> rows(int extraTableWeight) {
        List<Row> rows = new ArrayList<>();
        for (DropJson.Node entry : json.root().elements()) {
            DropJson.Node guaranteed = entry.get("guaranteed");
            if (guaranteed != null && !guaranteed.elements().isEmpty()) {
                rows.add(
                        new Row(
                                RowType.GUARANTEED_HEADER,
                                0,
                                "Guaranteed",
                                guaranteed,
                                null,
                                null,
                                null,
                                null,
                                1.0,
                                null,
                                false));
                for (DropJson.Node it : guaranteed.elements()) {
                    rows.add(itemRow(it, 1, 1.0, false));
                }
            }
            addTables(rows, entry.get("tables"), 0, extraTableWeight);
        }
        return rows;
    }

    /** The table weights this file contributes for one NPC. */
    public int tableWeightFor(int npcId) {
        int total = 0;
        for (DropJson.Node entry : json.root().elements()) {
            if (!applies(entry, npcId)) continue;
            DropJson.Node tables = entry.get("tables");
            if (tables == null) continue;
            for (DropJson.Node t : tables.elements()) {
                Integer w = json.intOf(t.get("weight"));
                total += w == null ? 0 : w;
            }
        }
        return total;
    }

    private void addTables(List<Row> rows, DropJson.Node tables, int depth, int extra) {
        if (tables == null || tables.elements().isEmpty()) return;

        int totalTableWeight = extra;
        for (DropJson.Node t : tables.elements()) {
            Integer w = json.intOf(t.get("weight"));
            totalTableWeight += w == null ? 0 : w;
        }

        for (DropJson.Node t : tables.elements()) {
            Integer w = json.intOf(t.get("weight"));
            double tableChance =
                    totalTableWeight <= 0 ? 0 : (w == null ? 0 : w) / (double) totalTableWeight;
            String label = json.stringOf(t.get("name"));

            rows.add(
                    new Row(
                            RowType.TABLE_HEADER,
                            depth,
                            label == null ? "(unnamed)" : label,
                            t,
                            null,
                            null,
                            null,
                            t.get("weight"),
                            tableChance,
                            null,
                            false));

            DropJson.Node items = t.get("items");
            if (items != null) {
                double totalItemWeight = 0;
                for (DropJson.Node it : items.elements()) {
                    Integer iw = json.intOf(it.get("weight"));
                    totalItemWeight += iw == null ? 0 : iw;
                }
                float tableProbability =
                        totalTableWeight <= 0 ? 0 : (float) (w == null ? 0 : w) / totalTableWeight;
                for (DropJson.Node it : items.elements()) {
                    Integer iw = json.intOf(it.get("weight"));
                    boolean always = iw != null && iw == 0;
                    // A weightless item rides along with its table rather than
                    // competing for the single weighted pick.
                    double chance =
                            always
                                    ? tableChance
                                    : (totalItemWeight <= 0
                                            ? 0
                                            : tableChance
                                                    * ((iw == null ? 0 : iw) / totalItemWeight));
                    Row row = itemRow(it, depth + 1, chance, always);
                    row.rounded =
                            viewerRate(iw == null ? 0 : iw, totalItemWeight, tableProbability);
                    rows.add(row);
                }
            }
            // Nested tables are their own group; the outer dilution does not
            // apply a second time inside them.
            addTables(rows, t.get("tables"), depth + 1, 0);
        }
    }

    private Row itemRow(DropJson.Node it, int depth, double chance, boolean always) {
        Row row =
                new Row(
                        RowType.ITEM,
                        depth,
                        null,
                        it,
                        it.get("id"),
                        it.get("min"),
                        it.get("max"),
                        it.get("weight"),
                        chance,
                        json.stringOf(it.get("broadcast")),
                        always);
        row.itemId = json.intOf(it.get("id"));
        row.comment = json.trailingComment(it);
        return row;
    }

    /**
     * "1 in 232", "1 in 11.6K", "1 in 1.5M" - the way the game abbreviates.
     *
     * <p>Thousands separators were the problem this replaces. Formatted to the local convention,
     * one in eleven thousand read as {@code 1 in 11.622}, which looks like eleven point six. K and
     * M carry no separator at all, so there is nothing left to misread whatever locale the machine
     * is in.
     */
    public static String oneIn(double chance) {
        if (chance >= 1) return "always";
        if (chance <= 0) return "never";
        return "1 in " + compact(1.0 / chance);
    }

    /**
     * The rate a player actually sees, from the rate the server actually reads.
     *
     * <p>Drops are not rolled from these tables. On death {@code NPCCombat} calls {@code
     * getPotentialDrops}, which reads the flattened {@code newDrops} value and then transforms it
     * three times: halved for every NPC except Nex and 319, reduced by 5% while a boost is running,
     * and reduced again by the player's drop-rate bonus. So the table rate is the number being
     * edited and this is the number being experienced.
     *
     * <p>Integer arithmetic throughout, in the server's order, because it truncates at each step
     * and the result differs from doing it in one go.
     *
     * <p>The bonus is worked out in <b>float</b>, and the 5% in <b>double</b>, because that is what
     * the server does:
     *
     * <pre>
     * if (boostTimer.remaining() &gt; 0) dropRate *= 0.95;
     * float dropRateBonus = 1 - (player.calculateDropRate() / 100f);
     * dropRate *= dropRateBonus;
     * </pre>
     *
     * <p>Not a detail. {@code 1 - 73/100f} is 0.26999998, while the same sum in double and cast
     * afterwards is 0.27 - so a 1 in 100 drop at a 73% bonus came out as 1 in 27 here against the
     * server's 1 in 26. DropTests sweeps the two implementations against each other for exactly
     * this reason.
     *
     * @param rounded the value written to newDrops
     * @param exempt true for Nex and npc 319, the two the halving skips
     * @param bonusPercent the player's drop-rate bonus
     */
    /** What the server itself takes off every rate: half. */
    public static final double DEFAULT_REDUCTION = 50;

    public static int inGameRate(
            int rounded, boolean exempt, double bonusPercent, boolean boosted) {
        return inGameRate(rounded, exempt, DEFAULT_REDUCTION, bonusPercent, boosted);
    }

    /**
     * @param reductionPercent what the server takes off the table rate before anything else. The
     *     server halves it - {@code dropRate /= 2} - which is the 50 this defaults to, and the
     *     editor offers it as a number because it is a property of the server rather than of the
     *     tables: a server that does not halve, or halves something else, was previously
     *     unrepresentable and every rate in the column was quietly wrong for it.
     */
    public static int inGameRate(
            int rounded,
            boolean exempt,
            double reductionPercent,
            double bonusPercent,
            boolean boosted) {
        if (rounded <= 1) return 1; // guaranteed stays guaranteed
        int rate = rounded;
        if (!exempt) {
            // Integer arithmetic, so 50 reproduces the server's own `/= 2`
            // exactly - including on odd numbers, where 7 * 50 / 100 and 7 / 2
            // are both 3. Doing it in float would agree on most rates and
            // disagree on the ones that land near a boundary.
            double kept = Math.max(0, PERCENT - reductionPercent);
            rate = (int) ((long) rate * Math.round(kept * PERCENT) / ((long) PERCENT * PERCENT));
        }
        if (boosted) rate *= BOOSTED;
        float dropRateBonus = 1 - ((float) bonusPercent / PERCENT);
        rate *= dropRateBonus;
        return Math.max(1, rate);
    }

    /**
     * Whether the halving skips this table.
     *
     * <p>The server tests the NPC's cache name against "nex" and its id against 319. The id is
     * exact; the name is matched against the table's filename, which is how these files are keyed.
     */
    public boolean exemptFromHalving() {
        if (name != null && name.replace(".json", "").equalsIgnoreCase(EXEMPT_NAME)) return true;
        return npcIds().contains(EXEMPT_NPC);
    }

    /** Public form of {@link #compact}, for a rate already worked out. */
    public static String compactRate(int rate) {
        return compact(rate);
    }

    /** Rounded to three significant-ish figures and suffixed, as in game. */
    static String compact(double n) {
        if (n < THOUSAND) return Long.toString(Math.round(n));
        if (n < MILLION) return trim(n / THOUSAND) + "K";
        return trim(n / MILLION) + "M";
    }

    /** One decimal, but "1K" rather than "1.0K" - the trailing zero says nothing. */
    private static String trim(double v) {
        double r = Math.round(v * TENTHS) / (double) TENTHS;
        if (r == Math.rint(r)) return Long.toString((long) r);
        return String.format(java.util.Locale.ROOT, "%.1f", r);
    }

    /**
     * The chance as a percentage, with precision that suits the magnitude.
     *
     * <p>A fixed three decimals made a guaranteed drop read {@code 100.000%} - which, with a comma
     * for the decimal mark, looks like a hundred thousand percent. Rare drops still need the
     * decimals, so the precision moves with the number instead of being one compromise for both
     * ends.
     *
     * <p>Always {@code Locale.ROOT}, so the decimal mark matches the one in the rate column beside
     * it rather than disagreeing with it.
     */
    public static String percent(double chance) {
        if (chance >= 1) return "100%";
        if (chance <= 0) return "0%";
        double pct = chance * PERCENT;
        String fmt = pct >= TENTHS ? "%.1f%%" : pct >= 1 ? "%.2f%%" : "%.3f%%";
        return String.format(java.util.Locale.ROOT, fmt, pct);
    }
}
