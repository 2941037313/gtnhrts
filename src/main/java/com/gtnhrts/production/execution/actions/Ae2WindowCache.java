package com.gtnhrts.production.execution.actions;

import com.gtnhrts.FailureLog;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.production.recipe.ItemKey;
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
    private long before, beforeRefill, published;
    private boolean invalidated;
    private ExpectedStock expected;
    private ItemStack depositing;

    /** Count the exact ME entries, including tools and tagged cells that share a recipe key. */
    static final class ExpectedStock {
        private record Stack(Item item, int damage, NBTTagCompound tag) {
            Stack(ItemStack stack) {
                this(stack.getItem(), stack.getItemDamage(), stack.hasTagCompound()
                        && !stack.getTagCompound().hasNoTags() ? stack.getTagCompound() : null);
            }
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
        before = beforeRefill = published = 0;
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

    /** 归仓需要验证目标增量，首个 ME 分包里的零库存不能作基数。匹配完整缓存时无需等待。 */
    boolean readyForReturn(Minecraft mc, Container window, BlockPos3 pos) {
        if (!matches(mc, window, pos)) throw new com.gtnhrts.interaction.click.ClickReceipts.Hold(
                "归仓时 ME 窗口已更换，请核对背包");
        var sample = UnifiedStorageBridge.readAe2Snapshot(mc, window);
        if (sample.available() && StationRegistry.get().matchesObservedAe2(pos, window, sample)) return true;
        if (sync.ready(++ticks, window, sample)) return true;
        if (ticks >= Ae2SyncWindow.MAX_TICKS) {
            invalidate(pos, "RETURN_UNSYNCED");
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("ME 库存尚未同步，物品仍在背包");
        }
        return false;
    }

    /** Do not deposit into a window that has become detached, unpowered or replaced. */
    boolean prepareDeposit(Minecraft mc, Container open, BlockPos3 pos, ItemStack stack) {
        if (!matches(mc, open, pos)) {
            invalidate(pos, "WINDOW_CHANGED");
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("存入时 ME 终端已变化，请核对来源和背包");
        }
        Ae2Snapshot prior = UnifiedStorageBridge.readAe2Snapshot(mc, open);
        if (!prior.available()) {
            if (++preflightTicks < Ae2SyncWindow.MAX_TICKS) return false;
            if (disconnected(prior.status(), true)) invalidate(pos, prior.status().name());
            throw new com.gtnhrts.interaction.click.ClickReceipts.Hold("ME 终端无电或未同步，已停止存入");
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

    void beforeCraft(Minecraft mc, Container window, BlockPos3 pos, boolean gridCleared) {
        if (!StationRegistry.get().hasCachedStorage(pos)) return;
        var prior = UnifiedStorageBridge.readAe2Snapshot(mc, window);
        if (!prior.available()) return;
        // A craft without an ME refill produces no new inventory revision. Keep the
        // pre-clear baseline (even zero) until a craft actually draws from the network.
        beforeRefill = prior.inventoryRevision();
        if (gridCleared) return;
        if (before == 0 && StationRegistry.get().matchesObservedAe2(pos, window, prior)) expected = new ExpectedStock(prior);
        before = beforeRefill;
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
        // 存入在结算前不增加库存。取出由调用方按这次请求的上限预扣，不能把整网清零。
    }

    void withdrawing(BlockPos3 pos, Ae2Snapshot prior, UnifiedStorageBridge.Ae2Transfer transfer) {
        sent(pos, prior);
        StationRegistry.get().reserveAe2Withdrawal(pos, transfer.sample(), transfer.maxItems());
    }

    void reserveRefills(Map<ItemKey, Integer> inputs) {
        if (!inputs.isEmpty() && beforeRefill > 0) before = beforeRefill;
        if (target != null && !inputs.isEmpty()) StationRegistry.get().reserveAe2Withdrawal(target, inputs);
    }

    static boolean canPublish(long before, long revision) {
        return revision > 0 && revision > before;
    }

    /** Return true when the caller may close the window. A timeout never implies an empty network. */
    public boolean observe(Minecraft mc, Container window, BlockPos3 pos) {
        return observeWindow(mc, window, pos);
    }

    public void observeManual(Minecraft mc, Container window, BlockPos3 pos) {
        observeWindow(mc, window, pos);
    }

    private boolean observeWindow(Minecraft mc, Container window, BlockPos3 pos) {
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
        // 首包、搜索、短暂打开后关窗、等待下一批分包都不能证明整个网络已经变空。
        // 只在确实失电、窗口失联或收到稳定的新清单（包括空清单）时替换上一次有效库存。
        if (disconnected(sample.status(), before > 0 || published > 0 || ticks >= Ae2SyncWindow.MAX_TICKS)) {
            invalidate(pos, sample.status().name());
        }
        if (ticks < Ae2SyncWindow.MAX_TICKS) return false;
        if (!invalidated && ticks == Ae2SyncWindow.MAX_TICKS)
            FailureLog.event("AE2_SYNC_WAIT " + pos + " " + sample.status());
        return true;
    }

    static boolean disconnected(UnifiedStorageBridge.Ae2Status status, boolean powerEstablishedOrTimedOut) {
        // 供电标志可能晚于库存包。UNAVAILABLE 也可能只是本次数据无法解码，窗口更换由 matches 判定。
        return status == UnifiedStorageBridge.Ae2Status.UNPOWERED && powerEstablishedOrTimedOut;
    }

    private void invalidate(BlockPos3 pos, String reason) {
        if (invalidated) return;
        StationRegistry.get().invalidateAe2Snapshot(pos);
        FailureLog.event("AE2_CACHE_INVALID " + pos + " " + reason);
        invalidated = true;
    }
}
