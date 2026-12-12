package com.ucm.engine;

import com.ucm.cache.CacheBytes;
import com.ucm.cache.CacheIndex;
import com.ucm.cache.Js5Cache;
import com.ucm.packed.CustomItems;
import com.ucm.packed.JsonText;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Whether the server lets a cache item be traded, worked out as its boot does (ObjTypes.kt, then
 * Untradeables.kt).
 *
 * <p>The client cache cannot say: the view's Tradeable is RuneLite's reading of opcode 65, the
 * Grand Exchange listing, and the Mystery box has none, yet the server lets players trade it
 * (measured in game, December 2026). The server's own flag comes from its game cache ({@code
 * .data/cache/game}), where opcode 206 marks an item untradeable, and is then cleared for every
 * item in {@code data/items/untradeables.json} whose name still matches, and for every pet item in
 * {@code data/pets/pets.json}. A custom item's own "tradeable" wins over all of it ({@code
 * CustomItems.serverTradeable}).
 */
final class ServerTradeable {
    private final Map<Integer, byte[]> game;
    private final Map<Integer, String> listed;
    private final Set<Integer> pets;

    private ServerTradeable(
            Map<Integer, byte[]> game, Map<Integer, String> listed, Set<Integer> pets) {
        this.game = game;
        this.listed = listed;
        this.pets = pets;
    }

    /** The server laid out as [layout]; null when it has no game cache. */
    static ServerTradeable read(com.ucm.packed.ServerLayout layout) throws IOException {
        Path gameCache = layout.gameCache();
        if (gameCache == null) return null;
        Path symbolsDir = layout.symbols();
        Map<Integer, byte[]> items;
        try (Js5Cache g = Js5Cache.open(gameCache)) {
            items = g.files(CacheIndex.CONFIG, CacheIndex.Config.ITEMS);
        }
        Map<Integer, String> listed = new HashMap<>();
        Path list = layout.untradeables();
        if (list != null && Files.isRegularFile(list)) {
            List<JsonText.Node> entries =
                    JsonText.parse(Files.readString(list, StandardCharsets.UTF_8)).array();
            if (entries != null) {
                for (JsonText.Node n : entries) {
                    if (JsonText.plain(n) instanceof Map<?, ?> m
                            && m.get("id") instanceof Integer id
                            && m.get("name") instanceof String name) {
                        listed.put(id, name);
                    }
                }
            }
        }
        Set<Integer> pets = new HashSet<>();
        Path petsFile = layout.pets();
        if (petsFile != null && Files.isRegularFile(petsFile)) {
            Map<String, Integer> objs =
                    readSym(symbolsDir == null ? null : symbolsDir.resolve("obj.sym"));
            objs.putAll(com.ucm.packed.CustomItems.symbols(layout.customItems()));
            if (JsonText.plain(JsonText.parse(Files.readString(petsFile, StandardCharsets.UTF_8)))
                            instanceof Map<?, ?> root
                    && root.get("pets") instanceof List<?> all) {
                for (Object pet : all) {
                    if (!(pet instanceof Map<?, ?> p) || !(p.get("forms") instanceof List<?> forms))
                        continue;
                    for (Object form : forms) {
                        if (form instanceof Map<?, ?> f
                                && f.get("item") instanceof String sym
                                && objs.get(sym) != null) pets.add(objs.get(sym));
                    }
                }
            }
        }
        return new ServerTradeable(items, listed, pets);
    }

    /**
     * Whether the server lets cache item [id] be traded; null when its game cache has no such item.
     */
    Boolean of(int id) {
        byte[] data = game.get(id);
        if (data == null) return null;
        Decoded d = decode(data);
        if (!d.tradeable) return false;
        String name = listed.get(id);
        if (name != null && nameKey(name).equals(nameKey(d.name))) return false;
        return !pets.contains(id);
    }

    /**
     * Untradeables.kt's comparison: no case, colour tags, spaces or punctuation, so "Bull roarer"
     * is "Bullroarer".
     */
    private static String nameKey(String name) {
        StringBuilder sb = new StringBuilder();
        for (char c : name.replaceAll("<[^>]+>", "").toLowerCase().toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private record Decoded(String name, boolean tradeable) {}

    /**
     * The name and opcode 206 of a game cache item, read as the server's ObjTypes.decodeOne reads
     * it: the same skips, and the same stop at an opcode it does not know, so an item the server
     * reads only partly is read as partly here.
     */
    private static Decoded decode(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data);
        String name = "null";
        boolean tradeable = true;
        try {
            while (b.hasRemaining()) {
                int code = CacheBytes.u8(b);
                if (code == CustomItems.Opcode.END) break;
                if (code == CustomItems.Opcode.NAME) {
                    name = CacheBytes.readString(b);
                    continue;
                }
                if (code == CustomItems.Opcode.SERVER_NOT_TRADEABLE) tradeable = false;
                if (!CustomItems.skipKnown(b, code)) break;
            }
        } catch (BufferUnderflowException | IllegalArgumentException cut) {
            // A definition cut short: what was read before the end stands.
        }
        return new Decoded(name, tradeable);
    }

    private static Map<String, Integer> readSym(Path file) throws IOException {
        Map<String, Integer> out = new HashMap<>();
        if (file == null || !Files.isRegularFile(file)) return out;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                out.put(
                        line.substring(tab + 1).trim(),
                        Integer.parseInt(line.substring(0, tab).trim()));
            } catch (NumberFormatException notASymbol) {
                // A header or a blank line.
            }
        }
        return out;
    }
}
