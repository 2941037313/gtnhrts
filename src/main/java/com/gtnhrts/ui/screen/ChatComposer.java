package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;

import java.util.ArrayList;
import java.util.List;

/** Text always stays in the original input. Wrapping is visual and preserves offsets, including spaces. */
final class ChatComposer {
    @FunctionalInterface interface Measure { float width(String value, int from, int to); }
    record Row(int from, int to) {}
    private static final int PITCH = 17, MAX_ROWS = 4;
    private String previous;
    private int wrapWidth;
    private List<Row> rows;

    static List<Row> wrap(String value, int width, Measure measure) {
        var lines = new ArrayList<Row>();
        int start = 0, end = 0, space = -1;
        float used = 0;
        while (end < value.length()) {
            int cp = value.codePointAt(end);
            int next = end + Character.charCount(cp);
            if (cp == '\n' || cp == '\r') {
                lines.add(new Row(start, end));
                start = end = next + (cp == '\r' && next < value.length() && value.charAt(next) == '\n' ? 1 : 0);
                space = -1;
                used = 0;
                continue;
            }
            float advance = measure.width(value,end,next);
            if (end > start && used + advance > width) {
                if (cp < 128 && !Character.isWhitespace(cp) && space > start) end = space;
                lines.add(new Row(start,end));
                start = end;
                space = -1;
                used = 0;
                continue;
            }
            if (Character.isWhitespace(cp)) space = next;
            used += advance;
            end = next;
        }
        lines.add(new Row(start,end));
        return lines;
    }

    static int active(List<Row> rows, int caret) {
        int row = rows.size() - 1;
        while (row > 0 && rows.get(row).from > caret) row--;
        return row;
    }

    int height(LiquidWidgets.TextInput input, int width) {
        input.syncCaret();
        if (!input.value.equals(previous) || width != wrapWidth) {
            previous = input.value;
            wrapWidth = width;
            rows = wrap(previous, Math.max(12,width - 42), RtsTrueTypeFont.regular(12.5f)::widthRange);
        }
        return 36 + (Math.min(rows.size(), MAX_ROWS) - 1) * PITCH;
    }

    void draw(LiquidWidgets ui, LiquidWidgets.TextInput input, int x, int y, int width, int mx, int my) {
        int height = height(input,width);
        if (rows.size() == 1) {
            ui.drawTextInput(null, input, x, y, width, height);
            return;
        }
        var p = CommanderSkin.palette();
        var font = RtsTrueTypeFont.regular(12.5f);
        input.lastX = x;
        input.lastY = y;
        input.lastW = width;
        input.lastH = height;
        input.visibleThisFrame = true;
        input.blockedByModal = false;
        input.clearButtonVisible = false;
        boolean focused = input.id.equals(ui.getFocusedInputId());
        boolean hover = mx >= x && mx < x + width && my >= y && my < y + height;
        CommanderSkin.inputBox(p,x,y,width,height,hover,focused);
        int row = active(rows,input.caretPos);
        int first = Math.max(0,row + 1 - MAX_ROWS);
        for (int i = first; i < Math.min(rows.size(),first + MAX_ROWS); i++) {
            var line = rows.get(i);
            int top = y + 10 + (i - first) * PITCH;
            if (focused && input.allSelected)
                LiquidGlassRenderer.drawRoundedRect(x + 9, top - 1,
                        font.widthRange(input.value,line.from,line.to) + 3, PITCH, 2, p.trmAccentSoft());
            font.draw(input.value.substring(line.from,line.to), x + 11, top, p.ink);
            if (focused && i == row) {
                double caret = x + 11 + font.widthRange(input.value,line.from,Math.min(input.caretPos,line.to));
                ui.compositionAnchor(input,caret,top,width - 22,font.height());
                if (System.currentTimeMillis() / 520 % 2 == 0)
                    LiquidGlassRenderer.drawRoundedRect(caret,top - 1,1.5,PITCH,0.5,p.accent);
            }
        }
        if (rows.size() > MAX_ROWS) {
            int track = height - 14;
            int thumb = Math.max(5, track * MAX_ROWS / rows.size());
            int offset = (track - thumb) * first / (rows.size() - MAX_ROWS);
            LiquidGlassRenderer.drawRoundedRect(x + width - 6,y + 7 + offset,2,thumb,1,p.muted);
        }
    }
}
