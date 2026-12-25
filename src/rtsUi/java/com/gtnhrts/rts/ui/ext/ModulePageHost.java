package com.gtnhrts.rts.ui.ext;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;

/**
 * Registers extension pages through an explicit page-container port. P108 is not present on
 * baseline; P104PagePort is a legacy register-only adapter (no unregister exists in P104).
 */
public final class ModulePageHost {
    public interface PageContainerPort {
        boolean register(PageDescriptor descriptor);
        boolean unregister(PageId page);
        Optional<PageId> currentPage();
        boolean navigateHome();
    }
    /** Legacy P104 adapter: can register pages but cannot revoke them; documented seam limitation. */
    public static final class P104PagePort implements PageContainerPort {
        private final UiRuntime runtime;
        public P104PagePort(UiRuntime runtime) { this.runtime = Objects.requireNonNull(runtime, "runtime"); }
        @Override public boolean register(PageDescriptor descriptor) { return runtime.registerPage(descriptor); }
        @Override public boolean unregister(PageId page) { return false; }
        @Override public Optional<PageId> currentPage() { return Optional.ofNullable(runtime.navigation().state().current()); }
        @Override public boolean navigateHome() { return runtime.openPage(new PageId("home")); }
    }
    private final UiExtensionHost host;
    private final PageContainerPort port;
    private final DiagnosticSink diagnostics;
    private final LinkedHashMap<PageId, UiPageContribution> registered = new LinkedHashMap<>();
    private final Map<PageId, UiPageContribution.PageSurface> surfaces = new LinkedHashMap<>();
    private final Set<PageId> failed = new HashSet<>();
    public ModulePageHost(UiExtensionHost host, PageContainerPort port, DiagnosticSink diagnostics) {
        this.host = Objects.requireNonNull(host, "host"); this.port = Objects.requireNonNull(port, "port"); this.diagnostics = diagnostics;
    }
    /** Idempotent reconcile: register new pages, revoke pages no longer contributed by enabled modules. */
    public void refresh() {
        LinkedHashMap<PageId, UiPageContribution> desired = new LinkedHashMap<>();
        for (Contribution<UiPageContribution> c : host.pages()) desired.put(c.value().page(), c.value());
        for (PageId page : new ArrayList<>(registered.keySet())) {
            if (desired.containsKey(page)) continue;
            if (!port.unregister(page)) diag("RTS-MOD-011", "pageUnregisterUnsupported", page.value());
            UiPageContribution.PageSurface surface = surfaces.remove(page);
            if (surface != null) { try { surface.unmount(); } catch (RuntimeException failure) { diag("RTS-MOD-011", "pageUnmountFailed", page.value()); } }
            registered.remove(page); failed.remove(page);
            if (port.currentPage().map(page::equals).orElse(false)) {
                boolean wentHome = port.navigateHome();
                diag("RTS-UI-002", wentHome ? "extensionPageClosedHome" : "extensionPageClosedHomeUnavailable", page.value());
            }
        }
        for (UiPageContribution page : desired.values()) {
            if (registered.containsKey(page.page())) continue;
            try {
                PageDescriptor descriptor = new PageDescriptor(page.page(), page.titleKey(), null, Math.max(0, page.order()), false);
                if (port.register(descriptor)) registered.put(page.page(), page);
                else diag("RTS-MOD-010", "pageRegisterRejected", page.page().value());
            } catch (RuntimeException failure) { diag("RTS-MOD-011", "pageRegisterFailed", page.page().value()); }
        }
    }
    /** Factory is called at most once per mounted page; a failure leaves a diagnostic placeholder. */
    public Optional<UiPageContribution.PageSurface> surface(PageId page) {
        if (page == null) return Optional.empty();
        UiPageContribution.PageSurface existing = surfaces.get(page);
        if (existing != null) return Optional.of(existing);
        if (failed.contains(page)) return Optional.empty();
        UiPageContribution contribution = registered.get(page);
        if (contribution == null) return Optional.empty();
        try {
            UiPageContribution.PageSurface surface = contribution.factory().create(
                    new UiPageContribution.PageContext(contribution.owner(), page));
            if (surface == null) throw new IllegalStateException("null surface");
            surface.mount();
            surfaces.put(page, surface); return Optional.of(surface);
        } catch (RuntimeException failure) {
            failed.add(page); diag("RTS-MOD-011", "pageFactoryFailed", page.value()); return Optional.empty();
        }
    }
    public List<PageId> activePages() {
        List<PageId> list = new ArrayList<>(registered.keySet());
        list.sort(Comparator.comparingInt((PageId p) -> registered.get(p).order()).thenComparing(PageId::value));
        return List.copyOf(list);
    }
    public boolean failed(PageId page) { return failed.contains(page); }
    public void close() {
        for (Map.Entry<PageId, UiPageContribution.PageSurface> e : surfaces.entrySet()) {
            try { e.getValue().unmount(); } catch (RuntimeException ignored) { }
        }
        surfaces.clear();
        for (PageId page : new ArrayList<>(registered.keySet())) if (port.unregister(page)) registered.remove(page);
    }
    private void diag(String code, String reason, String page) {
        if (diagnostics == null) return;
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.ext", code, Severity.WARN,
                "rts.ui.ext." + (code.equals("RTS-UI-002") ? "page.unavailable" : "contribution.rejected"), "ui-ext",
                Map.of("reason", reason, "page", page), null, null)); } catch (RuntimeException ignored) { }
    }
}
