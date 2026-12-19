package com.gtnhrts.production.execution;

import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.production.execution.ProductionJob.StorageFullGuardPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class StorageCapacity {
    private StorageCapacity() {}

    /** 蓄水仓拆分空单元时只能借用主背包，快捷栏空位不能算进去。 */
    static int countFreeBackpackSlots(ItemStack[] inventory) {
        int free = 0;
        for (int i = 9; i < Math.min(inventory.length, 36); i++) {
            if (inventory[i] == null || inventory[i].stackSize <= 0) free++;
        }
        return free;
    }

    static int countFreeMainInvSlots(Minecraft mc) {
        int freeSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) freeSlots++;
        }
        return freeSlots;
    }

    /**
     * 解析目标存储位置中实际存放的 {@code key} 对应物品或流体容器的 {@code [maxStackSize, perContainerAmount]} 规格：
     * 优先读取储物抽屉原型或箱子快照中库存总量最大的真实流体容器（如堆叠上限为 1 的水陶桶 vs 64 的流体单元）。
     */
    static int[] resolveStoredContainerSpec(Minecraft mc,
                                             BlockPos3 storagePos,
                                             Map<ItemKey, Integer> chestStock,
                                             ItemKey key) {
        if (key == null) return new int[]{64, 1};
        if (key.isFluid()) {
            String wantFluid = key.getFluidName();
            if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
                TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
                if (StorageDrawerBridge.isStorageDrawer(te)) {
                    StorageDrawerBridge.SlotMatch match =
                            StorageDrawerBridge.findMatchingSlot(te, key);
                    if (match != null && match.prototype != null) {
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(match.prototype);
                        int perUnit = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        return new int[]{Math.max(1, match.prototype.getMaxStackSize()), perUnit};
                    }
                }
            }
            if (chestStock != null && !chestStock.isEmpty()) {
                int bestStack = -1;
                int bestUnit = 1000;
                long bestTotalMb = -1L;
                for (Map.Entry<ItemKey, Integer> ce : chestStock.entrySet()) {
                    ItemKey ck = ce.getKey();
                    int cnt = ce.getValue() != null ? ce.getValue() : 0;
                    if (ck == null || cnt <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                    ItemStack probe = ItemKeyAdapter.toStack(ck);
                    if (probe == null) continue;
                    FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                    if (fs != null && fs.getFluid() != null && fs.amount > 0
                            && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                        int ms = Math.max(1, probe.getMaxStackSize());
                        long totalMb = (long) cnt * (long) fs.amount;
                        if (totalMb > bestTotalMb || (totalMb == bestTotalMb && (bestStack < 0 || ms < bestStack))) {
                            bestTotalMb = totalMb;
                            bestStack = ms;
                            bestUnit = fs.amount;
                        }
                    }
                }
                if (bestStack > 0) {
                    return new int[]{bestStack, bestUnit};
                }
            }
            if (storagePos == null && chestStock == null) {
                BlockPos3 bestPos = null;
                Map<ItemKey, Integer> bestMap = null;
                int bestAvail = 0;
                for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : StationRegistry.get().getStorageContentsSnapshot().entrySet()) {
                    int av = countMatching(se.getValue(), key);
                    if (av > bestAvail) {
                        bestAvail = av;
                        bestPos = se.getKey();
                        bestMap = se.getValue();
                    }
                }
                if (bestPos != null && bestMap != null) {
                    return resolveStoredContainerSpec(mc, bestPos, bestMap, key);
                }
            }
            return new int[]{64, 1000};
        }
        if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
            TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
            if (StorageDrawerBridge.isStorageDrawer(te)) {
                StorageDrawerBridge.SlotMatch match =
                        StorageDrawerBridge.findMatchingSlot(te, key);
                if (match != null && match.prototype != null) {
                    return new int[]{Math.max(1, match.prototype.getMaxStackSize()), 1};
                }
            }
        }
        return new int[]{Math.max(1, ProductionPlanner.estimateMaxStackSize(key)), 1};
    }

    /** 解析目标存储容器内与 {@code key} 匹配的实际物品/流体容器原型栈，供玩家背包半组合并空间精确比对 NBT 与 Meta 使用。 */
    static ItemStack resolveStoredContainerPrototype(Minecraft mc,
                                                      BlockPos3 storagePos,
                                                      Map<ItemKey, Integer> chestStock,
                                                      ItemKey key) {
        if (key == null) return null;
        if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
            TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
            if (StorageDrawerBridge.isStorageDrawer(te)) {
                StorageDrawerBridge.SlotMatch match =
                        StorageDrawerBridge.findMatchingSlot(te, key);
                if (match != null && match.prototype != null) {
                    return match.prototype;
                }
            }
        }
        if (key.isFluid()) {
            if (chestStock != null && !chestStock.isEmpty()) {
                String wantFluid = key.getFluidName();
                ItemStack bestProto = null;
                long bestTotalMb = -1L;
                for (Map.Entry<ItemKey, Integer> ce : chestStock.entrySet()) {
                    ItemKey ck = ce.getKey();
                    int cnt = ce.getValue() != null ? ce.getValue() : 0;
                    if (ck == null || cnt <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                    ItemStack probe = ItemKeyAdapter.toStack(ck);
                    if (probe == null) continue;
                    FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                    if (fs != null && fs.getFluid() != null && fs.amount > 0
                            && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                        long totalMb = (long) cnt * (long) fs.amount;
                        if (totalMb > bestTotalMb) {
                            bestTotalMb = totalMb;
                            bestProto = probe;
                        }
                    }
                }
                return bestProto;
            }
            return null;
        }
        return ItemKeyAdapter.toStack(key);
    }

    /** 统计玩家主背包内现有同类未满组堆叠在不新占空槽的前提下还能合并容纳多少件 {@code key}。 */
    static int countMergeableContainerSpaceInPlayerInv(Minecraft mc,
                                                               ItemKey key,
                                                               ItemStack exactPrototype,
                                                               int expectedMaxStack) {
        if (expectedMaxStack <= 1 || mc == null || mc.thePlayer == null || key == null) {
            return 0;
        }
        int mergeSpace = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || st.getMaxStackSize() <= st.stackSize) continue;
            if (exactPrototype != null) {
                if (st.isItemEqual(exactPrototype) && ItemStack.areItemStackTagsEqual(st, exactPrototype)) {
                    mergeSpace += (st.getMaxStackSize() - st.stackSize);
                }
            } else if (!key.isFluid() && ItemKeyAdapter.stackMatches(st, key)) {
                mergeSpace += (st.getMaxStackSize() - st.stackSize);
            }
        }
        return mergeSpace;
    }

    /** 计算启动单批工序（或补料波次）针对输入项 {@code key} 所需的最低单批物料/毫桶门槛。 */
    static int computeSingleBatchMinForKey(ProductionPlan.PlannedStage stage,
                                                   ActiveMachineRun activeRun,
                                                   ItemKey key,
                                                   int perContainerAmount) {
        int safeUnit = key != null && key.isFluid() ? Math.max(1, perContainerAmount) : 1;
        if (activeRun != null || stage == null || key == null) {
            return safeUnit;
        }
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() != null && req.getValue() != null && req.getValue() > 0
                    && (req.getKey().matches(key) || key.matches(req.getKey()))) {
                int batches = Math.max(1, stage.batches);
                int perBatch = Math.max(1, (req.getValue() + batches - 1) / batches);
                return Math.min(req.getValue(), perBatch);
            }
        }
        return safeUnit;
    }

    /**
     * 统计当目标箱子已无空槽（{@code knownFree == 0}）时，玩家背包中有多少格非保护可堆叠杂物
     * 能够完整合并进该箱子现有的未满组同类堆叠槽位，从而真实腾出玩家背包空槽。
     */
    static int countMergeablePlayerSlotsIntoFullChest(Minecraft mc,
                                                              Map<ItemKey, Integer> chestStock,
                                                              Set<ItemKey> immediateKeep) {
        if (mc == null || mc.thePlayer == null || chestStock == null || chestStock.isEmpty()) {
            return 0;
        }
        Map<ItemKey, Integer> remainingPartialRoom = new LinkedHashMap<>();
        int mergeableSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            int maxStack = st.getMaxStackSize();
            if (maxStack <= 1 || st.isItemStackDamageable() || st.hasTagCompound()) continue;
            if (UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            if (ItemKeyAdapter.isEmptyFluidContainer(st) || ItemKeyAdapter.getContainedFluid(st) != null) continue;
            boolean protectedImmediate = false;
            if (immediateKeep != null) {
                for (ItemKey k : immediateKeep) {
                    if (ItemKeyAdapter.stackMatches(st, k)) {
                        protectedImmediate = true;
                        break;
                    }
                }
            }
            if (protectedImmediate) continue;
            ItemKey stKey = ItemKeyAdapter.fromStack(st);
            if (stKey == null || stKey.isFluid() || stKey.isSmelteryFluid()) continue;
            Integer room = remainingPartialRoom.get(stKey);
            if (room == null) {
                int chestCnt = chestStock.getOrDefault(stKey, 0);
                room = StorageFullGuardPolicy.computePartialStackMergeRoom(chestCnt, maxStack);
                remainingPartialRoom.put(stKey, room);
            }
            if (room >= st.stackSize) {
                mergeableSlots++;
                remainingPartialRoom.put(stKey, room - st.stackSize);
            }
        }
        return mergeableSlots;
    }

    static int countMatching(Map<ItemKey, Integer> map, ItemKey pattern) {
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey().matches(pattern)) sum += e.getValue();
        }
        return sum;
    }
}
