package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.gui.ClickPrediction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import gregtech.api.enums.ItemList;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 本单为换型而取下的原装工具。机器、实槽和背包基线都来自已确认的那次取出。 */
public final class MachineToolLoans {
    record Loan(ActiveMachineRun run, TileEntity machine, int number, int index, ItemKey key,
                ItemStack sample, int carriedBefore) {
        boolean original(TileEntity tile, Slot slot) {
            return machine == tile && slot != null && slot.slotNumber == number && slot.getSlotIndex() == index;
        }

        boolean matches(MachineTransfer.Solid move, TileEntity tile) {
            return machine == tile && move.machineSlot == number && move.index == index && move.machineBefore == 0
                    && move.playerBefore > carriedBefore && ClickPrediction.sameKind(sample, move.sample);
        }
    }

    private final List<Loan> held = new ArrayList<>();

    public static boolean lens(ItemKey item) {
        if (item == null) return false;
        return item.oreTags.stream().anyMatch(tag -> tag.startsWith("craftingLens") || tag.startsWith("lens"))
                || "gregtech:gt.metaitem.01".equals(item.registryId) && item.meta >= 24000 && item.meta < 25000;
    }

    static boolean toolFor(String machine, ItemKey item, ItemStack stack) {
        if (item == null || stack == null || stack.stackSize != 1 || machine == null) return false;
        if ("gt.recipe.laserengraver".equals(machine)) return lens(item);
        String prefix = switch (machine) {
            case "gt.recipe.extruder" -> "Shape_Extruder_";
            case "gt.recipe.fluidsolidifier" -> "Shape_Mold_";
            default -> null;
        };
        if (prefix == null) return false;
        for (var shape : Shapes.ALL)
            if (shape.name().startsWith(prefix) && shape.hasBeenSet() && shape.isStackEqual(stack, false, true)) return true;
        return false;
    }

    private static final class Shapes {
        static final List<ItemList> ALL = java.util.Arrays.stream(ItemList.values())
                .filter(item -> item.name().startsWith("Shape_")).toList();
    }

    void remember(ActiveMachineRun run, TileEntity tile, MachineTransfer.Solid move) {
        held.add(new Loan(run, tile, move.machineSlot, move.index, move.key, move.sample.copy(), move.playerBefore));
    }

    boolean has(ActiveMachineRun run) { return held.stream().anyMatch(loan -> loan.run == run); }
    public boolean pending() { return !held.isEmpty(); }

    public void protect(Set<ItemKey> keep) { held.forEach(loan -> keep.add(loan.key)); }

    public boolean protects(ItemStack stack) {
        return held.stream().anyMatch(loan -> ClickPrediction.sameKind(loan.sample, stack));
    }

    // 后借先还。同款透镜从两台机器先后取出时，第二笔的背包基线包含第一笔。
    Loan latest() { return held.get(held.size() - 1); }

    public BlockPos3 destination() { return latest().run.assignedStation.pos; }

    public MachineProcessAction restore() {
        return new MachineProcessAction(latest().run, MachineProcessAction.Mode.RESTORE_TOOL, false, Map.of())
                .withToolLoans(this);
    }

    public void finish(boolean installed, String reason) {
        var loan = held.remove(held.size() - 1);
        if (!installed) TaskManager.sendChat(zhEn("未装回原工具，已保留在背包 · ", "Tool not restored, check inventory · ")
                + loan.key.displayName + " @" + loan.run.assignedStation.pos + " · " + reason);
    }
}
