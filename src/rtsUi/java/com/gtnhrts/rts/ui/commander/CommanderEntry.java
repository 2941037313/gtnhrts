package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Candidate-key entry only. P107 forwards a candidate; this class never installs a global key
 * listener and never overrides TEXT_FIELD/IME_COMPOSING/NEI/modal ownership.
 */
public final class CommanderEntry {
    /** LWJGL/Minecraft keyboard code for B, kept as a plain int: commander has zero MC/LWJGL imports. */
    public static final int ENTRY_KEY = 66;
    public record Context(boolean backendAvailable, boolean screenOpen, boolean textFocused, boolean composing,
            InputOwner owner, boolean modalOpen, boolean emergencyStop, Predicate<PageId> available) { }
    private PageId lastPage;
    public PageId lastPage() { return lastPage; }
    public void remember(PageId page) { lastPage = page; }
    public boolean offer(UiInputEvent event, Context context, Consumer<PageId> open) {
        Objects.requireNonNull(open, "open");
        if (event == null || context == null || !context.backendAvailable() || context.screenOpen() || context.textFocused()
                || context.composing() || context.modalOpen() || context.emergencyStop()) return false;
        if (event.kind() != UiInputKind.KEY_DOWN || event.keyCode() != ENTRY_KEY) return false;
        if ((event.modifiers() & (2 | 4 | 8)) != 0) return false;
        InputOwner owner = context.owner();
        if (owner == InputOwner.TEXT_FIELD || owner == InputOwner.IME_COMPOSING || owner == InputOwner.NEI
                || owner == InputOwner.MODAL || owner == InputOwner.POPUP || owner == InputOwner.OVERLAY) return false;
        PageId target = lastPage != null && context.available() != null && context.available().test(lastPage) ? lastPage : CommanderNavigation.HOME;
        open.accept(target); return true;
    }
}
