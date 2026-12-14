package com.ucm.toml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A component's script hooks: the {@code on_load = "93(id)"} lines of its {@code [N.cs2]} table,
 * which name a client script and its arguments for the game to run when something happens.
 *
 * <p>The grammar is the one a server's {@code customs/interfaces} encoder reads ({@code
 * TomlInterfaces.kt}, ported in {@code InterfaceToml}): the script's number, then in brackets its
 * arguments separated by commas, each {@code id} (the component itself), a number, {@code
 * interface:component}, or {@code "text"}. A text argument cannot hold a comma, because the encoder
 * splits on them first; what this reads is what the server packs.
 */
public final class Listeners {

    /** The hooks a cs2 component can carry, in the order the cache format writes them. */
    public static final List<String> NAMES =
            List.of(
                    "on_load",
                    "on_mouse_over",
                    "on_mouse_leave",
                    "on_target_leave",
                    "on_target_enter",
                    "on_var_transmit",
                    "on_inv_transmit",
                    "on_stat_transmit",
                    "on_timer",
                    "on_op",
                    "on_mouse_repeat",
                    "on_click",
                    "on_click_repeat",
                    "on_release",
                    "on_hold",
                    "on_drag",
                    "on_drag_complete",
                    "on_scroll_wheel");

    /** The table a cs2 component keeps its hooks in. */
    public static final String SECTION = ".cs2";

    private static final Pattern HOOK = Pattern.compile("^\\s*(\\d+)\\s*\\((.*)\\)\\s*$");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+");
    private static final Pattern COMPONENT = Pattern.compile("(\\d+):(\\d+)");

    private Listeners() {}

    /** One argument of a hook: {@link Self}, {@link Num}, {@link Comp} or {@link Text}. */
    public interface Arg {}

    /** {@code id}: the component the hook belongs to. */
    public record Self() implements Arg {}

    public record Num(int value) implements Arg {}

    /** {@code 1107:4}: a component, usually of the same interface. */
    public record Comp(int iface, int component) implements Arg {}

    public record Text(String value) implements Arg {}

    /** A hook: the script it runs and what it passes. */
    public record Hook(int script, List<Arg> args) {

        /** The text argument at {@code index}, or null when there is none there. */
        public String text(int index) {
            return index < args.size() && args.get(index) instanceof Text t ? t.value() : null;
        }
    }

    /** Thrown for a hook the server's encoder would refuse, with the reason. */
    public static final class Unreadable extends IllegalArgumentException {
        public Unreadable(String message) {
            super(message);
        }
    }

    /**
     * Reads {@code 93(id)} or {@code 227(id, "Well of Goodwill")}.
     *
     * @throws Unreadable when the server could not read it either
     */
    public static Hook parse(String text) {
        Matcher m = HOOK.matcher(text);
        if (!m.find()) throw new Unreadable("can't read the hook \"" + text + "\"");
        List<Arg> args = new ArrayList<>();
        String inner = m.group(2).trim();
        if (!inner.isEmpty()) {
            for (String raw : inner.split(",")) {
                String arg = raw.trim();
                Matcher comp = COMPONENT.matcher(arg);
                if (arg.equals("id")) args.add(new Self());
                else if (NUMBER.matcher(arg).matches()) args.add(new Num(Integer.parseInt(arg)));
                else if (comp.matches())
                    args.add(
                            new Comp(
                                    Integer.parseInt(comp.group(1)),
                                    Integer.parseInt(comp.group(2))));
                else if (arg.length() >= 2 && arg.startsWith("\"") && arg.endsWith("\""))
                    args.add(new Text(arg.substring(1, arg.length() - 1)));
                else
                    throw new Unreadable(
                            "can't read the argument \"" + arg + "\" of \"" + text + "\"");
            }
        }
        return new Hook(Integer.parseInt(m.group(1)), args);
    }

    /**
     * A component's hooks as written, by name in {@link #NAMES} order: the text inside the quotes,
     * whichever kind of TOML string holds it. A server's files use {@code "227(id, \"Title\")"} and
     * a TOML cache's dump {@code '227(id, "Title")'}.
     */
    public static Map<String, String> of(String blockText, int id) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String name : NAMES) {
            String raw = TomlFile.getRaw(blockText, id, SECTION, name);
            if (raw != null) out.put(name, TomlFile.stringValue(raw));
        }
        return out;
    }
}
