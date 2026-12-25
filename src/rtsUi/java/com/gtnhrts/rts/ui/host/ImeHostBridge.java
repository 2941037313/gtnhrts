package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;

/**
 * Host-side IME guard. Composition state/preedit are shadow only; no committed field value is written.
 * Enter while composing is consumed, and one post-commit Enter stays inert until fresh non-composing
 * input proves the platform has returned to normal input.
 */
public final class ImeHostBridge {
    public static final int KEY_ESCAPE = 1;
    public static final int KEY_ENTER = 28;

    public record Outcome(UiInputEvent event, boolean consumed, boolean commit, boolean clearComposition,
            boolean requestRender) {
        public Outcome {
            if (event == null) throw new IllegalArgumentException("event");
        }
    }

    private boolean composing;
    private String preedit = "";
    private boolean freshInputRequired;

    public synchronized boolean composing() {
        return composing;
    }

    public synchronized String preedit() {
        return preedit;
    }

    public synchronized boolean freshInputRequired() {
        return freshInputRequired;
    }

    public synchronized Outcome handle(UiInputEvent event) {
        if (event == null) throw new IllegalArgumentException("event");
        if (event.kind() == UiInputKind.FOCUS_LOST) return cleared(event, false);
        if (event.kind() == UiInputKind.KEY_DOWN && event.keyCode() == KEY_ESCAPE) {
            if (composing) return cleared(event, true);
            return new Outcome(event, false, false, false, false);
        }
        if (event.kind() == UiInputKind.KEY_DOWN && event.keyCode() == KEY_ENTER) {
            if (composing) {
                composing = false;
                preedit = "";
                freshInputRequired = true;
                return new Outcome(event, true, true, true, true);
            }
            if (freshInputRequired) return new Outcome(event, true, false, false, false);
            return new Outcome(event, false, false, false, false);
        }
        boolean signal = event.kind() == UiInputKind.TEXT || event.composing();
        if (signal) {
            composing = true;
            preedit = event.text();
            freshInputRequired = false;
            return new Outcome(event, false, false, false, true);
        }
        if (freshInputRequired) freshInputRequired = false;
        return new Outcome(event, false, false, false, false);
    }

    /** Explicit focus loss, screen close, dimension switch or emergency guard reset. */
    public synchronized void reset() {
        composing = false;
        preedit = "";
        freshInputRequired = false;
    }

    private Outcome cleared(UiInputEvent event, boolean consume) {
        boolean had = composing || !preedit.isEmpty();
        reset();
        return new Outcome(event, consume, false, had, had);
    }
}
