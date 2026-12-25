package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GtCircuitHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 常驻物料仅检查开机所需的一批。每次只读当前实体窗口，未确认前不改变电路、不投料。 */
public final class StandingSupplyCheck implements IExecutionStep {
    public final WorldStation station;
    private final Map<ItemKey, Integer> missing;
    private final Map<BlockPos3, MultiblockTransfers.Port> ports = new LinkedHashMap<>();
    private final List<BlockPos3> order;
    private WalkAndOpenAction walk;
    private int index, settle;
    private boolean fixedCircuit, opened;
    private String failure = "";

    public StandingSupplyCheck(WorldStation station, RecipeStep recipe) {
        this.station = station;
        missing = new LinkedHashMap<>(recipe.supplied());
        fixedCircuit = station.setup.circuit() >= 0;
        if (station.type == StationType.GT_MULTIBLOCK) {
            if (missing.keySet().stream().anyMatch(ItemKey::isFluid))
                station.inputHatches.forEach(p -> ports.put(p, MultiblockTransfers.Port.INPUT_HATCH));
            if (fixedCircuit || missing.keySet().stream().anyMatch(key -> !key.isFluid()))
                station.inputBuses.forEach(p -> ports.put(p, MultiblockTransfers.Port.INPUT_BUS));
        } else ports.put(station.pos, null);
        order = List.copyOf(ports.keySet());
    }

    public String missing() {
        if (missing.isEmpty()) return fixedCircuit ? zhEn("核对固定电路 #", "Check fixed circuit #") + station.setup.circuit() : "";
        var first = missing.entrySet().iterator().next();
        return (first.getKey().isFluid() ? zhEn("等待管道供液 · ", "Waiting for pipe · ")
                : zhEn("缺少常驻物品 · ", "Missing installed item · ")) + first.getKey().displayName + " × "
                + first.getValue() + (first.getKey().isFluid() ? " L" : "");
    }

    @Override public Status tick(Minecraft mc) {
        if (index >= order.size() || missing.isEmpty() && !fixedCircuit) return Status.DONE;
        var pos = order.get(index);
        var rules = StorageAccessConfig.get();
        if (!rules.isPublicStationPermitted(station, null) || !rules.isMachinePartPermitted(pos, station.pos))
            return fail(zhEn("设备权限已变化", "Device permissions changed"));
        if (walk == null) walk = new WalkAndOpenAction(pos, getStatusText(), null);
        Status status = opened ? Status.DONE : walk.tick(mc);
        if (status == Status.FAILED) return fail(walk.getFailureReason());
        opened = status == Status.DONE;
        if (!opened || ++settle < 8) return Status.RUNNING;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        var role = ports.get(pos);
        if (open == null || tile == null || !IdleOutputCleanup.matchesWindow(mc, open, pos)
                || (role != null && MultiblockWindow.capture(mc, pos, role, List.of(station)) == null)
                || (role == null && GtMachineInspector.observedActivity(tile, station.metaTileId) == null))
            return fail(zhEn("无法核实常驻物料窗口 · ", "Unverified supply window · ") + pos);
        var slots = ContainerSlotAdapter.inspect(open, station, tile);
        if (role != MultiblockTransfers.Port.INPUT_BUS) {
            for (var tank : FluidGuiHelper.findFluidHandlers(open)) {
                if (!tank.canFillSlot() || tank.getValue() == null) continue;
                var fs = tank.getValue();
                subtract(ItemKeyAdapter.fromFluid(fs), fs.amount);
            }
        }
        if (role != MultiblockTransfers.Port.INPUT_HATCH) {
            for (var slot : slots.machineInputSlots) {
                if (slot == slots.circuitSlot || !slot.getHasStack()) continue;
                subtract(ItemKeyAdapter.fromStack(slot.getStack()), slot.getStack().stackSize);
            }
            if (slots.specialSlot != null && slots.specialSlot.getHasStack() && !slots.machineInputSlots.contains(slots.specialSlot))
                subtract(ItemKeyAdapter.fromStack(slots.specialSlot.getStack()), slots.specialSlot.getStack().stackSize);
            if (fixedCircuit && GtCircuitHelper.normalizeRequiredCircuit(GtCircuitHelper.readCurrentCircuit(open, tile, slots.circuitSlot))
                    == GtCircuitHelper.normalizeRequiredCircuit(station.setup.circuit())) fixedCircuit = false;
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        index++;
        walk = null;
        opened = false;
        settle = 0;
        return Status.RUNNING;
    }

    private void subtract(ItemKey key, int amount) {
        if (key == null || amount <= 0) return;
        missing.computeIfPresent(key, (item, need) -> amount >= need ? null : need - amount);
    }
    private Status fail(String reason) { failure = reason; return Status.FAILED; }
    @Override public String getFailureReason() { return failure; }
    @Override public String getStatusText() { return zhEn("核对常驻物料 · ", "Checking supply · ") + station.displayName; }
    @Override public void cancel(Minecraft mc) { if (walk != null) walk.cancel(mc); }
}
