package com.ucm.drops;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The drop-table JSON, edited without reformatting it.
 *
 * <p>These files are not strict JSON. Gson reads them leniently, and the server relies on that: 471
 * of the 712 eco tables carry {@code //} comments, and those comments are the only place an item's
 * <em>name</em> appears.
 *
 * <pre>
 *   { "id": 4151, "min": 1, "max": 1, "weight": 50}, //Abyssal whip
 * </pre>
 *
 * <p>An editor that parsed these into objects and re-serialised them would delete every one of
 * those names in a single save, and the diff would be the whole repository. So this does what
 * {@code ItemToml} does for the cache: it keeps the original text and records where each value sits
 * in it. An edit replaces one span. Everything else - comments, spacing, trailing commas, key
 * order, the lot - is copied through untouched because it is never parsed into anything in the
 * first place.
 *
 * <p>The guarantee is checked rather than asserted: {@code DropTests} reads every file in the
 * server's drop folders, rewrites each one through this class with no changes, and requires the
 * result to be byte-identical.
 */
public final class DropJson {

    /** What a value is. Comments and whitespace are not values; they live in the gaps. */
    public enum Kind {
        OBJECT,
        ARRAY,
        STRING,
        NUMBER,
        LITERAL
    }

    /** A value, and the span of source text it occupies. */
    public static final class Node {
        public final Kind kind;
        final int start, end;

        /** Array elements, or object member values in source order. */
        final List<Node> values = new ArrayList<>();

        /** Member names, parallel to {@link #values}; empty for arrays. */
        final List<String> names = new ArrayList<>();

        /** Where each member's key starts, so a whole member can be cut out. */
        final List<Integer> keyStarts = new ArrayList<>();

        Node(Kind kind, int start, int end) {
            this.kind = kind;
            this.start = start;
            this.end = end;
        }

        public List<Node> elements() {
            return values;
        }

        /** The value of an object member, or null. */
        public Node get(String name) {
            for (int i = 0; i < names.size(); i++) {
                if (names.get(i).equals(name)) return values.get(i);
            }
            return null;
        }

        public boolean has(String name) {
            return get(name) != null;
        }
    }

    private final String source;
    private final Node root;

    /** Pending replacements, keyed by span start so they can be applied in order. */
    private final Map<Node, String> edits = new LinkedHashMap<>();

    /**
     * Structural changes, per array: the elements it should contain, in order.
     *
     * <p>Adding, removing and reordering cannot be span replacements - they move the punctuation
     * and the comments between elements, not just the values. So an array with structural changes
     * is rebuilt from element <em>blocks</em> instead (see {@link #blocks}), and one without is
     * left alone entirely, so the byte-identical guarantee still holds for everything untouched.
     */
    private final Map<Node, List<Object>> reordered = new LinkedHashMap<>();

    private DropJson(String source, Node root) {
        this.source = source;
        this.root = root;
    }

    public static DropJson parse(String text) {
        Parser p = new Parser(text);
        Node root = p.parseValue();
        p.skipGaps();
        if (!p.atEnd()) throw new IllegalArgumentException("trailing content at offset " + p.pos());
        return new DropJson(text, root);
    }

    public Node root() {
        return root;
    }

    /**
     * A value as it currently stands - the queued edit if there is one, the original text
     * otherwise.
     *
     * <p>Reading through the edits rather than around them is what keeps a derived view honest.
     * Reading the source directly would leave a drop percentage showing the old weight until the
     * file was saved and reloaded, which is a worse failure than not showing it at all.
     */
    public String textOf(Node n) {
        String pending = edits.get(n);
        return pending != null ? pending : source.substring(n.start, n.end);
    }

    public Integer intOf(Node n) {
        if (n == null || n.kind != Kind.NUMBER) return null;
        try {
            return (int) Double.parseDouble(textOf(n).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The contents of a string value, without its quotes. */
    public String stringOf(Node n) {
        if (n == null || n.kind != Kind.STRING) return null;
        String raw = textOf(n);
        return raw.length() >= 2 ? raw.substring(1, raw.length() - 1) : raw;
    }

    /**
     * The comment trailing a value on its own line, without the marker.
     *
     * <p>This is where an item's name is. Nothing else in the file records it, so for two thirds of
     * the tables it is the only human-readable label available without a cache to look ids up in.
     *
     * @return the comment text, or null if the value has none
     */
    public String trailingComment(Node n) {
        int i = n.end;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == ',' || c == ' ' || c == '\t') {
                i++;
                continue;
            }
            if (c == '#') return source.substring(i + 1, endOfLine(i)).trim();
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                return source.substring(i + 2, endOfLine(i)).trim();
            }
            return null; // anything else on the line means there is no comment
        }
        return null;
    }

    private int endOfLine(int from) {
        int nl = source.indexOf('\n', from);
        return nl < 0 ? source.length() : nl;
    }

    /**
     * Queues a replacement for one value. Nothing is written until {@link #serialize()}, and only
     * this span changes.
     */
    public void setNumber(Node n, int value) {
        if (n == null) throw new IllegalArgumentException("no such value");
        edits.put(n, Integer.toString(value));
    }

    public void setString(Node n, String value) {
        if (n == null) throw new IllegalArgumentException("no such value");
        edits.put(n, '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"');
    }

    public boolean isDirty() {
        return !edits.isEmpty()
                || !reordered.isEmpty()
                || !addedMembers.isEmpty()
                || !removedMembers.isEmpty();
    }

    // --- structural edits ---------------------------------------------------

    /**
     * One element's text, from just after the previous element to just after its own trailing comma
     * and same-line comment.
     *
     * <p>Blocks tile the inside of the array exactly, so concatenating them in source order
     * reproduces it character for character. That is what makes reordering safe: the comment naming
     * an item travels with the item, because it is part of the same block.
     */
    private List<String> blocks(Node array) {
        List<String> out = new ArrayList<>();
        int cursor = array.start + 1;
        for (int i = 0; i < array.values.size(); i++) {
            int end = blockEnd(array, i);
            out.add(source.substring(cursor, end));
            cursor = end;
        }
        return out;
    }

    /** Where an element's block ends: past its comma, and past a trailing comment. */
    private int blockEnd(Node array, int index) {
        Node child = array.values.get(index);
        int i = child.end;
        boolean sawComma = false;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (!sawComma && c == ',') {
                sawComma = true;
                i++;
                continue;
            }
            if (c == ' ' || c == '\t') {
                i++;
                continue;
            }
            if (c == '#') {
                i = lineEnd(i);
                continue;
            }
            if (c == '/' && i + 1 < source.length() && (source.charAt(i + 1) == '/')) {
                i = lineEnd(i);
                continue;
            }
            if (c == '\n' || c == '\r') {
                i++;
                if (c == '\r' && i < source.length() && source.charAt(i) == '\n') i++;
                break;
            }
            break;
        }
        return i;
    }

    private int lineEnd(int from) {
        int nl = source.indexOf('\n', from);
        return nl < 0 ? source.length() : nl;
    }

    /**
     * Sets an object member, adding it if it is not there.
     *
     * <p>Optional keys are normal here - {@code broadcast} is on 275 items out of 9,838 - so
     * setting one has to be able to create it, and clearing one has to remove it rather than write
     * an empty string the server would then read.
     *
     * @param rawValue the value exactly as it should appear, quotes included
     */
    public void putMember(Node object, String name, String rawValue) {
        Node existing = object.get(name);
        if (existing != null) {
            edits.put(existing, rawValue);
            return;
        }
        addedMembers
                .computeIfAbsent(object, o -> new ArrayList<>())
                .add("\"" + name + "\": " + rawValue);
    }

    /** Removes a member entirely, key and all. Silent if it was not there. */
    public void removeMember(Node object, String name) {
        Node value = object.get(name);
        if (value == null) {
            List<String> added = addedMembers.get(object);
            if (added != null) added.removeIf(m -> m.startsWith("\"" + name + "\":"));
            return;
        }
        edits.remove(value);
        removedMembers.add(value);
    }

    /** Members appended to an object, as raw {@code "key": value} text. */
    private final Map<Node, List<String>> addedMembers = new LinkedHashMap<>();

    /** Value nodes whose whole member should be cut out. */
    private final java.util.Set<Node> removedMembers = new java.util.LinkedHashSet<>();

    private boolean objectChanged(Node object) {
        if (addedMembers.containsKey(object) && !addedMembers.get(object).isEmpty()) return true;
        for (Node v : object.values) if (removedMembers.contains(v)) return true;
        return false;
    }

    /**
     * Rebuilds an object that gained or lost a member.
     *
     * <p>Same shape as the array rebuild, and same reason: a member is a key, a value and a comma,
     * and removing one moves punctuation that a span replacement cannot reach.
     */
    private void emitObjectRebuilt(Node object, StringBuilder sb) {
        List<String> pieces = new ArrayList<>();
        List<String> leads = new ArrayList<>();

        for (int i = 0; i < object.values.size(); i++) {
            Node value = object.values.get(i);
            if (removedMembers.contains(value)) continue;
            int keyStart = object.keyStarts.get(i);
            int from = i == 0 ? object.start + 1 : memberEnd(object, i - 1);
            StringBuilder piece = new StringBuilder();
            piece.append(source, keyStart, value.start);
            emit(value, piece);
            leads.add(source.substring(from, keyStart));
            pieces.add(piece.toString());
        }
        for (String added : addedMembers.getOrDefault(object, List.of())) {
            // The last member's own lead, not a bare space. A lead is whatever
            // sat between the previous member and this one, so on a file that
            // puts one key per line it is a newline and the file's indent, and
            // on a drop table written as { "id": 4151, "min": 1 } it is the
            // single space it always was. The added key ends up formatted like
            // the ones around it either way, without this having to know which
            // shape it is looking at - and item_info.json is 240,000 lines of
            // the first kind, where a key appended to the previous line stands
            // out in every diff from then on.
            leads.add(leads.isEmpty() ? "" : leads.get(leads.size() - 1));
            pieces.add(added);
        }

        sb.append('{');
        for (int i = 0; i < pieces.size(); i++) {
            sb.append(leads.get(i)).append(pieces.get(i));
            if (i < pieces.size() - 1) sb.append(',');
        }
        // Whatever sat before the closing brace on the original last member.
        int tailFrom =
                object.values.isEmpty()
                        ? object.start + 1
                        : memberEnd(object, object.values.size() - 1);
        sb.append(source, tailFrom, object.end);
    }

    /** Past a member's value, its comma and any spaces - but not its comment. */
    private int memberEnd(Node object, int index) {
        int i = object.values.get(index).end;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == ',') return i + 1;
            if (c == ' ' || c == '\t') {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    /** The current element list for an array: nodes, or inserted text. */
    private List<Object> current(Node array) {
        return reordered.computeIfAbsent(array, a -> new ArrayList<>(a.values));
    }

    public int indexOf(Node array, Node child) {
        return current(array).indexOf(child);
    }

    /** Removes an element, taking its trailing comment with it. */
    public void removeElement(Node array, Node child) {
        current(array).remove(child);
    }

    /** Moves an element by {@code delta} places, clamped. Returns true if it moved. */
    public boolean moveElement(Node array, Node child, int delta) {
        List<Object> list = current(array);
        int from = list.indexOf(child);
        if (from < 0) return false;
        int to = Math.max(0, Math.min(list.size() - 1, from + delta));
        if (to == from) {
            if (reordered.get(array).equals(array.values)) reordered.remove(array);
            return false;
        }
        list.remove(from);
        list.add(to, child);
        return true;
    }

    /**
     * One element's own text, with edits applied, without its separator or trailing comment.
     *
     * <p>Enough to move an element into a <em>different</em> array: paired with {@link
     * #insertElement} it is a cut and paste. The comment is left behind on purpose - it belongs to
     * the line, and the caller knows what the line should say where it is going.
     */
    public String elementText(Node child) {
        StringBuilder sb = new StringBuilder();
        emit(child, sb);
        return sb.toString();
    }

    /** Inserts element text at a position, clamped into range. */
    public void insertElement(Node array, int index, String elementText) {
        List<Object> list = current(array);
        list.add(Math.max(0, Math.min(list.size(), index)), elementText);
    }

    /** Moves an element to an absolute position. Returns false if it did not move. */
    public boolean moveElementTo(Node array, Node child, int index) {
        List<Object> list = current(array);
        int from = list.indexOf(child);
        if (from < 0) return false;
        int to = Math.max(0, Math.min(list.size() - 1, index));
        if (to == from) return false;
        list.remove(from);
        list.add(to, child);
        return true;
    }

    /** Element count once pending changes are applied. */
    public int sizeOf(Node array) {
        List<Object> pending = reordered.get(array);
        return pending == null ? array.values.size() : pending.size();
    }

    /**
     * Appends a new element, written as source text.
     *
     * <p>The caller supplies the text because only it knows what shape an element of this array
     * should be - an item, a table, a bare id.
     */
    public void addElement(Node array, String elementText) {
        current(array).add(elementText);
    }

    /** The indentation the existing elements of an array sit at, for new ones. */
    public String indentOf(Node array) {
        if (array.values.isEmpty()) return "  ";
        int start = array.values.get(0).start;
        int lineStart = source.lastIndexOf('\n', start - 1) + 1;
        StringBuilder sb = new StringBuilder();
        for (int i = lineStart; i < start; i++) {
            char c = source.charAt(i);
            if (c == ' ' || c == '\t') sb.append(c);
            else return sb.length() == 0 ? "  " : sb.toString();
        }
        return sb.length() == 0 ? "  " : sb.toString();
    }

    /**
     * The document with any edits applied.
     *
     * <p>Rebuilt from the node spans rather than returned as-is, so an error in the span
     * bookkeeping shows up as a changed file rather than hiding until something is edited. With no
     * edits queued this must equal the input.
     */
    public String serialize() {
        StringBuilder sb = new StringBuilder(source.length() + 32);
        sb.append(source, 0, root.start);
        emit(root, sb);
        sb.append(source, root.end, source.length());
        return sb.toString();
    }

    private void emit(Node n, StringBuilder sb) {
        String replacement = edits.get(n);
        if (replacement != null) {
            sb.append(replacement);
            return;
        }

        if (n.kind != Kind.OBJECT && n.kind != Kind.ARRAY) {
            sb.append(source, n.start, n.end);
            return;
        }
        if (n.kind == Kind.ARRAY && reordered.containsKey(n)) {
            emitRebuilt(n, sb);
            return;
        }
        if (n.kind == Kind.OBJECT && objectChanged(n)) {
            emitObjectRebuilt(n, sb);
            return;
        }
        // Copy every gap verbatim - punctuation, whitespace, keys and comments
        // are all in there - and recurse only into the values themselves.
        int cursor = n.start;
        for (Node child : n.values) {
            sb.append(source, cursor, child.start);
            emit(child, sb);
            cursor = child.end;
        }
        sb.append(source, cursor, n.end);
    }

    /**
     * Rebuilds an array whose elements were added to, removed or reordered.
     *
     * <p>Each surviving element keeps its own block - its indentation, its trailing comment, its
     * spacing - so moving an item moves its {@code //name} with it. Only the separating commas are
     * recomputed, because those belong to a position rather than to an element: the element that
     * ends up last must not have one, and the one that used to be last now must.
     */
    private void emitRebuilt(Node array, StringBuilder sb) {
        List<Object> items = reordered.get(array);
        sb.append('[');

        for (int i = 0; i < items.size(); i++) {
            boolean last = i == items.size() - 1;
            Object item = items.get(i);
            if (item instanceof Node child) {
                int orig = array.values.indexOf(child);
                int from = orig == 0 ? array.start + 1 : blockEnd(array, orig - 1);
                int to = blockEnd(array, orig);

                // Indentation and any lead - less the newline that opens it when
                // an inserted line before it has already ended one.
                sb.append(dropLeadingNewline(source.substring(from, child.start), endsLine(sb)));
                emit(child, sb); // nested edits still apply
                String tail = source.substring(child.end, to);
                if (!last) sb.append(',');
                sb.append(stripLeadingComma(tail));
            } else {
                // A new line of our own. The element before it ended its line
                // already (see blockEnd), so it only needs one when it did not.
                String text = (String) item;
                if (!endsLine(sb)) sb.append('\n');
                sb.append(indentOf(array)).append(last ? text : withComma(text)).append('\n');
            }
        }
        // Whatever sat between the last element and the bracket - usually the
        // newline and the closing indentation.
        int tailFrom =
                array.values.isEmpty() ? array.start + 1 : blockEnd(array, array.values.size() - 1);
        sb.append(source, tailFrom, array.end);
    }

    /**
     * An element's text with its separating comma where JSON needs it: after the value, before any
     * trailing comment.
     *
     * <p>New and moved drops carry their name as a comment - {@code { ... } //Abyssal whip} - and
     * the comma used to be added after the whole text, which put it inside the comment. The file
     * then had no comma between two elements. This editor's own parser shrugged that off, so it
     * round-tripped and every test passed; Gson does not, and the server would have refused the
     * table.
     */
    static String withComma(String text) {
        int comment = commentStart(text);
        if (comment < 0) return text + ",";
        int end = comment;
        while (end > 0 && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\t')) end--;
        return text.substring(0, end) + "," + text.substring(end);
    }

    /**
     * Where a line comment starts in element text, ignoring anything inside a string; -1 if none.
     */
    private static int commentStart(String text) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') quote = c;
            else if (c == '#') return i;
            else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') return i;
        }
        return -1;
    }

    private static boolean endsLine(StringBuilder sb) {
        return sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n';
    }

    private static String dropLeadingNewline(String lead, boolean alreadyEnded) {
        if (!alreadyEnded) return lead;
        if (lead.startsWith("\r\n")) return lead.substring(2);
        if (lead.startsWith("\n")) return lead.substring(1);
        return lead;
    }

    /** Removes the separator comma, leaving spacing and any comment untouched. */
    private static String stripLeadingComma(String tail) {
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (c == ',') return tail.substring(0, i) + tail.substring(i + 1);
            if (c == ' ' || c == '\t') continue;
            break; // a comment or newline first means there was no comma
        }
        return tail;
    }

    // --- parsing ------------------------------------------------------------

    /**
     * Tolerant enough for what Gson accepts here: line and block comments, single quotes, and
     * trailing commas. It deliberately does not validate - a file the server loads must round-trip,
     * whether or not it is strict JSON.
     */
    private static final class Parser {
        private final String s;
        private int i;

        Parser(String s) {
            this.s = s;
        }

        int pos() {
            return i;
        }

        boolean atEnd() {
            return i >= s.length();
        }

        void skipGaps() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                    continue;
                }
                // Gson's lenient reader takes '#' as a line comment too, and the
                // real files use it - "#Warning: Quantities are guessed" sits
                // above a lot of scraped entries. Missing it is not a parse
                // error you can shrug at: it would eat the following item.
                if (c == '#') {
                    while (i < s.length() && s.charAt(i) != '\n') i++;
                    continue;
                }
                if (c == '/' && i + 1 < s.length()) {
                    char d = s.charAt(i + 1);
                    if (d == '/') {
                        while (i < s.length() && s.charAt(i) != '\n') i++;
                        continue;
                    }
                    if (d == '*') {
                        i += 2;
                        while (i + 1 < s.length()
                                && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                        i = Math.min(s.length(), i + 2);
                        continue;
                    }
                }
                return;
            }
        }

        Node parseValue() {
            skipGaps();
            if (atEnd()) throw new IllegalArgumentException("unexpected end of file");
            char c = s.charAt(i);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"' || c == '\'') return parseString();
            return parseBare();
        }

        private Node parseObject() {
            int start = i++; // past '{'
            Node n = new Node(Kind.OBJECT, start, -1);
            List<String> names = new ArrayList<>();
            List<Node> values = new ArrayList<>();
            List<Integer> keyStarts = new ArrayList<>();
            while (true) {
                skipGaps();
                if (atEnd()) throw new IllegalArgumentException("unterminated object at " + start);
                char c = s.charAt(i);
                if (c == '}') {
                    i++;
                    break;
                }
                if (c == ',') {
                    i++;
                    continue;
                }

                Node key = (c == '"' || c == '\'') ? parseString() : parseBare();
                keyStarts.add(key.start);
                String name = s.substring(key.start, key.end);
                if (name.length() >= 2 && (name.charAt(0) == '"' || name.charAt(0) == '\'')) {
                    name = name.substring(1, name.length() - 1);
                }
                skipGaps();
                if (!atEnd() && s.charAt(i) == ':') i++;
                Node value = parseValue();
                names.add(name);
                values.add(value);
            }
            Node done = new Node(Kind.OBJECT, start, i);
            done.names.addAll(names);
            done.values.addAll(values);
            done.keyStarts.addAll(keyStarts);
            return done;
        }

        private Node parseArray() {
            int start = i++; // past '['
            List<Node> values = new ArrayList<>();
            while (true) {
                skipGaps();
                if (atEnd()) throw new IllegalArgumentException("unterminated array at " + start);
                char c = s.charAt(i);
                if (c == ']') {
                    i++;
                    break;
                }
                if (c == ',') {
                    i++;
                    continue;
                }
                values.add(parseValue());
            }
            Node done = new Node(Kind.ARRAY, start, i);
            done.values.addAll(values);
            return done;
        }

        private Node parseString() {
            int start = i;
            char quote = s.charAt(i++);
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '\\') {
                    i += 2;
                    continue;
                }
                i++;
                if (c == quote) break;
            }
            return new Node(Kind.STRING, start, Math.min(i, s.length()));
        }

        /** A number, true/false/null, or an unquoted key. */
        private Node parseBare() {
            int start = i;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ','
                        || c == '}'
                        || c == ']'
                        || c == ':'
                        || c == '#'
                        || Character.isWhitespace(c)) break;
                if (c == '/'
                        && i + 1 < s.length()
                        && (s.charAt(i + 1) == '/' || s.charAt(i + 1) == '*')) break;
                i++;
            }
            if (i == start) throw new IllegalArgumentException("empty value at " + start);
            String text = s.substring(start, i);
            boolean numeric = text.matches("[-+]?[0-9.]+([eE][-+]?[0-9]+)?");
            return new Node(numeric ? Kind.NUMBER : Kind.LITERAL, start, i);
        }
    }
}
