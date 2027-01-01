package com.gtnhrts.compat;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import gregtech.api.modularui2.CoverGuiData;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.common.tileentities.storage.MTEDigitalTankBase;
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
        var remote = com.gtnhrts.world.RemoteMteGuiProbe.actionTile(window);
        if (remote != null) return UnifiedStorageBridge.isGtDigitalTank(remote) ? remote : null;
        if (!(window instanceof ModularContainer gui) || !(gui.getGuiData() instanceof PosGuiData data)
                || data instanceof CoverGuiData) return null;
        TileEntity tile = data.getTileEntity();
        return UnifiedStorageBridge.isGtDigitalTank(tile) ? tile : null;
    }

    public static boolean matchesWindow(Container window, TileEntity expected) {
        // 旧版 GT 不提供 PosGuiData，继续通过库存槽编号核对。
        return !(window instanceof ModularContainer) || (expected != null && expected == openedTank(window));
    }

    /** 单向存液允许 GT++ 分级罐。数字缸仍须核对两个销毁开关和真实容量。 */
    public static int storageCapacity(TileEntity tile) {
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()) return 0;
        var meta = gt.getMetaTileEntity();
        if (meta instanceof MTEDigitalTankBase tank) {
            int capacity = tank.getCapacity();
            return safeForRefill(tank.isVoidFluidPart(), tank.isVoidFluidFull(),
                    tank.getRealCapacity(), capacity) ? capacity : 0;
        }
        return meta instanceof gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank tank
                ? Math.max(0, tank.getCapacity()) : 0;
    }

    /** 数字缸开启销毁时 getCapacity() 可能返回 MAX_VALUE。只信本次窗口同步的开关和物理容量。 */
    public static boolean safeForRefill(TileEntity tile, int capacity) {
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()) return false;
        var meta = gt.getMetaTileEntity();
        return meta instanceof MTEDigitalTankBase tank && safeForRefill(tank.isVoidFluidPart(),
                tank.isVoidFluidFull(), tank.getRealCapacity(), capacity);
    }

    static boolean safeForRefill(boolean voidOverflow, boolean voidAll, int physical, int displayed) {
        return !voidOverflow && !voidAll && physical > 0 && physical == displayed;
    }

    public static boolean isContainerSlot(int slot) {
        return slot == INPUT || slot == OUTPUT;
    }

    /**
     * GT 超级缸/量子缸及分级储罐在客户端不会主动同步液量，未开窗时客户端 mFluid 默认为 null。
     * 只有打开储罐界面并确认同步后，空读数才可作为空罐写入缓存；关窗后的空读数绝不能覆盖已有缓存。
     */
    public static boolean canAcceptSnapshot(boolean windowOpen, boolean windowSynced, boolean hasFluid) {
        if (hasFluid) return true;
        return windowOpen && windowSynced;
    }
}
