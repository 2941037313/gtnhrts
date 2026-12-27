package com.gtnhrts.interaction.window;

import java.util.function.BiPredicate;

/**
 * 将一次实际方块交互产生的本地预测界面与 FML 随后打开的服务端界面关联起来。
 * 本地同步创建的容器（窗口编号为 0）不能用于点击物品栏。
 * 仅在客户端线程使用。玩家手动交互、发起新请求或请求超时时，由调用方使当前请求失效。
 */
public final class NativeGuiOpenAttempt<T> {
    public enum Event { LOCAL_PREVIEW, SERVER_CANDIDATE, FOREIGN }
    private final BiPredicate<String, T> target;
    private boolean withinUse, waiting;
    private T preview, accepted;

    public NativeGuiOpenAttempt(BiPredicate<String, T> target) { this.target = target; }

    public void beginUse() {
        withinUse = waiting = true;
        preview = accepted = null;
    }
    public void endUse() { withinUse = false; }

    public Event observe(String guiClass, T container, boolean unstamped) {
        if (!waiting || container == null || !target.test(guiClass, container)) {
            waiting = false;
            return Event.FOREIGN;
        }
        if (withinUse && unstamped) {
            preview = container;
            return Event.LOCAL_PREVIEW;
        }
        waiting = false;
        if (withinUse || container == preview) return Event.FOREIGN;
        accepted = container;
        return Event.SERVER_CANDIDATE;
    }

    public boolean accepted(T container) { return container != null && container == accepted; }
}
