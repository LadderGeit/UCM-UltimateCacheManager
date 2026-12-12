package com.ucm.toml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads and writes the right-click options on an npc or object definition.
 *
 * <p>These live on the definition, not the placement: every spawn of the same npc, and every one of
 * the twelve pillars carrying the same object id, shares them. So the write goes to {@code
 * 1_patches/<kind>/<id>.toml}, never to {@code 0_jagex} - the stock dump is what every patch is
 * defined against, and editing it in place is not something deleting a patch can undo.
 *
 * <p>A patch file is a <em>whole</em> definition, not a list of overrides: the packer replaces the
 * entry with it and nothing underneath is consulted. So a new patch is seeded with a copy of the
 * definition that currently wins and the actions block spliced into it; an existing one is edited
 * in place, leaving every other line of it alone.
 *
 * <p>Npcs and objects use the same five-slot {@code actions = [...]} block, so this is one class
 * with two factories rather than two copies that drift.
 */
public final class DefActions {

    /** Five slots, as the cache format has. Empty means "no option here". */
    public static final int SLOTS = 5;

    private static final Pattern BLOCK =
            Pattern.compile("(?m)^actions\\s*=\\s*\\[.*?^\\]", Pattern.DOTALL);

    private final Path[] dirs;
    private final String what;
    private final Path tomlRoot;

    private DefActions(Path[] dirs, String what, Path tomlRoot) {
        this.dirs = dirs;
        this.what = what;
        this.tomlRoot = tomlRoot;
    }

    public static DefActions npcs(CachePaths paths) {
        return new DefActions(paths.npcDirs(), "npc", paths.tomlRoot());
    }

    public static DefActions objects(CachePaths paths) {
        return new DefActions(paths.objectDirs(), "object", paths.tomlRoot());
    }

    /** "npc" or "object", for wording a prompt. */
    public String what() {
        return what;
    }

    /**
     * The options as the game sees them: whatever the winning layer says.
     *
     * <p>The first layer that <em>has the file</em>, not the first that has an actions block. A
     * file with no block means the entry has no options at all, because nothing underneath it is
     * consulted.
     */
    public List<String> read(int id) {
        List<String> out = new ArrayList<>();
        for (Path dir : dirs) {
            Path file = dir.resolve(id + ".toml");
            if (!Files.isRegularFile(file)) {
                continue;
            }
            try {
                out = parse(Files.readString(file, StandardCharsets.UTF_8));
                break;
            } catch (IOException ignored) {
                // unreadable layer contributes nothing
            }
        }
        while (out.size() < SLOTS) {
            out.add("");
        }
        return out.subList(0, SLOTS);
    }

    static List<String> parse(String text) {
        List<String> out = new ArrayList<>();
        Matcher block = BLOCK.matcher(text);
        if (!block.find()) {
            return out;
        }
        Matcher item = Pattern.compile("\"([^\"]*)\"").matcher(block.group());
        while (item.find()) {
            out.add(item.group(1));
        }
        return out;
    }

    /**
     * Writes the options into the patch layer.
     *
     * @return the file written
     */
    public Path write(int id, List<String> actions) throws IOException {
        if (dirs.length == 0 || tomlRoot == null) {
            throw new IOException("No cache folder set");
        }
        // The general patch layer, not dirs[0]: sorted by name the top layer of
        // a cache can be anything - this one's is 1_slayer - and an npc's
        // options have no business landing in a themed layer that then outranks
        // 1_patches for every other tool reading the same id.
        Path patchDir = tomlRoot.resolve(Layers.patchTarget(tomlRoot)).resolve(what);
        boolean fresh = !Files.isDirectory(patchDir);
        Files.createDirectories(patchDir);
        if (fresh) {
            Layers.forget(); // a layer that did not exist a moment ago does now
        }
        Path file = patchDir.resolve(id + ".toml");

        String existing =
                Files.isRegularFile(file)
                        ? Files.readString(file, StandardCharsets.UTF_8)
                        : source(id);
        String block = render(actions);

        String text;
        if (existing == null) {
            // Nothing anywhere defines this id, so the options are all there is.
            text = "id = " + id + "\n" + block + "\n";
        } else if (BLOCK.matcher(existing).find()) {
            text = BLOCK.matcher(existing).replaceFirst(Matcher.quoteReplacement(block));
        } else {
            String head = existing.endsWith("\n") ? existing : existing + "\n";
            text = head + block + "\n";
        }
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    /**
     * The whole definition a new patch has to start from, or null if there is none anywhere.
     *
     * <p>A patch file is not a list of overrides - the packer replaces the entry with it, so
     * anything the file leaves out is gone. Writing {@code id} and {@code actions} alone is what
     * stripped npc 2148 of its models and left the GE clerks standing invisible at home: a minimap
     * dot, a working right-click, and nothing to draw.
     *
     * <p>Copied from the layer that currently wins, which is the definition the game is using today
     * - not from stock, so editing the options on something a themed layer has already redefined
     * keeps that layer's version.
     */
    private String source(int id) {
        for (Path dir : dirs) {
            Path file = dir.resolve(id + ".toml");
            if (!Files.isRegularFile(file)) {
                continue;
            }
            try {
                return Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                // Unreadable: try the layer below rather than writing a stub.
            }
        }
        return null;
    }

    /** The cache's own layout: one quoted option per line, trailing comma kept. */
    static String render(List<String> actions) {
        StringBuilder sb = new StringBuilder("actions = [\n");
        for (int i = 0; i < SLOTS; i++) {
            String a = i < actions.size() && actions.get(i) != null ? actions.get(i) : "";
            sb.append("\t\"").append(a.replace("\\", "\\\\").replace("\"", "\\\"")).append("\",\n");
        }
        return sb.append("]").toString();
    }
}
