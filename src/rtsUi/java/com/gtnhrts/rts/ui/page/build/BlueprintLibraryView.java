package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Read-only blueprint library projection; labels are language keys, never block/NBT data. */
public final class BlueprintLibraryView {
    public record Entry(String blueprintId, String titleKey, int sizeX, int sizeY, int sizeZ, int anchors,
            int roles, String exclusionKey, boolean loaded, Set<String> tags) {
        public Entry {
            requireId(blueprintId, "blueprintId");
            requireId(titleKey, "titleKey");
            if (sizeX < 0 || sizeY < 0 || sizeZ < 0 || anchors < 0 || roles < 0) {
                throw new IllegalArgumentException("blueprint dimensions/anchors/roles must be >= 0");
            }
            Objects.requireNonNull(exclusionKey, "exclusionKey");
            Objects.requireNonNull(tags, "tags");
            tags = Set.copyOf(tags);
            if (tags.stream().anyMatch(tag -> tag == null || tag.isBlank() || tag.length() > 64)) {
                throw new IllegalArgumentException("invalid blueprint tag");
            }
        }
        public boolean empty() { return !loaded || sizeX == 0 || sizeY == 0 || sizeZ == 0; }
    }
    private BlueprintLibraryView() { }
    public static List<Entry> filtered(List<Entry> entries, BuildViewState state) {
        Objects.requireNonNull(entries, "entries");
        Objects.requireNonNull(state, "state");
        String filter = state.blueprintFilter().trim();
        List<Entry> out = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry == null) continue;
            if (!filter.isEmpty() && !entry.tags().contains(filter) && !entry.blueprintId().contains(filter)) continue;
            out.add(entry);
        }
        return List.copyOf(out);
    }
    public static Entry selected(List<Entry> entries, BuildViewState state) {
        for (Entry entry : entries) if (entry.blueprintId().equals(state.selectedBlueprintId())) return entry;
        return null;
    }
    public static void render(Canvas2D canvas, Rect area, List<Entry> entries, BuildViewState state, ThemeStyle theme,
            TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double y = area.y() + 4.0d;
        List<Entry> visible = filtered(entries, state);
        if (visible.isEmpty()) {
            drawKey(canvas, area, y, "rts.ui.build.blueprint.empty", theme, text, scale, ThemeKeys.TEXT_MUTED);
            return;
        }
        int start = Math.min(state.scroll(), Math.max(0, visible.size() - 1));
        double lineHeight = Math.max(12.0d, text.lineHeight(scale) + 8.0d);
        int shown = 0;
        for (int i = start; i < visible.size() && y + lineHeight <= area.y() + area.h(); i++) {
            Entry entry = visible.get(i);
            boolean selected = entry.blueprintId().equals(state.selectedBlueprintId());
            Rect row = new Rect(area.x(), y, area.w(), Math.max(1.0d, lineHeight - 2.0d));
            if (selected) canvas.fillRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT));
            String line = entry.titleKey() + "  " + entry.sizeX() + "x" + entry.sizeY() + "x" + entry.sizeZ()
                    + "  rts.ui.build.blueprint.anchors " + entry.anchors() + " rts.ui.build.blueprint.roles "
                    + entry.roles();
            drawKey(canvas, row, y + 2.0d, line, theme, text, scale,
                    selected ? ThemeKeys.ACCENT : ThemeKeys.TEXT);
            y += lineHeight;
            shown++;
            if (shown >= 96) break;
        }
    }
    static void drawKey(Canvas2D canvas, Rect area, double y, String key, ThemeStyle theme, TextMeasurer text,
            double scale, String colorKey) {
        TextLayout.Result layout = TextLayout.layout(text, key, scale, Math.max(0.0d, area.w() - 8.0d), 1,
                TextAlign.LEFT);
        canvas.pushTranslate(area.x() + 4.0d, y);
        canvas.drawText(layout, TextStyle.of(scale, theme.argb(colorKey), false, TextAlign.LEFT));
        canvas.pop();
    }
    private static void requireId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 256 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("invalid " + name);
        }
    }
}
