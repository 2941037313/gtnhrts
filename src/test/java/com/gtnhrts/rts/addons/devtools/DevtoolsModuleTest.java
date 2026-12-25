package com.gtnhrts.rts.addons.devtools;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.core.event.*;
import com.gtnhrts.rts.core.replay.*;
import java.util.*;
import org.junit.jupiter.api.Test;
final class DevtoolsModuleTest {
    @Test void defaultDisabledHasNoRecorderOrSubscriptionAndCapturesOnlyWhileEnabled() {
        InMemoryEventBus bus = new InMemoryEventBus(); DevtoolsModule module = new DevtoolsModule(bus, 10);
        assertFalse(module.enabled()); assertTrue(module.recorder().isEmpty()); assertTrue(module.view().isEmpty());
        bus.publish(new EventDraft(1, "task", "task-1", 1, Map.of("operationKey", "before-enable")));
        assertTrue(module.enable()); assertTrue(module.enabled());
        TraceRecorder first = module.recorder().orElseThrow(); assertTrue(first.attached());
        assertFalse(module.enable());
        bus.publish(new EventDraft(2, "task", "task-1", 2, Map.of("operationKey", "after-enable", "note", "Bearer RAW_TOKEN_141")));
        assertEquals(1, first.size());
        assertTrue(module.emitDiagnostic(new DiagnosticEvent(0, 0, "core", "RTS-TEST-1", Severity.INFO, null, "session",
                Map.of("messageKey", "rts.devtools.ok", "token", "RAW_DIAG_SECRET_141"), null, null)));
        assertEquals(2, first.size());
        ReplayTrace snapshot = first.snapshot("captured");
        ReplayEvent task = snapshot.events().get(0);
        assertEquals("after-enable", task.redactedFields().get("operationKey"));
        assertEquals("***", task.redactedFields().get("note"));
        String jsonl = snapshot.toJsonl();
        assertFalse(jsonl.contains("RAW_TOKEN_141")); assertFalse(jsonl.contains("RAW_DIAG_SECRET_141"));
        assertFalse(jsonl.contains("token")); assertTrue(jsonl.contains("rts.devtools.ok"));
        assertEquals(2, snapshot.events().size());
        assertTrue(module.disable()); assertFalse(module.enabled()); assertFalse(first.attached());
        assertTrue(module.view().isEmpty());
        bus.publish(new EventDraft(3, "task", "task-1", 3, Map.of("operationKey", "after-disable")));
        assertEquals(2, first.size(), "disabled has no subscriber");
        assertFalse(module.emitDiagnostic(new DiagnosticEvent(0, 0, "core", "RTS-X", Severity.INFO, null, "s", Map.of(), null, null)));
        assertFalse(module.disable());
        assertTrue(module.enable()); assertEquals(0, module.recorder().orElseThrow().size(), "new session ring starts empty");
        assertTrue(module.disable()); bus.close();
    }
    @Test void controllerRequiresConfirmationAndCapWhileCommandIsNotExposedWhenDisabled() {
        InMemoryEventBus bus = new InMemoryEventBus(); DevtoolsModule module = new DevtoolsModule(bus, 4);
        DevtoolsCommand command = new DevtoolsCommand(module); ReplayController controller = new ReplayController(module, new com.gtnhrts.rts.core.replay.ReplayPlayer(), 4096);
        assertEquals("DEVTOOLS_DISABLED", command.execute("record").code());
        assertThrows(IllegalStateException.class, () -> controller.export("t", true));
        module.enable();
        assertEquals("RECORDING", command.execute("record").code());
        bus.publish(new EventDraft(5, "instruction", "task-1", 1, Map.of("operationKey", "op-1", "note", "Authorization: Bearer RAW_141")));
        assertThrows(IllegalArgumentException.class, () -> controller.export("t", false));
        String exported = controller.export("t", true);
        assertTrue(exported.contains("\"formatVersion\":1")); assertFalse(exported.contains("RAW_141"));
        DevtoolsCommand.Result needsConfirm = command.execute("export");
        assertTrue(needsConfirm.confirmationRequired()); assertEquals("CONFIRM_REQUIRED", needsConfirm.code());
        assertEquals("EXPORTED", command.execute("export", "confirm").code());
        assertEquals("REPLAYED", command.execute("replay", "smoke").code());
        assertEquals("FAULT_ARMED", command.execute("fault", "WINDOW_REUSE", "window-1", "2").code());
        assertEquals("INVALID_FAULT", command.execute("fault", "NOT_A_KIND", "x", "1").code());
        assertThrows(IllegalArgumentException.class, () -> new ReplayController(module, new com.gtnhrts.rts.core.replay.ReplayPlayer(), 16).export("tiny", true));
        assertEquals("STOPPED", command.execute("stop").code()); assertFalse(module.enabled());
        assertEquals("DEVTOOLS_DISABLED", command.execute("export", "confirm").code());
        bus.close();
    }
}
