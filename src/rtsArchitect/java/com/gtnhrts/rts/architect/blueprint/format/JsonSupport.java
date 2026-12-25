package com.gtnhrts.rts.architect.blueprint.format;

import java.util.*;

/** Small strict JSON reader/writer helper for blueprint formats (no Gson dependency). */
public final class JsonSupport {
    private JsonSupport() { }
    public static final class JsonException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final boolean limit;
        JsonException(String message, boolean limit) { super(message); this.limit = limit; }
        public boolean limit() { return limit; }
    }
    public static Object parse(String text, int maxDepth, int maxChars) {
        if (text == null) throw new JsonException("json text required", false);
        if (text.length() > maxChars) throw new JsonException("json text exceeds limit", true);
        return new Parser(text, maxDepth).parseDocument();
    }
    public static String quote(String text) {
        if (text == null) return "null";
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value) { return (Map<String, Object>) value; }
    @SuppressWarnings("unchecked")
    public static List<Object> array(Object value) { return (List<Object>) value; }
    public static String string(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof String s ? s : null;
    }
    public static String requireString(Map<String, Object> object, String key) {
        String value = string(object, key);
        if (value == null) throw new JsonException("missing string field " + key, false);
        return value;
    }
    public static long integer(Map<String, Object> object, String key, long fallback) {
        Object value = object.get(key);
        if (value instanceof Long l) return l;
        if (value instanceof Integer i) return i;
        if (value instanceof Double d && d == Math.rint(d) && Double.isFinite(d)) return d.longValue();
        return fallback;
    }
    public static int integer(Object value, String label) {
        if (value instanceof Long l && l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return l.intValue();
        if (value instanceof Integer i) return i;
        throw new JsonException("expected integer for " + label, false);
    }
    public static int objectInt(Map<String, Object> object, String key) {
        if (!object.containsKey(key)) throw new JsonException("missing integer field " + key, false);
        return integer(object.get(key), key);
    }
    private static final class Parser {
        final String s; final int maxDepth; int pos;
        Parser(String s, int maxDepth) { this.s = s; this.maxDepth = maxDepth; }
        Object parseDocument() {
            ws();
            if (pos >= s.length()) throw new JsonException("empty json", false);
            Object value = value(0);
            ws();
            if (pos != s.length()) throw new JsonException("trailing json content", false);
            return value;
        }
        void ws() { while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++; }
        char peek() { if (pos >= s.length()) throw new JsonException("unexpected end of json", false); return s.charAt(pos); }
        void expect(char c) { if (pos >= s.length() || s.charAt(pos) != c) throw new JsonException("expected '" + c + "'", false); pos++; }
        Object value(int depth) {
            if (depth > maxDepth) throw new JsonException("json depth limit exceeded", true);
            ws();
            char c = peek();
            if (c == '{') return objectValue(depth + 1);
            if (c == '[') return arrayValue(depth + 1);
            if (c == '"') return stringToken();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            if (c == '-' || (c >= '0' && c <= '9')) return numberToken();
            throw new JsonException("invalid json token at " + pos, false);
        }
        Map<String, Object> objectValue(int depth) {
            expect('{'); ws();
            LinkedHashMap<String, Object> out = new LinkedHashMap<>();
            if (peek() == '}') { pos++; return out; }
            while (true) {
                ws();
                String key = stringToken();
                ws(); expect(':'); ws();
                if (out.containsKey(key)) throw new JsonException("duplicate json key: " + key, false);
                Object value = value(depth);
                out.put(key, value);
                ws();
                char c = peek(); pos++;
                if (c == '}') break;
                if (c != ',') throw new JsonException("invalid object delimiter", false);
            }
            return out; // duplicate keys are rejected in a dedicated prepass helper below
        }
        List<Object> arrayValue(int depth) {
            expect('['); ws();
            List<Object> out = new ArrayList<>();
            if (peek() == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth));
                ws();
                char c = peek(); pos++;
                if (c == ']') break;
                if (c != ',') throw new JsonException("invalid array delimiter", false);
            }
            return out;
        }
        String stringToken() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new JsonException("unterminated escape", false);
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case '/' -> out.append('/');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) throw new JsonException("bad unicode escape", false);
                            try {
                                out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            } catch (NumberFormatException bad) {
                                throw new JsonException("bad unicode escape", false);
                            }
                            pos += 4;
                        }
                        default -> throw new JsonException("bad json escape", false);
                    }
                } else if (c < 0x20) {
                    throw new JsonException("control char in json string", false);
                } else out.append(c);
            }
            throw new JsonException("unterminated json string", false);
        }
        Object numberToken() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            if (pos >= s.length()) throw new JsonException("bad number", false);
            if (s.charAt(pos) == '0') pos++;
            else if (s.charAt(pos) >= '1' && s.charAt(pos) <= '9') {
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            } else throw new JsonException("bad number", false);
            boolean floating = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                floating = true; pos++;
                int digits = pos;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                if (pos == digits) throw new JsonException("bad fraction", false);
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                floating = true; pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int digits = pos;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                if (pos == digits) throw new JsonException("bad exponent", false);
            }
            String token = s.substring(start, pos);
            try {
                if (!floating) return Long.parseLong(token);
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) throw new JsonException("non-finite number", false);
                return d;
            } catch (NumberFormatException bad) {
                throw new JsonException("number out of range", false);
            }
        }
    }
}
