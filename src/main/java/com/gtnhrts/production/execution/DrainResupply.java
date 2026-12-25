package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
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
    private boolean previous;
    private int plannedMb, quotaMb;
    private boolean recycled, recheck;
    private ItemKey fetching;

    public boolean pending() { return sample != null; }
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

    /** 仅经两端核对的排液或玩家明确继续才能重置。取回空瓶本身不是排液进展。 */
    public void resetAttempts() {
        budget.reset();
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
        sample = null;
        fetching = null;
    }

    public boolean stalled() { return budget.stalled(); }

    boolean mayRecycle() {
        if (recycled) return false;
        recycled = true;
        return true;
    }

    public String message() {
        if (!pending()) return "";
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
        if (!pending()) return false;
        var left = new LinkedHashMap<>(reserved);
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (acceptedMb(st) == 0) continue;
            if (ProductionInventory.availableInStack(st, left) > 0
                    && (st.stackSize == 1 || ProductionInventory.freeSlots(mc) > 0)) return true;
        }
        return false;
    }

    int acceptedMb(ItemStack empty) {
        if (!pending() || empty == null || empty.stackSize <= 0 || !ItemKeyAdapter.canSupplyMachineFluid(empty)
                || !ItemKeyAdapter.isEmptyFluidContainer(empty)) return 0;
        // Don't clip the simulated fill to the quota. A real hatch would fill a large tank in one click.
        int accepted;
        if (empty.getItem() instanceof net.minecraftforge.fluids.IFluidContainerItem carrier) {
            ItemStack one = empty.copy();
            one.stackSize = 1;
            try {
                accepted = carrier.fill(one, sample.copy(), true);
            } catch (RuntimeException | LinkageError ignored) {
                return 0;
            }
        } else {
            accepted = FluidGuiHelper.simulatedFillMb(empty, sample);
        }
        return accepted > 0 && accepted <= Math.min(quotaMb, sample.amount) ? accepted : 0;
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

    public StorageFetchAction fetch(Minecraft mc, Map<ItemKey, Integer> globalReserve) {
        if (!pending() || stalled()) return null;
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
        for (ItemKey key : options) {
            if (key == null || key.isFluid() || key.isSmelteryFluid() || key.meta == ItemKey.WILDCARD_META
                    || key.registryId == null || key.registryId.contains("#fluid=") || key.registryId.contains("#tic=")) continue;
            ItemStack empty = ItemKeyAdapter.toStack(key);
            int accepted = acceptedMb(empty);
            if (accepted <= 0) continue;
            boolean partial = ItemKeyAdapter.isPartialFluidContainer(empty);
            int unitMb = partial ? ItemKeyAdapter.getContainerCapacity(empty) : accepted;
            int want = target(Math.min(quotaMb, sample.amount), plannedMb, previous, partial, unitMb);
            int limit = batchLimit(slots, empty.getMaxStackSize());
            Choice choice = choose(stores, reserved, exhausted, feet, port, key, Math.min(limit, want));
            if (choice == null) continue;
            if (!budget.beginFetch()) return null;
            fetching = key;
            return new StorageFetchAction(choice.source(), Map.of(key, choice.count()), port);
        }
        return null;
    }

    public void fetched(StorageFetchAction action) {
        if (fetching != null && action.getTotalFetchedCount() == 0 && !action.stoppedByInventorySpace())
            exhausted.computeIfAbsent(fetching, ignored -> new HashSet<>()).add(action.getChestPos());
        fetching = null;
    }
}
