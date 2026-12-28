package com.gtnhrts.production.execution;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.fluids.FluidStack;

import java.util.LinkedHashMap;
import java.util.Map;

/** 收取成品时没有合适容器的独立输入槽。等其他工序用完容器，再回原机核对。 */
final class OrderInputReturns {
    private final Map<BlockPos3, ActiveMachineRun> remaining = new LinkedHashMap<>();
    private DrainResupply containers;
    private FluidStack before;
    private BlockPos3 machine;
    private IExecutionStep visit;

    void remember(Minecraft mc, ActiveMachineRun run) {
        if (MachineProcessAction.retainedInput(mc, run) != null) {
            remaining.put(run.assignedStation.pos, run);
        }
    }

    boolean pending() { return !remaining.isEmpty(); }

    BlockPos3 destination() {
        return visit instanceof StorageFetchAction fetch ? fetch.getChestPos() : machine;
    }

    IExecutionStep next(Minecraft mc, Map<ItemKey, Integer> reserved) {
        while (pending()) {
            var run = remaining.values().iterator().next();
            machine = run.assignedStation.pos;
            var rest = MachineProcessAction.retainedInput(mc, run);
            if (rest == null) {
                // 原机已换、权限改变、余液已被后续工序用完，都不能再按旧数取液。
                finish();
                continue;
            }
            if (containers == null || before == null || !before.isFluidEqual(rest) || rest.amount != before.amount) {
                containers = new DrainResupply();
                containers.request(machine, rest, false, rest.amount, rest.amount);
            }
            before = rest;
            if (MachineProcessAction.hasReturnTank(mc, run, rest, reserved) || containers.hasCompatible(mc, reserved)) {
                visit = new MachineProcessAction(run, MachineProcessAction.Mode.RECLAIM_REMAINDER, false, reserved);
            } else {
                visit = containers.fetch(mc, reserved);
            }
            if (visit != null) return visit;
            reportRemaining();
            finish();
        }
        return null;
    }

    boolean handles(IExecutionStep step) { return step != null && step == visit; }

    void settled(Minecraft mc, boolean success) {
        if (visit instanceof StorageFetchAction fetch && success) {
            containers.fetched(fetch);
            visit = null;
            return;
        }
        var rest = MachineProcessAction.retainedInput(mc, remaining.get(machine));
        if (success && rest != null && (rest.amount < before.amount || !rest.isFluidEqual(before))) {
            // 一只空容器可能装不下所有余量，按回执扣减后的数值继续。
            visit = null;
            return;
        }
        if (!success || rest != null) reportRemaining();
        finish();
    }

    private void reportRemaining() {
        TaskManager.sendChat(EnumChatFormatting.YELLOW
                + RtsI18n.zhEn("未收回余液，请检查机器和空容器 ", "Check remaining fluid and containers: ")
                + before.getLocalizedName() + " " + before.amount + " L @" + machine);
    }

    private void finish() {
        remaining.remove(machine);
        visit = null;
        before = null;
        containers = null;
    }
}
