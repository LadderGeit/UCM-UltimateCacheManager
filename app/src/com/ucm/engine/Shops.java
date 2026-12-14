package com.ucm.engine;

import com.ucm.FileNames;
import com.ucm.packed.ServerLayout;
import com.ucm.packed.ShopFile;
import com.ucm.packed.ShopLinks;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The Shop Manager: a folder of shop files ({@link ShopFile}), and for a server that reads them
 * from a file, which npcs and objects open each shop ({@link ShopLinks}). The page is {@code
 * shops.js}; item search and icons come from the {@link Drops} engine, which reads the same cache.
 *
 * <p>Compatibility comes first: the editor works on any folder of shop JSON files, with a packed
 * cache's server, a TOML cache or no server at all. The folder is the server's {@code data/shops}
 * when a packed cache's server has one, else the one chosen on the page. Linking shows only when a
 * links file is there; without one nothing asks for it.
 *
 * <p>What the page shows of each item is what the server does with it ({@code ShopSystem.read}): an
 * item name it cannot resolve is skipped, an item without a price or stock stops the whole shop
 * loading, and items past the shop window's size are left out.
 *
 * <p>History is whole-text snapshots of the open shop and the links file together, so undo takes
 * back a link with the shop it was made from. "Unsaved" is a comparison with the text on disk.
 */
final class Shops {

    static final String EDITOR_ID = "shop-editor";

    /**
     * Items one shop window shows: the server's own shop inventory ({@code CustomInvs.SHOP_SIZE} in
     * Kronos-Ascenda, 2026-12-13); it leaves out the rest with a line in its log.
     */
    private static final int SERVER_SHOP_SIZE = 200;

    /**
     * Shops one link can open: its "Which store?" menu, whose last line is "Nothing."
     * (Kronos-Ascenda's ShopLinks.MAX_SHOPS, ScriptPlayer.MAX_OPTIONS - 1, 2026-12-13); the server
     * leaves out the rest.
     */
    private static final int SERVER_LINK_SHOPS = 4;

    /**
     * A shop's file name is its key in scripts and the links file: plain letters, digits, _ and -.
     */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]+");

    /**
     * A name in quotes, or the fixed start of a Kotlin string template when group 2 (its $)
     * matched.
     */
    private static final Pattern QUOTED_NAME = Pattern.compile("\"([A-Za-z0-9_-]+)(?:\"|(\\$))");

    /** A new item's stock when the shop has none to copy: what most of the server's shops show. */
    private static final int FALLBACK_STOCK = 100;

    /** A new item's price when the cache gives no value, or the shop is paid in points. */
    private static final int FALLBACK_PRICE = 1;

    /** An npc's picture beside its link. */
    private static final int PORTRAIT = 64;

    private static final int MAX_UNDO = 100;

    /** The chosen folder, for a cache with no server that has one. */
    private static final String FOLDER_PREF = "folder";

    // --- where -------------------------------------------------------------------------------

    private Path folder;
    private Path linksFile;
    private Path scriptsDir;
    private ServerLayout layout;

    /** Whether the folder is the server's data/shops rather than one chosen on the page. */
    private boolean fromServer;

    private File itemRoot;
    private com.ucm.item.ItemCache items;
    private com.ucm.toml.Defs npcDefs;
    private com.ucm.toml.Defs objDefs;
    private com.ucm.render.GroundTextures textures;

    // Symbol names both ways, as the server resolves them: the cache's .sym files plus customs.
    private final Map<String, Integer> objs = new HashMap<>();
    private final Map<Integer, String> objNames = new HashMap<>();
    private final Map<String, Integer> npcs = new HashMap<>();
    private final Map<Integer, String> npcNames = new HashMap<>();
    private final Map<String, Integer> locs = new HashMap<>();
    private final Map<Integer, String> locNames = new HashMap<>();
    private final Map<Integer, String> itemLabels = new HashMap<>();
    private final Map<Integer, Integer[]> notes = new HashMap<>();

    /** Where each npc stands, from the server's spawns: read once per layout, on first use. */
    private Map<Integer, List<List<Integer>>> spawns;

    /**
     * The server's scripts as far as shops go: each name they write in quotes, and each fixed start
     * of a string template, with the files that do; and the sources' stamp they were read at.
     */
    private Map<String, List<String>> quoted = Map.of(), templated = Map.of();

    private String codeStamp = "";

    // --- the open shop -----------------------------------------------------------------------

    private ShopFile current;

    /** The open shop's text on disk; null for a new shop not saved yet. */
    private String savedShop;

    private ShopLinks links;
    private String savedLinks;
    private final Deque<String[]> undo = new ArrayDeque<>();
    private final Deque<String[]> redo = new ArrayDeque<>();
    private int version;

    private void follow() {
        boolean packed = com.ucm.Settings.usePacked() && PackedSource.source() != null;
        ServerLayout server = packed ? PackedSource.layout() : null;
        Path serverShops = server == null ? null : server.shops();
        Path nowFolder = serverShops != null ? serverShops : chosenFolder();
        // A folder chosen by hand that is a server's data/shops brings that server's symbols and
        // links file with it, as with a TOML cache beside a server laid out the same way.
        ServerLayout l = server != null ? server : around(nowFolder);
        Path nowLinks = l == null ? null : l.shopLinks();
        if (!Objects.equals(nowFolder, folder)
                || !Objects.equals(nowLinks, linksFile)
                || !Objects.equals(l, layout)) {
            folder = nowFolder;
            linksFile = nowLinks;
            layout = l;
            fromServer = serverShops != null;
            scriptsDir = l == null ? null : l.scripts();
            current = null;
            savedShop = null;
            links = null;
            savedLinks = null;
            undo.clear();
            redo.clear();
            spawns = null;
            codeStamp = "";
            readSymbols(l);
        }
        File root =
                packed
                        ? com.ucm.packed.PackedView.tomlRoot().toFile()
                        : com.ucm.Settings.tomlCache() == null
                                ? null
                                : com.ucm.item.ItemCache.findTomlRoot(com.ucm.Settings.tomlCache());
        if (!Objects.equals(root, itemRoot)) {
            itemRoot = root;
            items = null;
            npcDefs = null;
            objDefs = null;
            textures = null;
            itemLabels.clear();
            notes.clear();
            if (root != null) {
                try {
                    items = com.ucm.Caches.items(root);
                    com.ucm.toml.CachePaths paths =
                            com.ucm.toml.CachePaths.from(items.tomlRoot().toPath());
                    npcDefs = com.ucm.Caches.npcs(paths);
                    objDefs = com.ucm.Caches.objects(paths);
                    textures = com.ucm.render.GroundTextures.from(items.tomlRoot());
                } catch (RuntimeException e) {
                    // A bad cache costs names and pictures, not the editor.
                    items = null;
                    npcDefs = null;
                    objDefs = null;
                }
            }
        }
    }

    /**
     * The server around [shops] when it is that server's shops folder where the layout puts it
     * ({@code <server>/data/shops}); null for any other folder.
     */
    private static ServerLayout around(Path shops) {
        if (shops == null) return null;
        int depth = Path.of(ServerLayout.key("shops").standard()).getNameCount();
        Path server = shops.toAbsolutePath().normalize();
        for (int i = 0; i < depth && server != null; i++) server = server.getParent();
        if (server == null) return null;
        ServerLayout l = ServerLayout.of(server, Map.of());
        return shops.toAbsolutePath().normalize().equals(l.shops()) ? l : null;
    }

    private static Path chosenFolder() {
        String s = com.ucm.Prefs.editor(EDITOR_ID).get(FOLDER_PREF, null);
        if (s == null || s.isBlank()) return null;
        Path p = Path.of(s);
        return Files.isDirectory(p) ? p : null;
    }

    private void readSymbols(ServerLayout l) {
        objs.clear();
        objNames.clear();
        npcs.clear();
        npcNames.clear();
        locs.clear();
        locNames.clear();
        if (l == null) return;
        Path sym = l.symbols();
        if (sym != null) {
            readSym(sym.resolve("obj.sym"), objs);
            readSym(sym.resolve("loc.sym"), locs);
        }
        // The server adds customs' symbols to the cache's (SymLookup), so links and shops can name
        // a new item, npc or object.
        com.ucm.packed.CustomItems.symbols(l.customItems()).forEach(objs::putIfAbsent);
        try {
            com.ucm.packed.CustomNpcs.Symbols s =
                    com.ucm.packed.CustomNpcs.Symbols.read(sym, l.customNpcs());
            npcs.putAll(s.npcs);
        } catch (IOException | RuntimeException ignored) {
            // Names as written; the server says which file it cannot read.
        }
        try {
            com.ucm.packed.CustomObjects.symbolIds(l.customObjects()).forEach(locs::putIfAbsent);
        } catch (IOException | RuntimeException ignored) {
            // The same.
        }
        objs.forEach((k, v) -> objNames.putIfAbsent(v, k));
        npcs.forEach((k, v) -> npcNames.putIfAbsent(v, k));
        locs.forEach((k, v) -> locNames.putIfAbsent(v, k));
    }

    private static void readSym(Path file, Map<String, Integer> into) {
        if (!Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                try {
                    into.put(
                            line.substring(tab + 1).trim(),
                            Integer.parseInt(line.substring(0, tab).trim()));
                } catch (NumberFormatException ignored) {
                    // Not a symbol line.
                }
            }
        } catch (IOException ignored) {
            // Without symbols, names show as written.
        }
    }

    private String shown(Path file) {
        return layout != null ? layout.display(file) : file.toString();
    }

    // --- the folder --------------------------------------------------------------------------

    synchronized Map<String, Object> state() {
        follow();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("folder", folder == null ? null : folder.toString());
        out.put("where", folder == null ? null : shown(folder));
        out.put("fromServer", fromServer);
        out.put("packed", layout != null);
        out.put("links", linksFile != null);
        out.put("linksWhere", linksFile == null ? null : shown(linksFile));
        out.put("hasItems", items != null);
        out.put("hasSymbols", !objs.isEmpty());
        out.put("max", SERVER_SHOP_SIZE);
        out.put("linkShops", SERVER_LINK_SHOPS);
        out.put("namePattern", NAME.pattern());
        out.put("defaultLocOption", ShopLinks.DEFAULT_LOC_OPTION);
        out.put("open", current == null ? null : current.name);
        out.put("dirty", dirty());
        return out;
    }

    /** Uses [path] as the shops folder, for a cache whose server has none; null forgets it. */
    synchronized Map<String, Object> chooseFolder(String path) {
        if (path != null && !path.isBlank() && !Files.isDirectory(Path.of(path)))
            throw new Engine.Refused("Not a folder: " + path);
        if (path == null || path.isBlank()) com.ucm.Prefs.editor(EDITOR_ID).remove(FOLDER_PREF);
        else
            com.ucm.Prefs.editor(EDITOR_ID)
                    .put(FOLDER_PREF, Path.of(path).toAbsolutePath().toString());
        return state();
    }

    private Path need() {
        follow();
        if (folder == null)
            throw new Engine.Refused(
                    "No shops folder: choose the folder that holds your shop files");
        return folder;
    }

    synchronized Map<String, Object> list() throws IOException {
        need();
        List<String> names = names();
        if (current != null && savedShop == null && !names.contains(current.name)) {
            names.add(current.name);
            names.sort(String.CASE_INSENSITIVE_ORDER);
        }
        Map<String, Integer> linked = new HashMap<>();
        ShopLinks l = links();
        if (l != null) {
            for (Map<String, Object> e : l.entries())
                for (String s : ShopLinks.shopsOf(e)) linked.merge(s, 1, Integer::sum);
        }
        List<Object> shops = new ArrayList<>();
        for (String n : names) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("name", n);
            ShopFile f;
            try {
                f =
                        current != null && current.name.equals(n)
                                ? current
                                : ShopFile.read(fileFor(n), n);
            } catch (IOException | RuntimeException e) {
                s.put("problem", e.getMessage());
                shops.add(s);
                continue;
            }
            s.put("title", f.topText(ShopFile.TITLE));
            s.put("currency", f.topText(ShopFile.CURRENCY));
            s.put("count", f.size());
            s.put("problem", f.problem());
            s.put("links", linked.getOrDefault(n, 0));
            s.put("code", codeOpening(n).size());
            s.put("unsaved", current != null && current.name.equals(n) && dirtyShop());
            shops.add(s);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shops", shops);
        out.put("code", scriptsDir != null);
        return out;
    }

    private List<String> names() throws IOException {
        try (Stream<Path> s = Files.list(folder)) {
            return new ArrayList<>(
                    s.filter(Files::isRegularFile)
                            .map(p -> p.getFileName().toString())
                            .filter(n ->
                                    n.toLowerCase(java.util.Locale.ROOT).endsWith(FileNames.JSON))
                            .map(n -> FileNames.without(n, FileNames.JSON))
                            .sorted(String.CASE_INSENSITIVE_ORDER)
                            .toList());
        }
    }

    private Path fileFor(String name) {
        if (name == null || !NAME.matcher(name).matches())
            throw new Engine.Refused("Not a shop name: " + name);
        return folder.resolve(name + FileNames.JSON);
    }

    /**
     * Reads the server's script files into {@link #quoted} and {@link #templated}, again only when
     * one of them changed. A plain text search: a shop is opened in code when a script names it in
     * quotes ({@code openShop("grace")}) or builds its name from a fixed start ({@code
     * "skillmaster_$skill"} in SkillTasks.kt).
     */
    private void readCode() {
        if (scriptsDir == null) {
            quoted = Map.of();
            templated = Map.of();
            return;
        }
        List<Path> files;
        try (Stream<Path> s = Files.walk(scriptsDir)) {
            files =
                    s.filter(p -> p.toString().endsWith(".kt") || p.toString().endsWith(".java"))
                            .sorted()
                            .toList();
        } catch (IOException e) {
            quoted = Map.of();
            templated = Map.of();
            return;
        }
        long newest = 0;
        for (Path f : files) {
            try {
                newest = Math.max(newest, Files.getLastModifiedTime(f).toMillis());
            } catch (IOException ignored) {
                // Counted without a time.
            }
        }
        String stamp = files.size() + "@" + newest;
        if (stamp.equals(codeStamp)) return;
        Map<String, List<String>> names = new HashMap<>(), starts = new HashMap<>();
        for (Path f : files) {
            String text;
            try {
                text = Files.readString(f, StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue;
            }
            String file = f.getFileName().toString();
            java.util.regex.Matcher m = QUOTED_NAME.matcher(text);
            while (m.find()) {
                Map<String, List<String>> into = m.group(2) != null ? starts : names;
                List<String> in = into.computeIfAbsent(m.group(1), k -> new ArrayList<>());
                if (!in.contains(file)) in.add(file);
            }
        }
        quoted = names;
        templated = starts;
        codeStamp = stamp;
    }

    /** The script files that open shop [name], by the index {@link #readCode} keeps. */
    private List<String> codeOpening(String name) {
        readCode();
        List<String> out = new ArrayList<>(quoted.getOrDefault(name, List.of()));
        templated.forEach((start, files) -> {
            if (name.length() > start.length() && name.startsWith(start))
                for (String f : files) if (!out.contains(f)) out.add(f);
        });
        return out;
    }

    // --- the links file ----------------------------------------------------------------------

    /** The links file, read when first needed and kept while it has unsaved changes. */
    private ShopLinks links() throws IOException {
        if (linksFile == null) return null;
        if (links == null) {
            links = ShopLinks.read(linksFile);
            savedLinks = links.fileText();
        }
        return links;
    }

    private ShopLinks needLinks() throws IOException {
        ShopLinks l = links();
        if (l == null)
            throw new Engine.Refused(
                    "This server has no shop links file: npcs and objects open its shops from"
                            + " code");
        if (l.problem() != null) throw new Engine.Refused(shown(linksFile) + ": " + l.problem());
        return l;
    }

    // --- opening -----------------------------------------------------------------------------

    synchronized Map<String, Object> open(String name) throws IOException {
        need();
        Path f = fileFor(name);
        if (!Files.isRegularFile(f)) throw new Engine.Refused(name + " is not in " + shown(folder));
        current = ShopFile.read(f, name);
        savedShop = current.fileText();
        // The page saved or dropped any changes before leaving the last shop: read the links again.
        links = null;
        undo.clear();
        redo.clear();
        version++;
        return document();
    }

    /** Starts a new shop, saved as [name].json on Save. */
    synchronized Map<String, Object> create(Map<String, Object> p) throws IOException {
        need();
        String name = Json.str(p, "name");
        Path f = fileFor(name == null ? null : name.trim());
        if (Files.exists(f)) throw new Engine.Refused(name + ".json is already there");
        String title = nonBlank(Json.str(p, "title"), "a title");
        String copyOf = Json.str(p, "copyOf");
        ShopFile made;
        if (copyOf != null && !copyOf.isBlank()) {
            ShopFile from =
                    current != null && current.name.equals(copyOf)
                            ? current
                            : ShopFile.read(fileFor(copyOf), copyOf);
            made = ShopFile.of(name.trim(), from.fileText());
            if (made.problem() != null) throw new Engine.Refused(made.problem());
            made.setTop(ShopFile.TITLE, title);
        } else {
            String currency = Json.str(p, "currency");
            currency = currency == null || currency.isBlank() ? ShopFile.COINS : currency.trim();
            String label = Json.str(p, "currencyLabel");
            label = label == null || label.isBlank() ? currency.replace('_', ' ') : label.trim();
            made = ShopFile.create(name.trim(), title, currency, label, folderIsCrlf());
        }
        current = made;
        savedShop = null;
        links = null;
        undo.clear();
        redo.clear();
        version++;
        return document();
    }

    /**
     * Whether the folder's shop files are CRLF, so a new one matches them; the first one decides.
     */
    private boolean folderIsCrlf() throws IOException {
        for (String n : names()) {
            try {
                return ShopFile.read(fileFor(n), n).crlf();
            } catch (IOException | RuntimeException ignored) {
                // Try the next.
            }
        }
        return System.lineSeparator().equals("\r\n");
    }

    private boolean dirtyShop() {
        return current != null && (savedShop == null || !current.fileText().equals(savedShop));
    }

    private boolean dirtyLinks() {
        return links != null && savedLinks != null && !links.fileText().equals(savedLinks);
    }

    private boolean dirty() {
        return dirtyShop() || dirtyLinks();
    }

    // --- the document ------------------------------------------------------------------------

    synchronized Map<String, Object> document() throws IOException {
        if (current == null) return null;
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("name", current.name);
        doc.put("version", version);
        doc.put("file", shown(fileFor(current.name)));
        doc.put("isNew", savedShop == null);
        doc.put("problem", current.problem());
        doc.put("dirty", dirty());
        doc.put("canUndo", !undo.isEmpty());
        doc.put("canRedo", !redo.isEmpty());
        doc.put("max", SERVER_SHOP_SIZE);
        if (current.problem() != null) return doc;

        doc.put("title", current.topText(ShopFile.TITLE));
        doc.put("comment", current.topText(ShopFile.COMMENT));
        doc.put("currencyLabel", current.topText(ShopFile.CURRENCY_LABEL));
        doc.put("currency", currency(current.topText(ShopFile.CURRENCY)));

        List<Object> rows = new ArrayList<>();
        List<Map<String, Object>> entries = current.entries();
        for (int i = 0; i < entries.size(); i++) rows.add(row(entries.get(i), i));
        doc.put("items", rows);
        doc.put("count", entries.size());
        doc.put(
                "problems",
                rows.stream().filter(r -> ((Map<?, ?>) r).get("problem") != null).count());

        ShopLinks l = links();
        if (l != null) {
            Map<String, Object> ln = new LinkedHashMap<>();
            ln.put("file", shown(linksFile));
            ln.put("problem", l.problem());
            List<Object> mine = new ArrayList<>(), others = new ArrayList<>();
            List<Map<String, Object>> all = l.entries();
            for (int i = 0; i < all.size(); i++) {
                Map<String, Object> e = all.get(i);
                if (ShopLinks.shopsOf(e).contains(current.name)) mine.add(link(e, i));
                else
                    others.add(
                            Map.of(
                                    "index", i,
                                    "label", linkLabel(e),
                                    "shops", ShopLinks.shopsOf(e).size()));
            }
            ln.put("entries", mine);
            ln.put("others", others);
            doc.put("links", ln);
        }
        if (scriptsDir != null) {
            doc.put("code", codeOpening(current.name));
        }
        return doc;
    }

    /**
     * The currency as the page shows it: an item (with its name), or points in a varbit or save.
     */
    private Map<String, Object> currency(String raw) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("raw", raw);
        if (raw == null) {
            c.put("kind", "none");
        } else if (raw.startsWith(ShopFile.VARBIT)) {
            c.put("kind", "varbit");
            c.put("value", raw.substring(ShopFile.VARBIT.length()));
        } else if (raw.startsWith(ShopFile.SAVED)) {
            c.put("kind", "saved");
            c.put("value", raw.substring(ShopFile.SAVED.length()));
        } else {
            c.put("kind", "item");
            c.put("value", raw);
            Integer id = objs.get(raw);
            if (id == null && raw.matches("\\d+")) id = Integer.parseInt(raw);
            c.put("itemId", id);
            c.put("label", id == null ? null : label(id));
            if (id == null && !objs.isEmpty())
                c.put(
                        "problem",
                        "No item '" + raw + "' in the symbols: the server cannot load this shop");
        }
        return c;
    }

    private Map<String, Object> row(Map<String, Object> e, int index) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("index", index);
        Object symbol = e.get(ShopFile.ITEM);
        Integer id = e.get(ShopFile.ID) instanceof Integer i ? i : null;
        Integer resolved =
                id != null ? id : symbol == null ? null : objs.get(String.valueOf(symbol));
        r.put("symbol", symbol == null ? null : String.valueOf(symbol));
        r.put("id", id);
        r.put("itemId", resolved);
        String label = resolved == null ? null : label(resolved);
        r.put(
                "label",
                label != null
                        ? label
                        : symbol != null
                                ? String.valueOf(symbol)
                                : id != null ? "Item " + id : "(no item)");
        // A shop sells a noted item as the note itself ("cert_salmon"): Noted swaps the line
        // between
        // the two.
        r.put("noted", resolved != null && isNote(resolved));
        r.put("canNote", resolved != null && noteFlip(resolved) != null);
        r.put("price", e.get(ShopFile.PRICE));
        r.put("stock", e.get(ShopFile.STOCK));
        String noteKey =
                e.containsKey(ShopFile.COMMENT)
                        ? ShopFile.COMMENT
                        : e.containsKey(ShopFile.NAME) ? ShopFile.NAME : null;
        r.put("note", noteKey == null ? null : String.valueOf(e.get(noteKey)));
        r.put("problem", itemProblem(e, symbol, id, resolved, index));
        return r;
    }

    /**
     * What the server does wrong with this item, by the rules of its ShopSystem.read; null when
     * nothing.
     */
    private String itemProblem(
            Map<String, Object> e, Object symbol, Integer id, Integer resolved, int index) {
        if (!(e.get(ShopFile.PRICE) instanceof Integer)
                || !(e.get(ShopFile.STOCK) instanceof Integer))
            return "Needs a whole-number price and stock: without them the server cannot load this"
                    + " shop";
        if (symbol == null && id == null) return "Names no item: the server skips it";
        if (id == null && resolved == null && !objs.isEmpty())
            return "No item '" + symbol + "' in the symbols: the server skips it";
        if (resolved != null && items != null && label(resolved) == null && !exists(resolved))
            return "No item " + resolved + " in the cache";
        if (index >= SERVER_SHOP_SIZE)
            return "Past the "
                    + SERVER_SHOP_SIZE
                    + " items the shop window holds: the server leaves it out";
        return null;
    }

    private boolean exists(int id) {
        try {
            return items.load(id) != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** An item's name from the cache, a noted one as "X (noted)"; null when there is none. */
    private String label(int id) {
        if (items == null) return null;
        if (itemLabels.containsKey(id)) return itemLabels.get(id);
        String name = null;
        try {
            com.ucm.item.ItemCache.ItemEntry e = items.load(id);
            name = e.getString("name");
            if ((name == null || name.isEmpty()) && e.getInt("noted_id") != null) {
                String base = items.load(e.getInt("noted_id")).getString("name");
                if (base != null && !base.isEmpty()) name = base + " (noted)";
            }
        } catch (IOException | RuntimeException ex) {
            // Missing item, missing name.
        }
        if (name != null && name.isEmpty()) name = null;
        itemLabels.put(id, name);
        return name;
    }

    private Map<String, Object> link(Map<String, Object> e, int index) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("index", index);
        String locOption =
                e.get(ShopLinks.LOC_OPTION) == null
                        ? null
                        : String.valueOf(e.get(ShopLinks.LOC_OPTION));
        String option = locOption == null ? ShopLinks.DEFAULT_LOC_OPTION : locOption;
        List<Object> ns = new ArrayList<>();
        for (String s : ShopLinks.strings(e, ShopLinks.NPCS)) ns.add(member("npc", s, null));
        List<Object> ls = new ArrayList<>();
        for (String s : ShopLinks.strings(e, ShopLinks.LOCS)) ls.add(member("loc", s, option));
        out.put("npcs", ns);
        out.put("locs", ls);
        out.put("locOption", locOption);
        out.put("greeting", e.get(ShopLinks.GREETING));
        out.put("comment", e.get(ShopLinks.COMMENT));
        out.put("calls", ShopLinks.strings(e, ShopLinks.CALLS));
        List<Object> shops = new ArrayList<>();
        if (e.get(ShopLinks.SHOPS) instanceof List<?> l) {
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m)) continue;
                String shop =
                        m.get(ShopLinks.SHOP) == null
                                ? null
                                : String.valueOf(m.get(ShopLinks.SHOP));
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("shop", shop);
                s.put("name", m.get(ShopLinks.NAME));
                s.put("title", shop == null ? null : titleOf(shop));
                s.put("here", current.name.equals(shop));
                s.put(
                        "exists",
                        shop != null
                                && (current.name.equals(shop)
                                        || Files.isRegularFile(
                                                folder.resolve(shop + FileNames.JSON))));
                shops.add(s);
            }
        }
        out.put("shops", shops);
        return out;
    }

    /** One npc or object in a link: its name, options and what stops the server using it. */
    private Map<String, Object> member(String kind, String symbol, String locOption) {
        boolean npc = kind.equals("npc");
        Integer id = (npc ? npcs : locs).get(symbol);
        com.ucm.toml.Defs defs = npc ? npcDefs : objDefs;
        com.ucm.toml.Defs.Def def = id == null || defs == null ? null : defs.get(id);
        List<String> options = new ArrayList<>();
        if (def != null) for (String a : def.actions) if (a != null && !a.isBlank()) options.add(a);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", symbol);
        m.put("id", id);
        m.put("name", def == null ? null : def.label());
        m.put("options", options);
        String problem = null;
        if (id == null && !(npc ? npcs : locs).isEmpty()) {
            problem =
                    "The server knows no "
                            + (npc ? "npc" : "object")
                            + " '"
                            + symbol
                            + "': it skips this one";
        } else if (def != null
                && npc
                && !has(options, ShopLinks.TRADE)
                && !has(options, ShopLinks.TALK_TO)) {
            problem =
                    "Has neither Trade nor Talk-to, so nothing opens the shop. Duplicate it in the"
                            + " NPC Manager and give the copy Trade";
        } else if (def != null && !npc && !has(options, locOption)) {
            problem = "Has no '" + locOption + "' option, so nothing opens the shop";
        }
        m.put("problem", problem);
        if (npc && id != null) m.put("spawns", spawnsOf(id));
        return m;
    }

    private static boolean has(List<String> options, String option) {
        for (String o : options) if (o.equalsIgnoreCase(option)) return true;
        return false;
    }

    /** Where npc [id] stands in the server's spawns, as [x, y, plane]; empty without a server. */
    private List<List<Integer>> spawnsOf(int id) {
        if (spawns == null) {
            spawns = new HashMap<>();
            if (layout != null) {
                try {
                    com.ucm.packed.ServerSpawns s =
                            com.ucm.packed.ServerSpawns.read(layout, i -> null);
                    for (com.ucm.toml.NpcSpawns.Spawn sp : s.spawns().all())
                        spawns.computeIfAbsent(sp.id, k -> new ArrayList<>())
                                .add(List.of(sp.x, sp.y, sp.z));
                } catch (RuntimeException ignored) {
                    // Spawns are a nicety here.
                }
            }
        }
        return spawns.getOrDefault(id, List.of());
    }

    /**
     * A link as one line, for the list of others this shop can join: its npcs and objects, and its
     * shops.
     */
    private static String linkLabel(Map<String, Object> e) {
        List<String> who = new ArrayList<>(ShopLinks.strings(e, ShopLinks.NPCS));
        who.addAll(ShopLinks.strings(e, ShopLinks.LOCS));
        return (who.isEmpty() ? "(nobody)" : String.join(", ", who))
                + " → "
                + String.join(", ", ShopLinks.shopsOf(e));
    }

    // --- edits -------------------------------------------------------------------------------

    synchronized Map<String, Object> edit(Map<String, Object> p) throws IOException {
        if (current == null) throw new Engine.Refused("No shop is open");
        if (current.problem() != null) throw new Engine.Refused(current.problem());
        if (!(p.get("version") instanceof Number n) || n.intValue() != version)
            throw new Engine.Refused("The shop changed while that was on its way - try again");
        String op = Json.str(p, "op");
        ShopLinks l = links();
        String[] before = {current.fileText(), l == null ? null : l.fileText()};
        try {
            switch (op == null ? "" : op) {
                case "top" -> setTop(Json.str(p, "field"), Json.str(p, "value"));
                case "currencyItem" -> setCurrencyItem(intOf(p, "itemId"));
                case "item" ->
                        setItem(intOf(p, "index"), Json.str(p, "field"), Json.str(p, "value"));
                case "add" -> addItem(intOf(p, "index"), intOf(p, "itemId"));
                case "change" -> changeItem(intOf(p, "index"), intOf(p, "itemId"));
                case "remove" -> current.removeItem(intOf(p, "index"));
                case "move" -> current.moveItem(intOf(p, "index"), intOf(p, "to"));
                case "linkNew" -> linkNew(Json.str(p, "kind"), intOf(p, "id"));
                case "linkAdd" -> linkAdd(intOf(p, "entry"), Json.str(p, "kind"), intOf(p, "id"));
                case "linkDrop" ->
                        linkDrop(intOf(p, "entry"), Json.str(p, "kind"), Json.str(p, "symbol"));
                case "linkSet" ->
                        linkSet(intOf(p, "entry"), Json.str(p, "field"), Json.str(p, "value"));
                case "linkCalls" -> linkCalls(intOf(p, "entry"), Json.list(p, "calls"));
                case "linkJoin" -> linkShopAdd(intOf(p, "entry"), current.name);
                case "linkShopName" ->
                        linkShopName(intOf(p, "entry"), intOf(p, "at"), Json.str(p, "value"));
                case "linkShopRemove" -> linkShopRemove(intOf(p, "entry"), intOf(p, "at"));
                case "linkShopMove" ->
                        linkShopMove(intOf(p, "entry"), intOf(p, "at"), intOf(p, "to"));
                case "linkRemove" -> needLinks().remove(intOf(p, "entry"));
                default -> throw new Engine.Refused("Unknown edit: " + op);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            restore(before);
            throw new Engine.Refused(e.getMessage());
        } catch (Engine.Refused e) {
            restore(before);
            throw e;
        }
        boolean changed =
                !before[0].equals(current.fileText())
                        || links != null && !Objects.equals(before[1], links.fileText());
        if (changed) {
            undo.push(before);
            if (undo.size() > MAX_UNDO) undo.removeLast();
            redo.clear();
        }
        version++;
        return document();
    }

    private void restore(String[] texts) {
        current.restore(texts[0]);
        if (links != null && texts[1] != null) links.restore(texts[1]);
    }

    private void setTop(String field, String value) {
        if (!List.of(ShopFile.TITLE, ShopFile.CURRENCY, ShopFile.CURRENCY_LABEL, ShopFile.COMMENT)
                .contains(field)) throw new Engine.Refused("Not a shop field: " + field);
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() && !field.equals(ShopFile.COMMENT))
            throw new Engine.Refused(
                    "The shop needs its "
                            + (field.equals(ShopFile.CURRENCY_LABEL) ? "currency's name" : field));
        current.setTop(field, v.isEmpty() ? null : v);
    }

    /** Pays the shop in item [id], named by its symbol as the server reads a currency. */
    private void setCurrencyItem(int id) {
        String symbol = objNames.get(id);
        if (symbol == null && !objNames.isEmpty())
            throw new Engine.Refused(
                    "Item " + id + " has no symbol name, and the server names a currency by one");
        current.setTop(ShopFile.CURRENCY, symbol != null ? symbol : String.valueOf(id));
        String name = label(id);
        if (name != null)
            current.setTop(ShopFile.CURRENCY_LABEL, name.toLowerCase(java.util.Locale.ROOT));
    }

    private void setItem(int index, String field, String value) {
        String v = value == null ? "" : value.trim();
        switch (field == null ? "" : field) {
            case "price", "stock" -> current.setItem(index, field, wholeNumber(v, field));
            case "noted" -> setNoted(index, v.equals("true"));
            case "note" -> {
                Map<String, Object> e = current.entries().get(index);
                String key =
                        e.containsKey(ShopFile.NAME) && !e.containsKey(ShopFile.COMMENT)
                                ? ShopFile.NAME
                                : ShopFile.COMMENT;
                current.setItem(index, key, v.isEmpty() ? null : v);
            }
            default -> throw new Engine.Refused("Not an item field: " + field);
        }
    }

    private static int wholeNumber(String v, String what) {
        try {
            long n = Long.parseLong(v.replaceAll("[,_\\s]", ""));
            if (n < 0 || n > Integer.MAX_VALUE) throw new NumberFormatException();
            return (int) n;
        } catch (NumberFormatException e) {
            throw new Engine.Refused(
                    "The "
                            + what
                            + " is a whole number from 0 to "
                            + String.format("%,d", Integer.MAX_VALUE));
        }
    }

    private void addItem(int index, int id) {
        String name = label(id);
        current.insertItem(
                index,
                current.newItem(objNames.get(id), id, name, defaultPrice(id), defaultStock()));
    }

    /** The item's value from the cache in a coin shop, as the server's own shops price them. */
    private int defaultPrice(int id) {
        String cur = current.topText(ShopFile.CURRENCY);
        if (items == null || cur == null || !cur.equals(ShopFile.COINS)) return FALLBACK_PRICE;
        try {
            Integer cost = items.load(id).getInt("cost");
            return cost == null || cost <= 0 ? FALLBACK_PRICE : cost;
        } catch (IOException | RuntimeException e) {
            return FALLBACK_PRICE;
        }
    }

    /** The stock most of this shop's items show, so a new one fits in. */
    private int defaultStock() {
        Map<Integer, Integer> counts = new HashMap<>();
        for (Map<String, Object> e : current.entries())
            if (e.get(ShopFile.STOCK) instanceof Integer s) counts.merge(s, 1, Integer::sum);
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(FALLBACK_STOCK);
    }

    /** Makes item [index] sell item [id] instead, keeping its price, stock and notes. */
    private void changeItem(int index, int id) {
        Map<String, Object> e = current.entries().get(index);
        Integer oldId = itemAt(index);
        String oldName = oldId == null ? null : label(oldId);
        swapItem(index, id);
        // A note that was the old item's name follows the item.
        String name = label(id);
        for (String key : List.of(ShopFile.COMMENT, ShopFile.NAME)) {
            if (name != null && oldName != null && oldName.equals(e.get(key)))
                current.setItem(index, key, name);
        }
    }

    /** The item a line names, by its id or its symbol; null when neither is known. */
    private Integer itemAt(int index) {
        Map<String, Object> e = current.entries().get(index);
        if (e.get(ShopFile.ID) instanceof Integer i) return i;
        Object symbol = e.get(ShopFile.ITEM);
        return symbol == null ? null : objs.get(String.valueOf(symbol));
    }

    /**
     * Points a line at item [id], by its symbol where it has one, as the line named the old one.
     */
    private void swapItem(int index, int id) {
        Map<String, Object> e = current.entries().get(index);
        String symbol = objNames.get(id);
        if (symbol != null && (e.get(ShopFile.ITEM) != null || !e.containsKey(ShopFile.ID))) {
            current.setItem(index, ShopFile.ITEM, symbol);
            current.setItem(index, ShopFile.ID, null);
        } else {
            current.setItem(index, ShopFile.ID, id);
            current.setItem(index, ShopFile.ITEM, null);
        }
    }

    /**
     * Sells the line's item noted or not: the item and its note are separate items, so this swaps
     * one for the other. The note is left as it was: "Salmon" still says what it is.
     */
    private void setNoted(int index, boolean noted) {
        Integer id = itemAt(index);
        if (id == null) throw new Engine.Refused("This line names no item the cache has");
        if (isNote(id) == noted) return;
        Integer other = noteFlip(id);
        if (other == null) throw new Engine.Refused(label(id) + " has no noted form");
        swapItem(index, other);
    }

    /** An item's noted_id and noted_template, from the cache; nulls when unknown. */
    private Integer[] noteOf(int id) {
        return notes.computeIfAbsent(
                id,
                k -> {
                    if (items == null) return new Integer[2];
                    try {
                        com.ucm.item.ItemCache.ItemEntry e = items.load(k);
                        return new Integer[] {e.getInt("noted_id"), e.getInt("noted_template")};
                    } catch (IOException | RuntimeException ex) {
                        return new Integer[2];
                    }
                });
    }

    /** Whether [id] is a note: drawn from a template over the item it stands for. */
    private boolean isNote(int id) {
        Integer template = noteOf(id)[1];
        return template != null && template != -1;
    }

    /**
     * The other half of [id]'s pair: its note for an item, its item for a note; null when it has
     * none (coins, arrows, anything stackable).
     */
    private Integer noteFlip(int id) {
        Integer link = noteOf(id)[0];
        if (link == null || link <= 0) return null;
        if (isNote(id)) return link;
        return isNote(link) ? link : null;
    }

    private String symbolOf(String kind, int id) {
        boolean npc = "npc".equals(kind);
        if (!npc && !"loc".equals(kind))
            throw new Engine.Refused("Link an npc or an object, not " + kind);
        String s = (npc ? npcNames : locNames).get(id);
        if (s == null)
            throw new Engine.Refused(
                    (npc ? "NPC " : "Object ")
                            + id
                            + " has no symbol name, and the links file names "
                            + (npc ? "npcs" : "objects")
                            + " by one");
        return s;
    }

    /**
     * Refuses [symbol] when another link already has it: the server opens one shop list per npc.
     */
    private void notLinked(ShopLinks l, String kind, String symbol) {
        String key = "npc".equals(kind) ? ShopLinks.NPCS : ShopLinks.LOCS;
        List<Map<String, Object>> all = l.entries();
        for (int i = 0; i < all.size(); i++) {
            if (ShopLinks.strings(all.get(i), key).contains(symbol))
                throw new Engine.Refused(
                        symbol
                                + " already opens "
                                + String.join(", ", ShopLinks.shopsOf(all.get(i)))
                                + ": add this shop to that link instead");
        }
    }

    private void linkNew(String kind, int id) throws IOException {
        ShopLinks l = needLinks();
        String symbol = symbolOf(kind, id);
        notLinked(l, kind, symbol);
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("npc".equals(kind) ? ShopLinks.NPCS : ShopLinks.LOCS, List.of(symbol));
        e.put(ShopLinks.SHOPS, List.of(shopRef(current.name)));
        l.add(e);
    }

    private void linkAdd(int entry, String kind, int id) throws IOException {
        ShopLinks l = needLinks();
        String symbol = symbolOf(kind, id);
        notLinked(l, kind, symbol);
        String key = "npc".equals(kind) ? ShopLinks.NPCS : ShopLinks.LOCS;
        List<String> now = new ArrayList<>(ShopLinks.strings(entryOf(l, entry), key));
        now.add(symbol);
        l.set(entry, key, now);
    }

    /** Takes [symbol] out of a link; a link left with no npc and no object goes. */
    private void linkDrop(int entry, String kind, String symbol) throws IOException {
        ShopLinks l = needLinks();
        Map<String, Object> e = entryOf(l, entry);
        String key = "npc".equals(kind) ? ShopLinks.NPCS : ShopLinks.LOCS;
        List<String> now = new ArrayList<>(ShopLinks.strings(e, key));
        if (!now.remove(symbol)) throw new Engine.Refused(symbol + " is not in that link");
        String other = key.equals(ShopLinks.NPCS) ? ShopLinks.LOCS : ShopLinks.NPCS;
        if (now.isEmpty() && ShopLinks.strings(e, other).isEmpty()) l.remove(entry);
        else l.set(entry, key, now);
    }

    private void linkSet(int entry, String field, String value) throws IOException {
        ShopLinks l = needLinks();
        entryOf(l, entry);
        if (!List.of(ShopLinks.GREETING, ShopLinks.LOC_OPTION, ShopLinks.COMMENT).contains(field))
            throw new Engine.Refused("Not a link field: " + field);
        String v = value == null ? "" : value.trim();
        // The default option is left unwritten, as the server's file has it.
        if (field.equals(ShopLinks.LOC_OPTION) && v.equalsIgnoreCase(ShopLinks.DEFAULT_LOC_OPTION))
            v = "";
        l.set(entry, field, v.isEmpty() ? null : v);
    }

    private void linkCalls(int entry, List<Object> calls) throws IOException {
        ShopLinks l = needLinks();
        entryOf(l, entry);
        List<String> clean = new ArrayList<>();
        if (calls != null)
            for (Object c : calls)
                if (c != null && !String.valueOf(c).isBlank()) clean.add(String.valueOf(c).trim());
        l.set(entry, ShopLinks.CALLS, clean);
    }

    /**
     * Adds [shop] to a link's list. With more than one shop the server asks "Which store?", each
     * line the shop's menu name or else its title, so no name is written for it here.
     */
    private void linkShopAdd(int entry, String shop) throws IOException {
        ShopLinks l = needLinks();
        Map<String, Object> e = entryOf(l, entry);
        if (ShopLinks.shopsOf(e).contains(shop))
            throw new Engine.Refused("That link already opens " + shop);
        List<Object> now = shopList(e);
        if (now.size() >= SERVER_LINK_SHOPS)
            throw new Engine.Refused(
                    "That link already opens "
                            + SERVER_LINK_SHOPS
                            + " shops, all its \"Which store?\" menu holds");
        now.add(shopRef(shop));
        l.set(entry, ShopLinks.SHOPS, now);
    }

    private static Map<String, Object> shopRef(String shop) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(ShopLinks.SHOP, shop);
        return m;
    }

    /**
     * Shop [shop]'s title, for the menu line of a link that gives it no name; null when unreadable.
     */
    private String titleOf(String shop) {
        try {
            ShopFile f = current.name.equals(shop) ? current : ShopFile.read(fileFor(shop), shop);
            return f.topText(ShopFile.TITLE);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Sets the menu name of a link's shop [at]; blank takes it out, and the menu shows its title.
     */
    private void linkShopName(int entry, int at, String value) throws IOException {
        ShopLinks l = needLinks();
        List<Object> now = shopList(entryOf(l, entry));
        if (at < 0 || at >= now.size()) throw new Engine.Refused("No such shop in that link");
        Map<String, Object> m = new LinkedHashMap<>(asMap(now.get(at)));
        String v = value == null ? "" : value.trim();
        m.put(ShopLinks.NAME, v.isEmpty() ? null : v);
        now.set(at, m);
        l.set(entry, ShopLinks.SHOPS, now);
    }

    /** Takes a shop out of a link; a link whose last shop goes is removed. */
    private void linkShopRemove(int entry, int at) throws IOException {
        ShopLinks l = needLinks();
        List<Object> now = shopList(entryOf(l, entry));
        if (at < 0 || at >= now.size()) throw new Engine.Refused("No such shop in that link");
        now.remove(at);
        if (now.isEmpty()) l.remove(entry);
        else l.set(entry, ShopLinks.SHOPS, now);
    }

    private void linkShopMove(int entry, int at, int to) throws IOException {
        ShopLinks l = needLinks();
        List<Object> now = shopList(entryOf(l, entry));
        if (at < 0 || at >= now.size()) throw new Engine.Refused("No such shop in that link");
        Object m = now.remove(at);
        now.add(Math.max(0, Math.min(to, now.size())), m);
        l.set(entry, ShopLinks.SHOPS, now);
    }

    private static List<Object> shopList(Map<String, Object> e) {
        return e.get(ShopLinks.SHOPS) instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static Map<String, Object> entryOf(ShopLinks l, int entry) {
        List<Map<String, Object>> all = l.entries();
        if (entry < 0 || entry >= all.size()) throw new Engine.Refused("No such link");
        return all.get(entry);
    }

    private static int intOf(Map<String, Object> p, String key) {
        if (!(p.get(key) instanceof Number n)) throw new Engine.Refused("Missing " + key);
        return n.intValue();
    }

    private static String nonBlank(String v, String what) {
        if (v == null || v.isBlank()) throw new Engine.Refused("The shop needs " + what);
        return v.trim();
    }

    // --- history -----------------------------------------------------------------------------

    synchronized Map<String, Object> undo() throws IOException {
        return step(undo, redo);
    }

    synchronized Map<String, Object> redo() throws IOException {
        return step(redo, undo);
    }

    private Map<String, Object> step(Deque<String[]> from, Deque<String[]> to) throws IOException {
        if (current == null || from.isEmpty()) return document();
        to.push(new String[] {current.fileText(), links == null ? null : links.fileText()});
        restore(from.pop());
        version++;
        return document();
    }

    /** Drops the open shop's unsaved changes and the links file's. */
    synchronized Map<String, Object> revert() throws IOException {
        if (current == null) return null;
        links = null;
        if (savedShop == null) {
            current = null;
            undo.clear();
            redo.clear();
            version++;
            return null;
        }
        return open(current.name);
    }

    // --- saving ------------------------------------------------------------------------------

    /**
     * Writes the shop and the links file, unless either changed on disk since it was read and
     * [force] is not given.
     */
    synchronized Map<String, Object> save(boolean force) throws IOException {
        if (current == null) throw new Engine.Refused("No shop is open");
        Path f = fileFor(current.name);
        List<String> wrote = new ArrayList<>();
        if (!force) {
            String onDisk =
                    Files.isRegularFile(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
            if (dirtyShop() && !Objects.equals(onDisk, savedShop))
                return Map.of("conflict", f.toString());
            if (dirtyLinks()
                    && !Files.readString(linksFile, StandardCharsets.UTF_8).equals(savedLinks))
                return Map.of("conflict", linksFile.toString());
        }
        if (dirtyShop()) {
            Files.writeString(f, current.fileText(), StandardCharsets.UTF_8);
            savedShop = current.fileText();
            wrote.add(shown(f));
        }
        if (dirtyLinks()) {
            Files.writeString(linksFile, links.fileText(), StandardCharsets.UTF_8);
            savedLinks = links.fileText();
            wrote.add(shown(linksFile));
        }
        version++;
        return Map.of(
                "said",
                wrote.isEmpty()
                        ? "Nothing to save"
                        : "Saved "
                                + String.join(" and ", wrote)
                                + "  ·  the server reads it at its next start",
                "document",
                document());
    }

    synchronized Map<String, Object> source() {
        if (current == null) throw new Engine.Refused("No shop is open");
        return Map.of(
                "file",
                fileFor(current.name).toString(),
                "text",
                current.fileText(),
                "dirty",
                dirtyShop());
    }

    // --- deleting ----------------------------------------------------------------------------

    /**
     * What deleting [name] would do: the links it is taken out of, and the code that still opens
     * it.
     */
    synchronized Map<String, Object> deletePlan(String name) throws IOException {
        need();
        fileFor(name);
        List<String> inLinks = new ArrayList<>();
        ShopLinks l = links();
        if (l != null && l.problem() == null)
            for (Map<String, Object> e : l.entries())
                if (ShopLinks.shopsOf(e).contains(name)) inLinks.add(linkLabel(e));
        return Map.of(
                "name",
                name,
                "file",
                shown(fileFor(name)),
                "links",
                inLinks,
                "code",
                codeOpening(name));
    }

    /**
     * Deletes shop [name]'s file and takes it out of every link (a link left with no shop goes),
     * writing the links file at once. Refused while the server's code opens it, or while the links
     * file has unsaved changes of another shop's.
     */
    synchronized Map<String, Object> delete(String name) throws IOException {
        need();
        Path f = fileFor(name);
        List<String> code = codeOpening(name);
        if (!code.isEmpty())
            throw new Engine.Refused(
                    name
                            + " is opened from the server's code ("
                            + String.join(", ", code)
                            + "): take it out there first");
        boolean isOpen = current != null && current.name.equals(name);
        if (!isOpen && dirty())
            throw new Engine.Refused("Save or drop the open shop's changes first");
        ShopLinks l = links();
        if (l != null && l.problem() == null) {
            if (isOpen) links.restore(savedLinks);
            for (int i = l.size() - 1; i >= 0; i--) {
                Map<String, Object> e = l.entries().get(i);
                List<Object> now = shopList(e);
                boolean changed =
                        now.removeIf(o ->
                                o instanceof Map<?, ?> m
                                        && name.equals(String.valueOf(m.get(ShopLinks.SHOP))));
                if (!changed) continue;
                if (now.isEmpty()) l.remove(i);
                else l.set(i, ShopLinks.SHOPS, now);
            }
            if (!l.fileText().equals(savedLinks)) {
                Files.writeString(linksFile, l.fileText(), StandardCharsets.UTF_8);
                savedLinks = l.fileText();
            }
        }
        Files.deleteIfExists(f);
        if (isOpen) {
            current = null;
            savedShop = null;
            undo.clear();
            redo.clear();
        }
        version++;
        return Map.of(
                "said",
                "Deleted " + shown(f) + "  ·  the server reads its shops at its next start");
    }

    // --- pictures ----------------------------------------------------------------------------

    /**
     * An npc's picture for its link, as the Drop Table Editor draws one; empty when it has no
     * model.
     */
    synchronized Map<String, Object> portrait(int id) throws IOException {
        follow();
        java.awt.image.BufferedImage art =
                com.ucm.drops.DropArt.npc(List.of(id), npcDefs, items, textures, PORTRAIT);
        if (art == null) return Map.of();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(art, "png", bytes);
        return Map.of(
                "id",
                id,
                "image",
                "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }
}
