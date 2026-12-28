package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Thin adapter over P104 NavigationController/UiRuntime; never keeps a competing back stack. */
public final class CommanderNavigation {
    public static final PageId HOME = new PageId("home");
    private final UiRuntime runtime; private final CommanderPageRegistry registry; private final CommanderViewState view; private final DiagnosticSink diagnostics;
    private final java.util.Deque<PageId> forward = new java.util.ArrayDeque<>();
    public CommanderNavigation(UiRuntime runtime, CommanderPageRegistry registry, CommanderViewState view, DiagnosticSink diagnostics) {
        this.runtime = Objects.requireNonNull(runtime); this.registry = Objects.requireNonNull(registry); this.view = Objects.requireNonNull(view); this.diagnostics = Objects.requireNonNull(diagnostics);
    }
    public PageId current() { PageId now = runtime.navigation().state().current(); if (now == null || !registry.contains(now)) return null; return now; }
    public List<CommanderPage> pages() { return registry.visiblePages(); }
    public boolean open(PageId requested) {
        PageId target = requested;
        if (target == null || !registry.contains(target)) { if (requested != null) diag(requested.value()); target = HOME; }
        boolean changed = runtime.openPage(target);
        if (changed) forward.clear();
        PageId now = runtime.navigation().state().current();
        if (now == null || !registry.contains(now)) { runtime.openPage(HOME); now = runtime.navigation().state().current(); }
        view.current(now); return changed;
    }
    public boolean canBack() { return !runtime.navigation().state().backStack().isEmpty(); }
    public boolean canForward() { return !forward.isEmpty() && registry.contains(forward.peek()); }
    public boolean forward() {
        if (!canForward()) return false;
        boolean moved = runtime.openPage(forward.pop());
        view.current(current());
        return moved;
    }
    public boolean back() {
        PageId previous = current();
        boolean moved = runtime.back();
        if (moved && previous != null) forward.push(previous);
        PageId now = current();
        if (now == null) { now = HOME; runtime.openPage(HOME); moved = true; }
        view.current(now);
        return moved;
    }
    private void diag(String page) { try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.commander", "RTS-UI-002", Severity.WARN, "rts.ui.commander.command.rejected", "ui-commander", Map.of("page", page), null, null)); } catch (RuntimeException ignored) { } }
}
