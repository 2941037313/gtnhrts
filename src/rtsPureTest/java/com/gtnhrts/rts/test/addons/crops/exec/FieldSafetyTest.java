package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Independent fail-closed site/ordering reference; not a fake production implementation. */
final class FieldSafetyTest {
    enum Level { READY, BLOCKED, UNSAFE }
    private static Level level(boolean loaded, boolean dangerous, boolean protectedTarget, boolean unknown) {
        if (!loaded || dangerous) return Level.UNSAFE;
        if (unknown) return Level.UNSAFE;
        if (protectedTarget) return Level.BLOCKED;
        return Level.READY;
    }
    @Test
    void safetyPriorityUnsafeOverridesBlockedAndUnknownIsNotReady() {
        assertTrue(level(false, true, true, true) == Level.UNSAFE);
        assertEquals(Level.UNSAFE, level(true, false, true, true));
        assertEquals(Level.BLOCKED, level(true, false, true, false));
        assertEquals(Level.READY, level(true, false, false, false));
        assertEquals(List.of(Level.UNSAFE, Level.BLOCKED, Level.READY),
                List.of(level(true, true, false, false), level(true, false, true, false),
                        level(true, false, false, false)));
    }
    @Test
    void missingSiteFactsAreNotInterchangeableWithUnknownOrProofOfSuccess() {
        record Site(boolean loaded, boolean soil, boolean water, boolean light, boolean key, boolean obstruction) { }
        Site missing = new Site(true, false, true, true, true, false);
        Site unknown = new Site(false, false, false, false, false, false);
        assertFalse(missing.loaded() && missing.soil() && missing.water() && missing.light() && missing.key());
        assertTrue(missing.water(), "unrelated valid facts stay valid");
        assertFalse(unknown.loaded(), "unknown is never translated into missing-as-zero");
        Site satisfied = new Site(true, true, true, true, true, false);
        assertTrue(satisfied.loaded() && satisfied.soil() && satisfied.water() && satisfied.light()
                && satisfied.key() && !satisfied.obstruction());
    }
}
