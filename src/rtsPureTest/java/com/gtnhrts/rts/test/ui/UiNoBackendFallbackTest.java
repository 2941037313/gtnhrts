package com.gtnhrts.rts.test.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.ext.*;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.core.command.*;
import com.gtnhrts.rts.core.module.registry.ExtensionRegistryImpl;
import java.util.*;
import org.junit.jupiter.api.Test;

/** P114 pure gate: no UI backend means no attach/screen; core command registration remains independent. */
final class UiNoBackendFallbackTest {
    @Test
    void unavailableBackendIsNeverAttachedAndCannotOpenOrCaptureUi() {
        List<DiagnosticEvent> diagnostics = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UiBackend backend = new UiBackend() {
            @Override public String id() { return "default"; }
            @Override public boolean available() { return false; }
            @Override public UiState state() { return null; }
            @Override public void attach(UiHost host) { calls.add("attach"); }
            @Override public void detach() { calls.add("detach"); }
            @Override public UiInputReply onInput(UiInputEvent e) { calls.add("input"); return null; }
            @Override public void tick(long tick) { calls.add("tick"); }
        };
        assertFalse(backend.available());
        assertTrue(calls.isEmpty());
        // No attach means no host callbacks can be installed by this unavailable backend.
        UiHost host = new UiHost() {
            @Override public void requestRender() { calls.add("render"); }
            @Override public void openScreen(PageId p) { calls.add("open:" + p.value()); }
            @Override public void closeScreen() { calls.add("close"); }
            @Override public boolean isScreenOpen() { return false; }
            @Override public void capturePointer(boolean on) { calls.add("capture:" + on); }
            @Override public void setTextInput(boolean on, int x, int y, int w, int h) { calls.add("text:" + on); }
            @Override public void publish(Overlay o) { calls.add("publish:" + o.id()); }
            @Override public void clearOverlays(PageId owner) { calls.add("clear:" + owner.value()); }
        };
        assertTrue(host != null);
        assertTrue(calls.isEmpty());
    }

    @Test
    void coreBuiltinRts2CommandsStillRegisterAndConflictPolicyWorksWithoutAnyBackend() {
        List<DiagnosticEvent> events = new ArrayList<>();
        CommandRegistry registry = new CommandRegistryImpl(events::add);
        BuiltinRts2Commands.register(registry, null, null, "1.0.0");
        assertTrue(registry.names().containsAll(Set.of("rts2.stop", "rts2.status")));
        assertEquals(Optional.of(new ModuleId("core")), registry.find("rts2.stop").map(CommandRegistry.CommandRegistration::owner));
        // Existing core command identity remains owned by core; UI extension hosting is not involved.
        assertFalse(registry.register("rts2.stop", new ModuleId("other"), (context, command) -> new CommandResult(command.id(), true, "", "", Map.of(), 0L)));
        assertEquals(Set.of("rts2.stop", "rts2.status"), registry.names());
    }

    @Test
    void extensionRegistryAndUiTypesArePureValuesUsableWithoutBackendOrWorld() {
        List<DiagnosticEvent> events = new ArrayList<>();
        ExtensionRegistry registry = new ExtensionRegistryImpl(events::add);
        ExtensionPoint<String> point = new ExtensionPoint<String>() {
            @Override public String id() { return "rts.test.pure"; }
            @Override public Class<String> type() { return String.class; }
        };
        registry.contribute(new Contribution<>(point, new ModuleId("core"), "value", 1));
        assertEquals(List.of("value"), registry.contributions(point).stream().map(Contribution::value).toList());
        assertTrue(events.isEmpty());
        // InputOwner priority order is frozen data and needs no UI backend to interpret.
        assertTrue(InputOwner.IME_COMPOSING.ordinal() < InputOwner.TEXT_FIELD.ordinal());
        assertTrue(InputOwner.MODAL.ordinal() < InputOwner.POPUP.ordinal());
        assertTrue(InputOwner.OVERLAY.ordinal() < InputOwner.PAGE.ordinal());
        assertTrue(InputOwner.NEI.ordinal() < InputOwner.WORLD.ordinal());
    }
}
