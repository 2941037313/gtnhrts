package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Queue;
import java.util.function.BiConsumer;

/** Optional dev client fixture. Only the fixture places and powers blocks in a fresh integrated world.
 * Every production operation goes through the same queue, planner, windows and receipts as a normal player. */
final class EnderIoE2E {
    private record Task(EnderIoMachine machine, ItemKey target, ItemKey ingredient, int batches) {}
    private final List<Task> tasks = List.of(
            new Task(EnderIoMachine.SAG, ItemKey.of("minecraft:cobblestone"), ItemKey.of("minecraft:stone"), 2),
            new Task(EnderIoMachine.ALLOY, ItemKey.of("EnderIO:blockFusedQuartz", 0), null, 1),
            new Task(EnderIoMachine.ALLOY, ItemKey.of("EnderIO:blockFusedQuartz", 1), null, 1),
            new Task(EnderIoMachine.SLICE, ItemKey.of("EnderIO:itemFrankenSkull", 0), ItemKey.of("minecraft:skull", 2), 2));
    private int index, nextAt = 1;
    private boolean started, observedStage;
    private BlockPos3 origin;
    private RecipeStep recipe;
    private String pin;
    private final Set<ItemKey> provided = new LinkedHashSet<>();
    private volatile String setupFailure;
    private volatile boolean prepared;

    private BlockPos3 pos(int index) {
        return switch (tasks.get(index).machine) {
            case SAG -> origin.offset(2, 0, 0);
            case ALLOY -> origin.offset(-2, 0, 0);
            case SLICE -> origin.offset(0, 0, 2);
        };
    }

    boolean tick(Minecraft mc, int tick, Queue<Runnable> queue, BiConsumer<Boolean, String> check) {
        if (tick < nextAt) return false;
        if (setupFailure != null) throw new IllegalStateException(setupFailure);
        Task test = tasks.get(index);
        var manager = TaskManager.get();
        if (mc.thePlayer.isDead) throw new IllegalStateException("Test player died");
        if (origin == null) {
            origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            queue.add(this::placeMachines);
            nextAt = tick + 30;
            return false;
        }
        if (!prepared) return false;
        if (tick % 30 == 0) queue.add(this::powerMachines);
        if (recipe == null) {
            StationRegistry.get().scanAroundPlayer();
            var station = StationRegistry.get().getStationAt(pos(index));
            check.accept(station != null && station.type == StationType.ENDER_IO
                    && test.machine.id.equals(station.machineId), "Scanned " + test.machine.id + " as a machine");
            recipe = InGameRecipeSource.get().findRecipesProducing(test.target).stream()
                    .filter(r -> r.machineId.equals(test.machine.id) && r.outputChance == 10000
                            && (test.ingredient == null || r.inputs.stream().anyMatch(input -> input.accepts(test.ingredient))))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing test recipe " + test));
            pin = UiBookmarkChecks.enderIoHeart(recipe, check);
            recipe = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, pin);
            prepared = false;
            queue.add(() -> supply(test));
            nextAt = tick + 12;
            return false;
        }
        if (!started) {
            int entry = ProductionQueue.get().addNewEntryWithPinnedRecipe(recipe.primaryOutput,
                    ItemKeyAdapter.toStack(recipe.primaryOutput), recipe.primaryOutputCount * test.batches,
                    pin);
            started = manager.startQueueEntry(entry);
            check.accept(started, "Started " + test.machine.id + " x" + test.batches);
            if (!started) return true;
            nextAt = tick + 2;
            return false;
        }
        var job = manager.getActiveJob();
        if (job != null && !observedStage) {
            for (var stage : job.getPlan().stages) {
                if (!stage.recipe.machineId.equals(test.machine.id)) continue;
                var progress = job.timeline().step(stage.stageIndex);
                observedStage = progress.percent() > 0 && progress.percent() < 100 && progress.elapsed() > 0
                        && progress.remaining() < progress.duration();
            }
        }
        if (manager.terminalBusy()) return false;
        int received = 0;
        var left = new LinkedHashMap<ItemKey, Integer>();
        for (var stack : mc.thePlayer.inventory.mainInventory) {
            if (stack == null) continue;
            if (ItemKeyAdapter.stackMatches(stack, recipe.primaryOutput)) received += stack.stackSize;
            for (var key : provided)
                if (ItemKeyAdapter.stackMatches(stack, key)) left.merge(key, stack.stackSize, Integer::sum);
        }
        check.accept(observedStage && received == recipe.primaryOutputCount * test.batches && left.isEmpty()
                        && mc.thePlayer.inventory.getItemStack() == null,
                test.machine.id + " progress=" + observedStage + " received=" + received + " input left=" + left + " " + manager.getLastNotice());
        if (++index == tasks.size()) return true;
        nextAt = tick + 15;
        recipe = null;
        started = observedStage = false;
        return false;
    }

    private void placeMachines() {
        try {
            var world = DimensionManager.getWorld(0);
            if (world.difficultySetting != net.minecraft.world.EnumDifficulty.PEACEFUL
                    || world.getGameRules().getGameRuleBooleanValue("doMobSpawning"))
                throw new IllegalStateException("Test world difficulty guard was not applied");
            for (int i = 0; i < tasks.size(); i++) {
                var machine = tasks.get(i).machine;
                if (i > 0 && tasks.get(i - 1).machine == machine) continue;
                var p = pos(i);
                var block = GameRegistry.findBlock("EnderIO", machine.block.substring("EnderIO:".length()));
                world.setBlock(p.x, p.y - 1, p.z, Blocks.stone);
                world.setBlock(p.x, p.y, p.z, block);
                var tile = world.getTileEntity(p.x, p.y, p.z);
                tile.getClass().getMethod("setEnergyStored", int.class).invoke(tile, 100000);
                if (machine == EnderIoMachine.SLICE) {
                    var inv = (IInventory) tile;
                    inv.setInventorySlotContents(6, new ItemStack(Items.iron_axe));
                    inv.setInventorySlotContents(7, new ItemStack(Items.shears));
                }
                tile.markDirty();
                world.markBlockForUpdate(p.x, p.y, p.z);
            }
            prepared = true;
        } catch (Exception e) {
            setupFailure = "Ender IO fixture setup failed " + e;
        }
    }

    private void powerMachines() {
        try {
            var world = DimensionManager.getWorld(0);
            for (int i = 0; i < tasks.size(); i++) {
                if (i > 0 && tasks.get(i - 1).machine == tasks.get(i).machine) continue;
                var p = pos(i);
                var tile = world.getTileEntity(p.x, p.y, p.z);
                tile.getClass().getMethod("setEnergyStored", int.class).invoke(tile, 100000);
            }
        } catch (Exception e) {
            setupFailure = "Ender IO test power unavailable " + e;
        }
    }

    private void supply(Task test) {
        try {
            var player = (EntityPlayerMP) DimensionManager.getWorld(0).playerEntities.get(0);
            provided.clear();
            for (var input : recipe.inputs) {
                provided.add(input.alternatives.get(0));
                var stack = ItemKeyAdapter.toStack(input.alternatives.get(0), input.count * test.batches);
                if (!player.inventory.addItemStackToInventory(stack))
                    throw new IllegalStateException("Cannot provide " + input.label);
            }
            player.inventoryContainer.detectAndSendChanges();
            prepared = true;
        } catch (Exception e) {
            setupFailure = "Ender IO ingredients missing " + e;
        }
    }
}
