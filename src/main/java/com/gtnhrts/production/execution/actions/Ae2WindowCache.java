package com.gtnhrts.production.execution.actions;

import com.gtnhrts.FailureLog;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;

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
    boolean prepareDeposit(Minecraft mc, Container open, BlockPos3 pos) {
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
        return true;
    }

    void sent(BlockPos3 pos, Ae2Snapshot prior) {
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
        if (stable && canPublish(before, sample.inventoryRevision())) {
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
