package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge.FluidExchange;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.TankContainerFill.PourThenDrain;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.production.execution.actions.IExecutionStep.Status;

/** Drawer right clicks use the entire held stack. Split prior to clicking and retain the return slot. */
final class FunctionalDrawerAction {
    private final BlockPos3 pos;
    private final TileEntity host;
    private final ItemKey item;
    private final int selected, previousHotbar;
    private final ItemStack expected;
    private final GuiClickDriver clicks;
    private Predicate<Minecraft> pending;
    private FluidExchange liquid;
    private FunctionalDrawer.Tank tank;
    private PourThenDrain refill;
    private boolean poured;
    private long inventoryBefore;
    private ItemStack batch;
    private int hotbar = -1, remaining, ticks, wait, attempts;
    private String failure = "";

    FunctionalDrawerAction(Minecraft mc, BlockPos3 pos, TileEntity host, ItemKey item, int amount,
                            int selected, ItemStack expected, GuiClickDriver clicks) {
        this.pos = pos;
        this.host = host;
        this.item = item;
        this.remaining = amount;
        this.selected = selected;
        this.expected = expected;
        this.clicks = clicks;
        previousHotbar = mc.thePlayer.inventory.currentItem;
    }

    static FunctionalDrawerAction liquid(Minecraft mc, BlockPos3 pos, TileEntity host, int selected, ItemStack expected,
                                         GuiClickDriver clicks, FunctionalDrawer.Tank tank, FluidExchange exchange) {
        var step = new FunctionalDrawerAction(mc, pos, host, exchange.fluid(), 1, selected, expected.copy(), clicks);
        step.tank = tank;
        step.liquid = exchange;
        return step;
    }

    static FunctionalDrawerAction fill(Minecraft mc, BlockPos3 pos, TileEntity host, GuiClickDriver clicks,
                                       FunctionalDrawer.Tanks tanks, ItemKey key, int need, Map<ItemKey, Integer> reserved,
                                       Predicate<ItemStack> allowed) {
        FunctionalDrawerAction best = null;
        for (var tank : tanks.slots()) {
            if (!key.equals(tank.key()) || tank.amount() <= 0) continue;
            var pending = new LinkedHashMap<>(reserved);
            var stacks = ProductionInventory.slots(mc.thePlayer.inventory.mainInventory);
            for (int i = 0; i < stacks.size(); i++) {
                ItemStack source = stacks.get(i);
                if (ProductionInventory.availableInStack(source, pending) <= 0 || TaskManager.isReservedProductionHotbarSlot(i)
                        || !FluidCarrierChoice.enabled(source))
                    continue;
                var plan = tanks.planWithdrawal(tank, source, need);
                if (plan == null) continue;
                var exchange = plan.net();
                // Right-click offers the entire slot. A smaller preview alone cannot cap the server transfer.
                if (allowed.test(exchange.output())
                        && (best == null || FluidCarrierChoice.score(source, exchange.amount(), need)
                        > FluidCarrierChoice.score(best.expected, best.amount(), need))) {
                    best = liquid(mc, pos, host, i, source, clicks, tank, exchange);
                    best.refill = plan.refill();
                }
            }
        }
        return best;
    }

    int amount() { return liquid.amount(); }
    ItemKey fluid() { return liquid.fluid(); }
    boolean pending() { return pending != null || poured && remaining > 0; }
    int activationCount() { return refill == null ? 1 : 2; }

    private boolean tankReady() {
        var current = FunctionalDrawer.tanks(host);
        if (current == null || tank.index() >= current.slots().size()) return false;
        var slot = current.slots().get(tank.index());
        if (refill != null && (current.voidOverflow() || slot.capacity() != tank.capacity())) return false;
        if (current.creative() || slot.amount() != tank.amount() + (poured ? refill.poured() : 0L)
                || !java.util.Objects.equals(slot.key(), tank.key())) return false;
        if (liquid.deposit()) return slot.equals(current.destination(fluid(), amount()));
        int expectedGain = poured ? refill.drained() : amount();
        var predicted = current.planWithdrawal(slot, batch, expectedGain);
        return predicted != null && predicted.net().amount() == expectedGain
                && (predicted.refill() != null) == (refill != null && !poured)
                && ClickPrediction.same(predicted.net().output(), liquid.output());
    }

    private long inventoryAmount(Minecraft mc) {
        long total = 0;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            var held = ItemKeyAdapter.getContainedFluid(stack);
            if (held != null && held.isFluidEqual(tank.template())) total += (long) held.amount * stack.stackSize;
        }
        return total;
    }

    private boolean refillReceipt(Minecraft mc) {
        var current = FunctionalDrawer.tanks(host);
        if (current == null || current.creative() || current.voidOverflow() || tank.index() >= current.slots().size())
            throw new ClickReceipts.Hold("流体抽屉状态已变化，请核对原槽 @" + pos);
        var slot = current.slots().get(tank.index());
        long prior = tank.amount() + (poured ? refill.poured() : 0L);
        long delta = poured ? amount() : -refill.poured();
        long expectedLevel = tank.amount() - delta;
        var held = mc.thePlayer.inventory.mainInventory[hotbar];
        var next = poured ? liquid.output() : refill.intermediate();
        if (slot.capacity() != tank.capacity() || slot.amount() != prior && slot.amount() != expectedLevel
                || !(fluid().equals(slot.key()) || slot.amount() == 0 && slot.template() == null)
                || !ClickPrediction.same(held, batch) && !ClickPrediction.same(held, next))
            throw new ClickReceipts.Hold("抽屉续装液量不守恒，请核对原槽和容器 @" + pos);
        return slot.amount() == expectedLevel && ClickPrediction.same(held, next)
                && inventoryAmount(mc) == inventoryBefore + delta;
    }

    private Predicate<Minecraft> fluidReceipt(Minecraft mc) {
        if (refill != null) {
            if (!poured) inventoryBefore = inventoryAmount(mc);
            return this::refillReceipt;
        }
        int before = StorageFetchAction.countInPlayerMainInv(mc, fluid());
        int delta = liquid.deposit() ? -amount() : amount();
        return client -> {
            var after = FunctionalDrawer.tanks(host);
            if (after == null || after.creative() || tank.index() >= after.slots().size()) return false;
            var slot = after.slots().get(tank.index());
            return tank.amount() - slot.amount() == delta
                    && (fluid().equals(slot.key()) || slot.amount() == 0 && slot.template() == null)
                    && StorageFetchAction.countInPlayerMainInv(client, fluid()) - before == delta
                    && ClickPrediction.same(liquid.output(), client.thePlayer.inventory.mainInventory[hotbar]);
        };
    }

    String failure() { return failure; }

    void cancel(Minecraft mc) {
        NavigationEngine.get().cancel();
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventory.currentItem == hotbar) {
            mc.thePlayer.inventory.currentItem = previousHotbar;
            mc.playerController.updateController();
        }
    }

    private Status fail(Minecraft mc, String reason) {
        cancel(mc);
        failure = reason + " @" + pos;
        if (pending()) throw new ClickReceipts.Hold(failure);
        return Status.FAILED;
    }

    Status tick(Minecraft mc) {
        var registry = StationRegistry.get();
        var player = mc.thePlayer;
        var inventory = player.inventory;
        boolean taking = liquid != null && !liquid.deposit();
        if (mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != host || host.isInvalid()
                || !taking && (!registry.acceptsTerminalDeposit(pos, InputOverrideHandler.getPlayerFeet(player))
                || registry.isAutomationBufferStorage(mc.theWorld, pos)) || player.capabilities.isCreativeMode
                || HeadlessContainerHelper.isServerContainerOpen(mc))
            return fail(mc, zhEn("抽屉或权限已变化", "Drawer or access changed"));
        if (pending != null) {
            boolean received;
            try {
                received = pending.test(mc);
            } catch (ClickReceipts.Hold failure) {
                cancel(mc);
                throw failure;
            }
            if (!received) {
                if (++wait < 80) return Status.RUNNING;
                return fail(mc, zhEn("抽屉收发数量未核实，请核对背包和原槽", "Unconfirmed drawer transfer. Check both inventories"));
            }
            if (refill != null && !poured) {
                poured = true;
                pending = null;
                batch = refill.intermediate();
                ticks = wait = 0;
                return Status.RUNNING;
            }
            remaining -= batch.stackSize;
            pending = null;
            batch = null;
            registry.refreshClientSyncedStorageAt(mc.theWorld, pos);
            if (remaining == 0) {
                cancel(mc);
                return Status.DONE;
            }
            ticks = wait = 0;
        }
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return Status.RUNNING;
        }
        if (inventory.getItemStack() != null)
            throw new ClickReceipts.Hold(zhEn("抽屉操作前光标不为空", "Clear the cursor before using the drawer"));
        if (++ticks > 400) return fail(mc, zhEn("无法到达抽屉正面或确认双击间隔", "Could not confirm reach or drawer click interval"));
        if (batch == null) {
            int source = selected;
            if (source < 0) {
                for (int i = 0; i < 36; i++) {
                    if (ItemKeyAdapter.stackMatches(inventory.mainInventory[i], item)
                            && !TaskManager.isReservedProductionHotbarSlot(i)) {
                        source = i;
                        break;
                    }
                }
            }
            ItemStack stack = source < 0 ? null : inventory.mainInventory[source];
            if (stack == null || liquid == null && (item.isFluid() || !ItemKeyAdapter.stackMatches(stack, item))
                    || selected >= 0 && !ClickPrediction.same(expected, stack))
                return fail(mc, zhEn("待存物品已变化", "Selected stack changed"));
            batch = stack.copy();
            batch.stackSize = Math.min(stack.stackSize, remaining);
            if (liquid == null && FunctionalDrawer.destination(host, batch) == null)
                return fail(mc, zhEn("抽屉没有匹配的可写槽", "No matching writable drawer slot"));
            if (batch.stackSize < stack.stackSize) {
                hotbar = -1;
                for (int i = 0; i < 9; i++) {
                    if (inventory.mainInventory[i] == null && !TaskManager.isReservedProductionHotbarSlot(i)) {
                        hotbar = i;
                        break;
                    }
                }
                if (hotbar < 0) return fail(mc, zhEn("分组存入需要空快捷栏", "An empty hotbar slot is needed to split the stack"));
                var window = player.inventoryContainer;
                clicks.enqueueStorageMove(window, window.getSlotFromInventory(inventory, source),
                        window.getSlotFromInventory(inventory, hotbar), batch.stackSize);
            } else if (source >= 9) {
                if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, source, 8))
                    return fail(mc, zhEn("无法将物品移至快捷栏", "Could not move the selected stack to the hotbar"));
                hotbar = inventory.currentItem;
            } else hotbar = source;
            return Status.RUNNING;
        }
        var destination = liquid == null ? FunctionalDrawer.destination(host, batch) : null;
        if ((liquid == null ? destination == null : !tankReady())
                || !ClickPrediction.same(batch, inventory.mainInventory[hotbar])
                || TaskManager.isReservedProductionHotbarSlot(hotbar))
            return fail(mc, zhEn("物品或抽屉槽位已变化", "Stack or drawer slot changed"));
        if (refill != null) {
            if (poured && inventoryAmount(mc) != inventoryBefore - refill.poured()
                    || !HotItemSafetyHelper.isPlayerProtectedAgainst(player, liquid.output()))
                return fail(mc, zhEn("续装时背包或防护已变化", "Inventory or protection changed during refill"));
            if (!FunctionalDrawer.canActivate(mc, pos, ticks)) return Status.RUNNING;
        }
        // If there is any other matching stack (including a split remainder), wait for two real time updates.
        if (liquid == null && !FunctionalDrawer.canActivate(mc, pos, ticks)) {
            for (int i = 0; i < 36; i++) {
                ItemStack other = inventory.mainInventory[i];
                if (i != hotbar && other != null && batch.isItemEqual(other)) return Status.RUNNING;
            }
        }
        var aim = FunctionalDrawer.aim(mc, pos, host, liquid == null ? destination.index() : tank.index());
        if (aim == null) {
            if (NavigationEngine.get().isBusy()) return Status.RUNNING;
            var front = ForgeDirection.getOrientation(StorageDrawerBridge.getFrontSide(host));
            var stand = InputOverrideHandler.findBestLineOfSightStandPosForSide(mc, pos, front, false, true);
            if (stand == null || ++attempts > 2) return fail(mc, zhEn("抽屉正面被挡", "Drawer face obstructed"));
            NavigationEngine.get().setGoalAndPath(Goals.block(stand));
            return Status.RUNNING;
        }
        NavigationEngine.get().cancel();
        if (player.isSneaking() || player.isUsingItem()) return Status.RUNNING;
        inventory.currentItem = hotbar;
        mc.playerController.updateController();
        if (liquid == null) {
            var transfer = FunctionalDrawer.Transfer.begin(mc, host, destination, batch, -batch.stackSize);
            pending = client -> transfer.confirmed(client, host);
        } else pending = fluidReceipt(mc);
        registry.invalidateStorageSnapshot(pos);
        HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
        NavigationEngine.get().input().faceInteraction(player, aim.rotation);
        InputOverrideHandler.syncPlayerPosAndLookPacket(mc, aim.rotation);
        InputOverrideHandler.rightClickBlockWithSneak(mc, inventory.getCurrentItem(), pos.x, pos.y, pos.z,
                aim.hit.sideHit, aim.hit.hitVec, false);
        return Status.RUNNING;
    }
}
