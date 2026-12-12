package com.ucm.engine;

import com.ucm.packed.JsonText;
import com.ucm.packed.ServerLayout;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * What a delete in the Item and NPC Managers has to look at in the server's own files.
 *
 * <p>The server names items and npcs by symbol in its data files and scripts, and resolves every
 * name at boot: spawns.json, removed.json and a script naming a symbol nobody has stop the server
 * with the name in the error. A drop table only skips an entry it cannot resolve, and names it once
 * at startup. So a delete is refused while anything but a drop table names the symbol, and takes
 * the symbol out of the drop tables' own lists of who uses them.
 */
final class ServerRefs {
    private ServerRefs() {}

    /**
     * The files in the server's data, customs and scripts folders ({@link ServerLayout#searched})
     * that hold [symbol] in quotes; [except] (the item's or npc's own file) is left out. A plain
     * text search, so a comment quoting the symbol counts too: the refusal names the file ({@link
     * ServerLayout#display}), and a person can tell.
     */
    static List<Path> naming(ServerLayout layout, String symbol, Path except) throws IOException {
        String needle = "\"" + symbol + "\"";
        List<Path> out = new ArrayList<>();
        for (Path dir : layout.searched()) {
            List<Path> files;
            try (Stream<Path> s = Files.walk(dir)) {
                files =
                        s.filter(Files::isRegularFile)
                                .filter(p -> {
                                    String n = p.getFileName().toString();
                                    return n.endsWith(".json")
                                            || n.endsWith(".kt")
                                            || n.endsWith(".toml");
                                })
                                .sorted()
                                .toList();
            }
            for (Path f : files) {
                if (except != null
                        && f.toAbsolutePath()
                                .normalize()
                                .equals(except.toAbsolutePath().normalize())) continue;
                String text;
                try {
                    text = Files.readString(f, StandardCharsets.UTF_8);
                } catch (IOException unreadable) {
                    continue; // not UTF-8 (a binary model), so no symbol in it
                }
                if (text.contains(needle)) out.add(f.toAbsolutePath().normalize());
            }
        }
        return out;
    }

    /**
     * [text], a customs file of one object or an array of them, without the object whose "id" is
     * [id]: the object and the comma joining it to a neighbour go, everything else stays as it was.
     * Null when that object is all the file holds, so the file itself goes.
     */
    static String withoutObject(String text, int id) {
        JsonText.Node root = JsonText.parse(text);
        List<JsonText.Node> objects = root.array();
        if (objects == null) {
            if (isObject(root, id)) return null;
            throw new Engine.Refused(id + " is no longer in its file");
        }
        int at = -1;
        for (int i = 0; i < objects.size(); i++) if (isObject(objects.get(i), id)) at = i;
        if (at < 0) throw new Engine.Refused(id + " is no longer in its file");
        if (objects.size() == 1) return null;
        if (at < objects.size() - 1) {
            // Up to the next object, which then sits where this one did.
            return text.substring(0, objects.get(at).start)
                    + text.substring(objects.get(at + 1).start);
        }
        // The last one: from the end of the one before it, so its comma goes too.
        return text.substring(0, objects.get(at - 1).end) + text.substring(objects.get(at).end);
    }

    private static boolean isObject(JsonText.Node n, int id) {
        JsonText.Node idNode = n.object() == null ? null : n.object().get("id");
        return idNode != null && Integer.valueOf(id).equals(idNode.integer());
    }

    /**
     * [text], a drop table, with [names] taken out of its [key] list ("items" for a box, "npcs" for
     * a monster); entries are compared as text, so a number in the list matches its id. [text]
     * itself when the list names none of them.
     */
    static String withoutNames(String text, String key, List<String> names) {
        JsonText.Node root = JsonText.parse(text);
        JsonText.Node list = root.object() == null ? null : root.object().get(key);
        if (list == null || list.array() == null) return text;
        List<Object> kept = new ArrayList<>();
        for (JsonText.Node n : list.array()) {
            Object v = JsonText.plain(n);
            if (!names.contains(String.valueOf(v))) kept.add(v);
        }
        if (kept.size() == list.array().size()) return text;
        return JsonText.set(text, root, key, JsonText.write(kept));
    }
}
