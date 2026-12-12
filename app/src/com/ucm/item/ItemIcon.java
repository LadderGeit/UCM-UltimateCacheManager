package com.ucm.item;

import com.ucm.model.rl.ItemSpriteFactory;
import com.ucm.model.rl.ModelProvider;
import com.ucm.model.rl.ModelRasteriser;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Inventory icons drawn the way the game draws them.
 *
 * <p>{@link ItemRenderer} exists to be turned and looked at: it fits the model to the panel, lights
 * it so the shape reads, and lets you spin it. That is the right thing for inspecting a model and
 * the wrong thing for answering "what will this look like in my inventory", because the client does
 * none of it. It renders at a fixed 36x32 through a fixed projection, positioned only by the item's
 * own {@code zoom2d} and rotations, and clips whatever does not fit - which is why a badly-zoomed
 * item looks badly zoomed in game.
 *
 * <p>So this asks the client's own code instead. {@code ItemSpriteFactory} is vendored from
 * RuneLite and is the same pipeline, which brings textures with it: the infernal cape's lava, the
 * max capes, the infernal weapons. Those faces were always there, but a renderer that draws {@code
 * faceColors} alone can only show them flat.
 *
 * <p>Icons are cached by item and quantity. The cache is keyed on nothing else, so anything that
 * edits an item must call {@link #invalidate(int)} - a preview that quietly kept showing the old
 * colours would be worse than a slow one.
 */
public final class ItemIcon {

    /**
     * What the client passes for an inventory slot.
     *
     * <p>These were 0 and 0, and the comment claimed that was what the client used - it is not. An
     * item icon in game is drawn with a one pixel black outline and a drop shadow behind it, and
     * without them every icon in the app read as slightly wrong in a way that was hard to name:
     * flatter, and bleeding into whatever it sat on.
     *
     * <p>3153952 is 0x302020, the shadow the client itself passes.
     */
    private static final int BORDER = 1;

    private static final int SHADOW = 3153952;

    private final ItemCache cache;
    private final CacheItemProvider saved;
    private final CacheItemProvider editing;
    private final CacheSpriteProvider sprites;
    private final CacheTextureProvider textures;
    private final ModelProvider models;

    /** Same pipeline, free camera - for the Model view and the magnified icon. */
    private final ModelRasteriser rasteriser;

    private final Map<Long, BufferedImage> icons = new LinkedHashMap<>();

    /** The last live render, memoised on the exact text it was drawn from. */
    private String liveKey;

    private BufferedImage liveIcon;

    public ItemIcon(ItemCache cache) {
        this.cache = cache;
        // Two item providers rather than one, so an item open in the editor
        // cannot leak its unsaved state into anyone else's icon.
        this.saved = new CacheItemProvider(cache);
        this.editing = new CacheItemProvider(cache);
        this.sprites = new CacheSpriteProvider(cache);
        this.textures = new CacheTextureProvider(cache);
        // Deliberately the un-shared model: the factory resizes, recolours and
        // retextures whatever it is given, so a cached one would drift.
        this.models = cache::freshModel;
        this.rasteriser = new ModelRasteriser(editing, models, sprites, textures);
    }

    /**
     * The 36x32 icon for an item as it is saved on disk, or null when it has no drawable model.
     *
     * @param quantity how many are in the slot, which can select a different model entirely - coins
     *     and arrows change appearance as they stack
     */
    public BufferedImage icon(int itemId, int quantity) {
        long key = ((long) itemId << Integer.SIZE) | Integer.toUnsignedLong(quantity);
        if (icons.containsKey(key)) return icons.get(key);
        BufferedImage image = render(saved, itemId, quantity);
        icons.put(key, image);
        return image;
    }

    public BufferedImage icon(int itemId) {
        return icon(itemId, 1);
    }

    /**
     * The icon's view of an item being edited, drawn {@code scale} times larger.
     *
     * <p>For the magnified panel beside the inventory grid. Rendering it big beats magnifying the
     * 36x32 buffer - same camera, same textures, real pixels instead of squares - so what you judge
     * a recolour by is sharp.
     */
    public BufferedImage large(int itemId, ItemCache.ItemEntry entry, int scale) {
        return rasterise(itemId, entry, r -> r.iconFraming(itemId, entry.patchText(), scale));
    }

    /**
     * An item being edited, turned by {@code yaw} and {@code pitch} and sized to fill the panel.
     * This is what Model mode draws.
     */
    public BufferedImage freeLook(
            int itemId,
            ItemCache.ItemEntry entry,
            int yaw,
            int pitch,
            double zoom,
            int panX,
            int panY,
            int width,
            int height) {
        return rasterise(
                itemId,
                entry,
                r ->
                        r.freeLook(
                                itemId,
                                entry.patchText(),
                                yaw,
                                pitch,
                                zoom,
                                panX,
                                panY,
                                width,
                                height));
    }

    /**
     * An item being edited, as a model for a graphics card to draw - see {@link
     * ModelRasteriser#mesh}. Null when it has no drawable model.
     */
    public ModelRasteriser.Mesh mesh(int itemId, ItemCache.ItemEntry entry) {
        editing.useLive(itemId, entry);
        editing.beginRender();
        try {
            return rasteriser.mesh(itemId);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            String message = e.toString();
            if (!message.equals(lastRenderFailure)) {
                lastRenderFailure = message;
                System.err.println("model export failed: " + message);
            }
            return null;
        }
    }

    /** The rasteriser, for the colour table and texels a mesh is drawn with. */
    public ModelRasteriser rasteriser() {
        return rasteriser;
    }

    /** Shared plumbing: point the provider at the edit in progress, then draw. */
    private BufferedImage rasterise(int itemId, ItemCache.ItemEntry entry, Shot shot) {
        editing.useLive(itemId, entry);
        editing.beginRender();
        try {
            return shot.take(rasteriser);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // Still swallowed - one bad model should not take the editor with
            // it - but no longer in silence. Rendering runs on every frame of a
            // drag, so the same fault would print hundreds of times a second;
            // only a change of message is worth saying out loud. A real bug hid
            // behind this for a while, and an empty panel is not a symptom
            // anyone can act on.
            String message = e.toString();
            if (!message.equals(lastRenderFailure)) {
                lastRenderFailure = message;
                System.err.println("preview render failed: " + message);
            }
            return null;
        }
    }

    /** Last render failure reported, so a repeat does not flood the console. */
    private String lastRenderFailure;

    private interface Shot {
        BufferedImage take(ModelRasteriser rasteriser) throws IOException;
    }

    /**
     * The face under a pixel of the last {@link #freeLook} render, or -1.
     *
     * <p>Resolved from the render that is already on screen, so a click can only ever pick the face
     * you can see.
     */
    public int faceAt(int x, int y) {
        return rasteriser.faceAt(x, y);
    }

    /**
     * The camera the last {@link #freeLook} render used, for drawing a ground grid the item
     * actually sits on. Null before the first one.
     */
    public com.ucm.model.rl.Projection lastProjection() {
        return rasteriser.lastProjection();
    }

    /** Bounding radius of the model in that render, in the model's own units. */
    public int lastRadius() {
        return rasteriser.lastRadius();
    }

    /** Where the last render put a vertex - see {@code ModelRasteriser}. */
    public int[] lastVertexScreen(int index) {
        return rasteriser.lastVertexScreen(index);
    }

    /** Depth per vertex from the last render - see {@code ModelRasteriser}. */
    public int[] lastVertexDepths() {
        return rasteriser.lastVertexDepths();
    }

    /** The depth each face was ordered by, or MIN_VALUE if it was not drawn. */
    public int[] lastFaceDepths() {
        return rasteriser.lastFaceDepths();
    }

    /** How many vertices that render had. */
    public int lastVertexCount() {
        return rasteriser.lastVertexCount();
    }

    /**
     * The icon for an item being edited, unsaved changes included.
     *
     * <p>Memoised on the patch text itself rather than on a dirty flag, so it redraws exactly when
     * something actually changed and not once per repaint.
     */
    public BufferedImage iconFor(int itemId, ItemCache.ItemEntry entry, int quantity) {
        String key = itemId + ":" + quantity + ":" + entry.patchText();
        if (key.equals(liveKey)) return liveIcon;
        editing.useLive(itemId, entry);
        liveIcon = render(editing, itemId, quantity);
        liveKey = key;
        return liveIcon;
    }

    /**
     * The same render with the border and shadow left off.
     *
     * <p>Both are drawn over the finished 36x32 sprite, and the magnified view leaves them off on
     * purpose: a one pixel outline blown up six times is not what you want between you and a
     * recolour. TextureTests compares this against the rasteriser rather than the decorated icon,
     * so what it proves stays a fact about the render and not about the decoration.
     */
    public BufferedImage undecorated(int itemId, ItemCache.ItemEntry entry, int quantity) {
        editing.useLive(itemId, entry);
        return render(editing, itemId, quantity, 0, 0);
    }

    private BufferedImage render(CacheItemProvider items, int itemId, int quantity) {
        return render(items, itemId, quantity, BORDER, SHADOW);
    }

    private BufferedImage render(
            CacheItemProvider items, int itemId, int quantity, int border, int shadow) {
        items.beginRender(); // arms the template-cycle guard; see CacheItemProvider
        try {
            return ItemSpriteFactory.createSprite(
                    items, models, sprites, textures, itemId, quantity, border, shadow, false);
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // A malformed model should cost one icon, not the editor. The model
            // preview stays available and will show the same item unrendered.
            return null;
        }
    }

    /** Forgets one item, after it was edited or saved. */
    public void invalidate(int itemId) {
        saved.invalidate(itemId);
        editing.invalidate(itemId);
        icons.keySet().removeIf(key -> (int) (key >> Integer.SIZE) == itemId);
        liveKey = null;
    }

    /** Forgets everything, for a cache folder change or a manual refresh. */
    public void invalidate() {
        saved.invalidate();
        editing.invalidate();
        rasteriser.invalidate();
        icons.clear();
        liveKey = null;
        liveIcon = null;
    }

    public ItemCache cache() {
        return cache;
    }
}
