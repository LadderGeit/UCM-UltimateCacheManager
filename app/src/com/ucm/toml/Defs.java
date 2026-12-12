package com.ucm.toml;

import com.ucm.GameUnits;
import com.ucm.cache.MapFormat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ids and names for one kind of cache definition, read on demand.
 *
 * <p>There are 57,657 object files and 14,790 npc files. Reading all of them to populate a list
 * would stall for tens of seconds, so ids come from the directory listing - which is one call - and
 * a name is read only when something asks for that id. Searching by name needs the lot, so {@link
 * #indexAll} exists for a caller that can do it off the event thread and say so.
 */
public final class Defs {

    /** indexAll reports progress every this many definitions. */
    private static final int PROGRESS_EVERY = 256;

    /**
     * How many transforms deep a definition is followed for its models; a chain longer than this is
     * taken as a loop.
     */
    private static final int MAX_TRANSFORM_DEPTH = 4;

    private static final Pattern NAME = Pattern.compile("^name\\s*=\\s*\"(.*)\"");
    private static final Pattern COMBAT = Pattern.compile("^combat_level\\s*=\\s*(\\d+)");
    private static final Pattern SIZE_PAIR =
            Pattern.compile("^size\\s*=\\s*\\[(-?\\d+)\\s*,\\s*(-?\\d+)]");
    private static final Pattern SIZE_ONE = Pattern.compile("^size\\s*=\\s*(\\d+)\\s*$");
    private static final Pattern ACTION = Pattern.compile("^\\s*\"(.+)\",?\\s*$");
    private static final Pattern FILE = Pattern.compile("^(\\d+)\\.toml$");
    private static final Pattern MODELS_START = Pattern.compile("^models\\s*=\\s*\\[(.*)$");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+");
    private static final Pattern SCALE_W = Pattern.compile("^scale_width\\s*=\\s*(\\d+)");
    private static final Pattern SCALE_H = Pattern.compile("^scale_height\\s*=\\s*(\\d+)");
    private static final Pattern RECOLOUR =
            Pattern.compile("^(?:replace_color|recolor)\\s*=\\s*\\[");
    private static final Pattern RETEXTURE =
            Pattern.compile("^(?:replace_texture|retexture)\\s*=\\s*\\[");
    private static final Pattern PAIR = Pattern.compile("\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]");

    /** What a browser shows for one definition. */
    private static final Pattern MODEL_SIZE = Pattern.compile("^model_size\\s*=\\s*\\[(.*)$");

    private static final Pattern ROTATED = Pattern.compile("^rotated\\s*=\\s*true");

    /**
     * The inner array of {@code transforms = { varbit = N, transforms = [...] }}.
     *
     * <p>Anchored past the varbit so that id is not read as a target. Both layouts are in this
     * cache: 2457 writes the array on one line, 10000 wraps it over ten.
     */
    private static final Pattern TRANSFORMS_START =
            Pattern.compile("^transforms\\s*=\\s*\\{.*?transforms\\s*=\\s*\\[(.*)$");

    /**
     * One side of an object’s footprint, in tiles.
     *
     * <p>Either component may be -1, which the dumper writes for "the cache did not say" and which
     * means the default of one. 5,559 of this cache’s 30,000-odd object definitions carry one, so a
     * pattern accepting only digits matched none of them and left every one a 1x1.
     *
     * <p>The Wilderness Ditch is one of them: a tile wide and two long, with a model 128 by 256
     * units to match. As a 1x1 its plate is placed against the wrong footprint and sits across the
     * ditch rather than in it.
     */
    private static int tiles(String raw) {
        int n = Integer.parseInt(raw);
        return n > 0 ? n : 1;
    }

    public static final class Def {
        public final int id;
        public String name = "";
        public int combatLevel = -1;
        public int width = 1;
        public int height = 1;
        public final List<String> actions = new ArrayList<>();

        /**
         * Model ids, in the order the cache lists them.
         *
         * <p>Two shapes here: an npc writes a flat list of ids, an object writes pairs of {@code
         * [id, type]}. Both are read the same way - every non-negative number is a model - because
         * the type only says which orientation a wall uses it in, which a preview does not care
         * about.
         */
        public final List<Integer> models = new ArrayList<>();

        /**
         * The same models, each with the object type it is drawn for.
         *
         * <p>An npc writes a flat list of model ids. An object writes {@code [id, type]} pairs,
         * where the type says which shape of the thing that model is - a wall has one model for a
         * straight run and another for a corner, and a scene only ever draws the one matching the
         * type the tile asked for. {@code -1} means the model serves every type.
         *
         * <p>Reading every number as a model id, which is what this did, quietly merged the type
         * into the geometry: object 1530 came back as models 639 <i>and</i> 0, so a stray model was
         * welded onto every object whose type happens to be a valid id.
         */
        public final List<int[]> modelsByType = new ArrayList<>();

        /**
         * Every model an object draws for one type, in the order it lists them.
         *
         * <p>An object is not always one mesh. The home portal is {@code [[11233, -1], [12636,
         * -1]]} - the purple disc and the rock it sits in - and picking one of them drew a sphere
         * floating over the ground with its plinth missing. The picker's preview had it right the
         * whole time, because that builds from the whole list.
         *
         * <p>Same selection rule as {@link #modelFor}, which now answers with the first of these:
         * an exact type match wins, then the type the model is really filed under, then the untyped
         * ones. What changes is that a rule matching several models returns all of them rather than
         * the first, because a wall's straight run and a portal's two halves are different
         * questions and only the second is a list.
         */
        public List<Integer> modelsFor(int type) {
            List<Integer> exact = declaredAllFor(type, true);
            if (!exact.isEmpty()) {
                return exact;
            }
            int shared = modelTypeOf(type);
            if (shared != type) {
                List<Integer> stood = declaredAllFor(shared, true);
                if (!stood.isEmpty()) {
                    return stood;
                }
            }
            return declaredAllFor(type, false);
        }

        /** The first model for one object type, or -1 when the object has none. */
        public int modelFor(int type) {
            int exact = declaredFor(type, true);
            if (exact >= 0) {
                return exact;
            }
            // The type a tile places something as is not always the type its
            // model is filed under. Asking only for the placed type loses the
            // object entirely - see modelTypeOf.
            int shared = modelTypeOf(type);
            if (shared != type) {
                int stood = declaredFor(shared, false);
                if (stood >= 0) {
                    return stood;
                }
            }
            return declaredFor(type, false);
        }

        /**
         * Which model a placement type actually draws.
         *
         * <p>Types 5 to 8 are all wall decorations and every one of them is filed under type 4: the
         * placed type says where the decoration sits - flat on the wall, pushed out from it, on the
         * diagonal, or on both faces - not which model to use. Type 11 is a diagonal centrepiece
         * and is filed under 10 for the same reason, being the type 10 model turned through 45
         * degrees.
         *
         * <p>Measured over 400 regions and 758,702 placements before this existed: types 5, 6, 7
         * and 8 were <i>never</i> drawn - 1,302 placements, a hundred per cent lost - and 1,221 of
         * them had the type 4 model sitting right there. Type 11 lost 61 of 2,817.
         *
         * <p>Only ever consulted after an exact match fails, so an object that does file a model
         * under its own type is unaffected.
         */
        private static int modelTypeOf(int type) {
            if (type > MapFormat.WALL_DECORATION && type <= MapFormat.LAST_WALL_DECORATION) {
                return MapFormat.WALL_DECORATION;
            }
            return type == MapFormat.DIAGONAL_SCENERY ? MapFormat.SCENERY : type;
        }

        /** The id filed under exactly this type, or the catch-all, or -1. */
        private List<Integer> declaredAllFor(int type, boolean exactOnly) {
            List<Integer> exact = new ArrayList<>();
            List<Integer> untyped = new ArrayList<>();
            for (int[] pair : modelsByType) {
                if (pair[1] == type) {
                    exact.add(pair[0]);
                } else if (pair[1] == -1) {
                    untyped.add(pair[0]);
                }
            }
            if (!exact.isEmpty()) {
                return exact;
            }
            return exactOnly ? List.of() : untyped;
        }

        private int declaredFor(int type, boolean exactOnly) {
            int fallback = -1;
            for (int[] pair : modelsByType) {
                if (pair[1] == type) {
                    return pair[0];
                }
                if (pair[1] == -1 && fallback < 0) {
                    fallback = pair[0];
                }
            }
            return exactOnly ? -1 : fallback;
        }

        /**
         * Model scaling, in 128ths. 128 is life size.
         *
         * <p>Not decoration: about one npc in five sets one, so drawing them all at 128 makes a
         * giant the size of a man. Width applies to both ground axes, height to the vertical.
         */
        public int scaleWidth = GameUnits.LIFE_SIZE;

        public int scaleHeight = GameUnits.LIFE_SIZE;

        /**
         * Objects scale per axis, and under a different name.
         *
         * <p>Npcs write {@code scale_width}/{@code scale_height} and scale both ground axes
         * together. Objects write {@code model_size = [x, height, y]} - opcodes 65, 66 and 67 - and
         * can stretch one ground axis without the other, which is how a hedge is a hedge and not a
         * bush. 4,711 of the cache's objects set one, and reading only the npc spelling left every
         * one of them at its unstretched size.
         *
         * <p>-1 in the file means unset, and is normalised to 128 here so the renderer never has to
         * know the difference.
         */
        public int modelSizeX = GameUnits.LIFE_SIZE;

        public int modelSizeHeight = GameUnits.LIFE_SIZE;
        public int modelSizeY = GameUnits.LIFE_SIZE;

        /**
         * {@code replace_color} pairs, old colour to new.
         *
         * <p>The same shape {@code ItemRenderer} already takes. Without them a recoloured npc draws
         * in whatever the shared base model wore, which is how every guard in a region ends up in
         * one outfit.
         */
        public final List<int[]> recolours = new ArrayList<>();

        /**
         * {@code retexture} pairs, old texture to new.
         *
         * <p>681 of the cache's objects carry one. Without them a retextured object draws whatever
         * the shared base model was skinned with.
         */
        public final List<int[]> retextures = new ArrayList<>();

        /**
         * Opcode 62: this object is the mirror image of its own model.
         *
         * <p>Carried by 3,107 of the cache's 57,657 objects, and the reason two different ids can
         * share one model: a staircase sweeping left and the same staircase sweeping right are one
         * model and this flag, not two models. Ignored, half of every such pair faces the wrong way
         * - which is what the corners of the exchange platform were doing, where ids 10691 and
         * 10700 are both model 28187 and only one is flagged.
         *
         * <p>A reflection, not a rotation: no multiple of ninety degrees reproduces it, and the
         * corner only closes without a gap when the model is actually flipped.
         */
        public boolean rotated;

        /**
         * Ids this definition turns into, from its transform list.
         *
         * <p>2,195 npcs in this cache carry one of these and no models of their own: the entry is a
         * shell, and a varbit decides which real npc stands there. Ghommal is one - id 2457 has no
         * name, no models and nothing to draw, so it was absent from the scene while still listed
         * as a spawn.
         */
        public final List<Integer> transforms = new ArrayList<>();

        /** Which transform target lent this its appearance, or -1. */
        public int transformedFrom = -1;

        /** Which file this was read from - the winning layer, as the game sees it. */
        public java.nio.file.Path file;

        Def(int id) {
            this.id = id;
        }

        public boolean named() {
            return !name.isEmpty() && !name.equalsIgnoreCase("null");
        }

        public String label() {
            return named() ? name : "(unnamed)";
        }

        public int widthAt(int rotation) {
            return (rotation & 1) == 1 ? height : width;
        }

        public int heightAt(int rotation) {
            return (rotation & 1) == 1 ? width : height;
        }
    }

    private final Path[] roots;
    private final Map<Integer, Def> cache = new HashMap<>();
    private int[] ids;

    private Defs(Path[] roots) {
        this.roots = roots;
    }

    public static Defs objects(CachePaths paths) {
        return new Defs(paths.objectDirs());
    }

    public static Defs npcs(CachePaths paths) {
        return new Defs(paths.npcDirs());
    }

    /**
     * Items, for listing and searching them by name.
     *
     * <p>An item toml carries different fields from an object or an npc - its artwork is an {@code
     * inventory_model} rendered to an icon rather than a scene model, and its options live under
     * different keys - so what a Def reliably holds here is the id, the name and the file it came
     * from. That is what a browser searches on; the Item Manager is where one is edited.
     */
    public static Defs items(CachePaths paths) {
        return new Defs(paths.itemDirs());
    }

    /**
     * Every id present, ascending. Read once from the directory listing; the patch layer is merged
     * in so an id that only exists as an override appears.
     */
    public int[] ids() {
        if (ids != null) {
            return ids;
        }
        java.util.TreeSet<Integer> found = new java.util.TreeSet<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var listing = Files.list(root)) {
                listing.forEach(file -> {
                    Matcher m = FILE.matcher(file.getFileName().toString());
                    if (m.matches()) {
                        found.add(Integer.valueOf(m.group(1)));
                    }
                });
            } catch (Exception ignored) {
                // A missing or unreadable layer just contributes nothing.
            }
        }
        ids = found.stream().mapToInt(Integer::intValue).toArray();
        return ids;
    }

    /** Never null, so a browser row always has something to draw. */
    public Def get(int id) {
        Def known = cache.get(id);
        if (known != null) {
            return known;
        }
        Def def = read(id);
        cache.put(id, def);
        return def;
    }

    /**
     * Reads every definition. Slow by construction - call it off the event thread and report
     * progress, because it is tens of thousands of files.
     */
    /**
     * Re-reads one definition, for after something wrote to its file.
     *
     * <p>Replaces rather than drops the entry: {@link #indexed()} is a count of the cache against
     * the id list, so removing one would report the whole index as incomplete and send the next
     * search back through every file.
     *
     * <p>Only if it was already read. If it was not, {@link #get} will read it fresh anyway, and
     * putting it in here would be work for nothing.
     */
    public void reread(int id) {
        if (cache.containsKey(id)) {
            cache.put(id, read(id));
        }
    }

    /**
     * A definition just written for [id], which may be new: read again when next asked for, and
     * listed. A lookup before it existed is cached as missing, and the id list is read once, so a
     * new one stayed invisible until the app restarted.
     */
    public synchronized void added(int id) {
        cache.remove(id);
        ids = null;
    }

    public void indexAll(java.util.function.IntConsumer progress) {
        int[] all = ids();
        for (int i = 0; i < all.length; i++) {
            get(all[i]);
            if (progress != null && i % PROGRESS_EVERY == 0) {
                progress.accept(i);
            }
        }
        if (progress != null) {
            progress.accept(all.length);
        }
    }

    /**
     * {@code model_size = [x, height, y]}, in 128ths, -1 for unset.
     *
     * <p>The order is the two ground axes and then the height - not the order of the opcodes that
     * carry them, which is x, height, y. Established from the cache rather than assumed: of the 642
     * objects that set only the last entry, they are Wall at 256, Barrier at 300, Ladder at 178,
     * Door at 158, Staircase at 159, Signpost at 90. Walls and ladders are made taller and shorter;
     * they are not made deeper. The ones that set only the first are Gap at 768, Ledge and Edge at
     * 640, Ship and Steps at 256 - long things stretched along the ground.
     *
     * <p>Reading this as the opcode order puts every one of those stretches on a horizontal axis,
     * where a head-on view cannot show it at all, so the mistake looks like the field simply not
     * working.
     */
    private static void applyModelSize(Def def, String body) {
        Matcher n = NUMBER.matcher(body);
        int[] v = new int[GameUnits.AXES];
        int i = 0;
        while (n.find() && i < v.length) {
            v[i++] = Integer.parseInt(n.group());
        }
        if (i > 0 && v[0] > 0) {
            def.modelSizeX = v[0];
        }
        if (i > 1 && v[1] > 0) {
            def.modelSizeY = v[1];
        }
        if (i > 2 && v[2] > 0) {
            def.modelSizeHeight = v[2];
        }
    }

    public boolean indexed() {
        return ids != null && cache.size() >= ids.length;
    }

    /** Pairs on one line, however many of them share it, into {@code into}. */
    private static void collectPairs(List<int[]> into, String line) {
        Matcher pair = PAIR.matcher(line);
        while (pair.find()) {
            into.add(new int[] {Integer.parseInt(pair.group(1)), Integer.parseInt(pair.group(2))});
        }
    }

    /**
     * Models on one line, in whichever of the two shapes the file uses.
     *
     * <p>A bracketed pair is an object's {@code [id, type]}; a bare number is an npc's model id.
     * Deciding per line rather than per file because a single line can carry the whole list either
     * way.
     */
    private static void collectModels(Def def, String line) {
        Matcher pair = PAIR.matcher(line);
        boolean paired = false;
        while (pair.find()) {
            paired = true;
            int id = Integer.parseInt(pair.group(1));
            int type = Integer.parseInt(pair.group(2));
            if (id >= 0) {
                def.models.add(id);
                def.modelsByType.add(new int[] {id, type});
            }
        }
        if (paired) {
            return;
        }
        Matcher n = NUMBER.matcher(line);
        while (n.find()) {
            int id = Integer.parseInt(n.group());
            if (id >= 0) {
                def.models.add(id);
                def.modelsByType.add(new int[] {id, -1});
            }
        }
    }

    /**
     * One definition: the highest-priority layer that has the id, whole.
     *
     * <p>Layers replace each other file by file. The packer does not merge their contents - a patch
     * file <em>is</em> the definition, and whatever it leaves out is gone rather than inherited.
     * Proved against the packed cache: {@code 1_patches/npc/2148.toml} carried nothing but {@code
     * id} and {@code actions}, and npc 2148 packed to 42 bytes with no models, no name and no size,
     * while the neighbouring 2149 packed to 119.
     *
     * <p>This briefly merged key by key instead, on the assumption that the packer did. It does
     * not, and the merge made the editor draw a GE clerk the game could not: the tool has to show
     * what will be packed, including when what will be packed is broken.
     */
    private Def read(int id) {
        return read(id, 0);
    }

    /**
     * @param depth how many transforms have been followed already, so a shell pointing at another
     *     shell terminates rather than recursing forever
     */
    private Def read(int id, int depth) {
        Def def = new Def(id);
        // Highest priority first, and the first one that exists is the answer:
        // the layers below it are not consulted at all.
        for (Path root : roots) {
            Path file = root.resolve(id + ".toml");
            if (!Files.isRegularFile(file)) {
                continue;
            }
            def = readOne(id, file);
            def.file = file;
            break;
        }
        if (!def.models.isEmpty() || def.transforms.isEmpty() || depth >= MAX_TRANSFORM_DEPTH) {
            return def;
        }
        // A shell with no models of its own: borrow the appearance of the first
        // target that has one. The game picks between them on a varbit, which
        // an editor has no value for - and any of them is closer to what stands
        // there than nothing drawn at all.
        for (int target : def.transforms) {
            if (target < 0 || target == id) {
                continue;
            }
            Def other = read(target, depth + 1);
            if (other.models.isEmpty()) {
                continue;
            }
            Def out = new Def(id);
            overlay(out, other); // the borrowed appearance underneath
            overlay(out, def); // anything the shell says itself still wins
            out.file = def.file;
            out.transformedFrom = target;
            return out;
        }
        return def;
    }

    /**
     * Copies whatever a definition actually set onto another one.
     *
     * <p>Not a layer merge - layers replace each other whole, see {@link #read(int, int)}. This is
     * only for lending a transform shell the appearance of what it turns into, which is a drawing
     * device of this editor's and not something the cache does.
     *
     * <p>"Actually set" is read as "differs from the default", which is the only signal a
     * value-per-field parser leaves behind.
     */
    private static void overlay(Def into, Def over) {
        if (!over.name.isEmpty()) {
            into.name = over.name;
        }
        if (over.combatLevel != -1) {
            into.combatLevel = over.combatLevel;
        }
        if (over.width != 1 || over.height != 1) {
            into.width = over.width;
            into.height = over.height;
        }
        if (!over.actions.isEmpty()) {
            into.actions.clear();
            into.actions.addAll(over.actions);
        }
        if (!over.models.isEmpty()) {
            into.models.clear();
            into.models.addAll(over.models);
            into.modelsByType.clear();
            into.modelsByType.addAll(over.modelsByType);
        }
        if (over.scaleWidth != GameUnits.LIFE_SIZE) {
            into.scaleWidth = over.scaleWidth;
        }
        if (over.scaleHeight != GameUnits.LIFE_SIZE) {
            into.scaleHeight = over.scaleHeight;
        }
        if (over.modelSizeX != GameUnits.LIFE_SIZE
                || over.modelSizeHeight != GameUnits.LIFE_SIZE
                || over.modelSizeY != GameUnits.LIFE_SIZE) {
            into.modelSizeX = over.modelSizeX;
            into.modelSizeHeight = over.modelSizeHeight;
            into.modelSizeY = over.modelSizeY;
        }
        if (!over.recolours.isEmpty()) {
            into.recolours.clear();
            into.recolours.addAll(over.recolours);
        }
        if (!over.retextures.isEmpty()) {
            into.retextures.clear();
            into.retextures.addAll(over.retextures);
        }
        if (over.rotated) {
            into.rotated = true;
        }
        if (!over.transforms.isEmpty()) {
            into.transforms.clear();
            into.transforms.addAll(over.transforms);
        }
        if (over.transformedFrom >= 0) {
            into.transformedFrom = over.transformedFrom;
        }
    }

    /** Every number on the line, as transform targets. -1 means "none here". */
    private static void collectTransforms(Def def, String line) {
        Matcher n = NUMBER.matcher(line);
        while (n.find()) {
            def.transforms.add(Integer.parseInt(n.group()));
        }
    }

    /** One layer's file, parsed on its own. */
    private Def readOne(int id, Path file) {
        Def def = new Def(id);
        try {
            def.file = file;
            boolean inActions = false;
            boolean inTransforms = false;
            boolean inModels = false;
            boolean inRecolours = false;
            boolean inRetextures = false;
            boolean inModelSize = false;
            StringBuilder modelSize = new StringBuilder();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (inModelSize) {
                    modelSize.append(t);
                    if (t.contains("]")) {
                        applyModelSize(def, modelSize.toString());
                        inModelSize = false;
                    }
                    continue;
                }
                if (t.startsWith("actions")) {
                    inActions = true;
                    continue;
                }
                if (inRecolours) {
                    if (t.startsWith("]")) {
                        inRecolours = false;
                        continue;
                    }
                    collectPairs(def.recolours, t);
                    continue;
                }
                if (inRetextures) {
                    if (t.startsWith("]")) {
                        inRetextures = false;
                        continue;
                    }
                    collectPairs(def.retextures, t);
                    continue;
                }
                if (inTransforms) {
                    if (t.startsWith("]")) {
                        inTransforms = false;
                        continue;
                    }
                    collectTransforms(def, t);
                    continue;
                }
                if (inModels) {
                    if (t.startsWith("]")) {
                        inModels = false;
                        continue;
                    }
                    collectModels(def, t);
                    continue;
                }
                if (inActions) {
                    if (t.startsWith("]")) {
                        inActions = false;
                        continue;
                    }
                    Matcher a = ACTION.matcher(t);
                    if (a.matches() && !a.group(1).isBlank()) {
                        def.actions.add(a.group(1));
                    }
                    continue;
                }
                Matcher m = NAME.matcher(t);
                if (m.find()) {
                    def.name = m.group(1);
                    continue;
                }
                m = COMBAT.matcher(t);
                if (m.find()) {
                    def.combatLevel = Integer.parseInt(m.group(1));
                    continue;
                }
                m = SIZE_PAIR.matcher(t);
                if (m.find()) {
                    def.width = tiles(m.group(1));
                    def.height = tiles(m.group(2));
                    continue;
                }
                m = TRANSFORMS_START.matcher(t);
                if (m.find()) {
                    String rest = m.group(1);
                    int close = rest.indexOf(']');
                    // One line carries the whole array; the wrapped form leaves
                    // nothing after the bracket and continues below.
                    collectTransforms(def, close >= 0 ? rest.substring(0, close) : rest);
                    inTransforms = close < 0;
                    continue;
                }
                m = MODELS_START.matcher(t);
                if (m.find()) {
                    inModels = true;
                    collectModels(def, m.group(1));
                    if (m.group(1).contains("]") && !m.group(1).endsWith("[")) {
                        inModels = !t.trim().endsWith("]") || t.trim().equals("models = [");
                    }
                    if (t.trim().endsWith("]")
                            && !t.trim().endsWith("[]")
                            && t.chars().filter(c -> c == ']').count()
                                    >= t.chars().filter(c -> c == '[').count()) {
                        inModels = false;
                    }
                    continue;
                }
                m = SCALE_W.matcher(t);
                if (m.find()) {
                    def.scaleWidth = Integer.parseInt(m.group(1));
                    continue;
                }
                m = SCALE_H.matcher(t);
                if (m.find()) {
                    def.scaleHeight = Integer.parseInt(m.group(1));
                    continue;
                }
                if (RECOLOUR.matcher(t).find()) {
                    inRecolours = true;
                    collectPairs(def.recolours, t);
                    continue;
                }
                if (RETEXTURE.matcher(t).find()) {
                    inRetextures = true;
                    collectPairs(def.retextures, t);
                    continue;
                }
                m = MODEL_SIZE.matcher(t);
                if (m.find()) {
                    inModelSize = true;
                    modelSize.setLength(0);
                    modelSize.append(m.group(1));
                    if (t.contains("]")) {
                        applyModelSize(def, modelSize.toString());
                        inModelSize = false;
                    }
                    continue;
                }
                if (ROTATED.matcher(t).find()) {
                    def.rotated = true;
                    continue;
                }
                m = SIZE_ONE.matcher(t);
                if (m.find()) {
                    // Npcs store one number; objects store a width/height pair.
                    def.width = def.height = Integer.parseInt(m.group(1));
                }
            }
            return def;
        } catch (Exception ex) {
            return def;
        }
    }
}
