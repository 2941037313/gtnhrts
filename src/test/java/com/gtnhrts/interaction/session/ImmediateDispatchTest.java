package com.gtnhrts.interaction.session;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImmediateDispatchTest {
    @Test void onlyFreshWorkWithNoCooldownOrReceiptCanDispatchInThisTick() {
        assertTrue(ImmediateDispatch.ready(false, false, false));
        assertFalse(ImmediateDispatch.ready(true, false, false));
        assertFalse(ImmediateDispatch.ready(false, true, false));
        assertFalse(ImmediateDispatch.ready(false, false, true));
    }
}
