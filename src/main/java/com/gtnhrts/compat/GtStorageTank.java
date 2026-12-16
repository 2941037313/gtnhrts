package com.gtnhrts.compat;

/** GT 5.09.54 中采用输入槽、输出槽和展示槽的独立储罐。普通机器和流体仓也继承 BasicTank。 */
public final class GtStorageTank {
    private GtStorageTank() {}

    public static final int INPUT = 0;
    public static final int OUTPUT = 1;

    static boolean supports(Class<?> type) {
        for (Class<?> t = type; t != null; t = t.getSuperclass()) {
            if (isStorageBase(t.getName())) return true;
        }
        return false;
    }

    static boolean isStorageBase(String name) {
        return "gregtech.common.tileentities.storage.MTEDigitalTankBase".equals(name)
                || "gtPlusPlus.xmod.gregtech.common.tileentities.storage.MTETieredTank".equals(name);
    }

    public static boolean isContainerSlot(int slot) {
        return slot == INPUT || slot == OUTPUT;
    }
}
