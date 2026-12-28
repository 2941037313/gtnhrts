package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * P112 build CommanderPage (PageId build only): four in-page tabs over read-only P079/P087/P089/P097
 * projections and a read-only MM guide. It only draws a DrawList and delegates local state to P104
 * drafts and whitelisted commands/confirmations to P108. No world/business implementation imports.
 */
public final class BuildPage implements CommanderPage {
    public static final PageId PAGE = new PageId("build");
    public static final String DRAFT_FIELD = "build.view";

    public record BuildData(List<BlueprintLibraryView.Entry> blueprints, List<ProjectionView.Projection> projections,
            List<WiringView.Routing> routings, List<BuildPlanView.Plan> plans, MmGuideView.Guide mmGuide) {
        public BuildData {
            blueprints = List.copyOf(Objects.requireNonNull(blueprints, "blueprints"));
            projections = List.copyOf(Objects.requireNonNull(projections, "projections"));
            routings = List.copyOf(Objects.requireNonNull(routings, "routings"));
            plans = List.copyOf(Objects.requireNonNull(plans, "plans"));
            mmGuide = mmGuide == null ? MmGuideView.Guide.absent() : mmGuide;
        }
        public static BuildData empty() { return new BuildData(List.of(), List.of(), List.of(), List.of(),
                MmGuideView.Guide.absent()); }
    }
    @FunctionalInterface public interface BuildSource { BuildData read(); }
    public static final BuildSource EMPTY_SOURCE = BuildData::empty;
    private final BuildSource source;
    private CommanderPageContext context;
    private BuildViewState state = new BuildViewState();
    private BuildActions actions;
    private BuildInputConsumer input;
    private BuildLayout layout;
    private List<HitRegion> regions = List.of();
    private String lastConfirmationId = "", renderFailureCode = "";
    private boolean stateReadOnly;

    public BuildPage() { this(EMPTY_SOURCE); }
    public BuildPage(BuildSource source) { this.source = source == null ? EMPTY_SOURCE : source; }
    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return "rts.ui.build.title"; }
    @Override public int order() { return 0; }
    @Override public void attach(CommanderPageContext context) {
        this.context = Objects.requireNonNull(context, "context");
        try {
            state = context.draft(DRAFT_FIELD).map(d -> BuildViewState.restore(d.content())).orElseGet(BuildViewState::new);
        } catch (RuntimeException failure) {
            state = new BuildViewState(); state.markCorrupted();
        }
        stateReadOnly = state.corrupted();
        actions = new BuildActions(this, context);
        input = new BuildInputConsumer(this);
        lastConfirmationId = ""; renderFailureCode = ""; regions = List.of();
    }
    @Override public void dispose() {
        if (input != null) input.reset();
        if (actions != null) actions.resetTransient();
        context = null; layout = null; regions = List.of();
    }
    public BuildData currentData() {
        try {
            BuildData data = source.read();
            return data == null ? BuildData.empty() : data;
        } catch (RuntimeException failure) {
            renderFailureCode = "RTS-UI-003";
            return BuildData.empty();
        }
    }
    public BuildViewState viewState() { return state; }
    public BuildActions actions() { return actions; }
    public BuildLayout lastLayout() { return layout; }
    public List<HitRegion> hitRegions() { return regions; }
    public String lastConfirmationId() { return lastConfirmationId; }
    public String renderFailureCode() { return renderFailureCode; }
    public boolean stateReadOnly() { return stateReadOnly; }
    public void persistState() {
        if (context == null || stateReadOnly) return;
        try { context.editDraft(DRAFT_FIELD, state.serialize(), 0L); }
        catch (RuntimeException failure) { renderFailureCode = "RTS-UI-004"; }
    }
    @Override public InputConsumer input() { return input; }
    @Override public void render(Canvas2D canvas, PageFrame frame) {
        Objects.requireNonNull(canvas, "canvas"); Objects.requireNonNull(frame, "frame");
        if (actions != null) actions.refresh();
        BuildData data = currentData();
        ThemeStyle theme = frame.theme(); TextMeasurer text = frame.text();
        double scale = Math.max(0.5d, theme.metric(ThemeKeys.FONT_SCALE));
        layout = BuildLayout.compute(frame.bounds(), scale, Math.max(2.0d, theme.metric(ThemeKeys.SPACING)));
        regions = regionsFor(layout, data, theme);
        Rect bounds = frame.bounds();
        canvas.fillRect(bounds, theme.argb(ThemeKeys.BG_SCREEN));
        canvas.strokeRect(bounds, theme.argb(ThemeKeys.BORDER), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)));
        renderHeader(canvas, layout.tabStrip(), theme, text, scale);
        if (!layout.wide() && state.detailLayer()) {
            // Medium/narrow single-column layouts drill into the page-local detail layer first; Esc goes back.
            renderDetail(canvas, inset(layout.primary(), 4.0d), data, theme, text, scale);
        } else {
            renderPane(canvas, layout.primary(), data, theme, text, scale);
            if (layout.wide()) {
                fillPane(canvas, layout.detail(), theme);
                fillPane(canvas, layout.materials(), theme);
                renderDetail(canvas, inset(layout.detail(), 4.0d), data, theme, text, scale);
                MmGuideView.render(canvas, inset(layout.materials(), 4.0d), data.mmGuide(), state, theme, text);
            } else if (state.tab() == BuildTabs.BUILD) {
                double guideY = layout.primary().y() + Math.max(0.0d, layout.primary().h() * 0.58d);
                Rect guideArea = new Rect(layout.primary().x() + 4.0d, guideY,
                        Math.max(0.0d, layout.primary().w() - 8.0d), Math.max(0.0d, layout.primary().y()
                        + layout.primary().h() - guideY - 4.0d));
                MmGuideView.render(canvas, guideArea, data.mmGuide(), state, theme, text);
            }
        }
        if (actions != null && actions.failed()) {
            BlueprintLibraryView.drawKey(canvas, layout.tabStrip(), layout.tabStrip().y() + 2.0d,
                    actions.failureMessageKey(), theme, text, scale, ThemeKeys.WARN);
        } else if (stateReadOnly) {
            BlueprintLibraryView.drawKey(canvas, layout.tabStrip(), layout.tabStrip().y() + 2.0d,
                    "rts.ui.build.state.outcomeUnknown", theme, text, scale, ThemeKeys.WARN);
        }
    }
    private void renderHeader(Canvas2D canvas, Rect strip, ThemeStyle theme, TextMeasurer text, double scale) {
        canvas.fillRect(strip, theme.argb(ThemeKeys.BG_PANEL));
        double w = strip.w() / BuildTabs.values().length;
        for (int i = 0; i < BuildTabs.values().length; i++) {
            BuildTabs tab = BuildTabs.values()[i];
            Rect cell = new Rect(strip.x() + i * w, strip.y(), w, strip.h());
            if (tab == state.tab()) canvas.fillRect(cell, theme.argb(ThemeKeys.BG_PANEL_ALT));
            BlueprintLibraryView.drawKey(canvas, cell, cell.y() + 2.0d, tab.titleKey, theme, text, scale,
                    tab == state.tab() ? ThemeKeys.ACCENT : ThemeKeys.TEXT);
        }
    }
    private void fillPane(Canvas2D canvas, Rect area, ThemeStyle theme) {
        canvas.fillRect(area, theme.argb(ThemeKeys.BG_PANEL));
        canvas.strokeRect(area, theme.argb(ThemeKeys.BORDER), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)));
    }
    private void renderPane(Canvas2D canvas, Rect area, BuildData data, ThemeStyle theme, TextMeasurer text,
            double scale) {
        Rect inner = inset(area, 4.0d);
        switch (state.tab()) {
            case BLUEPRINTS -> BlueprintLibraryView.render(canvas, inner, data.blueprints(), state, theme, text);
            case PROJECTION -> ProjectionView.render(canvas, inner, data.projections(), state, theme, text);
            case WIRING -> WiringView.render(canvas, inner, data.routings(), state, theme, text);
            case BUILD -> BuildPlanView.render(canvas, inner, data.plans(), state, theme, text);
        }
    }
    private void renderDetail(Canvas2D canvas, Rect area, BuildData data, ThemeStyle theme, TextMeasurer text,
            double scale) {
        switch (state.tab()) {
            case BLUEPRINTS -> BlueprintDetailView.render(canvas, area,
                    BlueprintLibraryView.selected(data.blueprints(), state), state, theme, text);
            case PROJECTION -> ProjectionView.render(canvas, area, data.projections(), state, theme, text);
            case WIRING -> WiringView.render(canvas, area, data.routings(), state, theme, text);
            case BUILD -> DemolishView.render(canvas, area, data.plans(), state, theme, text);
        }
    }
    private List<HitRegion> regionsFor(BuildLayout l, BuildData data, ThemeStyle theme) {
        ArrayList<HitRegion> out = new ArrayList<>();
        double tw = l.tabStrip().w() / BuildTabs.values().length;
        for (int i = 0; i < BuildTabs.values().length; i++) {
            Rect b = new Rect(l.tabStrip().x() + i * tw, l.tabStrip().y(), tw, l.tabStrip().h());
            if (b.w() > 0.0d && b.h() > 0.0d)
                out.add(new HitRegion("build:tab:" + BuildTabs.values()[i].id, b, b, 10.0d, true));
        }
        Rect primary = inset(l.primary(), 4.0d);
        if (state.tab() == BuildTabs.BLUEPRINTS && primary.w() > 0.0d && primary.h() > 0.0d) {
            boolean detailMode = !l.wide() && state.detailLayer();
            if (!detailMode) {
                double rowHeight = rowHeight(theme);
                List<BlueprintLibraryView.Entry> entries = BlueprintLibraryView.filtered(data.blueprints(), state);
                int first = Math.min(state.scroll(), Math.max(0, entries.size() - 1)), shown = 0;
                for (int i = first; i < entries.size() && shown < 96; i++, shown++) {
                    Rect row = new Rect(primary.x(), primary.y() + (i - first) * rowHeight, primary.w(),
                            Math.max(1.0d, rowHeight - 2.0d));
                    if (row.y() + row.h() > primary.y() + primary.h()) break;
                    out.add(new HitRegion("build:blueprint-row:" + entries.get(i).blueprintId(), row, primary, 1.0d, true));
                }
            }
            if (l.wide() || detailMode) {
                Rect actionArea = detailMode ? primary : inset(l.detail(), 4.0d);
                BlueprintLibraryView.Entry selected = BlueprintLibraryView.selected(data.blueprints(), state);
                for (BlueprintDetailView.ActionButton button : BlueprintDetailView.buttons(actionArea,
                        selected, theme)) {
                    if (button.enabled() && button.bounds().w() > 0.0d)
                        out.add(new HitRegion("build:blueprint-action:" + button.action() + ":" + selected.blueprintId(),
                                button.bounds(), actionArea, 2.0d, true));
                }
            }
        }
        return List.copyOf(out);
    }
    private static double rowHeight(ThemeStyle theme) { return Math.max(20.0d, 14.0d * theme.metric(ThemeKeys.FONT_SCALE) + 8.0d); }
    private static Rect inset(Rect r, double p) {
        return new Rect(r.x() + p, r.y() + p, Math.max(0.0d, r.w() - p * 2.0d), Math.max(0.0d, r.h() - p * 2.0d));
    }
    public boolean closeDetail() {
        if (stateReadOnly) return false;
        if (!state.detailLayer()) return false;
        state.setDetailLayer(false); persistState(); return true;
    }
    /**
     * P107/P108 host tick: reconcile command tracking, then consume a P108-confirmed page dialog
     * exactly once (or clear it after cancel). Enter/Esc only resolve the overlay; no command is
     * submitted until this page-owned action consumes the one-shot confirmation.
     */
    public boolean tick(long now) {
        if (context == null || actions == null) return false;
        boolean changed = actions.refresh();
        if (lastConfirmationId.isEmpty()) return changed;
        String dialogId = lastConfirmationId;
        if (context.isDialogConfirmed(dialogId)) {
            lastConfirmationId = "";
            actions.confirm(dialogId);
            return true;
        }
        if (context.isDialogCancelled(dialogId)) {
            actions.cancelConfirmation(dialogId);
            lastConfirmationId = "";
            return true;
        }
        return changed;
    }
    public void scrollBy(int delta) {
        if (stateReadOnly) return;
        state.scrollBy(delta); persistState();
    }
    public void moveSelection(int delta) {
        if (stateReadOnly || delta == 0) return;
        BuildData data = currentData();
        List<BlueprintLibraryView.Entry> entries = BlueprintLibraryView.filtered(data.blueprints(), state);
        if (entries.isEmpty()) return;
        int current = 0;
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).blueprintId().equals(state.selectedBlueprintId())) current = i;
        int next = Math.max(0, Math.min(entries.size() - 1, current + delta));
        state.selectBlueprint(entries.get(next).blueprintId()); persistState();
    }
    public void openSelected() {
        if (stateReadOnly || layout == null || layout.wide()) return;
        state.setDetailLayer(true); persistState();
    }
    public void activate(String regionId) {
        if (regionId == null || context == null || actions == null || stateReadOnly) return;
        if (regionId.startsWith("build:tab:")) {
            state.setTab(BuildTabs.parse(regionId.substring("build:tab:".length())));
            state.setDetailLayer(false);
            persistState(); return;
        }
        if (regionId.startsWith("build:blueprint-row:")) {
            state.selectBlueprint(regionId.substring("build:blueprint-row:".length()));
            if (layout != null && !layout.wide()) state.setDetailLayer(true);
            persistState(); return;
        }
        if (regionId.startsWith("build:blueprint-action:")) {
            String rest = regionId.substring("build:blueprint-action:".length());
            int split = rest.indexOf(':');
            if (split <= 0) return;
            String action = rest.substring(0, split), id = rest.substring(split + 1);
            switch (action) {
                case "select" -> { actions.blueprintSelect(id); state.selectBlueprint(id); persistState(); }
                case "capture" -> actions.blueprintCapture(id);
                case "delete" -> {
                    String dialog = actions.requestBlueprintDelete(id);
                    if (dialog != null) lastConfirmationId = dialog;
                }
                default -> { }
            }
        }
    }
}
