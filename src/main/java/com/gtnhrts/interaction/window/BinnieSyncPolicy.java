package com.gtnhrts.interaction.window;

/**
 * Binnie 多页组合箱的异步槽注册与点击模式纯策略（零 Minecraft 依赖）。
 *
 * <p>Binnie 服务端建窗时仅有 0 个槽位，客户端打开 GUI 后本地立即构造 436 个槽位，
 * 再分批发送 {@code MessageCraftGUI(slot-reg)}；服务端分两次下发 {@code S30(400)} 与 {@code S30(436)}。
 * 在完整 {@code S30(436)} 到达前，服务端尚未注册玩家槽或全部箱格，此时任何点击都会失效或被
 * {@code transferStackInSlot} 恒返回 {@code null} 掩盖成伪确认 {@code S32(true)}。
 */
public final class BinnieSyncPolicy {
    public static final int MAX_BINNIE_FULL_SYNC_WAIT_TICKS = 60;

    public static final String BINNIE_CONTAINER_CLASS = "binnie.core.craftgui.minecraft.ContainerCraftGUI";
    public static final String TCON_STATION_CONTAINER_CLASS = "tconstruct.tools.inventory.CraftingStationContainer";
    private BinnieSyncPolicy() {}

    public static boolean isBinnieContainerClass(String containerClassName) {
        return BINNIE_CONTAINER_CLASS.equals(containerClassName);
    }

    public static boolean isCraftingStationContainerClass(String containerClassName) {
        return TCON_STATION_CONTAINER_CLASS.equals(containerClassName);
    }

    public static boolean isFullSlotRegistrationComplete(int playerSlots,
                                                         int storageSlots,
                                                         int expectedStorageSlots,
                                                         boolean fullWindowSynced) {
        return playerSlots == 36
                && expectedStorageSlots > 0 && storageSlots == expectedStorageSlots
                && fullWindowSynced;
    }

    /**
     * Binnie {@code ContainerCraftGUI.transferStackInSlot} 恒返回 {@code null}（绕过原版 {@code S32} 校验）且优先塞入快捷栏；
     * TConstruct {@code CraftingStationContainer.transferStackInSlot} 会在 {@code shiftClickToGrid} 或匠魂工具/箭矢上
     * 把物品吸进合成格。两者一律禁用 Shift 取物，统一走精确 {@code MODE_PICKUP} 搬运。
     */
    public static boolean allowShiftClickWithdraw(String containerClassName, boolean craftingStationProxy) {
        return !craftingStationProxy && !isBinnieContainerClass(containerClassName)
                && !isCraftingStationContainerClass(containerClassName);
    }
}
