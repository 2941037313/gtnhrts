package com.gtnhrts.production.execution;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.HashMap;
import java.util.Map;

/** Per-order display clock. Predictions never enter WorkshopObservations, job ticks or receipts. */
final class HudCycles {
    private record Key(int stage, BlockPos3 machine) {}
    private record Anchor(ActiveMachineRun run, long at, long progress, long period, int amount, long round) {}
    record Estimate(long progress, long period, long round, int amount) {
        boolean exhausted() { return progress == period; }
    }
    private final Map<Key, Anchor> clocks = new HashMap<>();

    long observedRound(ActiveMachineRun run, WorldStation station) {
        var anchor = clocks.get(new Key(run.stage.stageIndex, station.getTelemetryPos()));
        return anchor != null && anchor.run == run ? anchor.round : 0;
    }

    static Boolean signal(WorldStation station, boolean stopped) {
        var mc = Minecraft.getMinecraft();
        var pos = station.getTelemetryPos();
        if (mc != null && mc.theWorld != null) {
            if (!mc.theWorld.blockExists(pos.x, pos.y, pos.z)) return null;
            var active = GtMachineInspector.observedActivity(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), station.metaTileId);
            if (active != null) return active;
        }
        return stopped ? Boolean.FALSE : null;
    }

    Estimate update(ActiveMachineRun run, WorldStation station, MachineReading.Sample sample, int amount,
                    boolean accepted, Boolean signal, long now) {
        var key = new Key(run.stage.stageIndex, station.getTelemetryPos());
        var anchor = clocks.get(key);
        if (anchor != null && (anchor.run != run || now < anchor.at)) {
            clocks.remove(key);
            anchor = null;
        }
        var recipe = run.stage.recipe;
        var reading = sample == null ? null : sample.current();
        boolean fresh = reading != null && run.hudSince() > 0 && reading.recent(now) && reading.observedMs() >= run.hudSince();
        if (Boolean.FALSE.equals(signal)
                || fresh && sample.unreliable() && (anchor == null || reading.observedMs() >= anchor.at)
                || fresh && !accepted && ProductionWork.hasClock(reading)
                || recipe.outputChance != 10000 || recipe.hasChancedInputs() || run.chancedShortfall
                || run.stage.consumedInputs.isEmpty() || run.checkingOldOutputs || run.isComplete()) {
            clocks.remove(key);
            return null;
        }
        int per = run.primaryPerBatch();
        if (per <= 0) return null;
        if (fresh && accepted && ProductionWork.hasClock(reading)) {
            int output = amount > 0 ? amount : per;
            long period = reading.work().total() * 50L;
            long progress = reading.work().progress() * 50L;
            if (anchor == null || anchor.at != reading.observedMs() || anchor.period != period || anchor.amount != output) {
                long round = run.collectedOutput / ((long) output * Math.max(1, run.controllerCount()));
                if (anchor != null && anchor.period == period && anchor.amount == output) {
                    long cycles = Math.round((reading.observedMs() - anchor.at + anchor.progress - progress) / (double) period);
                    round = Math.max(round, anchor.round + Math.max(progress < anchor.progress ? 1 : 0, cycles));
                }
                anchor = new Anchor(run, reading.observedMs(), progress, period, output, round);
                clocks.put(key, anchor);
            }
            if (now - anchor.at + progress < period) return null;
        }
        // GT's nearby tile light is available without looking at the block. Start an estimate
        // on the first confirmed light and keep it across chunk unloads until this feed runs out.
        if (anchor == null && accepted && recipe.durationTicks > 0
                && (Boolean.TRUE.equals(signal) || reading != null && Boolean.TRUE.equals(reading.work().active()))) {
            long period = WorldStation.estimateDurationTicksOn(station, recipe, 1) * 50L;
            anchor = new Anchor(run, now, 0, period, per, run.collectedOutput / ((long) per * run.controllerCount()));
            clocks.put(key, anchor);
        }
        if (anchor == null) return null;
        long fed = (long) run.fullyFedBatches() * per;
        long output = (long) anchor.amount * Math.max(1, run.controllerCount());
        long rounds = (fed + output - 1) / output;
        long elapsed = now - anchor.at + anchor.progress;
        long round = Math.max(run.collectedOutput / output, anchor.round + elapsed / anchor.period);
        if (round >= rounds || fed <= run.collectedOutput)
            return new Estimate(anchor.period, anchor.period, rounds, anchor.amount);
        long progress = elapsed % anchor.period;
        return new Estimate(progress, anchor.period, round, anchor.amount);
    }
}
