package com.ucm.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * What a param is, for the Item and NPC Managers' rows, which showed most params as bare numbers.
 *
 * <p>A param has a name only where someone gave it one: the server's param.sym (the names customs
 * files may write), and param-names.tsv beside this class (RuneLite's ParamID, and an id server
 * code reads by number). Jagex never published the rest: measured on the revision 241 cache, 164 of
 * the 241 params items carry and 30 of the 77 npcs carry have no param.sym name, and RuneLite names
 * 60 of those. For a param with no name the row says where it is used instead ("Clue scroll (hard),
 * Casket (hard) and 282 more"), which in practice says what it is for, and is never a guess.
 */
final class ParamInfo {

    /** A param lists this many of the definitions that set it. */
    private static final int EXAMPLES = 3;

    /**
     * The file beside this class that names params nobody else names; it says where each name comes
     * from.
     */
    private static final String KNOWN_NAMES = "param-names.tsv";

    private static final char COMMENT = '#';
    private static final String FIELD_SEPARATOR = "\t";
    private static final int ID_FIELD = 0;
    private static final int NAME_FIELD = 1;

    /** {@link #KNOWN_NAMES} by id. */
    private static final Map<Integer, String> KNOWN = readKnownNames();

    private static Map<Integer, String> readKnownNames() {
        Map<Integer, String> out = new HashMap<>();
        try (var in = ParamInfo.class.getResourceAsStream(KNOWN_NAMES)) {
            if (in == null) return out;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (line.isBlank() || line.charAt(0) == COMMENT) continue;
                String[] fields = line.split(FIELD_SEPARATOR);
                out.put(Integer.parseInt(fields[ID_FIELD].trim()), fields[NAME_FIELD].trim());
            }
        } catch (IOException | RuntimeException e) {
            // Without the file, rows show numbers and uses, as for any param nobody named.
        }
        return out;
    }

    private ParamInfo() {}

    /**
     * Param [id]'s name: param.sym's ([sym], may be null), else {@link #KNOWN_NAMES}'s; null when
     * none.
     */
    static String name(int id, Map<Integer, String> sym) {
        String n = sym == null ? null : sym.get(id);
        return n != null ? n : KNOWN.get(id);
    }

    /** A name as words for a row's label: "attack_stab" is "Attack stab". */
    static String words(String name) {
        String s = name.replace('_', ' ').trim();
        return s.isEmpty() ? name : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** param.sym in [symbolsDir] as id to name; empty when there is none. */
    static Map<Integer, String> readSym(Path symbolsDir) {
        Map<Integer, String> out = new HashMap<>();
        Path file = symbolsDir == null ? null : symbolsDir.resolve("param.sym");
        if (file == null || !Files.isRegularFile(file)) return out;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    out.putIfAbsent(
                            Integer.parseInt(line.substring(0, tab).trim()),
                            line.substring(tab + 1).trim());
                } catch (NumberFormatException ignored) {
                    // Not a symbol line.
                }
            }
        } catch (IOException e) {
            // Without the names, rows show numbers and uses.
        }
        return out;
    }

    /**
     * Where one param is used: how many items or npcs carry it, and the first few of their names.
     */
    static final class Use {
        int count;
        final Set<String> examples = new LinkedHashSet<>();

        void add(String name) {
            count++;
            if (examples.size() < EXAMPLES
                    && name != null
                    && !name.isBlank()
                    && !name.equalsIgnoreCase("null")) {
                examples.add(name.replaceAll("<[^>]*>", ""));
            }
        }

        /** "Clue scroll (hard), Casket (hard) and 282 more", for a row. */
        String describe(String things) {
            if (examples.isEmpty()) return "On " + count + " " + things + ", none with a name";
            int more = count - examples.size();
            return String.join(", ", examples) + (more > 0 ? " and " + more + " more" : "");
        }
    }

    private static final Pattern NAME =
            Pattern.compile("(?m)^name\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern PARAMS = Pattern.compile("(?m)^params\\s*=\\s*\\{([^}]*)\\}");
    private static final Pattern PARAM_ID = Pattern.compile("(\\d+)\\s*=");

    /**
     * The params of every item TOML under [dirs], read as text rather than parsed: it is 12,000
     * small files, and only the name and the params line are wanted. A later layer's file for an id
     * replaces an earlier one's, as the packer does.
     */
    static Map<Integer, Use> itemUses(Path[] dirs) {
        Map<String, String> byFile = new HashMap<>();
        for (Path dir : dirs) {
            if (dir == null || !Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.list(dir)) {
                for (Path f :
                        (Iterable<Path>) s.filter(p -> p.toString().endsWith(".toml"))::iterator) {
                    try {
                        byFile.put(
                                f.getFileName().toString(),
                                Files.readString(f, StandardCharsets.UTF_8));
                    } catch (IOException unreadable) {
                        // One unreadable item costs its params' counts.
                    }
                }
            } catch (IOException e) {
                // A layer that cannot be listed adds nothing.
            }
        }
        Map<Integer, Use> out = new HashMap<>();
        for (String text : byFile.values()) {
            Matcher p = PARAMS.matcher(text);
            if (!p.find()) continue;
            Matcher n = NAME.matcher(text);
            String name = n.find() ? n.group(1) : null;
            Matcher id = PARAM_ID.matcher(p.group(1));
            while (id.find())
                out.computeIfAbsent(Integer.parseInt(id.group(1)), k -> new Use()).add(name);
        }
        return out;
    }

    /** The params of every npc in [defs] (a game cache's npc configs, by id). */
    static Map<Integer, Use> npcUses(Map<Integer, byte[]> defs) {
        Map<Integer, Use> out = new HashMap<>();
        List<Integer> ids = new ArrayList<>(defs.keySet());
        java.util.Collections.sort(ids);
        for (Integer i : ids) {
            com.ucm.packed.CustomNpcs.ServerDef d;
            try {
                d = com.ucm.packed.CustomNpcs.decode(defs.get(i));
            } catch (RuntimeException bad) {
                continue;
            }
            for (Integer param : d.params.keySet())
                out.computeIfAbsent(param, k -> new Use()).add(d.name);
        }
        return out;
    }
}
