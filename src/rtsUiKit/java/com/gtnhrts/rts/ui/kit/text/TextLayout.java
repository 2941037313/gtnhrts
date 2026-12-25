package com.gtnhrts.rts.ui.kit.text;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Deterministic measuring/wrapping utility; never reads files, language bundles or clock. */
public final class TextLayout {
    public static final String ELLIPSIS = "\u2026";
    public record Line(String text, double x, double y, double width) {
        public Line { Objects.requireNonNull(text, "text"); }
    }
    public record Result(List<Line> lines, double width, double height, boolean truncated) {
        public Result {
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (!Double.isFinite(width) || width < 0.0d || !Double.isFinite(height) || height < 0.0d) {
                throw new IllegalArgumentException("invalid text layout dimensions");
            }
        }
        public boolean isEmpty() { return lines.isEmpty(); }
    }
    private TextLayout() { }
    private static final Result EMPTY = new Result(List.of(), 0.0d, 0.0d, false);
    private static boolean cjk(int cp) {
        Character.UnicodeScript s = Character.UnicodeScript.of(cp);
        return cp >= 0x1100 && (s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA
                || s == Character.UnicodeScript.KATAKANA || s == Character.UnicodeScript.HANGUL
                || (cp >= 0x3000 && cp <= 0x30ff) || (cp >= 0xff00 && cp <= 0xffef));
    }
    private static List<String> clusters(String s) {
        List<String> out = new ArrayList<>();
        BreakIterator bi = BreakIterator.getCharacterInstance(Locale.ROOT);
        bi.setText(s);
        int start = bi.first(); int end = bi.next();
        while (end != BreakIterator.DONE) { out.add(s.substring(start, end)); start = end; end = bi.next(); }
        return out;
    }
    private static String collapse(String line) {
        StringBuilder b = new StringBuilder(); boolean space = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (Character.isWhitespace(c)) { space = b.length() > 0; continue; }
            if (space) { b.append(' '); space = false; }
            b.append(c);
        }
        return b.toString();
    }
    private static final class Unit { final String text; final boolean cjk; final boolean hadSpace; Unit(String t, boolean c, boolean s){text=t;cjk=c;hadSpace=s;} }
    private static List<Unit> units(String s) {
        List<Unit> out = new ArrayList<>(); boolean space = false; boolean wordSpace = false; StringBuilder word = new StringBuilder();
        for (String cl : clusters(s)) {
            int cp = cl.codePointAt(0);
            if (Character.isWhitespace(cp)) { space = true; if (word.length() > 0) { out.add(new Unit(word.toString(), false, wordSpace)); word.setLength(0); wordSpace = false; } continue; }
            if (cjk(cp)) { if (word.length() > 0) { out.add(new Unit(word.toString(), false, wordSpace)); word.setLength(0); wordSpace = false; } out.add(new Unit(cl, true, space && !out.isEmpty())); space = false; }
            else { if (word.length() == 0) wordSpace = space && !out.isEmpty(); word.append(cl); space = false; }
        }
        if (word.length() > 0) out.add(new Unit(word.toString(), false, wordSpace));
        return out;
    }
    private static void hardWrap(TextMeasurer m, String unit, double fs, double maxW, List<String> lines) {
        List<String> cl = clusters(unit); StringBuilder cur = new StringBuilder();
        for (String c : cl) {
            String candidate = cur.toString() + c;
            if (cur.length() > 0 && m.width(candidate, fs) > maxW) { lines.add(cur.toString()); cur.setLength(0); }
            cur.append(c);
            if (m.width(cur.toString(), fs) > maxW && cur.length() > 0) { /* grapheme wider than max is kept alone */ }
        }
        if (cur.length() > 0) lines.add(cur.toString());
    }
    /**
     * Greedy wrap: explicit newline, whitespace collapsing, CJK per grapheme, Latin at spaces with
     * grapheme hard breaks. maxLines overflow appends U+2026 to the last line without exceeding maxWidth.
     */
    public static Result layout(TextMeasurer measurer, String text, double fontScale, double maxWidth, int maxLines, TextAlign align) {
        Objects.requireNonNull(measurer, "measurer");
        double fs = Double.isFinite(fontScale) && fontScale > 0.0d ? fontScale : 1.0d;
        String source = text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
        if (source.isEmpty() || !Double.isFinite(maxWidth) || maxWidth <= 0.0d) return EMPTY;
        TextAlign al = align == null ? TextAlign.LEFT : align;
        List<String> lines = new ArrayList<>();
        for (String raw : source.split("\n", -1)) {
            String paragraph = collapse(raw);
            if (paragraph.isEmpty()) { lines.add(""); continue; }
            StringBuilder current = new StringBuilder();
            for (Unit unit : units(paragraph)) {
                String sep = (!current.isEmpty() && unit.hadSpace) ? " " : "";
                String candidate = current + sep + unit.text;
                if (measurer.width(candidate, fs) <= maxWidth) { current.append(sep).append(unit.text); continue; }
                if (current.length() > 0) { lines.add(current.toString()); current.setLength(0); }
                if (measurer.width(unit.text, fs) <= maxWidth) current.append(unit.text);
                else hardWrap(measurer, unit.text, fs, maxWidth, lines);
            }
            if (current.length() > 0 || paragraph.isEmpty()) lines.add(current.toString());
        }
        boolean truncated = false;
        int cap = Math.max(0, maxLines);
        if (lines.size() > cap) {
            truncated = true; lines = new ArrayList<>(lines.subList(0, cap));
            if (!lines.isEmpty()) {
                String last = lines.get(lines.size() - 1);
                List<String> cl = clusters(last);
                while (!cl.isEmpty() && measurer.width(String.join("", cl) + ELLIPSIS, fs) > maxWidth) cl.remove(cl.size() - 1);
                String cut = String.join("", cl) + ELLIPSIS;
                lines.set(lines.size() - 1, measurer.width(cut, fs) <= maxWidth ? cut : "");
            }
        }
        double lh = measurer.lineHeight(fs); if (!Double.isFinite(lh) || lh < 0.0d) lh = 0.0d;
        List<Line> placed = new ArrayList<>(); double widest = 0.0d;
        for (int i = 0; i < lines.size(); i++) {
            String value = lines.get(i); double w = measurer.width(value, fs); if (!Double.isFinite(w) || w < 0.0d) w = 0.0d;
            double x = switch (al) { case LEFT -> 0.0d; case CENTER -> (maxWidth - w) / 2.0d; case RIGHT -> maxWidth - w; };
            placed.add(new Line(value, x, i * lh, w)); widest = Math.max(widest, w);
        }
        return new Result(placed, widest, placed.size() * lh, truncated);
    }
}
