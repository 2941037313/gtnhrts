package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.ui.UiSnapshot;
import com.gtnhrts.rts.api.ui.UiState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure single-threaded UI state owner and reducer; rendering, layout hit tests and world actions stay outside. */
public final class UiRuntime implements UiState {
    private final UiRuntimeConfig config; private final DiagnosticSink diagnostics; private final UiStateRepository repository;
    private final PageRegistry registry = new PageRegistry(); private final NavigationController navigation;
    private final LayerStack layers = new LayerStack(); private final FocusManager focus = new FocusManager();
    private final ScrollStore scroll = new ScrollStore(); private final PageStateStore pageState = new PageStateStore();
    private final DraftStore drafts = new DraftStore(); private final CommandTracker commands;
    private final ImeState ime = new ImeState(); private final InputRouter router;
    private SessionView session; private long revision;

    public UiRuntime(UiRuntimeConfig config, SessionView session, UiStateRepository repository, DiagnosticSink diagnostics) {
        this.config = Objects.requireNonNull(config); this.session = Objects.requireNonNull(session);
        this.repository = repository; this.diagnostics = Objects.requireNonNull(diagnostics);
        this.navigation = new NavigationController(registry, config.maxBackStack(), diagnostics);
        this.commands = new CommandTracker(config, diagnostics);
        this.router = new InputRouter(layers, focus, ime, diagnostics, () -> navigation.state().hasPage());
        if (repository != null) {
            UiStateRepository.LoadResult nav = repository.load("navigation");
            if (nav.present() && !nav.readOnly() && nav.snapshot() != null) navigation.restore(new NavigationState(nav.snapshot().currentPage(), nav.snapshot().backStack()));
            PageId cur = navigation.state().current();
            if (cur != null) focus.pushLayer("page:" + cur.value());
        }
    }
    public NavigationController navigation() { return navigation; }
    public LayerStack layers() { return layers; }
    public FocusManager focus() { return focus; }
    public ScrollStore scroll() { return scroll; }
    public PageStateStore pageState() { return pageState; }
    public DraftStore drafts() { return drafts; }
    public CommandTracker commands() { return commands; }
    public ImeState ime() { return ime; }
    public long revisionNumber() { return revision; }
    @Override public String revision() { return Long.toString(revision); }
    @Override public UiSnapshot snapshot() {
        Map<String, Object> sections = new LinkedHashMap<>();
        sections.put("route", navigation.state()); sections.put("layers", layers.overlays());
        sections.put("focus", Optional.ofNullable(focus.focused().orElse(null)));
        sections.put("scroll", scroll.all()); sections.put("pageState", pageState.all());
        sections.put("drafts", drafts.all()); sections.put("commands", commands.all()); sections.put("pages", registry.all());
        return new UiSnapshot(revision(), session, sections);
    }
    public UiState state() { return this; }
    private void bump() { if (revision == Long.MAX_VALUE) throw new IllegalStateException("ui revision exhausted"); revision++; }

    public boolean registerPage(PageDescriptor descriptor) {
        if (!registry.register(descriptor)) return false;
        if (repository != null) {
            String name = pageName(descriptor.page());
            UiStateRepository.LoadResult loaded = repository.load(name);
            UiStateSnapshot s = loaded.snapshot();
            if (loaded.present() && !loaded.readOnly() && s != null && s.pageState() != null) {
                pageState.restore(s.pageState());
                for (ScrollState sc : s.scrolls()) scroll.restore(sc);
                for (DraftStore.DraftRecord d : s.drafts()) drafts.restore(d);
            }
        }
        bump(); return true;
    }
    public boolean registerInputConsumer(InputOwner owner, InputConsumer consumer) { return router.registerConsumer(owner, consumer); }
    public boolean unregisterInputConsumer(InputOwner owner) { return router.unregisterConsumer(owner); }
    public InputRouter inputRouter() { return router; }
    public UiInputReply onInput(UiInputEvent event) { return router.onInput(event); }
    private String pageName(PageId p) { return p.value(); }
    private void leave(PageId old) {
        if (old == null) return;
        String layer = "page:" + old.value();
        if (focus.activeLayer().map(layer::equals).orElse(false)) { Optional<FocusTarget> f = focus.focused(); if (f.isPresent()) pageState.setFocused(old, f.get().id()); }
        focus.popLayer(layer);
        for (Overlay o : layers.overlays()) if (o.owner().equals(old)) { layers.remove(o.id()); if (!o.passThrough()) focus.removeLayer("overlay:" + o.id()); }
    }
    private void enter(PageId p) {
        if (p == null) return;
        String layer = "page:" + p.value(); focus.pushLayer(layer);
        String saved = pageState.state(p).focusedTargetId(); if (!saved.isEmpty()) focus.focus(layer, saved);
    }
    /** Opens a registered page. Rejected invalid routes emit RTS-UI-002 inside navigation and only bump revision if the visible route actually changed. */
    public boolean openPage(PageId page) {
        PageId old = navigation.state().current();
        if (!navigation.open(page)) return false;
        PageId now = navigation.state().current();
        leave(old); enter(now); router.onPageChanged(); bump(); return true;
    }
    /** Pops one page; root back returns false so the host decides whether to close the screen. */
    public boolean back() {
        PageId old = navigation.state().current();
        if (!navigation.back()) return false;
        leave(old); enter(navigation.state().current()); router.onPageChanged(); bump(); return true;
    }
    public boolean publishOverlay(Overlay overlay) {
        Overlay old = layers.overlays().stream().filter(o -> o.id().equals(overlay.id())).findFirst().orElse(null);
        if (!layers.publish(overlay)) return false;
        String id = overlay.id();
        if (overlay.passThrough()) focus.removeLayer("overlay:" + id); else { focus.pushLayer("overlay:" + id); if (overlay.kind() == com.gtnhrts.rts.api.ui.OverlayKind.SCREEN_MODAL || overlay.kind() == com.gtnhrts.rts.api.ui.OverlayKind.POPUP) router.onModalOpened(); }
        bump(); return true;
    }
    public boolean removeOverlay(String id) {
        Overlay old = layers.overlays().stream().filter(o -> o.id().equals(id)).findFirst().orElse(null);
        if (!layers.remove(id)) return false;
        if (!old.passThrough()) focus.removeLayer("overlay:" + id);
        bump(); return true;
    }
    public int clearOverlays(PageId owner) {
        List<Overlay> removed = new ArrayList<>(); for (Overlay o : layers.overlays()) if (o.owner().equals(owner)) removed.add(o);
        int n = layers.clearOwner(owner); for (Overlay o : removed) if (!o.passThrough()) focus.removeLayer("overlay:" + o.id());
        if (n > 0) bump(); return n;
    }
    public ScrollState measure(PageId page, String region, int viewport, int content) { ScrollState s = scroll.measure(page, region, viewport, content); bump(); return s; }
    public ScrollState scrollBy(PageId page, String region, int delta) { ScrollState s = scroll.scrollBy(page, region, delta); bump(); return s; }
    public ScrollState scrollTo(PageId page, String region, int offset) { ScrollState s = scroll.scrollTo(page, region, offset); bump(); return s; }
    public DraftStore.DraftRecord editDraft(PageId page, String fieldId, String content, long tick) { DraftStore.DraftRecord r = drafts.edit(page, fieldId, content, tick); bump(); return r; }
    public Optional<DraftStore.DraftRecord> beginDraftSubmit(PageId page, String fieldId, String requestId, long tick) { Optional<DraftStore.DraftRecord> r = drafts.beginSubmit(page, fieldId, requestId, tick); if (r.isPresent()) bump(); return r; }
    public boolean updateSession(SessionView next) { Objects.requireNonNull(next); if (session.equals(next)) return false; session = next; bump(); return true; }
    public List<PendingCommand> tick(long tick) { List<PendingCommand> settled = commands.tick(tick); if (!settled.isEmpty()) bump(); return settled; }
    /** Persists navigation and every registered page slice. Returns false if any slice could not be saved; memory state is retained for retry. */
    public boolean flush() {
        if (repository == null) return false;
        boolean ok = repository.save(UiStateSnapshot.navigation(navigation.state().current(), navigation.state().backStack()));
        Set<PageId> pages = new LinkedHashSet<>(); for (PageDescriptor d : registry.all()) pages.add(d.page()); for (PageState p : pageState.all()) pages.add(p.page());
        for (PageId page : pages) {
            List<ScrollState> ss = new ArrayList<>(); for (ScrollState s : scroll.all()) if (s.page().equals(page)) ss.add(s);
            List<DraftStore.DraftRecord> ds = new ArrayList<>(); for (DraftStore.DraftRecord d : drafts.all()) if (d.page().equals(page)) ds.add(d);
            ok &= repository.save(UiStateSnapshot.page(pageState.state(page), ss, ds));
        }
        return ok;
    }
}

/** Package-private diagnostic helper: stable code/key plus whitelisted id fields only. atMs/seq stay zero for P010. */
final class RuntimeDiag {
    private RuntimeDiag() { }
    static Map<String, String> fields(String k, String v) { Map<String, String> m = new LinkedHashMap<>(); m.put(k, v == null ? "" : v); return m; }
    static void emit(DiagnosticSink sink, String code, String messageKey, Map<String, String> fields) {
        Map<String, String> f = new LinkedHashMap<>(fields); f.put("messageKey", messageKey);
        try { sink.emit(new DiagnosticEvent(0L, 0L, "ui.runtime", code, code.endsWith("-008") ? Severity.WARN : Severity.WARN, "ui.runtime", "ui", f, null, null)); }
        catch (Throwable ignored) { }
    }
}
