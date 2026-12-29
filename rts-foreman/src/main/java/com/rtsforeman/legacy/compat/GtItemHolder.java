package com.rtsforeman.legacy.compat;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.utils.item.IItemHandler;
import com.rtsforeman.legacy.navigation.world.ToolSet1710;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import gregtech.api.interfaces.tileentity.ICoverable;
import gregtech.api.modularui2.CoverGuiData;
import gregtech.common.covers.CoverChest;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 只读 GT 槽位扩展已同步给客户端的物品。机器本体的输入、输出和电路槽不在此处读取。 */
public final class GtItemHolder {
    private GtItemHolder() {}

    public static Map<Integer, Map<ItemKey, Integer>> contents(TileEntity tile) {
        if (!(tile instanceof ICoverable machine)) return Collections.emptyMap();
        Map<Integer, Map<ItemKey, Integer>> result = null;
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            if (!(machine.getCoverAtSide(side) instanceof CoverChest holder)) continue;
            IItemHandler slots = holder.getItems();
            if (slots == null || slots.getSlots() != holder.getSlotCount()) continue;
            Map<ItemKey, Integer> items = new LinkedHashMap<>();
            for (int index = 0; index < slots.getSlots(); index++) {
                ItemStack stack = slots.getStackInSlot(index);
                if (stack == null || stack.stackSize <= 0 || ToolSet1710.isUnusableForCrafting(stack)) continue;
                ItemKey key = ItemKeyAdapter.fromStack(stack);
                if (key != null) items.merge(key, stack.stackSize, Integer::sum);
            }
            if (items.isEmpty()) continue;
            if (result == null) result = new LinkedHashMap<>();
            result.put(side.ordinal(), items);
        }
        return result == null ? Collections.emptyMap() : result;
    }

    public static TileEntity openMachine(Container window) {
        if (!(window instanceof ModularContainer gui) || !(gui.getGuiData() instanceof CoverGuiData data)
                || !(data.getTileEntity() instanceof ICoverable) || !(data.getCover() instanceof CoverChest)
                || data.getCoverID() != data.getCover().getCoverID()) return null;
        return data.getTileEntity();
    }

    /** 取料必须是独立的覆盖板窗口。机器界面内的弹窗不能沿用普通箱子的点击逻辑。 */
    public static boolean matches(Container window, TileEntity tile, ForgeDirection side) {
        if (tile == null || openMachine(window) != tile) return false;
        CoverGuiData data = (CoverGuiData) ((ModularContainer) window).getGuiData();
        return !data.isPopUp() && data.getSide() == side;
    }

    public static boolean matchesSlots(Container window, int slotCount) {
        if (openMachine(window) == null) return false;
        CoverGuiData data = (CoverGuiData) ((ModularContainer) window).getGuiData();
        return slotCount == ((CoverChest) data.getCover()).getSlotCount();
    }
}
