package com.ucm.engine;

import com.ucm.Settings;
import com.ucm.Version;
import com.ucm.toml.Layers;
import com.ucm.update.UpdateCheck;
import com.ucm.update.Updater;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The Java side of the desktop shell.
 *
 * <p>The shell draws every window in HTML; this does the work behind them - the editors, the
 * settings and the update check. It is started by the shell's main process and spoken to over its
 * standard input and output, one JSON message per line:
 *
 * <pre>
 *   in   {"id":7,"method":"settings.get","params":{}}
 *   out  {"id":7,"result":{...}}           or  {"id":7,"error":"why"}
 *   out  {"event":"ready","data":{...}}    unprompted, from this side
 * </pre>
 *
 * <p>A pipe rather than a local port: nothing else on the machine can connect to it, and it closes
 * when the shell does, which is how this process knows to go.
 *
 * <p>Standard output belongs to the protocol. Plenty of the app prints to it - the renderer names
 * the graphics card, the tests report - and one stray line there would be read as a malformed
 * message, so {@code System.out} is pointed at standard error before anything else runs. The shell
 * logs that stream.
 */
public final class Engine {

    /** On exit, work already asked for gets this long to finish, so a save reaches the disk. */
    private static final int SHUTDOWN_GRACE_SECONDS = 15;

    /** The download's progress is sent no more often than this. */
    private static final long PROGRESS_EVERY_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    /** The home screen's headings, in the order they appear. */
    private static final String APPS = "Apps";

    private static final String BROWSERS = "File browsers";

    private static PrintStream protocol;
    private static final Object WRITING = new Object();

    /** The Drop Table Editor's open file, for the shell's port of it. */
    static final Drops DROPS = new Drops();

    /**
     * The Drop Table Editor for a packed cache's server, whose tables are the wiki's (data/drops).
     */
    static final ServerDrops SERVER_DROPS = new ServerDrops();

    /** The Shop Manager's folder, open shop and the server's shop links. */
    static final Shops SHOPS = new Shops();

    /** The Item Manager's open item. */
    static final Items ITEMS = new Items();

    /** The NPC Manager's open npc. */
    static final Npcs NPCS = new Npcs();

    /** The Interface Editor's open widget. */
    static final Interfaces IFACE = new Interfaces();

    /** The Login Screen Editor's screen and its layout. */
    static final LoginScreen LOGIN = new LoginScreen();

    /** The Browser's lists and what it has read of them. */
    static final Browser BROWSER = new Browser();

    /** The Model Viewer's open folder. */
    static final Models MODELS = new Models();

    /** The World Editor's open region. */
    static final World WORLD = new World();

    /** The World Editor's map library and its arrangement board. */
    static final Library LIBRARY = new Library();

    static final PackedSource PACKED = new PackedSource();

    private Engine() {}

    public static void main(String[] args) throws Exception {
        protocol =
                new PrintStream(
                        new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);

        // Numbers the way the rest of the shell writes them. The shell's text
        // is English, and a Dutch system default made its counts read
        // "31.132 items" beside a page that said "1.6 MB".
        java.util.Locale.setDefault(java.util.Locale.Category.FORMAT, java.util.Locale.UK);

        Settings.migrateOnce();

        ExecutorService work =
                Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "engine-request");
                    t.setDaemon(true);
                    return t;
                });

        event("ready", Map.of("version", Version.VERSION));
        com.ucm.Settings.forgetRetiredSignIn();
        com.ucm.update.UsageCount.startInBackground(com.ucm.Prefs.usage());
        // The packed cache's view, brought up to date in the background.
        if (Settings.usePacked()) PACKED.refresh();

        BufferedReader in =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            String message = line;
            work.execute(() -> handle(message));
        }

        // The shell has gone. Whatever it asked for last still finishes - a
        // save that was on its way to disk should get there.
        work.shutdown();
        work.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS);
        System.exit(0);
    }

    // --- the protocol ---------------------------------------------------------------

    /** The answer to a request that ran out of memory, in the user's words: what to do next. */
    private static final String OUT_OF_MEMORY =
            "UCM ran out of memory before this finished, so it may be only partly done. Save your"
                    + " work, then restart UCM.";

    @SuppressWarnings("unchecked")
    private static void handle(String line) {
        Object id = null;
        try {
            Object parsed = Json.parse(line);
            if (!(parsed instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("a message must be an object");
            }
            Map<String, Object> message = (Map<String, Object>) parsed;
            id = message.get("id");
            String method = Json.str(message, "method");
            Map<String, Object> params = Json.obj(message, "params");
            Object result =
                    dispatch(method == null ? "" : method, params == null ? Map.of() : params);
            reply(id, "result", result);
        } catch (Exception ex) {
            String why = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            if (!(ex instanceof Refused)) {
                ex.printStackTrace();
            }
            reply(id, "error", why);
        } catch (Error err) {
            // Answered all the same: the page queues its edits, so a request
            // left without an answer holds every click after it, Save included,
            // and the window looks frozen. Whatever failed to fit has been let
            // go by now, so the small reply has room.
            err.printStackTrace();
            reply(
                    id,
                    "error",
                    err instanceof OutOfMemoryError
                            ? OUT_OF_MEMORY
                            : "UCM hit an internal error: " + err);
        }
    }

    private static void reply(Object id, String kind, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put(kind, value);
        send(out);
    }

    /** Something unprompted, for the shell to react to. */
    static void event(String name, Object data) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("event", name);
        out.put("data", data);
        send(out);
    }

    private static void send(Map<String, Object> message) {
        String text = Json.write(message);
        synchronized (WRITING) {
            protocol.println(text);
            protocol.flush();
        }
    }

    /** A request that was understood and turned down - reported, not logged as a crash. */
    static final class Refused extends RuntimeException {
        Refused(String why) {
            super(why);
        }
    }

    static Object dispatch(String method, Map<String, Object> p) throws Exception {
        PackedSource.guard(method);
        switch (method) {
            case "packed.state":
                return PACKED.state();
            case "packed.refresh":
                return PACKED.refresh();
            case "app.hello":
                return hello();
            case "editors.list":
                return EDITORS;
            case "drops.state":
                return DROPS.state();
            case "drops.list":
                return DROPS.list(Json.str(p, "kind"), Json.str(p, "world"));
            case "drops.open":
                return DROPS.open(Json.str(p, "name"));
            case "drops.document":
                return DROPS.document();
            case "drops.edit":
                return DROPS.edit(p);
            case "drops.undo":
                return DROPS.undo();
            case "drops.redo":
                return DROPS.redo();
            case "drops.revert":
                return DROPS.revert();
            case "drops.saveTargets":
                return DROPS.saveTargets();
            case "drops.save":
                return DROPS.save(Json.list(p, "targets"));
            case "drops.source":
                return DROPS.fileText();
            case "drops.rebuildViewer":
                return DROPS.rebuildViewer(Json.bool(p, "all", false));
            case "drops.chooseNpc":
                return DROPS.chooseNpc(((Number) p.getOrDefault("id", -1L)).intValue());
            case "drops.rates":
                return DROPS.setRates(p);
            case "drops.icons":
                return DROPS.icons(Json.list(p, "ids"));
            case "drops.portrait":
                return DROPS.portrait();
            case "drops.searchItems":
                return DROPS.searchItems(Json.str(p, "query"));
            case "sdrops.state":
                return SERVER_DROPS.state();
            case "sdrops.list":
                return SERVER_DROPS.list(Json.str(p, "group"));
            case "sdrops.open":
                return SERVER_DROPS.open(Json.str(p, "name"));
            case "sdrops.document":
                return SERVER_DROPS.document();
            case "sdrops.edit":
                return SERVER_DROPS.edit(p);
            case "sdrops.undo":
                return SERVER_DROPS.undo();
            case "sdrops.redo":
                return SERVER_DROPS.redo();
            case "sdrops.revert":
                return SERVER_DROPS.revert();
            case "sdrops.save":
                return SERVER_DROPS.save(Json.bool(p, "force", false));
            case "sdrops.source":
                return SERVER_DROPS.source();
            case "sdrops.rate":
                return SERVER_DROPS.setBoost(p);
            case "sdrops.portrait":
                return SERVER_DROPS.portrait();
            case "sdrops.simulate":
                return SERVER_DROPS.simulate(p);
            case "shops.state":
                return SHOPS.state();
            case "shops.chooseFolder":
                return SHOPS.chooseFolder(Json.str(p, "path"));
            case "shops.list":
                return SHOPS.list();
            case "shops.open":
                return SHOPS.open(Json.str(p, "name"));
            case "shops.create":
                return SHOPS.create(p);
            case "shops.document":
                return SHOPS.document();
            case "shops.edit":
                return SHOPS.edit(p);
            case "shops.undo":
                return SHOPS.undo();
            case "shops.redo":
                return SHOPS.redo();
            case "shops.revert":
                return SHOPS.revert();
            case "shops.save":
                return SHOPS.save(Json.bool(p, "force", false));
            case "shops.source":
                return SHOPS.source();
            case "shops.deletePlan":
                return SHOPS.deletePlan(Json.str(p, "name"));
            case "shops.delete":
                return SHOPS.delete(Json.str(p, "name"));
            case "shops.portrait":
                return SHOPS.portrait(((Number) p.getOrDefault("id", -1L)).intValue());
            case "items.state":
                return ITEMS.state();
            case "items.list":
                return ITEMS.list();
            case "items.open":
                return ITEMS.open(((Number) p.getOrDefault("id", -1L)).intValue());
            case "items.document":
                return ITEMS.document();
            case "items.edit":
                return ITEMS.edit(p);
            case "items.undo":
                return ITEMS.undo();
            case "items.redo":
                return ITEMS.redo();
            case "items.revert":
                return ITEMS.revert();
            case "items.save":
                return ITEMS.save(Json.bool(p, "force", false));
            case "items.nextFreeId":
                return ITEMS.nextFreeId();
            case "items.saveAs":
                return ITEMS.saveAs(
                        ((Number) p.get("id")).intValue(), Json.bool(p, "overwrite", false));
            case "items.duplicate":
                return ITEMS.duplicate(
                        ((Number) p.get("id")).intValue(), Json.bool(p, "overwrite", false));
            case "items.source":
                return ITEMS.source();
            case "items.deletePlan":
                return ITEMS.deletePlan();
            case "items.delete":
                return ITEMS.delete();
            case "items.mesh":
                return ITEMS.mesh();
            case "items.tables":
                return ITEMS.tables();
            case "items.inventory":
                return ITEMS.inventory();
            case "items.ground":
                return ITEMS.ground();
            case "items.thumbs":
                return ITEMS.thumbs(Json.list(p, "ids"));
            case "items.setView":
                return ITEMS.setView(p);
            case "items.recentColours":
                return ITEMS.recentColours();
            case "npcs.state":
                return NPCS.state();
            case "npcs.list":
                return NPCS.list();
            case "npcs.open":
                return NPCS.open(((Number) p.getOrDefault("id", -1L)).intValue());
            case "npcs.document":
                return NPCS.document();
            case "npcs.edit":
                return NPCS.edit(p);
            case "npcs.undo":
                return NPCS.undo();
            case "npcs.redo":
                return NPCS.redo();
            case "npcs.revert":
                return NPCS.revert();
            case "npcs.save":
                return NPCS.save(Json.bool(p, "force", false));
            case "npcs.saveAs":
                return NPCS.saveAs(((Number) p.get("id")).intValue());
            case "npcs.nextFreeId":
                return NPCS.nextFreeId();
            case "npcs.source":
                return NPCS.source();
            case "npcs.deletePlan":
                return NPCS.deletePlan();
            case "npcs.delete":
                return NPCS.delete();
            case "npcs.mesh":
                return NPCS.mesh();
            case "npcs.anim":
                return NPCS.anim(((Number) p.getOrDefault("seq", -1L)).intValue());
            case "iface.state":
                return IFACE.state();
            case "iface.open":
                return IFACE.open(Json.str(p, "name"), Json.bool(p, "vanilla", false));
            case "iface.document":
                return IFACE.document();
            case "iface.edit":
                return IFACE.edit(p);
            case "iface.undo":
                return IFACE.undo();
            case "iface.redo":
                return IFACE.redo();
            case "iface.revert":
                return IFACE.revert();
            case "iface.save":
                return IFACE.save(
                        Json.bool(p, "replaceOk", false), Json.bool(p, "changedOk", false));
            case "iface.saveAs":
                return IFACE.saveAs(
                        ((Number) p.get("id")).intValue(), Json.bool(p, "overwrite", false));
            case "iface.create":
                return IFACE.create(p);
            case "iface.nextId":
                return IFACE.nextId();
            case "iface.source":
                return IFACE.source();
            case "iface.sprites":
                return IFACE.sprites(Json.list(p, "ids"));
            case "iface.spriteIds":
                return IFACE.spriteIds();
            case "iface.fonts":
                return IFACE.fonts();
            case "iface.copy":
                return IFACE.copy(Json.list(p, "ids"));
            case "iface.treeMenu":
                return IFACE.treeMenu(
                        ((Number) p.getOrDefault("id", -1L)).intValue(), Json.list(p, "ids"));
            case "iface.previewSize":
                return IFACE.setPreviewSize(
                        ((Number) p.get("w")).intValue(), ((Number) p.get("h")).intValue());
            case "login.open":
                return LOGIN.open(Json.bool(p, "reload", false));
            case "login.document":
                return LOGIN.document();
            case "login.images":
                return LOGIN.images();
            case "login.fonts":
                return LOGIN.fonts();
            case "login.edit":
                return LOGIN.edit(p);
            case "login.undo":
                return LOGIN.undo();
            case "login.redo":
                return LOGIN.redo();
            case "login.reset":
                return LOGIN.reset();
            case "login.reference":
                return LOGIN.reference(Json.str(p, "path"));
            case "login.export":
                return LOGIN.export(Json.str(p, "path"));
            case "login.clientJar":
                return LOGIN.clientJar();
            case "login.scan":
                return LOGIN.scan(Json.str(p, "jar"));
            case "login.apply":
                return LOGIN.apply(
                        Json.str(p, "jar"), ((Number) p.getOrDefault("version", -1L)).intValue());
            case "login.replaceSprite":
                return LOGIN.replaceSprite(
                        Json.str(p, "key"), Json.str(p, "path"), Json.bool(p, "confirmed", false));
            case "login.replaceBackground":
                return LOGIN.replaceBackground(
                        Json.str(p, "path"), Json.bool(p, "confirmed", false));
            case "browser.state":
                return BROWSER.state();
            case "browser.list":
                return BROWSER.list(Json.str(p, "kind"));
            case "browser.detail":
                return BROWSER.detail(
                        Json.str(p, "kind"), ((Number) p.getOrDefault("id", -1L)).intValue());
            case "browser.preview":
                return BROWSER.preview(
                        Json.str(p, "kind"),
                        ((Number) p.getOrDefault("id", -1L)).intValue(),
                        num(p, "w", Browser.PREVIEW_SIZE),
                        num(p, "h", Browser.PREVIEW_SIZE));
            case "browser.anim":
                return BROWSER.anim(Json.str(p, "kind"), num(p, "id", -1), num(p, "seq", -1));
            case "browser.palette":
                return BROWSER.palette();
            case "browser.itemTables":
                return BROWSER.itemTables();
            case "models.state":
                return MODELS.state();
            case "models.open":
                return MODELS.open(Json.str(p, "folder"));
            case "models.preview":
                return MODELS.preview(Json.str(p, "name"));
            case "models.anim":
                return MODELS.anim(Json.str(p, "name"), num(p, "seq", -1));
            case "models.objectInfo":
                return MODELS.objectInfo(num(p, "id", -1));
            case "models.objectPlan":
                return MODELS.objectPlan(Json.str(p, "name"));
            case "models.makeObject":
                return MODELS.makeObject(p);
            case "world.state":
                return WORLD.state();
            case "world.regions":
                return WORLD.regions();
            case "world.open":
                return WORLD.open(Json.str(p, "file"));
            case "world.document":
                return WORLD.document();
            case "world.tiles":
                return WORLD.tiles(num(p, "plane", 0));
            case "world.iconSprites":
                return WORLD.iconSprites(Json.list(p, "areas"));
            case "world.iconChoices":
                return WORLD.iconChoices();
            case "world.picture":
                return WORLD.picture(
                        num(p, "plane", 0),
                        num(p, "cell", World.PICTURE_CELL),
                        Json.bool(p, "objects", true),
                        Json.bool(p, "walls", true),
                        Json.bool(p, "npcs", true),
                        Json.bool(p, "upper", true));
            case "world.surface":
                return p.get("beside") instanceof List<?> b
                        ? WORLD.surface(
                                num(p, "plane", 0),
                                ((Number) b.get(0)).intValue(),
                                ((Number) b.get(1)).intValue())
                        : WORLD.surface(num(p, "plane", 0));
            case "world.mesh":
                return WORLD.mesh(
                        num(p, "plane", 0),
                        Json.str(p, "part"),
                        Json.bool(p, "roofs", false),
                        beside(p));
            case "world.addNeighbour":
                return WORLD.addNeighbour(num(p, "dx", 0), num(p, "dy", 0));
            case "world.removeNeighbour":
                return WORLD.removeNeighbour(num(p, "dx", 0), num(p, "dy", 0));
            case "world.spots":
                return WORLD.spots(num(p, "plane", 0));
            case "world.focus":
                return WORLD.focus(num(p, "dx", 0), num(p, "dy", 0));
            case "library.list":
                return LIBRARY.list();
            case "library.scan":
                return LIBRARY.scan(Json.list(p, "paths"));
            case "library.import":
                return LIBRARY.importMaps(Json.list(p, "paths"));
            case "library.exportPack":
                return LIBRARY.exportPack(Json.list(p, "keys"), Json.str(p, "file"));
            case "library.rename":
                return LIBRARY.rename(Json.str(p, "key"), Json.str(p, "name"));
            case "library.delete":
                return LIBRARY.delete(Json.str(p, "key"));
            case "library.placePlan":
                return LIBRARY.placePlan(Json.str(p, "key"), num(p, "x", -1), num(p, "y", -1));
            case "library.place":
                return LIBRARY.place(Json.str(p, "key"), num(p, "x", -1), num(p, "y", -1));
            case "library.board":
                return LIBRARY.board();
            case "library.thumbs":
                return LIBRARY.thumbs(Json.list(p, "keys"));
            case "library.cells":
                return LIBRARY.cells(Json.list(p, "cells"), Json.bool(p, "pictures", false));
            case "library.arrange":
                return LIBRARY.arrange(Json.obj(p, "changes"));
            case "library.placeSetPlan":
                return LIBRARY.placeSetPlan(Json.list(p, "cells"));
            case "library.placeSet":
                return LIBRARY.placeSet(Json.obj(p, "cells"));
            case "world.textures":
                return WORLD.textures(num(p, "from", 0));
            case "world.pick":
                return WORLD.pick(
                        num(p, "plane", 0), Json.bool(p, "roofs", false), num(p, "id", -1));
            case "world.inspect":
                return WORLD.inspect(
                        num(p, "plane", 0), Json.bool(p, "roofs", false), Json.list(p, "refs"));
            case "world.edit":
                return WORLD.edit(p);
            case "world.undo":
                return WORLD.undo();
            case "world.redo":
                return WORLD.redo();
            case "world.copy":
                return WORLD.copy(num(p, "plane", 0), Json.list(p, "refs"));
            case "world.rampPlan":
                return WORLD.rampPlan(num(p, "plane", 0), Json.list(p, "refs"));
            case "world.spawnFields":
                return WORLD.spawnFields(Json.str(p, "ref"));
            case "world.iconOwner":
                return WORLD.iconOwner(Json.str(p, "ref"), Json.str(p, "kind"));
            case "world.link":
                return WORLD.link(Json.str(p, "ref"), Json.str(p, "kind"), num(p, "owner", -1));
            case "world.unlink":
                return WORLD.unlink(Json.str(p, "ref"));
            case "world.options":
                return WORLD.options(Json.str(p, "kind"), num(p, "id", -1));
            case "world.setOptions":
                return WORLD.setOptions(
                        Json.str(p, "kind"), num(p, "id", -1), Json.list(p, "options"));
            case "world.save":
                return WORLD.save(
                        Json.bool(p, "slotsOk", false),
                        Json.bool(p, "straysOk", false),
                        Json.bool(p, "replaceOk", false));
            case "world.verify":
                return WORLD.verify();
            case "world.discard":
                return WORLD.discard();
            case "world.floors":
                return WORLD.floors();
            case "world.onTiles":
                return WORLD.onTiles(Json.list(p, "refs"));
            case "world.exportPack":
                return WORLD.exportPack(Json.str(p, "file"));
            case "world.keepInLibrary":
                return WORLD.keepInLibrary(Json.str(p, "name"));
            case "world.replaceFrom":
                return WORLD.replaceFrom(Json.list(p, "paths"), Json.str(p, "key"));
            case "home.summary":
                return Home.summary();
            case "home.art":
                return Home.art();
            case "settings.get":
                return settings();
            case "settings.describe":
                return describe(p);
            case "settings.save":
                return save(p);
            case "storage.info":
                return storage();
            case "storage.clearIndex":
                return Map.of("complete", clearIndex());
            case "storage.resetPanels":
                com.ucm.Prefs.clearLayouts();
                return Map.of("ok", true);
            case "updates.check":
                return checkForUpdates(Json.bool(p, "auto", false));
            case "updates.download":
                return downloadUpdate();
            default:
                throw new Refused("Unknown request: " + method);
        }
    }

    // --- app --------------------------------------------------------------------------

    private static Object hello() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", Version.APP_NAME);
        out.put("version", Version.VERSION);
        out.put("java", System.getProperty("java.version"));
        return out;
    }

    // --- editors ------------------------------------------------------------------------

    /**
     * The home screen's editors, in its order: id (the page's view), title, description, heading,
     * ready yet.
     */
    private static final List<Map<String, Object>> EDITORS =
            List.of(
                    editor(
                            Interfaces.EDITOR_ID,
                            "Interface Editor",
                            "Lay out in-game interfaces on a canvas that renders real sprites,"
                                    + " fonts and layer clipping.",
                            APPS,
                            true),
                    editor(
                            Items.EDITOR_ID,
                            "Item Manager",
                            "Preview an item's model as the client draws it, and edit its recolours"
                                    + " and definition fields.",
                            APPS,
                            true),
                    editor(
                            Npcs.EDITOR_ID,
                            "NPC Manager",
                            "Duplicate a server's npcs into new ones, then change their look,"
                                    + " right-click options, colours, levels, bonuses, attacks and"
                                    + " behaviour, with a link to their drop table.",
                            APPS,
                            true),
                    editor(
                            Drops.EDITOR_ID,
                            "Drop Table Editor",
                            "Edit NPC drop tables and see the real chance of every drop, worked out"
                                + " from the weights. Point it at any folder of tables; eco, pvp"
                                + " and even one of your own.",
                            APPS,
                            true),
                    editor(
                            World.EDITOR_ID,
                            "World Editor",
                            "Preview and edit tile flags, NPC spawns, object locations and much"
                                    + " more.",
                            APPS,
                            true),
                    editor(
                            LoginScreen.EDITOR_ID,
                            "Login Screen Editor",
                            "See the login screen assembled from your cache - background, logo,"
                                    + " box, buttons - with every piece listed by sprite id and by"
                                    + " which layer it came from. Arrange the pieces and export the"
                                    + " result.",
                            APPS,
                            true),
                    editor(
                            Browser.EDITOR_ID,
                            "Browser",
                            "Search every object and npc definition in the cache by id or name,"
                                    + " with its size, actions and model.",
                            BROWSERS,
                            true),
                    editor(
                            Models.EDITOR_ID,
                            "Model Viewer",
                            "Open a folder of .dat model files and turn each one round, no cache"
                                    + " needed.",
                            BROWSERS,
                            true),
                    editor(
                            Shops.EDITOR_ID,
                            "Shop Manager",
                            "Edit shop stock and prices in any folder of JSON shop files, with"
                                    + " every item's name and icon. On a server that links shops"
                                    + " by file, choose which NPCs and objects open them.",
                            APPS,
                            true));

    private static Map<String, Object> editor(
            String id, String title, String description, String section, boolean available) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("title", title);
        m.put("description", description);
        m.put("section", section);
        m.put("available", available);
        return m;
    }

    // --- settings -----------------------------------------------------------------------

    private static Object settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        // The TOML cache as set, never the packed cache's view Settings.cache() may stand for: Save
        // writes this back.
        out.put("cache", Settings.tomlCache());
        Map<String, Object> packed = new LinkedHashMap<>();
        packed.put("path", Settings.packedCache());
        packed.put("use", Settings.usePacked());
        packed.put("layout", new LinkedHashMap<>(Settings.serverLayout()));
        out.put("packed", packed);
        Map<String, Object> overrides = new LinkedHashMap<>();
        overrides.put("interfaces", Settings.interfaces());
        overrides.put("sprites", Settings.spritesOverride());
        overrides.put("items", Settings.itemsOverride());
        overrides.put("npcSpawns", Settings.npcSpawns());
        overrides.put("itemSpawns", Settings.itemSpawns());
        out.put("overrides", overrides);
        List<Object> worlds = new ArrayList<>();
        for (int i = 0; i < Settings.WORLDS; i++) {
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("name", Settings.worldName(i));
            w.put("path", Settings.worldFolder(i));
            worlds.add(w);
        }
        out.put("worlds", worlds);
        out.put("dropViewer", Settings.dropViewer());
        out.put("mysteryBoxes", Settings.mysteryBoxes());
        out.put("updateCheck", Settings.updateCheck());
        out.put("updateCheckedAt", Settings.updateCheckedAt());
        out.put("customize", customize());
        out.put("version", Version.VERSION);
        return out;
    }

    /** The saved Customization choices, or none when what is stored cannot be read. */
    private static Object customize() {
        try {
            Object parsed = Json.parse(Settings.customize());
            return parsed instanceof Map<?, ?> ? parsed : new LinkedHashMap<>();
        } catch (RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    private static File file(Object path) {
        return path instanceof String s && !s.isBlank() ? new File(s) : null;
    }

    /**
     * What each folder in a set of settings would give the editors, before anything is saved - the
     * page asks again every time a folder changes.
     *
     * <p>A row is {@code found} when the app will use it without being told (derived from the
     * cache), {@code set} when it has been pointed somewhere, {@code suggest} when there is an
     * obvious folder the app does not pick up by itself, and {@code missing} otherwise.
     */
    private static Object describe(Map<String, Object> p) {
        File cache = file(p.get("cache"));
        Map<String, Object> overrides = Json.obj(p, "overrides");
        Path toml = cache == null ? null : com.ucm.toml.CachePaths.from(cache.toPath()).tomlRoot();
        boolean cacheOk =
                cache != null && cache.isDirectory() && !FolderSummary.cache(cache).isEmpty();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put(
                "cache",
                row(
                        cache == null ? "missing" : cacheOk ? "set" : "bad",
                        cache,
                        cache == null
                                ? "Not set - the editors need this"
                                : cacheOk
                                        ? FolderSummary.cache(cache)
                                        : "No cache here - pick the folder that holds "
                                                + Layers.STOCK));

        List<Object> rows = new ArrayList<>();
        // Interfaces: never derived by the editor, so the best this can do is
        // point at the folder it would most likely be.
        File interfaces = file(overrides == null ? null : overrides.get("interfaces"));
        if (interfaces != null) {
            rows.add(
                    named(
                            "interfaces",
                            "Interfaces",
                            row(
                                    "set",
                                    interfaces,
                                    orNothing(
                                            FolderSummary.interfaces(interfaces),
                                            "No interface files here"))));
        } else {
            Path guess =
                    toml == null ? null : toml.resolve(Layers.DEFAULT_PATCH).resolve("interface");
            rows.add(
                    named(
                            "interfaces",
                            "Interfaces",
                            guess != null && Files.isDirectory(guess)
                                    ? row(
                                            "suggest",
                                            guess.toFile(),
                                            FolderSummary.interfaces(guess.toFile()))
                                    : row("missing", null, "Not set")));
        }
        rows.add(
                derived(
                        "sprites",
                        "Sprites",
                        overrides,
                        cacheOk ? cache : null,
                        FolderSummary::sprites));
        rows.add(
                derived("items", "Items", overrides, cacheOk ? cache : null, FolderSummary::cache));
        rows.add(
                derived(
                        "npcSpawns",
                        "NPC spawns",
                        overrides,
                        spawns(toml, "npcs"),
                        FolderSummary::spawns));
        rows.add(
                derived(
                        "itemSpawns",
                        "Item spawns",
                        overrides,
                        spawns(toml, "items"),
                        FolderSummary::spawns));
        out.put("found", rows);

        List<Object> worlds = new ArrayList<>();
        for (Object w : Json.list(p, "worlds")) {
            @SuppressWarnings("unchecked")
            File f = w instanceof Map<?, ?> m ? file(((Map<String, Object>) m).get("path")) : null;
            worlds.add(
                    f == null
                            ? row("missing", null, "")
                            : row(
                                    "set",
                                    f,
                                    orNothing(FolderSummary.dropTables(f), "No drop tables here")));
        }
        out.put("worlds", worlds);
        out.put("packed", describePacked(Json.obj(p, "packed")));
        File viewer = file(p.get("dropViewer"));
        out.put(
                "dropViewer",
                viewer == null
                        ? row("missing", null, "Not set - the in-game viewer is not refreshed")
                        : row(
                                "set",
                                viewer,
                                orNothing(FolderSummary.viewer(viewer), "No viewer files here")));
        File boxes = file(p.get("mysteryBoxes"));
        out.put(
                "mysteryBoxes",
                boxes == null
                        ? row("missing", null, "Not set - boxes stay out of the world switcher")
                        : row(
                                "set",
                                boxes,
                                orNothing(FolderSummary.boxes(boxes), "No box tables here")));
        return out;
    }

    /**
     * The packed cache's server paths ({@link com.ucm.packed.ServerLayout}) for the folder and
     * paths on the page: {@code found} where the server's own layout has it, {@code set} where it
     * was chosen, {@code bad} where a chosen one is not there, {@code missing} where nothing was
     * found. Each row says what uses it, or what stops without it.
     */
    private static List<Object> describePacked(Map<String, Object> packed) {
        File chosen = file(packed == null ? null : packed.get("path"));
        Map<String, Path> set = new LinkedHashMap<>();
        Map<String, Object> asked = packed == null ? null : Json.obj(packed, "layout");
        if (asked != null) {
            for (Map.Entry<String, Object> e : asked.entrySet()) {
                File f = file(e.getValue());
                if (f != null) set.put(e.getKey(), f.toPath());
            }
        }
        com.ucm.packed.ServerLayout layout =
                com.ucm.packed.ServerLayout.of(chosen == null ? null : chosen.toPath(), set);
        List<Object> rows = new ArrayList<>();
        for (com.ucm.packed.ServerLayout.Key k : com.ucm.packed.ServerLayout.KEYS) {
            Path at = layout.path(k.id());
            boolean there = layout.present(k.id());
            String state =
                    layout.isSet(k.id()) ? (there ? "set" : "bad") : there ? "found" : "missing";
            String text =
                    there
                            ? k.uses()
                            : layout.isSet(k.id())
                                    ? "Not there: "
                                            + k.without()
                                                    .replaceFirst(
                                                            "^(Not found|No customs folder): ", "")
                                    : k.without();
            // A folder UCM saves into that is not made yet is still where the first save goes.
            if (there
                    && k.kind() == com.ucm.packed.ServerLayout.Kind.SAVES
                    && !Files.isDirectory(at)) text += " (made at the first save)";
            Map<String, Object> r =
                    named(k.id(), k.label(), row(state, at == null ? null : at.toFile(), text));
            r.put("group", k.group());
            r.put("file", k.kind() == com.ucm.packed.ServerLayout.Kind.FILE);
            r.put("standard", k.standard());
            Path found = layout.found(k.id());
            r.put("found", found == null ? null : found.toString());
            rows.add(r);
        }
        return rows;
    }

    private static Map<String, Object> row(String state, File path, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", state);
        m.put("path", path);
        m.put("text", text);
        return m;
    }

    private static Map<String, Object> named(String key, String label, Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.putAll(row);
        return m;
    }

    /** A row the app works out from the cache unless it has been overridden. */
    private static Map<String, Object> derived(
            String key,
            String label,
            Map<String, Object> overrides,
            File fromCache,
            java.util.function.Function<File, String> say) {
        File set = file(overrides == null ? null : overrides.get(key));
        if (set != null) {
            return named(
                    key,
                    label,
                    row("set", set, orNothing(say.apply(set), "Nothing recognisable here")));
        }
        if (fromCache == null) {
            return named(
                    key,
                    label,
                    row("missing", null, "Not found - set the cache first, or choose a folder"));
        }
        // Where it was found is the row's path; the text says what is there.
        String what = say.apply(fromCache);
        return named(key, label, row("found", fromCache, what));
    }

    /** Where the World Editor looks for spawns: beside the cache, in data. See CachePaths. */
    private static File spawns(Path toml, String kind) {
        Path cache = toml == null ? null : toml.getParent();
        Path data = cache == null ? null : cache.getParent();
        Path dir = data == null ? null : data.resolve(kind).resolve("spawns");
        return dir != null && Files.isDirectory(dir) ? dir.toFile() : null;
    }

    private static String orNothing(String said, String instead) {
        return said == null || said.isEmpty() ? instead : said;
    }

    /**
     * Writes the lot at once: half a set of folders would leave the editors reading paths that are
     * not there yet.
     */
    private static Object save(Map<String, Object> p) throws Exception {
        Map<String, Object> overrides = Json.obj(p, "overrides");
        Settings.setCache(file(p.get("cache")));
        Settings.setInterfaces(file(overrides == null ? null : overrides.get("interfaces")));
        Settings.setSprites(file(overrides == null ? null : overrides.get("sprites")));
        Settings.setItems(file(overrides == null ? null : overrides.get("items")));
        Settings.setNpcSpawns(file(overrides == null ? null : overrides.get("npcSpawns")));
        Settings.setItemSpawns(file(overrides == null ? null : overrides.get("itemSpawns")));
        List<Object> worlds = Json.list(p, "worlds");
        for (int i = 0; i < Settings.WORLDS; i++) {
            @SuppressWarnings("unchecked")
            Map<String, Object> w =
                    i < worlds.size() && worlds.get(i) instanceof Map<?, ?>
                            ? (Map<String, Object>) worlds.get(i)
                            : null;
            Settings.setWorldFolder(i, w == null ? null : file(w.get("path")));
            Settings.setWorldName(i, w == null ? null : Json.str(w, "name"));
        }
        Settings.setDropViewer(file(p.get("dropViewer")));
        Settings.setMysteryBoxes(file(p.get("mysteryBoxes")));
        Settings.setUpdateCheck(Json.bool(p, "updateCheck", true));
        Map<String, Object> packed = Json.obj(p, "packed");
        if (packed != null) {
            Settings.setPackedCache(file(packed.get("path")));
            Settings.setUsePacked(Json.bool(packed, "use", true));
            // Only when sent, as with customize: a page that knows nothing of the server paths
            // leaves them as they were.
            if (packed.get("layout") instanceof Map<?, ?> layout) {
                Map<String, File> paths = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : layout.entrySet()) {
                    File f = file(e.getValue());
                    if (f != null) paths.put(String.valueOf(e.getKey()), f);
                }
                Settings.setServerLayout(paths);
            }
        }
        // Only when sent: a save from somewhere that knows nothing of it leaves it as it was.
        if (p.get("customize") instanceof Map<?, ?> look) Settings.setCustomize(Json.write(look));
        if (Settings.usePacked()) PACKED.refresh();
        return settings();
    }

    /**
     * Settings > Storage: the item name index ({@code ~/.ucm/index}, NameIndex), the one thing in
     * {@code ~/.ucm} that is a cache. An earlier tally and delete took the whole folder, which also
     * holds the map icon links ({@code links/}): deleting "the index" lost them. Rebuilt the next
     * time an editor needs names.
     */
    private static Path nameIndex() {
        return Path.of(System.getProperty("user.home"), ".ucm", "index");
    }

    private static Object storage() throws IOException {
        long files = 0, bytes = 0;
        if (Files.isDirectory(nameIndex())) {
            try (var walk = Files.walk(nameIndex())) {
                for (Path f : walk.filter(Files::isRegularFile).toList()) {
                    files++;
                    bytes += Files.size(f);
                }
            }
        }
        return Map.of("files", files, "bytes", bytes);
    }

    /**
     * Deletes the name index only; false when some of it could not be deleted (an editor holding a
     * file open).
     */
    private static boolean clearIndex() {
        if (!Files.isDirectory(nameIndex())) return true;
        boolean complete = true;
        try (var walk = Files.walk(nameIndex())) {
            for (Path f : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                try {
                    Files.delete(f);
                } catch (IOException e) {
                    complete = false;
                }
            }
        } catch (IOException e) {
            return false;
        }
        return complete;
    }

    // --- updates -------------------------------------------------------------------------

    /**
     * Asks the feed whether there is a newer build.
     *
     * @param auto true when the shell asks on its own - as it opens, and every few hours while it
     *     stays open - and then the setting applies. Not a six-hour spacing, as the app once had:
     *     that skipped the check at the next opening after any other, so a release published in
     *     between went unseen until hours later. A person pressing "Check now" is always answered.
     */
    private static Object checkForUpdates(boolean auto) {
        if (auto && !Settings.updateCheck()) {
            return Map.of("skipped", true);
        }
        UpdateCheck.Release release = UpdateCheck.fetch(Settings.updateUrl());
        Settings.setUpdateCheckedAt(System.currentTimeMillis());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkedAt", Settings.updateCheckedAt());
        out.put("current", Version.VERSION);
        if (release == null) {
            out.put("problem", "Could not reach the update server");
            return out;
        }
        out.put("version", release.version);
        out.put("notes", release.notes);
        out.put("url", release.url);
        out.put("newer", UpdateCheck.isNewer(release.version, Version.VERSION));
        return out;
    }

    /**
     * Fetches the newer build into the updates folder, checked against the hash the feed published,
     * and says where it landed - for the shell to install once it has closed (app:install-update).
     *
     * <p>The feed is asked again rather than the page telling this where to download from, so what
     * arrives is only ever what the feed names. How far along it is goes out as update-progress
     * events, a few a second at most.
     */
    private static Object downloadUpdate() {
        UpdateCheck.Release release = UpdateCheck.fetch(Settings.updateUrl());
        if (release == null) {
            throw new Refused("Could not reach the update server");
        }
        if (!UpdateCheck.isNewer(release.version, Version.VERSION)) {
            throw new Refused("There is no newer version to install");
        }
        long[] last = {0};
        Path installer =
                Updater.fetch(
                        release,
                        (done, total) -> {
                            long now = System.nanoTime();
                            if (done != total && now - last[0] < PROGRESS_EVERY_NANOS) {
                                return;
                            }
                            last[0] = now;
                            event("update-progress", Map.of("done", done, "total", total));
                        });
        if (installer == null) {
            throw new Refused(Updater.problem());
        }
        return Map.of("installer", installer.toString(), "version", release.version);
    }

    // --- plumbing ------------------------------------------------------------------------

    /** A region shown alongside, as {dx, dy}, when the request names one. */
    private static int[] beside(Map<String, Object> p) {
        return p.get("beside") instanceof List<?> b && b.size() == 2
                ? new int[] {((Number) b.get(0)).intValue(), ((Number) b.get(1)).intValue()}
                : null;
    }

    /** A whole number from the request, or {@code fallback} when it is missing. */
    private static int num(Map<String, Object> p, String name, int fallback) {
        Object v = p.get(name);
        return v instanceof Number n ? n.intValue() : fallback;
    }
}
