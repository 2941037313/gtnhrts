package com.rtsforeman.legacy.compat;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import gregtech.api.modularui2.CoverGuiData;
import net.minecraft.inventory.Container;
import net.minecraft.tileentity.TileEntity;

/** GT 5.09.54 中采用输入槽、输出槽和展示槽的独立储罐。普通机器和流体仓也继承 BasicTank。 */
public final class GtStorageTank {
    private GtStorageTank() {}

    public static final int INPUT = 0;
    public static final int OUTPUT = 1;

    public static boolean supports(Class<?> type) {
        for (Class<?> t = type; t != null; t = t.getSuperclass()) {
            if (isStorageBase(t.getName())) return true;
        }
        return false;
    }

    static boolean isDigital(Class<?> type) {
        for (Class<?> t = type; t != null; t = t.getSuperclass()) {
            if ("gregtech.common.tileentities.storage.MTEDigitalTankBase".equals(t.getName())) return true;
        }
        return false;
    }

    static boolean isStorageBase(String name) {
        return "gregtech.common.tileentities.storage.MTEDigitalTankBase".equals(name)
                || "gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank".equals(name);
    }

    /** MUI2 用面板坐标标识储罐，不能用上一次准星指向的位置认领窗口。 */
    public static TileEntity openedTank(Container window) {
        if (!(window instanceof ModularContainer gui) || !(gui.getGuiData() instanceof PosGuiData data)
                || data instanceof CoverGuiData) return null;
        TileEntity tile = data.getTileEntity();
        return UnifiedStorageBridge.isGtDigitalTank(tile) ? tile : null;
    }

    public static boolean matchesWindow(Container window, TileEntity expected) {
        // 旧版 GT 不提供 PosGuiData，继续通过库存槽编号核对。
        return !(window instanceof ModularContainer) || (expected != null && expected == openedTank(window));
    }

    public static boolean isContainerSlot(int slot) {
        return slot == INPUT || slot == OUTPUT;
    }
}
