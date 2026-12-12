package com.ucm.engine;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Just enough JSON for the engine's messages, and no more.
 *
 * <p>Objects read as {@code LinkedHashMap}, arrays as {@code ArrayList}, numbers as {@code Long}
 * when they have no fraction or exponent and as {@code Double} otherwise. Written the other way
 * round, with a {@code File} or {@code Path} written as its path, so a message can carry folders
 * without every caller converting them.
 *
 * <p>Hand-written because the app has no dependencies and this is small; the rest of UCM reads
 * single fields out of the server's replies by search, which is fine for a known reply and not for
 * a protocol.
 */
public final class Json {

    /** A unicode escape is four hex digits. */
    private static final int UNICODE_DIGITS = 4, HEX = 16;

    private Json() {}

    // --- reading ----------------------------------------------------------------

    /** Parses one JSON value. Throws {@link IllegalArgumentException} on anything malformed. */
    public static Object parse(String text) {
        Reader r = new Reader(text);
        r.space();
        Object value = r.value();
        r.space();
        if (r.at < text.length()) {
            throw r.fail("unexpected text after the value");
        }
        return value;
    }

    private static final class Reader {
        final String s;
        int at;

        Reader(String s) {
            this.s = s;
        }

        IllegalArgumentException fail(String why) {
            return new IllegalArgumentException(why + " at " + at);
        }

        void space() {
            while (at < s.length() && Character.isWhitespace(s.charAt(at))) {
                at++;
            }
        }

        char next() {
            if (at >= s.length()) {
                throw fail("unexpected end");
            }
            return s.charAt(at++);
        }

        void expect(String word) {
            if (!s.startsWith(word, at)) {
                throw fail("expected " + word);
            }
            at += word.length();
        }

        Object value() {
            if (at >= s.length()) {
                throw fail("unexpected end");
            }
            char c = s.charAt(at);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return number();
                    }
                    throw fail("unexpected '" + c + "'");
            }
        }

        Map<String, Object> object() {
            Map<String, Object> out = new LinkedHashMap<>();
            at++;
            space();
            if (at < s.length() && s.charAt(at) == '}') {
                at++;
                return out;
            }
            while (true) {
                space();
                if (at >= s.length() || s.charAt(at) != '"') {
                    throw fail("expected a name");
                }
                String name = string();
                space();
                if (next() != ':') {
                    throw fail("expected ':'");
                }
                space();
                out.put(name, value());
                space();
                char c = next();
                if (c == '}') {
                    return out;
                }
                if (c != ',') {
                    throw fail("expected ',' or '}'");
                }
            }
        }

        List<Object> array() {
            List<Object> out = new ArrayList<>();
            at++;
            space();
            if (at < s.length() && s.charAt(at) == ']') {
                at++;
                return out;
            }
            while (true) {
                space();
                out.add(value());
                space();
                char c = next();
                if (c == ']') {
                    return out;
                }
                if (c != ',') {
                    throw fail("expected ',' or ']'");
                }
            }
        }

        String string() {
            at++;
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    return out.toString();
                }
                if (c != '\\') {
                    if (c < ' ') {
                        throw fail("control character in a string");
                    }
                    out.append(c);
                    continue;
                }
                char e = next();
                switch (e) {
                    case '"':
                        out.append('"');
                        break;
                    case '\\':
                        out.append('\\');
                        break;
                    case '/':
                        out.append('/');
                        break;
                    case 'b':
                        out.append('\b');
                        break;
                    case 'f':
                        out.append('\f');
                        break;
                    case 'n':
                        out.append('\n');
                        break;
                    case 'r':
                        out.append('\r');
                        break;
                    case 't':
                        out.append('\t');
                        break;
                    case 'u':
                        if (at + UNICODE_DIGITS > s.length()) {
                            throw fail("short \\u escape");
                        }
                        try {
                            out.append(
                                    (char)
                                            Integer.parseInt(
                                                    s.substring(at, at + UNICODE_DIGITS), HEX));
                        } catch (NumberFormatException ex) {
                            throw fail("bad \\u escape");
                        }
                        at += UNICODE_DIGITS;
                        break;
                    default:
                        throw fail("bad escape \\" + e);
                }
            }
        }

        Object number() {
            int start = at;
            boolean fraction = false;
            if (s.charAt(at) == '-') {
                at++;
            }
            while (at < s.length()) {
                char c = s.charAt(at);
                if (c >= '0' && c <= '9') {
                    at++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    fraction = true;
                    at++;
                } else {
                    break;
                }
            }
            String text = s.substring(start, at);
            try {
                return fraction ? (Object) Double.parseDouble(text) : (Object) Long.parseLong(text);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(text);
                } catch (NumberFormatException again) {
                    throw fail("bad number " + text);
                }
            }
        }
    }

    // --- writing ----------------------------------------------------------------

    /** Writes a value as compact JSON, on one line - the protocol is one message per line. */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object v) {
        if (v == null) {
            out.append("null");
        } else if (v instanceof String str) {
            string(out, str);
        } else if (v instanceof Boolean
                || v instanceof Integer
                || v instanceof Long
                || v instanceof Short
                || v instanceof Byte) {
            out.append(v);
        } else if (v instanceof Number n) {
            double d = n.doubleValue();
            out.append(Double.isFinite(d) ? String.valueOf(d) : "null");
        } else if (v instanceof File f) {
            string(out, f.getPath());
        } else if (v instanceof Path p) {
            string(out, p.toString());
        } else if (v instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                string(out, String.valueOf(e.getKey()));
                out.append(':');
                write(out, e.getValue());
            }
            out.append('}');
        } else if (v instanceof Collection<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                write(out, item);
            }
            out.append(']');
        } else if (v instanceof Object[] array) {
            write(out, java.util.Arrays.asList(array));
        } else {
            string(out, v.toString());
        }
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    out.append("\\\"");
                    break;
                case '\\':
                    out.append("\\\\");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                case '\t':
                    out.append("\\t");
                    break;
                default:
                    // Control characters, and the two line separators that
                    // JavaScript once treated as line ends inside strings.
                    if (c < ' ' || c == ' ' || c == ' ') {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
    }

    // --- reading fields ----------------------------------------------------------

    /** A string field, or null when missing or not a string. */
    public static String str(Map<String, Object> m, String name) {
        Object v = m == null ? null : m.get(name);
        return v instanceof String s ? s : null;
    }

    /** A boolean field, or {@code fallback} when missing. */
    public static boolean bool(Map<String, Object> m, String name, boolean fallback) {
        Object v = m == null ? null : m.get(name);
        return v instanceof Boolean b ? b : fallback;
    }

    /** An object field, or null. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> obj(Map<String, Object> m, String name) {
        Object v = m == null ? null : m.get(name);
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }

    /** An array field, or an empty list. */
    @SuppressWarnings("unchecked")
    public static List<Object> list(Map<String, Object> m, String name) {
        Object v = m == null ? null : m.get(name);
        return v instanceof List<?> ? (List<Object>) v : new ArrayList<>();
    }
}
