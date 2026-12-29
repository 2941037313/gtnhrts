package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Method;

/**
 * 对接 GTNH 2.9.0 内置 {@code structurelib} + {@code structurecompat} 的纯客户端软反射桥接层。
 *
 * <p>用于检测已放置的多方块控制器是否实现 {@code ISurvivalConstructable} / {@code IConstructableProvider} /
 * {@code IMultiblockInfoContainer}，在背包中定位 StructureLib 全息投影仪
 * （{@code structurelib:item.structurelib.constructableTrigger}），并读取配置允许的自动放置点击间隔，
 * 使 {@link com.rtsforeman.legacy.production.execution.actions.StructureLibAutoBuildAction} 能无缝驱动 GTNH 原生基于 AE2 的多方块自动建造。</p>
 */
public final class StructureLibBridge {
    public static final String PROJECTOR_REGISTRY_ID = "structurelib:item.structurelib.constructableTrigger";

    private static boolean initDone;
    private static boolean available;
    private static Class<?> clsIConstructable;
    private static Class<?> clsISurvivalConstructable;
    private static Class<?> clsIConstructableProvider;
    private static Class<?> clsIMultiblockInfoContainer;
    private static Class<?> clsItemTrigger;
    private static Method mGetConstructable;
    private static Method mInfoContains;
    private static Object configInstance;
    private static Method mGetAutoPlaceInterval;
    private static Method mGetAutoPlaceBudget;

    private StructureLibBridge() {}

    private static void ensureInit() {
        if (initDone) return;
        initDone = true;
        try {
            clsIConstructable = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IConstructable");
            clsISurvivalConstructable = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.ISurvivalConstructable");
            clsIConstructableProvider = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider");
            clsIMultiblockInfoContainer = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IMultiblockInfoContainer");
            clsItemTrigger = Class.forName("com.gtnewhorizon.structurelib.item.ItemConstructableTrigger");
            mGetConstructable = clsIConstructableProvider.getMethod("getConstructable");
            mInfoContains = clsIMultiblockInfoContainer.getMethod("contains", Class.class);
            try {
                Class<?> cfgCls = Class.forName("com.gtnewhorizon.structurelib.ConfigurationHandler");
                configInstance = cfgCls.getField("INSTANCE").get(null);
                mGetAutoPlaceInterval = cfgCls.getMethod("getAutoPlaceInterval");
                mGetAutoPlaceBudget = cfgCls.getMethod("getAutoPlaceBudget");
            } catch (Throwable ignored) {}
            available = true;
        } catch (Throwable ignored) {
            available = false;
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        return available;
    }

    /** 若 {@code te} 是支持在生存模式下通过 StructureLib 自动搭建的多方块控制器，返回 true。 */
    public static boolean isSurvivalConstructableController(TileEntity te) {
        if (te == null || te.isInvalid()) return false;
        ensureInit();
        if (!available) return false;
        try {
            if (clsIConstructableProvider.isInstance(te)) {
                Object c = mGetConstructable.invoke(te);
                if (c != null && clsISurvivalConstructable.isInstance(c)) {
                    return true;
                }
            }
            if (clsISurvivalConstructable.isInstance(te)) {
                return true;
            }
            // GT5u 的 BaseMetaTileEntity / CommonBaseMetaTileEntity 通过 getMetaTileEntity() 暴露内部控制器实例
            try {
                Method mGetMte = te.getClass().getMethod("getMetaTileEntity");
                Object mte = mGetMte.invoke(te);
                if (mte != null && clsISurvivalConstructable.isInstance(mte)) {
                    return true;
                }
            } catch (NoSuchMethodException ignored) {}
            if (mInfoContains != null) {
                Object has = mInfoContains.invoke(null, te.getClass());
                if (has instanceof Boolean && (Boolean) has) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isHologramProjector(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return false;
        ensureInit();
        if (available && clsItemTrigger != null && clsItemTrigger.isInstance(stack.getItem())) {
            return true;
        }
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem()));
        return PROJECTOR_REGISTRY_ID.equalsIgnoreCase(reg)
                || reg.toLowerCase().contains("constructabletrigger");
    }

    /** 在玩家主物品栏（{@code 0..35}）中查找 StructureLib 全息投影仪，未找到时返回 {@code -1}。 */
    public static int findHologramProjectorSlot(EntityPlayer player) {
        if (player == null || player.inventory == null || player.inventory.mainInventory == null) return -1;
        for (int i = 0; i < player.inventory.mainInventory.length; i++) {
            if (isHologramProjector(player.inventory.mainInventory[i])) return i;
        }
        return -1;
    }

    /** 创建 StructureLib 全息投影仪的 {@link ItemStack} 物品原型（供 AE2 PacketPickBlock 检索拉取使用）。 */
    public static ItemStack createHologramProjectorPrototype() {
        try {
            Item item = GameData.getItemRegistry().getObject(PROJECTOR_REGISTRY_ID);
            if (item != null) return new ItemStack(item, 1, 0);
        } catch (Throwable ignored) {}
        return null;
    }

    public static ItemKey getHologramProjectorKey() {
        ItemStack proto = createHologramProjectorPrototype();
        if (proto != null) {
            ItemKey k = ItemKeyAdapter.fromStack(proto);
            if (k != null) return k;
        }
        return ItemKey.of(PROJECTOR_REGISTRY_ID, 0, "Multiblock Structure Hologram Projector");
    }

    /** 返回遵守 StructureLib 配置项 {@code autoPlaceInterval} 的安全触发点击间隔（毫秒）。 */
    public static long getSafeAutoPlaceIntervalMs() {
        ensureInit();
        if (available && configInstance != null && mGetAutoPlaceInterval != null) {
            try {
                int cfg = ((Number) mGetAutoPlaceInterval.invoke(configInstance)).intValue();
                return Math.max(350L, cfg + 120L);
            } catch (Throwable ignored) {}
        }
        return 550L;
    }

    public static int getAutoPlaceBudget() {
        ensureInit();
        if (available && configInstance != null && mGetAutoPlaceBudget != null) {
            try {
                return Math.max(1, ((Number) mGetAutoPlaceBudget.invoke(configInstance)).intValue());
            } catch (Throwable ignored) {}
        }
        return 25;
    }
}
