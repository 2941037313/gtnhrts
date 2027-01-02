package com.gtnhrts.production.execution;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.actions.MachineInputLoans;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 已关闭机器窗口后的空容器补给。只记录液槽实量，回访时重新读取窗口并核对归属。 */
public final class DrainResupply {
    private static final int MAX_VISITS_WITHOUT_DRAIN = 3;
    private static final int MAX_FETCHES = 8;
    private final Map<ItemKey, Set<BlockPos3>> exhausted = new LinkedHashMap<>();
    static final class Budget {
        private int visits, fetches;
        void revisit() { visits++; }
        boolean stalled() { return visits > MAX_VISITS_WITHOUT_DRAIN; }
        boolean beginFetch() {
            if (stalled() || fetches >= MAX_FETCHES) return false;
            fetches++;
            return true;
        }
        void reset() { visits = fetches = 0; }
    }

    private final Budget budget = new Budget();
    private FluidStack sample;
    private BlockPos3 port;
    private boolean previous, inputReturn;
    private int plannedMb, quotaMb;
    private int neededMb = Integer.MAX_VALUE;
    private boolean recycled, recheck;
    private ItemKey fetching;

    public boolean pending() { return sample != null; }

    void reserve(DrainCargo cargo, Map<ItemKey, Integer> demand) {
        if (!pending()) return;
        var key = ItemKey.fluid(sample.getFluid().getName());
        int amount = Math.min(quotaMb, sample.amount);
        if (previous) cargo.allocate(Map.of(key, amount));
        else demand.merge(key, Math.max(amount, plannedMb), Math::max);
    }
    public boolean previous() { return previous; }
    public BlockPos3 port() { return port; }

    public void request(BlockPos3 port, FluidStack fluid, boolean previous, int remainingOutputMb) {
        request(port, fluid, previous, remainingOutputMb, Integer.MAX_VALUE);
    }

    public void request(BlockPos3 port, FluidStack fluid, boolean previous, int remainingOutputMb, int quotaMb) {
        if (fluid == null || fluid.getFluid() == null || fluid.amount <= 0 || port == null || pending())
            throw new IllegalStateException("Invalid drain resupply");
        if (quotaMb <= 0) throw new IllegalArgumentException("No liquid left to collect");
        this.quotaMb = quotaMb;
        this.port = port;
        this.previous = previous;
        sample = fluid.copy();
        plannedMb = Math.min(quotaMb, Math.max(0, remainingOutputMb));
        budget.revisit();
    }

    /** 输入余液仍按本批回收，不能因缺容器把原工序重新派发。 */
    public void requestReturn(BlockPos3 port, FluidStack fluid) {
        request(port, fluid, false, 0);
        inputReturn = true;
    }

    // 允许最后一个普通单元装满，避免小缺口优先灌满大储罐。
    public static int materialLimit(int needed) {
        return (int) Math.min(Integer.MAX_VALUE, (needed + 999L) / 1000 * 1000);
    }

    /** 找料按缺口备空罐。实槽仍按完整液位模拟，最后一只允许多装。 */
    public void requestMaterial(BlockPos3 port, FluidStack fluid, int needed) {
        request(port, fluid, false, 0);
        neededMb = needed;
    }

    /** 仅经两端核对的排液或玩家明确继续才能重置。取回空瓶本身不是排液进展。 */
    public void resetAttempts() {
        budget.reset();
        unsafe = null;
        exhausted.clear();
        recycled = false;
        fetching = null;
    }

    void resume() {
        resetAttempts();
        // 玩家可能已手动取空液槽，不能以背包没有空单元为由阻止回访。
        recheck = pending();
    }

    boolean recheck() { return recheck; }

    public void returning() {
        recheck = false;
        unsafe = null;
        displaced = inputReturn = false;
        supply = null;
        sample = null;
        neededMb = Integer.MAX_VALUE;
        fetching = null;
    }

    public boolean stalled() { return budget.stalled(); }

    boolean mayRecycle() {
        if (recycled) return false;
        recycled = true;
        return true;
    }

    /** 已确认背包有空格，当前携带和可取的容器均不能接收这笔余液。 */
    public String missingContainerMessage() {
        if (!pending() || quotaMb < sample.amount || displaced || unsafe != null) return message();
        return sample.amount + " mB " + sample.getFluid().getName() + " @" + port
                + (sample.amount % 1000 == 0
                ? RtsI18n.zhEn("，未找到可用容器，请带上能装这种液体的空罐", ". Bring a compatible empty container")
                : RtsI18n.zhEn("，还差能装 " + sample.amount % 1000 + " mB 零头的容器。可用空通用流体单元或能继续装入这种液体的储罐",
                ". Bring a Universal Fluid Cell or a compatible tank with room for the last " + sample.amount % 1000 + " mB"));
    }

    public String message() {
        if (!pending()) return "";
        if (supply == null && unsafe != null) return unsafe + " @" + port;
        if (quotaMb < sample.amount) {
            return RtsI18n.zhEn("仓内有额外库存，请准备单次最多能装 " + quotaMb + " mB 的空容器",
                    "Surplus in tank. Supply a container taking at most " + quotaMb + " mB per fill")
                    + " (" + sample.getFluid().getName() + ") @" + port;
        }
        String label = previous ? RtsI18n.zhEn("投料前需收回的余液", "Fluid to remove before loading") : RtsI18n.zhEn("待收流体", "Fluid to collect");
        return label + " " + sample.amount + " mB " + sample.getFluid().getName() + " @" + port
                + (sample.amount % 1000 == 0
                ? RtsI18n.zhEn("，请准备能装这种液体的空容器并腾出背包空格后继续",
                        ". Provide compatible empty containers and some inventory space, then resume.")
                : RtsI18n.zhEn("，余量需要可装零头的空容器（如空通用流体单元），请腾出背包空格后继续",
                        ". Provide a partial-fill container such as an empty Universal Fluid Cell and free inventory space."));
    }

    /** 只能在机器确实还能补满一桶、且订单至少还需一桶时等液位上升。 */
    public static boolean waitForFullCell(int amount, int remaining, boolean working, int capacity) {
        return working && amount > 0 && amount < 1000 && remaining >= 1000 && capacity >= 1000;
    }

    static int target(int observedMb, int plannedMb, boolean previous, boolean partial, int unitMb) {
        if (observedMb <= 0 || unitMb <= 0 || !partial && observedMb < unitMb) return 0;
        // 旧液不能计入订单，即使两次排液恰好能凑一桶也不能先当作同一个满单元。
        long current = Math.max(0, plannedMb);
        long amount = previous ? observedMb : Math.max(observedMb, current);
        long roundUp = partial ? unitMb - 1L : 0;
        long n = (amount + roundUp) / unitMb;
        if (previous) n += (current + roundUp) / unitMb;
        return (int) Math.min(32, n);
    }

    /** 不把整桶容器、预留空单元、工具或专用流体部件计作可供零头使用的空位。 */
    public boolean hasCompatible(Minecraft mc, Map<ItemKey, Integer> reserved) {
        if (!pending() || supply != null) return false;
        var left = new LinkedHashMap<>(reserved);
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (safeAmount(mc, st) == 0) continue;
            if (ProductionInventory.availableInStack(st, left) > 0
                    && (st.stackSize == 1 || ProductionInventory.freeSlots(mc) > 0)) return true;
        }
        return false;
    }

    /** 不安全的罐等同于没有可用罐，先走仓库补给。保留原因为最后的提示。 */
    public FluidGuiHelper.DrainFit usable(Minecraft mc, FluidGuiHelper.DrainFit fit) {
        if (fit == null || HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) return fit;
        unsafe = HotItemSafetyHelper.carrierWarning(fit.filled());
        return null;
    }

    private int safeAmount(Minecraft mc, ItemStack empty) {
        if (!pending() || empty == null || empty.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(empty)
                || !ItemKeyAdapter.isEmptyFluidContainer(empty)) return 0;
        var fill = FluidGuiHelper.simulatedDrain(empty, sample, false);
        if (fill == null || fill.unitMb() > Math.min(quotaMb, sample.amount)) return 0;
        if (HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fill.filled())) return fill.unitMb();
        unsafe = HotItemSafetyHelper.carrierWarning(fill.filled());
        return 0;
    }

    /** 补做通用单元前也模拟装完后的温度和实际装量。 */
    boolean canUseNewCell(Minecraft mc) {
        return pending() && !previous && !inputReturn && !displaced && !stalled() && neededMb == Integer.MAX_VALUE
                && safeAmount(mc, ItemKeyAdapter.toStack(ItemKeyAdapter.getUniversalFluidCellKey())) > 0;
    }

    record Choice(BlockPos3 source, ItemKey key, int count) {}

    static Choice choose(Map<BlockPos3, Map<ItemKey, Integer>> stores, Map<ItemKey, Integer> reserved,
                         Map<ItemKey, Set<BlockPos3>> exhausted, BlockPos3 origin, BlockPos3 port,
                         ItemKey key, int want) {
        if (key == null || want <= 0) return null;
        Set<BlockPos3> skip = exhausted.getOrDefault(key, Set.of());
        int total = 0;
        BlockPos3 selected = null;
        int best = 0;
        double distance = Double.MAX_VALUE;
        for (var store : stores.entrySet()) {
            var pos = store.getKey();
            if (pos == null || pos.equals(port) || skip.contains(pos)) continue;
            int stock = StorageCapacity.countMatching(store.getValue(), key);
            if (stock <= 0) continue;
            total = StageSupplies.add(total, stock);
            int take = Math.min(want, stock);
            double d = WorldStation.effectiveStorageDistSq(pos, origin);
            if (take > best || (take == best && d < distance)) {
                selected = pos;
                distance = d;
                best = take;
            }
        }
        int free = total - FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, key);
        return selected == null || free <= 0 ? null : new Choice(selected, key, Math.min(free, best));
    }

    static int batchLimit(int slots, int stackLimit) {
        if (slots <= 0 || stackLimit <= 0) return 0;
        // 仅剩一格时带一只空瓶，灌满仍可放回原格。
        return slots == 1 ? 1 : stackLimit == 1 ? Math.min(2, slots - 1) : stackLimit;
    }

    static List<ItemKey> candidates(ItemKey universal, int observedMb, int plannedMb) {
        ItemKey cell = ItemKey.of("IC2:itemCellEmpty", 0);
        ItemKey bucket = ItemKey.of("minecraft:bucket", 0);
        ItemKey clay = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0);
        // 只剩一只 UFC 时，先取能装整桶的普通容器，避免往返后只剩 200 mB 却无处可装。
        if (observedMb >= 1000 && (observedMb % 1000 != 0 || plannedMb % 1000 != 0))
            return List.of(cell, bucket, clay, universal);
        return List.of(universal, cell, bucket, clay);
    }

    /** 同液罐至少接走一半才优先；同档优先一趟装完，等量时留用背包里的容器。 */
    static long rank(boolean bulk, boolean same, boolean universal, int gain, int amount) {
        if (gain <= 0 || gain > amount || same && (!bulk || 2L * gain < amount)) return 0;
        int tier = same ? 4 : bulk ? 3 : universal ? 2 : 1;
        return ((long) tier << 32) + gain;
    }

    private record Supply(BlockPos3 source, ItemKey key, int held, int capacity, long rank) {
        boolean matches(ItemStack actual, FluidStack sample) {
            var content = ItemKeyAdapter.getContainedFluid(actual);
            return key.equals(ItemKeyAdapter.fromStack(actual)) && capacity == ItemKeyAdapter.getContainerCapacity(actual)
                    && (held == 0 ? ItemKeyAdapter.isEmptyFluidContainer(actual)
                    : content != null && content.isFluidEqual(sample) && content.amount == held && held < capacity);
        }
    }

    private Supply supply;
    private boolean displaced;

    private String unsafe;

    private long score(Minecraft mc, FluidSlotSyncHandler tank, ItemStack stack, boolean allowPour) {
        if (!ItemKeyAdapter.canSupplyMachineFluid(stack)) return 0;
        boolean bulk = ItemKeyAdapter.isBulkFluidCarrier(stack);
        boolean same = !ItemKeyAdapter.isEmptyFluidContainer(stack);
        if (same && !bulk) return 0;
        var liquid = tank.getValue();
        var fill = FluidGuiHelper.simulatedDrain(stack, liquid, true);
        if (fill == null) return 0;
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fill.filled())) {
            unsafe = HotItemSafetyHelper.carrierWarning(fill.filled());
            return 0;
        }
        if (same && !FluidGuiHelper.canDrainInto(tank, stack)) {
            var plan = allowPour ? FluidGuiHelper.refillPlan(tank, stack, liquid.amount) : null;
            if (plan == null || plan.gain() != fill.unitMb()) return 0;
        }
        long fit = rank(bulk, same, ItemKeyAdapter.isEmptyUniversalFluidCell(stack), fill.unitMb(), liquid.amount);
        return fit == 0 ? 0 : FluidCarrierChoice.ranked(stack, fit);
    }

    /** 在关窗前按真实液槽模拟。仓库键不含装量，必须逐仓按实测样本选择并在取件时复查。 */
    public FluidGuiHelper.DrainFit selectInput(Minecraft mc, BlockPos3 pos, ContainerSlotAdapter slots,
            FluidSlotSyncHandler tank, boolean allowPour, Map<ItemKey, Integer> local,
            Map<ItemKey, Integer> demand, MachineInputLoans loans) {
        unsafe = null;
        FluidStack liquid = tank.getValue();
        var fluid = ItemKey.fluid(liquid.getFluid().getName());
        boolean reservedFluid = demand.getOrDefault(fluid, 0) > 0;
        var pending = new LinkedHashMap<>(local);
        long best = 0;
        FluidGuiHelper.DrainFit carried = null;
        for (var slot : slots.playerSlots) {
            var st = slot.getStack();
            if (st == null || !slot.canTakeStack(mc.thePlayer)) continue;
            boolean borrowed = loans.awaitingFill(st);
            if (!borrowed && (loans.protects(st) || ProductionInventory.availableInStack(st, pending) <= 0
                    || reservedFluid && !ItemKeyAdapter.isEmptyFluidContainer(st))) continue;
            long score = score(mc, tank, st, allowPour);
            if (score <= best) continue;
            var fit = FluidGuiHelper.drainFit(slots, slot, liquid, true);
            if (fit.room() == 0) continue;
            best = score;
            carried = fit;
        }

        supply = null;
        if (carried != null && !ItemKeyAdapter.isEmptyFluidContainer(carried.source().getStack())
                && !com.gtnhrts.RtsConfig.fluidCarrierOrder.customized()) return carried;
        findStoredCarrier(mc, pos, tank, allowPour, demand, loans, reservedFluid);
        if (supply != null && supply.rank > best) return null;
        supply = null;
        return carried;
    }

    /** 成品收齐后也能借用同液的半满罐。离开前按当前槽模拟，回来后仍按实际液位重新选。 */
    public void planReturnCarrier(Minecraft mc, FluidSlotSyncHandler tank, boolean allowPour,
                                  Map<ItemKey, Integer> demand, MachineInputLoans loans) {
        if (!inputReturn || !pending() || tank == null || tank.getValue() == null) return;
        supply = null;
        var key = ItemKey.fluid(sample.getFluid().getName());
        if (demand.getOrDefault(key, 0) == 0)
            findStoredCarrier(mc, port, tank, allowPour, demand, loans, false);
    }

    private void findStoredCarrier(Minecraft mc, BlockPos3 pos, FluidSlotSyncHandler tank, boolean allowPour,
                                   Map<ItemKey, Integer> demand, MachineInputLoans loans, boolean reservedFluid) {
        var liquid = tank.getValue();
        var registry = StationRegistry.get();
        var stores = registry.getFetchSnapshot(exhausted);
        var stock = new LinkedHashMap<>(registry.collectPlayerInventoryStock(mc.thePlayer));
        loans.subtract(stock);
        var reserved = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(demand, stock);
        for (var store : stores.entrySet()) {
            var source = store.getKey();
            if (source.equals(pos) || WorldStation.isVirtualBackpackPos(source)) continue;
            for (var entry : store.getValue().entrySet()) {
                ItemKey key = entry.getKey();
                if (key.isFluid() || key.isSmelteryFluid() || key.meta == ItemKey.WILDCARD_META
                        || key.registryId == null || key.registryId.contains("#tic=")
                        || exhausted.getOrDefault(key, Set.of()).contains(source)
                        || entry.getValue() <= FluidContainerReservationPolicy.countMatchingSolidReservation(reserved, key))
                    continue;
                if (key.registryId.contains("#fluid=")) {
                    if (reservedFluid || !liquid.getFluid().getName().equalsIgnoreCase(
                            ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key))) continue;
                    ItemKeyAdapter.visitRefillableTanks(key, entry.getValue(), (stack, count) ->
                            consider(mc, source, key, tank, stack, allowPour));
                } else {
                    var empty = ItemKeyAdapter.toStack(key);
                    if (empty != null && ItemKeyAdapter.isEmptyFluidContainer(empty))
                        consider(mc, source, key, tank, empty, allowPour);
                }
            }
        }
    }

    private void consider(Minecraft mc, BlockPos3 source, ItemKey key, FluidSlotSyncHandler tank,
                          ItemStack stack, boolean allowPour) {
        long score = score(mc, tank, stack, allowPour);
        if (score <= 0 || supply != null && supply.rank >= score) return;
        var held = ItemKeyAdapter.getContainedFluid(stack);
        supply = new Supply(source, key, held == null ? 0 : held.amount, ItemKeyAdapter.getContainerCapacity(stack), score);
    }

    public void requestInput(BlockPos3 pos, FluidStack liquid) {
        request(pos, liquid, true, 0);
        displaced = true;
    }

    public StorageFetchAction fetch(Minecraft mc, Map<ItemKey, Integer> globalReserve) {
        if (!pending() || stalled()) return null;
        if (supply != null) {
            if (ProductionInventory.freeSlots(mc) == 0) return null;
            if (!budget.beginFetch()) return null;
            var selected = supply;
            var liquid = sample.copy();
            fetching = selected.key;
            return new StorageFetchAction(selected.source, Map.of(fetching, 1), port)
                    .forDrainCarrier(stack -> selected.matches(stack, liquid));
        }
        if (displaced) return null;
        int slots = ProductionInventory.freeSlots(mc);
        if (slots <= 0) return null;
        var registry = StationRegistry.get();
        var stores = registry.getFetchSnapshot(exhausted);
        var reserved = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(
                globalReserve, registry.collectPlayerInventoryStock(mc.thePlayer));
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // Try common cells first, then the actual empty containers in readable storage.
        // Keep the same reservation, permissions and per-store failure checks for every type.
        var options = new LinkedHashSet<>(candidates(ItemKeyAdapter.getUniversalFluidCellKey(), sample.amount, plannedMb));
        for (var store : stores.values()) options.addAll(store.keySet());
        Choice fallback = null;
        int bestPriority = -1;
        boolean oversize = true;
        for (ItemKey key : options) {
            if (key == null || key.isFluid() || key.isSmelteryFluid() || key.meta == ItemKey.WILDCARD_META
                    || key.registryId == null || key.registryId.contains("#fluid=") || key.registryId.contains("#tic=")) continue;
            ItemStack empty = ItemKeyAdapter.toStack(key);
            int accepted = safeAmount(mc, empty);
            if (accepted <= 0) continue;
            boolean partial = ItemKeyAdapter.isPartialFluidContainer(empty);
            int unitMb = partial ? ItemKeyAdapter.getContainerCapacity(empty) : accepted;
            int want = neededMb == Integer.MAX_VALUE
                    ? target(Math.min(quotaMb, sample.amount), plannedMb, previous, partial, unitMb)
                    : Math.min(32, 1 + (Math.min(neededMb, sample.amount) - 1) / accepted);
            int limit = batchLimit(slots, empty.getMaxStackSize());
            Choice choice = choose(stores, reserved, exhausted, feet, port, key, Math.min(limit, want));
            if (choice == null) continue;
            // Respect the drain amount limit before comparing the enabled models.
            boolean excess = accepted > materialLimit(neededMb);
            int priority = FluidCarrierChoice.priority(empty);
            if (priority < 0 || !oversize && excess || excess == oversize && priority <= bestPriority)
                continue;
            bestPriority = priority;
            oversize = excess;
            fallback = choice;
        }
        if (fallback == null || !budget.beginFetch()) return null;
        fetching = fallback.key();
        return new StorageFetchAction(fallback.source(), Map.of(fetching, fallback.count()), port);
    }

    public void fetched(StorageFetchAction action) {
        if ((displaced || inputReturn && supply != null)
                && (action.getTotalFetchedCount() > 0 || !action.stoppedByInventorySpace())) recheck = true;
        if (fetching != null && action.getTotalFetchedCount() == 0 && !action.stoppedByInventorySpace())
            exhausted.computeIfAbsent(fetching, ignored -> new HashSet<>()).add(action.getChestPos());
        fetching = null;
    }
}
