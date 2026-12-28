package com.gtnhrts.rts.ui.compat.nei;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import java.util.Objects;

/**
 * Ownership decision for optional NEI surfaces. IME composition always wins; a supported NEI that
 * is showing claims keyboard/text input and pointer events inside its own region; pointer events
 * outside NEI and every event while NEI is absent/closed stay with the R2 page. This class only
 * decides ownership and never dispatches to NEI or executes R2 actions.
 */
public final class NeiInputPolicy {

    /**
     * Immutable host snapshot for one event. Flags are normalized: when NEI is unavailable or not
     * showing, all NEI-specific flags are false. {@code imeComposing} is independent of NEI.
     */
    public record Focus(boolean available, boolean neiScreenOpen, boolean neiSearchFocused,
            boolean neiRecipeFocused, boolean pointerOverNei, boolean imeComposing) {
        public Focus {
            if (!available) {
                neiScreenOpen = false;
            }
            if (!available || !neiScreenOpen) {
                neiSearchFocused = false;
                neiRecipeFocused = false;
                pointerOverNei = false;
            }
        }

        public static Focus none() {
            return new Focus(false, false, false, false, false, false);
        }

        public static Focus available(boolean neiSearchFocused, boolean neiRecipeFocused,
                boolean pointerOverNei, boolean imeComposing) {
            return new Focus(true, true, neiSearchFocused, neiRecipeFocused, pointerOverNei, imeComposing);
        }
    }

    private NeiInputPolicy() {
    }

    private static boolean textLike(UiInputKind kind) {
        return kind == UiInputKind.KEY_DOWN || kind == UiInputKind.KEY_UP || kind == UiInputKind.CHAR
                || kind == UiInputKind.TEXT;
    }

    private static boolean pointerLike(UiInputKind kind) {
        return kind == UiInputKind.MOUSE_DOWN || kind == UiInputKind.MOUSE_UP
                || kind == UiInputKind.MOUSE_MOVE || kind == UiInputKind.WHEEL;
    }

    /**
     * Decides the single owner for an event. Only {@link InputOwner#PAGE} means R2 page consumers
     * may process it; NEI callers must stop whenever this is not PAGE.
     */
    public static InputOwner ownerOf(UiInputEvent event, Focus focus) {
        Objects.requireNonNull(event, "event");
        Focus current = focus == null ? Focus.none() : focus;
        if (event.composing() || current.imeComposing()) {
            return InputOwner.IME_COMPOSING;
        }
        if (!current.available() || !current.neiScreenOpen()) {
            return InputOwner.PAGE;
        }
        if (textLike(event.kind())) {
            // NEI is showing and handles keyboard input before the R2 page. B/P/K therefore never
            // reach R2 shortcuts while NEI owns the screen.
            return InputOwner.NEI;
        }
        if (pointerLike(event.kind())) {
            return current.pointerOverNei() ? InputOwner.NEI : InputOwner.PAGE;
        }
        // FOCUS_LOST and unknown kinds are not consumed by NEI; let the page/host clear its state.
        return InputOwner.PAGE;
    }

    /** True only when the R2 page may process the event. */
    public static boolean r2MayHandle(UiInputEvent event, Focus focus) {
        return ownerOf(event, focus) == InputOwner.PAGE;
    }

    /**
     * Esc is layered: composition first, then a focused/over NEI surface, then R2 page handling.
     * While NEI takes Esc, R2 must not also blur its own search or close its page.
     */
    public static InputOwner escapeOwner(Focus focus, boolean r2SearchFocused, boolean r2DetailOpen) {
        Focus current = focus == null ? Focus.none() : focus;
        if (current.imeComposing()) {
            return InputOwner.IME_COMPOSING;
        }
        if (current.available() && current.neiScreenOpen()
                && (current.neiSearchFocused() || current.neiRecipeFocused() || current.pointerOverNei())) {
            return InputOwner.NEI;
        }
        // R2 owns its own Esc layers (search focus, detail, page) once NEI no longer claims Esc.
        return InputOwner.PAGE;
    }

    /** True when the R2 page may consume Esc (after composition and NEI layers are cleared). */
    public static boolean r2ConsumesEscape(Focus focus) {
        return escapeOwner(focus, true, false) == InputOwner.PAGE;
    }

    /**
     * Reply for the NEI slot consumer. When NEI does not claim the event the reply is not handled
     * and carries the actual owner (normally PAGE) so the host knows it must route it onward.
     */
    public static UiInputReply neiConsumerReply(UiInputEvent event, Focus focus) {
        InputOwner owner = ownerOf(event, focus);
        if (owner == InputOwner.NEI) {
            return new UiInputReply(true, InputOwner.NEI, true, true, false, false, false);
        }
        return new UiInputReply(false, owner, false, false, false, false, false);
    }
}
