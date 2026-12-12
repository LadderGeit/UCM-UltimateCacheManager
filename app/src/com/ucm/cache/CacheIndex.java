package com.ucm.cache;

/**
 * The cache's indexes (the {@code main_file_cache.idx} files) and the config archives inside {@link
 * #CONFIG}, by what they hold, as revision 241 numbers them. Ints rather than an enum because every
 * reader ({@link Js5Cache}, RuneLite's library) takes them as numbers.
 */
public final class CacheIndex {
    public static final int FRAMES = 0;
    public static final int FRAME_MAPS = 1;
    public static final int CONFIG = 2;
    public static final int INTERFACES = 3;
    public static final int MAPS = 5;
    public static final int MODELS = 7;
    public static final int SPRITES = 8;
    public static final int TEXTURES = 9;
    public static final int BINARY = 10;
    public static final int FONTS = 13;

    /** The index holding every other index's reference table. */
    public static final int REFERENCE = 255;

    /** The archives of {@link #CONFIG}. */
    public static final class Config {
        public static final int UNDERLAYS = 1;
        public static final int OVERLAYS = 4;
        public static final int OBJECTS = 6;
        public static final int NPCS = 9;
        public static final int ITEMS = 10;
        public static final int ANIMATIONS = 12;

        /** World map areas: their names and map icons. */
        public static final int AREAS = 35;

        private Config() {}
    }

    /**
     * The files of a {@link #MAPS} group as the server packs them, one group per region by region
     * id: its terrain and its objects.
     */
    public static final int MAP_TERRAIN_FILE = 0;

    public static final int MAP_OBJECTS_FILE = 1;

    private CacheIndex() {}
}
