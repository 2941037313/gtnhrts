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
import java.util.Set;

/** Read-only five-state projection/material projection; never computes placement or shortages itself. */
public final class ProjectionView {
    public static final String PLACEABLE = "PLACEABLE", ALREADY_MATCHED = "ALREADY_MATCHED",
            MISSING_MATERIAL = "MISSING_MATERIAL", BLOCKED = "BLOCKED", CONFIG_MISMATCH = "CONFIG_MISMATCH";
    public static final Set<String> STATES = Set.of(PLACEABLE, ALREADY_MATCHED, MISSING_MATERIAL, BLOCKED,
            CONFIG_MISMATCH);
    public record Material(String materialKey, long required, long available, long missing, boolean shortage) {
        public Material {
            Objects.requireNonNull(materialKey, "materialKey");
            if (required < 0 || available < 0 || missing < 0) throw new IllegalArgumentException("material counts invalid");
        }
    }
    public record Projection(String projectionId, String blueprintId, String labelKey, String state, boolean stale,
            long revision, List<Material> materials, List<String> reasonKeys, List<String> placementRefs) {
        public Projection {
            requireId(projectionId, "projectionId");
            requireId(blueprintId, "blueprintId");
            requireId(labelKey, "labelKey");
            if (!STATES.contains(state)) throw new IllegalArgumentException("projection must be one of five states");
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
            reasonKeys = List.copyOf(Objects.requireNonNull(reasonKeys, "reasonKeys"));
            placementRefs = List.copyOf(Objects.requireNonNull(placementRefs, "placementRefs"));
            for (Material material : materials) Objects.requireNonNull(material, "material");
            for (String key : reasonKeys) if (key == null || key.isBlank()) throw new IllegalArgumentException("reason key");
            for (String ref : placementRefs) requireId(ref, "placementRef");
        }
        public boolean acceptable() { return PLACEABLE.equals(state) || ALREADY_MATCHED.equals(state); }
    }
    private ProjectionView() { }
    public static List<Projection> filtered(List<Projection> projections, BuildViewState state) {
        Objects.requireNonNull(projections, "projections");
        Objects.requireNonNull(state, "state");
        String filter = state.projectionFilter().trim();
        List<Projection> out = new ArrayList<>();
        for (Projection projection : projections) {
            if (projection == null) continue;
            if (!filter.isEmpty() && !projection.state().equals(filter)) continue;
            out.add(projection);
        }
        return List.copyOf(out);
    }
    public static Projection selected(List<Projection> projections, BuildViewState state) {
        for (Projection projection : projections) if (projection.projectionId().equals(state.selectedProjectionId()))
            return projection;
        return null;
    }
    public static String stateKey(String state) {
        return switch (state) {
            case PLACEABLE -> "rts.ui.build.projection.placeable";
            case ALREADY_MATCHED -> "rts.ui.build.projection.matched";
            case MISSING_MATERIAL -> "rts.ui.build.projection.missing";
            case BLOCKED -> "rts.ui.build.projection.blocked";
            case CONFIG_MISMATCH -> "rts.ui.build.projection.mismatch";
            default -> "rts.ui.build.projection.blocked";
        };
    }
    public static void render(Canvas2D canvas, Rect area, List<Projection> projections, BuildViewState state,
            ThemeStyle theme, TextMeasurer text) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        List<Projection> visible = filtered(projections, state);
        double y = area.y() + 4.0d;
        if (visible.isEmpty()) {
            BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.blueprint.empty", theme, text, scale,
                    ThemeKeys.TEXT_MUTED);
            return;
        }
        for (Projection projection : visible) {
            if (y > area.y() + area.h()) break;
            String color = projection.acceptable() ? ThemeKeys.OK : ThemeKeys.WARN;
            BlueprintLibraryView.drawKey(canvas, area, y, projection.labelKey() + "  " + stateKey(projection.state()),
                    theme, text, scale, color);
            y += Math.max(18.0d, 14.0d * scale);
            for (Material material : projection.materials()) {
                y += Math.max(14.0d, 11.0d * scale);
                BlueprintLibraryView.drawKey(canvas, area, y, "rts.ui.build.plan.material " + material.materialKey()
                                + " " + material.available() + "/" + material.required(),
                        theme, text, scale, material.shortage() ? ThemeKeys.WARN : ThemeKeys.TEXT_MUTED);
            }
            for (String reason : projection.reasonKeys()) {
                y += Math.max(14.0d, 11.0d * scale);
                BlueprintLibraryView.drawKey(canvas, area, y, reason, theme, text, scale, ThemeKeys.TEXT_MUTED);
            }
            y += 8.0d;
        }
    }
    /** A preview lists total block or structural slot counts, not an inventory balance or a work order. */
    static void renderPreview(Canvas2D canvas, Rect area, List<Projection> projections, ThemeStyle theme,
            TextMeasurer text, List<HitRegion> hits, int scroll, boolean readOnly) {
        double scale = Math.max(.5, theme.metric(ThemeKeys.FONT_SCALE));
        if (projections.isEmpty()) {
            canvas.drawText("rts.ui.build.preview.empty", area,
                    TextStyle.of(scale, theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.CENTER));
            return;
        }
        Projection preview = projections.get(0);
        double width = Math.floor(area.w() / 2);
        int index = 0;
        for (String action : List.of("rotate", "stop")) {
            Rect cell = new Rect(area.x() + index++ * width, area.y(), width - 4, 24);
            canvas.fillRoundRect(cell, theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
            canvas.drawText("rts.ui.build.preview." + action, cell, TextStyle.of(scale,
                    theme.argb(readOnly ? ThemeKeys.TEXT_MUTED : ThemeKeys.ACCENT), false, TextAlign.CENTER));
            if (!readOnly) hits.add(new HitRegion("build:preview:" + action + ":" + preview.projectionId(), cell, area, 2, true));
        }
        double y = area.y() + 28, pitch = Math.max(14, text.lineHeight(scale) + 3);
        BlueprintLibraryView.drawKey(canvas, area, y, preview.labelKey(), theme, text, scale, ThemeKeys.TEXT);
        for (String line : preview.reasonKeys()) {
            y += pitch;
            BlueprintLibraryView.drawKey(canvas, area, y, line, theme, text, scale, ThemeKeys.TEXT_MUTED);
        }
        y += pitch;
        int rows = Math.max(0, (int) ((area.y() + area.h() - y) / pitch));
        int start = Math.min(scroll, Math.max(0, preview.materials().size() - rows));
        for (int i = start; i < Math.min(start + rows, preview.materials().size()); i++) {
            Material material = preview.materials().get(i);
            BlueprintLibraryView.drawKey(canvas, area, y, material.materialKey() + " × " + material.required(),
                    theme, text, scale, ThemeKeys.TEXT);
            y += pitch;
        }
    }
    static void requireId(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 256 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("invalid " + name);
        }
    }
}
