package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.DraftStore;
import com.gtnhrts.rts.ui.core.runtime.PageState;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * P110 recipe page: P108 contribution target only, never self-registers or changes the registry.
 * Real P064/P076/P077/P015 adapters are injected via neutral ports; absent sources stay explicit.
 */
public final class RecipePage implements CommanderPage {
    public static final PageId PAGE = new PageId("recipe");
    public static final String TITLE_KEY = "rts.ui.recipe.title";
    public static final String DRAFT_QUERY = "recipe.query";
    public static final String DRAFT_TAB = "recipe.tab";
    public static final String DRAFT_COLLAPSED = "recipe.collapsed";

    private final RecipeViewState state;
    private final RecipeActions actions;
    private final RecipeTreeView treeView;
    private final RecipeAlternativesView alternativesView;
    private final RecipePreviewView previewView;
    private final RecipeFavoritesView favoritesView;
    private final RecipeSearchView searchView;
    private final RecipeInputConsumer inputConsumer;
    private RecipeTerminal terminal;
    private RecipeOrderFlow flow;
    private final LongSupplier tick;
    private CommanderPageContext context;

    private record Parts(RecipeViewState state, RecipeActions actions, RecipeTreeView tree,
            RecipeSearchView search, RecipePreviewView preview, RecipeFavoritesView favorites,
            RecipeBrowser browser, RecipeOrderFlow flow) { }

    private static final RecipeActions.ConfirmSink NO_CONFIRM = new RecipeActions.ConfirmSink() {
        @Override public String requestConfirm(CommanderDialogs.ConfirmRequest request) {
            throw new IllegalStateException("no host confirm sink");
        }
        @Override public java.util.Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String id) {
            return java.util.Optional.empty();
        }
    };

    private static Parts parts(RecipeSearchView.SearchPort search, RecipeBrowser browser, boolean step1,
            RecipePreviewView.ReadPort previewPort, RecipeOrderFlow.TaskStatusPort taskStates) {
        RecipeViewState state = new RecipeViewState();
        RecipeActions actions = new RecipeActions(command -> null, NO_CONFIRM);
        RecipePreviewView previews = new RecipePreviewView(previewPort == null ? plan -> null : previewPort);
        RecipeOrderFlow flow = step1 ? new RecipeOrderFlow(actions, state, previews, taskStates) : null;
        return new Parts(state, actions, new RecipeTreeView(() -> null), new RecipeSearchView(search),
                previews, new RecipeFavoritesView(() -> null), browser, flow);
    }

    private RecipePage(Parts parts) {
        this(parts.state(), parts.actions(), parts.tree(), parts.search(), parts.preview(),
                parts.favorites(), parts.state()::lastTick);
        this.flow = parts.flow();
        this.terminal = new RecipeTerminal(parts.browser(), flow);
        this.inputConsumer.terminal(terminal);
    }

    public RecipePage() {
        this((q, s, r) -> null);
    }

    public RecipePage(RecipeSearchView.SearchPort search) {
        this(search, null);
    }

    public RecipePage(RecipeSearchView.SearchPort search, RecipeBrowser browser) {
        this(parts(search, browser, false, null, null));
        selectTab(RecipeTabs.SEARCH);
    }

    /**
     * Step-1 production wiring: real preview/order flow through {@code recipe.preview}/
     * {@code recipe.order} plus a preview read port over the world-scoped preview store. The
     * legacy {@code RecipePage(search, browser)} constructor keeps the read-only browser preview.
     */
    public RecipePage(RecipeSearchView.SearchPort search, RecipeBrowser browser,
            RecipePreviewView.ReadPort previewPort, RecipeOrderFlow.TaskStatusPort taskStates) {
        this(parts(search, browser, true, previewPort, taskStates));
        selectTab(RecipeTabs.SEARCH);
    }

    public RecipePage(RecipeViewState state, RecipeActions actions, RecipeTreeView treeView,
            RecipeSearchView searchView, RecipePreviewView previewView, RecipeFavoritesView favoritesView) {
        this(state, actions, treeView, searchView, previewView, favoritesView, state::lastTick);
    }

    public RecipePage(RecipeViewState state, RecipeActions actions, RecipeTreeView treeView,
            RecipeSearchView searchView, RecipePreviewView previewView, RecipeFavoritesView favoritesView,
            LongSupplier tick) {
        this.state = Objects.requireNonNull(state, "state");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.treeView = Objects.requireNonNull(treeView, "treeView");
        this.alternativesView = new RecipeAlternativesView();
        this.searchView = Objects.requireNonNull(searchView, "searchView");
        this.previewView = Objects.requireNonNull(previewView, "previewView");
        this.favoritesView = Objects.requireNonNull(favoritesView, "favoritesView");
        this.tick = Objects.requireNonNull(tick, "tick");
        this.inputConsumer = new RecipeInputConsumer(state, treeView, searchView, actions, tick);
    }

    @Override
    public PageId page() {
        return PAGE;
    }

    @Override
    public String titleKey() {
        return TITLE_KEY;
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public void attach(CommanderPageContext next) {
        this.context = Objects.requireNonNull(next, "context");
        state.attach(new ContextStatePort(next, state));
        if (terminal != null) state.setTab(RecipeTabs.SEARCH);
        actions.bind(next::submit, new RecipeActions.ConfirmSink() {
            @Override public String requestConfirm(CommanderDialogs.ConfirmRequest request) { return next.confirm(request); }
            @Override public java.util.Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId) {
                return next.takeConfirmed(dialogId);
            }
        });
        actions.observeRevision(state, state.revision());
        if (state.activeTab() == RecipeTabs.SEARCH) {
            searchView.focus(tick.getAsLong());
            searchView.applyDraft(state.queryDraft(), tick.getAsLong(), state);
        }
    }

    public RecipeViewState state() {
        return state;
    }

    public RecipeActions actions() {
        return actions;
    }

    public RecipeTreeView treeView() {
        return treeView;
    }

    public RecipeAlternativesView alternativesView() {
        return alternativesView;
    }

    public RecipePreviewView previewView() {
        return previewView;
    }

    /** Step-1 preview/order flow, or null for the legacy read-only recipe page. */
    public RecipeOrderFlow orderFlow() {
        return flow;
    }

    public RecipeFavoritesView favoritesView() {
        return favoritesView;
    }

    public RecipeSearchView searchView() {
        return searchView;
    }

    /** Read-only refresh of all source views. No source write, no optimistic data. */
    public void refresh() {
        treeView.refresh(state);
        actions.observeRevision(state, state.revision());
        previewView.refresh(state);
        favoritesView.refresh();
    }

    public boolean tick(long now) {
        boolean issued = inputConsumer.tick(now);
        if (terminal != null) issued |= terminal.tick();
        if (context != null && flow != null) {
            issued |= flow.poll(context.snapshot().sections().get("commands"));
        }
        if (actions.awaitingOrderConfirmation()) {
            RecipeActions.Outcome outcome = actions.takeOrderConfirmation(state);
            if (flow != null) flow.onOrderOutcome(outcome);
            if (outcome.submitted()) return true;
            if (context != null && actions.awaitingOrderConfirmation()
                    && context.isDialogCancelled(actions.pendingOrderDialogId())) {
                if (actions.cancelOrderConfirmation()) {
                    if (flow != null) {
                        flow.onOrderCancelled();
                        flow.consumeChanged();
                    }
                    return true;
                }
            }
        }
        if (flow != null) issued |= flow.consumeChanged();
        return issued;
    }

    public void selectTab(RecipeTabs tab) {
        if (terminal != null && tab != RecipeTabs.SEARCH) return;
        if (terminal != null) terminal.open(PAGE);
        state.setTab(tab);
        if (state.activeTab() == RecipeTabs.SEARCH) {
            long now = tick.getAsLong();
            searchView.focus(now);
            searchView.applyDraft(state.queryDraft(), now, state);
        } else {
            searchView.blur();
        }
        if (state.activeTab() == RecipeTabs.FAVORITES) favoritesView.refresh();
    }

    @Override
    public RecipeInputConsumer input() {
        return inputConsumer;
    }

    public CommanderPage patternsPage() { return entry(RecipeTerminal.PATTERNS, "rts.ui.recipe.tab.patterns", 31); }
    public CommanderPage treePage() { return entry(RecipeTerminal.TREE, "rts.ui.recipe.tab.tree", 32); }

    // Share selection, search draft and debounce with the main page. Only that page owns disposal.
    private CommanderPage entry(PageId id, String title, int order) {
        Objects.requireNonNull(terminal, "recipe terminal");
        return new CommanderPage() {
            @Override public PageId page() { return id; }
            @Override public String titleKey() { return title; }
            @Override public int order() { return order; }
            @Override public void attach(CommanderPageContext context) { }
            @Override public RecipeInputConsumer input() { return inputConsumer; }
            @Override public boolean tick(long now) { return RecipePage.this.tick(now); }
            @Override public void render(Canvas2D canvas, PageFrame frame) { renderTerminal(canvas, frame, id); }
        };
    }

    private void renderTerminal(Canvas2D canvas, PageFrame frame, PageId id) {
        if (context != null) terminal.session(context.snapshot().session());
        terminal.open(id);
        terminal.render(canvas, frame, searchView);
    }

    @Override
    public void render(Canvas2D canvas, PageFrame frame) {
        Objects.requireNonNull(canvas, "canvas");
        Objects.requireNonNull(frame, "frame");
        if (terminal != null) {
            renderTerminal(canvas, frame, PAGE);
            return;
        }
        refresh();
        RecipeLayout.Geometry layout = RecipeLayout.compute(frame.bounds());
        inputConsumer.tabs(layout.tabs(), this::selectTab);
        int panel = frame.theme().argb(ThemeKeys.BG_PANEL);
        int panelAlt = frame.theme().argb(ThemeKeys.BG_PANEL_ALT);
        int text = frame.theme().argb(ThemeKeys.TEXT);
        int muted = frame.theme().argb(ThemeKeys.TEXT_MUTED);
        int accent = frame.theme().argb(ThemeKeys.ACCENT);
        int border = frame.theme().argb(ThemeKeys.BORDER);
        double radius = 8;
        double font = frame.theme().metric(ThemeKeys.FONT_SCALE);
        canvas.fillRoundRect(layout.primary(), panel, radius);
        if (layout.mode() == RecipeLayout.Mode.WIDE_DUAL) canvas.fillRoundRect(layout.detail(), panelAlt, radius);
        canvas.strokeRoundRect(layout.primary(), border, Math.max(1.0d, frame.theme().metric(ThemeKeys.BORDER_WIDTH)), radius);
        for (int i = 0; i < RecipeTabs.values().length; i++) {
            RecipeTabs tab = RecipeTabs.values()[i];
            Rect rect = RecipeLayout.tabRect(layout.tabs(), i, RecipeTabs.values().length);
            canvas.fillRoundRect(rect, panelAlt, 5);
            if (tab == state.activeTab()) canvas.strokeRoundRect(rect, accent, 1, 5);
            drawText(canvas, frame, rect.x() + 4.0d, rect.y() + 2.0d, rect.w() - 8.0d, rect.h() - 4.0d,
                    tab.titleKey(), tab == state.activeTab() ? text : muted, font);
        }
        Rect content = layout.primary();
        double line = Math.max(1.0d, frame.text().lineHeight(font));
        double y = content.y() + 6.0d;
        double maxY = content.y() + content.h() - 4.0d;
        if (state.activeTab() == RecipeTabs.TREE) {
            RecipeTreeState tree = treeView.state();
            if (tree.unavailable() && tree.nodes().isEmpty()) {
                drawText(canvas, frame, content.x() + 6.0d, y, content.w() - 12.0d, line,
                        tree.stale() ? "rts.ui.recipe.search.unavailable" : "rts.ui.recipe.empty.noMatch", muted, font);
            } else {
                List<RecipeTreeView.Row> rows = treeView.rows(state);
                for (RecipeTreeView.Row row : rows) {
                    if (y + line > maxY) break;
                    Rect r = new Rect(content.x() + 6.0d + row.depth() * 10.0d, y,
                            Math.max(1.0d, content.w() - 12.0d - row.depth() * 10.0d), line);
                    drawText(canvas, frame, r.x(), r.y(), r.w(), r.h(), row.labelKey(),
                            row.selected() ? accent : muted, font);
                    y += line;
                }
            }
        } else if (state.activeTab() == RecipeTabs.SEARCH) {
            String query = searchView.input().text();
            drawText(canvas, frame, content.x() + 6, y, content.w() - 12, line,
                    query.isEmpty() ? RecipeSearchInput.PLACEHOLDER_KEY : query, query.isEmpty() ? muted : text, font);
            y += line + 3;
            String statusKey = searchView.status() == RecipeSearchView.Status.EMPTY ? "rts.ui.recipe.empty.noMatch"
                    : searchView.status() == RecipeSearchView.Status.FAILED
                    || searchView.status() == RecipeSearchView.Status.UNAVAILABLE
                    || searchView.status() == RecipeSearchView.Status.BUILDING
                    ? "rts.ui.recipe.search.unavailable" : "";
            if (!statusKey.isEmpty() && y + line <= maxY) {
                drawText(canvas, frame, content.x() + 6.0d, y, content.w() - 12.0d, line, statusKey, muted, font);
                y += line;
            }
            for (com.gtnhrts.rts.api.ui.SearchItem item : searchView.items()) {
                if (y + line > maxY) break;
                String name = item.names().isEmpty() || item.names().get(0).isEmpty() ? item.key()
                        : item.names().get(0);
                drawText(canvas, frame, content.x() + 6.0d, y, content.w() - 12.0d, line, name, muted, font);
                y += line;
            }
        } else {
            if (favoritesView.state() == RecipeFavoritesView.LoadState.EMPTY && y + line <= maxY) {
                drawText(canvas, frame, content.x() + 6.0d, y, content.w() - 12.0d, line,
                        "rts.ui.recipe.favorite.add", muted, font);
            }
            for (RecipeFavoritesView.Item item : favoritesView.visibleItems(state)) {
                if (y + line > maxY) break;
                drawText(canvas, frame, content.x() + 6.0d, y, content.w() - 12.0d, line, item.name(), muted, font);
                y += line;
            }
        }
        if (layout.mode() == RecipeLayout.Mode.WIDE_DUAL) {
            RecipePreviewView.Preview preview = previewView.preview();
            double dy = layout.detail().y() + 6.0d;
            if (preview != null && dy + line <= layout.detail().y() + layout.detail().h() - 4.0d) {
                drawText(canvas, frame, layout.detail().x() + 6.0d, dy, layout.detail().w() - 12.0d, line,
                        preview.summaryKey().isEmpty() ? "rts.ui.recipe.action.preview" : preview.summaryKey(),
                        muted, font);
            }
        }
    }

    private static void drawText(Canvas2D canvas, PageFrame frame, double x, double y, double w, double h,
            String key, int color, double scale) {
        if (w <= 1.0d || h <= 1.0d) return;
        canvas.drawText(key == null ? "" : key, new Rect(x, y, w, h), TextStyle.of(scale, color, false,
                com.gtnhrts.rts.ui.kit.text.TextAlign.LEFT));
    }

    @Override
    public void dispose() {
        actions.cancelOrderConfirmation();
        if (flow != null) flow.dispose();
        if (terminal != null) terminal.reset();
        searchView.resetForLeave();
        state.setQueryDraft("", tick.getAsLong());
        state.clearDetail();
        context = null;
    }

    /** P104 context adapter: reads PageState; query/tab/collapsed/selected UI values use DraftStore. */
    private static final class ContextStatePort implements RecipeViewState.StatePort {
        private final CommanderPageContext context;
        private final RecipeViewState state;

        ContextStatePort(CommanderPageContext context, RecipeViewState state) {
            this.context = context;
            this.state = state;
        }

        private String draft(String field) {
            try {
                java.util.Optional<DraftStore.DraftRecord> record = context.draft(field);
                return record == null ? null : record.map(DraftStore.DraftRecord::content).orElse(null);
            } catch (RuntimeException failure) {
                return null;
            }
        }

        @Override
        public String readTab() {
            String fromDraft = draft(DRAFT_TAB);
            if (fromDraft != null && !fromDraft.isBlank()) return fromDraft;
            try {
                PageState ps = context.pageState();
                return ps == null ? "" : ps.activeTab();
            } catch (RuntimeException failure) {
                return "";
            }
        }

        @Override
        public void writeTab(String tab) {
            try {
                context.editDraft(DRAFT_TAB, tab == null ? "" : tab, Math.max(0L, state.lastTick()));
            } catch (RuntimeException ignored) {
            }
        }

        @Override
        public String readQueryDraft() {
            String value = draft(DRAFT_QUERY);
            if (value != null) return value;
            try {
                PageState ps = context.pageState();
                return ps == null ? "" : ps.filters().getOrDefault(DRAFT_QUERY, "");
            } catch (RuntimeException failure) {
                return "";
            }
        }

        @Override
        public void writeQueryDraft(String content, long tick) {
            try {
                context.editDraft(DRAFT_QUERY, content == null ? "" : content, Math.max(0L, tick));
            } catch (RuntimeException ignored) {
            }
        }

        @Override
        public Set<String> readCollapsed() {
            LinkedHashSet<String> keys = new LinkedHashSet<>();
            String value = draft(DRAFT_COLLAPSED);
            if (value != null && !value.isBlank()) {
                for (String key : value.split("\n")) if (!key.isBlank()) keys.add(key);
                return keys;
            }
            try {
                PageState ps = context.pageState();
                if (ps != null) keys.addAll(ps.collapsed());
            } catch (RuntimeException ignored) {
            }
            return keys;
        }

        @Override
        public void writeCollapsed(Set<String> collapsed) {
            try {
                StringBuilder joined = new StringBuilder();
                for (String key : collapsed) {
                    if (key == null || key.isBlank()) continue;
                    if (joined.length() > 0) joined.append('\n');
                    joined.append(key);
                }
                context.editDraft(DRAFT_COLLAPSED, joined.toString(), Math.max(0L, state.lastTick()));
            } catch (RuntimeException ignored) {
            }
        }
    }
}
