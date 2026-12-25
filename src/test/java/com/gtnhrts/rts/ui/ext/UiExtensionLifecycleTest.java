package com.gtnhrts.rts.ui.ext;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class UiExtensionLifecycleTest {
    static final class FakeBackend implements UiBackend {
        final String id; boolean available, throwAttach; int attaches, detaches;
        FakeBackend(String id, boolean available) { this.id = id; this.available = available; }
        @Override public String id() { return id; }
        @Override public boolean available() { return available; }
        @Override public UiState state() { return null; }
        @Override public void attach(UiHost host) { attaches++; if (throwAttach) throw new IllegalStateException("secret"); }
        @Override public void detach() { detaches++; }
        @Override public UiInputReply onInput(UiInputEvent e) { return null; }
        @Override public void tick(long tick) { }
    }
    static final class Host implements UiHost {
        int render, open, close, capture, text, publish, clear;
        @Override public void requestRender() { render++; }
        @Override public void openScreen(PageId p) { open++; }
        @Override public void closeScreen() { close++; }
        @Override public boolean isScreenOpen() { return false; }
        @Override public void capturePointer(boolean on) { capture++; }
        @Override public void setTextInput(boolean on, int x, int y, int w, int h) { text++; }
        @Override public void publish(Overlay o) { publish++; }
        @Override public void clearOverlays(PageId owner) { clear++; }
    }
    private static final com.gtnhrts.rts.api.module.ModuleId MOD = new com.gtnhrts.rts.api.module.ModuleId("mod");

    @Test
    void disableRevokesMountedContributionsReturnsHomeAndRetainsDataThenEnableRevalidates() {
        UiExtensionRegistryTest.Fixture f = new UiExtensionRegistryTest.Fixture(MOD);
        AtomicInteger pageCreated = new AtomicInteger(), pageMounted = new AtomicInteger(), pageUnmounted = new AtomicInteger();
        AtomicInteger panelCreated = new AtomicInteger(), panelClosed = new AtomicInteger();
        f.add(UiExtensionPoints.PAGE, MOD, f.page(MOD, "page", 0, 5, ctx -> {
            pageCreated.incrementAndGet();
            return new UiPageContribution.PageSurface() {
                @Override public void mount() { pageMounted.incrementAndGet(); }
                @Override public void unmount() { pageUnmounted.incrementAndGet(); }
            };
        }), 5);
        f.add(UiExtensionPoints.PANEL, MOD, new UiPanelContribution(new UiPanelContribution.UiPanelId("rts.mod.side"), MOD,
                new PageId("home"), "rts.ui.ext.title", 0, 1, ctx -> {
                    panelCreated.incrementAndGet();
                    return new UiPanelContribution.PanelSurface() { @Override public void close() { panelClosed.incrementAndGet(); } };
                }), 1);
        f.add(UiExtensionPoints.OVERLAY, MOD, f.overlay(MOD, "hud", OverlayKind.HUD, 100.0d, true, Map.of("titleKey", "rts.ui.ext.title")), 1);
        f.add(UiExtensionPoints.COMMAND, MOD, f.command(MOD, "run", List.of("target"), false, true), 1);
        f.rebuild(MOD);
        UiExtensionConflictTest.PagePort pages = new UiExtensionConflictTest.PagePort();
        UiExtensionConflictTest.PanelPort panels = new UiExtensionConflictTest.PanelPort();
        UiExtensionConflictTest.Publisher publisher = new UiExtensionConflictTest.Publisher();
        ModulePageHost pageHost = new ModulePageHost(f.host, pages, f.events::add);
        ModulePanelHost panelHost = new ModulePanelHost(f.host, panels, f.events::add);
        ModuleOverlayHost overlayHost = new ModuleOverlayHost(f.host, publisher, f.events::add);
        ModuleCommandHost commandHost = new ModuleCommandHost(f.host);
        pageHost.refresh(); panelHost.refresh(); overlayHost.refresh();
        PageId page = new PageId("rts.mod.page");
        assertTrue(pageHost.surface(page).isPresent());
        assertEquals(1, pageCreated.get()); assertEquals(1, pageMounted.get());
        assertTrue(panelHost.surface(new UiPanelContribution.UiPanelId("rts.mod.side")).isPresent());
        assertEquals(1, panelCreated.get());
        pages.current = page;
        // Retained UI data lives in existing P104 stores and is not cleared by extension disable.
        PageStateStore state = new PageStateStore(); DraftStore drafts = new DraftStore();
        UiExtensionViewState viewState = new UiExtensionViewState(state, drafts);
        viewState.setTab(page, "details"); viewState.setFilter(page, "q", "kept");
        viewState.editDraft(page, "note", "retained", 1L);
        assertEquals(4, f.host.disable(MOD));
        pageHost.refresh(); panelHost.refresh(); overlayHost.refresh();
        assertTrue(pageHost.activePages().isEmpty());
        assertTrue(panels.panels.isEmpty());
        assertTrue(publisher.layers.isEmpty());
        assertTrue(commandHost.descriptors().isEmpty());
        assertEquals(1, pageUnmounted.get());
        assertEquals(1, pages.navigateHome);
        assertEquals(new PageId("home"), pages.current);
        assertEquals(1, panelClosed.get());
        assertTrue(f.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-002")));
        assertEquals("details", state.state(page).activeTab());
        assertEquals("kept", state.state(page).filters().get("q"));
        assertTrue(drafts.find(page, "note").isPresent());
        assertEquals("rts.mod.run", f.registry.all.get(3).point().id().equals("rts.ui.command") ? "rts.mod.run" : "");
        assertTrue(f.host.enable(MOD));
        pageHost.refresh(); panelHost.refresh(); overlayHost.refresh();
        assertEquals(List.of(page), pageHost.activePages());
        assertEquals(1, pageCreated.get(), "enable must not auto-create an old surface before mount request");
        assertTrue(panelHost.surface(new UiPanelContribution.UiPanelId("rts.mod.side")).isPresent());
        assertEquals(1, publisher.layers.size());
        assertEquals(1, commandHost.descriptors().size());
        assertTrue(pageHost.surface(page).isPresent());
        assertEquals(2, pageCreated.get());
        assertEquals(2, panelCreated.get(), "re-enable revalidates by creating a fresh mounted panel surface; page state/data stays in P104 stores");
    }

    @Test
    void backendSelectionIsSingleAttachIdempotentAndRejectsUnavailableMissingConflictAndAttachFailure() {
        List<DiagnosticEvent> events = new ArrayList<>();
        FakeBackend b1 = new FakeBackend("b1", true), b2 = new FakeBackend("b2", true);
        AtomicReference<String> config = new AtomicReference<>("b1");
        UiBackendRegistry registry = new UiBackendRegistry(List.of(b1, b2), config::get, events::add);
        assertEquals("b1", registry.configuredId());
        assertTrue(registry.restartRequired());
        UiBackendSelection sel = registry.select();
        assertEquals(b1, sel.backend()); assertTrue(sel.uiAvailable());
        Host host = new Host();
        assertTrue(registry.attach(host).uiAvailable());
        assertTrue(registry.attach(host).uiAvailable());
        assertEquals(1, b1.attaches); assertEquals(0, b2.attaches);
        config.set("b2");
        assertFalse(registry.requestRuntimeSwitch("b2"));
        assertSame(b1, registry.select().backend());
        assertEquals("b1", registry.configuredId());
        registry.detach(); registry.detach();
        assertEquals(1, b1.detaches);
        assertEquals(0, host.open + host.publish + host.render);

        FakeBackend unavailable = new FakeBackend("b1", false);
        UiBackendRegistry noUi = new UiBackendRegistry(List.of(unavailable), () -> "b1", events::add);
        UiBackendSelection fallback = noUi.attach(host);
        assertFalse(fallback.uiAvailable()); assertNull(fallback.backend());
        assertEquals("unavailable", fallback.fallback().reason());
        assertEquals("RTS-UI-001", fallback.fallback().code());
        assertEquals(0, unavailable.attaches);
        assertEquals(0, host.open + host.publish + host.render + host.capture + host.text);
        UiBackendSelection none = new UiBackendRegistry(List.of(), () -> "default", events::add).select();
        assertEquals("none", none.fallback().reason());
        UiBackendSelection conflict = new UiBackendRegistry(List.of(b1, b2), () -> "default", events::add).select();
        assertEquals("conflict", conflict.fallback().reason());
        FakeBackend dup1 = new FakeBackend("x", true), dup2 = new FakeBackend("x", true);
        assertEquals("conflict", new UiBackendRegistry(List.of(dup1, dup2), () -> "x", events::add).select().fallback().reason());
        assertEquals("targetMissing", new UiBackendRegistry(List.of(b1), () -> "absent", events::add).select().fallback().reason());
        FakeBackend throwing = new FakeBackend("b1", true); throwing.throwAttach = true;
        UiBackendRegistry failed = new UiBackendRegistry(List.of(throwing), () -> "b1", events::add);
        UiBackendSelection attachFailure = failed.attach(host);
        assertEquals("attachFailed", attachFailure.fallback().reason());
        assertFalse(failed.attached());
        assertEquals(1, throwing.attaches); assertEquals(1, throwing.detaches);
        failed.attach(host);
        assertEquals(1, throwing.attaches, "failed backend is not retried unboundedly");
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-001")));
        assertTrue(events.stream().allMatch(e -> !e.fields().toString().contains("secret")));
    }

    @Test
    void unavailableBackendKeepsExtensionEntriesUnloadedUntilAvailableRestartSelection() {
        UiExtensionRegistryTest.Fixture f = new UiExtensionRegistryTest.Fixture(MOD);
        AtomicInteger created = new AtomicInteger();
        f.add(UiExtensionPoints.PAGE, MOD, f.page(MOD, "page", 0, 1, ctx -> { created.incrementAndGet(); return new UiPageContribution.PageSurface() { }; }), 1);
        FakeBackend off = new FakeBackend("b1", false);
        UiBackendRegistry noUi = new UiBackendRegistry(List.of(off), () -> "b1", f.events::add);
        UiExtensionHost gated = UiExtensionHost.attach(f.registry, MOD, f.states::get, f.allowed::contains, f.events::add, noUi);
        assertTrue(gated.pages().isEmpty());
        assertTrue(gated.commands().isEmpty());
        assertEquals(0, created.get());
        assertEquals(0, off.attaches);
        assertTrue(f.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-001")));
        FakeBackend on = new FakeBackend("b1", true);
        UiBackendRegistry ui = new UiBackendRegistry(List.of(on), () -> "b1", f.events::add);
        UiExtensionHost restarted = UiExtensionHost.attach(f.registry, MOD, f.states::get, f.allowed::contains, f.events::add, ui);
        assertEquals(1, restarted.pages().size());
        assertEquals(0, created.get(), "loading an available backend indexes descriptors but still does not call page factory");
    }
}
