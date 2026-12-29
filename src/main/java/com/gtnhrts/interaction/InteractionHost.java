package com.gtnhrts.interaction;

import net.minecraft.item.ItemStack;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;

/**
 * 交互层向上层宿主的唯一反向回调契约。
 *
 * <p>用于取代原先底层容器协调器对 {@code TaskManager}、{@code LiquidCommanderScreen}、
 * {@code BuilderScreen}、{@code RtsDummyContainer} 的直接硬编码依赖。
 * 宿主在客户端启动时通过 {@link #bind(InteractionHost)} 注册实现；无头单元测试可不注册而安全使用 {@link #NOOP}。
 */
public interface InteractionHost {
    InteractionHost NOOP = new InteractionHost() {};

    /** 当前是否处于自动控制模式（自动合成 / 投影建造 / 农业 / 仓储搬运等）。 */
    default boolean isAutoControlActive() { return false; }

    /** A metered pour must return its mold before an unrelated manual interaction. */
    default boolean isMeteringCell() { return false; }

    /** 当前是否有需要容器自动化的后台任务运行。 */
    default boolean isContainerAutomationActive() { return false; }

    /** 该界面是否属于模组自身的 RTS 虚拟界面（打开它时不应视为玩家占用了服务端容器窗口）。 */
    default boolean isRtsVirtualScreen(GuiScreen screen) { return false; }

    /** 该容器是否属于纯客户端占位容器（windowId == 0，关闭时不应发送关窗包）。 */
    default boolean isRtsDummyContainer(Container container) { return false; }

    /** RTS 界面自身是否正处于本地拖拽终端/样板等非原版背包手持状态。 */
    default boolean isScreenHoldingLocalStack(GuiScreen screen) { return false; }

    /** 向玩家发送轻量提示（如“本次操作完成后打开背包”）。 */
    default void notifyUser(String message) {}

    /** 玩家在巡检/绑定模式下右键点击方块时的回调。 */
    default void onInspectionClick(Minecraft mc, BlockPos3 pos) {}

    /** 玩家在巡检/绑定模式下打开容器窗口时的回调。 */
    default void onInspectionWindow(Minecraft mc, Container container) {}

    /** 玩家手动发起方块/物品使用时的通知（供手动交付跟踪）。 */
    default void onManualUseRequested(BlockPos3 pos) {}

    /**
     * 为临时快捷栏换位挑选目标格（0..8）。返回负值表示由交互层按默认空位策略选择。
     * 上层可在此保护生产期间原有的快捷栏布局。
     */
    default int chooseHotbarSwapSlot(int preferred, boolean[] occupied) { return -1; }

    default boolean reservedInventorySlot(int slot) { return false; }

    /** Record a displaced stack for restoration by the owner of the current action. */
    default void onHotbarSwap(int main, int hotbar, ItemStack displaced) {}

    final class Holder {
        private static volatile InteractionHost current = NOOP;

        private Holder() {}

        public static InteractionHost current() {
            return current;
        }

        public static void bind(InteractionHost host) {
            current = host == null ? NOOP : host;
        }

        public static void reset() {
            current = NOOP;
        }
    }

    static InteractionHost current() {
        return Holder.current();
    }

    static void bind(InteractionHost host) {
        Holder.bind(host);
    }

    static void reset() {
        Holder.reset();
    }
}
