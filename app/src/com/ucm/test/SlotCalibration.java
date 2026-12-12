package com.ucm.test;

import com.ucm.item.ItemCache;
import com.ucm.model.rl.ModelDefinition;

import java.io.File;

/**
 * Works out the inventory slot constant from real items.
 *
 * <p>java -cp out com.ucm.test.SlotCalibration <tomlRoot> <id> <observedPx> ...
 *
 * <p>The client sizes an icon from the model's radius over its {@code zoom2d}, so the constant that
 * converts that ratio into pixels is the same for every item. Feeding in a few items measured off a
 * real screenshot pins it down, and the spread across them shows whether the model actually holds.
 */
public final class SlotCalibration {

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("usage: <tomlRoot> <id> <observedPx> [<id> <observedPx> ...]");
            return;
        }
        ItemCache cache = new ItemCache(new File(args[0]));
        double sum = 0;
        int n = 0;

        System.out.printf(
                "%-8s %-22s %8s %10s %10s %10s%n",
                "id", "name", "zoom2d", "radius", "observed", "constant");
        for (int a = 1; a + 1 < args.length; a += 2) {
            int id = Integer.parseInt(args[a]);
            double observed = Double.parseDouble(args[a + 1]);

            ItemCache.ItemEntry e = cache.load(id);
            Integer modelId = e.getInt("inventory_model");
            Integer zoom = e.getInt("zoom2d");
            if (modelId == null || zoom == null) {
                System.out.printf(
                        "%-8d %-22s  (missing inventory_model or zoom2d)%n",
                        id, String.valueOf(e.getString("name")));
                continue;
            }
            ModelDefinition m = cache.model(modelId);
            if (m == null) {
                System.out.printf(
                        "%-8d %-22s  (model %d unreadable)%n",
                        id, String.valueOf(e.getString("name")), modelId);
                continue;
            }
            double radius = 0;
            for (int i = 0; i < m.vertexCount; i++) {
                double x = m.vertexX[i], y = m.vertexY[i], z = m.vertexZ[i];
                radius = Math.max(radius, Math.sqrt(x * x + y * y + z * z));
            }
            // observed is the icon's full width; the constant scales a radius,
            // so halve it to compare like with like.
            double constant = (observed / 2.0) * zoom / radius;
            sum += constant;
            n++;
            System.out.printf(
                    "%-8d %-22s %8d %10.1f %10.1f %10.1f%n",
                    id, trim(e.getString("name")), zoom, radius, observed, constant);
        }
        if (n > 0) {
            System.out.printf(
                    "%nmean constant: %.1f  (from %d item%s)%n", sum / n, n, n == 1 ? "" : "s");
        }
    }

    private static String trim(String s) {
        if (s == null) return "(unnamed)";
        return s.length() > 22 ? s.substring(0, 22) : s;
    }
}
