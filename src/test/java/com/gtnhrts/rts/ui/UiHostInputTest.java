package com.gtnhrts.rts.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostInputBridge;
import com.gtnhrts.rts.ui.host.HostViewport;
import com.gtnhrts.rts.ui.host.PointerCapture;
import com.gtnhrts.rts.ui.host.RenderThrottle;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class UiHostInputTest {
    private static final double[][] CASES = {{480, 270, 1, 1}, {1280, 720, 2, 1}, {1920, 1080, 3, 2},
            {1280, 720, 2, 1.5}, {960, 540, 1, 1.5}, {960, 540, 1, 2}};

    @Test
    void commanderUsesOriginalDesignGridIndependentOfMinecraftGuiScale() {
        var host = new HostViewport(e -> { });
        for (int scale : new int[]{1, 2, 3, 4}) {
            for (int width : new int[]{1280, 1920, 2560}) {
                int height = width * 9 / 16;
                var grid = host.update(width, height, scale, HostViewport.commanderDpr(width, height, scale));
                assertEquals(1280, grid.uiWidth(), .001);
                assertEquals(720, grid.uiHeight(), .001);
                var click = new HostInputBridge(host).mouseDown(width / 2, height / 2, 0, 0);
                assertEquals(640, click.mouseX());
                assertEquals(360, click.mouseY());
            }
        }
    }

    @Test
    void viewportCoversVirtualSizesDprAndScreenUiRoundTripAtSameGeneration() {
        for (double[] c : CASES) {
            List<DiagnosticEvent> events = new ArrayList<>();
            HostViewport host = new HostViewport(events::add);
            Viewport viewport = host.update(c[0], c[1], c[2], c[3]);
            boolean expectFallback = c[0] / (c[2] * c[3]) < 480 || c[1] / (c[2] * c[3]) < 270;
            assertEquals(expectFallback, viewport.fallback());
            if (!expectFallback) {
                assertEquals(c[0] / (c[2] * c[3]), viewport.uiWidth(), 0.0001);
                assertEquals(c[1] / (c[2] * c[3]), viewport.uiHeight(), 0.0001);
            }
            Viewport.Point back = viewport.screenToUi(viewport.uiToScreen(7.5, 13.25).x(),
                    viewport.uiToScreen(7.5, 13.25).y());
            assertEquals(7.5, back.x(), 0.0001);
            assertEquals(13.25, back.y(), 0.0001);
            assertEquals(host.generation(), 1L);
            assertEquals(expectFallback ? 1 : 0, events.size());
            HostInputBridge input = new HostInputBridge(host);
            UiInputEvent click = input.mouseDown(viewport.uiToScreen(7.5, 13.25).x(),
                    viewport.uiToScreen(7.5, 13.25).y(), 0, 3);
            assertEquals(8, click.mouseX());
            assertEquals(13, click.mouseY());
            assertEquals(UiInputKind.MOUSE_DOWN, click.kind());
            assertEquals(3, click.modifiers());
        }
    }

    @Test
    void dimensionScaleDprOrFontChangeRebuildsImmediatelyAndCoordinatesUseNewTransform() {
        List<DiagnosticEvent> events = new ArrayList<>();
        HostViewport host = new HostViewport(events::add);
        host.update(1280, 720, 2, 1);
        HostInputBridge input = new HostInputBridge(host);
        assertEquals(320, input.mouseMove(640, 360, 0).mouseX());
        long oldGeneration = host.generation();
        Viewport rebuilt = host.update(1920, 1080, 1, 2);
        assertTrue(host.generation() > oldGeneration);
        assertEquals(960, rebuilt.uiWidth(), 0.0001);
        UiInputEvent moved = input.mouseMove(960, 540, 2);
        assertEquals(480, moved.mouseX());
        assertEquals(270, moved.mouseY());
        assertEquals(2, moved.modifiers());
        // Fullscreen/font scale are metrics changes: new gui scale takes effect without stale hit geometry.
        host.update(1280, 720, 1, 1);
        assertEquals(640, input.wheel(640, 360, 1, 0).mouseX());
    }

    @Test
    void tooSmallOrInvalidViewportFallsBackOncePerContiguousSegmentAndRecovers() {
        List<DiagnosticEvent> events = new ArrayList<>();
        HostViewport host = new HostViewport(events::add);
        Viewport small = host.update(400, 200, 1, 1);
        assertTrue(small.fallback());
        assertEquals(1, events.size());
        assertEquals("RTS-UI-007", events.get(0).reasonCode());
        assertEquals("ui.host", events.get(0).moduleId());
        assertFalse(events.get(0).fields().containsKey("x"));
        host.update(400, 200, 2, 1);
        assertEquals(1, events.size(), "same contiguous fallback segment emits only once");
        host.update(1280, 720, 2, 1);
        assertEquals(1, events.size());
        host.update(Double.NaN, Double.NEGATIVE_INFINITY, 0, -1);
        assertEquals(2, events.size());
        assertEquals(2, host.fallbackDiagnostics());
        assertThrows(IllegalStateException.class, () -> new HostViewport(e -> { }).viewport());
    }

    @Test
    void keyCodeZeroUsesOnlyCharChannelAndMouseWheelButtonsMapExactlyOnce() {
        HostViewport host = new HostViewport(e -> { });
        host.update(1280, 720, 2, 1);
        HostInputBridge input = new HostInputBridge(host);
        UiInputEvent keyZero = input.keyDown(0, 'a', false, "", 0);
        assertEquals(UiInputKind.CHAR, keyZero.kind());
        assertEquals(0, keyZero.keyCode());
        assertEquals('a', keyZero.ch());
        UiInputEvent typed = input.charTyped('b', true, "b", 1);
        assertEquals(UiInputKind.CHAR, typed.kind());
        assertEquals(0, typed.keyCode());
        assertTrue(typed.composing());
        assertEquals(1, typed.modifiers());
        assertEquals(UiInputKind.TEXT, input.textInput("ni", true, 0).kind());
        assertTrue(input.keyUp(0, 'a', false, "", 0) == null);
        assertEquals(UiInputKind.KEY_DOWN, input.keyDown(30, 'a', false, "", 1).kind());
        UiInputEvent down = input.mouseDown(10, 20, 2, 5);
        assertEquals(UiInputKind.MOUSE_DOWN, down.kind());
        assertEquals(2, down.button());
        assertEquals(5, down.modifiers());
        assertEquals(UiInputKind.MOUSE_UP, input.mouseUp(10, 20, 2, 0).kind());
        UiInputEvent wheel = input.wheel(10, 20, -3, 0);
        assertEquals(UiInputKind.WHEEL, wheel.kind());
        assertEquals(-3, wheel.wheel());
        assertEquals(UiInputKind.FOCUS_LOST, input.focusLost().kind());
        assertThrows(IllegalArgumentException.class, () -> input.textInput(null, false, 0));
    }

    @Test
    void renderRequestsCoalesceIntoAtMostOneBuildPerTickAndDirtyDoesNotBuildInConstructor() {
        RenderThrottle throttle = new RenderThrottle();
        assertFalse(throttle.dirty());
        assertFalse(throttle.beginFrame(1L));
        for (int i = 0; i < 20; i++) throttle.requestRender();
        assertTrue(throttle.dirty());
        assertTrue(throttle.beginFrame(1L));
        assertFalse(throttle.dirty());
        assertFalse(throttle.beginFrame(1L));
        throttle.requestRender();
        assertFalse(throttle.beginFrame(1L), "at most one frame build per tick");
        assertTrue(throttle.beginFrame(2L));
        assertEquals(2, throttle.builds());
        assertThrows(IllegalArgumentException.class, () -> throttle.beginFrame(-1L));
    }

    @Test
    void focusLossOrCloseResetsTransientPointerPressedHoverDragAndNeverResumesOldDrag() {
        PointerCapture pointer = new PointerCapture();
        pointer.capture(true);
        pointer.mouseDown(0);
        pointer.mouseDown(1);
        pointer.hover(42);
        pointer.beginDrag(7);
        assertTrue(pointer.captured());
        assertTrue(pointer.pressed(0));
        assertEquals(7, pointer.dragId());
        pointer.resetTransient();
        assertFalse(pointer.captured());
        assertFalse(pointer.pressed(0));
        assertFalse(pointer.pressed(1));
        assertEquals(-1, pointer.dragId());
        assertEquals(-1, pointer.hoverId());
        assertEquals(0, pointer.pressedMask());
        assertThrows(IllegalArgumentException.class, () -> pointer.beginDrag(3));
        assertThrows(IllegalArgumentException.class, () -> pointer.mouseDown(3));
        pointer.capture(true);
        pointer.mouseDown(2);
        pointer.mouseUp(2);
        pointer.capture(false);
        assertFalse(pointer.captured());
    }

    @Test
    void hostCommandBridgeUsesTrackerForIdempotencyOriginValidationAndTimeoutWithoutRetry() {
        List<DiagnosticEvent> events = new ArrayList<>();
        UiRuntime runtime = new UiRuntime(UiRuntimeConfig.standard(),
                new SessionView("w", 0, true, UUID.fromString("00000000-0000-0000-0000-000000000001"), "fixture", false, 1L), null, events::add);
        final int[] calls = {0}; final RtsCommand[] sent = {null}; final Map<?,?>[] attrs = {null};
        CommandBus bus = new CommandBus() {
            public CommandResult execute(RtsCommand c) { return execute(c, Map.of()); }
            public CommandResult execute(RtsCommand c, Map<String, String> a) {
                calls[0]++; sent[0] = c; attrs[0] = a;
                return new CommandResult(c.id(), true, "", "", Map.of("k", "v"), 1L);
            }
            public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
        };
        HostCommandBridge bridge = new HostCommandBridge(runtime, bus, events::add);
        UiCommand command = new UiCommand("req-1", CommandOrigin.PLAYER_UI, "rts.stop", Map.of("a", "b"), "synthetic-token", false);
        UiResult accepted = bridge.submit(command);
        assertTrue(accepted.ok()); assertTrue(accepted.pending()); assertEquals(1, calls[0]); assertEquals("rts.stop", sent[0].name());
        assertEquals(CommandOrigin.PLAYER_UI, sent[0].origin()); assertEquals("b", sent[0].args().get("a")); assertEquals("synthetic-token", attrs[0].get("confirmToken"));
        assertTrue(runtime.commands().hasPending());
        UiResult duplicate = bridge.submit(command);
        assertFalse(duplicate.ok()); assertFalse(duplicate.pending()); assertEquals("RTS-UI-003", duplicate.code()); assertEquals(1, calls[0], "same requestId still pending must not resend");
        UiResult invalidOrigin = bridge.submit(new UiCommand("req-2", CommandOrigin.MODULE, "rts.stop", Map.of(), null, false));
        assertFalse(invalidOrigin.ok()); assertEquals("RTS-UI-003", invalidOrigin.code()); assertEquals(1, calls[0]);
        UiResult invalidName = bridge.submit(new UiCommand("req-3", CommandOrigin.PLAYER_UI, "Bad Type", Map.of(), null, false));
        assertFalse(invalidName.ok()); assertEquals("RTS-UI-003", invalidName.code()); assertEquals(1, calls[0]);
        bridge.acceptResult(new UiResult("req-1", true, "RTS-X", "key", false, null, Map.of()));
        assertTrue(runtime.commands().hasPending(), "cross-thread result waits for the client tick");
        assertTrue(bridge.tick(1L).isEmpty());
        assertEquals(false, runtime.commands().find("req-1").orElseThrow().pending());
        runtime.commands().begin(new UiCommand("req-timeout", CommandOrigin.HOTKEY, "rts.stop", Map.of(), null, true), 1L, runtime.revisionNumber());
        List<com.gtnhrts.rts.ui.core.runtime.PendingCommand> settled = bridge.tick(201L);
        assertEquals(1, settled.size()); assertEquals("RTS-UI-008", settled.get(0).result().code()); assertFalse(settled.get(0).pending());
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-008")));
        assertEquals(1, calls[0], "timeout never resends");
    }
}
