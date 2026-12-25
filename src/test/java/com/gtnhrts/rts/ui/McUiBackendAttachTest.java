package com.gtnhrts.rts.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiState;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.host.McUiBackend;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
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

final class McUiBackendAttachTest {
    private static final TextMeasurer TEXT = new TextMeasurer() {
        public double width(String text, double scale) { return (text == null ? 0 : text.length()) * 6.0d * scale; }
        public double lineHeight(double scale) { return 9.0d * scale; }
        public double charWidth(int cp, double scale) { return 6.0d * scale; }
    };
    private static final class Fixture {
        final List<DiagnosticEvent> events = new ArrayList<>(); final ThemeStyle theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
        final UiRuntime runtime; final HostServices services;
        Fixture() {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true, new UUID(0, 1), "fixture", false, 1L), null, events::add);
            CommandBus bus = new CommandBus() {
                public CommandResult execute(RtsCommand c) { throw new AssertionError("not called"); }
                public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
            };
            services = new HostServices(runtime, new HostCommandBridge(runtime, bus, events::add), theme, TEXT, events::add);
        }
    }
    private static final class Scene implements HostSceneBuilder {
        int attachCount; boolean attached; boolean disposed; boolean fail; HostServices attachedServices; UiState attachedState;
        public void attach(HostServices services, UiState state) { attachCount++; if (fail) throw new IllegalStateException("synthetic attach failure"); attached = true; attachedServices = services; attachedState = state; }
        public DrawList buildScene(RenderFrame frame) { Canvas2D c = new Canvas2D(frame.viewport().uiWidth(), frame.viewport().uiHeight()); c.fillRect(new com.gtnhrts.rts.api.ui.Rect(0, 0, 12, 12), frame.theme().argb(ThemeKeys.BG_PANEL)); return c.finish(); }
        public void dispose() { disposed = true; }
    }
    private static FontRenderer font() {
        try { Field f = Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); return (FontRenderer) ((Unsafe) f.get(null)).allocateInstance(FontRenderer.class); }
        catch (ReflectiveOperationException failure) { throw new AssertionError("cannot allocate test font shim", failure); }
    }
    @Test
    void backendAttachesSceneExactlyOnceWithWhitelistedServicesAndThenBecomesAvailable() {
        Fixture fx = new Fixture(); Scene scene = new Scene();
        McUiBackend backend = new McUiBackend(fx.services, scene, font(), fx.events::add);
        assertEquals(1, scene.attachCount); assertTrue(scene.attached); assertSame(fx.services, scene.attachedServices); assertSame(fx.runtime.state(), scene.attachedState);
        assertTrue(backend.available()); assertEquals(McUiBackend.ID, backend.id()); assertSame(fx.runtime.state(), backend.state());
        DrawList list = scene.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(480, 270, 1, 1), fx.theme, TEXT, fx.runtime.revisionNumber()));
        assertFalse(list.isEmpty());
        backend.attach(null); backend.attach(null); backend.setEnabled(false); assertFalse(backend.available()); backend.setEnabled(true); assertTrue(backend.available());
        backend.tick(1L); backend.detach(); assertEquals(1, scene.attachCount, "attach/detach/enable operations must never duplicate scene attach");
        assertFalse(scene.disposed, "live scene is not disposed by detach");
    }
    @Test
    void attachFailureFailsClosedUnavailableWithSingleDiagnosticAndCleansPartialScene() {
        Fixture fx = new Fixture(); Scene scene = new Scene(); scene.fail = true;
        McUiBackend backend = new McUiBackend(fx.services, scene, font(), fx.events::add);
        assertEquals(1, scene.attachCount); assertTrue(scene.disposed); assertFalse(backend.available()); assertNull(backend.host());
        backend.attach(null); backend.tick(1L); backend.detach(); assertEquals(1, scene.attachCount); assertFalse(backend.available());
        var event = fx.events.stream().filter(e -> e.reasonCode().equals("RTS-UI-001")).findFirst().orElseThrow();
        assertEquals("ui.host", event.moduleId()); assertEquals("rts.ui.host.backendUnavailable", event.operationId()); assertEquals("sceneAttachFailed", event.fields().get("reason"));
        assertEquals(1, fx.events.stream().filter(e -> e.reasonCode().equals("RTS-UI-001")).count());
    }
    @Test
    void missingFontNeverAttachesSceneAndRemainsUnavailable() {
        Fixture fx = new Fixture(); Scene scene = new Scene();
        McUiBackend backend = new McUiBackend(fx.services, scene, null, fx.events::add);
        assertEquals(0, scene.attachCount); assertFalse(backend.available()); assertNull(backend.host());
        assertTrue(fx.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-001") && "fontUnavailable".equals(e.fields().get("reason"))));
    }
}
