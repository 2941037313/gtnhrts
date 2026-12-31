package com.gtnhrts.production.execution.actions;

import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.click.StackTransferPlan;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Vec3;

/** 抽屉和 JABBA 桶只提供取一件或取一组。就地拆出余量，原面原格右击一次，再按背包净增记账。 */
final class BulkStorageReturn {
    final ItemKey key;
    private final BlockPos3 pos;
    private final TileEntity tile;
    private final int slot, keep, before, hand;
    private int pickup;

    int sourceSlot() { return slot; }

    private void trace(String kind, int gain) {
        ProductionRecorder.transferStep(kind, pos, key, "slot=" + slot + " bagSlot=" + target
                + " picked=" + pickup + " toReturn=" + (pickup - keep)
                + " bagBefore=" + before + " net=" + gain + " waited=" + ticks);
    }

    /** 抽屉实际给得少时，只拆出确实多拿的部分。 */
    boolean needsReturn(int received) {
        if (received <= keep) return false;
        pickup = received;
        return true;
    }
    private final ItemStack sample;
    private int target = -1, ticks;
    private boolean sent;
    private FunctionalDrawer.Transfer transfer;

    private BulkStorageReturn(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot, ItemKey key,
                              ItemStack sample, int keep, int pickup) {
        this.pos = pos;
        this.tile = tile;
        this.slot = slot;
        this.key = key;
        this.keep = keep;
        this.pickup = pickup;
        this.sample = sample.copy();
        hand = mc.thePlayer.inventory.currentItem;
        before = StorageFetchAction.countInPlayerMainInv(mc, key);
    }

    static boolean faster(int need, int count, int max, int space) {
        if (need <= 2 || need >= count || count > max || max > 64 || space < max) return false;
        var split = StackTransferPlan.shortest(count, 0, count - need, max, max);
        return !split.isEmpty() && split.size() + 2 < need;
    }

    static BulkStorageReturn plan(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot, ItemKey key,
                                  ItemStack sample, int need, int count, int space) {
        if (key.isFluid() || key.isSmelteryFluid() || mc.thePlayer.capabilities.isCreativeMode
                || !faster(need, count, sample.getMaxStackSize(), space) || sample.hasTagCompound()
                || sample.isItemStackDamageable() || sample.getItem().hasContainerItem(sample)
                || ItemKeyAdapter.getContainedFluid(sample) != null || ItemKeyAdapter.isEmptyFluidContainer(sample)
                || UnifiedStorageBridge.isKeepUtilityItem(sample)
                || slot < 0 && ItemKeyAdapter.getCachedRegistryId(sample.getItem()).regionMatches(true, 0, "JABBA:", 0, 6))
            return null;
        int free = 0, quick = 0;
        var inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 36; i++) {
            if (TaskManager.isReservedProductionHotbarSlot(i)) continue;
            if (inv[i] == null) {
                free++;
                if (i < 9) quick++;
            }
        }
        // One free hand suffices: if the pickup lands there, move the retained portion into the bag.
        if (free < 2 || quick < 1) return null;
        return new BulkStorageReturn(mc, pos, tile, slot, key, sample, need, count);
    }

    /** Returns the net quantity after the right click, or zero while waiting for a receipt. */
    int tick(Minecraft mc, GuiClickDriver clicks) {
        var player = mc.thePlayer;
        var inventory = player.inventory;
        boolean changed = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile || tile.isInvalid();
        boolean opened = HeadlessContainerHelper.isServerContainerOpen(mc);
        int gain = StorageFetchAction.countInPlayerMainInv(mc, key) - before;
        // 即使最后一次同步来得晚，先结算已确认的退回。已点过原仓的余量绝不重复退。
        if (sent && !changed && !opened && inventory.getItemStack() == null && gain == keep
                && (transfer == null || transfer.confirmed(mc, tile))) {
            trace("BULK_RETURN_MATCHED", gain);
            restore(mc);
            StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, pos);
            return gain;
        }
        if (changed || opened || ++ticks > 160) {
            String reason = changed ? "原仓已变化" : opened ? "退料时打开了其他窗口"
                    : sent ? "退回后数量未对上" : "还未能将余量放回原仓";
            throw new ClickReceipts.Hold(reason + " · " + key.displayName + " 背包净增 " + gain
                    + "，应留 " + keep + "，应退 " + (pickup - keep) + " @" + pos);
        }
        if (sent) return 0;
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return 0;
        }
        if (inventory.getItemStack() != null) throw new ClickReceipts.Hold("退回余量时光标有物品");
        if (gain < pickup) return 0;
        if (gain != pickup) throw new ClickReceipts.Hold("整组取料期间出现额外拾取，请核对 " + key.displayName);
        int extra = gain - keep;
        var bag = inventory.mainInventory;
        // 退回点击尚未发出，按实物重选快捷栏。优先用正好够退的一格，避免无谓拆分。
        if (target < 0 || TaskManager.isReservedProductionHotbarSlot(target)
                || bag[target] != null && !ClickPrediction.sameKind(bag[target], sample)) {
            int empty = -1, partial = -1;
            target = -1;
            for (int i = 0; i < 9; i++) {
                if (TaskManager.isReservedProductionHotbarSlot(i)) continue;
                if (bag[i] == null) empty = i;
                else if (ClickPrediction.sameKind(bag[i], sample)) {
                    if (bag[i].stackSize == extra) {
                        target = i;
                        break;
                    }
                    partial = i;
                }
            }
            if (target < 0) target = empty >= 0 ? empty : partial;
            if (target < 0) throw new ClickReceipts.Hold("退回 " + key.displayName + " ×" + extra + " 需要一个可用快捷栏");
        }
        int n = bag[target] == null ? 0 : bag[target].stackSize;
        if (n != extra) {
            int other = -1;
            for (int i = 35; i >= 0; i--) {
                if (i == target || TaskManager.isReservedProductionHotbarSlot(i)) continue;
                if (n > extra ? bag[i] == null : ClickPrediction.sameKind(bag[i], sample)) {
                    other = i;
                    if (n > extra || bag[i].stackSize >= extra - n) break;
                }
            }
            if (other < 0) throw new ClickReceipts.Hold("退料时背包发生变化，请核对 " + key.displayName);
            var w = player.inventoryContainer;
            var src = w.getSlotFromInventory(inventory, n > extra ? target : other);
            var dst = w.getSlotFromInventory(inventory, n > extra ? other : target);
            clicks.enqueueStorageMove(w, src, dst, Math.min(src.getStack().stackSize, Math.abs(extra - n)));
            clicks.tick(mc);
            return 0;
        }
        // A second quick activation on these containers sweeps all matching stacks from the bag.
        boolean functional = FunctionalDrawer.isDrawer(tile);
        if (player.isSneaking() || player.isUsingItem() || !FunctionalDrawer.canActivate(mc, pos, ticks)) return 0;
        int face;
        Vec3 hit;
        if (slot < 0) {
            var aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
            var current = UnifiedStorageBridge.readJabbaBarrel(tile);
            if (aim == null || current != null && (!ClickPrediction.sameKind(sample, current.template)
                    || UnifiedStorageBridge.jabbaSpace(tile) < extra)) return 0;
            face = aim.hit.sideHit;
            hit = aim.hit.hitVec;
        } else if (functional) {
            var aim = FunctionalDrawer.aim(mc, pos, tile, slot);
            var destination = FunctionalDrawer.destination(tile, bag[target]);
            if (aim == null || destination == null || destination.index() != slot) return 0;
            face = aim.hit.sideHit;
            hit = aim.hit.hitVec;
            transfer = FunctionalDrawer.Transfer.begin(mc, tile, destination, bag[target], -extra);
        } else {
            var point = StorageDrawerBridge.computeHitCoordsForSlot(mc.theWorld, pos, tile, slot);
            face = StorageDrawerBridge.getFrontSide(tile);
            hit = Vec3.createVectorHelper(pos.x + point[0], pos.y + point[1], pos.z + point[2]);
        }
        inventory.currentItem = target;
        mc.playerController.updateController();
        sent = true;
        StationRegistry.get().invalidateStorageSnapshot(pos);
        HeadlessContainerHelper.markAutoNonGuiInteraction(800L);
        InputOverrideHandler.rightClickBlockWithSneak(mc, bag[target], pos.x, pos.y, pos.z, face, hit, false);
        trace("BULK_RETURN_SENT", gain);
        return 0;
    }

    void restore(Minecraft mc) {
        if (mc != null && mc.thePlayer != null && mc.thePlayer.inventory.currentItem == target) {
            mc.thePlayer.inventory.currentItem = hand;
            mc.playerController.updateController();
        }
    }
}
