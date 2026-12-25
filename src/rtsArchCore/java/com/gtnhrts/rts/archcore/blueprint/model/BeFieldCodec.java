package com.gtnhrts.rts.archcore.blueprint.model;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Strict, dependency-free typed JSON tag codec for BlueprintCell.beFields strings. */
public final class BeFieldCodec {
    private static final int DEFAULT_DEPTH = 32;
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    /** Typed value. Integer tags store Long, float/double Double, bool Boolean, string String, compound Map, list List. */
    public record Tagged(String type, Object value) {
        public Tagged {
            Objects.requireNonNull(type, "type"); Objects.requireNonNull(value, "value");
            switch (type) {
                case "byte" -> value = integral((Number) value, -128, 127);
                case "short" -> value = integral((Number) value, -32768, 32767);
                case "int" -> value = integral((Number) value, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case "long" -> value = ((Number) value).longValue();
                case "float", "double" -> { double d = ((Number) value).doubleValue(); if (!Double.isFinite(d)) throw new IllegalArgumentException("non-finite " + type); value = d; }
                case "bool" -> { if (!(value instanceof Boolean)) throw new IllegalArgumentException("bool value"); }
                case "string" -> { if (!(value instanceof String)) throw new IllegalArgumentException("string value"); }
                case "compound" -> {
                    if (!(value instanceof Map<?, ?> raw)) throw new IllegalArgumentException("compound value");
                    TreeMap<String, Tagged> sorted = new TreeMap<>();
                    for (Map.Entry<?, ?> e : raw.entrySet()) { if (!(e.getKey() instanceof String) || !(e.getValue() instanceof Tagged)) throw new IllegalArgumentException("compound entry"); sorted.put((String) e.getKey(), (Tagged) e.getValue()); }
                    value = Collections.unmodifiableMap(sorted);
                }
                case "list" -> {
                    if (!(value instanceof List<?> raw)) throw new IllegalArgumentException("list value");
                    List<Tagged> list = new ArrayList<>(); for (Object o : raw) { if (!(o instanceof Tagged t)) throw new IllegalArgumentException("list entry"); list.add(t); }
                    value = List.copyOf(list);
                }
                default -> throw new IllegalArgumentException("unknown tag " + type);
            }
        }
        private static long integral(Number n, long min, long max) {
            if (!(n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long)) throw new IllegalArgumentException("integer tag value");
            long v = n.longValue(); if (v < min || v > max) throw new IllegalArgumentException("integer tag range"); return v;
        }
    }
    private static final class TooDeepException extends IllegalArgumentException { private static final long serialVersionUID = 1L; TooDeepException() { super("NBT depth exceeded"); } }
    private BeFieldCodec() { }
    public static Tagged byteValue(int v) { return new Tagged("byte", (long) v); }
    public static Tagged shortValue(int v) { return new Tagged("short", (long) v); }
    public static Tagged intValue(int v) { return new Tagged("int", (long) v); }
    public static Tagged longValue(long v) { return new Tagged("long", v); }
    public static Tagged floatValue(float v) { return new Tagged("float", (double) v); }
    public static Tagged doubleValue(double v) { return new Tagged("double", v); }
    public static Tagged boolValue(boolean v) { return new Tagged("bool", v); }
    public static Tagged stringValue(String v) { return new Tagged("string", Objects.requireNonNull(v)); }
    public static Tagged compoundValue(Map<String, Tagged> v) { return new Tagged("compound", Objects.requireNonNull(v)); }
    public static Tagged listValue(List<Tagged> v) { return new Tagged("list", Objects.requireNonNull(v)); }
    public static int depth(Tagged value) { return depth(value, 1); }
    private static int depth(Tagged v, int d) {
        if (v == null) return d;
        if (v.type().equals("compound")) { int m = d; for (Tagged c : ((Map<String, Tagged>) v.value()).values()) m = Math.max(m, depth(c, d + 1)); return m; }
        if (v.type().equals("list")) { int m = d; for (Tagged c : (List<Tagged>) v.value()) m = Math.max(m, depth(c, d + 1)); return m; }
        return d;
    }
    public static String encode(Tagged value) { return encode(value, 1, DEFAULT_DEPTH); }
    private static String encode(Tagged v, int d, int max) {
        if (d > max) throw new TooDeepException();
        switch (v.type()) {
            case "byte", "short", "int", "long" -> { return "{\"" + v.type() + "\":" + ((Long) v.value()) + "}"; }
            case "float", "double" -> { double x = (Double) v.value(); return "{\"" + v.type() + "\":" + Double.toString(x) + "}"; }
            case "bool" -> { return "{\"bool\":" + (((Boolean) v.value()) ? "true" : "false") + "}"; }
            case "string" -> { return "{\"string\":" + quote((String) v.value()) + "}"; }
            case "compound" -> {
                StringBuilder b = new StringBuilder("{\"compound\":{"); boolean first = true;
                for (Map.Entry<String, Tagged> e : ((Map<String, Tagged>) v.value()).entrySet()) { if (!first) b.append(','); first = false; b.append(quote(e.getKey())).append(':').append(encode(e.getValue(), d + 1, max)); }
                return b.append("}}").toString();
            }
            case "list" -> {
                StringBuilder b = new StringBuilder("{\"list\":["); boolean first = true;
                for (Tagged c : (List<Tagged>) v.value()) { if (!first) b.append(','); first = false; b.append(encode(c, d + 1, max)); }
                return b.append("]}").toString();
            }
            default -> throw new IllegalArgumentException("unknown tag");
        }
    }
    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) { case '"' -> b.append("\\\""); case '\\' -> b.append("\\\\"); case '\n' -> b.append("\\n"); case '\r' -> b.append("\\r"); case '\t' -> b.append("\\t"); case '\b' -> b.append("\\b"); case '\f' -> b.append("\\f"); default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); } }
        }
        return b.append('"').toString();
    }
    private record NumToken(String text) { }
    private static final class Parser {
        final String s; final int max; int p;
        Parser(String s, int max) { this.s = s; this.max = max; }
        void ws() { while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++; }
        Object value(int d) {
            if (d > max) throw new TooDeepException(); ws(); if (p >= s.length()) throw new IllegalArgumentException("unexpected end");
            char c = s.charAt(p);
            if (c == '{') {
                p++; ws(); TreeMap<String, Object> m = new TreeMap<>(); if (p < s.length() && s.charAt(p) == '}') { p++; return m; }
                while (true) { ws(); String k = string(); ws(); expect(':'); Object v = value(d + 1); if (m.put(k, v) != null) throw new IllegalArgumentException("duplicate key"); ws(); if (p >= s.length()) throw new IllegalArgumentException("unterminated object"); char n = s.charAt(p++); if (n == '}') break; if (n != ',') throw new IllegalArgumentException("object delimiter"); }
                return m;
            }
            if (c == '[') {
                p++; ws(); List<Object> l = new ArrayList<>(); if (p < s.length() && s.charAt(p) == ']') { p++; return l; }
                while (true) { l.add(value(d + 1)); ws(); if (p >= s.length()) throw new IllegalArgumentException("unterminated list"); char n = s.charAt(p++); if (n == ']') break; if (n != ',') throw new IllegalArgumentException("list delimiter"); }
                return l;
            }
            if (c == '"') return string();
            if (s.startsWith("true", p)) { p += 4; return Boolean.TRUE; }
            if (s.startsWith("false", p)) { p += 5; return Boolean.FALSE; }
            if (c == '-' || (c >= '0' && c <= '9')) {
                int st = p++; while (p < s.length() && "0123456789+-.eE".indexOf(s.charAt(p)) >= 0) p++;
                String t = s.substring(st, p); if (!NUMBER.matcher(t).matches()) throw new IllegalArgumentException("bad number"); return new NumToken(t);
            }
            throw new IllegalArgumentException("unexpected JSON token");
        }
        void expect(char c) { if (p >= s.length() || s.charAt(p) != c) throw new IllegalArgumentException("expected " + c); p++; }
        String string() {
            expect('"'); StringBuilder b = new StringBuilder();
            while (p < s.length()) {
                char c = s.charAt(p++); if (c == '"') return b.toString(); if (c < 0x20) throw new IllegalArgumentException("control in string");
                if (c != '\\') { b.append(c); continue; }
                if (p >= s.length()) throw new IllegalArgumentException("escape");
                char e = s.charAt(p++);
                switch (e) { case '"' -> b.append('"'); case '\\' -> b.append('\\'); case '/' -> b.append('/'); case 'n' -> b.append('\n'); case 'r' -> b.append('\r'); case 't' -> b.append('\t'); case 'b' -> b.append('\b'); case 'f' -> b.append('\f'); case 'u' -> { if (p + 4 > s.length()) throw new IllegalArgumentException("unicode escape"); try { b.append((char) Integer.parseInt(s.substring(p, p + 4), 16)); } catch (NumberFormatException ex) { throw new IllegalArgumentException("unicode escape"); } p += 4; } default -> throw new IllegalArgumentException("bad escape"); }
            }
            throw new IllegalArgumentException("unterminated string");
        }
    }
    @SuppressWarnings("unchecked")
    private static Tagged tag(Object o) {
        if (!(o instanceof Map<?, ?> m) || m.size() != 1) throw new IllegalArgumentException("tag object must have exactly one key");
        Map.Entry<?, ?> e = m.entrySet().iterator().next(); String tag = (String) e.getKey(); Object v = e.getValue();
        switch (tag) {
            case "byte": return byteValue(integer(v, -128, 127));
            case "short": return shortValue(integer(v, -32768, 32767));
            case "int": return intValue(integer(v, Integer.MIN_VALUE, Integer.MAX_VALUE));
            case "long": { NumToken n = number(v); if (n.text().contains(".") || n.text().contains("e") || n.text().contains("E")) throw new IllegalArgumentException("long integer"); try { return longValue(Long.parseLong(n.text())); } catch (NumberFormatException ex) { throw new IllegalArgumentException("long overflow"); } }
            case "float", "double": { double d = floating(number(v)); if (!Double.isFinite(d)) throw new IllegalArgumentException("non-finite"); return tag.equals("float") ? floatValue((float) d) : doubleValue(d); }
            case "bool": if (!(v instanceof Boolean)) throw new IllegalArgumentException("bool"); return boolValue((Boolean) v);
            case "string": if (!(v instanceof String str)) throw new IllegalArgumentException("string"); return stringValue(str);
            case "compound": { if (!(v instanceof Map<?, ?> mm)) throw new IllegalArgumentException("compound"); TreeMap<String, Tagged> out = new TreeMap<>(); for (Map.Entry<?, ?> ce : mm.entrySet()) out.put((String) ce.getKey(), tag(ce.getValue())); return compoundValue(out); }
            case "list": { if (!(v instanceof List<?> ll)) throw new IllegalArgumentException("list"); List<Tagged> out = new ArrayList<>(); for (Object x : ll) out.add(tag(x)); return listValue(out); }
            default: throw new IllegalArgumentException("unknown tag " + tag);
        }
    }
    private static NumToken number(Object v) { if (!(v instanceof NumToken n)) throw new IllegalArgumentException("number expected"); return n; }
    private static int integer(Object v, int min, int max) { NumToken n = number(v); if (n.text().contains(".") || n.text().contains("e") || n.text().contains("E")) throw new IllegalArgumentException("integer expected"); try { long x = Long.parseLong(n.text()); if (x < min || x > max) throw new IllegalArgumentException("range"); return (int) x; } catch (NumberFormatException ex) { throw new IllegalArgumentException("integer overflow"); } }
    private static double floating(NumToken n) { try { return new BigDecimal(n.text()).doubleValue(); } catch (NumberFormatException ex) { throw new IllegalArgumentException("number"); } }
    public static Tagged decode(String json) { return decode(json, DEFAULT_DEPTH); }
    public static Tagged decode(String json, int maxDepth) {
        if (json == null) throw new IllegalArgumentException("json"); if (maxDepth < 1) throw new IllegalArgumentException("maxDepth");
        Parser parser = new Parser(json, Integer.MAX_VALUE); Object raw = parser.value(1); parser.ws(); if (parser.p != json.length()) throw new IllegalArgumentException("trailing input");
        Tagged decoded = tag(raw); if (depth(decoded) > maxDepth) throw new TooDeepException(); return decoded;
    }
    public static String normalize(String raw, int maxDepth) { return encodeWithDepth(decode(raw, maxDepth), maxDepth); }
    private static String encodeWithDepth(Tagged v, int maxDepth) { return encode(v, 1, maxDepth); }
    public static Optional<String> sanitize(String raw, int maxDepth) { try { return Optional.of(normalize(raw, maxDepth)); } catch (RuntimeException invalid) { return Optional.empty(); } }
    /** null=valid, RTS-BLD-007=too deep, RTS-BLD-009=invalid tag/type/value. */
    public static String validationCode(String raw, int maxDepth) {
        try { normalize(raw, maxDepth); return null; } catch (TooDeepException deep) { return BlueprintIssues.LIMIT_EXCEEDED; } catch (RuntimeException invalid) { return BlueprintIssues.MODEL_CORRUPT; }
    }
}
