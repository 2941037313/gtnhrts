package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.Objects;

/** Read-only build/demolish/repair work-order projection; status and phases come from P089 views. */
public final class BuildPlanView {
    public record Plan(String planId, String blueprintId, String kind, String labelKey, String phaseKey,
            boolean confirmed, long revision, List<String> phaseKeys, List<String> dependencyKeys,
            List<ProjectionView.Material> materials, List<String> missingTasks, boolean repairLinked) {
        public Plan {
            ProjectionView.requireId(planId, "planId");
            ProjectionView.requireId(blueprintId, "blueprintId");
            if (!List.of("BUILD", "DEMOLISH", "REPAIR").contains(kind)) {
                throw new IllegalArgumentException("plan kind must be BUILD/DEMOLISH/REPAIR");
            }
            ProjectionView.requireId(labelKey, "labelKey");
            ProjectionView.requireId(phaseKey, "phaseKey");
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            phaseKeys = List.copyOf(Objects.requireNonNull(phaseKeys, "phaseKeys"));
            dependencyKeys = List.copyOf(Objects.requireNonNull(dependencyKeys, "dependencyKeys"));
            materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
            missingTasks = List.copyOf(Objects.requireNonNull(missingTasks, "missingTasks"));
            for (ProjectionView.Material material : materials) Objects.requireNonNull(material, "material");
        }
    }
    private BuildPlanView() { }
    public static List<Plan> filtered(List<Plan> plans, BuildViewState state) {
        String filter = state.planFilter().trim();
        java.util.ArrayList<Plan> out = new java.util.ArrayList<>();
        for (Plan plan : plans) if (plan != null && (filter.isEmpty() || plan.kind().equals(filter)
                || plan.phaseKey().equals(filter))) out.add(plan);
        return List.copyOf(out);
    }
    public static Plan selected(List<Plan> plans, BuildViewState state) {
        for (Plan plan : plans) if (plan.planId().equals(state.selectedPlanId())) return plan;
        return null;
    }
    public static void render(Canvas2D canvas, Rect area, List<Plan> plans, BuildViewState state, ThemeStyle theme,
            TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        double y = area.y() + 4.0d;
        List<Plan> visible = filtered(plans, state);
        if (visible.isEmpty()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.blueprint.empty", theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
            return;
        }
        for (Plan plan : visible) {
            boolean selected = plan.planId().equals(state.selectedPlanId());
            BlueprintLibraryView.drawKey(canvas, area, y, plan.kind() + " " + plan.labelKey() + " "
                            + "rts.ui.build.plan.phase " + plan.phaseKey(),
                    theme, text, scale, selected ? ThemeKeys.ACCENT : ThemeKeys.TEXT);
            y += Math.max(14.0d, 12.0d * scale);
            if (state.materialExpanded() || selected) {
                for (ProjectionView.Material material : plan.materials()) {
                    BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.material "
                            + material.materialKey() + " " + material.available() + "/" + material.required(),
                            theme, text, scale, material.shortage() ? ThemeKeys.WARN : ThemeKeys.TEXT_MUTED);
                    y += Math.max(12.0d, 10.0d * scale);
                }
                for (String phase : plan.phaseKeys()) {
                    BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.phase " + phase, theme, text,
                            scale, ThemeKeys.TEXT_MUTED);
                    y += Math.max(12.0d, 10.0d * scale);
                }
                if ("REPAIR".equals(plan.kind()) || plan.repairLinked()) {
                    BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.repair", theme, text, scale,
                            ThemeKeys.TEXT_MUTED);
                    y += Math.max(12.0d, 10.0d * scale);
                }
            }
            y += 4.0d;
        }
    }
}
