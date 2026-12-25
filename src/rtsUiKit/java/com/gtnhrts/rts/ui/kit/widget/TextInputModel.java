package com.gtnhrts.rts.ui.kit.widget;

import java.util.Objects;

/**
 * Mutable editing model (not an input router). Caret/selection use UTF-16 offsets kept on code
 * point boundaries; maxLength counts code points and never includes the display-only preedit.
 */
public final class TextInputModel {
    private final int maxLength;
    private final boolean multiline;
    private final String placeholder;
    private String text;
    private int caret;
    private int selectionAnchor = -1;
    private String preedit = "";
    private boolean composing;
    public TextInputModel(int maxLength, boolean multiline, String placeholder) { this("", maxLength, multiline, placeholder); }
    public TextInputModel(String initial, int maxLength, boolean multiline, String placeholder) {
        this.maxLength = Math.max(0, maxLength); this.multiline = multiline; this.placeholder = placeholder == null ? "" : placeholder;
        this.text = sanitize(initial == null ? "" : initial); trimToMax(); caret = text.length();
    }
    private String sanitize(String s) {
        if (multiline) return s;
        return s.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ');
    }
    private void trimToMax() { if (text.codePointCount(0, text.length()) > maxLength) text = text.substring(0, text.offsetByCodePoints(0, maxLength)); }
    public String text() { return text; }
    public int caret() { return caret; }
    public int selectionAnchor() { return selectionAnchor; }
    public String preedit() { return preedit; }
    public boolean composing() { return composing; }
    public int maxLength() { return maxLength; }
    public boolean multiline() { return multiline; }
    public String placeholder() { return placeholder; }
    public int codePointLength() { return text.codePointCount(0, text.length()); }
    public boolean hasSelection() { return selectionAnchor >= 0 && selectionAnchor != caret; }
    public int selectionStart() { return Math.min(caret, selectionAnchor); }
    public int selectionEnd() { return hasSelection() ? Math.max(caret, selectionAnchor) : caret; }
    public String selectedText() { return hasSelection() ? text.substring(selectionStart(), selectionEnd()) : ""; }
    private static int clampBoundary(String s, int offset) {
        int i = Math.max(0, Math.min(offset, s.length()));
        if (i > 0 && i < s.length() && Character.isLowSurrogate(s.charAt(i)) && Character.isHighSurrogate(s.charAt(i - 1))) i--;
        return i;
    }
    public void setText(String value) {
        text = sanitize(value == null ? "" : value); trimToMax(); caret = clampBoundary(text, text.length()); selectionAnchor = -1;
    }
    public void setComposing(boolean value) { composing = value; }
    public boolean insert(String value) {
        if (value == null || value.isEmpty()) return false;
        String incoming = sanitize(value);
        if (hasSelection()) deleteSelection();
        int room = maxLength - codePointLength();
        if (room <= 0) return false;
        if (incoming.codePointCount(0, incoming.length()) > room) incoming = incoming.substring(0, incoming.offsetByCodePoints(0, room));
        text = text.substring(0, caret) + incoming + text.substring(caret);
        caret += incoming.length(); selectionAnchor = -1; return true;
    }
    public boolean backspace() {
        if (hasSelection()) return deleteSelection();
        if (caret <= 0) return false;
        int prev = text.offsetByCodePoints(caret, -1);
        text = text.substring(0, prev) + text.substring(caret); caret = prev; selectionAnchor = -1; return true;
    }
    public boolean deleteForward() {
        if (hasSelection()) return deleteSelection();
        if (caret >= text.length()) return false;
        int next = text.offsetByCodePoints(caret, 1);
        text = text.substring(0, caret) + text.substring(next); selectionAnchor = -1; return true;
    }
    public boolean deleteSelection() {
        if (!hasSelection()) { selectionAnchor = -1; return false; }
        int start = selectionStart(), end = selectionEnd();
        text = text.substring(0, start) + text.substring(end); caret = start; selectionAnchor = -1; return true;
    }
    public int moveCaret(int deltaCodePoints) {
        if (hasSelection()) {
            caret = deltaCodePoints < 0 ? selectionStart() : selectionEnd();
            selectionAnchor = -1;
            return caret;
        }
        selectionAnchor = -1;
        int remaining = Math.abs(deltaCodePoints);
        while (remaining-- > 0) {
            if (deltaCodePoints < 0) {
                if (caret == 0) break;
                caret = text.offsetByCodePoints(caret, -1);
            } else if (deltaCodePoints > 0) {
                if (caret >= text.length()) break;
                caret = text.offsetByCodePoints(caret, 1);
            }
        }
        return caret;
    }
    public void select(int anchor, int focus) {
        selectionAnchor = clampBoundary(text, anchor); caret = clampBoundary(text, focus);
    }
    public void selectAll() { selectionAnchor = 0; caret = text.length(); }
    public void setPreedit(String value) { preedit = value == null ? "" : value; }
    public String commitPreedit() { String value = preedit; preedit = ""; composing = false; return value; }
    public void cancelPreedit() { preedit = ""; composing = false; }
}
