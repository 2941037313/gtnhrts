package com.gtnhrts.rts.api.nav;

/** Only InputBridge implements this port; it emits synthetic input only when PlayerControl authorizes it. */
public interface SyntheticInputPort {

    boolean send(InputEvent event, PlayerControl control);

    void releaseAll(String reason);
}
