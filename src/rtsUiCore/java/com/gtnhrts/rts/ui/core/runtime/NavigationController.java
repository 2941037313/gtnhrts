package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Pure route and back-stack reducer; invalid opens report RTS-UI-002 and fall back to home or empty. */
public final class NavigationController {
    private final PageRegistry registry;
    private final int maxBackStack;
    private final DiagnosticSink diagnostics;
    private PageId current;
    private final List<PageId> stack = new ArrayList<>();

    public NavigationController(PageRegistry registry, int maxBackStack, DiagnosticSink diagnostics) {
        this.registry = Objects.requireNonNull(registry, "registry");
        if (maxBackStack < 1) throw new IllegalArgumentException("maxBackStack must be positive");
        this.maxBackStack = maxBackStack;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public NavigationState state() { return new NavigationState(current, stack); }

    /** Restores a persisted route snapshot without emitting diagnostics or touching overlays. */
    public void restore(NavigationState state) {
        Objects.requireNonNull(state, "state");
        current = state.current();
        stack.clear(); stack.addAll(state.backStack());
        while (stack.size() > maxBackStack) stack.remove(0);
    }

    /** Returns true only when the visible route changed. */
    public boolean open(PageId requested) {
        if (requested == null || !PageRegistry.isValidPageId(requested.value()) || registry.find(requested).isEmpty()) {
            RuntimeDiag.emit(diagnostics, "RTS-UI-002", "rts.ui.runtime.pageNotFound", RuntimeDiag.fields("page", requested == null ? "" : requested.value()));
            PageId fallback = registry.defaultPage().orElse(null);
            if (Objects.equals(current, fallback)) return false;
            if (current != null) pushCurrent();
            current = fallback;
            return true;
        }
        if (requested.equals(current)) return false;
        if (current != null) pushCurrent();
        current = requested;
        return true;
    }

    public boolean back() {
        if (stack.isEmpty()) return false;
        current = stack.remove(stack.size() - 1);
        return true;
    }

    public boolean close() {
        if (current == null && stack.isEmpty()) return false;
        current = null;
        stack.clear();
        return true;
    }

    public PageId popToEmpty() {
        PageId old = current;
        current = null;
        stack.clear();
        return old;
    }

    private void pushCurrent() {
        stack.add(current);
        while (stack.size() > maxBackStack) stack.remove(0);
    }
}
