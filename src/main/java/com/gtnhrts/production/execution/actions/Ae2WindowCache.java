package com.gtnhrts.production.execution.actions;

import com.gtnhrts.FailureLog;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import java.util.HashMap;
import java.util.Map;

/**
 * A readback belongs to one opening. For writes, a stable list from BEFORE the last click
 * is still stale even if the server has acknowledged the player's inventory transaction.
 */
public final class Ae2WindowCache {
    private final Ae2SyncWindow sync = new Ae2SyncWindow();
    private Container owner;
    private int number, ticks, preflightTicks;
    private BlockPos3 target;
    private Object wireless;
    private long before, published;
    private boolean invalidated;
    private Ae2Snapshot verifiedView;
    private ExpectedStock expected;
    private ItemStack depositing;

    /** Count the exact ME entries, including tools and tagged cells that share a recipe key. */
    static final class ExpectedStock {
        private record Stack(Item item, int damage, NBTTagCompound tag) {
            Stack(ItemStack stack) { this(stack.getItem(), stack.getItemDamage(), stack.getTagCompound()); }
        }
        private final Ae2Snapshot baseline;
        private final Map<Stack, Long> items;
        private long checked;
        private boolean changed;

        ExpectedStock(Ae2Snapshot sample) {
            baseline = sample;
            items = count(sample);
        }

        private static Map<Stack, Long> count(Ae2Snapshot sample) {
            var items = new HashMap<Stack, Long>();
            for (var entry : sample.entries()) {
                if (entry.count > 0) items.merge(new Stack(entry.template), (long) entry.count, Long::sum);
            }
            return items;
        }

        void change(ItemStack item, int delta) {
            var key = new Stack(item);
            if (items.merge(key, (long) delta, Long::sum) == 0) items.remove(key);
            changed = true;
            checked = 0;
        }

        boolean matches(Ae2Snapshot sample) {
            if (!changed || !sample.available() || sample.inventoryRevision() <= baseline.inventoryRevision()
                    || sample.fluidChannel() != baseline.fluidChannel()
                    || !sample.fluids().equals(baseline.fluids()) || checked == sample.inventoryRevision()) return false;
            if (items.equals(count(sample))) return true;
            checked = sample.inventoryRevision();
            return false;
        }
    }

    boolean published() {
        return published > 0 && !invalidated;
    }

    public void reset() {
        sync.reset();
        owner = null;
        target = null;
        wireless = null;
        number = ticks = preflightTicks = 0;
        before = published = 0;
        verifiedView = null;
        expected = null;
        depositing = null;
        invalidated = false;
    }

    public boolean matches(Minecraft mc, Container window, BlockPos3 pos) {
        if (pos == null || window == null || !pos.equals(UnifiedStorageBridge.openedTerminal(mc, window, null)))
            return false;
        Object link = WorldStation.AE2_WIRELESS_POS.equals(pos) ? UnifiedStorageBridge.openedWirelessLink(window) : null;
        if (owner == null) {
            owner = window;
            number = window.windowId;
            wireless = link;
            target = pos;
        }
        return window == owner && number == window.windowId && pos.equals(target)
                && java.util.Objects.equals(wireless, link);
    }

    /** Do not deposit into a window that has become detached, unpowered or replaced. */
    boolean prepareDeposit(Minecraft mc, Container open, BlockPos3 pos, ItemStack stack) {
        if (!matches(mc, open, pos)) {
            invalidate(pos, "WINDOW_CHANGED");
            throw new com.gtnhrts.production.execution.gui.ClickReceipts.Hold("存入时 ME 终端已变化，请核对来源和背包");
        }
        Ae2Snapshot prior = UnifiedStorageBridge.readAe2Snapshot(mc, open);
        if (!prior.available()) {
            if (++preflightTicks < Ae2SyncWindow.MAX_TICKS) return false;
            invalidate(pos, prior.status().name());
            throw new com.gtnhrts.production.execution.gui.ClickReceipts.Hold("ME 终端无电或未同步，已停止存入");
        }
        preflightTicks = 0;
        sent(pos, prior);
        depositing = stack.copy();
        return true;
    }

    void deposited(int count) {
        if (expected != null && depositing != null && count > 0) expected.change(depositing, count);
        depositing = null;
    }

    void withdrew(ItemStack stack, int count) {
        if (expected != null && count > 0) expected.change(stack, -count);
    }

    void beforeCraft(Minecraft mc, Container window, BlockPos3 pos) {
        if (expected != null || !StationRegistry.get().hasCachedStorage(pos)) return;
        var prior = UnifiedStorageBridge.readAe2Snapshot(mc, window);
        if (StationRegistry.get().matchesObservedAe2(pos, window, prior)) expected = new ExpectedStock(prior);
    }

    void requireFullSync() { expected = null; }

    void sent(BlockPos3 pos, Ae2Snapshot prior) {
        // Only shortcut the settle time when the initial packet matches the last full scan.
        // Never publish a predicted balance. A later native update must contain all expected entries.
        if (before == 0 && owner != null && StationRegistry.get().matchesObservedAe2(pos, owner, prior))
            expected = new ExpectedStock(prior);
        before = prior.inventoryRevision();
        published = 0;
        invalidated = false;
        ticks = 0;
        sync.reset();
        StationRegistry.get().invalidateAe2Transfer(pos);
    }

    static boolean canPublish(long before, long revision) {
        return revision > 0 && revision > before;
    }

    /** Return true when the caller may close the window. A timeout never implies an empty network. */
    public boolean observe(Minecraft mc, Container window, BlockPos3 pos) {
        return observe(mc, window, pos, false);
    }

    public void observeManual(Minecraft mc, Container window, BlockPos3 pos) {
        observe(mc, window, pos, true);
    }

    private boolean observe(Minecraft mc, Container window, BlockPos3 pos, boolean manual) {
        if (!matches(mc, window, pos)) {
            invalidate(pos, "WINDOW_CHANGED");
            return true;
        }
        Ae2Snapshot sample = UnifiedStorageBridge.readAe2Snapshot(mc, window);
        boolean stable = sync.ready(++ticks, window, sample);
        if (canPublish(before, sample.inventoryRevision())
                && (stable || expected != null && depositing == null && expected.matches(sample))) {
            if (published == sample.inventoryRevision() && !invalidated) return true;
            if (StationRegistry.get().recordSyncedAe2(pos, window, sample)) {
                published = sample.inventoryRevision();
                invalidated = false;
                return true;
            }
        }
        // 玩家可能只搜索一眼就关闭终端。底层物品和流体与上次盘点完全一致时，保留原记录，
        // 但仍等分包稳定才允许发布。取放回执、失电或任何数量变化均不能走这条路径。
        if (manual && before == 0 && published == 0 && !invalidated && sample.available()
                && (sample == verifiedView || StationRegistry.get().matchesObservedAe2(pos, window, sample))) {
            verifiedView = sample;
            return false;
        }
        if (!invalidated && ((published != 0 && sample.inventoryRevision() != published)
                || (published == 0 && (verifiedView != null || sample.available() || ticks >= 10)))) {
            // First packet of a new type list, power lost or the view was detached.
            StationRegistry.get().invalidateAe2Snapshot(pos);
            invalidated = true;
            ticks = 1;
        }
        if (ticks < Ae2SyncWindow.MAX_TICKS) return false;
        invalidate(pos, sample.status().name());
        return true;
    }

    private void invalidate(BlockPos3 pos, String reason) {
        if (invalidated) return;
        StationRegistry.get().invalidateAe2Snapshot(pos);
        FailureLog.event("AE2_CACHE_INVALID " + pos + " " + reason);
        invalidated = true;
    }
}
