package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.Objects;

/** Read-only routing plan view; no pathfinding, route mutation or block placement in the page. */
public final class WiringView {
    public record WireStep(String labelKey, boolean corner, boolean reuse, boolean crossing, boolean avoided,
            long cost) {
        public WireStep {
            Objects.requireNonNull(labelKey, "labelKey");
            if (cost < 0) throw new IllegalArgumentException("cost must be >= 0");
        }
    }
    public record Routing(String wirePlanId, String planId, String routeKey, String labelKey, boolean dryRun,
            boolean appliedConfirmed, long revision, List<WireStep> steps, long totalCost) {
        public Routing {
            ProjectionView.requireId(wirePlanId, "wirePlanId");
            ProjectionView.requireId(planId, "planId");
            ProjectionView.requireId(routeKey, "routeKey");
            ProjectionView.requireId(labelKey, "labelKey");
            if (revision < 0 || totalCost < 0) throw new IllegalArgumentException("routing revision/cost invalid");
            steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
            for (WireStep step : steps) Objects.requireNonNull(step, "step");
        }
    }
    private WiringView() { }
    public static Routing selected(List<Routing> routings, BuildViewState state) {
        for (Routing routing : routings) if (routing.routeKey().equals(state.selectedWirePlanId())
                || routing.wirePlanId().equals(state.selectedWirePlanId())) return routing;
        return null;
    }
    public static void render(Canvas2D canvas, Rect area, List<Routing> routings, BuildViewState state,
            ThemeStyle theme, TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double y = area.y() + 4.0d;
        if (routings.isEmpty()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.blueprint.empty", theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
            return;
        }
        for (Routing routing : routings) {
            boolean selected = routing.routeKey().equals(state.selectedWirePlanId())
                    || routing.wirePlanId().equals(state.selectedWirePlanId());
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.wire.plan " + routing.labelKey() + " "
                            + (routing.dryRun() ? "rts.ui.build.wire.plan" : "rts.ui.build.wire.apply"),
                    theme, text, scale, selected ? ThemeKeys.ACCENT : ThemeKeys.TEXT);
            y += Math.max(14.0d, 12.0d * scale);
            int start = Math.max(0, Math.min(state.wireStepIndex(), Math.max(0, routing.steps().size() - 1)));
            for (int i = start; i < routing.steps().size() && y < area.y() + area.h(); i++) {
                WireStep step = routing.steps().get(i);
                String flags = (step.corner() ? " rts.ui.build.wire.corner" : "")
                        + (step.reuse() ? " rts.ui.build.wire.reuse" : "")
                        + (step.crossing() ? " rts.ui.build.wire.plan" : "")
                        + (step.avoided() ? " rts.ui.build.wire.corner" : "");
                BlueprintLibraryView.drawKey(canvas, area, y, step.labelKey() + flags + " " + step.cost(), theme,
                        text, scale, i == state.wireStepIndex() ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED);
                y += Math.max(12.0d, 10.0d * scale);
            }
            y += 4.0d;
        }
    }
}
