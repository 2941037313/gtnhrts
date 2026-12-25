package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.ui.core.runtime.UiStateSnapshot;
import com.gtnhrts.rts.ui.core.runtime.UiStateRepository;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class CommandInputTest {
    private static UiInputEvent key(int code, char ch, String text, int mods, boolean composing) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, -1, 0, mods, composing, text);
    }
    private static UiInputEvent character(char ch) { return new UiInputEvent(UiInputKind.CHAR, 0, ch, 0, 0, -1, 0, 0, false, String.valueOf(ch)); }
    private static void type(CommandBar bar, String text) { for (int i = 0; i < text.length(); i++) assertTrue(bar.handleEvent(character(text.charAt(i)))); }
    private static CommanderShellTest.Fx stopFixture() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        assertTrue(fx.shell.contributeCommand("stop", new CommandBar.CommandSpec("rts.stop", false, false, null), true));
        return fx;
    }
    @Test
    void focusedBarConsumesPrintableKeysAndEnterSendsOnlyOnceWhilePending() {
        CommanderShellTest.Fx fx = stopFixture(); CommandBar bar = fx.shell.commandBar(); bar.focus(); assertTrue(bar.focused());
        for (int key : new int[]{66, 80, 75}) {
            assertTrue(bar.handleEvent(key(key, (char) (key + 32), String.valueOf((char) (key + 32)), 0, false)));
        }
        assertEquals("bpk", bar.text(), "B/P/K are text characters when the bar owns focus");
        assertEquals(0, fx.bus.calls);
        bar.blur(); fx.shell.view().draft(""); bar.focus();
        type(bar, "stop"); assertEquals("stop", bar.text());
        bar.handleEvent(key(28, '\n', "", 0, false)); assertEquals(1, fx.bus.calls); assertTrue(bar.pending()); assertEquals("rts.ui.commander.command.pending", bar.feedbackKey());
        assertEquals("rts.stop", fx.bus.last.name()); assertEquals("PLAYER_UI", fx.bus.last.origin().name());
        type(bar, "stop"); bar.handleEvent(key(28, '\n', "", 0, false));
        assertEquals(1, fx.bus.calls, "pending request must never be resent"); assertEquals("rts.ui.commander.command.pending", bar.feedbackKey());
        bar.acceptResult(new UiResult(bar.lastRequestId(), true, "RTS-UI-002", "", false, null, Map.of())); assertFalse(bar.pending());
        bar.blur(); fx.shell.view().draft(""); bar.focus();
        type(bar, "stop"); bar.handleEvent(key(28, '\n', "", 0, false)); assertEquals(2, fx.bus.calls);
        CommandInputConsumer consumer = new CommandInputConsumer(bar);
        assertNotNull(consumer.handle(InputOwner.TEXT_FIELD, character('x'), null)); assertTrue(consumer.handle(InputOwner.PAGE, character('x'), null) == null);
    }
    @Test
    void unknownCommandPreservesDraftAndComposingEnterOnlyCommitsThenNextEnterSubmits() {
        CommanderShellTest.Fx fx = stopFixture(); CommandBar bar = fx.shell.commandBar(); bar.focus(); type(bar, "nope"); bar.handleEvent(key(28, '\n', "", 0, false));
        assertEquals(0, fx.bus.calls); assertEquals("rts.ui.commander.command.rejected", bar.feedbackKey()); assertEquals("nope", bar.text());
        bar.blur(); assertFalse(bar.focused()); fx.shell.view().draft("");
        bar.focus(); assertTrue(bar.handleEvent(new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, -1, 0, 0, true, "stop")));
        assertEquals("", bar.text()); assertEquals("stop", bar.preedit()); assertTrue(bar.composing());
        bar.handleEvent(key(28, '\n', "", 0, false)); assertEquals(0, fx.bus.calls); assertEquals("stop", bar.text()); assertFalse(bar.composing());
        bar.handleEvent(key(28, '\n', "", 0, false)); assertEquals(1, fx.bus.calls);
    }
    @Test
    void dangerousCommandUsesModalConfirmationTokenNeverInOverlayAndConfirmsExactlyOnce() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        assertTrue(fx.shell.contributeCommand("wipe", new CommandBar.CommandSpec("rts.wipe", true, true, "synthetic-token"), true));
        CommandBar bar = fx.shell.commandBar(); bar.focus(); type(bar, "wipe"); bar.handleEvent(key(28, '\n', "", 0, false));
        assertEquals(0, fx.bus.calls); assertEquals(1, fx.shell.dialogs().openCount()); assertFalse(bar.activeDialog().isEmpty());
        var overlay = fx.runtime.layers().overlays().stream().filter(o -> o.id().equals("confirm:" + bar.activeDialog())).findFirst().orElseThrow();
        assertEquals(com.gtnhrts.rts.api.ui.OverlayKind.SCREEN_MODAL, overlay.kind()); assertTrue(overlay.modal()); assertFalse(overlay.passThrough());
        assertFalse(overlay.data().toString().contains("synthetic-token")); assertTrue(overlay.data().containsKey("titleKey")); assertFalse(overlay.data().containsKey("confirmToken"));
        assertTrue(fx.shell.dialogs().confirm(bar.activeDialog())); assertFalse(fx.shell.dialogs().confirm(bar.activeDialog()), "duplicate confirm click ignored");
        assertTrue(bar.resolveDialog()); assertEquals(1, fx.bus.calls); assertEquals("synthetic-token", fx.bus.lastAttrs.get("confirmToken"));
        assertFalse(bar.resolveDialog()); assertEquals(1, fx.bus.calls);
        CommanderShellTest.Fx cancel = new CommanderShellTest.Fx(); cancel.shell.contributeCommand("wipe", new CommandBar.CommandSpec("rts.wipe", true, true, "synthetic-token"), true);
        CommandBar b2 = cancel.shell.commandBar(); b2.focus(); type(b2, "wipe"); b2.handleEvent(key(28, '\n', "", 0, false));
        assertTrue(cancel.shell.dialogs().cancel(b2.activeDialog())); assertFalse(b2.resolveDialog()); assertEquals(0, cancel.bus.calls); assertTrue(cancel.runtime.layers().overlays().isEmpty());
        CommanderShellTest.Fx keys = new CommanderShellTest.Fx(); keys.shell.contributeCommand("wipe", new CommandBar.CommandSpec("rts.wipe", true, true, "synthetic-token"), true);
        CommandBar b3 = keys.shell.commandBar(); b3.focus(); type(b3, "wipe"); b3.handleEvent(key(28, '\n', "", 0, false));
        UiInputReply enter = keys.shell.handleConfirmationInput(InputOwner.MODAL, key(28, '\n', "", 0, false));
        assertTrue(enter.handled()); assertTrue(enter.blockWorld()); assertEquals(1, keys.bus.calls); assertEquals("synthetic-token", keys.bus.lastAttrs.get("confirmToken")); assertTrue(keys.runtime.layers().overlays().isEmpty());
        CommanderShellTest.Fx esc = new CommanderShellTest.Fx(); esc.shell.contributeCommand("wipe", new CommandBar.CommandSpec("rts.wipe", true, true, "synthetic-token"), true);
        CommandBar b4 = esc.shell.commandBar(); b4.focus(); type(b4, "wipe"); b4.handleEvent(key(28, '\n', "", 0, false));
        UiInputReply escape = esc.shell.handleConfirmationInput(InputOwner.POPUP, key(1, '\u001b', "", 0, false)); assertTrue(escape.handled());
        assertEquals(0, esc.bus.calls); assertTrue(esc.runtime.layers().overlays().isEmpty()); assertFalse(b4.pending());
    }
    @Test
    void commandDraftAndVerbOnlyHistoryFlowThroughP104DraftStoreFlushAndReopen() {
        Map<String,UiStateSnapshot> saved = new HashMap<>();
        UiStateRepository.SliceStore store = name -> new UiStateRepository.SliceHandle() {
            public Optional<UiStateRepository.Versioned> load() { UiStateSnapshot s = saved.get(name); return s == null ? Optional.empty() : Optional.of(new UiStateRepository.Versioned(s, "v1")); }
            public String save(UiStateSnapshot value, String expectedVersion) { saved.put(name, value); return "v1"; }
            public void close() { }
        };
        UiStateRepository repo = new UiStateRepository(store, ScopeId.global(), e -> { });
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx(repo);
        assertTrue(fx.shell.contributeCommand("stop", new CommandBar.CommandSpec("rts.stop", false, false, null), true));
        CommandBar bar = fx.shell.commandBar(); bar.focus(); type(bar, "stop"); bar.handleEvent(key(28, '\n', "", 0, false));
        assertEquals(1, fx.bus.calls); assertTrue(bar.pending());
        bar.blur(); bar.focus(); type(bar, "draft"); bar.blur();
        assertEquals("draft", fx.shell.view().draft()); assertTrue(fx.runtime.flush());
        CommanderShellTest.Fx reopened = new CommanderShellTest.Fx(new UiStateRepository(store, ScopeId.global(), e -> { }));
        assertEquals("draft", reopened.shell.view().draft()); assertEquals("draft", reopened.shell.commandBar().text());
        assertEquals(java.util.List.of("stop"), reopened.shell.view().history()); assertFalse(saved.isEmpty());
    }
}
