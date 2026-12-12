package com.ucm.test;

import com.ucm.model.rl.ModelDefinition;
import com.ucm.model.rl.VertexNormal;
import com.ucm.render.Models3D;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks that Models3D's per-model tables let go of models nobody uses. Run with:
 *
 * <p>java -cp "out;..\lib\*" com.ucm.test.Models3DMemoryTests
 *
 * <p>Every scene the World Editor builds makes models of its own. While the radius, flatness,
 * normals and texture-coordinate tables held their keys strongly, each table kept every model ever
 * drawn: an hour of editing across eleven regions filled the engine's 2 GB with about 28,000 of
 * them, and the edit that ran out of memory left the window waiting for an answer that never came
 * (UCM 0.6.6).
 */
public final class Models3DMemoryTests {

    private static final String[] TABLES = {"RADIUS", "FLAT", "NORMALS", "UVS"};
    private static final int MODELS = 2000;

    /** How many collections to wait through for the tables to empty, a short pause after each. */
    private static final int COLLECTIONS = 50;

    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        tablesForgetUnusedModels();
        modelInUseKeepsItsEntry();

        System.out.println();
        System.out.println(passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAILED: " + f);
        if (!failures.isEmpty()) System.exit(1);
    }

    private static void tablesForgetUnusedModels() throws Exception {
        List<ModelDefinition> models = new ArrayList<>();
        for (int i = 0; i < MODELS; i++) {
            ModelDefinition m = triangle(i);
            fill(m);
            models.add(m);
        }
        for (String t : TABLES) {
            check(t + " holds the models while they are in use", size(t) >= MODELS);
        }
        models.clear();
        collect();
        for (String t : TABLES) {
            int left = size(t);
            check(
                    t + " lets go of models nobody uses (" + left + " left of " + MODELS + ")",
                    left == 0);
        }
    }

    private static void modelInUseKeepsItsEntry() throws Exception {
        ModelDefinition kept = triangle(7);
        double radius = Models3D.radius(kept);
        fill(kept);
        for (int i = 0; i < MODELS; i++) {
            fill(triangle(i));
        }
        collect();
        for (String t : TABLES) {
            check(t + " keeps the model still in use", size(t) == 1);
        }
        check("the model in use gets the same radius", Models3D.radius(kept) == radius);
    }

    // --- helpers -----------------------------------------------------------

    /** A one-face model, its corners spread by {@code n} so no two are alike. */
    private static ModelDefinition triangle(int n) {
        ModelDefinition m = new ModelDefinition();
        m.vertexCount = 3;
        m.vertexX = new int[] {0, 10 + n, 0};
        m.vertexY = new int[] {0, 0, 5};
        m.vertexZ = new int[] {0, 0, 10 + n};
        m.vertexNormals = new VertexNormal[3];
        for (int v = 0; v < 3; v++) {
            VertexNormal vn = new VertexNormal();
            vn.y = 1;
            m.vertexNormals[v] = vn;
        }
        m.faceCount = 1;
        m.faceIndices1 = new int[] {0};
        m.faceIndices2 = new int[] {1};
        m.faceIndices3 = new int[] {2};
        return m;
    }

    /** Asks every table about the model, as drawing it does. */
    private static void fill(ModelDefinition m) throws Exception {
        Models3D.radius(m);
        Models3D.flat(m);
        call("normalsOf", m);
        call("uvCache", m);
    }

    private static void call(String name, ModelDefinition m) throws Exception {
        Method method = Models3D.class.getDeclaredMethod(name, ModelDefinition.class);
        method.setAccessible(true);
        method.invoke(null, m);
    }

    private static int size(String table) throws Exception {
        Field f = Models3D.class.getDeclaredField(table);
        f.setAccessible(true);
        return ((Map<?, ?>) f.get(null)).size();
    }

    /** Collects until every table has emptied of the models dropped, or gives up. */
    private static void collect() throws Exception {
        for (int i = 0; i < COLLECTIONS; i++) {
            System.gc();
            Thread.sleep(20);
            boolean settled = true;
            for (String t : TABLES) settled &= size(t) <= 1;
            if (settled) return;
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL  " + name);
        }
    }
}
