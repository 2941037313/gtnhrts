package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.RemoteMteGuiProbe;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 常驻材料只查首批用量。固定电路在真正投料的窗口核对。 */
public final class StandingSupplyCheck implements IExecutionStep {
    public final WorldStation station;
    private final Map<ItemKey, Integer> missing;
    private final Map<BlockPos3, MultiblockTransfers.Port> ports = new LinkedHashMap<>();
    private final List<BlockPos3> order;
    private final StationRead inquiry = new StationRead();
    private RemoteMteGuiProbe.Read single;
    private int index;
    private boolean unknownFluid, unknownItems;
    private String failure = "";

    public StandingSupplyCheck(WorldStation station, RecipeStep recipe) {
        this.station = station;
        missing = new LinkedHashMap<>(recipe.supplied());
        if (station.type == StationType.GT_MULTIBLOCK) {
            if (missing.keySet().stream().anyMatch(ItemKey::isFluid))
                station.inputHatches.forEach(p -> ports.put(p, MultiblockTransfers.Port.INPUT_HATCH));
            if (missing.keySet().stream().anyMatch(key -> !key.isFluid()))
                station.inputBuses.forEach(p -> ports.put(p, MultiblockTransfers.Port.INPUT_BUS));
        } else ports.put(station.pos, null);
        order = List.copyOf(ports.keySet());
    }

    public String missing() {
        if (missing.isEmpty()) return "";
        var first = missing.entrySet().iterator().next();
        return (first.getKey().isFluid() ? zhEn("等待管道供液 · ", "Waiting for pipe · ")
                : zhEn("缺少常驻物品 · ", "Missing installed item · ")) + first.getKey().displayName + " × "
                + first.getValue() + (first.getKey().isFluid() ? " L" : "");
    }

    @Override public Status tick(Minecraft mc) {
        if (index >= order.size() || missing.isEmpty()) {
            missing.keySet().removeIf(k -> k.isFluid() ? unknownFluid : unknownItems);
            return Status.DONE;
        }
        var pos = order.get(index);
        var rules = StorageAccessConfig.get();
        if (!rules.isPublicStationPermitted(station, null) || !rules.isMachinePartPermitted(pos, station.pos))
            return fail(zhEn("设备权限已变化", "Device permissions changed"));
        var role = ports.get(pos);
        if (role == null) {
            if (single == null) {
                GtWindowStatus.live(station);
                single = new RemoteMteGuiProbe.Read(pos);
                unknownFluid = unknownItems = true;
            }
            if (single.pending(mc, (sync, open) -> {
                var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                var slots = ContainerSlotAdapter.inspect(open, station, tile);
                for (var tank : FluidGuiHelper.findFluidHandlers(open)) {
                    if (!tank.canFillSlot()) continue;
                    unknownFluid = false;
                    var fs = tank.getValue();
                    if (fs != null) subtract(ItemKeyAdapter.fromFluid(fs), fs.amount);
                }
                for (var slot : slots.machineInputSlots) {
                    if (slot == slots.circuitSlot) continue;
                    if (slot.getHasStack()) subtract(ItemKeyAdapter.fromStack(slot.getStack()), slot.getStack().stackSize);
                }
                if (slots.specialSlot != null && slots.specialSlot.getHasStack() && !slots.machineInputSlots.contains(slots.specialSlot))
                    subtract(ItemKeyAdapter.fromStack(slots.specialSlot.getStack()), slots.specialSlot.getStack().stackSize);
                unknownItems = slots.machineInputSlots.isEmpty()
                        || !com.gtnhrts.interaction.window.ChestWindowSync.received(open);
            })) return Status.RUNNING;
        } else {
            if (inquiry.port(mc, station, pos)) return Status.RUNNING;
            var stock = inquiry.stock();
            if (stock != null) for (var entry : stock.entries()) subtract(entry.key(), entry.amount());
            if (stock == null || !stock.complete()) {
                if (role == MultiblockTransfers.Port.INPUT_HATCH) unknownFluid = true;
                else unknownItems = true;
            }
            inquiry.reset();
        }
        index++;
        return Status.RUNNING;
    }

    private void subtract(ItemKey key, int amount) {
        if (key == null || amount <= 0) return;
        missing.computeIfPresent(key, (item, need) -> amount >= need ? null : need - amount);
    }
    private Status fail(String reason) { failure = reason; return Status.FAILED; }
    @Override public String getFailureReason() { return failure; }
    @Override public String getStatusText() { return zhEn("核对常驻物料 · ", "Checking supply · ") + station.displayName; }
    @Override public void cancel(Minecraft mc) {
        inquiry.reset();
        if (single != null) single.cancel();
    }
}
