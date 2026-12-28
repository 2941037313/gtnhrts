package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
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
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        if (entry == null) {
            BlueprintLibraryView.drawKey(canvas, area, area.y() + 4.0d, "rts.ui.build.blueprint.empty", theme,
                    text, scale, ThemeKeys.TEXT_MUTED);
            return;
        }
        BlueprintLibraryView.drawKey(canvas, area, area.y() + 4.0d, entry.titleKey(), theme, text, scale,
                ThemeKeys.TEXT);
        BlueprintLibraryView.drawKey(canvas, area, area.y() + 24.0d * scale,
                "rts.ui.build.blueprint.anchors " + entry.anchors() + " rts.ui.build.blueprint.roles "
                        + entry.roles() + " " + entry.exclusionKey(), theme, text, scale, ThemeKeys.TEXT_MUTED);
        for (ActionButton button : buttons(area, entry, theme)) {
            BlueprintLibraryView.drawKey(canvas, button.bounds(), button.bounds().y() + 2.0d, button.labelKey(),
                    theme, text, scale, button.enabled() ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED);
        }
    }
    public static List<ActionButton> buttons(Rect area, BlueprintLibraryView.Entry entry, ThemeStyle theme) {
        Objects.requireNonNull(area, "area");
        if (entry == null) return List.of();
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double w = Math.max(60.0d, Math.min(area.w(), 120.0d));
        double h = Math.max(20.0d, 20.0d * scale);
        double y = Math.min(area.y() + area.h() - h, area.y() + 48.0d * scale);
        List<ActionButton> out = new ArrayList<>();
        String[] keys = {"select", "capture", "delete"};
        String[] labels = {"rts.ui.build.tab.blueprint", "rts.ui.build.blueprint.capture",
                "rts.ui.build.confirm.demolish"};
        for (int i = 0; i < keys.length; i++) {
            Rect r = new Rect(area.x() + i * (w + 4.0d), y, Math.max(0.0d, w), h);
            out.add(new ActionButton(keys[i], labels[i], r, true));
        }
        return List.copyOf(out);
    }
}
