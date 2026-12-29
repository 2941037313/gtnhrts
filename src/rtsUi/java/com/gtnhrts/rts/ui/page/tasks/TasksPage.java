package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.commander.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/**
 * The existing {@code tasks} CommanderPage with four in-page tabs. Read-only data enters through
 * an explicit TasksReadOnlySource port (P026/P023/P024 typed views are not present as snapshot
 * sections yet); only UiCommand/confirm/overlay calls leave through CommanderPageContext.
 */
public final class TasksPage implements CommanderPage {
    public static final PageId PAGE = new PageId("tasks");
    public static final String DRAFT_FIELD = "tasks.view";
    public record TasksData(List<TaskView> tasks, List<QueueSnapshot> queues, List<TaskDiagnosticReport> reports,
            List<DiagnosticView> diagnostics, Step1OrderQueue orders) {
        public TasksData {
            tasks = List.copyOf(Objects.requireNonNull(tasks, "tasks"));
            queues = List.copyOf(Objects.requireNonNull(queues, "queues"));
            reports = List.copyOf(Objects.requireNonNull(reports, "reports"));
            diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
            orders = orders == null ? Step1OrderQueue.empty() : orders;
        }
        public TasksData(List<TaskView> tasks, List<QueueSnapshot> queues, List<TaskDiagnosticReport> reports,
                List<DiagnosticView> diagnostics) {
            this(tasks, queues, reports, diagnostics, Step1OrderQueue.empty());
        }
        public static TasksData empty() { return new TasksData(List.of(), List.of(), List.of(), List.of(), Step1OrderQueue.empty()); }
    }
    @FunctionalInterface public interface TasksReadOnlySource { TasksData read(); }
    public static final TasksReadOnlySource EMPTY_SOURCE = TasksData::empty;
    private final TasksReadOnlySource source;
    private Runnable openPatterns, openSearch;
    public void recipeShortcuts(Runnable patterns, Runnable search) {
        openPatterns = Objects.requireNonNull(patterns);
        openSearch = Objects.requireNonNull(search);
    }
    private final boolean locateAvailable;
    private CommanderPageContext context;
    private TasksViewState state = TasksViewState.restore("");
    private TasksActions actions;
    private TasksInputConsumer input;
    private TasksLayout layout;
    private List<HitRegion> regions = List.of();
    private String lastConfirmationId = "", renderFailureCode = "";
    private boolean stateReadOnly;
    public TasksPage() { this(EMPTY_SOURCE); }
    public TasksPage(TasksReadOnlySource source) { this(source, true); }
    public TasksPage(TasksReadOnlySource source, boolean locateAvailable) {
        this.source = source == null ? EMPTY_SOURCE : source;
        this.locateAvailable = locateAvailable;
    }
    boolean locateAvailable() { return locateAvailable; }
    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return "rts.ui.tasks.title"; }
    @Override public int order() { return 0; }
    @Override public void attach(CommanderPageContext context) {
        this.context = Objects.requireNonNull(context, "context");
        try {
            state = context.draft(DRAFT_FIELD).map(d -> TasksViewState.restore(d.content())).orElseGet(() -> TasksViewState.restore(""));
        } catch (RuntimeException failure) { state = TasksViewState.restore("corrupt"); }
        stateReadOnly = state.corrupted();
        actions = new TasksActions(this, context);
        input = new TasksInputConsumer(this);
        lastConfirmationId = ""; regions = List.of();
    }
    @Override public void dispose() {
        if (input != null) input.reset();
        if (actions != null) actions.resetTransient();
        context = null; layout = null; regions = List.of();
    }
    public TasksData currentData() {
        TasksData data = source.read();
        return data == null ? TasksData.empty() : data;
    }
    public Step1OrderQueue orderQueue() { return currentData().orders(); }
    public TasksViewState viewState() { return state; }
    public TasksActions actions() { return actions; }
    public TasksLayout lastLayout() { return layout; }
    public List<HitRegion> hitRegions() { return regions; }
    public String lastConfirmationId() { return lastConfirmationId; }
    @Override public boolean tick(long now) {
        if (context != null && !lastConfirmationId.isEmpty()) {
            String id = lastConfirmationId;
            if (context.isDialogConfirmed(id)) {
                lastConfirmationId = "";
                actions.confirm(id);
                return true;
            }
            if (context.isDialogCancelled(id)) {
                lastConfirmationId = "";
                actions.dismiss(id);
                return true;
            }
        }
        return now % 10 == 0;
    }
    public String renderFailureCode() { return renderFailureCode; }
    public boolean stateReadOnly() { return stateReadOnly; }
    public void applyFilter(String key, String value) { if (stateReadOnly) return; state.setFilter(key, value); state.setTaskScroll(0); state.setDiagnosticScroll(0); persistState(); }
    public void selectTask(TaskId id) { if (stateReadOnly || id == null) return; state.selectTask(id.canonical()); persistState(); }
    public void selectDiagnostic(String id) { if (stateReadOnly) return; state.selectDiagnostic(id == null ? "" : id); persistState(); }
    public void persistState() {
        if (context == null || stateReadOnly) return;
        try { context.editDraft(DRAFT_FIELD, state.serialize(), 0L); }
        catch (RuntimeException failure) { renderFailureCode = "RTS-UI-004"; }
    }
    @Override public InputConsumer input() { return input; }
    @Override public void render(Canvas2D canvas, PageFrame frame) {
        Objects.requireNonNull(canvas, "canvas"); Objects.requireNonNull(frame, "frame");
        if (actions != null) actions.refresh();
        TasksData data = currentData();
        ThemeStyle theme = frame.theme(); TextMeasurer text = frame.text();
        double scale = theme.metric(ThemeKeys.FONT_SCALE);
        layout = TasksLayout.compute(frame.bounds(), state, scale);
        List<HitRegion> out = new ArrayList<>();
        regions = List.of();
        if (frame.bounds().w() < 120 || frame.bounds().h() < 90) return;
        String status = stateReadOnly ? "RTS-UI-004" : actions != null && actions.failed() ? actions.failureMessageKey()
                : actions != null && actions.pendingCount() > 0 ? "rts.ui.tasks.state.pending" : "";
        renderTabs(canvas, layout.tabStrip(), theme, status, out, !data.queues().isEmpty());
        if (layout.primary().w() > 0) {
            canvas.fillRoundRect(layout.primary(), theme.argb(ThemeKeys.BG_PANEL), 8);
            Rect inner = inset(layout.primary(), 8);
            switch (state.tab()) {
                case TASKS -> TasksListView.render(canvas, inner, data, state, theme, out, openPatterns != null);
                case QUEUE -> {
                    TasksQueueView.render(canvas, inner, data, state, theme, text);
                    addPrimaryRegions(out, inner, data, theme);
                }
                case OVERVIEW -> TasksOverviewView.render(canvas, inner, data, state, theme, text);
                case DIAGNOSTICS -> {
                    DiagnosticsCenterView.render(canvas, inner, data, state, theme, text);
                    addPrimaryRegions(out, inner, data, theme);
                }
            }
        }
        if (layout.detailVisible()) {
            canvas.fillRoundRect(layout.detail(), theme.argb(ThemeKeys.BG_PANEL), 8);
            Rect inner = inset(layout.detail(), 8);
            if (layout.narrow()) {
                Rect back = new Rect(inner.x(), inner.y(), Math.min(96, inner.w()), 20);
                TasksListView.button(canvas, theme, back, "rts.ui.tasks.back", true);
                out.add(new HitRegion("tasks:back", back, inner, 2, true));
                inner = new Rect(inner.x(), inner.y() + 24, inner.w(), Math.max(0, inner.h() - 24));
            }
            if (state.tab() == TasksTabs.DIAGNOSTICS) DiagnosticsDetailView.render(canvas, inner, data, state, theme, text, actions);
            else if (state.tab() == TasksTabs.TASKS && state.selectedTaskId().isEmpty() && !layout.narrow()) {
                TasksListView.recent(canvas, inner, data, theme, out);
            } else TasksDetailView.render(canvas, inner, data, state, theme, actions, locateAvailable);
            addDetailRegions(out, inner, data, theme);
        }
        regions = List.copyOf(out);
    }
    private static Rect inset(Rect r, double p) { return new Rect(r.x() + p, r.y() + p, Math.max(0.0d, r.w() - p * 2.0d), Math.max(0.0d, r.h() - p * 2.0d)); }
    private static Rect rowRect(Rect area, int index, int first, double rh) { return new Rect(area.x(), area.y() + (index - first) * rh, area.w(), Math.max(1.0d, rh - 2.0d)); }
    private void renderTabs(Canvas2D canvas, Rect strip, ThemeStyle theme, String status, List<HitRegion> out, boolean groups) {
        boolean history = state.tab() == TasksTabs.TASKS && TasksListView.history(state);
        double width = Math.min(650, strip.w() * (status.isEmpty() ? 1 : .72));
        canvas.fillRoundRect(new Rect(strip.x(), strip.y(), width, strip.h()), theme.argb(ThemeKeys.BG_PANEL), 8);
        double tw = Math.floor(width / 5);
        for (int i = 0; i < 5; i++) {
            TasksTabs tab = TasksTabs.values()[Math.max(0, i - 1)];
            Rect b = new Rect(strip.x() + i * tw + 2, strip.y() + 2, tw - 4, strip.h() - 4);
            boolean selected = i == 1 ? history : !history && state.tab() == tab;
            boolean disabled = tab == TasksTabs.QUEUE && !groups;
            String key = i == 1 ? "rts.ui.tasks.history" : disabled
                    ? "rts.ui.tasks.groupsUnavailable" : tab.labelKey;
            TasksListView.button(canvas, theme, b, key, selected);
            if (disabled) continue;
            out.add(new HitRegion(i == 1 ? "tasks:filter:HISTORY" : "tasks:tab:" + tab.id, b, b, 10, true));
        }
        if (!status.isEmpty()) canvas.drawText(status, new Rect(strip.x() + width, strip.y(), strip.w() - width, strip.h()),
                TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.WARN), false, TextAlign.RIGHT));
    }
    private void addPrimaryRegions(List<HitRegion> out, Rect area, TasksData data, ThemeStyle theme) {
        if (area.w() <= 0.0d || area.h() <= 0.0d) return;
        double rh = TasksListView.rowHeight(theme);
        if (state.tab() == TasksTabs.QUEUE) {
            int cap = TasksListView.visibleRows(area, theme), first = Math.max(0, state.queueScroll()), rowIndex = 0, shown = 0;
            if (TasksQueueView.bannerRows(data) > 0) {
                if (rowIndex >= first && shown < cap) shown++;
                rowIndex++;
            }
            for (QueueSnapshot queue : data.queues()) {
                if (rowIndex++ >= first) { if (shown >= cap) break; shown++; }
                for (TaskView task : queue.members()) {
                    if (rowIndex++ < first) continue;
                    if (shown >= cap) break;
                    Rect r = rowRect(area, rowIndex - 1, first, rh);
                    out.add(new HitRegion("tasks:queue-row:" + task.id().canonical(), r, area, 1.0d, true));
                    shown++;
                }
            }
        } else if (state.tab() == TasksTabs.DIAGNOSTICS) {
            List<DiagnosticView> views = DiagnosticsCenterView.filtered(data, state);
            double drh = Math.max(24.0d, 13.0d * theme.metric(ThemeKeys.FONT_SCALE) + 9.0d);
            int cap = Math.max(1, (int) Math.floor(area.h() / drh)), first = Math.max(0, Math.min(state.diagnosticScroll(), Math.max(0, views.size() - 1)));
            for (int i = first; i < Math.min(views.size(), first + cap); i++) {
                Rect r = rowRect(area, i, first, drh);
                out.add(new HitRegion("tasks:diag-row:" + views.get(i).id(), r, area, 1.0d, true));
            }
        }
    }
    private void addDetailRegions(List<HitRegion> out, Rect area, TasksData data, ThemeStyle theme) {
        if (area.w() <= 0.0d || area.h() <= 0.0d || stateReadOnly) return;
        if (state.tab() == TasksTabs.DIAGNOSTICS) {
            Optional<DiagnosticView> view = DiagnosticsCenterView.selected(data, state);
            if (view.isPresent()) for (DiagnosticsDetailView.Button b : DiagnosticsDetailView.buttons(area, view.get(), theme, actions))
                if (b.enabled()) out.add(new HitRegion("tasks:diag-button:" + b.kind() + ":" + b.key(), b.bounds(), area, 2.0d, true));
        } else {
            TaskView task = null;
            for (TaskView t : data.tasks()) if (t.id().canonical().equals(state.selectedTaskId())) task = t;
            if (task != null) for (TasksDetailView.ActionButton b : TasksDetailView.buttons(area, task,
                    data.orders().find(task.id().canonical()).orElse(null), actions, locateAvailable))
                if (b.enabled()) out.add(new HitRegion("tasks:action:" + b.action() + ":" + task.id().canonical(), b.bounds(), area, 2.0d, true));
        }
    }
    /** Input region dispatch used by TasksInputConsumer; all effects are local selection or UiCommand submit. */
    public void activate(String regionId) {
        if (regionId == null || context == null || actions == null || stateReadOnly) return;
        if (regionId.equals("tasks:back")) { closeDetail(); return; }
        if (regionId.equals("tasks:patterns") && openPatterns != null) { openPatterns.run(); return; }
        if (regionId.equals("tasks:quick") && openSearch != null) { openSearch.run(); return; }
        if (regionId.startsWith("tasks:filter:")) {
            state.setTab(TasksTabs.TASKS);
            state.selectTask("");
            state.clearFilters();
            applyFilter("status", regionId.substring("tasks:filter:".length()));
            return;
        }
        if (regionId.startsWith("tasks:tab:")) {
            TasksTabs target = TasksTabs.parse(regionId.substring("tasks:tab:".length()));
            if (target == TasksTabs.TASKS && TasksListView.history(state)) {
                state.setFilter("status", ""); state.selectTask(""); state.setTaskScroll(0);
            }
            state.setTab(target);
            persistState(); return;
        }
        if (regionId.startsWith("tasks:row:")) {
            state.selectTask(regionId.substring("tasks:row:".length())); state.setTab(TasksTabs.TASKS);
            if (layout != null && layout.narrow()) state.setDetailOpen(true);
            persistState(); return;
        }
        if (regionId.startsWith("tasks:queue-row:")) {
            state.selectTask(regionId.substring("tasks:queue-row:".length())); state.setTab(TasksTabs.QUEUE);
            if (layout != null && layout.narrow()) state.setDetailOpen(true);
            persistState(); return;
        }
        if (regionId.startsWith("tasks:diag-row:")) {
            state.selectDiagnostic(regionId.substring("tasks:diag-row:".length())); state.setTab(TasksTabs.DIAGNOSTICS);
            if (layout != null && layout.narrow()) state.setDiagnosticDetailOpen(true);
            persistState(); return;
        }
        if (regionId.startsWith("tasks:action:")) {
            String rest = regionId.substring("tasks:action:".length());
            int split = rest.indexOf(':');
            if (split <= 0) return;
            String action = rest.substring(0, split);
            TaskId id;
            try { id = TaskId.parse(rest.substring(split + 1)); } catch (RuntimeException invalid) { return; }
            switch (action) {
                case "pause" -> actions.pause(id); case "resume" -> actions.resume(id);
                case "cancel" -> { String dialog = actions.requestCancel(id); if (dialog != null) lastConfirmationId = dialog; }
                case "locate" -> { if (locateAvailable) actions.locate(id); }
                default -> { }
            }
            return;
        }
        if (regionId.startsWith("tasks:diag-button:")) {
            String rest = regionId.substring("tasks:diag-button:".length());
            int split = rest.indexOf(':');
            if (split <= 0) return;
            String kind = rest.substring(0, split), key = rest.substring(split + 1);
            Optional<DiagnosticView> selected = DiagnosticsCenterView.selected(currentData(), state);
            if (selected.isEmpty()) return;
            DiagnosticView view = selected.get();
            if ("export".equals(kind)) actions.exportDiagnostics(view);
            else if ("action".equals(kind)) {
                for (DiagnosticAction action : view.actions()) if (action.id().equals(key)) {
                    String dialog = actions.diagnosticAction(view, action);
                    if (dialog != null) lastConfirmationId = dialog;
                    break;
                }
            }
            return;
        }
    }
    public void scrollBy(int direction) {
        if (stateReadOnly) return;
        int delta = direction >= 0 ? 1 : -1;
        if (state.tab() == TasksTabs.DIAGNOSTICS) state.setDiagnosticScroll(state.diagnosticScroll() + delta * 5);
        else if (state.tab() == TasksTabs.QUEUE) state.setQueueScroll(state.queueScroll() + delta * 5);
        else state.setTaskScroll(state.taskScroll() + delta * 5);
        persistState();
    }
    public void moveSelection(int direction) {
        if (stateReadOnly) return;
        TasksData data = currentData();
        int delta = direction < 0 ? -1 : 1;
        if (state.tab() == TasksTabs.DIAGNOSTICS) {
            List<DiagnosticView> views = DiagnosticsCenterView.filtered(data, state);
            if (views.isEmpty()) return;
            int idx = 0;
            for (int i = 0; i < views.size(); i++) if (views.get(i).id().equals(state.selectedDiagnosticId())) idx = i;
            idx = Math.max(0, Math.min(views.size() - 1, idx + delta));
            state.selectDiagnostic(views.get(idx).id()); persistState(); return;
        }
        List<TaskView> tasks = state.tab() == TasksTabs.QUEUE ? queueTasks(data) : TasksListView.filtered(data, state);
        if (tasks.isEmpty()) return;
        int idx = 0;
        for (int i = 0; i < tasks.size(); i++) if (tasks.get(i).id().canonical().equals(state.selectedTaskId())) idx = i;
        idx = Math.max(0, Math.min(tasks.size() - 1, idx + delta));
        state.selectTask(tasks.get(idx).id().canonical());
        if (state.tab() == TasksTabs.TASKS) state.setTaskScroll(idx);
        else if (state.tab() == TasksTabs.QUEUE) state.setQueueScroll(idx);
        persistState();
    }
    private static List<TaskView> queueTasks(TasksData data) {
        List<TaskView> out = new ArrayList<>();
        for (QueueSnapshot q : data.queues()) out.addAll(q.members());
        return out;
    }
    public void openSelected() {
        if (stateReadOnly) return;
        if (state.tab() == TasksTabs.DIAGNOSTICS && !state.selectedDiagnosticId().isEmpty()) { state.setDiagnosticDetailOpen(true); persistState(); }
        else if (!state.selectedTaskId().isEmpty()) { state.setDetailOpen(true); persistState(); }
    }
    public boolean closeDetail() {
        if (stateReadOnly) return false;
        if (state.diagnosticDetailOpen()) { state.setDiagnosticDetailOpen(false); persistState(); return true; }
        if (state.detailOpen()) { state.setDetailOpen(false); persistState(); return true; }
        return false;
    }
}
