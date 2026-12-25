package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputEvent;

/** Main forwards observed real physical events; an implementation observes but never consumes them. */
@FunctionalInterface
public interface PhysicalInputListener {
    void onPhysicalInput(InputEvent event);
}
