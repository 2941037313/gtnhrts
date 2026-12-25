package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputReply;

/** Host-owned input sink for exactly one resolved owner; it must never masquerade as another owner. */
@FunctionalInterface
public interface InputConsumer {
    UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context context);
}
