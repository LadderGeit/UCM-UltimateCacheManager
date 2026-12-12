package com.ucm.item;

import com.ucm.model.rl.ItemDefinition;
import com.ucm.model.rl.ItemProvider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Item TOMLs in the shape {@code ItemSpriteFactory} expects.
 *
 * <p>A key the dump left out means "the client's default", so anything absent is simply not
 * assigned and {@link ItemDefinition}'s own initialisers stand. That is why nothing here writes a
 * fallback: {@code resizeX} is already 128 and {@code zoom2d} already 2000, and re-stating those
 * would only create a second place for them to disagree.
 *
 * <p>Two keys change shape on the way across. The TOML stores recolours and retextures as {@code
 * [[from, to]]} pairs, while the client wants two parallel arrays it can walk by index. Their
 * values are written unsigned - up to 65,480 in this cache - and narrowing them to {@code short}
 * wraps them negative, which is exactly right: the model's own colours are shorts, and the
 * comparison has to happen in the same width to match.
 */
public final class CacheItemProvider implements ItemProvider {

    /** An item's stack variants (count_obj, count_co): the definition reads this many. */
    private static final int STACK_VARIANTS = 10;

    private final ItemCache cache;
    private final Map<Integer, ItemDefinition> built = new HashMap<>();

    private ItemCache.ItemEntry live;
    private int liveId = -1;

    /** Items already visited by the render in progress. See {@link #provide(int)}. */
    private final Set<Integer> resolving = new HashSet<>();

    public CacheItemProvider(ItemCache cache) {
        this.cache = cache;
    }

    /** Drops everything remembered, for after an edit is saved. */
    public void invalidate() {
        built.clear();
    }

    public void invalidate(int itemId) {
        built.remove(itemId);
    }

    /**
     * Reads one item from an in-progress edit rather than from disk.
     *
     * <p>Without this a preview would show the last saved state, which is the one thing it must
     * never do - the reason to look at it is to see the change you have not committed yet. Only the
     * named id is redirected, so a noted or placeholder item this one points at still resolves
     * normally.
     */
    public void useLive(int itemId, ItemCache.ItemEntry entry) {
        this.liveId = itemId;
        this.live = entry;
    }

    /**
     * Starts a render, forgetting which items the previous one visited.
     *
     * <p>See {@link #provide(int)} - the cycle guard is scoped to a single icon, because "already
     * seen" only means anything within one.
     */
    public void beginRender() {
        resolving.clear();
    }

    /**
     * The item, or a bare definition when it cannot be read.
     *
     * <p>Never null: the factory dereferences the result immediately, and an item that renders as
     * nothing is a better outcome than a crash inside the renderer, where there would be no context
     * to explain it.
     *
     * <h2>Template cycles</h2>
     *
     * An item that names a placeholder or noted template sends the factory off to render that other
     * item first, and it assumes the chain ends - a real item points at its placeholder, the
     * placeholder points back but has no template of its own, so it stops after one hop.
     *
     * <p>82 items used to never reach that stop, and the cache was blamed for it. It was this
     * reader's fault. They are all custom ids reusing a slot that stock OSRS had filled with a bare
     * placeholder shell: {@code 0_jagex} item 30004 carries only {@code placeholder_id} and {@code
     * placeholder_template_id = 14401}, and the patch layer redefines 30004 as a real item without
     * restating either key. {@link ItemCache} then merged the layers key by key, so the custom item
     * stayed flagged as a placeholder pointing at 30008, which points back.
     *
     * <p>Settled since, against the packed cache: layers replace whole files and the packer never
     * merges their contents, so a patch that redefines an id inherits nothing at all - see {@code
     * PatchTests}. With reads following that rule, no item in this cache combines a template id
     * with a model or a name, which is also true of all 9,076 stock shells. The cycle cannot arise
     * from layering any more.
     *
     * <p>The guard below stays regardless: a hand-written patch can still name a template and a
     * model together, and unbounded recursion here does not stop politely.
     *
     * <p>Unbounded recursion here does not stop politely at a stack overflow: every level allocates
     * a model, so it exhausts the heap and takes the whole application down. The second time one
     * render asks for the same item, the template links are cut and it draws as itself - which is
     * also the more useful answer, since an item that reads as a placeholder by inheritance is one
     * you want to look at normally rather than as a ghost of its own ghost.
     */
    @Override
    public ItemDefinition provide(int itemId) {
        if (resolving.add(itemId)) return resolve(itemId);

        ItemDefinition def = fresh(itemId);
        def.placeholderTemplateId = -1;
        def.notedTemplate = -1;
        def.boughtTemplateId = -1;
        return def;
    }

    /**
     * Templates are followed here and nowhere else.
     *
     * <p>{@link #provide} has two paths: this one, guarded so an id resolves at most once per
     * render, and a fallback that cuts the template links to break a cycle. Linking during {@code
     * build} put it on both, so the fallback recursed into the very templates it was about to
     * discard - the placeholder loop that used to exhaust the heap came back as a ten-second
     * render.
     */
    private ItemDefinition resolve(int itemId) {
        if (itemId == liveId && live != null) {
            ItemDefinition live = build(itemId, this.live);
            linkTemplates(live);
            return live;
        }
        ItemDefinition cached = built.get(itemId);
        if (cached != null) return cached;
        ItemDefinition def = fresh(itemId);
        built.put(itemId, def);
        linkTemplates(def);
        return def;
    }

    /** A new definition every time, never the shared one - callers mutate it. */
    private ItemDefinition fresh(int itemId) {
        if (itemId == liveId && live != null) return build(itemId, live);
        try {
            return build(itemId, cache.load(itemId));
        } catch (IOException e) {
            ItemDefinition def = new ItemDefinition(); // no model, rather than no preview
            def.id = itemId;
            return def;
        }
    }

    private ItemDefinition build(int itemId, ItemCache.ItemEntry entry) {
        ItemDefinition def = new ItemDefinition();
        def.id = itemId;
        fill(def, entry);
        return def;
    }

    /**
     * Resolves a template-backed item into something drawable.
     *
     * <p>A noted item's TOML is three lines - its id, the item it notes, and the template. It has
     * no model, no name and no rotation of its own, because in the client all of that is copied off
     * the template at load time. Skip that step and {@code inventoryModel} stays at its default of
     * 0, which is a real model: a head. The noted adamantite bar was rendering as a face with a bar
     * drawn over it, and the name column was blank.
     *
     * <p>{@code linkNote} and friends were vendored along with the rest of the client code and
     * simply never called. They still leave the template id set, which matters - the factory keys
     * off it to composite the small base item on top of the parchment.
     */
    private void linkTemplates(ItemDefinition def) {
        if (def.notedTemplate != -1 && def.notedID != -1) {
            def.linkNote(provide(def.notedTemplate), provide(def.notedID));
        } else if (def.boughtTemplateId != -1 && def.boughtId != -1) {
            def.linkBought(provide(def.boughtTemplateId), provide(def.boughtId));
        } else if (def.placeholderTemplateId != -1
                && def.placeholderId != -1
                && def.inventoryModel <= 0) {
            // Only for an item with no model of its own. linkPlaceholder
            // overwrites the model, zoom and angles with the template's, which
            // is right for a real placeholder and destroys anything else.
            //
            // A patch layer adds fields, it does not replace the entry, so when
            // a server repurposes a placeholder slot into a real item the stale
            // placeholder_template_id survives the merge. Twisted bow (elder)
            // sits in slot 30036 whose stock entry is a placeholder stub: its
            // model 58974 was being replaced by template 14401's model 596 at
            // zoom 3000, and the preview drew nothing. 107 items in this cache
            // are in that position; the other 8,969 placeholders have no model
            // and still link exactly as before.
            def.linkPlaceholder(provide(def.placeholderTemplateId), provide(def.placeholderId));
        } else if (def.placeholderTemplateId != -1 && def.inventoryModel > 0) {
            // Declining to link was only half of it. ItemSpriteFactory reads
            // placeholderTemplateId again on its own account - it is what tells
            // the factory to draw the ghosted bank-placeholder treatment rather
            // than the item - so leaving the stale id set meant an item with a
            // perfectly good model of its own still came out as a placeholder.
            //
            // Twisted bow (elder), 30036: model 58974 resolved correctly and
            // then drew as a ghost, while its sibling 30037 - the same slot
            // shape without an inherited template - drew normally. The Item
            // Manager never showed it because its 3D view goes straight to the
            // model and never asks the factory.
            //
            // Cleared rather than special-cased downstream: an item that has a
            // model is not a placeholder, whatever the merge left behind, and
            // every reader of this definition should see that same answer.
            def.placeholderTemplateId = -1;
        }
    }

    private void fill(ItemDefinition def, ItemCache.ItemEntry e) {
        def.name = string(e, "name", def.name);
        def.examine = string(e, "examine", def.examine);
        def.cost = integer(e, "cost", def.cost);
        def.isTradeable = bool(e, "is_tradeable", def.isTradeable);
        // Stored as a flag, held as a count - the client treats any non-zero the same.
        def.stackable = bool(e, "stackable", def.stackable != 0) ? 1 : 0;
        def.members = bool(e, "members", def.members);

        def.inventoryModel = integer(e, "inventory_model", def.inventoryModel);
        def.zoom2d = integer(e, "zoom2d", def.zoom2d);
        def.xan2d = integer(e, "xan2d", def.xan2d);
        def.yan2d = integer(e, "yan2d", def.yan2d);
        def.zan2d = integer(e, "zan2d", def.zan2d);
        def.xOffset2d = integer(e, "x_offset2d", def.xOffset2d);
        def.yOffset2d = integer(e, "y_offset2d", def.yOffset2d);

        def.resizeX = integer(e, "resize_x", def.resizeX);
        def.resizeY = integer(e, "resize_y", def.resizeY);
        def.resizeZ = integer(e, "resize_z", def.resizeZ);
        def.ambient = integer(e, "ambient", def.ambient);
        def.contrast = integer(e, "contrast", def.contrast);

        short[][] colours = split(e.pairs("replace_color"));
        if (colours != null) {
            def.colorFind = colours[0];
            def.colorReplace = colours[1];
        }

        short[][] textures = split(e.pairs("replace_texture"));
        if (textures != null) {
            def.textureFind = textures[0];
            def.textureReplace = textures[1];
        }

        String[] interfaceOptions = strings(e, "interface_options");
        if (interfaceOptions != null) def.interfaceOptions = interfaceOptions;
        String[] options = strings(e, "options");
        if (options != null) def.options = options;

        def.maleModel0 = integer(e, "male_model_0", def.maleModel0);
        def.maleModel1 = integer(e, "male_model_1", def.maleModel1);
        def.maleModel2 = integer(e, "male_model_2", def.maleModel2);
        def.maleOffset = integer(e, "male_offset", def.maleOffset);
        def.maleHeadModel = integer(e, "male_head_model_0", def.maleHeadModel);
        def.maleHeadModel2 = integer(e, "male_head_model_1", def.maleHeadModel2);

        def.femaleModel0 = integer(e, "female_model_0", def.femaleModel0);
        def.femaleModel1 = integer(e, "female_model_1", def.femaleModel1);
        def.femaleModel2 = integer(e, "female_model_2", def.femaleModel2);
        def.femaleOffset = integer(e, "female_offset", def.femaleOffset);
        def.femaleHeadModel = integer(e, "female_head_model_0", def.femaleHeadModel);
        def.femaleHeadModel2 = integer(e, "female_head_model_1", def.femaleHeadModel2);

        // The dump numbers these from zero; the client's fields from one.
        def.wearPos1 = integer(e, "wear_pos_0", def.wearPos1);
        def.wearPos2 = integer(e, "wear_pos_1", def.wearPos2);
        def.wearPos3 = integer(e, "wear_pos_2", def.wearPos3);

        def.category = integer(e, "category", def.category);
        def.weight = integer(e, "weight", def.weight);
        def.team = integer(e, "team", def.team);
        def.shiftClickDropIndex = integer(e, "shift_click_drop_index", def.shiftClickDropIndex);

        def.notedID = integer(e, "noted_id", def.notedID);
        def.notedTemplate = integer(e, "noted_template", def.notedTemplate);
        def.boughtId = integer(e, "bought_id", def.boughtId);
        def.boughtTemplateId = integer(e, "bought_template_id", def.boughtTemplateId);
        def.placeholderId = integer(e, "placeholder_id", def.placeholderId);
        def.placeholderTemplateId =
                integer(e, "placeholder_template_id", def.placeholderTemplateId);

        // The client walks all ten stack thresholds without checking the length.
        // The dump always writes ten, but this editor exists so people can hand-
        // edit these files, and a short list should not crash the preview.
        def.countCo = tenWide(integers(e, "count_co"));
        def.countObj = tenWide(integers(e, "count_obj"));
    }

    // --- values -------------------------------------------------------------

    private static String string(ItemCache.ItemEntry e, String key, String fallback) {
        String v = e.getString(key);
        return v == null ? fallback : v;
    }

    private static int integer(ItemCache.ItemEntry e, String key, int fallback) {
        Integer v = e.getInt(key);
        return v == null ? fallback : v;
    }

    private static boolean bool(ItemCache.ItemEntry e, String key, boolean fallback) {
        String v = e.raw(key);
        return v == null ? fallback : v.trim().equals("true");
    }

    /** {@code [[from, to], ...]} as the two parallel arrays the client walks. */
    private static short[][] split(List<int[]> pairs) {
        if (pairs == null || pairs.isEmpty()) return null;
        short[] find = new short[pairs.size()];
        short[] replace = new short[pairs.size()];
        for (int i = 0; i < pairs.size(); i++) {
            find[i] = (short) pairs.get(i)[0];
            replace[i] = (short) pairs.get(i)[1];
        }
        return new short[][] {find, replace};
    }

    private static final Pattern QUOTED = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** A list of quoted strings; the dump's empty string means "no option". */
    private static String[] strings(ItemCache.ItemEntry e, String key) {
        String raw = e.raw(key);
        if (raw == null) return null;
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED.matcher(raw);
        while (m.find()) {
            String s = m.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
            out.add(s.isEmpty() ? null : s);
        }
        return out.toArray(new String[0]);
    }

    private static int[] tenWide(int[] values) {
        if (values == null || values.length >= STACK_VARIANTS) return values;
        int[] padded = new int[STACK_VARIANTS];
        System.arraycopy(values, 0, padded, 0, values.length);
        return padded;
    }

    private static int[] integers(ItemCache.ItemEntry e, String key) {
        String raw = e.raw(key);
        if (raw == null) return null;
        List<Integer> out = new ArrayList<>();
        Matcher m = Pattern.compile("-?\\d+").matcher(raw);
        while (m.find()) out.add(Integer.parseInt(m.group()));
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }
}
