package com.ucm.toml;

import com.ucm.render.Rgb;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Format-preserving TOML widget model - a direct port of the browser editor's {@code js/toml.js},
 * keeping the same contract:
 *
 * <p>Blocks are kept as raw text and edits are surgical line replacements, so untouched content
 * round-trips byte-identically. Never re-serialize a whole widget; change only the lines you mean
 * to change.
 */
public final class TomlFile {

    /** The largest number 32 bits hold unsigned. */
    private static final long UNSIGNED_MAX = (1L << Integer.SIZE) - 1;

    private static final int HEX = 16;

    private static final Pattern HEADER = Pattern.compile("^\\[(\\d+)\\]\\s*$");

    /** One component block: its id and the raw text from its header to the next. */
    public static final class Block {
        public int id;
        public String text;

        public Block(int id, String text) {
            this.id = id;
            this.text = text;
        }
    }

    /** Everything before the first [n] header - comments, file-level keys. */
    public String pre = "";

    public final List<Block> blocks = new ArrayList<>();

    /**
     * The file's lines end in CRLF, every one of them. They are read as LF and written back as
     * CRLF. A file checked out by git on Windows has CRLF (a server's customs/interfaces does);
     * read as it was, every line kept a trailing \r, no {@code key = value} matched, and every
     * component of the drop viewer came out 0 x 0 with no sprite (2026-11-28).
     */
    private boolean crlf;

    // --- parse / serialize -------------------------------------------------

    public static TomlFile parse(String text) {
        TomlFile file = new TomlFile();
        // Only a file that is CRLF throughout: one with mixed endings is kept as it is, byte for
        // byte.
        if (text.contains("\r\n") && text.replace("\r\n", "").indexOf('\n') < 0) {
            file.crlf = true;
            text = text.replace("\r\n", "\n");
        }
        String[] lines = text.split("\n", -1);

        List<Integer> starts = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (HEADER.matcher(lines[i]).matches()) starts.add(i);
        }
        if (starts.isEmpty()) {
            file.pre = text;
            return file;
        }

        // Only synthesise the trailing newline when there actually is a
        // preamble. js/toml.js appends it unconditionally, so a file starting
        // straight at [0] gains a stray blank line on every first save - see
        // the preambleless fixture in TomlTests.
        file.pre = starts.get(0) == 0 ? "" : join(lines, 0, starts.get(0)) + "\n";

        for (int s = 0; s < starts.size(); s++) {
            int from = starts.get(s);
            int to = (s + 1 < starts.size()) ? starts.get(s + 1) : lines.length;
            String block = join(lines, from, to);
            if (to != lines.length) block += "\n";
            Matcher m = HEADER.matcher(lines[from]);
            m.matches();
            file.blocks.add(new Block(Integer.parseInt(m.group(1)), block));
        }
        return file;
    }

    public String serialize() {
        StringBuilder sb = new StringBuilder(pre);
        for (Block b : blocks) sb.append(b.text);
        return crlf ? sb.toString().replace("\n", "\r\n") : sb.toString();
    }

    public Block block(int id) {
        for (Block b : blocks) if (b.id == id) return b;
        return null;
    }

    private static String join(String[] a, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append('\n');
            sb.append(a[i]);
        }
        return sb.toString();
    }

    // --- section helpers (within one block) --------------------------------

    /** Line range of [id suffix] within a block, or null if absent. */
    static Range sectionRange(String block, int id, String suffix) {
        String header = "[" + id + suffix + "]";
        String[] lines = block.split("\n", -1);
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().equals(header)) {
                start = i;
                break;
            }
        }
        if (start == -1) return null;
        int end = lines.length;
        for (int i = start + 1; i < lines.length; i++) {
            if (lines[i].startsWith("[")) {
                end = i;
                break;
            }
        }
        return new Range(lines, start, end);
    }

    static final class Range {
        final String[] lines;
        final int start, end;

        Range(String[] lines, int start, int end) {
            this.lines = lines;
            this.start = start;
            this.end = end;
        }
    }

    public static boolean hasSection(String block, int id, String suffix) {
        return sectionRange(block, id, suffix) != null;
    }

    /** Raw right-hand side of {@code key = ...}, or null. */
    public static String getRaw(String block, int id, String suffix, String key) {
        Range r = sectionRange(block, id, suffix);
        if (r == null) return null;
        Pattern re = Pattern.compile("^" + Pattern.quote(key) + " = (.*)$");
        for (int i = r.start + 1; i < r.end; i++) {
            Matcher m = re.matcher(r.lines[i]);
            if (m.matches()) return m.group(1);
        }
        return null;
    }

    /**
     * Replaces {@code key}'s value in the given section, inserting the key directly after the
     * header if it is not present. Returns the new block text; if the section is missing the block
     * is returned unchanged, which the caller is expected to handle.
     */
    public static String setRaw(
            String blockText, int id, String suffix, String key, String rawValue) {
        Range r = sectionRange(blockText, id, suffix);
        if (r == null) return blockText;
        Pattern re = Pattern.compile("^" + Pattern.quote(key) + " = .*$");
        for (int i = r.start + 1; i < r.end; i++) {
            if (re.matcher(r.lines[i]).matches()) {
                r.lines[i] = key + " = " + rawValue;
                return String.join("\n", r.lines);
            }
        }
        List<String> out = new ArrayList<>(java.util.Arrays.asList(r.lines));
        out.add(r.start + 1, key + " = " + rawValue);
        return String.join("\n", out);
    }

    /**
     * Takes {@code key}'s line out of the given section. Returns the new block text, or the block
     * unchanged when the section or the key is not there.
     */
    public static String removeRaw(String blockText, int id, String suffix, String key) {
        Range r = sectionRange(blockText, id, suffix);
        if (r == null) return blockText;
        Pattern re = Pattern.compile("^" + Pattern.quote(key) + " = .*$");
        for (int i = r.start + 1; i < r.end; i++) {
            if (re.matcher(r.lines[i]).matches()) {
                List<String> out = new ArrayList<>(java.util.Arrays.asList(r.lines));
                out.remove(i);
                return String.join("\n", out);
            }
        }
        return blockText;
    }

    // --- typed helpers -----------------------------------------------------

    public static Integer getInt(String block, int id, String suffix, String key) {
        String v = getRaw(block, id, suffix, key);
        return v == null ? null : toInt(v);
    }

    /**
     * A 32-bit value, parsed the way the browser editor's {@code parseInt} does.
     *
     * <p>Colours are written unsigned in parts of the dump - {@code 4286611584} where Java would
     * write {@code -8355712} - and those do not fit in an int. Narrowing keeps the same 32 bits,
     * which is what every consumer here wants: the renderer masks with {@code & 0xFFFFFF} and the
     * property editor shows the hex. Rejecting the value instead loses the colour without saying
     * so, and parsing one directly with {@link Integer#parseInt} threw outright - which is why
     * widgets 847, 883, 1087 and 1130 could not be opened at all.
     *
     * @return null when the text is not a number, or is outside 32 bits
     */
    public static Integer toInt(String raw) {
        String s = raw.trim();
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException notSigned) {
            try {
                long l = Long.parseLong(s);
                // Written unsigned, as a colour with its alpha often is: kept as the same 32 bits.
                return (l > UNSIGNED_MAX || l < Integer.MIN_VALUE)
                        ? null
                        : Integer.valueOf((int) l);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public static Boolean getBool(String block, int id, String suffix, String key) {
        String v = getRaw(block, id, suffix, key);
        return v == null ? null : v.trim().equals("true");
    }

    public static String getStr(String block, int id, String suffix, String key) {
        String v = getRaw(block, id, suffix, key);
        if (v == null) return null;
        Matcher m = Pattern.compile("^\"(.*)\"$").matcher(v);
        return m.matches() ? m.group(1) : v;
    }

    /**
     * What a TOML string holds: a basic string ({@code "…"}) with its escapes undone, or a literal
     * one ({@code '…'}) as it stands. A value that is neither comes back trimmed, as written.
     */
    public static String stringValue(String raw) {
        String v = raw.trim();
        if (v.length() >= 2 && v.startsWith("'") && v.endsWith("'"))
            return v.substring(1, v.length() - 1);
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\""))
            return unescape(v.substring(1, v.length() - 1));
        return v;
    }

    /** The inside of a TOML basic string, with its escapes undone. */
    public static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) {
                out.append(ch);
                continue;
            }
            char next = s.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case '"', '\\' -> out.append(next);
                default -> out.append('\\').append(next);
            }
        }
        return out.toString();
    }

    // --- colour conversion (signed int32 with alpha byte <-> rgb hex) ------

    public static String signedToHex(int v) {
        return String.format("%06X", v & Rgb.MASK);
    }

    public static String hexToSignedText(String hex) {
        return String.valueOf((int) (Rgb.OPAQUE | Long.parseLong(hex, HEX)));
    }
}
