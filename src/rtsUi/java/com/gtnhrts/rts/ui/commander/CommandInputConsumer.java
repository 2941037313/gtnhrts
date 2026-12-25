package com.gtnhrts.rts.ui.commander;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import java.util.Objects;

/** P104 TEXT_FIELD/IME_COMPOSING consumer; only a focused command bar handles events. */
public final class CommandInputConsumer implements InputConsumer {
    private final CommandBar bar; private final Runnable onBlur;
    public CommandInputConsumer(CommandBar bar) { this(bar, () -> { }); }
    public CommandInputConsumer(CommandBar bar, Runnable onBlur) { this.bar = Objects.requireNonNull(bar); this.onBlur = Objects.requireNonNull(onBlur); }
    @Override public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.TEXT_FIELD && owner != InputOwner.IME_COMPOSING) return null;
        if (!bar.focused()) return null;
        bar.handleEvent(event);
        if (!bar.focused()) onBlur.run();
        return new UiInputReply(true, owner, true, true, false, false, false);
    }
}
