package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropPlotState;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.actions.StorageFetchAction;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemStack;

import java.util.*;

import static com.rtsforeman.legacy.features.crops.CropsNhRegistryBridge.*;

/** 按实际架上储量养护。取料、等待服务端同步和浇水都有上限，不能阻断正常繁育。 */
final class CropCare {
    private final Map<BlockPos3,Long> fed = new HashMap<>();
    private long nextWater, nextSupply;
    private int watering;
    private BlockPos3 wateringAt;
    String status;

    static boolean can(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return false;
        int meta = stack.getItemDamage();
        return (meta == 0 || meta == 3) && "extrautilities:watering_can".equalsIgnoreCase(
                GameData.getItemRegistry().getNameForObject(stack.getItem()));
    }

    static int canSlot(Minecraft mc) {
        var inv = mc.thePlayer.inventory.mainInventory;
        int found = -1;
        for (int i=0;i<inv.length;i++) {
            if (!can(inv[i])) continue;
            if (inv[i].getItemDamage() == 3) return i;
            if (found < 0) found = i;
        }
        return found;
    }

    static int threshold(boolean parent, boolean improve, int cap) {
        // 默认双亲杂交取两株最低肥力，50 起使用中档波动。骨粉上限只有 30。
        return cap < 50 ? Math.max(1,cap-10) : improve && parent ? 55 : 35;
    }

    static CropPlotState hungry(List<CropPlotState> plots, List<BlockPos3> parents, boolean improve,
                                boolean highTier, int cap, Map<BlockPos3,Long> fed, long now) {
        CropPlotState best = null;
        for (var p : plots) {
            if (p.weed || p.sick || now < fed.getOrDefault(p.pos,0L)) continue;
            boolean parent = parents.contains(p.pos);
            if (parent && p.isEmpty() || !parent && p.mature) continue;
            if (!improve && !(p.isEmpty() ? highTier : !p.mature && getCropTier(p.cropId) >= 4)) continue;
            if (p.fertilizerStorage >= threshold(parent,improve,cap)) continue;
            if (best == null || parent && !parents.contains(best.pos)
                    || parent == parents.contains(best.pos) && p.fertilizerStorage < best.fertilizerStorage) best = p;
        }
        return best;
    }

    CropPlotState hungryPlot(List<CropPlotState> plots, List<BlockPos3> parents, boolean improve, boolean highTier,
                             int cap, long now) {
        return hungry(plots,parents,improve,highTier,cap,fed,now);
    }

    boolean wantWater(List<CropPlotState> plots, long now) {
        return now >= nextWater && plots.stream().anyMatch(p -> !p.sick && !p.weed && !p.mature && p.waterStorage < 25);
    }

    StorageFetchAction supply(List<Map.Entry<BlockPos3,Map<ItemKey,Integer>>> stores,
                              boolean fertilizer, boolean water, long now) {
        if (now < nextSupply || !(fertilizer || water)) return null;
        nextSupply = now + 30000L;
        BlockPos3 foodAt = null, canAt = null;
        ItemKey food = null, wateringCan = null;
        int best = 0, units = 0;
        for (var store : stores) {
            if (store.getValue() == null) continue;
            for (var e : store.getValue().entrySet()) {
                var key = e.getKey();
                if (key == null || e.getValue() <= 0) continue;
                if (water && wateringCan == null && key.registryId.equalsIgnoreCase("extrautilities:watering_can")
                        && can(ItemKeyAdapter.toStack(key))) {
                    canAt = store.getKey();
                    wateringCan = key;
                }
                if (!fertilizer || best >= 100) continue;
                int power = getFertilizerPotency(ItemKeyAdapter.toStack(key));
                if (power > best) {
                    foodAt = store.getKey();
                    best = power;
                    food = key;
                    units = Math.min(e.getValue(), Math.min(16, (300+power-1)/power));
                }
            }
        }
        if (food == null && wateringCan == null) return null;
        var take = new LinkedHashMap<ItemKey,Integer>();
        if (food != null) take.put(food,units);
        if (wateringCan != null && (food == null || canAt.equals(foodAt))) take.put(wateringCan,1);
        else if (wateringCan != null) nextSupply = now + 3000L;
        return new StorageFetchAction(food != null ? foodAt : canAt,take);
    }

    boolean canFetch(long now) { return now >= nextSupply; }

    boolean feed(Minecraft mc, CropPlotState p, int slot, long now) {
        var aim = InputOverrideHandler.findReachableBlockHit(mc,p.pos);
        if (aim == null) return false;
        if (slot >= 9) {
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc,slot,4);
            return true;
        }
        select(mc,slot);
        var input = NavigationEngine.get().input();
        input.setLookTarget(aim.rotation,false);
        input.rightClickBlockNow(mc,aim);
        fed.put(p.pos,now+2200L);
        status = "给作物架施肥 @" + p.pos;
        GtnhRtsMod.LOG.info("[CropsNH] Apply fertilizer @{} (was {})",p.pos,p.fertilizerStorage);
        return true;
    }

    private void select(Minecraft mc,int slot) {
        NavigationEngine.get().cancel();
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
    }

    boolean startWater(Minecraft mc, List<CropPlotState> plots, BlockPos3 center, int slot, long now) {
        if (mc.thePlayer.isUsingItem() || mc.currentScreen != null && !mc.currentScreen.allowUserInput) return false;
        // 水壶按持续使用生效，不能对双层架重复右击。瞄准中心可以同时覆盖四个相邻亲本。
        var pos = plots.stream().filter(p -> !p.mature && !p.weed && p.waterStorage < 25)
                .map(p -> p.pos).findFirst().orElse(null);
        if (pos == null) return false;
        if (center != null && plots.stream().anyMatch(p -> p.pos.equals(center))) pos = center;
        var aim = InputOverrideHandler.findReachableBlockHit(mc,pos);
        if (aim == null) return false;
        if (slot >= 9) {
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc,slot,4);
            return true;
        }
        select(mc,slot);
        wateringAt = pos;
        status = "浇水 @" + pos;
        nextWater = now + 15000L;
        watering = 24;
        NavigationEngine.get().input().setLookTarget(aim.rotation,false);
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindUseItem.getKeyCode(),true);
        InputOverrideHandler.sendUseItemFacing(mc,mc.thePlayer.getHeldItem(),aim.rotation);
        GtnhRtsMod.LOG.info("[CropsNH] Watering @{}",pos);
        return true;
    }

    boolean active() { return watering > 0; }

    void tick(Minecraft mc) {
        var aim = InputOverrideHandler.findReachableBlockHit(mc,wateringAt);
        if (--watering <= 0 || aim == null || !can(mc.thePlayer.getHeldItem())
                || !mc.thePlayer.isUsingItem() || !CropsNhAutoController.isCropStickTile(
                mc.theWorld.getTileEntity(wateringAt.x,wateringAt.y,wateringAt.z))) {
            stop(mc);
            return;
        }
        NavigationEngine.get().input().setLookTarget(aim.rotation,false);
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindUseItem.getKeyCode(),true);
    }

    void stop(Minecraft mc) {
        if (wateringAt == null) return;
        watering = 0;
        wateringAt = null;
        if (mc == null) return;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindUseItem.getKeyCode(),false);
        if (mc.thePlayer != null && mc.playerController != null && can(mc.thePlayer.getItemInUse()))
            mc.playerController.onStoppedUsingItem(mc.thePlayer);
        NavigationEngine.get().input().clearLookTarget();
    }
}
