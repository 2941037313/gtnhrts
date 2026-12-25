package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.ui.kit.anim.Animator;
import com.gtnhrts.rts.ui.kit.theme.*;
import org.junit.jupiter.api.Test;

class UiAnimationTest {
    @Test void linearTickRepeatAndJumpToEndNeverOvershoot() {
        Animator a = new Animator(new MotionSpec(true, 2, 4, 8));
        assertTrue(a.enabled());
        a.start("a", 0, 100, 10, Easing.LINEAR); assertEquals(0.0, a.value("a"));
        a.tick(5); assertEquals(50.0, a.value("a"), 1e-9); assertTrue(a.isActive("a"));
        a.tick(99999); assertEquals(100.0, a.value("a"), 1e-9); assertFalse(a.isActive("a"));
        Animator b = new Animator(new MotionSpec(true, 2, 4, 8));
        b.start("b", 0, 10, 10, Easing.LINEAR); b.tick(5); assertEquals(5.0, b.value("b"), 1e-9);
        b.start("b", 999, 20, 10, Easing.LINEAR); assertEquals(5.0, b.value("b"), 1e-9);
        b.tick(10); assertEquals(12.5, b.value("b"), 1e-9); b.tick(1000); assertEquals(20.0, b.value("b"), 1e-9);
        assertTrue(Double.isNaN(a.value("missing"))); assertTrue(a.current("missing").isEmpty());
    }

    @Test void zeroDurationDisabledThemeCancelKeepsCurrentAndDoesNotJump() {
        Animator a = new Animator(new MotionSpec(true, 2, 4, 8));
        a.start("zero", 1, 2, 0, Easing.EASE_OUT); assertEquals(2.0, a.value("zero")); assertFalse(a.isActive("zero"));
        a.start("neg", 1, 3, -5, Easing.EASE_OUT); assertEquals(3.0, a.value("neg"));
        Animator off = new Animator(new MotionSpec(false, 0, 0, 0));
        assertFalse(off.enabled()); off.start("off", 0, 9, 1000, Easing.EASE_IN_OUT); assertEquals(9.0, off.value("off")); assertFalse(off.isActive("off"));
        a.start("c", 0, 100, 10, Easing.LINEAR); a.tick(4); assertEquals(40.0, a.value("c"), 1e-9);
        assertTrue(a.cancel("c")); assertEquals(40.0, a.value("c"), 1e-9); a.tick(100); assertEquals(40.0, a.value("c"), 1e-9);
        assertFalse(a.cancel("missing"));
        a.start("c", 0, 10, 5, Easing.LINEAR); a.tick(1005); assertTrue(a.value("c") >= 0 && a.value("c") <= 10); assertEquals(10.0, a.value("c"), 1e-9);
        a.remove("c"); assertTrue(Double.isNaN(a.value("c")));
    }
}
