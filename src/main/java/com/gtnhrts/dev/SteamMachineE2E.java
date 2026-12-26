package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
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
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** Two ordinary orders. Count actual server windows, including containers hidden behind the commander. */
final class SteamMachineE2E {
    private final ItemKey iron = ItemKeyAdapter.fromStack(new ItemStack(Items.iron_ingot));
    private final ItemKey dust = ItemKeyAdapter.fromStack(GTOreDictUnificator.get(OrePrefixes.dust, Materials.Iron, 1));
    private final ItemKey block = ItemKeyAdapter.fromStack(new ItemStack(Blocks.iron_block));
    private BlockPos3 mill, press;
    private LiquidCommanderScreen screen;
    private int order, next, suspended, finishedAt = -1;
    private boolean submitted, observed, releasedControl = true;
    private volatile String error;
    private volatile Sample sample;
    private int lastWindow, opened, busyOpens;

    private record Sample(int iron, int powder, int blocks, boolean clear, int opens, int busyOpens) {}

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        TaskManager manager = TaskManager.get();
        if (error != null) throw new IllegalStateException(error);
        if (tick >= 2200) throw new IllegalStateException("Steam order " + order + " stalled " + manager.getLastNotice());
        if (mill == null) {
            var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            mill = feet.offset(-1, 0, -2);
            press = feet.offset(1, 0, -2);
            server.add(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            next = tick + 50;
            return false;
        }
        server.add(this::measure);
        if (tick < next || sample == null) return false;
        if (!submitted) {
            var source = InGameRecipeSource.get();
            if (!source.isIndexed()) return false;
            var registry = StationRegistry.get();
            registry.scanAroundPlayer();
            var station = registry.getStationAt(order == 0 ? mill : press);
            if (station == null || !station.isBronzeSteam()) throw new IllegalStateException("Missing steam machine " + order);
            var output = order == 0 ? dust : block;
            var recipe = source.enabledProductionRecipes(output).stream()
                    .filter(r -> r.machineId.equals(station.machineId) && r.inputs.size() == 1 && r.inputs.get(0).accepts(iron))
                    .findFirst().orElseThrow(() -> new IllegalStateException("No iron recipe for " + station.machineId));
            if (screen == null) {
                screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                mc.displayGuiScreen(screen);
            }
            int row = ProductionQueue.get().addNewEntryWithPinnedRecipe(output, ItemKeyAdapter.toStack(output),
                    order == 0 ? 4 : 2, PinnedRecipeSpec.encodeMenuChoice(recipe, null));
            submitted = manager.startQueueEntry(row);
            check.accept(submitted, "Started queue order for " + station.machineId);
            return !submitted;
        }
        var job = manager.getActiveJob();
        if (job != null) {
            observed = true;
            if (job.isSteamSuspended()) {
                suspended++;
                releasedControl &= !manager.isProductionControlActive() && mc.currentScreen == screen;
            }
            finishedAt = -1;
            return false;
        }
        if (!observed) return false;
        // Allow the final client inventory updates and the integrated server receipt to arrive.
        if (finishedAt < 0) finishedAt = tick;
        if (tick - finishedAt < 15) return false;
        Sample actual = sample;
        String label = order == 0 ? "Macerator" : "Compressor";
        check.accept(suspended > 100 && releasedControl, label + " released control for " + suspended + " ticks");
        check.accept(actual.opens == (order + 1) * 2 && actual.busyOpens == 0,
                label + " only opened to load and collect. Windows " + actual.opens + ", while busy " + actual.busyOpens);
        check.accept(actual.iron == (order == 0 ? 18 : 0) && actual.powder == 4 && actual.blocks == order * 2
                && actual.clear, label + " server inventory " + actual);
        var player = mc.thePlayer;
        check.accept(count(player, iron) == actual.iron && count(player, dust) == actual.powder
                && count(player, block) == actual.blocks && player.inventory.getItemStack() == null,
                label + " client inventory and cursor agree with server");
        submitted = observed = false;
        releasedControl = true;
        suspended = 0;
        next = tick + 12;
        return ++order == 2;
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            player.inventory.clearInventory(null, -1);
            player.inventory.mainInventory[9] = new ItemStack(Items.iron_ingot, 22);
            player.inventoryContainer.detectAndSendChanges();
            RtsDevE2EHarness.placeGtMetaMachine(world, mill.x, mill.y, mill.z, ItemList.Machine_Bronze_Macerator.get(1).getItemDamage());
            RtsDevE2EHarness.placeGtMetaMachine(world, press.x, press.y, press.z, ItemList.Machine_Bronze_Compressor.get(1).getItemDamage());
        } catch (RuntimeException | LinkageError e) {
            error = "Steam setup failed " + e;
        }
    }

    private void measure() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayer) world.playerEntities.get(0);
            boolean busy = false;
            for (BlockPos3 p : new BlockPos3[]{mill, press}) {
                var machine = (BaseMetaTileEntity) world.getTileEntity(p.x, p.y, p.z);
                machine.setStoredSteam(machine.getSteamCapacity());
                busy |= machine.isActive();
            }
            int window = player.openContainer.windowId;
            if (window != lastWindow && window != 0) {
                opened++;
                if (busy) busyOpens++;
            }
            lastWindow = window;
            sample = new Sample(count(player, iron), count(player, dust), count(player, block),
                    player.inventory.getItemStack() == null, opened, busyOpens);
        } catch (RuntimeException | LinkageError e) {
            error = "Steam measurement failed " + e;
        }
    }

    private static int count(EntityPlayer player, ItemKey key) {
        int count = 0;
        for (ItemStack stack : player.inventory.mainInventory)
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) count += stack.stackSize;
        return count;
    }
}
