package com.gtnhrts.production.execution;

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
}
