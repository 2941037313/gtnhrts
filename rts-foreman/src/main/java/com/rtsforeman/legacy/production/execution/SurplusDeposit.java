package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.compat.ChiselRecipeBridge;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.actions.StorageDepositAction;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationRegistry.StorageSelector;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 手动整理与订单回收共用选箱规则。这里只创建动作，不能停止正在恢复的订单。 */
public final class SurplusDeposit {
    private SurplusDeposit() {}

    static StorageDepositAction forManualSort(Minecraft mc, int targetFreeSlots) {
        Set<ItemKey> keep = keepTools(mc);
        int goal = Math.max(4, Math.min(34, targetFreeSlots));
        BlockPos3 chest = selectStorage(mc, keep, Math.min(12, goal), false, Set.of());
        return chest == null ? null : new StorageDepositAction(chest, keep, goal);
    }

    /** 续单按背包中的目标数量扣减订单。保留成品、取液容器和快捷栏，只暂存能取回的材料。 */
    public static StorageDepositAction forRecovery(Minecraft mc, ItemKey target, BlockPos3 resumeAt,
                                                    Set<BlockPos3> tried) {
        Set<ItemKey> keep = keepTools(mc);
        if (target != null) keep.add(target);
        ItemStack[] inventory = mc.thePlayer.inventory.mainInventory;
        Map<Integer, ItemKey> candidates = new HashMap<>();
        for (int i = 9; i < ProductionInventory.limit(inventory); i++) {
            ItemStack stack = inventory[i];
            if (stack == null || stack.stackSize <= 0 || stack.getMaxStackSize() <= 1
                    || stack.isItemStackDamageable() || ItemKeyAdapter.isEmptyFluidContainer(stack)
                    || ItemKeyAdapter.stackMatches(stack, target)) continue;
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key != null && !keep.contains(key)) candidates.put(i, key);
        }
        if (candidates.isEmpty()) return null;
        int goal = Math.min(4, candidates.size());
        BlockPos3 chest = selectStorage(mc, keep, goal, true, tried);
        return chest == null ? null : new StorageDepositAction(chest, keep, goal, resumeAt)
                .onlyRecoverySlots(candidates);
    }

    private static Set<ItemKey> keepTools(Minecraft mc) {
        Set<ItemKey> keep = new HashSet<>();
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || st.getItem() == null) continue;
            String reg = ItemKeyAdapter.getCachedRegistryId(st.getItem());
            if (reg.contains("gt.metatool") || reg.contains("WoodenBrickForm")
                    || st.getItem().getClass().getName().contains("ToolCore") || ChiselRecipeBridge.isChiselItem(st)
                    || UnifiedStorageBridge.isKeepUtilityItem(st)) {
                ItemKey key = ItemKeyAdapter.fromStack(st);
                if (key != null) keep.add(key);
            }
        }
        return keep;
    }

    private static BlockPos3 selectStorage(Minecraft mc, Set<ItemKey> keep, int goal,
                                           boolean recovery, Set<BlockPos3> tried) {
        StationRegistry registry = StationRegistry.get();
        StorageAccessConfig access = StorageAccessConfig.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = registry.getStorageContentsSnapshot();
        List<StorageSelector.DepositCandidate> candidates = new ArrayList<>();
        List<StorageSelector.DepositCandidate> mergeOnly = new ArrayList<>();
        for (WorldStation storage : registry.getStationsOfType(StationType.STORAGE)) {
            BlockPos3 pos = storage.pos;
            if (tried.contains(pos) || WorldStation.isVirtualBackpackPos(pos)
                    || !access.isStorageWritable(pos, null)) continue;
            if (recovery && !access.isStorageReadable(pos, feet)) continue;
            boolean wireless = StationRegistry.AE2_WIRELESS_POS.equals(pos);
            if (wireless) {
                if (!snap.containsKey(pos)) continue;
            } else {
                TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (recovery && (te == null || !registry.acceptsTerminalDeposit(pos, feet))) continue;
                if (UnifiedStorageBridge.isRestrictedNonDepositTile(te)
                        || registry.isAutomationBufferStorage(mc.theWorld, pos)) continue;
            }
            int free = wireless ? 9999 : registry.getKnownFreeSlots(pos);
            if (free == 0) {
                if (recovery) {
                    int room = StorageCapacity.countMergeablePlayerSlotsIntoFullChest(mc, snap.get(pos), keep);
                    if (room > 0) mergeOnly.add(new StorageSelector.DepositCandidate(pos, room));
                }
                continue;
            }
            int affinity = wireless ? 0 : StationRegistry.countMatchingDepositableTypes(
                    mc.thePlayer.inventory, snap.get(pos), keep);
            candidates.add(new StorageSelector.DepositCandidate(pos, free > 0 ? free : 27, affinity));
        }
        return candidates.isEmpty() ? StorageSelector.selectBestDeposit(mergeOnly, feet, 1)
                : StorageSelector.selectBestDeposit(candidates, feet, goal);
    }
}
