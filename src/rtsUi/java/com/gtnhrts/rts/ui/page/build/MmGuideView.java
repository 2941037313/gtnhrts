package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.Objects;

/**
 * Read-only MM guide projection from P026 snapshot record; no NBT/world/MM/internal/network/input.
 * FORM (FORMED) is shown only after confirmed acceptance evidence.
 */
public final class MmGuideView {
    public record Guide(boolean detected, boolean supported, boolean readOnly, List<String> stepKeys,
            List<String> confirmKeys, String acceptanceState, boolean formedConfirmed, long revision) {
        public Guide {
            stepKeys = List.copyOf(Objects.requireNonNull(stepKeys, "stepKeys"));
            confirmKeys = List.copyOf(Objects.requireNonNull(confirmKeys, "confirmKeys"));
            Objects.requireNonNull(acceptanceState, "acceptanceState");
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            if (formedConfirmed && !"FORMED".equals(acceptanceState)) {
                throw new IllegalArgumentException("formedConfirmed requires FORM acceptance");
            }
            for (String key : stepKeys) if (key == null || key.isBlank()) throw new IllegalArgumentException("step key");
            for (String key : confirmKeys) if (key == null || key.isBlank()) throw new IllegalArgumentException("confirm key");
        }
        public static Guide absent() {
            return new Guide(false, false, false, List.of(), List.of(), "", false, 0L);
        }
    }
    private MmGuideView() { }
    public static void render(Canvas2D canvas, Rect area, Guide guide, BuildViewState state, ThemeStyle theme,
            TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double y = area.y() + 4.0d;
        if (guide == null || !guide.detected()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.detected", theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
            return;
        }
        if (!guide.supported()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.unsupported", theme, text, scale,
                    ThemeKeys.WARN);
            return;
        }
        BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.readonly", theme, text, scale,
                ThemeKeys.TEXT_MUTED);
        y += Math.max(14.0d, 12.0d * scale);
        int start = Math.max(0, Math.min(state.mmStepIndex(), Math.max(0, guide.stepKeys().size() - 1)));
        for (int i = start; i < guide.stepKeys().size() && y < area.y() + area.h(); i++) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.steps " + guide.stepKeys().get(i),
                    theme, text, scale, i == state.mmStepIndex() ? ThemeKeys.ACCENT : ThemeKeys.TEXT);
            y += Math.max(12.0d, 10.0d * scale);
        }
        for (String key : guide.confirmKeys()) {
            if (y >= area.y() + area.h()) break;
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.confirm " + key, theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
            y += Math.max(12.0d, 10.0d * scale);
        }
        if (guide.formedConfirmed() && "FORMED".equals(guide.acceptanceState()) && y < area.y() + area.h()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.mm.confirm " + guide.acceptanceState(),
                    theme, text, scale,
                    ThemeKeys.OK);
        }
    }
}
