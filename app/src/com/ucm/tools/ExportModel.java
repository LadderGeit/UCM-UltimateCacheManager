package com.ucm.tools;

import com.ucm.FileNames;
import com.ucm.model.ObjExport;
import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.ModelLoader;
import com.ucm.toml.Layers;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Dumps cache models to Wavefront OBJ.
 *
 * <pre>
 *   java -cp out com.ucm.tools.ExportModel &lt;tomlRoot&gt; &lt;outDir&gt; [modelId...]
 * </pre>
 *
 * With no ids, every model in the cache is exported. Patch layers win over stock ones, matching how
 * the packer resolves them, so what you get is what the game would load.
 */
public final class ExportModel {

    /** Exporting everything lists the first this many models; the rest are only counted. */
    private static final int LISTED = 5;

    private static final String BIN = ".bin";

    /**
     * Application order - stock first, so a later layer's file replaces it. Read from the cache
     * rather than named, see com.ucm.toml.Layers.
     */
    private static List<String> layers(File tomlRoot) {
        List<String> names = com.ucm.toml.Layers.under(tomlRoot);
        return names.isEmpty() ? List.of(Layers.STOCK, Layers.DEFAULT_PATCH) : names;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: ExportModel <tomlRoot> <outDir> [modelId...]");
            System.out.println("  tomlRoot  e.g. ...\\data\\cache\\toml");
            System.out.println("  outDir    where the .obj and .mtl files are written");
            System.out.println("  modelId   optional; exports everything when omitted");
            System.exit(2);
        }

        File tomlRoot = new File(args[0]);
        File outDir = new File(args[1]);
        if (!outDir.isDirectory() && !outDir.mkdirs()) {
            System.out.println("could not create " + outDir);
            System.exit(1);
        }

        List<Integer> wanted = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            wanted.add(Integer.parseInt(args[i].trim()));
        }

        List<File> files = resolve(tomlRoot, wanted);
        if (files.isEmpty()) {
            System.out.println("no models found under " + tomlRoot);
            System.exit(1);
        }

        ModelLoader loader = new ModelLoader();
        int written = 0, failed = 0;
        for (File f : files) {
            int id = parseId(f.getName());
            try {
                ModelDefinition model = loader.load(id, Files.readAllBytes(f.toPath()));
                ObjExport.Result r = ObjExport.write(model, id + ".mtl");
                Files.writeString(new File(outDir, id + ".obj").toPath(), r.obj);
                Files.writeString(new File(outDir, id + ".mtl").toPath(), r.mtl);
                written++;
                if (wanted.size() > 0 || written <= LISTED) {
                    System.out.printf(
                            "%-8s %5d vertices  %5d faces  %3d materials%n",
                            id, r.vertices, r.faces, r.materials);
                }
            } catch (Exception | StackOverflowError ex) {
                failed++;
                System.out.println("FAILED " + id + ": " + ex);
            }
        }
        System.out.println();
        System.out.println(
                "wrote "
                        + written
                        + " model(s) to "
                        + outDir
                        + (failed > 0 ? ", " + failed + " failed" : ""));
    }

    /**
     * The .bin for each wanted id, or every model when none were named. A patch-layer file replaces
     * the stock one of the same name.
     */
    private static List<File> resolve(File tomlRoot, List<Integer> wanted) {
        java.util.Map<String, File> byName = new java.util.LinkedHashMap<>();
        for (String layer : layers(tomlRoot)) {
            File[] kids =
                    new File(tomlRoot, layer + "/model")
                            .listFiles(f -> f.isFile() && f.getName().endsWith(".bin"));
            if (kids == null) {
                continue;
            }
            for (File f : kids) {
                if (wanted.isEmpty() || wanted.contains(parseId(f.getName()))) {
                    byName.put(f.getName(), f); // later layer overwrites
                }
            }
        }
        return new ArrayList<>(byName.values());
    }

    private static int parseId(String fileName) {
        String base = fileName.endsWith(BIN) ? FileNames.without(fileName, BIN) : fileName;
        try {
            return Integer.parseInt(base);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private ExportModel() {}
}
