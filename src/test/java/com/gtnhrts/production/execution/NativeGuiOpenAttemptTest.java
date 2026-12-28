package com.gtnhrts.production.execution;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.interaction.window.NativeGuiOpenAttempt;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.interaction.window.NativeGuiOpenAttempt.Event.*;

/** 验证原生 GUI 打开握手状态机能够区分客户端本地同步预览窗口与 FML 服务端真实下发窗口，防止误操作非目标容器。 */
class NativeGuiOpenAttemptTest {
    private static final class Window {
        final int x;
        Window(int x) { this.x = x; }
    }
    private NativeGuiOpenAttempt<Window> target() {
        return new NativeGuiOpenAttempt<>((gui, c) -> "T1".equals(gui) && c.x == 377);
    }

    /** 验证右键交互期间同步弹出的客户端本地预览窗口不会提前消耗掉随后到达的 FML 服务端正式窗口候选资格。 */
    @Test void synchronousLocalPreviewDoesNotUseUpTheSeparateFmlServerOpen() {
        NativeGuiOpenAttempt<Window> a = target();
        Window local = new Window(377), server = new Window(377);
        a.beginUse();
        assertEquals(LOCAL_PREVIEW, a.observe("T1", local, true));
        assertFalse(a.accepted(local));
        a.endUse();
        // FML 在 GuiOpenEvent 返回后才设置大于零的窗口编号。
        assertEquals(SERVER_CANDIDATE, a.observe("T1", server, true));
        assertTrue(a.accepted(server));
        assertFalse(a.accepted(local));
        assertFalse(a.accepted(new Window(377)));
        assertEquals(FOREIGN, a.observe("T1", new Window(377), true));
    }

    /** 验证坐标不同或 GUI 类型不匹配的其它窗口会立即使当前待认领开窗请求失效，绝不串台继承。 */
    @Test void differentWorkbenchOrGuiDoesNotInheritThePendingOpen() {
        for (boolean wrongGui : new boolean[]{false, true}) {
            NativeGuiOpenAttempt<Window> a = target();
            a.beginUse();
            a.observe("T1", new Window(377), true);
            a.endUse();
            Window other = new Window(wrongGui ? 377 : 378);
            assertEquals(FOREIGN, a.observe(wrongGui ? "player GUI" : "T1", other, true));
            assertFalse(a.accepted(other));
            assertEquals(FOREIGN, a.observe("T1", new Window(377), true));
        }
    }

    /** 验证未发起右键或已被标记为客户端本地预测的旧容器实例绝不能通过服务端可点击验收。 */
    @Test void staleOrPreviouslyPredictedObjectCannotReceiveClicks() {
        NativeGuiOpenAttempt<Window> a = target();
        Window local = new Window(377);
        assertEquals(FOREIGN, a.observe("T1", local, true));
        a.beginUse();
        a.observe("T1", local, true);
        a.endUse();
        assertEquals(FOREIGN, a.observe("T1", local, true));
        assertFalse(a.accepted(local));
        a.beginUse();
        a.endUse();
        Window serverOnly = new Window(377);
        assertEquals(SERVER_CANDIDATE, a.observe("T1", serverOnly, false));
        a.beginUse();
        assertFalse(a.accepted(serverOnly));
    }

    @Test void aSlowFirstOpenRemainsTheOnlyCandidateEvenAfterMultipleTimeouts() {
        var a = target();
        var link = new Object();
        a.trackBlockUse(link, new BlockPos3(377, 70, 2));
        a.beginUse();
        a.sentBlockUse(link, 377, 70, 2, 1);
        a.endUse();
        for (int timeouts = 0; timeouts < 3; timeouts++) {
            assertTrue(a.awaitingBlockWindow());
            assertFalse(a.canRepeatBlockUse(link));
        }
        var chest = new Window(377);
        assertEquals(SERVER_CANDIDATE, a.observe("T1", chest, true));
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 377, 71, 2);
        assertTrue(a.accepted(chest));
        assertFalse(a.awaitingBlockWindow());
        assertFalse(a.canRepeatBlockUse(link));
        assertEquals(FOREIGN, a.observe("T1", new Window(377), true));
    }

    @Test void onlyTheObservedClickAndItsOrderedPairOnTheSameConnectionCanUnlockRetry() {
        var a = target();
        var link = new Object();
        var other = new Object();
        a.trackBlockUse(link, new BlockPos3(377, 70, 2));
        a.beginUse();
        a.sentBlockUse(link, 377, 70, 2, 4);
        a.endUse();
        a.blockChanged(link, 376, 70, 2);
        a.blockChanged(other, 377, 70, 2);
        a.blockChanged(other, 376, 70, 2);
        assertFalse(a.canRepeatBlockUse(link));
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 378, 70, 2);
        a.blockChanged(link, 376, 70, 2);
        assertFalse(a.canRepeatBlockUse(link));
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 376, 70, 2);
        assertTrue(a.canRepeatBlockUse(link));
        assertFalse(a.canRepeatBlockUse(other));
        a.beginUse();
        a.sentBlockUse(link, 377, 70, 2, 2);
        a.endUse();
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 376, 70, 2);
        assertFalse(a.canRepeatBlockUse(link));
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 377, 70, 1);
        assertTrue(a.canRepeatBlockUse(link));
    }

    @Test void localPreviewsOtherClicksAndUnrelatedWindowsCannotAuthorizeABlockRetry() {
        var a = target();
        var link = new Object();
        a.trackBlockUse(link, new BlockPos3(377, 70, 2));
        a.beginUse();
        assertEquals(LOCAL_PREVIEW, a.observe("T1", new Window(377), true));
        a.sentBlockUse(link, 378, 70, 2, 1);
        a.sentBlockUse(link, 377, 70, 2, 255);
        a.endUse();
        a.sentBlockUse(link, 377, 70, 2, 1);
        a.blockChanged(link, 377, 70, 2);
        a.blockChanged(link, 377, 71, 2);
        assertFalse(a.canRepeatBlockUse(link));
        assertEquals(FOREIGN, a.observe("Other", new Window(378), false));
        assertFalse(a.awaitingBlockWindow());
        assertFalse(a.canRepeatBlockUse(link));
        assertTrue(target().canRepeatBlockUse(link)); // mod-specific opens keep their own timing
    }
}
