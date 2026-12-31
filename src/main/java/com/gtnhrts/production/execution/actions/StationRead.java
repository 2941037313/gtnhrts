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
        ticks = 0;
    }

    boolean storage(BlockPos3 pos) {
        begin(pos);
        var observations = WorkshopObservations.get();
        if (ticks == 1) observations.requestStorage(pos);
        var evidence = StationRegistry.get().storageEvidence(pos);
        if (evidence == null || observations.storageReply(pos, since) != null) return false;
        if (evidence.observedMs() >= since && evidence.confidence() != StationRegistry.Confidence.CONFLICT)
            return false;
        return ticks < 24 && !"no-usable-fields".equals(observations.response(pos, since));
    }

    /** -1 means this source did not tell us the balance. Never infer zero from a missing field. */
    int balance(Minecraft mc, ItemKey item, boolean starting) {
        if (target == null || item == null) return -1;
        var signal = WorkshopObservations.get().storageReply(target, since);
        if (signal != null) {
            long amount = signal.entries().stream().filter(entry -> item.matches(entry.key()))
                    .mapToLong(com.gtnhrts.world.MachineReading.Content::amount).sum();
            if (amount > 0 || signal.complete()) return (int) Math.min(Integer.MAX_VALUE, amount);
        }
        var registry = StationRegistry.get();
        var evidence = registry.storageEvidence(target);
        if (evidence == null || evidence.confidence() == StationRegistry.Confidence.CONFLICT
                || evidence.confidence() == StationRegistry.Confidence.UNKNOWN
                || evidence.observedMs() < since && (!starting || evidence.confidence() != StationRegistry.Confidence.CONFIRMED))
            return -1;
        int n = registry.getEffectiveStoredCountInOrPairedChest(mc.theWorld, target, item);
        return n > 0 || evidence.complete() ? n : -1;
    }

    boolean port(Minecraft mc, WorldStation owner, BlockPos3 pos) {
        begin(pos);
        if (owner == null) return false;
        var observations = WorkshopObservations.get();
        observations.watch(owner);
        if (remote == null) {
            var stock = observations.contents(pos);
            if (stock != null && stock.observedMs() >= since - 500
                    && (stock.complete() || !stock.entries().isEmpty())) return false;
            if (ticks == 1) observations.approach(owner, pos);
            if (ticks < 10 && !"no-usable-fields".equals(observations.response(pos, since))) return true;
            remote = new RemoteMteGuiProbe.Read(pos);
        }
        return remote.pending(mc, null);
    }

    WorkshopObservations.Contents stock() {
        var stock = target == null ? null : WorkshopObservations.get().contents(target);
        return stock != null && stock.observedMs() >= since - 500 ? stock : null;
    }
}
