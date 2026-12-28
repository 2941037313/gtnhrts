package com.gtnhrts.interaction.window;

import com.gtnhrts.world.BlockPos3;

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
    private Object connection;
    private BlockPos3 targetBlock, neighbour;
    private boolean sawTarget;
    private volatile boolean answered;

    public NativeGuiOpenAttempt(BiPredicate<String, T> target) { this.target = target; }

    /** Vanilla chests and furnaces open synchronously on the server, before the two block updates.
     * This is evidence for retrying an open only. It never acknowledges an inventory click. */
    public void trackBlockUse(Object link, BlockPos3 block) {
        connection = link;
        targetBlock = block;
    }

    public void sentBlockUse(Object link, int x, int y, int z, int face) {
        if (!withinUse || link == null || link != connection || !matches(targetBlock, x, y, z)) return;
        neighbour = switch (face) {
            case 0 -> targetBlock.down();
            case 1 -> targetBlock.up();
            case 2 -> targetBlock.offset(0, 0, -1);
            case 3 -> targetBlock.offset(0, 0, 1);
            case 4 -> targetBlock.offset(-1, 0, 0);
            case 5 -> targetBlock.offset(1, 0, 0);
            default -> null;
        };
    }

    private static boolean matches(BlockPos3 block, int x, int y, int z) {
        return block != null && block.x == x && block.y == y && block.z == z;
    }

    public void blockChanged(Object link, int x, int y, int z) {
        if (link == null || link != connection || neighbour == null || !waiting || answered) return;
        if (sawTarget && matches(neighbour, x, y, z)) answered = true;
        sawTarget = matches(targetBlock, x, y, z);
    }

    public boolean awaitingBlockWindow() { return targetBlock != null && waiting; }

    public boolean canRepeatBlockUse(Object link) {
        return targetBlock == null || waiting && link == connection && answered;
    }

    public void beginUse() {
        neighbour = null;
        sawTarget = answered = false;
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
