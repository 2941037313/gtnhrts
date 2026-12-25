package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;

/** UI-side IME composition shadow: Enter/text commit or Escape consumes the composition before routing. */
public final class ImeState {
    public static final int KEY_ESCAPE = 1;
    public static final int KEY_TAB = 15;
    public static final int KEY_ENTER = 28;
    private boolean composing;
    private String preedit = "";
    public boolean isComposing() { return composing; }
    public String preedit() { return preedit; }
    public boolean clear() { boolean was = composing; composing = false; preedit = ""; return was; }
    void observe(UiInputEvent event) {
        if (event.kind() == UiInputKind.FOCUS_LOST) { clear(); return; }
        if (event.composing() || event.kind() == UiInputKind.TEXT) { composing = true; preedit = event.text(); }
    }
}
