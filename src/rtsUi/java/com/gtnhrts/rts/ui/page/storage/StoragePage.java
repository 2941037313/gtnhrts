package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.DraftStore;
import com.gtnhrts.rts.ui.core.runtime.PageState;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * P111 storage page: only a P108 CommanderPage contribution. It draws read-only neutral views and
 * submits whitelisted UiCommands through CommanderPageContext; never touches storage, policy,
 * queue, line or world implementations.
 */
public final class StoragePage implements CommanderPage {
    public static final PageId PAGE = new PageId("storage");
    public static final String TITLE_KEY = "rts.ui.storage.title";
    public static final int ORDER = 31;
    public static final String PERM_WORKSPACE_MANAGE = "storage.workspace.manage";
    public static final String PERM_REGION_MANAGE = "storage.region.manage";
    public static final String PERM_LIST_MANAGE = "storage.list.manage";
    public static final String PERM_PERMISSION_MANAGE = "storage.permission.manage";
    public static final String PERM_LINE_MANAGE = "storage.line.manage";

    private final StorageViewState state;
    private final StorageActions actions;
    private final StorageCatalogView catalogView;
    private final StorageWorkspaceView workspaceView;
    private final StoragePermissionView permissionView;
    private final StoragePolicyView policyView;
    private final StorageRegionView regionView;
    private final StorageLineView lineView;
    private final StorageInputConsumer inputConsumer;
    private final LongSupplier tick;
    private CommanderPageContext context;
    private StorageActions.Outcome lastOutcome;
    private Rect tabs;
    private StorageBrowser browser;
    private final Step1StockPanel stockPanel;

    boolean catalogOnly() { return browser != null; }

    boolean clickBrowser(int x, int y) {
        if (stockPanel != null) stockPanel.blur();
        return browser != null && browser.click(x, y);
    }

    boolean clickTab(int x, int y) {
        if (tabs == null || x < tabs.x() || x >= tabs.x() + tabs.w() || y < tabs.y() || y >= tabs.y() + tabs.h()) return false;
        inputConsumer.blur();
        selectTab(StorageTabs.values()[(int) ((x - tabs.x()) * StorageTabs.values().length / tabs.w())]);
        return true;
    }

    public StoragePage() {
        this(emptyCatalog());
    }

    public StoragePage(StorageCatalogView catalog) {
        this(catalog, null);
    }

    /**
     * Step-1 catalog wiring: the real storage catalog plus the stock/check/fetch/deposit panel.
     * The existing management/policy page remains untouched when no panel is supplied.
     */
    public StoragePage(StorageCatalogView catalog, Step1StockPanel stockPanel) {
        this(new StorageViewState(), new StorageActions(command -> null, EMPTY_CONFIRM),
                catalog, emptyWorkspaces(), emptyPermissions(), emptyPolicy(), emptyRegions(), emptyLines(),
                () -> 0L, stockPanel);
        browser = new StorageBrowser(this);
    }

    public StoragePage(StorageViewState state, StorageActions actions, StorageCatalogView catalogView,
            StorageWorkspaceView workspaceView, StoragePermissionView permissionView, StoragePolicyView policyView,
            StorageRegionView regionView, StorageLineView lineView) {
        this(state, actions, catalogView, workspaceView, permissionView, policyView, regionView, lineView,
                state == null ? () -> 0L : state::lastTick);
    }

    public StoragePage(StorageViewState state, StorageActions actions, StorageCatalogView catalogView,
            StorageWorkspaceView workspaceView, StoragePermissionView permissionView, StoragePolicyView policyView,
            StorageRegionView regionView, StorageLineView lineView, LongSupplier tick) {
        this(state, actions, catalogView, workspaceView, permissionView, policyView, regionView, lineView,
                tick, null);
    }

    public StoragePage(StorageViewState state, StorageActions actions, StorageCatalogView catalogView,
            StorageWorkspaceView workspaceView, StoragePermissionView permissionView, StoragePolicyView policyView,
            StorageRegionView regionView, StorageLineView lineView, LongSupplier tick, Step1StockPanel stockPanel) {
        this.state = Objects.requireNonNull(state, "state");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.catalogView = Objects.requireNonNull(catalogView, "catalogView");
        this.workspaceView = Objects.requireNonNull(workspaceView, "workspaceView");
        this.permissionView = Objects.requireNonNull(permissionView, "permissionView");
        this.policyView = Objects.requireNonNull(policyView, "policyView");
        this.regionView = Objects.requireNonNull(regionView, "regionView");
        this.lineView = Objects.requireNonNull(lineView, "lineView");
        this.tick = Objects.requireNonNull(tick, "tick");
        this.stockPanel = stockPanel;
        this.inputConsumer = new StorageInputConsumer(this);
    }

    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return TITLE_KEY; }
    @Override public int order() { return ORDER; }

    @Override
    public void attach(CommanderPageContext next) {
        context = Objects.requireNonNull(next, "context");
        state.attach(new ContextStatePort(next, state));
        if (catalogOnly()) state.setTab(StorageTabs.CATALOG);
        actions.bind(next::submit, new StorageActions.ConfirmSink() {
            @Override public String requestConfirm(CommanderDialogs.ConfirmRequest request) {
                return next.confirm(request);
            }
            @Override public Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) {
                return next.takeConfirmed(dialogId);
            }
        });
        if (stockPanel != null) stockPanel.attach(next::submit);
        refresh();
    }

    public StorageViewState state() { return state; }
    public StorageActions actions() { return actions; }
    public StorageCatalogView catalogView() { return catalogView; }
    public StorageWorkspaceView workspaceView() { return workspaceView; }
    public StoragePermissionView permissionView() { return permissionView; }
    public StoragePolicyView policyView() { return policyView; }
    public StorageRegionView regionView() { return regionView; }
    public StorageLineView lineView() { return lineView; }
    public StorageInputConsumer inputConsumer() { return inputConsumer; }
    public Step1StockPanel stockPanel() { return stockPanel; }
    @Override public StorageInputConsumer input() { return inputConsumer; }
    public StorageActions.Outcome lastOutcome() { return lastOutcome; }

    /** Read-only refresh of all neutral views; validates selections against the latest rows. */
    public void refresh() {
        catalogView.refresh();
        workspaceView.refresh();
        permissionView.refresh();
        policyView.refresh();
        regionView.refresh();
        lineView.refresh();
        String revision = "";
        for (String candidate : List.of(catalogView.revision(), workspaceView.snapshot().revision(),
                permissionView.snapshot().revision(), policyView.snapshot().revision(),
                regionView.snapshot().revision(), lineView.snapshot().revision()))
            if (candidate != null && !candidate.isBlank() && candidate.compareTo(revision) > 0) revision = candidate;
        if (!revision.isEmpty()) state.observeRevision(revision);
        catalogView.retainSelection(state);
        workspaceView.retainSelection(state);
        long t = tick.getAsLong();
        if (!state.selectedRegionId().isEmpty() && regionView.visible(state).stream()
                .noneMatch(r -> r.regionId().equals(state.selectedRegionId())))
            state.select(StorageViewState.SELECT_REGION, "", t);
        if (!state.selectedLineId().isEmpty() && lineView.visible(state).stream()
                .noneMatch(l -> l.lineId().equals(state.selectedLineId())))
            state.select(StorageViewState.SELECT_LINE, "", t);
        if (!state.selectedListId().isEmpty() && policyView.visible(state).stream()
                .noneMatch(r -> r.listId().equals(state.selectedListId())))
            state.select(StorageViewState.SELECT_LIST, "", t);
        actions.observeRevision(state, state.revision());
        if (stockPanel != null) stockPanel.tick(tick.getAsLong());
    }

    public boolean tick(long now) {
        boolean changed = false;
        state.touch(now);
        actions.observeRevision(state, state.revision());
        if (stockPanel != null) {
            changed |= stockPanel.tick(now);
            if (context != null) changed |= stockPanel.poll(context.snapshot().sections().get("commands"));
        }
        if (actions.awaitingConfirmation()) {
            StorageActions.Outcome previous = lastOutcome;
            StorageActions.Outcome outcome = actions.pollConfirmation(state);
            lastOutcome = outcome;
            if (outcome.submitted()) return true;
            if (actions.awaitingConfirmation() && context != null
                    && context.isDialogCancelled(actions.pendingDialogId())) {
                if (actions.cancelConfirmation()) return true;
            }
            return !Objects.equals(previous, outcome);
        }
        return changed;
    }

    public void selectTab(StorageTabs tab) {
        if (!catalogOnly() || tab == StorageTabs.CATALOG) state.setTab(tab);
    }

    public boolean canInvoke(String workspaceId, String permissionKey) {
        StorageWorkspaceView.Workspace workspace = workspaceView.find(workspaceId);
        return workspace != null && workspace.readable() && !workspace.readOnly()
                && permissionView.allows(workspaceId, permissionKey);
    }

    /** Handles Enter for the focused TEXT_FIELD; never called while IME composition is active. */
    public StorageActions.Outcome submitFocusedField() {
        StorageInputConsumer.Field field = inputConsumer.focusedField();
        StorageActions.Outcome outcome = null;
        long now = tick.getAsLong();
        if (field == StorageInputConsumer.Field.RENAME_WORKSPACE) {
            outcome = actions.workspace(state, "rename", state.selectedWorkspaceId(), inputConsumer.draftText());
        } else if (field == StorageInputConsumer.Field.LIST_TARGET) {
            String text = inputConsumer.draftText();
            int colon = text.indexOf(':');
            if (colon > 0 && colon < text.length() - 1)
                outcome = actions.listAdd(state, state.selectedListId(), text.substring(0, colon), text.substring(colon + 1));
            else outcome = StorageActions.Outcome.rejected(StorageActions.CODE_REJECTED);
        } else if (field == StorageInputConsumer.Field.PRIORITY) {
            String regionId = state.selectedRegionId();
            StorageRegionView.Region region = regionView.find(regionId);
            try {
                int priority = Integer.parseInt(inputConsumer.draftText());
                if (region == null) outcome = StorageActions.Outcome.rejected(StorageActions.CODE_REJECTED);
                else outcome = actions.region(state, "update", regionId, region.rule().name(), priority,
                        region.listMode().name());
            } catch (NumberFormatException invalid) {
                outcome = StorageActions.Outcome.rejected(StorageActions.CODE_REJECTED);
            }
        } else if (field == StorageInputConsumer.Field.FILTER) {
            state.setFilter(StorageViewState.FILTER_QUERY, inputConsumer.draftText(), now);
            outcome = new StorageActions.Outcome(false, false, false, "", "", "", null);
        } else {
            outcome = StorageActions.Outcome.rejected(StorageActions.CODE_REJECTED);
        }
        state.touch(now);
        lastOutcome = outcome;
        return outcome;
    }

    public boolean moveSelection(int delta) {
        List<String> keys = selectableKeys();
        if (keys.isEmpty()) return false;
        String selected = currentSelected();
        int index = keys.indexOf(selected);
        if (!catalogOnly()) delta = Integer.signum(delta);
        int next = delta == Integer.MIN_VALUE ? 0 : delta == Integer.MAX_VALUE ? keys.size() - 1
                : index < 0 ? (delta >= 0 ? 0 : keys.size() - 1)
                : (int) Math.max(0L, Math.min(keys.size() - 1L, (long) index + delta));
        String key = keys.get(next);
        boolean keepDrawer = catalogOnly() && state.detailOpen();
        long now = tick.getAsLong();
        switch (state.activeTab()) {
            case CATALOG -> state.select(StorageViewState.SELECT_CATALOG, key, now);
            case WORKSPACE -> state.select(StorageViewState.SELECT_WORKSPACE, key, now);
            case POLICY -> state.select(StorageViewState.SELECT_REGION, key, now);
            case LINE -> state.select(StorageViewState.SELECT_LINE, key, now);
        }
        state.setScrollAnchor(key);
        if (keepDrawer) state.pushLayer("detail:" + key);
        return true;
    }

    public boolean activateCurrentSelection() {
        List<String> keys = selectableKeys();
        if (keys.isEmpty()) return false;
        String selected = currentSelected();
        if (selected.isEmpty()) {
            state.select(selectionKey(), keys.get(0), tick.getAsLong());
            selected = keys.get(0);
        }
        state.pushLayer("detail:" + selected);
        return true;
    }

    public boolean popLayer() { return state.popLayer(); }

    private List<String> selectableKeys() {
        List<String> keys = new ArrayList<>();
        switch (state.activeTab()) {
            case CATALOG -> catalogView.visible(state).forEach(e -> keys.add(e.key()));
            case WORKSPACE -> workspaceView.visible(state).forEach(w -> keys.add(w.id()));
            case POLICY -> regionView.visible(state).forEach(r -> keys.add(r.regionId()));
            case LINE -> lineView.visible(state).forEach(l -> keys.add(l.lineId()));
        }
        return keys;
    }
    private String currentSelected() {
        return switch (state.activeTab()) {
            case CATALOG -> state.selectedCatalogKey();
            case WORKSPACE -> state.selectedWorkspaceId();
            case POLICY -> state.selectedRegionId();
            case LINE -> state.selectedLineId();
        };
    }
    private String selectionKey() {
        return switch (state.activeTab()) {
            case CATALOG -> StorageViewState.SELECT_CATALOG;
            case WORKSPACE -> StorageViewState.SELECT_WORKSPACE;
            case POLICY -> StorageViewState.SELECT_REGION;
            case LINE -> StorageViewState.SELECT_LINE;
        };
    }

    @Override
    public void render(Canvas2D canvas, PageFrame frame) {
        Objects.requireNonNull(canvas, "canvas");
        Objects.requireNonNull(frame, "frame");
        refresh();
        if (catalogOnly()) {
            if (stockPanel == null) {
                browser.render(canvas, frame);
                return;
            }
            if (context != null) stockPanel.session(context.snapshot().session().sessionGeneration());
            Rect bounds = frame.bounds();
            // Keep the catalog browser at its own minimum height on the default 640x360 window.
            double panelHeight = Math.min(132.0d, Math.max(104.0d, bounds.h() * 0.42d));
            Rect browserBounds = new Rect(bounds.x(), bounds.y(), bounds.w(), Math.max(60.0d, bounds.h() - panelHeight - 3.0d));
            Rect panelBounds = new Rect(bounds.x(), bounds.y() + bounds.h() - panelHeight, bounds.w(), panelHeight);
            browser.render(canvas, new PageFrame(browserBounds, frame.theme(), frame.text(), frame.snapshotRevision()));
            stockPanel.render(canvas, frame, panelBounds);
            return;
        }
        StorageLayout.Geometry geometry = StorageLayout.compute(frame.bounds());
        tabs = geometry.tabs();
        double radius = 8;
        double border = Math.max(1.0d, frame.theme().metric(ThemeKeys.BORDER_WIDTH));
        double font = frame.theme().metric(ThemeKeys.FONT_SCALE);
        int panel = frame.theme().argb(ThemeKeys.BG_PANEL);
        int panelAlt = frame.theme().argb(ThemeKeys.BG_PANEL_ALT);
        int text = frame.theme().argb(ThemeKeys.TEXT);
        int muted = frame.theme().argb(ThemeKeys.TEXT_MUTED);
        int accent = frame.theme().argb(ThemeKeys.ACCENT);
        int borderColor = frame.theme().argb(ThemeKeys.BORDER);
        canvas.fillRoundRect(geometry.primary(), panel, radius);
        if (geometry.mode() == StorageLayout.Mode.WIDE_DUAL) canvas.fillRoundRect(geometry.detail(), panelAlt, radius);
        canvas.strokeRoundRect(geometry.primary(), borderColor, border, radius);
        for (int i = 0; i < StorageTabs.values().length; i++) {
            StorageTabs tab = StorageTabs.values()[i];
            Rect tabRect = StorageLayout.tabRect(geometry.tabs(), i, StorageTabs.values().length);
            canvas.fillRoundRect(tabRect, panelAlt, 5);
            if (tab == state.activeTab()) canvas.strokeRoundRect(tabRect, accent, border, 5);
            drawText(canvas, frame, tabRect, tab.titleKey(), tab == state.activeTab() ? accent : muted, font);
        }
        Rect primary = geometry.primary();
        switch (state.activeTab()) {
            case CATALOG -> renderCatalog(canvas, frame, primary, text, muted, accent, font);
            case WORKSPACE -> renderWorkspace(canvas, frame, primary, text, muted, accent, font);
            case POLICY -> renderPolicy(canvas, frame, primary, text, muted, accent, font);
            case LINE -> renderLine(canvas, frame, primary, text, muted, accent, font);
        }
        if (geometry.mode() == StorageLayout.Mode.WIDE_DUAL) {
            switch (state.activeTab()) {
                case WORKSPACE -> renderWorkspaceDetail(canvas, frame, geometry.detail(), text, muted, accent, font);
                case POLICY -> renderPolicyDetail(canvas, frame, geometry.detail(), text, muted, accent, font);
                case LINE -> renderLineDetail(canvas, frame, geometry.detail(), text, muted, accent, font);
                case CATALOG -> { }
            }
        }
        Rect action = geometry.actions();
        if (action.w() > 4.0d && action.h() > 1.0d) {
            String actionText = switch (state.activeTab()) {
                case WORKSPACE, POLICY -> "rts.ui.storage.action.apply | rts.ui.storage.action.delete";
                case LINE -> "rts.ui.storage.action.bind | rts.ui.storage.action.unbind";
                case CATALOG -> state.filter(StorageViewState.FILTER_SOURCE);
            };
            if (actions.anyPending()) actionText = "rts.ui.storage.state.pending";
            else if (actions.awaitingConfirmation()) actionText = "rts.ui.storage.state.outcomeUnknown";
            drawText(canvas, frame, action, actionText, muted, font);
        }
    }

    private void renderCatalog(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        List<StorageCatalogView.Entry> rows = catalogView.visible(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        String placeholder = catalogView.placeholderKey();
        if (rows.isEmpty()) {
            String key = placeholder.isBlank() ? "rts.ui.storage.catalog.empty" : placeholder;
            if (y + line <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), key, muted, font);
            return;
        }
        for (StorageCatalogView.Entry row : rows) {
            if (y + line > maxY) break;
            String stateKey = StorageCatalogView.availabilityKey(row);
            String lineText = row.key() + " | " + row.source() + " | " + row.availability().name()
                    + " | " + row.confidence() + (row.readOnly() ? " | readOnly" : "")
                    + (stateKey.isBlank() ? "" : " | " + stateKey);
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), lineText,
                    row.key().equals(state.selectedCatalogKey()) ? accent : (stateKey.isBlank() ? text : muted), font);
            y += line;
        }
    }

    private void renderWorkspace(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        List<StorageWorkspaceView.Workspace> rows = workspaceView.visible(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        if (rows.isEmpty()) {
            String key = workspaceView.placeholderKey().isBlank() ? "rts.ui.storage.workspace.none" : workspaceView.placeholderKey();
            if (y + line <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), key, muted, font);
            return;
        }
        for (StorageWorkspaceView.Workspace row : rows) {
            if (y + line > maxY) break;
            String label = row.readable()
                    ? row.id() + " | " + row.name() + (row.readOnly() ? " | readOnly" : "")
                    : row.id() + " | rts.ui.storage.permission.unknown";
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), label,
                    row.id().equals(state.selectedWorkspaceId()) ? accent : text, font);
            y += line;
        }
    }

    private void renderWorkspaceDetail(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        StorageWorkspaceView.Workspace workspace = workspaceView.selected(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        if (workspace == null) {
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line),
                    "rts.ui.storage.workspace.none", muted, font);
            return;
        }
        drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line),
                workspace.name() + " | " + workspace.id(), text, font);
        y += line;
        for (StoragePermissionView.Permission permission : permissionView.forWorkspace(workspace.id())) {
            if (y + line > area.y() + area.h() - 3.0d) break;
            String textLine = permission.permissionKey() + " | " + permission.subject() + " | "
                    + StoragePermissionView.permissionStatusKey(permission)
                    + (permission.pending() ? " | rts.ui.storage.state.pending" : "");
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line),
                    textLine, muted, font);
            y += line;
        }
    }

    private void renderPolicy(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        List<StoragePolicyView.Rule> rules = policyView.visible(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        if (rules.isEmpty()) {
            String key = policyView.placeholderKey().isBlank() ? "rts.ui.storage.state.outcomeUnknown" : policyView.placeholderKey();
            if (y + line <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), key, muted, font);
            return;
        }
        for (StoragePolicyView.Rule rule : rules) {
            if (y + line > maxY) break;
            String label = StoragePolicyView.modeKey(rule.mode()) + " | " + rule.targetKind() + ":" + rule.targetKey()
                    + " | " + rule.priority() + (rule.enabled() ? " | enabled" : " | disabled")
                    + (rule.passive() ? " | " + StoragePolicyView.passiveNoticeKey() : "");
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), label,
                    rule.targetKey().equals(state.selectedListId()) ? accent : text, font);
            y += line;
        }
    }

    private void renderPolicyDetail(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        List<StorageRegionView.Region> regions = regionView.visible(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        if (regions.isEmpty()) {
            String key = regionView.placeholderKey().isBlank() ? "rts.ui.storage.state.outcomeUnknown" : regionView.placeholderKey();
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), key, muted, font);
            return;
        }
        for (StorageRegionView.Region region : regions) {
            if (y + line > maxY) break;
            String label = region.regionId() + " | " + StorageRegionView.ruleKey(region.rule()) + " | " + region.priority()
                    + " | " + region.listMode().name() + (region.enabled() ? " | enabled" : " | disabled")
                    + (region.passive() ? " | " + StoragePolicyView.passiveNoticeKey() : "");
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), label,
                    region.regionId().equals(state.selectedRegionId()) ? accent : text, font);
            y += line;
        }
    }

    private void renderLine(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        List<StorageLineView.Line> lines = lineView.visible(state);
        double y = area.y() + 4.0d;
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        if (lines.isEmpty()) {
            String key = lineView.placeholderKey().isBlank() ? "rts.ui.storage.empty.noLines" : lineView.placeholderKey();
            if (y + line <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), key, muted, font);
            return;
        }
        for (StorageLineView.Line row : lines) {
            if (y + line > maxY) break;
            String label = row.name() + " | " + row.lineId() + " | " + StorageLineView.modeKey(row.mode())
                    + (row.enabled() ? " | enabled" : " | disabled");
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), line), label,
                    row.lineId().equals(state.selectedLineId()) ? accent : text, font);
            y += line;
        }
    }

    private void renderLineDetail(Canvas2D canvas, PageFrame frame, Rect area, int text, int muted, int accent, double font) {
        StorageLineView.Line line = lineView.find(state.selectedLineId());
        double y = area.y() + 4.0d;
        double lineH = Math.max(1.0d, frame.text().lineHeight(font));
        double maxY = area.y() + area.h() - 3.0d;
        if (line == null) {
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), lineH),
                    "rts.ui.storage.empty.noLines", muted, font);
            return;
        }
        String headline = line.name() + " | " + StorageLineView.modeKey(line.mode());
        if (y + lineH <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), lineH), headline, text, font);
        y += lineH;
        StringBuilder queue = new StringBuilder();
        queue.append(line.queue().queueId()).append(" | ").append(line.queue().entries()).append(" entries | ")
                .append(line.queue().confirmedDone()).append("/").append(line.queue().targetCount());
        if (line.queue().unknown()) queue.append(" | rts.ui.storage.state.outcomeUnknown");
        if (line.queue().outputBlocked()) queue.append(" | rts.ui.storage.state.outcomeUnknown");
        if (line.passive()) queue.append(" | ").append(StoragePolicyView.passiveNoticeKey());
        if (y + lineH <= maxY) drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), lineH), queue.toString(), muted, font);
        y += lineH;
        if (line.bindings().isEmpty() && y + lineH <= maxY)
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), lineH),
                    "rts.ui.storage.line.unbound", muted, font);
        for (StorageLineView.Binding binding : line.bindings()) {
            if (y + lineH > maxY) break;
            String label = binding.endpointId() + " | " + binding.containerRef() + " | " + binding.baselineStatus()
                    + (binding.bound() ? "" : " | rts.ui.storage.line.unbound")
                    + (binding.unknown() ? " | rts.ui.storage.state.outcomeUnknown" : "");
            drawText(canvas, frame, new Rect(area.x() + 4.0d, y, Math.max(1.0d, area.w() - 8.0d), lineH), label, text, font);
            y += lineH;
        }
    }

    private static void drawText(Canvas2D canvas, PageFrame frame, Rect rect, String text, int color, double scale) {
        if (rect.w() <= 1.0d || rect.h() <= 1.0d) return;
        canvas.drawText(text == null ? "" : text, rect, TextStyle.of(scale, color, false,
                com.gtnhrts.rts.ui.kit.text.TextAlign.LEFT));
    }

    @Override
    public void dispose() {
        inputConsumer.blur();
        if (stockPanel != null) stockPanel.blur();
        if (browser != null) browser.reset();
        actions.cancelConfirmation();
        state.clearLayers();
        context = null;
    }

    private static final StorageActions.ConfirmSink EMPTY_CONFIRM = new StorageActions.ConfirmSink() {
        @Override public String requestConfirm(CommanderDialogs.ConfirmRequest request) {
            throw new IllegalStateException("no host confirm sink");
        }
        @Override public Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) {
            return Optional.empty();
        }
    };
    private static StorageCatalogView emptyCatalog() {
        return new StorageCatalogView(() -> new StorageCatalogView.Snapshot("", List.of(), true, ""));
    }
    private static StorageWorkspaceView emptyWorkspaces() {
        return new StorageWorkspaceView(() -> new StorageWorkspaceView.Snapshot("", List.of(), "", true));
    }
    private static StoragePermissionView emptyPermissions() {
        return new StoragePermissionView(() -> new StoragePermissionView.Snapshot("", List.of(), true));
    }
    private static StoragePolicyView emptyPolicy() {
        return new StoragePolicyView(() -> new StoragePolicyView.Snapshot("", List.of(), true, false));
    }
    private static StorageRegionView emptyRegions() {
        return new StorageRegionView(() -> new StorageRegionView.Snapshot("", List.of(), true, false));
    }
    private static StorageLineView emptyLines() {
        return new StorageLineView(() -> new StorageLineView.Snapshot("", List.of(), true, ""));
    }

    private static final class ContextStatePort implements StorageViewState.StatePort {
        private final CommanderPageContext context;
        private final StorageViewState state;
        ContextStatePort(CommanderPageContext context, StorageViewState state) {
            this.context = context;
            this.state = state;
        }
        private String draft(String key) {
            try {
                Optional<DraftStore.DraftRecord> record = context.draft(key);
                return record == null ? null : record.map(DraftStore.DraftRecord::content).orElse(null);
            } catch (RuntimeException failure) { return null; }
        }
        @Override public String read(String key) {
            String value = draft(key);
            if (value != null) return value;
            try {
                PageState pageState = context.pageState();
                if (pageState == null) return null;
                if (StorageViewState.DRAFT_TAB.equals(key)) return pageState.activeTab();
                if (StorageViewState.DRAFT_COLLAPSED.equals(key)) return String.join("\n", pageState.collapsed());
                if (key.startsWith("rts.ui.storage.filter."))
                    return pageState.filters().get(key.substring("rts.ui.storage.filter.".length()));
            } catch (RuntimeException failure) { }
            return null;
        }
        @Override public void write(String key, String value, long tick) {
            try { context.editDraft(key, value == null ? "" : value, Math.max(0L, tick)); }
            catch (RuntimeException ignored) { }
        }
    }
}
