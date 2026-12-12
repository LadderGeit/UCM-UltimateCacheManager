package com.ucm.login;

import com.ucm.cache.Container;
import com.ucm.cache.Sprites;
import com.ucm.render.Rgb;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The login screen, as a set of pictures that can be looked at and moved.
 *
 * <h2>Where any of this comes from</h2>
 *
 * <p>The screen itself is drawn by the game client, whose code ships as an already-injected jar -
 * so none of the layout below was read out of it. What <em>was</em> read out of it is the list: the
 * class that draws the title screen names every sprite it uses, and that list is what {@link Piece}
 * enumerates. Nothing here is a guess about which pieces exist.
 *
 * <p>Two of the numbers are not guesses either. The background is 383 wide and 503 tall, the
 * client's title canvas is 765 by 503, and 383 x 2 - 1 is exactly 765 - so the background is drawn
 * twice, the second copy mirrored, and the canvas is the size it is because of the picture rather
 * than the other way round.
 *
 * <p>The <em>positions</em> are seeds. Centred ones are arithmetic and can be trusted; the rest are
 * a starting point, which is why they are stored per cache and can be moved. Treat a fresh layout
 * as a first draft to correct against the running client, not as a description of it.
 */
public final class TitleScreen {

    /** The client's title canvas, and the reason it is this size. */
    public static final int WIDTH = 765;

    public static final int HEIGHT = 503;

    /** The background picture's width: drawn twice, the second mirrored, to fill {@link #WIDTH}. */
    public static final int BACKGROUND_WIDTH = (WIDTH + 1) / 2;

    /** The two text colours the client draws this screen in, read from its draw calls. */
    private static final int WHITE = 0xFFFFFF, YELLOW = 0xFFFF00;

    /** Colours in a layout file are written as hex. */
    private static final int HEX = 16;

    /**
     * Where the client puts each piece, in pixels: from the canvas's edges, or from the title box's
     * top-left for what sits in the box.
     */
    private static final class At {
        static final int LOGO_Y = 20;

        /** Not the middle of the canvas: the box sits a little below it, under the logo. */
        static final int BOX_Y = 168;

        static final int LEFT_BUTTON_X = 29, RIGHT_BUTTON_X = 189, BUTTONS_Y = 103;
        static final int LARGE_BUTTON_Y = 40, PLAY_NOW_Y = 60, WELCOME_Y = 70;

        /** The margin round the canvas, and the world button's and mute toggle's from the sides. */
        static final int EDGE = 8, SIDE = 6;

        static final int WORLD_BACK_Y = 8,
                WORLD_FLAGS_Y = 40,
                WORLD_STARS_Y = 72,
                WORLD_ARROWS_Y = 96;

        /** The world's name and the "Click to switch" hint, down from the world button's top. */
        static final int WORLD_NAME_Y = 3, WORLD_HINT_Y = 18;

        private At() {}
    }

    /** Fields of a piece's row in a layout file: x, y, shown, and whether it was moved. */
    private static final class Row {
        static final int X = 0, Y = 1, SHOWN = 2, MOVED = 3;

        private Row() {}
    }

    /** The index and archive holding the background jpeg. */
    private static final int BINARY_INDEX = com.ucm.cache.CacheIndex.BINARY;

    private static final String BACKGROUND = "title.jpg";

    /**
     * Everything the title screen draws.
     *
     * <p>Taken from the string constants of the client class that draws it, so this is the real set
     * rather than the obvious ones. Several are only shown in a mode this server does not run - the
     * seasonal and deadman logos, the speedrunning one - and they are here because being able to
     * see what a cache holds for them is the point of the editor.
     */
    public enum Piece {
        LOGO("logo", "Logo", true),
        LOGO_DEADMAN("logo_deadman_mode", "Logo - deadman", false),
        LOGO_SEASONAL("logo_seasonal_mode", "Logo - seasonal", false),
        LOGO_SPEEDRUN("logo_speedrunning", "Logo - speedrunning", false),
        TITLEBOX("titlebox", "Login box", true),
        TITLEBUTTON("titlebutton", "Button", true),
        TITLEBUTTON_LARGE("titlebutton_large", "Button - large", false),
        PLAY_NOW("play_now_text", "\"Play now\" text", false),
        MUTE("title_mute", "Mute toggle", true),
        RUNES("runes", "Runes", false),
        WORLD_BUTTON("sl_button", "World select button", true),
        WORLD_BACK("sl_back", "World list row", false),
        WORLD_FLAGS("sl_flags", "World list flags", false),
        WORLD_STARS("sl_stars", "World list stars", false),
        WORLD_ARROWS("sl_arrows", "World list arrows", false),
        LEFT_ARROW("leftarrow", "Left arrow", false),
        RIGHT_ARROW("rightarrow", "Right arrow", false),

        // The words. Not sprites - the client draws these with a cache font, so
        // no amount of looking through the sprite tree would have found them,
        // and a preview without them is missing the half of the box a player
        // actually reads.
        // Colours read out of the client's draw calls, not matched by eye. The
        // welcome line is pure yellow; everything else on this screen is white.
        TEXT_WELCOME("Welcome to RuneScape", YELLOW, com.ucm.render.CacheFont.BOLD),
        TEXT_NEW_USER("New User", WHITE, com.ucm.render.CacheFont.BOLD),
        TEXT_EXISTING_USER("Existing User", WHITE, com.ucm.render.CacheFont.BOLD),
        TEXT_WORLD("World 1", WHITE, com.ucm.render.CacheFont.BOLD),
        TEXT_SWITCH("Click to switch", WHITE, com.ucm.render.CacheFont.SMALL);

        /** The name the cache stores the sprite under, or null for text. */
        public final String cacheName;

        /** What to call it in a list a person reads. */
        public final String label;

        /** Whether a fresh layout shows it. */
        public final boolean onByDefault;

        /** The words, for a text piece; null for a sprite. */
        public final String defaultText;

        public final int defaultColour;
        public final int defaultFont;

        Piece(String cacheName, String label, boolean onByDefault) {
            this.cacheName = cacheName;
            this.label = label;
            this.onByDefault = onByDefault;
            this.defaultText = null;
            this.defaultColour = WHITE;
            this.defaultFont = com.ucm.render.CacheFont.REGULAR;
        }

        Piece(String text, int colour, int font) {
            this.cacheName = null;
            // The words name it: a list row reading "New User" says more than
            // one reading "Text 2" ever could.
            this.label = "\"" + text + "\"";
            this.onByDefault = true;
            this.defaultText = text;
            this.defaultColour = colour;
            this.defaultFont = font;
        }

        public boolean isText() {
            return defaultText != null;
        }
    }

    /** One placed picture. Several pieces can appear more than once. */
    public static final class Placed {
        public final Piece piece;

        /** Which of them, when a piece is placed more than once. */
        public final int copy;

        public final int spriteId;
        public final int frame;
        public final BufferedImage image;

        /** Which layer the artwork was read from, or null when there is none. */
        public final String layer;

        /** Whether a patch layer really replaces it, rather than repeating it. */
        public final boolean overridden;

        public int x;
        public int y;
        public boolean shown;

        /**
         * Whether someone moved this, as opposed to the editor seeding it.
         *
         * <p>The difference matters on the next release. A seeded position is the editor's best
         * guess and improves when a better one is found; a moved one is a decision and must
         * survive. Without the distinction, saving the layout froze every guess in place - so a
         * correction to the seeds could never reach anyone who had already opened the editor once,
         * which is everyone.
         */
        public boolean moved;

        /** The words, when this is a text piece; null when it is a sprite. */
        public String text;

        /**
         * The words last written into a client jar, or null if never.
         *
         * <p>Without this, applying twice fails the second time: the patcher searches the jar for
         * what the client originally said, and after the first apply the client no longer says it.
         * What has to be searched for is whatever was put there last, which is only knowable by
         * remembering it.
         */
        public String applied;

        public int colour;
        public int font;

        /** Where the fonts are read from, so a width can be measured. */
        private Path root;

        Placed(
                Piece piece,
                int copy,
                int spriteId,
                int frame,
                BufferedImage image,
                String layer,
                boolean overridden,
                int x,
                int y,
                boolean shown) {
            this.piece = piece;
            this.copy = copy;
            this.spriteId = spriteId;
            this.frame = frame;
            this.image = image;
            this.layer = layer;
            this.overridden = overridden;
            this.x = x;
            this.y = y;
            this.shown = shown;
        }

        /** The font this piece draws with, or null when it is not text. */
        public com.ucm.render.CacheFont font() {
            return text == null ? null : com.ucm.render.CacheFont.load(root, font);
        }

        public int width() {
            if (text != null) {
                com.ucm.render.CacheFont f = font();
                return f == null ? 0 : f.width(text);
            }
            return image == null ? 0 : image.getWidth();
        }

        public int height() {
            if (text != null) {
                com.ucm.render.CacheFont f = font();
                return f == null ? 0 : f.height();
            }
            return image == null ? 0 : image.getHeight();
        }

        /** Nothing to draw: no artwork, or a font that would not read. */
        public boolean missing() {
            return text == null ? image == null : font() == null;
        }

        /** The name a list shows, with the copy number only when there is one. */
        public String label() {
            return copy == 0 ? piece.label : piece.label + " " + (copy + 1);
        }

        public String key() {
            return piece.name() + ":" + copy;
        }

        /** The words currently in a client jar, as far as this knows. */
        public String inClient() {
            return applied != null ? applied : piece.defaultText;
        }

        /**
         * What the client should end up saying, colour included.
         *
         * <p>Colour travels as a {@code <col=>} tag inside the string rather than as a patched
         * constant, which is the difference between an edit that is safe and one that is not. The
         * colour is an {@code int} in the constant pool, and pools are shared - white is one entry
         * referenced from everywhere, so changing it would recolour half the client. The font class
         * parses these tags itself, so putting the colour in the text reaches exactly the one line
         * being edited.
         *
         * <p>Left alone when the colour has not been changed, so an untouched line is written back
         * as plain text rather than gaining markup that says what it already said.
         */
        public String clientText() {
            if (text == null || colour == piece.defaultColour || text.contains("<col=")) {
                return text;
            }
            return "<col=" + String.format("%06x", colour & Rgb.MASK) + ">" + text + "</col>";
        }

        /** Whether the editor and the client disagree about this text or its colour. */
        public boolean needsApplying() {
            return text != null && !clientText().equals(inClient());
        }

        public boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width() && py < y + height();
        }
    }

    private final Path tomlRoot;
    private final BufferedImage background;
    private final List<Placed> placed = new ArrayList<>();

    /** What went wrong reading the background, for saying so rather than hiding it. */
    private final String backgroundProblem;

    private TitleScreen(Path tomlRoot, BufferedImage background, String problem) {
        this.tomlRoot = tomlRoot;
        this.background = background;
        this.backgroundProblem = problem;
    }

    /** An empty screen, for when no cache is open. */
    public static TitleScreen none() {
        return new TitleScreen(null, null, "no cache open");
    }

    /** Reads every piece of the login screen out of a cache. */
    public static TitleScreen open(Path tomlRoot) {
        if (tomlRoot == null) {
            return none();
        }
        String problem = null;
        BufferedImage bg = null;
        try {
            bg = readBackground(tomlRoot);
            if (bg == null) {
                problem = "no archive named " + BACKGROUND + " in binary/" + BINARY_INDEX;
            }
        } catch (IOException | RuntimeException e) {
            problem = String.valueOf(e.getMessage());
        }
        TitleScreen out = new TitleScreen(tomlRoot, bg, problem);
        out.seed();
        out.load();
        return out;
    }

    // --- the background ---------------------------------------------------

    /**
     * The jpeg behind everything.
     *
     * <p>Found by name rather than by number: the archive happens to be 0 in this cache, but the
     * client asks the index for {@code title.jpg} and so does this. The name is stored as a hash in
     * the sidecar, which is why the hash is what gets compared.
     */
    private static BufferedImage readBackground(Path tomlRoot) throws IOException {
        int wanted = Container.hash(BACKGROUND);
        for (Path dir : com.ucm.toml.Layers.dirs(tomlRoot, "binary")) {
            Path index = dir.resolve(String.valueOf(BINARY_INDEX));
            if (!Files.isDirectory(index)) {
                continue;
            }
            try (java.util.stream.Stream<Path> entries = Files.list(index)) {
                for (Path meta : (Iterable<Path>) entries::iterator) {
                    if (!meta.getFileName().toString().endsWith(".meta")) {
                        continue;
                    }
                    if (nameHashOf(meta) != wanted) {
                        continue;
                    }
                    Path bin =
                            meta.resolveSibling(
                                    meta.getFileName().toString().replace(".meta", ".bin"));
                    if (!Files.isRegularFile(bin)) {
                        continue;
                    }
                    byte[] payload = Container.payload(Files.readAllBytes(bin));
                    byte[][] files = Container.files(payload, Container.fileCount(bin));
                    return javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(files[0]));
                }
            }
        }
        return null;
    }

    private static int nameHashOf(Path meta) throws IOException {
        for (String line : Files.readAllLines(meta, java.nio.charset.StandardCharsets.UTF_8)) {
            String text = line.trim();
            if (!text.startsWith("name_hash")) {
                continue;
            }
            int eq = text.indexOf('=');
            if (eq < 0) {
                continue;
            }
            try {
                return (int) Long.parseLong(text.substring(eq + 1).trim());
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }

    public BufferedImage background() {
        return background;
    }

    public String backgroundProblem() {
        return backgroundProblem;
    }

    public List<Placed> pieces() {
        return placed;
    }

    public Path root() {
        return tomlRoot;
    }

    // --- the starting layout ----------------------------------------------

    /**
     * A first draft of where everything goes.
     *
     * <p>Horizontal centring is arithmetic and right by construction. The rest was corrected
     * against a screenshot of the running client, which is the only thing that can settle it - and
     * which caught two that were simply wrong: the world-select button is bottom <em>left</em> and
     * the mute toggle bottom <em>right</em>, and this had them the other way round.
     *
     * <p>Even corrected these are eyeballed to a few pixels, so they stay a starting point. Load a
     * screenshot as a reference and trace against it if the last pixel matters.
     */
    private void seed() {
        Path[] dirs = Sprites.dirs(tomlRoot);
        Map<Piece, Placed> first = new LinkedHashMap<>();
        for (Piece piece : Piece.values()) {
            if (piece.isText()) {
                Placed p = new Placed(piece, 0, -1, 0, null, null, false, 0, 0, true);
                p.root = tomlRoot;
                p.text = piece.defaultText;
                p.colour = piece.defaultColour;
                p.font = piece.defaultFont;
                p.shown = !p.missing();
                placed.add(p);
                first.put(piece, p);
                continue;
            }
            int id = Sprites.idOf(tomlRoot, piece.cacheName);
            BufferedImage img = id < 0 ? null : Sprites.png(dirs, id, 0);
            String layer = id < 0 ? null : Sprites.layerOf(tomlRoot, dirs, id, 0);
            boolean over = id >= 0 && Sprites.overridden(tomlRoot, id, 0);
            Placed p =
                    new Placed(
                            piece,
                            0,
                            id,
                            0,
                            img,
                            layer,
                            over,
                            0,
                            0,
                            piece.onByDefault && img != null);
            placed.add(p);
            first.put(piece, p);
        }

        Placed box = first.get(Piece.TITLEBOX);
        for (Piece logo :
                List.of(Piece.LOGO, Piece.LOGO_DEADMAN, Piece.LOGO_SEASONAL, Piece.LOGO_SPEEDRUN)) {
            centre(first.get(logo), At.LOGO_Y);
        }
        // Not the middle of the canvas: the box sits a little below it, which
        // is what leaves room for the logo above without crowding the bottom.
        centre(box, At.BOX_Y);

        // The two buttons in the box - "New User" and "Existing User" on a real
        // login - sitting well above the box's lower edge rather than tucked
        // into it.
        Placed left = first.get(Piece.TITLEBUTTON);
        if (!left.missing() && !box.missing()) {
            left.x = box.x + At.LEFT_BUTTON_X;
            left.y = box.y + At.BUTTONS_Y;
            Placed right =
                    new Placed(
                            Piece.TITLEBUTTON,
                            1,
                            left.spriteId,
                            0,
                            left.image,
                            left.layer,
                            left.overridden,
                            box.x + At.RIGHT_BUTTON_X,
                            left.y,
                            left.shown);
            // Beside its twin, not at the end of the list. Appended, it was
            // drawn after everything else - including the label centred on it,
            // which it then covered up.
            placed.add(placed.indexOf(left) + 1, right);
        }
        centre(first.get(Piece.TITLEBUTTON_LARGE), box.y + At.LARGE_BUTTON_Y);
        centre(first.get(Piece.PLAY_NOW), box.y + At.PLAY_NOW_Y);

        // Bottom left and bottom right, the way the client actually draws them.
        corner(first.get(Piece.WORLD_BUTTON), At.SIDE, HEIGHT - At.EDGE);
        corner(
                first.get(Piece.MUTE),
                WIDTH - At.SIDE - width(first.get(Piece.MUTE)),
                HEIGHT - At.EDGE);
        centre(first.get(Piece.RUNES), HEIGHT - At.EDGE - height(first.get(Piece.RUNES)));
        corner(first.get(Piece.LEFT_ARROW), At.EDGE, HEIGHT / 2);
        corner(
                first.get(Piece.RIGHT_ARROW),
                WIDTH - At.EDGE - width(first.get(Piece.RIGHT_ARROW)),
                HEIGHT / 2);
        corner(first.get(Piece.WORLD_BACK), At.EDGE, At.WORLD_BACK_Y);
        corner(first.get(Piece.WORLD_FLAGS), At.EDGE, At.WORLD_FLAGS_Y);
        corner(first.get(Piece.WORLD_STARS), At.EDGE, At.WORLD_STARS_Y);
        corner(first.get(Piece.WORLD_ARROWS), At.EDGE, At.WORLD_ARROWS_Y);

        // The words, centred on whatever they label. Centring is arithmetic
        // here too, so these land right rather than being eyeballed - which is
        // the one advantage text has over the sprites around it.
        centre(first.get(Piece.TEXT_WELCOME), box.y + At.WELCOME_Y);
        Placed leftButton = first.get(Piece.TITLEBUTTON);
        Placed rightButton = null;
        for (Placed q : placed) {
            if (q.piece == Piece.TITLEBUTTON && q.copy == 1) {
                rightButton = q;
            }
        }
        over(first.get(Piece.TEXT_NEW_USER), leftButton);
        over(first.get(Piece.TEXT_EXISTING_USER), rightButton);

        Placed world = first.get(Piece.WORLD_BUTTON);
        Placed name = first.get(Piece.TEXT_WORLD);
        Placed hint = first.get(Piece.TEXT_SWITCH);
        if (world != null && !world.missing()) {
            if (name != null) {
                name.x = world.x + (world.width() - name.width()) / 2;
                name.y = world.y + At.WORLD_NAME_Y;
            }
            if (hint != null) {
                hint.x = world.x + (world.width() - hint.width()) / 2;
                hint.y = world.y + At.WORLD_HINT_Y;
            }
        }
    }

    /** Centres one piece on another, which is where a label belongs. */
    private void over(Placed label, Placed host) {
        if (label == null || host == null || host.missing() || label.missing()) {
            return;
        }
        label.x = host.x + (host.width() - label.width()) / 2;
        label.y = host.y + (host.height() - label.height()) / 2;
    }

    private static int width(Placed p) {
        return p == null ? 0 : p.width();
    }

    private static int height(Placed p) {
        return p == null ? 0 : p.height();
    }

    private void centre(Placed p, int y) {
        if (p == null) {
            return;
        }
        p.x = (WIDTH - p.width()) / 2;
        p.y = y;
    }

    private void corner(Placed p, int x, int y) {
        if (p == null) {
            return;
        }
        p.x = x;
        p.y = y - p.height();
    }

    /** Puts a piece back where centring says it belongs. */
    public void centreHorizontally(Placed p) {
        p.x = (WIDTH - p.width()) / 2;
        p.moved = true;
    }

    /** Moves a piece, and remembers that a person did it. */
    public void moveTo(Placed p, int x, int y) {
        p.x = x;
        p.y = y;
        p.moved = true;
    }

    // --- drawing ----------------------------------------------------------

    /**
     * The whole screen as the client would compose it.
     *
     * <p>The background twice, the second copy mirrored, then every shown piece in the order they
     * are listed.
     */
    public BufferedImage render() {
        BufferedImage out = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setColor(java.awt.Color.BLACK);
        g.fillRect(0, 0, WIDTH, HEIGHT);
        paintBackground(g);
        for (Placed p : placed) {
            paint(g, p);
        }
        g.dispose();
        return out;
    }

    /**
     * One piece, whichever kind it is.
     *
     * <p>Here rather than in the panel so the exported png and the canvas cannot drift apart - two
     * copies of "and text is shadowed" is one copy too many.
     */
    public void paint(java.awt.Graphics2D g, Placed p) {
        if (!p.shown || p.missing()) {
            return;
        }
        if (p.text != null) {
            p.font().drawShadowed(g, p.text, p.x, p.y, new java.awt.Color(p.colour));
            return;
        }
        g.drawImage(p.image, p.x, p.y, null);
    }

    /** The background pair, drawn into whatever is passed. */
    public void paintBackground(java.awt.Graphics2D g) {
        if (background == null) {
            return;
        }
        int w = background.getWidth();
        g.drawImage(background, 0, 0, null);
        // Mirrored, not repeated: the second copy is drawn right edge first, so
        // the two meet along the seam instead of the picture restarting there.
        g.drawImage(
                background,
                w - 1 + w,
                0,
                w - 1,
                background.getHeight(),
                0,
                0,
                w,
                background.getHeight(),
                null);
    }

    /**
     * The background pair on its own, at canvas size.
     *
     * <p>Not for looking at - for matching a screenshot against. It is the one part of the screen
     * whose position is certain, so it is what tells a screenshot where the title screen sits
     * inside it.
     */
    public BufferedImage backgroundComposite() {
        if (background == null) {
            return null;
        }
        BufferedImage out = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        paintBackground(g);
        g.dispose();
        return out;
    }

    /** The topmost shown piece under a point, or null. */
    public Placed at(int x, int y) {
        for (int i = placed.size() - 1; i >= 0; i--) {
            Placed p = placed.get(i);
            if (p.shown && !p.missing() && p.contains(x, y)) {
                return p;
            }
        }
        return null;
    }

    // --- the saved layout -------------------------------------------------

    /**
     * Where the layout lives.
     *
     * <p>Beside the icon links and for the same reason: it is a fact about how this cache is being
     * edited, not part of the cache, and writing it into the cache tree would put a file the packer
     * does not understand where the packer looks.
     */
    public Path store() {
        if (tomlRoot == null) {
            return null;
        }
        String key = Integer.toHexString(tomlRoot.toString().hashCode());
        return Path.of(
                System.getProperty("user.home"), ".ucm", "links", "loginscreen-" + key + ".toml");
    }

    public void save() {
        Path file = store();
        if (file == null) {
            return;
        }
        StringBuilder out = new StringBuilder();
        out.append("# Login screen layout, written by the Login Screen editor.\n");
        out.append("# <piece>:<copy> = [x, y, shown, moved]\n");
        out.append("# moved=false means the editor placed it and a better guess\n");
        out.append("# in a later version is free to replace it.\n");
        for (Placed p : placed) {
            out.append(p.key())
                    .append(" = [")
                    .append(p.x)
                    .append(", ")
                    .append(p.y)
                    .append(", ")
                    .append(p.shown)
                    .append(", ")
                    .append(p.moved)
                    .append("]\n");
            // Only when it has been changed from what the client says, so the
            // file stays a record of edits rather than a copy of the defaults.
            if (p.text != null && !p.text.equals(p.piece.defaultText)) {
                out.append(p.key()).append(".text = ").append(quote(p.text)).append('\n');
            }
            if (p.text != null && p.colour != p.piece.defaultColour) {
                out.append(p.key())
                        .append(".colour = ")
                        .append(String.format("%06X", p.colour & Rgb.MASK))
                        .append('\n');
            }
            if (p.text != null && p.font != p.piece.defaultFont) {
                out.append(p.key()).append(".font = ").append(p.font).append('\n');
            }
            if (p.applied != null) {
                out.append(p.key()).append(".applied = ").append(quote(p.applied)).append('\n');
            }
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, out.toString(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            // A layout that will not save costs the arrangement, not the work.
        }
    }

    /**
     * Reads a saved layout over the seeded one.
     *
     * <p>Positions only where somebody actually moved the piece; what is shown and hidden always,
     * because that is a choice either way. A file written before the flag existed has three fields
     * instead of four and is read as "not moved", so an old layout keeps its ticks and picks up the
     * corrected positions rather than pinning the old guesses forever.
     */
    public void load() {
        Path file = store();
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        Map<String, Placed> byKey = new LinkedHashMap<>();
        for (Placed p : placed) {
            byKey.put(p.key(), p);
        }
        try {
            for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                String text = line.trim();
                if (text.isEmpty() || text.startsWith("#")) {
                    continue;
                }
                int eq = text.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                String name = text.substring(0, eq).trim();
                String value = text.substring(eq + 1).trim();
                if (name.endsWith(".text")
                        || name.endsWith(".colour")
                        || name.endsWith(".font")
                        || name.endsWith(".applied")) {
                    readTextField(byKey, name, value);
                    continue;
                }
                int open = text.indexOf('[');
                int close = text.lastIndexOf(']');
                if (open < eq || close < open) {
                    continue;
                }
                Placed p = byKey.get(name);
                if (p == null) {
                    continue;
                }
                String[] parts = text.substring(open + 1, close).split(",");
                if (parts.length <= Row.SHOWN) {
                    continue;
                }
                p.shown = Boolean.parseBoolean(parts[Row.SHOWN].trim()) && !p.missing();
                p.moved = parts.length > Row.MOVED && Boolean.parseBoolean(parts[Row.MOVED].trim());
                if (p.moved) {
                    p.x = Integer.parseInt(parts[Row.X].trim());
                    p.y = Integer.parseInt(parts[Row.Y].trim());
                }
            }
        } catch (IOException | NumberFormatException e) {
            // A mangled layout costs the arrangement, not the pictures.
        }
    }

    /** One of the three text overrides, applied to the piece it names. */
    private static void readTextField(Map<String, Placed> byKey, String name, String value) {
        int dot = name.lastIndexOf('.');
        Placed p = byKey.get(name.substring(0, dot));
        if (p == null || p.text == null) {
            return;
        }
        String field = name.substring(dot + 1);
        try {
            if (field.equals("text")) {
                p.text = unquote(value);
            } else if (field.equals("applied")) {
                p.applied = unquote(value);
            } else if (field.equals("colour")) {
                p.colour = Integer.parseInt(value.trim(), HEX);
            } else {
                p.font = Integer.parseInt(value.trim());
            }
        } catch (NumberFormatException e) {
            // A mangled row costs one field, not the layout.
        }
    }

    /**
     * Words as a quoted string, escaped rather than altered.
     *
     * <p>This used to swap a double quote for an apostrophe. That changed the words, and for {@code
     * applied} it changed what the patcher then searched the jar for, so a line with a quote in it
     * could be applied once and never found again.
     */
    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * The inside of a quoted string, escapes undone. Older files, without escapes, read the same.
     */
    private static String unquote(String value) {
        String s = value.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\'
                    && i + 1 < s.length()
                    && (s.charAt(i + 1) == '"' || s.charAt(i + 1) == '\\')) {
                ch = s.charAt(++i);
            }
            out.append(ch);
        }
        return out.toString();
    }

    /** The text pieces whose words differ from what the client is drawing. */
    public List<Placed> pendingText() {
        List<Placed> out = new ArrayList<>();
        for (Placed p : placed) {
            if (p.needsApplying()) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Throws the saved layout away and goes back to the seeded one.
     *
     * <p>Except for what is in the client jar. That is not layout: it is a fact about a file this
     * cannot un-patch, and forgetting it left the words back at their defaults with nothing pending
     * - so the jar kept the edited words and the editor could no longer find them to change them
     * back.
     */
    public void reset() {
        Map<String, String> applied = new LinkedHashMap<>();
        for (Placed p : placed) {
            if (p.applied != null) {
                applied.put(p.key(), p.applied);
            }
        }
        placed.clear();
        seed();
        for (Placed p : placed) {
            if (p.text != null && applied.containsKey(p.key())) {
                p.applied = applied.get(p.key());
            }
        }
    }
}
