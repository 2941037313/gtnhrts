package com.gtnhrts.rts.ui.commander;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * P108 host seam integration: the real CommanderShell + UiRuntime + CommanderDialogs route
 * modal confirmation keys to page-owned dialogs, and the host tick dispatches the current page.
 */
final class CommanderConfirmationTickTest {
    private static UiInputEvent keyDown(int keyCode, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, 0, 0, 0, false, "");
    }

    private static final class ConfirmingPage implements CommanderPage {
        final PageId id;
        CommanderPageContext context;
        String dialogId = "";
        int requests, ticks, confirmed, cancelled, taken;
        String token = "";

        ConfirmingPage(String id) {
            this.id = new PageId(id);
        }

        @Override public PageId page() { return id; }
        @Override public String titleKey() { return "rts.ui.commander.confirmTest"; }
        @Override public int order() { return 0; }
        @Override public void attach(CommanderPageContext next) { context = next; }

        @Override public void render(Canvas2D canvas, PageFrame frame) {
            if (dialogId.isEmpty() && context != null) {
                dialogId = context.confirm(new CommanderDialogs.ConfirmRequest("page-confirm-" + id.value()
                        + "-" + (++requests), "rts.ui.commander.confirm.title", "rts.ui.commander.confirm.title",
                        "page.confirm:" + id.value(), true));
            }
        }

        @Override public boolean tick(long now) {
            ticks++;
            if (dialogId.isEmpty()) return false;
            if (context.isDialogConfirmed(dialogId)) {
                Optional<CommanderDialogs.ConfirmRequest> result = context.takeConfirmed(dialogId);
                if (result.isPresent()) {
                    token = result.get().id();
                    taken++;
                    return true;
                }
            } else if (context.isDialogCancelled(dialogId)) {
                cancelled++;
                dialogId = "";
                return true;
            }
            return false;
        }
    }

    private static ConfirmingPage register(CommanderShellTest.Fx fx, String id) {
        ConfirmingPage page = new ConfirmingPage(id);
        assertTrue(fx.shell.register(page));
        assertTrue(fx.shell.navigation().open(page.page()));
        return page;
    }

    @Test
    void pageOwnedDialogIsConfirmedByTopModalPathThenConsumedOnceByHostTick() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        ConfirmingPage page = register(fx, "rts.demo.confirm");
        fx.frame(900, 600);
        assertFalse(page.dialogId.isEmpty());
        assertEquals(1, page.requests);
        assertTrue(fx.shell.dialogs().isOpen(page.dialogId));
        assertFalse(fx.shell.commandBar().activeDialog().equals(page.dialogId),
                "a page dialog must not borrow commandBar.activeDialog");
        assertEquals(0, page.taken, "request does not fabricate confirmation");

        UiInputReply enter = fx.runtime.onInput(keyDown(28, '\n'));
        assertTrue(enter.handled());
        assertEquals(InputOwner.MODAL, enter.owner());
        assertTrue(fx.shell.dialogs().isConfirmed(page.dialogId));
        assertTrue(fx.runtime.layers().overlays().isEmpty(), "confirm removes the SCREEN_MODAL overlay");
        assertEquals(0, page.taken, "shell input marks confirmation only; page still has to consume it");

        fx.shell.tick(11L);
        assertEquals(1, page.taken);
        assertEquals(page.dialogId, page.token);
        fx.shell.tick(12L);
        assertEquals(1, page.taken, "one-shot confirmation is never delivered twice");
        fx.frame(900, 600);
        assertEquals(1, page.requests, "a pending dialog is not requested again on render");
    }

    @Test
    void escapeCancelsPageDialogThroughModalPathAndPageTickClearsItsWait() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        ConfirmingPage page = register(fx, "rts.demo.cancel");
        fx.frame(900, 600);
        String dialog = page.dialogId;
        UiInputReply escape = fx.runtime.onInput(keyDown(1, '\u001b'));
        assertTrue(escape.handled());
        assertEquals(InputOwner.MODAL, escape.owner());
        assertTrue(fx.shell.dialogs().isResolved(dialog));
        assertTrue(fx.shell.dialogs().isCancelled(dialog));
        assertTrue(fx.runtime.layers().overlays().isEmpty());
        assertTrue(fx.shell.dialogs().takeConfirmed(dialog).isEmpty(), "cancelled dialog never confirms");
        fx.shell.tick(20L);
        assertEquals(1, page.cancelled);
        assertEquals(0, page.taken);
        fx.shell.tick(21L);
        assertEquals(1, page.cancelled, "cancellation cleanup runs once");
    }

    @Test
    void hostTickDispatchesOnlyTheCurrentPage() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        ConfirmingPage first = register(fx, "rts.demo.first");
        ConfirmingPage second = new ConfirmingPage("rts.demo.second");
        assertTrue(fx.shell.register(second));
        fx.shell.tick(2L);
        assertEquals(1, first.ticks);
        assertEquals(0, second.ticks);
        assertTrue(fx.shell.navigation().open(second.page()));
        fx.shell.tick(3L);
        assertEquals(1, first.ticks);
        assertEquals(1, second.ticks);
        fx.shell.tick(4L);
        assertEquals(2, second.ticks);
    }

    @Test
    void commandBarDialogStillConfirmsWithItsTokenThroughRealModalRouting() {
        CommanderShellTest.Fx fx = new CommanderShellTest.Fx();
        assertTrue(fx.shell.contributeCommand("wipe", new CommandBar.CommandSpec("rts.wipe", true, true,
                "synthetic-token"), true));
        CommandBar bar = fx.shell.commandBar();
        bar.focus();
        for (char ch : "wipe".toCharArray()) {
            assertTrue(bar.handleEvent(new UiInputEvent(UiInputKind.CHAR, 0, ch, 0, 0, 0, 0, 0, false,
                    String.valueOf(ch))));
        }
        bar.handleEvent(keyDown(28, '\n'));
        String dialog = bar.activeDialog();
        assertFalse(dialog.isEmpty());
        assertEquals(0, fx.bus.calls);
        UiInputReply enter = fx.runtime.onInput(keyDown(28, '\n'));
        assertTrue(enter.handled());
        assertEquals(InputOwner.MODAL, enter.owner());
        assertEquals(1, fx.bus.calls);
        assertEquals("rts.wipe", fx.bus.last.name());
        assertEquals("synthetic-token", fx.bus.lastAttrs.get("confirmToken"));
        assertTrue(fx.shell.dialogs().isResolved(dialog));
        assertEquals("", bar.activeDialog());
        assertTrue(fx.runtime.layers().overlays().isEmpty());
    }
}
