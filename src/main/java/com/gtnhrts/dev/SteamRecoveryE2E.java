package com.gtnhrts.dev;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.JobRecoveryManager;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import gregtech.api.enums.ItemList;
import gregtech.api.metatileentity.BaseMetaTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.List;
import java.util.Queue;
import java.util.function.BiConsumer;

/** 仅限隔离开发世界。恢复一笔真实的在途快照，确认回收后由集成服关闭一次后台窗口。 */
final class SteamRecoveryE2E {
    private static final int ITEMS = 12;
    private final ItemKey clay = ItemKeyAdapter.fromStack(ItemList.CompressedFireclay.get(1));
    private BlockPos3 press;
    private int readyAt, idle;
    private boolean started, requestedClose;
    private volatile String error;
    private volatile Sample sample;

    // 下列字段仅由集成服线程使用。
    private Container previous;
    private int opens, pickups, previousCount;
    private boolean forcedClose;
    private record Sample(int machine, int bag, boolean clear, int opens, int pickups, boolean forcedClose) {}

    boolean tick(Minecraft mc, int tick, Queue<Runnable> server, BiConsumer<Boolean, String> check) {
        var jobs = TaskManager.get();
        var recovery = JobRecoveryManager.get();
        if (error != null) throw new IllegalStateException(error);
        if (tick > 1200) throw new IllegalStateException("Steam recovery timeout " + sample + " " + jobs.getLastNotice());
        if (press == null) {
            press = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(0, 0, -2);
            server.add(this::prepare);
            InGameRecipeSource.get().triggerAsyncWarmup();
            readyAt = tick + 50;
            return false;
        }
        server.add(() -> observe(-1));
        var s = sample;
        if (tick < readyAt || s == null || !InGameRecipeSource.get().isIndexed()) return false;
        if (!started) {
            var registry = StationRegistry.get();
            registry.scanAroundPlayer();
            var station = registry.getStationAt(press);
            boolean ready = station != null && station.isBronzeSteam() && s.machine == ITEMS && s.bag == 0 && s.clear;
            check.accept(ready, "Interrupted steam compressor with compressed fireclay " + s);
            if (!ready) return true;
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME));
            recovery.saveSnapshotDirect(mc, new JobRecoveryManager.RecoverySnapshot(
                    clay, ITEMS, 0, false, List.of(press), System.currentTimeMillis()));
            recovery.clearMemoryCache();
            started = jobs.hasRecoverableJob() && jobs.resumeInterruptedJob();
            check.accept(started, "Resumed saved order from disk via TaskManager");
            return !started;
        }
        var checkpoint = recovery.load(mc);
        // 传入零库存，只有收货回执已写入快照才会满足。不能在预测的 Shift 点击尚未确认时关闭。
        if (!requestedClose && checkpoint != null && checkpoint.computeRemaining(0) == 0
                && !ClickReceipts.live().unsettled() && mc.thePlayer.inventory.getItemStack() == null) {
            var open = HeadlessContainerHelper.getOpenServerContainer(mc);
            boolean bound = open != null && mc.currentScreen instanceof LiquidCommanderScreen
                    && checkpoint.inFlightMachines.contains(press);
            check.accept(bound, "Pickup committed while the commander still owns the background compressor window");
            if (!bound) return true;
            int window = open.windowId;
            server.add(() -> observe(window));
            requestedClose = true;
        }
        if (jobs.terminalBusy()) {
            idle = 0;
            return false;
        }
        if (++idle < 15) return false;
        check.accept(requestedClose && s.forcedClose && s.opens == 2 && s.pickups == 1,
                "Exactly one forced close, one reinspection, one pickup " + s);
        check.accept(s.machine == 0 && s.bag == ITEMS && s.clear && mc.thePlayer.inventory.getItemStack() == null
                        && JobRecoveryManager.countTargetInInventory(mc, clay) == ITEMS,
                "All twelve compressed fireclay received on both sides with empty cursors " + s);
        check.accept(checkpoint == null && jobs.getActiveJob() == null && !jobs.hasRecoverableJob(),
                "Recovery finished without a second order or manual resume. " + jobs.getLastNotice());
        return true;
    }

    private void prepare() {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayerMP) world.playerEntities.get(0);
            player.inventory.clearInventory(null, -1);
            player.inventoryContainer.detectAndSendChanges();
            RtsDevE2EHarness.placeGtMetaMachine(world, press.x, press.y, press.z,
                    ItemList.Machine_Bronze_Compressor.get(1).getItemDamage());
            var tile = (BaseMetaTileEntity) world.getTileEntity(press.x, press.y, press.z);
            int output = ((MTEBasicMachine) tile.getMetaTileEntity()).getOutputSlot();
            tile.setInventorySlotContents(output, ItemList.CompressedFireclay.get(ITEMS));
            tile.markDirty();
        } catch (RuntimeException | LinkageError e) {
            error = "Steam recovery setup failed " + e;
        }
    }

    private void observe(int closeWindow) {
        try {
            var world = DimensionManager.getWorld(0);
            var player = (EntityPlayerMP) world.playerEntities.get(0);
            var tile = (BaseMetaTileEntity) world.getTileEntity(press.x, press.y, press.z);
            var output = tile.getStackInSlot(((MTEBasicMachine) tile.getMetaTileEntity()).getOutputSlot());
            int machine = output == null ? 0 : ItemKeyAdapter.stackMatches(output, clay) ? output.stackSize : -1;
            int bag = 0;
            for (ItemStack stack : player.inventory.mainInventory)
                if (stack != null && ItemKeyAdapter.stackMatches(stack, clay)) bag += stack.stackSize;
            var open = player.openContainer;
            if (open != previous && open != player.inventoryContainer) opens++;
            if (bag > previousCount) pickups++;
            previous = open;
            previousCount = bag;
            if (closeWindow >= 0) {
                if (forcedClose || open == player.inventoryContainer || open.windowId != closeWindow || opens != 1
                        || machine != 0 || bag != ITEMS || player.inventory.getItemStack() != null)
                    throw new IllegalStateException("Compressor no longer settled at window " + closeWindow + " " + sample);
                player.closeScreen();
                forcedClose = true;
            }
            sample = new Sample(machine, bag, player.inventory.getItemStack() == null
                    && player.openContainer == player.inventoryContainer, opens, pickups, forcedClose);
        } catch (RuntimeException | LinkageError e) {
            error = "Steam recovery observation failed " + e;
        }
    }
}
