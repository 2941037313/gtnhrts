package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;

import java.util.Collection;
import java.util.List;

/** 玩家操作时调度器会让出窗口。在同一个实际输出总线上核对取走的成品，全程只读。 */
final class ManualBusPickup {
    private Container window;
    private ActiveMachineRun run;
    private List<Slot> outputs;
    private BlockPos3 busPos;
    private net.minecraft.tileentity.TileEntity busTile;
    private Transfer transfer;

    record Pickup(ActiveMachineRun run, int count) {}

    /** 总线和背包槽位可能分两个包到达。两边都确认后才移动基线，单边变化只等几刻。 */
    static final class Transfer {
        private int busBefore, playerBefore, unmatchedTicks;

        Transfer(int bus, int player) {
            busBefore = bus;
            playerBefore = player;
        }

        // 先核对整条总线的实际可见数量，再把确认收货量限制在订单余量内。
        int sampleForRun(ActiveMachineRun run, BlockPos3 pos, int bus, int player) {
            int visible = Math.max(busBefore, bus);
            if (visible > 0 && !run.canCollectWholeStack(pos, visible)) {
                busBefore = bus;
                playerBefore = player;
                unmatchedTicks = 0;
                return 0;
            }
            return sample(bus, player, run.stage.expectedOutputCount - run.collectedOutput);
        }

        int sample(int bus, int player, int remaining) {
            int removed = busBefore - bus;
            int received = player - playerBefore;
            int amount = confirmed(removed, received, remaining);
            if (removed == 0 && received == 0) {
                unmatchedTicks = 0;
            } else if (amount > 0 || removed < 0 || received < 0 || ++unmatchedTicks >= 6) {
                busBefore = bus;
                playerBefore = player;
                unmatchedTicks = 0;
            }
            return amount;
        }
    }

    static int confirmed(int removed, int received, int remaining) {
        return removed > 0 && removed == received ? Math.min(removed, Math.max(0, remaining)) : 0;
    }

    static WorldStation owner(ActiveMachineRun run, BlockPos3 bus) {
        if (run.boundLine != null || !run.isMultiblock() || !run.loadedOnce || run.isComplete()
                || run.stage.recipe.primaryOutput.isFluid()) return null;
        if (run.assignedStation.outputBuses.contains(bus)) return run.assignedStation;
        if (run.parallel != null) {
            for (var member : run.parallel.members) if (member.outputBuses.contains(bus)) return member;
        }
        return null;
    }

    Pickup observe(Minecraft mc, Collection<ActiveMachineRun> running) {
        Container open = HeadlessContainerHelper.isPlayerOwnedWindow(mc) ? mc.thePlayer.openContainer : null;
        if (open != window) {
            // Shift 取出后同一刻关窗，最后一次读原窗口，不能从随后打开的仓库补记。
            Pickup finished = run != null && open == null && running.contains(run) ? sample(mc) : null;
            window = open;
            run = null;
            outputs = null;
            busPos = null;
            busTile = null;
            transfer = null;
            if (open == null) return finished;
        }
        if (open == null || running.isEmpty()) return null;
        if (run != null) return running.contains(run) ? sample(mc) : null;
        if (!(open instanceof ModularContainer mui) || !(mui.getGuiData() instanceof PosGuiData data)
                || data instanceof gregtech.api.modularui2.CoverGuiData || mc.thePlayer.inventory.getItemStack() != null)
            return null;
        var tile = data.getTileEntity();
        if (tile == null || tile.isInvalid() || tile != mc.theWorld.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord))
            return null;
        BlockPos3 pos = new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
        ActiveMachineRun candidate = null;
        for (var current : running) {
            WorldStation station = owner(current, pos);
            if (station == null || !GtMachineInspector.liveItemBus(mc.theWorld, station, pos, false)) continue;
            if (candidate != null) return null;
            candidate = current;
        }
        if (candidate == null || candidate.activeExternalController(mc.theWorld) != null) return null;
        outputs = ContainerSlotAdapter.inspect(open, null, tile).machineOutputSlots;
        if (outputs.isEmpty()) return null;
        busPos = pos;
        busTile = tile;
        run = candidate;
        transfer = new Transfer(inBus(), JobRecoveryManager.countTargetInInventory(mc, run.stage.recipe.primaryOutput));
        return null;
    }

    private int inBus() {
        int count = 0;
        for (Slot slot : outputs) {
            var stack = slot.getStack();
            if (stack != null && ItemKeyAdapter.stackMatches(stack, run.stage.recipe.primaryOutput)) count += stack.stackSize;
        }
        return count;
    }

    private Pickup sample(Minecraft mc) {
        if (run == null || transfer == null) return null;
        WorldStation station = owner(run, busPos);
        if (station == null || mc.theWorld == null || busTile.isInvalid()
                || busTile != mc.theWorld.getTileEntity(busPos.x, busPos.y, busPos.z)
                || run.activeExternalController(mc.theWorld) != null
                || !GtMachineInspector.liveItemBus(mc.theWorld, station, busPos, false)) {
            transfer = null;
            return null;
        }
        if (mc.thePlayer.inventory.getItemStack() != null) return null;
        int bus = inBus();
        int player = JobRecoveryManager.countTargetInInventory(mc, run.stage.recipe.primaryOutput);
        int credited = transfer.sampleForRun(run, busPos, bus, player);
        return credited > 0 ? new Pickup(run, credited) : null;
    }
}
