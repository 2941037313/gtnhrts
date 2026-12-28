package com.gtnhrts.rts.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.host.McUiBackend;
import com.gtnhrts.rts.ui.host.McUiHost;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.FontRenderer;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** P107/P108 host tick hotfix: real command bridge, render dirty and screen-open lifecycle. */
final class HostTickHotfixTest {
    private static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String text, double scale) { return (text == null ? 0 : text.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
    };

    private static final class FakeBus implements CommandBus {
        int calls;
        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }
        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            calls++;
            return new CommandResult(command.id(), true, "RTS-UI-002", "rts.ui.fixture.pending", Map.of(), 1L);
        }
        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }

    private static final class Scene implements HostSceneBuilder {
        int tickCalls;
        long lastTick = -1L;
        boolean tickChanged;
        @Override public void attach(HostServices services, UiState state) { }
        @Override public DrawList buildScene(RenderFrame frame) { return new DrawList(List.of()); }
        @Override public boolean tick(long clientTick) {
            tickCalls++;
            lastTick = clientTick;
            return tickChanged;
        }
        @Override public void dispose() { }
    }

    private static final class CountingPage implements CommanderPage {
        final PageId id;
        int ticks;
        long lastNow = -1L;
        int value = 7;
        boolean changed;
        CountingPage(String value) { id = new PageId(value); }
        @Override public PageId page() { return id; }
        @Override public String titleKey() { return "rts.ui.fixture.tick"; }
        @Override public int order() { return 0; }
        @Override public void attach(CommanderPageContext context) { }
        @Override public void render(Canvas2D canvas, PageFrame frame) { }
        @Override public boolean tick(long now) { ticks++; lastNow = now; return changed; }
    }

    private static final class Fixture {
        final List<DiagnosticEvent> events = new ArrayList<>();
        final FakeBus bus = new FakeBus();
        final UiRuntime runtime;
        final ThemeStyle theme;
        final HostCommandBridge bridge;
        final HostServices services;
        Fixture() {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d),
                    false, false));
            bridge = new HostCommandBridge(runtime, bus, events::add);
            services = new HostServices(runtime, bridge, theme, TEXT, events::add);
        }
    }

    private static FontRenderer font() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (FontRenderer) ((Unsafe) field.get(null)).allocateInstance(FontRenderer.class);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("cannot allocate test font shim", failure);
        }
    }

    @Test
    void pageSwitchReleasesOnlyLogicalCaptureAndKeepsTheSameHitUnderThePointer() {
        Fixture fx = new Fixture();
        CommanderShell shell = new CommanderShell();
        shell.register(new CountingPage("tasks"));
        McUiHost host = new McUiBackend(fx.services, shell, font(), fx.events::add).host();
        host.updateViewport(1280, 720, 2, .5);
        var frame = new HostSceneBuilder.RenderFrame(host.viewport().viewport(), fx.theme, TEXT, fx.runtime.revisionNumber());
        shell.buildScene(frame);
        Rect tab = shell.lastHits().regions().stream().filter(r -> r.id().equals("tab:tasks")).findFirst().orElseThrow().bounds();
        double x = tab.x() + 8, y = tab.y() + 8;
        host.routeInput(host.input().mouseMove(x, y, 0));
        host.capturePointer(true);
        host.routeInput(host.input().mouseDown(x, y, 0, 0));
        var release = host.routeInput(host.input().mouseUp(x, y, 0, 0));
        assertTrue(release.releasePointer());
        assertFalse(host.pointer().captured());
        assertEquals("tasks", shell.navigation().current().value());
        shell.buildScene(frame);
        assertEquals("tab:tasks", shell.hitRegionAt(x, y).orElseThrow());
        assertEquals("tab:tasks", shell.hoverRegion());
        assertTrue(net.minecraft.client.gui.inventory.GuiContainer.class.isAssignableFrom(com.gtnhrts.rts.ui.host.McUiScreen.class));
    }

    @Test
    void backendTickDrivesRealCommandBridgeIncomingAcceptanceAndClientTickTimeout() {
        Fixture fx = new Fixture();
        Scene scene = new Scene();
        McUiBackend backend = new McUiBackend(fx.services, scene, font(), fx.events::add);
        assertTrue(backend.available());

        backend.tick(500L);
        assertEquals(500L, fx.bridge.currentTick(), "backend tick must drive HostCommandBridge.currentTick");
        UiResult accepted = fx.bridge.submit(new UiCommand("req-1", CommandOrigin.PLAYER_UI, "rts.stop",
                Map.of(), null, false));
        assertTrue(accepted.pending());
        PendingCommand first = fx.runtime.commands().find("req-1").orElseThrow();
        assertEquals(500L, first.submittedAtTick(), "command is stamped with the real client tick, not zero");
        assertEquals(700L, first.deadlineTick(), "200-tick timeout starts from submission, not game boot");
        backend.tick(501L);
        assertTrue(fx.runtime.commands().find("req-1").orElseThrow().pending(), "still pending before deadline");

        fx.bridge.acceptResult(new UiResult("req-1", true, "RTS-UI-002", "rts.ui.fixture.done", false, null, Map.of()));
        assertTrue(fx.runtime.commands().find("req-1").orElseThrow().pending(), "accepted result waits in the queue");
        backend.tick(502L);
        assertFalse(fx.runtime.commands().find("req-1").orElseThrow().pending(), "backend tick drains acceptResult");

        assertTrue(fx.bridge.submit(new UiCommand("req-2", CommandOrigin.PLAYER_UI, "rts.stop",
                Map.of(), null, false)).pending());
        backend.tick(701L);
        assertTrue(fx.runtime.commands().find("req-2").orElseThrow().pending(), "exact deadline is still pending");
        backend.tick(702L);
        PendingCommand timedOut = fx.runtime.commands().find("req-2").orElseThrow();
        assertFalse(timedOut.pending());
        assertEquals("RTS-UI-008", timedOut.result().code());
        assertTrue(fx.events.stream().anyMatch(e -> "RTS-UI-008".equals(e.reasonCode())));
    }

    @Test
    void sceneTickNeedsOpenScreenAndTickChangedRequestsRenderWithoutRevisionBump() {
        Fixture fx = new Fixture();
        Scene scene = new Scene();
        McUiBackend backend = new McUiBackend(fx.services, scene, font(), fx.events::add);
        McUiHost host = backend.host();
        assertTrue(host.available());

        backend.tick(1L);
        assertEquals(0, scene.tickCalls, "never tick the page/scene before the screen opens");
        assertEquals(1L, fx.bridge.currentTick(), "runtime and command track still tick while closed");

        host.onScreenOpened(null);
        assertTrue(host.throttle().dirty(), "opening requests an initial frame");
        backend.tick(2L);
        assertEquals(1, scene.tickCalls);
        assertEquals(2L, scene.lastTick);
        assertTrue(host.throttle().beginFrame(host.tick()));
        assertFalse(host.throttle().dirty());

        backend.tick(3L);
        assertFalse(host.throttle().dirty(), "unchanged tick and revision stay clean");
        scene.tickChanged = true;
        long revisionBefore = fx.runtime.revisionNumber();
        backend.tick(4L);
        assertEquals(revisionBefore, fx.runtime.revisionNumber(), "page-local change does not bump runtime revision");
        assertTrue(host.throttle().dirty(), "scene.tick changed must request redraw");
        assertTrue(host.throttle().beginFrame(host.tick()));
        scene.tickChanged = false;
        backend.tick(5L);
        assertFalse(host.throttle().dirty());

        host.onScreenClosed();
        assertEquals(4, scene.tickCalls);
        backend.tick(6L);
        assertEquals(4, scene.tickCalls, "closed screen must not tick page/scene");
        assertEquals(6L, fx.bridge.currentTick(), "command/runtime tick still advances while closed");
    }

    @Test
    void closingScreenStopsCurrentPageTickAndReopeningRestoresStateWithoutBackgroundTicks() {
        Fixture fx = new Fixture();
        CommanderShell shell = new CommanderShell();
        McUiBackend backend = new McUiBackend(fx.services, shell, font(), fx.events::add);
        assertTrue(backend.available());
        CountingPage page = new CountingPage("rts.fixture.tick");
        assertTrue(shell.register(page));
        assertTrue(shell.navigation().open(page.page()));
        shell.view().current(page.page());
        McUiHost host = backend.host();

        backend.tick(1L);
        assertEquals(0, page.ticks, "page must not tick before the screen opens");
        host.onScreenOpened(null);
        backend.tick(10L);
        assertEquals(1, page.ticks);
        assertEquals(10L, page.lastNow);
        page.value = 42;

        host.onScreenClosed();
        backend.tick(11L);
        backend.tick(12L);
        assertEquals(1, page.ticks, "closed screen stops page.tick growth");
        assertEquals(12L, fx.bridge.currentTick(), "runtime/command tick still advances while closed");

        host.onScreenOpened(null);
        backend.tick(20L);
        assertEquals(2, page.ticks, "reopen resumes the current page tick");
        assertEquals(20L, page.lastNow);
        assertEquals(42, page.value, "page state survives close/reopen");
    }
}
