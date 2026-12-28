package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Real CommanderShell/CommanderDialogs integration for P112 delete confirmation and page tick. */
final class BuildConfirmationTickTest {
    private static UiInputEvent keyDown(int keyCode, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, keyCode, ch, 0, 0, 0, 0, 0, false, "");
    }

    @Test
    void deleteDialogIsConfirmedThroughShellModalPathThenSubmittedOnceByPageTick() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        f.scene(1280, 720);
        f.page.activate("build:blueprint-action:delete:bp-1");
        String dialog = f.page.lastConfirmationId();
        assertFalse(dialog.isEmpty());
        assertTrue(f.shell.dialogs().isOpen(dialog));
        assertTrue(f.page.actions().hasPendingConfirmation("build.blueprint:delete:bp-1"));
        assertEquals(0, f.bus.calls, "requesting confirmation never submits the command");

        UiInputReply enter = f.runtime.onInput(keyDown(28, '\n'));
        assertTrue(enter.handled());
        assertEquals(InputOwner.MODAL, enter.owner());
        assertTrue(f.shell.dialogs().isConfirmed(dialog));
        assertEquals(0, f.bus.calls, "Enter resolves the dialog; page-owned actions submit after tick");

        f.shell.tick(11L);
        assertEquals(1, f.bus.calls);
        assertEquals("build.blueprint", f.bus.last.name());
        assertEquals(Map.of("action", "delete", "blueprintId", "bp-1"), f.bus.last.args());
        assertEquals(dialog, f.bus.lastAttrs.get("confirmToken"));
        assertEquals("", f.page.lastConfirmationId());
        f.shell.tick(12L);
        assertEquals(1, f.bus.calls, "the one-shot confirmation is consumed only once");
    }

    @Test
    void escapeCancelsDeleteDialogAndTickClearsPendingConfirmationForRetry() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        f.scene(1280, 720);
        f.page.activate("build:blueprint-action:delete:bp-2");
        String first = f.page.lastConfirmationId();
        assertFalse(first.isEmpty());
        UiInputReply escape = f.runtime.onInput(keyDown(1, '\u001b'));
        assertTrue(escape.handled());
        assertEquals(InputOwner.MODAL, escape.owner());
        assertTrue(f.shell.dialogs().isCancelled(first));
        assertTrue(f.page.actions().hasPendingConfirmation("build.blueprint:delete:bp-2"),
                "input layer must not consume or submit on the page's behalf");
        f.shell.tick(21L);
        assertEquals(0, f.bus.calls);
        assertEquals(0, f.page.actions().pendingConfirmationCount());
        assertEquals("", f.page.lastConfirmationId());
        f.shell.tick(22L);
        assertEquals(0, f.bus.calls);
        f.page.activate("build:blueprint-action:delete:bp-2");
        String second = f.page.lastConfirmationId();
        assertFalse(second.isEmpty());
        assertNotEquals(first, second, "after cancellation a fresh delete request can open a new dialog");
        assertTrue(f.shell.dialogs().isOpen(second));
    }
}
