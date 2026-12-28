package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.FocusManager;
import com.gtnhrts.rts.ui.core.runtime.ImeState;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import com.gtnhrts.rts.ui.core.runtime.LayerStack;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Verifies that the NEI consumer fits P104's existing InputOwner.NEI slot ahead of PAGE. */
final class NeiInputRouterIntegrationTest {
    private static final DiagnosticSink QUIET = new DiagnosticSink() {
        @Override
        public void emit(DiagnosticEvent event) {
        }
    };

    private static UiInputEvent key(int code, char ch) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, ch, 0, 0, 0, 0, 0, false, "");
    }

    @Test
    void neiSlotClaimsBeforePageWhileShowingAndHostUnregisterRestoresPageWhenClosed() {
        InputRouter router = new InputRouter(new LayerStack(), new FocusManager(), new ImeState(), QUIET, () -> true);
        NeiInputPolicy.Focus active = NeiInputPolicy.Focus.available(true, false, false, false);
        NeiInputConsumer neiConsumer = new NeiInputConsumer(() -> active);
        assertTrue(router.registerConsumer(InputOwner.NEI, neiConsumer));
        List<String> pageCalls = new ArrayList<>();
        assertTrue(router.registerConsumer(InputOwner.PAGE, (owner, event, context) -> {
            pageCalls.add("B:" + event.ch());
            return new UiInputReply(true, InputOwner.PAGE, true, true, false, false, false);
        }));

        UiInputReply claimed = router.onInput(key(66, 'b'));
        assertTrue(claimed.handled());
        assertEquals(InputOwner.NEI, claimed.owner());
        assertTrue(claimed.blockWorld());
        assertFalse(claimed.capturePointer());
        assertTrue(pageCalls.isEmpty(), "NEI-focused B must not reach the R2 page shortcut");

        // InputRouter resolves owner by the presence of an NEI consumer, not by a pass-through flag;
        // the host therefore detaches the plugin consumer when NEI stops claiming input.
        assertTrue(router.unregisterConsumer(InputOwner.NEI));
        UiInputReply pageReply = router.onInput(key(66, 'b'));
        assertTrue(pageReply.handled());
        assertEquals(InputOwner.PAGE, pageReply.owner());
        assertEquals(List.of("B:b"), pageCalls);
    }

    @Test
    void composingEnterIsOwnedByImeBeforeRegisteredNeiConsumer() {
        InputRouter router = new InputRouter(new LayerStack(), new FocusManager(), new ImeState(), QUIET, () -> true);
        NeiInputPolicy.Focus active = NeiInputPolicy.Focus.available(true, false, false, false);
        int[] neiCalls = {0};
        assertTrue(router.registerConsumer(InputOwner.NEI, (owner, event, context) -> {
            neiCalls[0]++;
            return new UiInputReply(true, InputOwner.NEI, true, true, false, false, false);
        }));
        UiInputEvent composing = new UiInputEvent(UiInputKind.KEY_DOWN, 28, '\n', 0, 0, 0, 0, 0, true, "");
        UiInputReply reply = router.onInput(composing);
        assertFalse(reply.handled());
        assertEquals(InputOwner.IME_COMPOSING, reply.owner());
        assertEquals(0, neiCalls[0], "NEI must not see composition Enter; it only confirms IME candidates");
        assertTrue(active.imeComposing() == false, "focus snapshot is not mutated by the policy");
    }
}
