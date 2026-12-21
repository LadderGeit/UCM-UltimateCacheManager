package com.ucm.engine;

import static com.ucm.engine.Encode.png;

import com.ucm.FileNames;
import com.ucm.Settings;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.CachePatch;
import com.ucm.cache.Container;
import com.ucm.login.ClientStrings;
import com.ucm.login.Reference;
import com.ucm.login.TitleScreen;
import com.ucm.render.CacheFont;
import com.ucm.render.Rgb;
import com.ucm.toml.CachePaths;
import com.ucm.toml.Layers;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.imageio.ImageIO;

/**
 * The Login Screen Editor, from the engine's side: the screen read out of the cache, and every
 * change to how it is laid out.
 *
 * <p>The page draws the screen and handles the pointer; this holds the {@link TitleScreen}, the
 * model the Swing editor uses. A layout change is saved as it is made, as the Swing editor saves it
 * - the layout is this editor's own file beside the cache, not part of it - and it can now be
 * undone.
 *
 * <p>Three things write outside that file, and the page asks before each: a sprite or the
 * background replaced in the cache's patch layer ({@link CachePatch}), and the edited words written
 * into the client jar ({@link ClientStrings}). Those are not undone by Undo; each keeps a
 * timestamped copy of what it replaced instead.
 */
final class LoginScreen {

    /** How many folders up from the server a client checkout is looked for. */
    private static final int CLIENT_SEARCH_DEPTH = 6;

    private static final int HEX = 16;

    private static final String META = ".meta";

    static final String EDITOR_ID = "login-editor";

    /** How many layout changes Undo reaches back through. */
    private static final int HISTORY = 200;

    /** The fonts a login line can be drawn in: the four the client ships. */
    private static final List<Integer> FONTS =
            List.of(CacheFont.SMALL, CacheFont.REGULAR, CacheFont.BOLD, CacheFont.QUILL);

    private Path root;
    private TitleScreen screen = TitleScreen.none();
    private boolean opened;
    private int version;

    /** Bumped each time the cache is read, so the page knows its pictures are stale. */
    private int reads;

    private final Deque<Map<String, State>> undo = new ArrayDeque<>();
    private final Deque<Map<String, State>> redo = new ArrayDeque<>();

    /**
     * One piece's layout, for Undo. What the client jar says is left out: Undo cannot un-patch a
     * jar, so it must not pretend to.
     */
    private record State(
            int x, int y, boolean shown, boolean moved, String text, int colour, int font) {
        static State of(TitleScreen.Placed p) {
            return new State(p.x, p.y, p.shown, p.moved, p.text, p.colour, p.font);
        }

        void onto(TitleScreen.Placed p) {
            p.x = x;
            p.y = y;
            p.moved = moved;
            if (p.text != null) {
                p.text = text;
                p.colour = colour;
                p.font = font;
            }
            p.shown = shown && !p.missing();
        }
    }

    // --- reading ------------------------------------------------------------------------

    /** The cache's toml root, the way the Swing editor finds it. */
    private static Path cacheRoot() {
        File configured = Settings.cache();
        if (configured == null || !configured.isDirectory()) return null;
        CachePaths paths = CachePaths.from(configured.toPath());
        return paths.resolved() ? paths.tomlRoot() : null;
    }

    /**
     * Reads the screen when it has not been read yet, when Settings has moved the cache, or when
     * asked to. The first read of a cache takes a few seconds: naming a sprite means hashing names
     * across every sprite folder.
     */
    synchronized Map<String, Object> open(boolean reload) {
        Path wanted = cacheRoot();
        if (!opened || reload || !Objects.equals(wanted, root)) read(wanted);
        return document();
    }

    private void read(Path wanted) {
        if (!Objects.equals(wanted, root)) {
            undo.clear();
            redo.clear();
        }
        root = wanted;
        screen = TitleScreen.open(wanted);
        opened = true;
        reads++;
        version++;
    }

    private void need() {
        if (!opened) read(cacheRoot());
        if (root == null) throw new Engine.Refused("No cache set - pick one in Settings");
    }

    synchronized Map<String, Object> document() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("version", version);
        doc.put("reads", reads);
        doc.put("hasCache", root != null);
        doc.put("width", TitleScreen.WIDTH);
        doc.put("height", TitleScreen.HEIGHT);
        BufferedImage bg = screen.background();
        doc.put("background", bg == null ? null : List.of(bg.getWidth(), bg.getHeight()));
        doc.put("backgroundProblem", bg == null ? screen.backgroundProblem() : null);
        Path store = screen.store();
        doc.put("store", store == null ? null : store.toString());
        doc.put("targetLayer", root == null ? null : CachePatch.targetLayer(root));
        doc.put("canUndo", !undo.isEmpty());
        doc.put("canRedo", !redo.isEmpty());
        List<Object> pieces = new ArrayList<>();
        int have = 0, patched = 0;
        for (TitleScreen.Placed p : screen.pieces()) {
            pieces.add(piece(p));
            if (!p.missing()) have++;
            if (p.overridden) patched++;
        }
        doc.put("pieces", pieces);
        doc.put("have", have);
        doc.put("patched", patched);
        doc.put("pending", screen.pendingText().size());
        return doc;
    }

    private static Map<String, Object> piece(TitleScreen.Placed p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", p.key());
        m.put("label", p.label());
        m.put("kind", p.text != null ? "text" : "sprite");
        m.put("x", p.x);
        m.put("y", p.y);
        m.put("w", p.width());
        m.put("h", p.height());
        m.put("shown", p.shown);
        m.put("moved", p.moved);
        m.put("missing", p.missing());
        if (p.text != null) {
            m.put("text", p.text);
            m.put("colour", hex(p.colour));
            m.put("defaultColour", hex(p.piece.defaultColour));
            m.put("font", p.font);
            m.put("fontName", CacheFont.nameOf(p.font));
            m.put("inClient", p.inClient());
            m.put("clientText", p.clientText());
            m.put("pending", p.needsApplying());
        } else {
            m.put("cacheName", p.piece.cacheName);
            m.put("sprite", p.spriteId);
            m.put("layer", p.layer);
            m.put("overridden", p.overridden);
        }
        return m;
    }

    /**
     * The pictures, apart from the document because they are large and change only when the cache
     * is read: the background as the cache holds it (the page draws the mirrored copy), and each
     * sprite once however often it is placed.
     */
    synchronized Map<String, Object> images() throws IOException {
        need();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reads", reads);
        BufferedImage bg = screen.background();
        out.put("background", bg == null ? null : png(bg));
        Map<String, Object> sprites = new LinkedHashMap<>();
        for (TitleScreen.Placed p : screen.pieces()) {
            if (p.text != null || p.image == null) continue;
            sprites.computeIfAbsent(
                    String.valueOf(p.spriteId),
                    k -> {
                        try {
                            return png(p.image);
                        } catch (IOException e) {
                            return null;
                        }
                    });
        }
        out.put("sprites", sprites);
        return out;
    }

    synchronized List<Object> fonts() throws IOException {
        need();
        return Interfaces.packFonts(root);
    }

    // --- the layout ---------------------------------------------------------------------

    /**
     * One change to one piece: {@code move} (x, y), {@code shown}, {@code centre}, and for text
     * {@code text}, {@code font} and {@code colour}. Saved at once.
     */
    synchronized Map<String, Object> edit(Map<String, Object> p) {
        need();
        Object v = p.get("version");
        if (!(v instanceof Number n) || n.intValue() != version) {
            throw new Engine.Refused("The login screen changed underneath that edit - try again");
        }
        TitleScreen.Placed piece = find(Json.str(p, "key"));
        String op = String.valueOf(Json.str(p, "op"));
        Map<String, State> before = snapshot();
        switch (op) {
            case "move" -> screen.moveTo(piece, num(p, "x", piece.x), num(p, "y", piece.y));
            case "shown" -> {
                boolean want = Json.bool(p, "shown", !piece.shown);
                if (want && piece.missing()) {
                    throw new Engine.Refused(
                            piece.label() + " is not in this cache, so there is nothing to show");
                }
                piece.shown = want;
            }
            case "centre" -> screen.centreHorizontally(piece);
            case "text" -> {
                String text = Json.str(p, "text");
                words(piece);
                if (text == null) throw new Engine.Refused("No words given");
                if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
                    throw new Engine.Refused("The login screen draws each of these on one line");
                }
                piece.text = text;
            }
            case "font" -> {
                words(piece);
                int font = num(p, "font", -1);
                if (!FONTS.contains(font))
                    throw new Engine.Refused("Not one of the client's four fonts: " + font);
                piece.font = font;
            }
            case "colour" -> {
                words(piece);
                piece.colour = parseHex(Json.str(p, "colour"));
            }
            default -> throw new Engine.Refused("Not an edit this editor knows: " + op);
        }
        commit(before);
        return document();
    }

    private static void words(TitleScreen.Placed p) {
        if (p.text == null) throw new Engine.Refused(p.label() + " is a picture, not words");
    }

    synchronized Map<String, Object> undo() {
        need();
        if (undo.isEmpty()) throw new Engine.Refused("Nothing to undo");
        redo.push(snapshot());
        restore(undo.pop());
        return document();
    }

    synchronized Map<String, Object> redo() {
        need();
        if (redo.isEmpty()) throw new Engine.Refused("Nothing to redo");
        undo.push(snapshot());
        restore(redo.pop());
        return document();
    }

    /** Back to the editor's first layout. The words in the client jar are remembered through it. */
    synchronized Map<String, Object> reset() {
        need();
        Map<String, State> before = snapshot();
        screen.reset();
        boolean changed = commit(before);
        return Map.of(
                "message",
                changed ? "Layout reset" : "Already as the editor first laid it out",
                "document",
                document());
    }

    private Map<String, State> snapshot() {
        Map<String, State> out = new LinkedHashMap<>();
        for (TitleScreen.Placed p : screen.pieces()) out.put(p.key(), State.of(p));
        return out;
    }

    /** Records the change for Undo and saves it - or does nothing at all if nothing changed. */
    private boolean commit(Map<String, State> before) {
        if (before.equals(snapshot())) return false;
        undo.push(before);
        while (undo.size() > HISTORY) undo.removeLast();
        redo.clear();
        screen.save();
        version++;
        return true;
    }

    private void restore(Map<String, State> to) {
        for (TitleScreen.Placed p : screen.pieces()) {
            State s = to.get(p.key());
            if (s != null) s.onto(p);
        }
        screen.save();
        version++;
    }

    private TitleScreen.Placed find(String key) {
        for (TitleScreen.Placed p : screen.pieces()) {
            if (p.key().equals(key)) return p;
        }
        throw new Engine.Refused("The login screen has no piece called " + key);
    }

    // --- looking and exporting ------------------------------------------------------------

    /**
     * Lines a screenshot of the running client up with the screen, by finding where the background
     * sits in it, and sends back just that part. A poor match is refused rather than drawn: a
     * reference a few pixels out is worse than none, because everything traced against it inherits
     * the error.
     */
    Map<String, Object> reference(String path) throws IOException {
        BufferedImage composite;
        synchronized (this) {
            need();
            composite = screen.backgroundComposite();
        }
        if (composite == null) {
            throw new Engine.Refused(
                    "No background read, so there is nothing to line a screenshot up against");
        }
        BufferedImage shot = readImage(path);
        // Outside the lock: a large screenshot takes a moment to search.
        Reference r = Reference.align(shot, composite);
        if (r == null) {
            throw new Engine.Refused(
                    "The screenshot is smaller than "
                            + TitleScreen.WIDTH
                            + " × "
                            + TitleScreen.HEIGHT
                            + ", so it cannot hold a whole title screen");
        }
        long pct = Math.round(r.confidence * 100);
        if (!r.aligned()) {
            throw new Engine.Refused(
                    "Could not find the title screen in that image (best match "
                            + pct
                            + "%) - is it a screenshot of the login screen?");
        }
        BufferedImage crop =
                new BufferedImage(
                        TitleScreen.WIDTH, TitleScreen.HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = crop.createGraphics();
        g.drawImage(r.image, -r.offsetX, -r.offsetY, null);
        g.dispose();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("image", png(crop));
        out.put("offsetX", r.offsetX);
        out.put("offsetY", r.offsetY);
        out.put("confidence", r.confidence);
        out.put(
                "message",
                "Reference lined up at " + r.offsetX + ", " + r.offsetY + " - " + pct + "% match");
        return out;
    }

    /** The composed screen as a png, drawn by the same code the Swing editor exports with. */
    synchronized Map<String, Object> export(String path) throws IOException {
        need();
        if (screen.background() == null && screen.pieces().isEmpty())
            throw new Engine.Refused("Nothing to export yet");
        if (path == null || path.isBlank()) throw new Engine.Refused("No file given");
        File file = new File(path.toLowerCase().endsWith(".png") ? path : path + ".png");
        if (!ImageIO.write(screen.render(), "png", file))
            throw new IOException("could not encode a png");
        return Map.of("message", "Written to " + file.getName(), "file", file.getAbsolutePath());
    }

    /** The composed screen for the home screen's picture of this editor. */
    synchronized Map<String, Object> picture() throws IOException {
        need();
        if (screen.background() == null) throw new Engine.Refused("This cache has no login screen");
        return Map.of("image", png(screen.render()));
    }

    // --- the client jar -----------------------------------------------------------------------

    /** How many lines are waiting to be applied, and which jar to offer first. */
    synchronized Map<String, Object> clientJar() {
        need();
        File remembered = Settings.clientJar();
        File start = remembered != null && remembered.isFile() ? remembered : guessClientJar();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pending", screen.pendingText().size());
        out.put("start", start == null ? null : start.getAbsolutePath());
        return out;
    }

    /**
     * The injected jar of a client checked out beside this server, if there is one. Only ever the
     * starting point of a file dialog.
     */
    private File guessClientJar() {
        Path at = root;
        for (int up = 0; at != null && up < CLIENT_SEARCH_DEPTH; up++) {
            Path parent = at.getParent();
            if (parent == null) break;
            File[] siblings = parent.toFile().listFiles(File::isDirectory);
            if (siblings != null) {
                for (File sibling : siblings) {
                    File jar = new File(sibling, "lib/runelite-injected.bin");
                    if (jar.isFile()) return jar;
                }
            }
            at = parent;
        }
        return null;
    }

    /** One line to change: which piece, what the jar says now, what it should say. */
    private record Change(String key, String from, String to) {}

    private synchronized List<Change> pendingChanges(Integer expectVersion) {
        need();
        if (expectVersion != null && expectVersion != version) {
            throw new Engine.Refused(
                    "The words changed since that was checked - apply again to see the new list");
        }
        List<Change> out = new ArrayList<>();
        for (TitleScreen.Placed p : screen.pendingText())
            out.add(new Change(p.key(), p.inClient(), p.clientText()));
        if (out.isEmpty()) {
            throw new Engine.Refused(
                    "No text changes to apply - the client already says what the editor shows");
        }
        return out;
    }

    private static Path clientJarAt(String path) {
        Path jar = path == null ? null : Path.of(path);
        if (!ClientStrings.looksLikeClient(jar)) {
            throw new Engine.Refused("That does not look like a client jar - no classes in it");
        }
        return jar;
    }

    /**
     * Says what applying would do, before anything is written: each line, and whether it is found
     * once (changed), nowhere, or more than once (left alone, since it may not only be a label).
     */
    Map<String, Object> scan(String path) throws IOException {
        List<Change> changes;
        int at;
        synchronized (this) {
            changes = pendingChanges(null);
            at = version;
        }
        Path jar = clientJarAt(path);
        Settings.setClientJar(jar.toFile());
        Map<String, ClientStrings.Found> found = ClientStrings.find(jar, froms(changes));
        List<Object> lines = new ArrayList<>();
        int safe = 0;
        for (Change c : changes) {
            ClientStrings.Found f = found.get(c.from());
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("from", c.from());
            line.put("to", c.to());
            if (f == null || f.total() == 0) {
                line.put("state", "missing");
            } else if (f.ambiguous()) {
                line.put("state", "ambiguous");
                line.put("total", f.total());
                line.put("where", f.where());
            } else {
                line.put("state", "change");
                line.put("where", f.where());
                safe++;
            }
            lines.add(line);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jar", jar.toAbsolutePath().toString());
        out.put("version", at);
        out.put("lines", lines);
        out.put("safe", safe);
        return out;
    }

    /**
     * Writes the safe lines into the jar. Planned again first, so what is written is what {@link
     * #scan} showed - and nothing, if the words were edited since.
     */
    Map<String, Object> apply(String path, int expectVersion) throws IOException {
        Path jar = clientJarAt(path);
        List<Change> changes = pendingChanges(expectVersion);
        Map<String, ClientStrings.Found> found = ClientStrings.find(jar, froms(changes));
        Map<String, String> replacements = new LinkedHashMap<>();
        for (Change c : changes) {
            ClientStrings.Found f = found.get(c.from());
            if (f != null && f.total() > 0 && !f.ambiguous()) replacements.put(c.from(), c.to());
        }
        if (replacements.isEmpty())
            throw new Engine.Refused("None of the edited text could be changed safely");
        ClientStrings.Report report = ClientStrings.apply(jar, replacements);
        synchronized (this) {
            // Remembered only for what actually landed, so a failed or skipped
            // line is still offered next time.
            for (Change c : changes) {
                if (report.replaced.containsKey(c.from())) {
                    for (TitleScreen.Placed p : screen.pieces()) {
                        if (p.key().equals(c.key())) p.applied = c.to();
                    }
                }
            }
            screen.save();
            version++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int n = report.total();
        out.put(
                "message",
                n
                        + " string"
                        + (n == 1 ? "" : "s")
                        + " changed across "
                        + report.entriesCopied
                        + " jar entries");
        out.put("changed", n);
        out.put("backup", report.backup == null ? null : report.backup.toString());
        out.put("document", document());
        return out;
    }

    private static List<String> froms(List<Change> changes) {
        List<String> out = new ArrayList<>();
        for (Change c : changes) out.add(c.from());
        return out;
    }

    // --- replacing artwork ---------------------------------------------------------------------

    /**
     * Puts a new picture in place of one of the sprites, into the patch layer and never over the
     * stock one. Without {@code confirmed} it only says what it would do.
     */
    synchronized Map<String, Object> replaceSprite(String key, String path, boolean confirmed)
            throws IOException {
        need();
        TitleScreen.Placed p = find(key);
        if (p.text != null || p.spriteId < 0)
            throw new Engine.Refused(p.label() + " is not a sprite in this cache");
        BufferedImage img = readImage(path);
        if (!confirmed) {
            String size = img.getWidth() + " × " + img.getHeight();
            String was = p.width() + " × " + p.height();
            String note =
                    size.equals(was)
                            ? ""
                            : "\n\nThis is "
                                    + size
                                    + " where the old one was "
                                    + was
                                    + ". That is allowed - the sprite's declared size follows the"
                                    + " picture - but it will draw bigger or smaller in game, so"
                                    + " check where it lands.";
            return Map.of(
                    "confirm",
                    "Write this image into sprite "
                            + p.spriteId
                            + "?\n\nIt goes into "
                            + CachePatch.targetLayer(root)
                            + ", leaving the stock copy alone."
                            + note
                            + "\n\nRepack the cache for players to see it.");
        }
        CachePatch.Result r = CachePatch.replaceSprite(root, p.spriteId, 0, img);
        return afterWrite("Sprite " + p.spriteId + " replaced in " + r.layer, r);
    }

    /**
     * Puts a new picture behind everything. It is a jpeg inside an archive, so it is re-encoded on
     * the way in; and the client draws it twice, the second copy mirrored, which the confirmation
     * says before anything is written.
     */
    synchronized Map<String, Object> replaceBackground(String path, boolean confirmed)
            throws IOException {
        need();
        BufferedImage img = readImage(path);
        if (!confirmed) {
            String size = img.getWidth() + " × " + img.getHeight();
            boolean right =
                    img.getWidth() == TitleScreen.BACKGROUND_WIDTH
                            && img.getHeight() == TitleScreen.HEIGHT;
            String note =
                    right
                            ? ""
                            : "\n\nThis is "
                                    + size
                                    + ", where the client expects "
                                    + TitleScreen.BACKGROUND_WIDTH
                                    + " × "
                                    + TitleScreen.HEIGHT
                                    + ". Anything else leaves a gap or overruns, because the canvas"
                                    + " size is compiled into the client, not read from the"
                                    + " picture.";
            return Map.of(
                    "confirm",
                    "Write this image in as title.jpg?\n\n"
                        + "The client draws the background twice, the second copy mirrored, so it"
                        + " will appear symmetrical - text or a logo in it will read backwards on"
                        + " the right-hand half.\n\n"
                        + "It is re-encoded as a jpeg and goes into "
                            + CachePatch.targetLayer(root)
                            + "."
                            + note
                            + "\n\nRepack the cache for players to see it.");
        }
        // Flattened first: a jpeg has no transparency, and writing one from an
        // image that has some gives black where the picture was clear.
        BufferedImage flat =
                new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = flat.createGraphics();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, flat.getWidth(), flat.getHeight());
        g.drawImage(img, 0, 0, null);
        g.dispose();
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        if (!ImageIO.write(flat, "jpg", jpg))
            throw new IOException("could not encode that as a jpeg");
        CachePatch.Result r =
                CachePatch.replaceArchive(
                        root, CacheIndex.BINARY, backgroundArchive(root), jpg.toByteArray());
        return afterWrite("Background replaced in " + r.layer, r);
    }

    /** Says what happened, and reads the cache again so the picture shows it. */
    private Map<String, Object> afterWrite(String what, CachePatch.Result r) {
        read(root);
        return Map.of(
                "message",
                what + (r.backup == null ? "" : " · previous kept as " + r.backup.getFileName()),
                "document",
                document());
    }

    /**
     * Which archive in binary/10 is the background: found by name, as the client finds it, so a
     * cache laid out differently does not have something else replaced.
     */
    private static int backgroundArchive(Path root) throws IOException {
        int wanted = Container.hash("title.jpg");
        for (Path dir : Layers.dirs(root, "binary")) {
            Path index = dir.resolve("10");
            if (!Files.isDirectory(index)) continue;
            try (java.util.stream.Stream<Path> entries = Files.list(index)) {
                for (Path meta : (Iterable<Path>) entries::iterator) {
                    String leaf = meta.getFileName().toString();
                    if (!leaf.endsWith(META)) continue;
                    for (String line : Files.readAllLines(meta)) {
                        String text = line.trim();
                        if (!text.startsWith("name_hash")) continue;
                        int eq = text.indexOf('=');
                        try {
                            if (eq > 0
                                    && (int) Long.parseLong(text.substring(eq + 1).trim())
                                            == wanted) {
                                return Integer.parseInt(FileNames.without(leaf, META));
                            }
                        } catch (NumberFormatException e) {
                            // Not this one.
                        }
                    }
                }
            }
        }
        throw new Engine.Refused("There is no archive named title.jpg in binary/10");
    }

    // --- small things ----------------------------------------------------------------------------

    private static BufferedImage readImage(String path) throws IOException {
        if (path == null || path.isBlank()) throw new Engine.Refused("No file given");
        File file = new File(path);
        if (!file.isFile()) throw new Engine.Refused("There is no file at " + path);
        BufferedImage img = ImageIO.read(file);
        if (img == null) throw new Engine.Refused("That file is not an image this app can read");
        return img;
    }

    private static int num(Map<String, Object> p, String key, int fallback) {
        Object o = p.get(key);
        return o instanceof Number n ? n.intValue() : fallback;
    }

    private static String hex(int rgb) {
        return String.format("%06X", rgb & Rgb.MASK);
    }

    private static int parseHex(String s) {
        String t = s == null ? "" : s.trim().replaceFirst("^#", "");
        if (!t.matches("[0-9a-fA-F]{1,6}"))
            throw new Engine.Refused("A colour is six hex digits, such as FFFF00");
        return Integer.parseInt(t, HEX);
    }
}
