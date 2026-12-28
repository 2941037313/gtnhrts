package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.OverlayKind;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.ui.core.runtime.PageDescriptor;
import com.gtnhrts.rts.ui.core.runtime.FocusTarget;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.hit.HitTester;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Unique P107 HostSceneBuilder provider. It holds only per-instance state and exposes no global
 * singleton/static fields. Page/command contributions remain extension seams (P108 does not
 * implement any task/recipe/storage/build/settings page itself).
 */
public final class CommanderShell implements HostSceneBuilder {
    private static final String DRAFT_FIELD = "commander.draft";
    private static final String HISTORY_FIELD = "commander.history";
    private final CommanderPageRegistry registry = new CommanderPageRegistry();
    private final CommanderViewState view = new CommanderViewState();
    private final CommanderEntry entry = new CommanderEntry();
    private final Map<String,CommandBar.CommandSpec> specs = new LinkedHashMap<>();
    private HostServices services; private UiRuntime runtime; private DiagnosticSink diagnostics;
    private CommanderDialogs dialogs; private CommanderNavigation navigation; private CommandBar commandBar;
    private boolean attached, disposed;
    private HitTester lastHits = new HitTester(); private CommanderLayout.Layout lastLayout; private boolean commandLayerPushed;
    private String hoverRegion = "", pressedRegion = "";
    private double pointerX = -1, pointerY = -1;
    private boolean expandedRail;
    private Runnable focusSearch = () -> {}, showLibrary = () -> {}, toggleNei;
    private BiConsumer<Boolean, String> showTasks = (history, id) -> {};
    private Supplier<List<TaskView>> tasks = List::of;
    private int taskCount;
    public void neiToggle(Runnable toggle) { toggleNei = toggle; }
    public void shortcuts(Runnable search, Runnable library, BiConsumer<Boolean, String> allTasks, Supplier<List<TaskView>> tasks) {
        focusSearch = Objects.requireNonNull(search);
        showLibrary = Objects.requireNonNull(library);
        showTasks = Objects.requireNonNull(allTasks);
        this.tasks = Objects.requireNonNull(tasks);
        registry.find(CommanderNavigation.HOME).map(HomePage.class::cast).orElseThrow().source(tasks);
    }
    public CommanderShell() { }
    public CommanderPageRegistry registry() { return registry; }
    public CommanderViewState view() { return view; }
    public CommanderEntry entry() { return entry; }
    public CommanderDialogs dialogs() { return dialogs; }
    public CommanderNavigation navigation() { return navigation; }
    public CommandBar commandBar() { return commandBar; }
    public boolean attached() { return attached; }
    public HitTester lastHits() { return lastHits; }
    public Optional<String> hitRegionAt(double uiX, double uiY) { return lastHits.hit(uiX, uiY).map(HitRegion::id); }
    public String hoverRegion() { return hoverRegion; }
    @Override public synchronized void attach(HostServices services, UiState state) {
        if (attached) return;
        this.services = Objects.requireNonNull(services); this.runtime = services.runtime(); this.diagnostics = services.diagnostics();
        registry.attachDiagnostics(diagnostics); dialogs = new CommanderDialogs(runtime);
        navigation = new CommanderNavigation(runtime, registry, view, diagnostics);
        for (CommanderPage page : registry.visiblePages()) { registerRuntimePage(page); try { page.attach(new CommanderPageContext(services, page.page(), dialogs)); } catch (RuntimeException failure) { diag("RTS-UI-002", "rts.ui.commander.command.rejected"); } }
        restoreCommandState();
        CommandBar bar = new CommandBar(view, dialogs, diagnostics, specs, command -> currentContext().submit(command), request -> currentContext().confirm(request), this::persistCommandState);
        this.commandBar = bar; this.attached = true; this.disposed = false;
        CommandInputConsumer textConsumer = new CommandInputConsumer(bar, this::releaseCommandLayer);
        runtime.registerInputConsumer(InputOwner.TEXT_FIELD, (owner, event, context) -> {
            if (event.kind() == UiInputKind.MOUSE_DOWN && !commandBar.composing()
                    && !hitRegionAt(event.mouseX(), event.mouseY()).orElse("").equals("commandBar")) {
                rememberCommandDraft();
                return handlePageInput(InputOwner.PAGE, event, context);
            }
            return textConsumer.handle(owner, event, context);
        });
        runtime.registerInputConsumer(InputOwner.IME_COMPOSING, textConsumer);
        runtime.registerInputConsumer(InputOwner.PAGE, (owner, event, context) -> handlePageInput(owner, event, context));
        runtime.registerInputConsumer(InputOwner.MODAL, (owner, event, context) -> handleConfirmationInput(owner, event));
        runtime.registerInputConsumer(InputOwner.POPUP, (owner, event, context) -> handleConfirmationInput(owner, event));
        PageId current = navigation.current();
        if (current == null) navigation.open(CommanderNavigation.HOME);
        view.current(navigation.current());
    }
    private void registerRuntimePage(CommanderPage page) {
        if (runtime == null || page == null) return;
        PageId parent = page.page().value().startsWith("rts.") ? new PageId("home") : null;
        runtime.registerPage(new PageDescriptor(page.page(), page.titleKey(), parent, registry.rank(page.page()) * 100 + page.order(), page.page().equals(CommanderNavigation.HOME)));
    }
    /** PIPE: contribution after attach registers with P104 as well; illegal/duplicate is RTS-MOD-010. */
    public synchronized boolean register(CommanderPage page) {
        if (disposed || !registry.register(page)) return false;
        registerRuntimePage(page);
        if (attached) { try { page.attach(new CommanderPageContext(services, page.page(), dialogs)); } catch (RuntimeException failure) { diag("RTS-UI-002", "rts.ui.commander.command.rejected"); } }
        return true;
    }
    public synchronized boolean contributeCommand(String verb, CommandBar.CommandSpec spec, boolean authorized) {
        if (disposed || verb == null || verb.isBlank() || spec == null || specs.containsKey(verb)) return false;
        if (!authorized) { diag("RTS-MOD-010", "rts.ui.commander.command.rejected"); return false; }
        if (!verb.matches("[a-z][a-z0-9_-]*")) return false;
        specs.put(verb, spec); if (commandBar != null) commandBar.registerSpec(verb, spec); return true;
    }
    public synchronized CommanderPageContext currentContext() {
        PageId page = view.current(); if (page == null) page = CommanderNavigation.HOME;
        if (!attached) throw new IllegalStateException("shell not attached");
        return new CommanderPageContext(services, page, dialogs);
    }
    /** Restores the command draft and verb-only history from the P104 ui-state draft slice. */
    private void restoreCommandState() {
        try {
            runtime.drafts().find(CommanderNavigation.HOME, DRAFT_FIELD).ifPresent(d -> view.draft(d.content()));
            runtime.drafts().find(CommanderNavigation.HOME, HISTORY_FIELD).ifPresent(d -> { view.setHistory(d.content().isEmpty() ? java.util.List.of() : java.util.List.of(d.content().split("\\n"))); });
        } catch (RuntimeException failure) { diag("RTS-UI-004", "rts.ui.commander.command.rejected"); }
    }
    /** Mirrors ViewState draft and verb-only history through P104 DraftStore; P104 flush persists both slices. */
    private synchronized void persistCommandState() {
        if (runtime == null) return;
        try {
            String history = String.join("\n", view.history());
            if (runtime.drafts().find(CommanderNavigation.HOME, DRAFT_FIELD).map(d -> d.content().equals(view.draft())).orElse(false) == false) runtime.drafts().edit(CommanderNavigation.HOME, DRAFT_FIELD, view.draft(), 0L);
            if (runtime.drafts().find(CommanderNavigation.HOME, HISTORY_FIELD).map(d -> d.content().equals(history)).orElse(false) == false) runtime.drafts().edit(CommanderNavigation.HOME, HISTORY_FIELD, history, 0L);
        } catch (RuntimeException failure) { diag("RTS-UI-004", "rts.ui.commander.command.rejected"); }
    }
    public synchronized UiInputReply handlePageInput(InputOwner owner, UiInputEvent event, Object context) {
        if (!attached || event == null) return world();
        if (event.kind() == UiInputKind.FOCUS_LOST) {
            hoverRegion = pressedRegion = "";
            pointerX = pointerY = -1;
            rememberCommandDraft();
        }
        if (commandBar != null && commandBar.focused() && commandBar.handleEvent(event)) {
            if (!commandBar.focused()) releaseCommandLayer();
            return new UiInputReply(true, owner, true, true, false, false, false);
        }
        try {
            if (owner == InputOwner.PAGE) {
                if (event.kind() == UiInputKind.MOUSE_MOVE) {
                    pointerX = event.mouseX(); pointerY = event.mouseY();
                    hoverRegion = hitRegionAt(event.mouseX(), event.mouseY()).orElse("");
                    return new UiInputReply(!hoverRegion.isEmpty(), owner, false, true, false, false, false);
                }
                if (event.kind() == com.gtnhrts.rts.api.ui.UiInputKind.MOUSE_DOWN && event.button() == 0) {
                    pressedRegion = hitRegionAt(event.mouseX(), event.mouseY()).orElse("");
                    if (!pressedRegion.isEmpty()) return new UiInputReply(true, owner, true, true, false, false, false);
                }
                if (event.kind() == com.gtnhrts.rts.api.ui.UiInputKind.MOUSE_UP && event.button() == 0) {
                    String pressed = pressedRegion; pressedRegion = "";
                    String released = hitRegionAt(event.mouseX(), event.mouseY()).orElse("");
                    if (!pressed.isEmpty() && pressed.equals(released)) { activateRegion(pressed); return new UiInputReply(true, owner, true, true, false, false, false); }
                    return new UiInputReply(false, owner, false, true, false, false, false);
                }
                // B is a candidate only while the shell is open and no page consumes it as text.
                if (!commandBar.focused() && entry.offer(event, new CommanderEntry.Context(true, true, false, false, owner, dialogs.openCount() > 0, false, p -> registry.contains(p)), p -> { })) return new UiInputReply(true, owner, true, true, false, false, false);
                Optional<CommanderPage> current = registry.find(view.current());
                if (current.isPresent() && current.get().input() != null) {
                    // Page-owned input is invoked only when the common text/IME guard did not consume.
                    try {
                        UiInputReply reply = current.get().input().handle(owner, event,
                                new com.gtnhrts.rts.ui.core.runtime.InputRouter.Context(runtime.ime(), runtime.layers(), runtime.focus(), true));
                        if (reply != null && (reply.handled() || reply.stopPropagation())) return reply;
                    } catch (RuntimeException failure) { diag("RTS-UI-002", "rts.ui.commander.command.rejected"); }
                }
                if (event.kind() == com.gtnhrts.rts.api.ui.UiInputKind.KEY_DOWN && event.keyCode() == 1) {
                    if (navigation.back()) return new UiInputReply(true, owner, true, true, false, false, false);
                }
                return new UiInputReply(false, owner, false, true, false, false, false);
            }
            return world();
        } catch (RuntimeException failure) { diag("RTS-UI-002", "rts.ui.commander.command.rejected"); return new UiInputReply(true, InputOwner.PAGE, true, true, false, false, false); }
    }
    private void activateRegion(String region) {
        if (!region.equals("commandBar")) rememberCommandDraft();
        if (registry.find(navigation.current()).orElse(null) instanceof ShelfPage page && page.activate(region)) return;
        switch (region) {
            case "nei" -> { if (toggleNei != null) toggleNei.run(); return; }
            case "menu" -> { expandedRail = !expandedRail; return; }
            case "back" -> { navigation.back(); return; }
            case "forward" -> { navigation.forward(); return; }
            case "theme" -> { services.setTheme(ThemeStyle.of(DefaultThemes.commander(!services.theme().dark()))); return; }
            case "home:queue", "home:history" -> {
                registry.find(CommanderNavigation.HOME).map(HomePage.class::cast).ifPresent(p -> p.history(region.equals("home:history")));
                return;
            }
            case "survey" -> {
                if (CommanderNavigation.HOME.equals(navigation.current()) && commandBar.submitShortcut("survey")) {
                    showTasks.accept(false, "");
                    navigation.open(new PageId("tasks"));
                }
                return;
            }
            case "allTasks" -> { showTasks.accept(false, ""); navigation.open(new PageId("tasks")); return; }
            case "search" -> { focusSearch.run(); navigation.open(new PageId("recipe")); return; }
            case "blueprints" -> { showLibrary.run(); navigation.open(new PageId("build")); return; }
        }
        if (region.startsWith("task:") || region.startsWith("past:")) {
            showTasks.accept(region.startsWith("past:"), region.substring(5));
            navigation.open(new PageId("tasks"));
            return;
        }
        if (region.startsWith("tab:")) {
            PageId target = new PageId(region.substring(4));
            if (!registry.contains(target)) return;
            if (target.value().equals("recipe")) focusSearch.run();
            navigation.open(target); view.focusedTab(target.value()); return;
        }
        if (region.equals("commandBar")) {
            commandBar.focus(); if (lastLayout != null && view.current() != null && !commandLayerPushed) {
                runtime.focus().pushLayer("commander.command"); commandLayerPushed = true;
                runtime.focus().setTargets("commander.command", java.util.List.of(new FocusTarget("commander.command", view.current(), true, true, lastLayout.commandBar())));
                runtime.focus().focus("commander.command", "commander.command");
            }
            return;
        }
        if ((region.equals("pager:prev") || region.equals("pager:next")) && lastLayout != null && lastLayout.mode() == Breakpoints.Mode.NARROW) {
            int totalTabs = registry.visiblePages().size();
            int target = region.equals("pager:next") ? NarrowWindowPager.next(lastLayout.pagerIndex(), totalTabs) : NarrowWindowPager.previous(lastLayout.pagerIndex(), totalTabs);
            java.util.List<CommanderPage> visible = NarrowWindowPager.visiblePage(registry.visiblePages(), target);
            if (!visible.isEmpty() && target != lastLayout.pagerIndex()) { view.pagerIndex(target); navigation.open(visible.get(0).page()); }
        }
    }
    private void releaseCommandLayer() {
        if (commandLayerPushed) { try { runtime.focus().popLayer("commander.command"); } catch (RuntimeException ignored) { } commandLayerPushed = false; }
    }
    private void rememberCommandDraft() { if (commandBar != null && commandBar.focused()) { commandBar.blur(); releaseCommandLayer(); } }
    /** Tab/Shift+Tab cycles the visible tabs in P104's page focus layer; focused tab state survives page navigation. */
    public synchronized boolean cycleTabFocus(boolean forward) {
        if (!attached) return false; java.util.List<CommanderPage> pages = registry.visiblePages(); if (pages.isEmpty()) return false;
        int currentIndex = -1; for (int i = 0; i < pages.size(); i++) if (pages.get(i).page().value().equals(view.focusedTab())) currentIndex = i;
        if (currentIndex < 0) for (int i = 0; i < pages.size(); i++) if (pages.get(i).page().equals(view.current())) currentIndex = i;
        int next = forward ? (currentIndex + 1) % pages.size() : (currentIndex - 1 + pages.size()) % pages.size();
        CommanderPage target = pages.get(next); view.focusedTab(target.page().value());
        if (view.current() != null) {
            String layer = "page:" + view.current().value();
            Rect bounds = lastHits.regions().stream().filter(r -> r.id().equals("tab:" + target.page().value()))
                    .map(HitRegion::bounds).findFirst().orElse(new Rect(8, 8, 80, 24));
            runtime.focus().setTargets(layer, java.util.List.of(new FocusTarget("tab:" + target.page().value(), target.page(), true, false, bounds)));
            runtime.focus().focus(layer, "tab:" + target.page().value());
        }
        return true;
    }
    /**
     * MODAL/POPUP confirmation keys never reach pages/world. The topmost interactive confirmation
     * overlay (command-bar or page-owned, in the real P104 layer order) owns Enter/Esc. Enter only
     * marks the dialog confirmed; a page consumes the one-shot result through its actions on tick.
     */
    public synchronized UiInputReply handleConfirmationInput(InputOwner owner, UiInputEvent event) {
        if (!attached || commandBar == null || dialogs == null) return null;
        String barDialog = commandBar.activeDialog();
        if (!barDialog.isEmpty() && !dialogs.isOpen(barDialog)) commandBar.resolveDialog();
        String id = topConfirmationDialogId();
        if (id.isEmpty()) return null;
        boolean commandBarDialog = id.equals(commandBar.activeDialog());
        if (event != null && event.kind() == com.gtnhrts.rts.api.ui.UiInputKind.KEY_DOWN && event.keyCode() == 1) {
            dialogs.cancel(id);
            if (commandBarDialog) commandBar.resolveDialog();
            return new UiInputReply(true, owner, true, true, false, false, false);
        }
        if (event != null && event.kind() == com.gtnhrts.rts.api.ui.UiInputKind.KEY_DOWN && event.keyCode() == 28) {
            if (dialogs.confirm(id) && commandBarDialog) commandBar.resolveDialog();
            return new UiInputReply(true, owner, true, true, false, false, false);
        }
        return new UiInputReply(false, owner, true, true, false, false, false);
    }
    private String topConfirmationDialogId() {
        Optional<Overlay> top = runtime.layers().topInteractive();
        if (top.isEmpty()) return "";
        Overlay overlay = top.get();
        if (overlay.kind() != OverlayKind.SCREEN_MODAL && overlay.kind() != OverlayKind.POPUP) return "";
        String prefix = "confirm:";
        if (!overlay.id().startsWith(prefix)) return "";
        String id = overlay.id().substring(prefix.length());
        return dialogs.isOpen(id) ? id : "";
    }
    /** P107 host tick -> current page tick; true when the page reports visible local state changed. */
    @Override public synchronized boolean tick(long clientTick) {
        if (!attached || disposed || navigation == null || registry == null) return false;
        try {
            PageId current = navigation.current();
            if (current == null) return false;
            Optional<CommanderPage> page = registry.find(current);
            boolean changed = page.isPresent() && page.get().tick(Math.max(0L, clientTick));
            if (clientTick % 10 == 0) {
                int count = (int) tasks.get().stream().filter(task -> !task.state().isTerminal()).count();
                changed |= count != taskCount;
                taskCount = count;
            }
            return changed;
        } catch (RuntimeException failure) {
            diag("RTS-UI-002", "rts.ui.commander.command.rejected");
        }
        return false;
    }
    /** Host calls this only for a candidate B forwarded by P107/host (never a global listener). */
    public synchronized boolean offerScreenEntry(UiInputEvent event) {
        if (!attached) return false;
        return entry.offer(event, new CommanderEntry.Context(attached, false, runtime.focus().isTextInputFocused(), runtime.ime().isComposing(), InputOwner.WORLD, dialogs.openCount() > 0, false, p -> registry.contains(p)), p -> navigation.open(p));
    }
    @Override public synchronized DrawList buildScene(RenderFrame frame) {
        if (!attached || disposed || frame == null) return new DrawList(java.util.List.of());
        try {
            Viewport viewport = frame.viewport(); double fontScale = frame.theme().metric(ThemeKeys.FONT_SCALE);
            java.util.List<CommanderPage> pages = registry.visiblePages(); PageId current = navigation.current(); if (current == null) current = CommanderNavigation.HOME;
            CommanderLayout.Layout layout = CommanderLayout.compute(viewport, pages, current, view.pagerIndex(), fontScale, expandedRail, frame.window());
            lastLayout = layout;
            view.metrics(viewport.uiWidth(), viewport.uiHeight(), layout.mode()); view.pagerIndex(layout.pagerIndex()); view.current(current); entry.remember(current);
            Canvas2D canvas = new Canvas2D(viewport.uiWidth(), viewport.uiHeight());
            var k = new CommanderWidgets(canvas, frame.theme(), services::label, pointerX, pointerY);
            canvas.clear(k.ink(ThemeKeys.SCRIM));
            canvas.fillRoundRect(layout.window(), k.ink(ThemeKeys.BG_SCREEN), 12);
            canvas.strokeRoundRect(layout.window(), k.ink(ThemeKeys.BORDER), 1, 12);
            CommanderHeader.render(k, layout.header(), navigation.canBack(), navigation.canForward(),
                    registry.contains(new PageId("recipe")), registry.contains(new PageId("settings")), toggleNei != null);
            CommanderTabStrip.render(k, layout, current);
            Optional<CommanderPage> selected = registry.find(current); CommanderPage.PageFrame pf = new CommanderPage.PageFrame(layout.content(), frame.theme(), frame.text(), runtime.revisionNumber());
            if (selected.isPresent()) {
                canvas.pushClip(layout.content());
                try {
                    if (selected.get() instanceof ShelfPage shelf) shelf.render(k, pf);
                    else selected.get().render(canvas, pf);
                }
                catch (RuntimeException failure) { diag("RTS-UI-002", "rts.ui.commander.command.rejected"); canvas.fillRect(layout.content(), frame.theme().argb(ThemeKeys.BG_SCREEN)); canvas.drawText("rts.ui.commander.command.rejected", new Rect(layout.content().x() + 4, layout.content().y() + 4, Math.max(0, layout.content().w() - 8), 20), TextStyle.of(fontScale, frame.theme().argb(ThemeKeys.WARN), false, TextAlign.LEFT)); }
                finally { while (canvas.clipDepth() > 0) canvas.popClip(); }
            }
            Rect foot = layout.footer();
            Rect status = new Rect(foot.x() + 9, foot.y() + 3, layout.commandBar().x() - foot.x() - 20, foot.h() - 6);
            boolean over = k.target(registry.contains(new PageId("tasks")) ? "tab:tasks" : null, status, "rts.ui.commander.hint.control");
            k.icon("LIST", new Rect(status.x(), status.y(), 24, status.h()), 17, over ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED);
            String caption = selected.map(p -> services.label(p.titleKey())).orElse("");
            k.label(caption + "   /   " + services.label("rts.ui.commander.active") + "  " + taskCount,
                    new Rect(status.x() + 28, status.y(), status.w() - 30, status.h()), over ? ThemeKeys.ACCENT : ThemeKeys.TEXT, 1, TextAlign.LEFT);
            k.target("commandBar", layout.commandBar(), "rts.ui.commander.hint.survey");
            if (commandBar != null) commandBar.render(canvas, layout.commandBar(), frame.theme(), fontScale);
            lastHits = k.hits;
            if (!topConfirmationDialogId().isEmpty()) {
                Overlay overlay = runtime.layers().topInteractive().orElseThrow();
                double w = Math.min(300, viewport.uiWidth() - 8);
                double x = (viewport.uiWidth() - w) / 2, y = Math.max(0, viewport.uiHeight() / 2 - 30);
                Rect box = new Rect(x, y, w, 60);
                canvas.clear(k.ink(ThemeKeys.SCRIM));
                k.panel(box);
                canvas.strokeRoundRect(box, frame.theme().argb(ThemeKeys.WARN), 1, 8);
                canvas.drawText(String.valueOf(overlay.data().get("messageKey")), new Rect(x + 10, y + 10, w - 20, 16),
                        TextStyle.of(fontScale, frame.theme().argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                canvas.drawText("rts.ui.commander.confirm.keys", new Rect(x + 10, y + 34, w - 20, 16),
                        TextStyle.of(fontScale, frame.theme().argb(ThemeKeys.ACCENT), false, TextAlign.LEFT));
            } else k.tooltip(layout.window(), frame.text());
            return canvas.finish();
        } catch (RuntimeException failure) { diag("RTS-UI-001", "rts.ui.commander.command.rejected"); return new DrawList(java.util.List.of()); }
    }
    @Override public synchronized void dispose() {
        if (disposed) return; disposed = true;
        if (commandBar != null) commandBar.blur(); releaseCommandLayer();
        if (dialogs != null) dialogs.closeAll();
        if (runtime != null) {
            try { runtime.clearOverlays(CommanderNavigation.HOME); for (InputOwner owner : new InputOwner[]{InputOwner.PAGE, InputOwner.TEXT_FIELD, InputOwner.IME_COMPOSING, InputOwner.MODAL, InputOwner.POPUP}) runtime.unregisterInputConsumer(owner); } catch (RuntimeException ignored) { }
        }
        for (CommanderPage page : registry.visiblePages()) { try { page.dispose(); } catch (RuntimeException ignored) { } }
        attached = false;
    }
    private static UiInputReply world() { return new UiInputReply(false, InputOwner.WORLD, false, false, false, false, false); }
    private void diag(String code, String messageKey) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.commander", code, Severity.WARN, messageKey, "ui-commander", Map.of("reason", code), null, null)); } catch (RuntimeException ignored) { }
    }
}
