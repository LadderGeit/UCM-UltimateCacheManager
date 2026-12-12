package com.ucm.drops;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * How often a server that keeps its tables as the wiki writes them gives each drop: a port of its
 * {@code DropTables.weights} and {@code viewerDrops} (read 2026-11-28), so the editor shows the
 * chances the server rolls.
 *
 * <p>Per kill: every {@code always} drop; then {@code rolls} times the main table, its pre-roll
 * first (a hit ends that roll), otherwise one of its drops by rate; then every tertiary drop on its
 * own. A shared table named with one roll counts as what it holds, each item at its own share. With
 * named tables in the main table ({@code {"name": "Rare", "rate": "8%", "drops": [...]}}), each
 * roll picks one at its rate and the main table's own drops share what they leave of 100%; inside
 * each, the drops share it by their rates (the server's {@code flattenMain}, 2026-12-11).
 *
 * <p>On top of the wiki's rates the server applies a drop-rate boost (a game mode's 5x, 10x, 15x; 1
 * is plain): drops of {@link #RARE} or rarer are that many times as likely, in the main table, its
 * pre-roll and the tertiary drops alike, and the common drops share out what is left of each main
 * roll in their wiki proportions, so the main table never rolls nothing. That happens at 1x too: a
 * table's "nothing" is gone in game.
 */
public final class ServerDropRates {

    /** Rare, and boosted: 1/256 or rarer. */
    public static final double RARE = 1.0 / 256;

    /**
     * Rates this close to [RARE] count as at it, so a rate written as 1/256 is not missed by
     * rounding.
     */
    private static final double RARE_SLACK = 1e-12;

    /** A chance written a hair over 1 is still accepted as 1. */
    private static final double CHANCE_SLACK = 1e-9;

    /** A chance per kill this close to 1 reads "always". */
    private static final double ALWAYS_SLACK = 0.0005;

    /** From one in this many, the count gets thousands separators and no decimals. */
    private static final int WHOLE_FROM = 100;

    /** One entry as the maths needs it. [origin] is its index in the section it was written in. */
    public static final class Entry {
        public final double rate;
        public final String kind; // item, clue, table, talisman, nothing
        public final String table;
        public final int rolls;
        final int origin;

        /** A named table's drops, null where the server skips one; null for any other entry. */
        public final List<Entry> children;

        public Entry(double rate, String kind, String table, int rolls, int origin) {
            this(rate, kind, table, rolls, origin, null);
        }

        public Entry(
                double rate,
                String kind,
                String table,
                int rolls,
                int origin,
                List<Entry> children) {
            this.rate = rate;
            this.kind = kind;
            this.table = table;
            this.rolls = rolls;
            this.origin = origin;
            this.children = children;
        }
    }

    /**
     * Each counted entry's chance per kill, by section and index; NaN for an entry the server
     * skips.
     */
    public static final class Chances {
        public final double[] always, preroll, main, tertiary;

        /**
         * A named table's drops, by the table's index in the main table; its own entry in [main] is
         * their sum.
         */
        public final Map<Integer, double[]> tables = new java.util.HashMap<>();

        Chances(int a, int p, int m, int t) {
            always = nan(a);
            preroll = nan(p);
            main = nan(m);
            tertiary = nan(t);
        }

        private static double[] nan(int n) {
            double[] d = new double[n];
            java.util.Arrays.fill(d, Double.NaN);
            return d;
        }
    }

    private ServerDropRates() {}

    /**
     * "5/128", "1/128.5", "1,000/3,000", "8%": a chance. Throws NumberFormatException when it is
     * none.
     */
    public static double rate(String s) {
        String t = s.replace(",", "").trim();
        double v;
        if (t.endsWith("%")) {
            // A named table's share reads best as a percentage; the server takes one too.
            v = Double.parseDouble(t.substring(0, t.length() - 1).trim()) / 100;
        } else {
            String[] p = t.split("/");
            if (p.length != 2) throw new NumberFormatException("not a/b: " + s);
            v = Double.parseDouble(p[0].trim()) / Double.parseDouble(p[1].trim());
        }
        if (!(v > 0) || v > 1 + CHANCE_SLACK) throw new NumberFormatException("not a chance: " + s);
        return v;
    }

    /**
     * Chances per kill at the wiki's rates ([boost] 0) or as the server rolls them at drop rate
     * [boost] (1 and up). Lists hold null where the server skips an entry. [rolls] is the main
     * table's (a casket's average).
     */
    public static Chances perKill(
            List<Entry> always,
            List<Entry> preroll,
            List<Entry> main,
            List<Entry> tertiary,
            double rolls,
            Map<String, List<Entry>> shared,
            double boost) {
        Chances out = new Chances(always.size(), preroll.size(), main.size(), tertiary.size());
        for (int i = 0; i < always.size(); i++) if (always.get(i) != null) out.always[i] = 1;
        List<Entry> pre = counted(preroll), drops = counted(main), ter = counted(tertiary);
        if (boost <= 0) {
            double preTotal = 0;
            for (Entry e : pre) preTotal += e.rate;
            for (Entry e : pre) out.preroll[e.origin] = rolls * e.rate;
            double[] m = namedScales(drops, main.size());
            double tables = tableShare(drops);
            for (Entry e : drops) {
                double each = rolls * (1 - preTotal);
                if (e.children == null) {
                    out.main[e.origin] = each * e.rate * (m == null ? 1 : m[e.origin]);
                    continue;
                }
                // A named table: picked at its own chance, its drops sharing it by their rates.
                double total = tableTotal(e);
                out.main[e.origin] = total > 0 ? each * e.rate / Math.max(1, tables) : 0;
                double[] in = rowsOf(e.children);
                for (Entry c : counted(e.children))
                    in[c.origin] =
                            c.kind.equals("nothing") || total <= 0
                                    ? 0
                                    : out.main[e.origin] * c.rate / total;
                out.tables.put(e.origin, in);
            }
            for (Entry e : ter) out.tertiary[e.origin] = e.rate;
            return out;
        }
        Rolling r = rolling(pre, drops, main.size(), shared, boost);
        for (int i = 0; i < r.p.length; i++) out.preroll[pre.get(i).origin] = rolls * r.p[i];
        for (Entry e : drops) {
            out.main[e.origin] = 0;
            if (e.children != null) out.tables.put(e.origin, rowsOf(e.children));
        }
        for (int i = 0; i < r.flat.size(); i++) {
            Flat f = r.flat.get(i);
            double v = rolls * (1 - r.preTotal) * r.w[i];
            // A named table's drop counts on its own row and towards the table's.
            if (f.inTable()) out.tables.get(f.table())[f.row()] += v;
            out.main[f.inTable() ? f.table() : f.row()] += v;
        }
        for (Entry e : ter) out.tertiary[e.origin] = boosted(e.rate, boost);
        return out;
    }

    /**
     * [opens] opens (or kills) rolled one by one as the server rolls them at drop rate [boost], and
     * each row's drops counted: how often it dropped an open, by the same rows as [perKill]. A
     * check on the numbers the editor works out, by rolling instead. Each open rolls the main table
     * [minRolls] to [maxRolls] times.
     */
    public static Chances simulate(
            List<Entry> always,
            List<Entry> preroll,
            List<Entry> main,
            List<Entry> tertiary,
            int minRolls,
            int maxRolls,
            Map<String, List<Entry>> shared,
            double boost,
            long opens,
            java.util.Random random) {
        Chances out = new Chances(always.size(), preroll.size(), main.size(), tertiary.size());
        for (int i = 0; i < always.size(); i++) if (always.get(i) != null) out.always[i] = 1;
        List<Entry> pre = counted(preroll), drops = counted(main), ter = counted(tertiary);
        Rolling r = rolling(pre, drops, main.size(), shared, Math.max(1, boost));
        long[] preCount = new long[preroll.size()],
                mainCount = new long[main.size()],
                terCount = new long[tertiary.size()];
        Map<Integer, long[]> tableCount = new java.util.HashMap<>();
        for (Entry e : drops)
            if (e.children != null) tableCount.put(e.origin, new long[e.children.size()]);
        double[] terChance = new double[ter.size()];
        for (int i = 0; i < terChance.length; i++)
            terChance[i] = boosted(ter.get(i).rate, Math.max(1, boost));
        for (long n = 0; n < opens; n++) {
            int rolls =
                    maxRolls > minRolls
                            ? minRolls + random.nextInt(maxRolls - minRolls + 1)
                            : minRolls;
            for (int k = 0; k < rolls; k++) {
                // As the server's roll: the pre-roll first, a hit ending that roll; else one of the
                // main table's drops.
                int hit = pick(r.p, random);
                if (hit >= 0) {
                    preCount[pre.get(hit).origin]++;
                    continue;
                }
                int i = pick(r.w, random);
                if (i < 0) continue;
                Flat f = r.flat.get(i);
                if (f.inTable()) {
                    tableCount.get(f.table())[f.row()]++;
                    mainCount[f.table()]++;
                } else {
                    mainCount[f.row()]++;
                }
            }
            for (int i = 0; i < terChance.length; i++)
                if (random.nextDouble() < terChance[i]) terCount[ter.get(i).origin]++;
        }
        for (Entry e : pre) out.preroll[e.origin] = preCount[e.origin] / (double) opens;
        for (Entry e : drops) {
            out.main[e.origin] = mainCount[e.origin] / (double) opens;
            if (e.children == null) continue;
            double[] in = rowsOf(e.children);
            long[] c = tableCount.get(e.origin);
            for (int i = 0; i < in.length; i++)
                if (!Double.isNaN(in[i])) in[i] = c[i] / (double) opens;
            out.tables.put(e.origin, in);
        }
        for (Entry e : ter) out.tertiary[e.origin] = terCount[e.origin] / (double) opens;
        return out;
    }

    /**
     * The index of one chance in [chances], or -1 for whatever chance is left: the server's
     * pickIndex.
     */
    private static int pick(double[] chances, java.util.Random random) {
        double u = random.nextDouble();
        for (int i = 0; i < chances.length; i++) {
            u -= chances[i];
            if (u < 0) return i;
        }
        return -1;
    }

    /**
     * One main roll as the server makes it at a drop rate: the pre-roll's chances, then the main
     * table written out.
     */
    /**
     * One drop with the tables around it written out: its row, its chance per roll, whether it is
     * "nothing", and the named table it is a row of, or -1.
     */
    private record Flat(int row, double chance, boolean nothing, int table) {
        boolean inTable() {
            return table >= 0;
        }

        boolean rare() {
            return chance <= RARE + RARE_SLACK;
        }
    }

    private static final class Rolling {
        double[] p;
        double preTotal;

        /** The drops as written out. */
        final List<Flat> flat = new ArrayList<>();

        /** Each of [flat]'s chance per roll in game. */
        double[] w;
    }

    /**
     * The server's weights: rare drops boosted by [boost], "nothing" gone, the common drops filling
     * what is left.
     */
    private static Rolling rolling(
            List<Entry> pre,
            List<Entry> drops,
            int size,
            Map<String, List<Entry>> shared,
            double boost) {
        Rolling r = new Rolling();
        r.p = new double[pre.size()];
        for (int i = 0; i < r.p.length; i++) r.preTotal += r.p[i] = boosted(pre.get(i).rate, boost);
        if (r.preTotal > 1) {
            for (int i = 0; i < r.p.length; i++) r.p[i] /= r.preTotal;
            r.preTotal = 1;
        }
        // The main table with the shared and named tables it holds written out, each flat entry
        // knowing its row.
        double[] m = namedScales(drops, size);
        for (Entry e : drops)
            flatten(List.of(e), m == null ? 1 : m[e.origin], shared, r.flat, -1, -1);
        double rare = 0, common = 0;
        r.w = new double[r.flat.size()];
        for (int i = 0; i < r.flat.size(); i++) {
            Flat f = r.flat.get(i);
            if (f.nothing()) continue;
            if (f.rare()) {
                r.w[i] = Math.min(f.chance() * boost, 1);
                rare += r.w[i];
            } else {
                common += f.chance();
            }
        }
        if (rare >= 1) {
            for (int i = 0; i < r.w.length; i++) r.w[i] /= rare;
        } else if (common > 0) {
            for (int i = 0; i < r.flat.size(); i++) {
                Flat f = r.flat.get(i);
                if (!f.nothing() && !f.rare()) r.w[i] = f.chance() / common * (1 - rare);
            }
        }
        return r;
    }

    /** What the named tables in [drops] add up to; 0 with none. */
    private static double tableShare(List<Entry> drops) {
        double s = 0;
        for (Entry e : drops) if (e.children != null) s += e.rate;
        return s;
    }

    /** What named table [g]'s drops the server rolls add up to, "nothing" left out. */
    private static double tableTotal(Entry g) {
        double s = 0;
        for (Entry c : counted(g.children)) if (!c.kind.equals("nothing")) s += c.rate;
        return s;
    }

    /**
     * The server's flattenMain, as a multiplier for each of [drops] by its origin: with named
     * tables in the main table, the main table's own drops share what the tables leave of 100% by
     * their rates, and a named table's drops share its chance by theirs (its multiplier is of its
     * drops' rates; times its own rate that makes their share). Tables over 100% are scaled down to
     * it. Null without named tables: the rates as written.
     */
    private static double[] namedScales(List<Entry> drops, int size) {
        double tables = tableShare(drops);
        if (drops.stream().noneMatch(e -> e.children != null)) return null;
        double own = 0;
        for (Entry e : drops) if (e.children == null && !e.kind.equals("nothing")) own += e.rate;
        double[] m = new double[size];
        for (Entry e : drops) {
            if (e.children != null) {
                double total = tableTotal(e);
                m[e.origin] = total > 0 ? 1 / Math.max(1, tables) / total : 0;
            } else {
                m[e.origin] =
                        e.kind.equals("nothing") || own <= 0 ? 0 : Math.max(0, 1 - tables) / own;
            }
        }
        return m;
    }

    private static List<Entry> counted(List<Entry> list) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : list) if (e != null) out.add(e);
        return out;
    }

    private static double boosted(double rate, double boost) {
        return rate <= RARE + RARE_SLACK ? Math.min(rate * boost, 1) : rate;
    }

    /** A named table's rows, before anything is added: NaN where the server skips one. */
    private static double[] rowsOf(List<Entry> children) {
        double[] d = new double[children.size()];
        for (int i = 0; i < d.length; i++) d[i] = children.get(i) == null ? Double.NaN : 0;
        return d;
    }

    /**
     * The server's flatten: a once-rolled shared table and a named table become what they hold,
     * scaled. [origin] stays the row's once inside one; a named table straight in the main table
     * makes its drops rows of [table], its own.
     */
    private static void flatten(
            List<Entry> entries,
            double scale,
            Map<String, List<Entry>> shared,
            List<Flat> out,
            int origin,
            int table) {
        for (Entry e : entries) {
            if (e == null) continue;
            double p = scale * e.rate;
            int row = origin < 0 ? e.origin : origin;
            if (e.children != null) {
                if (origin < 0 && table < 0) flatten(e.children, p, shared, out, -1, e.origin);
                else flatten(e.children, p, shared, out, row, table);
            } else if (e.kind.equals("table") && e.rolls == 1 && shared.get(e.table) != null) {
                flatten(shared.get(e.table), p, shared, out, row, table);
            } else {
                out.add(new Flat(row, p, e.kind.equals("nothing"), table));
            }
        }
    }

    /**
     * "1 in 128", "always", "2.5 per kill": a chance per kill for people, the same whatever the
     * system's locale.
     */
    public static String oneIn(double p) {
        if (Double.isNaN(p)) return "-";
        if (p <= 0) return "never";
        if (p >= 1 - ALWAYS_SLACK && p <= 1 + ALWAYS_SLACK) return "always";
        if (p > 1) return trim(p) + " per kill";
        double n = 1 / p;
        return "1 in "
                + (n >= WHOLE_FROM
                        ? String.format(java.util.Locale.ROOT, "%,d", Math.round(n))
                        : trim(n));
    }

    private static String trim(double v) {
        String s = String.format(java.util.Locale.ROOT, "%.2f", v);
        return s.replaceAll("\\.?0+$", "");
    }
}
