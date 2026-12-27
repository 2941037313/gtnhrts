package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.metatileentity.BaseMetaTileEntity;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;

/** One ordinary pinned order. The integrated server must see both mills running at once. */
final class ParallelMachineE2E {
    private static final int COUNT = 6;
    private final ItemKey iron = ItemKeyAdapter.fromStack(new ItemStack(Items.iron_ingot));
    private final ItemKey dust = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.dust, Materials.Iron, 1));
    private List<BlockPos3> mills;
    private int readyAt, idle;
    private boolean ordered, observed, liveOverlap;
    private volatile String error;
    private volatile Sample sample;

    private record Sample(long tick, int overlapTicks, int active, int iron, int powder, boolean cursorEmpty) {}

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var tasks = TaskManager.get();
        if (error != null) throw new IllegalStateException(error);
        if (tick >= 2000) throw new IllegalStateException("Parallel order timed out " + sample + " " + tasks.getLastNotice());
        if (mills == null) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            mills = List.of(feet.offset(-1, 0, -2), feet.offset(1, 0, -2));
            server.add(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            readyAt = tick + 50;
            return false;
        }
        server.add(this::measure);
        Sample actual = sample;
        if (tick < readyAt || actual == null) return false;
        if (!ordered) {
            var source = InGameRecipeSource.get();
            if (!source.isIndexed()) return false;
            var registry = StationRegistry.get();
            registry.scanAroundPlayer();
            for (var pos : mills) {
                var station = registry.getStationAt(pos);
                if (station == null || !station.isBronzeSteam() || !"gt.recipe.macerator".equals(station.machineId))
                    throw new IllegalStateException("Missing bronze macerator at " + pos);
            }
            boolean ready = actual.iron == COUNT && actual.powder == 0 && actual.cursorEmpty
                    && count(mc.thePlayer, iron) == COUNT && count(mc.thePlayer, dust) == 0
                    && mc.thePlayer.inventory.getItemStack() == null;
            check.accept(ready, "Two bronze macerators and " + COUNT + " iron ingots, no existing dust");
            if (!ready) return true;
            var recipe = source.enabledProductionRecipes(dust).stream()
                    .filter(r -> "gt.recipe.macerator".equals(r.machineId) && r.primaryOutputCount == 1
                            && r.inputs.size() == 1 && r.inputs.get(0).count == 1 && r.inputs.get(0).accepts(iron))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing iron ingot maceration recipe"));
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(dust, ItemKeyAdapter.toStack(dust),
                    COUNT, PinnedRecipeSpec.encodeMenuChoice(recipe, null));
            ordered = tasks.startQueueEntry(row);
            check.accept(ordered, "Submitted one pinned iron dust order");
            return !ordered;
        }
        var job = tasks.getActiveJob();
        if (job != null) {
            if (!observed) {
                observed = true;
                checkPlan(job.getPlan(), check);
            }
            if (job.isUserPaused()) {
                check.accept(false, "Parallel order interrupted " + job.getFailureReason() + " " + actual);
                return true;
            }
            var time = job.timeline();
            if (actual.active == 2 && time.activeCount() == 2 && time.workPercent() > 0 && time.workPercent() < 100)
                liveOverlap = true;
            idle = 0;
            return false;
        }
        if (tasks.terminalBusy() || ++idle < 20) return false;
        check.accept(observed && actual.overlapTicks > 0,
                "Both macerators active on " + actual.overlapTicks + " distinct server ticks");
        check.accept(liveOverlap, "Live progress showed two active steps while both macerators were running");
        check.accept(actual.iron == 0 && actual.powder == COUNT && count(mc.thePlayer, iron) == 0
                        && count(mc.thePlayer, dust) == COUNT, "Exact iron input and dust receipt on both sides " + actual);
        check.accept(actual.cursorEmpty && mc.thePlayer.inventory.getItemStack() == null, "Both cursors empty");
        return true;
    }

    private void checkPlan(ProductionPlan plan, BiConsumer<Boolean, String> check) {
        var steps = plan.stages;
        boolean split = steps.size() == 2 && steps.stream().allMatch(step -> step.station != null
                && mills.contains(step.station.pos) && step.expectedOutputCount == COUNT / 2)
                && !steps.get(0).station.pos.equals(steps.get(1).station.pos);
        check.accept(split, "Order split evenly across separate macerators " + steps);
        if (!split) return;
        var preview = plan.timeline();
        check.accept(preview.startInTicks(0) == 0 && preview.startInTicks(1) == 0
                        && preview.remainingTicks() == Math.max(preview.step(0).duration(), preview.step(1).duration()),
                "Processing estimate overlaps both machines in " + preview.remainingTicks() + " ticks");
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            player.inventory.clearInventory(null, -1);
            player.inventory.mainInventory[9] = new ItemStack(Items.iron_ingot, COUNT);
            player.inventoryContainer.detectAndSendChanges();
            int meta = ItemList.Machine_Bronze_Macerator.get(1).getItemDamage();
            for (var pos : mills) RtsDevE2EHarness.placeGtMetaMachine(world, pos.x, pos.y, pos.z, meta);
        } catch (RuntimeException | LinkageError e) {
            error = "Parallel machine setup failed " + e;
        }
    }

    private void measure() {
        try {
            var world = DimensionManager.getWorld(0);
            // Several client callbacks may be drained in a single server tick.
            long now = world.getTotalWorldTime();
            Sample previous = sample;
            if (previous != null && previous.tick == now) return;
            int active = 0;
            for (var pos : mills) {
                var machine = (BaseMetaTileEntity) world.getTileEntity(pos.x, pos.y, pos.z);
                machine.setStoredSteam(machine.getSteamCapacity());
                if (machine.isActive()) active++;
            }
            int overlap = previous == null ? 0 : previous.overlapTicks;
            var player = (EntityPlayer) world.playerEntities.get(0);
            sample = new Sample(now, overlap + (active == 2 ? 1 : 0), active,
                    count(player, iron), count(player, dust), player.inventory.getItemStack() == null);
        } catch (RuntimeException | LinkageError e) {
            error = "Parallel machine observation failed " + e;
        }
    }

    private static int count(EntityPlayer player, ItemKey key) {
        int total = 0;
        for (var stack : player.inventory.mainInventory)
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) total += stack.stackSize;
        return total;
    }
}
