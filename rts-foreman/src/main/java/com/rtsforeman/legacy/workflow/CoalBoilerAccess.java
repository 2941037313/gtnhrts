package com.rtsforeman.legacy.workflow;

import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.CommonMetaTileEntity;
import com.rtsforeman.legacy.world.GtMachineInspector;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/**
 * 目标能力适配器：把「燃煤锅炉」注册成通用工作流的一种目标类型 {@link #KIND}。
 *
 * <p>这里只负责 Minecraft/GT 侧的“认出锅炉、读 2 号燃料槽”；补什么物品、阈值 16、
 * 补到多少、多久查一次全部在工单配置里，不在这里。</p>
 */
public final class CoalBoilerAccess {
    /** 规则配置里的 targetKind 值。 */
    public static final String KIND = "coal_boiler";

    private CoalBoilerAccess() {}

    public enum Status {
        /** 区块还没加载：不能判断，跳过本轮（不算目标消失）。 */
        NOT_LOADED,
        /** 区块已加载，但目标不是这个能力类型。 */
        MISSING,
        /** 匹配成功，返回了一个燃料槽快照。 */
        READY
    }

    /** 读燃料槽的通用结果；具体“读到的这个物品是不是配置的燃料”由运行时按工单配置判断。 */
    public static final class Inspection {
        public final Status status;
        public final String targetName;
        public final ItemStack fuelStack;
        /** 锅炉当前水量（mB）；水位守卫用，和补料配置的 minWaterMb 比较。 */
        public final int waterAmount;
        // ---- v2（工作流图）：锅炉看护需要的额外读数 ----
        /** 水罐容量（mB），MTEBoiler.getCapacity() = 16000。 */
        public final int waterCapacity;
        /** 温度（mTemperature，20..500）。 */
        public final int temperature;
        /** 是否处于「干烧过」状态（mHadNoWater）：此时温度 >100 还加水会爆炸。 */
        public final boolean hadNoWater;
        /** 3 号槽（灰烬副产物）。 */
        public final ItemStack ashStack;

        private Inspection(Status status, String targetName, ItemStack fuelStack, int waterAmount,
                           int waterCapacity, int temperature, boolean hadNoWater, ItemStack ashStack) {
            this.status = status;
            this.targetName = targetName == null ? "" : targetName;
            this.fuelStack = fuelStack;
            this.waterAmount = waterAmount;
            this.waterCapacity = waterCapacity;
            this.temperature = temperature;
            this.hadNoWater = hadNoWater;
            this.ashStack = ashStack;
        }

        public boolean ready() {
            return status == Status.READY;
        }
    }

    private static final Inspection NOT_LOADED =
            new Inspection(Status.NOT_LOADED, "", null, 0, 0, 20, false, null);
    private static final Inspection MISSING =
            new Inspection(Status.MISSING, "", null, 0, 0, 20, false, null);

    public static Inspection inspect(World world, int x, int y, int z) {
        if (world == null) return NOT_LOADED;
        if (!world.blockExists(x, y, z)) return NOT_LOADED;
        return inspectTile(world.getTileEntity(x, y, z));
    }

    public static Inspection inspectTile(TileEntity te) {
        if (!(te instanceof IGregTechTileEntity)) return MISSING;
        IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
        if (mte == null) return MISSING;
        String cls = mte.getClass().getSimpleName();
        // MTEBoilerSteel extends MTEBoilerBronze；两者都是单方块燃煤锅炉，2 号槽是燃料槽。
        if (!"MTEBoilerBronze".equals(cls) && !"MTEBoilerSteel".equals(cls)) return MISSING;

        ItemStack fuel = null;
        if (mte instanceof CommonMetaTileEntity) {
            ItemStack[] inv = ((CommonMetaTileEntity) mte).mInventory;
            if (inv != null && inv.length > 2) fuel = inv[2];
        }
        String name;
        try {
            name = mte.getLocalName();
        } catch (Throwable t) {
            name = "MTEBoilerSteel".equals(cls) ? "高压燃煤锅炉" : "小型燃煤锅炉";
        }
        if (name == null || name.isEmpty()) {
            name = "MTEBoilerSteel".equals(cls) ? "高压燃煤锅炉" : "小型燃煤锅炉";
        }
        int waterAmount = 0;
        try {
            waterAmount = GtMachineInspector.readBoilerWaterAmount(mte);
        } catch (Throwable ignored) {
        }
        ItemStack ash = null;
        if (mte instanceof CommonMetaTileEntity) {
            ItemStack[] inv = ((CommonMetaTileEntity) mte).mInventory;
            if (inv != null && inv.length > 3) ash = inv[3];
        }
        int capacity = 16000;
        try {
            java.lang.reflect.Method m = mte.getClass().getMethod("getCapacity");
            Object v = m.invoke(mte);
            if (v instanceof Number) capacity = ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        int temperature = 20;
        boolean hadNoWater = false;
        try {
            temperature = readInt(mte, "mTemperature", 20);
            hadNoWater = readBool(mte, "mHadNoWater");
        } catch (Throwable ignored) {
        }
        return new Inspection(Status.READY, name, fuel, waterAmount, capacity, temperature, hadNoWater, ash);
    }

    private static int readInt(Object o, String field, int def) {
        try {
            java.lang.reflect.Field f = findField(o.getClass(), field);
            if (f == null) return def;
            f.setAccessible(true);
            return f.getInt(o);
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean readBool(Object o, String field) {
        try {
            java.lang.reflect.Field f = findField(o.getClass(), field);
            if (f == null) return false;
            f.setAccessible(true);
            return f.getBoolean(o);
        } catch (Throwable t) {
            return false;
        }
    }

    private static java.lang.reflect.Field findField(Class<?> c, String name) {
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }
}
