package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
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
        render(canvas, area, entries, state, theme, new ArrayList<>(), true);
    }
    static void render(Canvas2D canvas, Rect area, List<Entry> entries, BuildViewState state, ThemeStyle theme,
            List<HitRegion> hits, boolean commands) {
        if (area.w() < 96 || area.h() < 32) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        List<Entry> visible = filtered(entries, state);
        double right = area.x() + area.w();
        canvas.drawIcon("BLUEPRINTS", new Rect(area.x() + 3, area.y() + 4, 16, 16), theme.argb(ThemeKeys.ACCENT));
        double action = commands ? 0 : Math.min(146, area.w() / 2);
        canvas.drawText("rts.ui.build.tab.blueprint  " + visible.size(), new Rect(area.x() + 24, area.y(), area.w() - 26 - action, 24),
                TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
        if (!commands) canvas.drawText("rts.ui.build.tool.capture", new Rect(right - action, area.y(), action, 24),
                TextStyle.of(scale, theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.RIGHT));
        if (visible.isEmpty()) {
            if (area.h() >= 100) canvas.drawIcon("FOLDER", new Rect(area.x() + area.w() / 2 - 12, area.y() + area.h() / 2 - 26, 24, 24), theme.argb(ThemeKeys.TEXT_MUTED));
            canvas.drawText("rts.ui.build.blueprint.empty", new Rect(area.x(), area.y() + area.h() / 2, area.w(), 16),
                    TextStyle.of(scale, theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.CENTER));
            return;
        }
        double lineHeight = Math.max(32, Math.ceil(18 * scale));
        int count = Math.min(96, (int) ((area.h() - 28) / lineHeight));
        int start = Math.min(state.scroll(), Math.max(0, visible.size() - count));
        for (int i = start; i < Math.min(visible.size(), start + count); i++) {
            Entry entry = visible.get(i);
            boolean selected = entry.blueprintId().equals(state.selectedBlueprintId());
            double y = area.y() + 28 + (i - start) * lineHeight;
            Rect row = new Rect(area.x(), y, area.w() - 5, lineHeight - 2);
            hits.add(new HitRegion("build:blueprint-row:" + entry.blueprintId(), row, area, 1, true));
            if (selected) canvas.fillRoundRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
            double dim = Math.min(126, area.w() * .35);
            canvas.drawIcon("CUBE_3D", new Rect(row.x() + 5, y + row.h() / 2 - 8, 16, 16), theme.argb(ThemeKeys.ACCENT));
            canvas.drawText(entry.titleKey(), new Rect(row.x() + 26, y, row.w() - dim - 32, row.h()),
                    TextStyle.of(scale, theme.argb(selected ? ThemeKeys.ACCENT : ThemeKeys.TEXT), false, TextAlign.LEFT));
            canvas.drawText(dimensions(entry), new Rect(right - dim - 10, y, dim, row.h()),
                    TextStyle.of(scale, theme.argb(entry.empty() ? ThemeKeys.WARN : ThemeKeys.TEXT_MUTED), false, TextAlign.RIGHT));
            canvas.fillRect(new Rect(row.x() + 4, y + row.h(), row.w() - 8, 1), theme.argb(ThemeKeys.BORDER));
        }
        if (visible.size() > count && count > 0) {
            double track = area.h() - 28, height = Math.max(8, track * count / visible.size());
            double y = area.y() + 28 + (track - height) * start / (visible.size() - count);
            canvas.fillRoundRect(new Rect(right - 2, y, 2, height), theme.argb(ThemeKeys.TEXT_MUTED), 1);
        }
    }
    static String dimensions(Entry entry) {
        return entry.empty() ? "rts.ui.build.blueprint.unreadable" : entry.sizeX() + " × " + entry.sizeY() + " × " + entry.sizeZ();
    }
    static void drawKey(Canvas2D canvas, Rect area, double y, String key, ThemeStyle theme, TextMeasurer text,
            double scale, String colorKey) {
        double height = Math.min(Math.max(12, text.lineHeight(scale)), area.y() + area.h() - y);
        if (area.w() <= 8 || height < 8) return;
        canvas.drawText(key, new Rect(area.x() + 4, y, area.w() - 8, height),
                TextStyle.of(scale, theme.argb(colorKey), false, TextAlign.LEFT));
    }
    private static void requireId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 256 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("invalid " + name);
        }
    }
}
