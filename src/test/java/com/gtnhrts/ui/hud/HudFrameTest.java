package com.gtnhrts.ui.hud;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.ui.hud.HudFrame.Source.*;
import static org.junit.jupiter.api.Assertions.*;

class HudFrameTest {
    @Test
    void forgeFallbackAndAngelicaCanOnlyClaimOneDrawPerRenderTick() {
        var frame = new HudFrame();
        frame.begin();
        assertTrue(frame.claim(FORGE, false));
        assertFalse(frame.claim(ANGELICA, false));
        assertFalse(frame.claim(FORGE, false));
        assertFalse(frame.claim(GUI, false));
        frame.begin();
        assertTrue(frame.claim(FORGE, false)); // No Angelica installed
        frame.begin();
        assertTrue(frame.claim(ANGELICA, false)); // Previous frame does not suppress this one
        assertFalse(frame.claim(FORGE, false));
    }

    @Test
    void cachedForgePassDoesNotBakeADuplicateOrConsumeThePostHudDraw() {
        var frame = new HudFrame();
        frame.begin();
        assertFalse(frame.claim(FORGE, true));
        assertTrue(frame.claim(ANGELICA, false));
        assertFalse(frame.claim(ANGELICA, false));
        frame.begin();
        assertTrue(frame.claim(ANGELICA, false)); // reused texture, no Forge event
        frame.begin();
        assertTrue(frame.claim(GUI, false));
        assertFalse(frame.claim(GUI, false));
        assertFalse(frame.claim(ANGELICA, false));
    }
}
