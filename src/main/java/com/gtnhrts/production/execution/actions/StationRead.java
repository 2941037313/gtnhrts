package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.RemoteMteGuiProbe;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

/** A single stationary inquiry. A missing response gives no permission to mark stock empty. */
final class StationRead {
    private BlockPos3 target;
    private long since;
    private int ticks;
    private RemoteMteGuiProbe.Read remote;
    private String channel;

    private void begin(BlockPos3 pos) {
        if (!pos.equals(target)) {
            reset();
            target = pos;
            since = System.currentTimeMillis();
        }
        ticks++;
    }

    void reset() {
        if (remote != null) remote.cancel();
        remote = null;
        target = null;
        channel = null;
        ticks = 0;
    }

    boolean storage(BlockPos3 pos) {
        return storage(pos, null);
    }

    boolean storage(BlockPos3 pos, net.minecraft.item.ItemStack cell) {
        begin(pos);
        var observations = WorkshopObservations.get();
        if (ticks == 1 && cell != null) observations.watchCells(pos, cell, since);
        if (ticks == 1) {
            channel = "WAILA";
            observations.requestStorage(pos);
        }
        if (remote != null) return remote.pending(Minecraft.getMinecraft(), null);
        var evidence = StationRegistry.get().storageEvidence(pos);
        var reply = observations.storageReply(pos, since);
        if (cell != null ? cells() >= 0 : reply != null && (reply.complete() || !reply.entries().isEmpty())) return false;
        if (ticks == 1) {
            var client = Minecraft.getMinecraft();
            var tile = client == null || client.theWorld == null || !client.theWorld.blockExists(pos.x, pos.y, pos.z)
                    ? null : client.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (com.gtnhrts.compat.StorageDrawerBridge.isDrawerTile(tile)
                    || com.gtnhrts.compat.UnifiedStorageBridge.isJabbaBarrel(tile)) {
                StationRegistry.get().refreshClientSyncedStorageAt(client.theWorld, pos);
                channel = "LOCAL";
                return false;
            }
        }
        if (evidence != null && evidence.observedMs() >= since && evidence.confidence() != StationRegistry.Confidence.CONFLICT
                && evidence.confidence() != StationRegistry.Confidence.UNKNOWN && (cell == null || cells() >= 0))
            return false;
        String response = observations.response(pos, since);
        boolean replied = "no-usable-fields".equals(response) || "timeout".equals(response);
        if (ticks >= 10 || replied) {
            var mc = Minecraft.getMinecraft();
            var tile = mc == null || mc.theWorld == null || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                    ? null : mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalTank(tile)
                    || com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalChest(tile)) {
                remote = new RemoteMteGuiProbe.Read(pos);
                channel = "MTEGUI";
                return remote.pending(mc, null);
            }
        }
        return ticks < 24 && !replied;
    }

    int cells() {
        return WorkshopObservations.get().cellCount(target, since);
    }

    String outcome() {
        if (target == null || channel == null) return null;
        var response = WorkshopObservations.get().response(target, since);
        if (remote != null) return channel + "/" + remote.outcome();
        return channel + "/" + (response == null ? "no-reply" : response);
    }

    static int amount(WorkshopObservations.Contents signal, ItemKey item) {
        long amount = signal.entries().stream().filter(entry -> item.matches(entry.key()))
                .mapToLong(com.gtnhrts.world.MachineReading.Content::amount).sum();
        return amount > 0 || signal.complete() ? (int) Math.min(Integer.MAX_VALUE, amount) : -1;
    }

    /** -1 means this source did not tell us the balance. Never infer zero from a missing field. */
    int balance(Minecraft mc, ItemKey item, boolean starting) {
        if (target == null || item == null) return -1;
        var signal = WorkshopObservations.get().storageReply(target, since);
        if (signal != null) return amount(signal, item);
        var registry = StationRegistry.get();
        var evidence = registry.storageEvidence(target);
        if (evidence == null || evidence.confidence() == StationRegistry.Confidence.CONFLICT
                || evidence.confidence() == StationRegistry.Confidence.UNKNOWN
                || evidence.observedMs() < since && (!starting || evidence.confidence() != StationRegistry.Confidence.CONFIRMED))
            return -1;
        if (!evidence.complete() && !starting) return -1;
        int n = registry.getEffectiveStoredCountInOrPairedChest(mc.theWorld, target, item);
        return n > 0 || evidence.complete() ? n : -1;
    }

    boolean port(Minecraft mc, WorldStation owner, BlockPos3 pos) {
        return port(mc, owner, pos, false);
    }

    boolean port(Minecraft mc, WorldStation owner, BlockPos3 pos, boolean verifyEmpty) {
        begin(pos);
        if (owner == null) return false;
        var observations = WorkshopObservations.get();
        observations.watch(owner);
        if (remote == null) {
            var stock = observations.contents(pos);
            if (stock != null && stock.observedMs() >= since - 500
                    && (stock.complete() || !stock.entries().isEmpty())) {
                if (!verifyEmpty || !stock.entries().isEmpty() || !"WAILA".equals(stock.source())) return false;
            } else {
                if (ticks == 1) observations.approach(owner, pos);
                if (ticks < 10 && !"no-usable-fields".equals(observations.response(pos, since))) return true;
            }
            remote = new RemoteMteGuiProbe.Read(pos);
        }
        return remote.pending(mc, null);
    }

    WorkshopObservations.Contents stock() {
        var stock = target == null ? null : WorkshopObservations.get().contents(target);
        return stock != null && stock.observedMs() >= since - 500 ? stock : null;
    }
}
