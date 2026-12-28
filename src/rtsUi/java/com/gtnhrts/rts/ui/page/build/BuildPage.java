package com.gtnhrts.rts.ui.page.build;

import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Read-only build projections. Local navigation never issues an operation on a world or asset. */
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
    @FunctionalInterface public interface BuildSource {
        BuildData read();
        default boolean previewEnabled() { return false; }
    }
    public static final BuildSource EMPTY_SOURCE = BuildData::empty;
    private final BuildSource source;
    private final boolean blueprintCommands;
    private CommanderPageContext context;
    private BuildViewState state = new BuildViewState();
    private BuildActions actions;
    private BuildInputConsumer input;
    private BuildLayout layout;
    private List<HitRegion> regions = List.of();
    private String lastConfirmationId = "", renderFailureCode = "";
    private boolean stateReadOnly;
    private int materialScroll;

    public BuildPage() { this(EMPTY_SOURCE); }
    public BuildPage(BuildSource source) { this(source, true); }
    public BuildPage(BuildSource source, boolean blueprintCommands) {
        this.source = source == null ? EMPTY_SOURCE : source;
        this.blueprintCommands = blueprintCommands;
    }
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
        lastConfirmationId = ""; renderFailureCode = ""; regions = List.of(); materialScroll = 0;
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
        if (actions != null) actions.refresh();
        BuildData data = currentData();
        ThemeStyle theme = frame.theme();
        double scale = Math.max(.5, theme.metric(FONT_SCALE));
        layout = BuildLayout.compute(frame.bounds(), scale, theme.metric(SPACING));
        regions = List.of();
        if (frame.bounds().w() < 160 || layout.primary().h() < 64) return;
        ArrayList<HitRegion> hits = new ArrayList<>();
        String status = stateReadOnly ? "rts.ui.build.state.outcomeUnknown" : actions != null && actions.failed()
                ? actions.failureMessageKey() : renderFailureCode;
        Rect strip = layout.tabStrip();
        double width = Math.min(900, strip.w() * (status.isEmpty() ? 1 : .72));
        canvas.fillRoundRect(new Rect(strip.x(), strip.y(), width, strip.h()), theme.argb(BG_PANEL), 8);
        double step = Math.floor(width / BuildTabs.values().length);
        for (BuildTabs tab : BuildTabs.values()) {
            Rect cell = new Rect(strip.x() + step * tab.ordinal() + 2, strip.y() + 2, step - 4, strip.h() - 4);
            boolean selected = state.tab() == tab;
            if (selected) canvas.fillRoundRect(cell, theme.argb(BG_PANEL_ALT), 5);
            canvas.drawText(tab.titleKey, cell, TextStyle.of(scale, theme.argb(selected ? ACCENT : TEXT_MUTED), false, TextAlign.CENTER));
            hits.add(new HitRegion("build:tab:" + tab.id, cell, strip, 10, true));
        }
        if (!status.isEmpty()) canvas.drawText(status, new Rect(strip.x() + width, strip.y(), strip.w() - width, strip.h()),
                TextStyle.of(scale, theme.argb(WARN), false, TextAlign.RIGHT));
        boolean columns = layout.wide() && (state.tab() == BuildTabs.BLUEPRINTS || state.tab() == BuildTabs.BUILD);
        Rect card = columns ? layout.primary() : new Rect(frame.bounds().x(), layout.primary().y(), frame.bounds().w(), layout.primary().h());
        Rect primary = surface(canvas, card, theme);
        switch (state.tab()) {
            case BLUEPRINTS -> {
                if (columns || !state.detailLayer()) {
                    BlueprintLibraryView.render(canvas, primary, data.blueprints(), state, theme, hits, blueprintCommands);
                }
                if (columns || state.detailLayer()) {
                    Rect detail = columns ? surface(canvas, layout.detail(), theme) : primary;
                    if (!columns) {
                        Rect back = new Rect(detail.x(), detail.y(), Math.min(108, detail.w()), 20);
                        canvas.fillRoundRect(back, theme.argb(BG_PANEL_ALT), 5);
                        canvas.drawText("rts.ui.build.back", back, TextStyle.of(scale, theme.argb(ACCENT), false, TextAlign.CENTER));
                        hits.add(new HitRegion("build:back", back, detail, 2, true));
                        detail = below(detail, 24);
                    }
                    BlueprintDetailView.render(canvas, detail, BlueprintLibraryView.selected(data.blueprints(), state),
                            theme, frame.text(), hits, blueprintCommands && !stateReadOnly, source.previewEnabled() && !stateReadOnly);
                }
            }
            case PROJECTION -> {
                if (source.previewEnabled()) {
                    ProjectionView.renderPreview(canvas, primary, data.projections(), theme, frame.text(), hits,
                            materialScroll, stateReadOnly);
                } else {
                    Rect body = tools(canvas, primary, theme, "start", "ae", "multiblock", "rotate", "clearProjection");
                    if (data.projections().isEmpty()) empty(canvas, body, theme, "PROJECTION", "projection");
                    else ProjectionView.render(canvas, body, data.projections(), state, theme, frame.text());
                }
            }
            case DEMOLITION -> {
                Rect body = tools(canvas, primary, theme, "startDemo", "target", "break", "clearDemo");
                body = tools(canvas, body, theme, "cornerA", "cornerB", "box");
                if (data.plans().isEmpty()) empty(canvas, body, theme, "TOOLBOX", "demolition");
                else DemolishView.render(canvas, body, data.plans(), state, theme, frame.text());
            }
            case NAVIGATION -> {
                Rect body = tools(canvas, primary, theme, "position", "coordinates", "go");
                body = tools(canvas, body, theme, "pathPlace", "pathBreak", "structure");
                if (body.h() >= 50) {
                    double y = body.y() + body.h() - 50;
                    canvas.drawText("rts.ui.build.tool.wrench", new Rect(body.x(), y, body.w(), 20),
                            TextStyle.of(scale, theme.argb(TEXT_MUTED), false, TextAlign.LEFT));
                    tools(canvas, new Rect(body.x(), y + 20, body.w(), 30), theme, "north", "south", "east", "west", "up", "down");
                    empty(canvas, new Rect(body.x(), body.y(), body.w(), body.h() - 50), theme, "WORLD", "navigation");
                }
            }
            case WIRING -> {
                Rect body = tools(canvas, primary, theme, "previewWire", "applyWire");
                if (data.routings().isEmpty()) empty(canvas, body, theme, "LINES", "wire");
                else WiringView.render(canvas, body, data.routings(), state, theme, frame.text());
            }
            case BUILD -> {
                Rect body = tools(canvas, primary, theme, "create", "repair");
                double plansH = columns ? body.h() : Math.floor(body.h() * .58);
                Rect plans = new Rect(body.x(), body.y(), body.w(), plansH);
                if (data.plans().isEmpty()) empty(canvas, plans, theme, "TASK", "build");
                else BuildPlanView.render(canvas, plans, data.plans(), state, theme, frame.text());
                if (columns) DemolishView.render(canvas, surface(canvas, layout.detail(), theme), data.plans(), state, theme, frame.text());
                else MmGuideView.render(canvas, below(body, plansH), data.mmGuide(), state, theme, frame.text());
            }
        }
        if (columns) MmGuideView.render(canvas, surface(canvas, layout.materials(), theme), data.mmGuide(), state, theme, frame.text());
        regions = List.copyOf(hits);
    }
    private static Rect surface(Canvas2D canvas, Rect card, ThemeStyle theme) {
        canvas.fillRoundRect(card, theme.argb(BG_PANEL), 8);
        return new Rect(card.x() + 8, card.y() + 8, card.w() - 16, card.h() - 16);
    }
    private static Rect below(Rect r, double offset) {
        return new Rect(r.x(), r.y() + offset, r.w(), Math.max(0, r.h() - offset));
    }
    /** The original tool groups remain browsable, but have no command or hit region. */
    private static Rect tools(Canvas2D c, Rect r, ThemeStyle t, String... keys) {
        int columns = r.w() < 550 && keys.length > 3 && keys.length < 6 ? (keys.length + 1) / 2 : keys.length;
        int rows = (keys.length + columns - 1) / columns;
        double pitch = Math.min(30, r.h() / rows);
        if (pitch < 16) return r;
        double width = r.w() / columns;
        for (int i = 0; i < keys.length; i++) {
            Rect button = new Rect(r.x() + width * (i % columns), r.y() + pitch * (i / columns), width - 4, pitch - 4);
            c.fillRoundRect(button, t.argb(BG_PANEL_ALT), 5);
            c.drawText("rts.ui.build.tool." + keys[i], button, TextStyle.of(t.metric(FONT_SCALE), t.argb(TEXT_MUTED), false, TextAlign.CENTER));
        }
        return below(r, rows * pitch);
    }
    private static void empty(Canvas2D c, Rect r, ThemeStyle t, String icon, String key) {
        if (r.h() < 16) return;
        double mid = r.y() + r.h() / 2;
        if (r.h() >= 72) c.drawIcon(icon, new Rect(r.x() + r.w() / 2 - 12, mid - 32, 24, 24), t.argb(TEXT_MUTED));
        c.drawText("rts.ui.build.empty." + key, new Rect(r.x(), mid - 8, r.w(), 16),
                TextStyle.of(t.metric(FONT_SCALE), t.argb(TEXT_MUTED), false, TextAlign.CENTER));
    }
    public boolean closeDetail() {
        if (stateReadOnly || !state.detailLayer()) return false;
        state.setDetailLayer(false); persistState(); return true;
    }
    @Override public boolean tick(long now) {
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
        if (!stateReadOnly && state.tab() == BuildTabs.PROJECTION && source.previewEnabled()) {
            var projections = currentData().projections();
            if (!projections.isEmpty()) materialScroll = Math.max(0,
                    Math.min(projections.get(0).materials().size() - 1, materialScroll + delta));
            return;
        }
        if (stateReadOnly || state.tab() != BuildTabs.BLUEPRINTS) return;
        state.scrollBy(delta); persistState();
    }
    public void moveSelection(int delta) {
        if (stateReadOnly || delta == 0 || state.tab() != BuildTabs.BLUEPRINTS) return;
        BuildData data = currentData();
        List<BlueprintLibraryView.Entry> entries = BlueprintLibraryView.filtered(data.blueprints(), state);
        if (entries.isEmpty()) return;
        int current = 0;
        for (int i = 0; i < entries.size(); i++) if (entries.get(i).blueprintId().equals(state.selectedBlueprintId())) current = i;
        int next = Math.max(0, Math.min(entries.size() - 1, current + delta));
        state.selectBlueprint(entries.get(next).blueprintId()); persistState();
    }
    public void openSelected() {
        if (stateReadOnly || layout == null || layout.wide() || state.tab() != BuildTabs.BLUEPRINTS) return;
        state.setDetailLayer(true); persistState();
    }
    public void activate(String regionId) {
        if (regionId == null || context == null || actions == null || stateReadOnly) return;
        if (regionId.equals("build:back")) { closeDetail(); return; }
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
        if (source.previewEnabled() && regionId.startsWith("build:preview:")) {
            BuildData data = currentData();
            if (state.tab() == BuildTabs.BLUEPRINTS) {
                var selected = BlueprintLibraryView.selected(data.blueprints(), state);
                if (selected == null || selected.empty() || !regionId.equals("build:preview:start:" + selected.blueprintId())) return;
                var result = actions.projectStart(selected.blueprintId(), "", "crosshair");
                if (result != null && result.ok() && !result.pending()) {
                    materialScroll = 0;
                    state.setTab(BuildTabs.PROJECTION);
                    state.setDetailLayer(false);
                    persistState();
                }
            } else if (state.tab() == BuildTabs.PROJECTION && !data.projections().isEmpty()) {
                var active = data.projections().get(0);
                if (regionId.equals("build:preview:stop:" + active.projectionId())) actions.projectStop(active.projectionId());
                if (regionId.equals("build:preview:rotate:" + active.projectionId()))
                    actions.projectStart(active.blueprintId(), active.projectionId(), "rotate");
            }
            return;
        }
        if (blueprintCommands && regionId.startsWith("build:blueprint-action:")) {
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
