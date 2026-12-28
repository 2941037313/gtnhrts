package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Read-only blueprint detail plus language-key action labels; actions go through BuildActions only. */
public final class BlueprintDetailView {
    public record ActionButton(String action, String labelKey, Rect bounds, boolean enabled) {
        public ActionButton {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(labelKey, "labelKey");
            Objects.requireNonNull(bounds, "bounds");
        }
    }
    private BlueprintDetailView() { }
    public static void render(Canvas2D canvas, Rect area, BlueprintLibraryView.Entry entry, BuildViewState state,
            ThemeStyle theme, TextMeasurer text) {
        render(canvas, area, entry, theme, text, new ArrayList<>(), true, false);
    }
    static void render(Canvas2D canvas, Rect area, BlueprintLibraryView.Entry entry, ThemeStyle theme, TextMeasurer text,
            List<HitRegion> hits, boolean commands, boolean preview) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        if (entry == null) {
            BlueprintLibraryView.drawKey(canvas, area, area.y() + 4.0d, "rts.ui.build.blueprint.detail", theme,
                    text, scale, ThemeKeys.TEXT_MUTED);
            return;
        }
        List<String> lines = new ArrayList<>(List.of(entry.titleKey(), BlueprintLibraryView.dimensions(entry)));
        if (!entry.tags().isEmpty()) lines.add(String.join(" · ", entry.tags().stream().sorted().toList()));
        if (preview && !entry.empty()) lines.add("rts.ui.build.preview.anchorHint");
        if (commands || preview) {
            lines.add("rts.ui.build.blueprint.anchors " + entry.anchors());
            lines.add("rts.ui.build.blueprint.roles " + entry.roles());
        }
        if (!entry.exclusionKey().isBlank()) lines.add(entry.exclusionKey());
        double y = area.y();
        for (String line : lines) {
            double h = Math.max(18, text.lineHeight(scale) + 4);
            if (y + h > area.y() + area.h() - 28) break;
            canvas.drawText(line, new Rect(area.x(), y, area.w(), h),
                    TextStyle.of(scale, theme.argb(y == area.y() ? ThemeKeys.TEXT : ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            y += h;
        }
        for (ActionButton button : buttons(area, entry, theme)) {
            if (preview && !entry.empty() && button.action().equals("select")) {
                canvas.fillRoundRect(button.bounds(), theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
                canvas.drawText("rts.ui.build.preview.start", button.bounds(),
                        TextStyle.of(scale, theme.argb(ThemeKeys.ACCENT), false, TextAlign.CENTER));
                hits.add(new HitRegion("build:preview:start:" + entry.blueprintId(), button.bounds(), area, 2, true));
                continue;
            }
            boolean enabled = commands && button.enabled();
            canvas.fillRoundRect(button.bounds(), theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
            String key = commands ? button.labelKey() : "rts.ui.build.tool." + button.action();
            String color = !enabled ? ThemeKeys.TEXT_MUTED : button.action().equals("delete") ? ThemeKeys.DANGER : ThemeKeys.ACCENT;
            canvas.drawText(key, button.bounds(), TextStyle.of(scale, theme.argb(color), false, TextAlign.CENTER));
            if (enabled) hits.add(new HitRegion("build:blueprint-action:" + button.action() + ":" + entry.blueprintId(),
                    button.bounds(), area, 2, true));
        }
    }
    public static List<ActionButton> buttons(Rect area, BlueprintLibraryView.Entry entry, ThemeStyle theme) {
        Objects.requireNonNull(area, "area");
        if (entry == null || area.h() < 28 || area.w() < 48) return List.of();
        double w = Math.floor((area.w() - 8) / 3);
        double h = 24;
        double y = area.y() + area.h() - h;
        List<ActionButton> out = new ArrayList<>();
        String[] keys = {"select", "capture", "delete"};
        String[] labels = {"rts.ui.build.blueprint.select", "rts.ui.build.blueprint.capture", "rts.ui.build.blueprint.delete"};
        for (int i = 0; i < keys.length; i++) {
            Rect r = new Rect(area.x() + i * (w + 4.0d), y, Math.max(0.0d, w), h);
            out.add(new ActionButton(keys[i], labels[i], r, true));
        }
        return List.copyOf(out);
    }
}
