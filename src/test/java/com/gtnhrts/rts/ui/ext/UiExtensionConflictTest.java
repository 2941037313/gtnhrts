package com.gtnhrts.rts.ui.ext;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.PageDescriptor;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class UiExtensionConflictTest {
    static final class PagePort implements ModulePageHost.PageContainerPort {
        final Map<PageId, PageDescriptor> pages = new LinkedHashMap<>();
        PageId current;
        int navigateHome;
        @Override public boolean register(PageDescriptor d) { return pages.putIfAbsent(d.page(), d) == null; }
        @Override public boolean unregister(PageId page) { return pages.remove(page) != null; }
        @Override public Optional<PageId> currentPage() { return Optional.ofNullable(current); }
        @Override public boolean navigateHome() { current = new PageId("home"); navigateHome++; return true; }
    }
    static final class PanelPort implements ModulePanelHost.PanelContainerPort {
        final Set<String> panels = new LinkedHashSet<>();
        final Set<String> hostPages = new HashSet<>(Set.of("home", "tasks"));
        @Override public boolean hasHostPage(PageId page) { return hostPages.contains(page.value()); }
        @Override public boolean attach(UiPanelContribution.UiPanelId id, PageId hostPage, String titleKey, int order) { return panels.add(id.value()); }
        @Override public boolean detach(UiPanelContribution.UiPanelId id) { return panels.remove(id.value()); }
    }
    static final class Publisher implements ModuleOverlayHost.OverlayPublisher {
        final Map<String, Overlay> layers = new LinkedHashMap<>();
        @Override public boolean publish(Overlay o) { return layers.putIfAbsent(o.id(), o) == null; }
        @Override public boolean remove(String id) { return layers.remove(id) != null; }
        @Override public int clearOwner(PageId owner) {
            int before = layers.size(); layers.values().removeIf(o -> o.owner().equals(owner)); return before - layers.size();
        }
    }

    @Test
    void ownerNamespaceShapeAndAuthorizationRejectionsDoNotChangeExistingImplementations() {
        UiExtensionRegistryTest.Fixture f = new UiExtensionRegistryTest.Fixture(new ModuleIdProvider().mod);
        UiPageContribution good = f.page(f.mod, "page", 0, 5, ctx -> new UiPageContribution.PageSurface() { });
        f.add(UiExtensionPoints.PAGE, f.mod, good, 5);
        f.add(UiExtensionPoints.PAGE, f.mod, new UiPageContribution(new PageId("home"), f.mod, "rts.ui.ext.title", 0, 9,
                ctx -> new UiPageContribution.PageSurface() { }), 9);
        f.add(UiExtensionPoints.PAGE, f.mod, new UiPageContribution(new PageId("rts.other.page"), f.mod, "rts.ui.ext.title", 0, 9,
                ctx -> new UiPageContribution.PageSurface() { }), 9);
        f.add(UiExtensionPoints.PAGE, f.other, f.page(f.other, "page", 0, 9, ctx -> new UiPageContribution.PageSurface() { }), 9);
        f.add(UiExtensionPoints.PANEL, f.mod, new UiPanelContribution(new UiPanelContribution.UiPanelId("rts.mod.side"), f.mod,
                new PageId("bogus"), "rts.ui.ext.title", 0, 1, ctx -> new UiPanelContribution.PanelSurface() { }), 1);
        f.add(UiExtensionPoints.COMMAND, f.mod, new UiCommandContribution("other.action", f.mod, "rts.ui.ext.title", List.of(), false, false), 1);
        f.allowed.remove(f.other);
        f.rebuild(new ModuleIdProvider().mod);
        assertEquals(List.of("rts.mod.page"), f.host.pages().stream().map(c -> c.value().page().value()).toList());
        assertTrue(f.host.panels().isEmpty());
        assertTrue(f.host.commands().isEmpty());
        assertTrue(f.diagnostics("RTS-MOD-010") >= 5);
        // Rejected entries cannot replace the valid first page.
        assertEquals(5, f.host.pages().get(0).priority());
        assertEquals(0, f.host.pages().get(0).value().order());
    }
    private static final class ModuleIdProvider { final com.gtnhrts.rts.api.module.ModuleId mod = new com.gtnhrts.rts.api.module.ModuleId("mod"); }

    @Test
    void factoryAndSurfaceFailuresAreIsolatedOncePerContributionWithoutUnboundedRetry() {
        UiExtensionRegistryTest.Fixture f = new UiExtensionRegistryTest.Fixture(new ModuleIdProvider().mod);
        AtomicInteger goodCreated = new AtomicInteger(), badCreated = new AtomicInteger();
        f.add(UiExtensionPoints.PAGE, f.mod, f.page(f.mod, "good", 0, 5, ctx -> { goodCreated.incrementAndGet(); return new UiPageContribution.PageSurface() { }; }), 5);
        f.add(UiExtensionPoints.PAGE, f.mod, f.page(f.mod, "bad", 1, 4, ctx -> { badCreated.incrementAndGet(); throw new IllegalStateException("secret text"); }), 4);
        f.add(UiExtensionPoints.PANEL, f.mod, new UiPanelContribution(new UiPanelContribution.UiPanelId("rts.mod.bad-panel"), f.mod,
                new PageId("home"), "rts.ui.ext.title", 0, 1, ctx -> { throw new IllegalStateException("boom"); }), 1);
        f.rebuild(new ModuleIdProvider().mod);
        PagePort pages = new PagePort(); pages.current = new PageId("rts.mod.bad");
        ModulePageHost pageHost = new ModulePageHost(f.host, pages, f.events::add);
        pageHost.refresh();
        ModulePanelHost panelHost = new ModulePanelHost(f.host, new PanelPort(), f.events::add);
        panelHost.refresh();
        assertTrue(pageHost.surface(new PageId("rts.mod.good")).isPresent());
        int before = f.events.size();
        assertTrue(pageHost.surface(new PageId("rts.mod.bad")).isEmpty());
        int afterFirst = f.events.size();
        assertTrue(pageHost.surface(new PageId("rts.mod.bad")).isEmpty());
        assertEquals(afterFirst, f.events.size(), "failed factory must not retry");
        assertEquals(1, badCreated.get());
        assertEquals(1, goodCreated.get());
        DiagnosticEvent pageError = f.events.get(afterFirst - 1);
        assertEquals("RTS-MOD-011", pageError.reasonCode());
        assertEquals("rts.ui.ext.contribution.rejected", pageError.operationId());
        assertFalse(pageError.fields().toString().contains("secret text"));
        assertTrue(panelHost.surface(new UiPanelContribution.UiPanelId("rts.mod.bad-panel")).isEmpty());
        assertTrue(panelHost.failed(new UiPanelContribution.UiPanelId("rts.mod.bad-panel")));
        assertTrue(f.events.size() > before);
    }

    @Test
    void overlayFactoryStaticDataSanitizationAndPublisherFailuresFailClosed() {
        UiExtensionRegistryTest.Fixture f = new UiExtensionRegistryTest.Fixture(new ModuleIdProvider().mod);
        AtomicInteger calls = new AtomicInteger();
        f.add(UiExtensionPoints.OVERLAY, f.mod, f.overlay(f.mod, "hud", OverlayKind.HUD, 100.0d, true,
                Map.of("titleKey", "rts.ui.ext.title")), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, f.overlay(f.mod, "token", OverlayKind.HUD, 101.0d, true,
                Map.of("confirmToken", "secret")), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, f.overlay(f.mod, "coords", OverlayKind.MAP_MARKER, 400.0d, false,
                Map.of("x", 1, "y", 2)), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, f.overlay(f.mod, "bad-pass", OverlayKind.NOTIFICATION, 700.0d, true,
                Map.of("titleKey", "rts.ui.ext.title")), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, new UiOverlayContribution("rts.mod.bad-z", f.mod, OverlayKind.POPUP, 800.0d, false,
                () -> Map.of("titleKey", "rts.ui.ext.title")), 2);
        f.add(UiExtensionPoints.OVERLAY, f.mod, new UiOverlayContribution("rts.mod.bad-factory", f.mod, OverlayKind.HUD, 102.0d, true,
                () -> { calls.incrementAndGet(); throw new IllegalStateException("boom"); }), 2);
        f.rebuild(new ModuleIdProvider().mod);
        assertEquals(4, f.host.overlays().size(), "shape-valid descriptors are indexed before factory/data sanitization; invalid pass-through/slot are rejected earlier");
        Publisher publisher = new Publisher();
        ModuleOverlayHost overlays = new ModuleOverlayHost(f.host, publisher, f.events::add);
        overlays.refresh();
        assertEquals(List.of("rts.mod.hud"), publisher.layers.keySet().stream().toList());
        Overlay published = publisher.layers.get("rts.mod.hud");
        assertTrue(published.passThrough());
        assertEquals(OverlayKind.HUD, published.kind());
        assertEquals("rts.ui.ext.title", published.data().get("titleKey"));
        assertEquals(1, calls.get());
        overlays.refresh();
        assertEquals(1, calls.get(), "published contribution is not rebuilt on refresh");
        assertTrue(f.diagnostics("RTS-MOD-010") >= 4);
        assertTrue(f.diagnostics("RTS-MOD-011") >= 1);
        assertEquals(1, overlays.clearOwner());
    }
}
