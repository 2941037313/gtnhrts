package com.gtnhrts.rts.ui.compat.nei;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * NEI-slot consumer for P104's {@link InputRouter}. The host may register it only while a
 * supported NEI is showing; it claims an event only when {@link NeiInputPolicy} assigns it to
 * {@link InputOwner#NEI}. It never captures the pointer and never requests R2 text focus.
 */
public final class NeiInputConsumer implements InputConsumer {
    private final Supplier<NeiInputPolicy.Focus> focus;

    public NeiInputConsumer(Supplier<NeiInputPolicy.Focus> focus) {
        this.focus = Objects.requireNonNull(focus, "focus");
    }

    @Override
    public UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context) {
        if (owner != InputOwner.NEI || event == null) {
            return new UiInputReply(false, owner == null ? InputOwner.NEI : owner, false, false, false, false, false);
        }
        NeiInputPolicy.Focus current;
        try {
            current = focus.get();
        } catch (RuntimeException failure) {
            current = NeiInputPolicy.Focus.none();
        }
        return NeiInputPolicy.neiConsumerReply(event, current);
    }
}
