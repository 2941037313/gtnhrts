package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P111 integration with the real CommanderShell/CommanderDialogs/UiRuntime/host tick. */
final class StorageConfirmationTickTest {
    private static UiInputEvent keyDown(int keyCode, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, 0, 0, 0, false, "");
    }

    private static final class FakeBus implements CommandBus {
        int calls;
        RtsCommand last;
        Map<String, String> lastAttrs = Map.of();
        @Override public CommandResult execute(RtsCommand command) { return execute(command, Map.of()); }
        @Override public CommandResult execute(RtsCommand command, Map<String, String> attrs) {
            calls++; last = command; lastAttrs = Map.copyOf(attrs);
            return new CommandResult(command.id(), true, "RTS-UI-002", "rts.ui.storage.state.pending",
                    Map.of(), 1L);
        }
        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }

    private static final class Fx {
        final List<Object> events = new ArrayList<>();
        final FakeBus bus = new FakeBus();
        final UiRuntime runtime;
        final CommanderShell shell = new CommanderShell();
        final StorageTestFixture storage = new StorageTestFixture();
        Fx() {
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            ThemeStyle theme = ThemeStyle.of(new com.gtnhrts.rts.api.ui.ThemeTokens("test", true, Map.of(),
                    Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
            TextMeasurer text = new TextMeasurer() {
                @Override public double width(String value, double scale) { return (value == null ? 0 : value.length()) * 6.0d * scale; }
                @Override public double lineHeight(double scale) { return 10.0d * scale; }
                @Override public double charWidth(int codePoint, double scale) { return 6.0d * scale; }
            };
            HostCommandBridge bridge = new HostCommandBridge(runtime, bus, events::add);
            HostServices services = new HostServices(runtime, bridge, theme, text, events::add);
            shell.attach(services, runtime.state());
            assertTrue(shell.register(storage.page), "StoragePage attaches to real shell");
            assertTrue(shell.navigation().open(StoragePage.PAGE));
        }
    }

    @Test
    void deletingWorkspaceNeedsRealDialogConfirmationThenPageTickSubmitsOnlyOnce() {
        Fx fx = new Fx();
        StorageActions.Outcome requested = fx.storage.actions.workspace(fx.storage.state, "delete", "ws-a", null);
        assertTrue(requested.awaitingConfirmation());
        String dialog = requested.dialogId();
        assertFalse(dialog.isEmpty());
        assertTrue(fx.shell.dialogs().isOpen(dialog));
        assertEquals(0, fx.bus.calls);

        UiInputReply enter = fx.runtime.onInput(keyDown(28, '\n'));
        assertTrue(enter.handled());
        assertEquals(InputOwner.MODAL, enter.owner());
        assertTrue(fx.shell.dialogs().isConfirmed(dialog));
        assertEquals(0, fx.bus.calls, "confirmation is consumed by StoragePage.tick, not by input");

        assertTrue(fx.shell.tick(51L), "confirmed delete submits and reports visible change");
        assertEquals(1, fx.bus.calls);
        assertEquals("storage.workspace", fx.bus.last.name());
        assertEquals("delete", fx.bus.last.args().get("action"));
        assertEquals("ws-a", fx.bus.last.args().get("workspaceId"));
        assertEquals(dialog, fx.bus.lastAttrs.get("confirmToken"));
        assertEquals(CommandOrigin.PLAYER_UI, fx.bus.last.origin());
        assertFalse(fx.storage.actions.awaitingConfirmation());
        assertFalse(fx.shell.tick(52L), "no repeated change after the one-shot confirmation was consumed");
        assertEquals(1, fx.bus.calls, "confirmed delete is never replayed by later ticks");
    }

    @Test
    void cancelledWorkspaceDeleteIsClearedOnTickAndSendsNoCommand() {
        Fx fx = new Fx();
        StorageActions.Outcome requested = fx.storage.actions.workspace(fx.storage.state, "delete", "ws-a", null);
        String dialog = requested.dialogId();
        assertTrue(fx.shell.dialogs().isOpen(dialog));
        UiInputReply escape = fx.runtime.onInput(keyDown(1, '\u001b'));
        assertTrue(escape.handled());
        assertTrue(fx.shell.dialogs().isCancelled(dialog));
        assertTrue(fx.shell.tick(61L), "cancel cleanup reports visible change to clear the wait");
        assertEquals(0, fx.bus.calls);
        assertFalse(fx.storage.actions.awaitingConfirmation(),
                "cancelled dialog must not leave StorageActions pending forever");
        assertFalse(fx.shell.tick(62L));
        assertEquals(0, fx.bus.calls);
        StorageActions.Outcome again = fx.storage.actions.workspace(fx.storage.state, "delete", "ws-b", null);
        assertTrue(again.awaitingConfirmation(), "a new delete can open a fresh dialog after cancellation");
        assertFalse(again.dialogId().isEmpty());
    }
}
