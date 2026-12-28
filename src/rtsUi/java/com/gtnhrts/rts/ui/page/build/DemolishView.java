package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;

/** Demolition/repair read-only explanation: irreversible, repair ticket only, never promises rollback. */
public final class DemolishView {
    private DemolishView() { }
    public static void render(Canvas2D canvas, Rect area, List<BuildPlanView.Plan> plans, BuildViewState state,
            ThemeStyle theme, TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double y = area.y() + 4.0d;
        boolean any = false;
        for (BuildPlanView.Plan plan : BuildPlanView.filtered(plans, state)) {
            if (!"DEMOLISH".equals(plan.kind()) && !"REPAIR".equals(plan.kind())) continue;
            any = true;
            String key = "DEMOLISH".equals(plan.kind()) ? "rts.ui.build.plan.demolish" : "rts.ui.build.plan.repair";
            BlueprintLibraryView.drawKey(canvas, area, y, key, theme, text, scale,
                    "DEMOLISH".equals(plan.kind()) ? ThemeKeys.DANGER : ThemeKeys.TEXT_MUTED);
            y += Math.max(14.0d, 12.0d * scale);
            if ("DEMOLISH".equals(plan.kind())) {
                BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.confirm.demolish", theme, text,
                        scale, ThemeKeys.WARN);
                y += Math.max(14.0d, 12.0d * scale);
                BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.repair", theme, text, scale,
                        ThemeKeys.TEXT_MUTED);
                y += Math.max(14.0d, 12.0d * scale);
            }
        }
        if (!any) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.repair", theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
        }
    }
}
