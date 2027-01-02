package com.gtnhrts.production.execution;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorkshopObservations;
import net.minecraft.world.World;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一台机器本单的大宗原料。只按已确认的交付减需求，库存变化只调整补料时机。 */
public final class AutomaticFeed {
    public final BlockPos3 port;
    public final GtMachineInspector.Feeder feeder;
    public final ItemKey material;
    final int perBatch;
    private int inBox, credited, collected, highWater;
    private long changedAt, sampledAt, writtenAt;
    private boolean stalled;

    AutomaticFeed(BlockPos3 port, GtMachineInspector.Feeder feeder, ItemKey material, int perBatch) {
        this.port = port;
        this.feeder = feeder;
        this.material = material;
        this.perBatch = Math.max(1, perBatch);
    }

    static boolean attach(World world, ActiveMachineRun run, Set<BlockPos3> busy) {
        var machine = run.assignedStation;
        if (machine == null || run.boundLine != null || run.parallel != null || run.stage.batches < 2
                || run.stage.recipe.kind != RecipeStep.Kind.GT_MACHINE
                || !run.catalystsToLoad.isEmpty() || run.stage.recipe.requiredCircuit > 0
                && run.stage.recipe.requiredCircuit != machine.configuredCircuit) return false;
        var rules = StorageAccessConfig.get();
        var container = run.stage.recipe.inventoryOnlyContainer();
        // 让其它原料仍走原机的专用槽。尤其不能把灌装成品需要的空单元也倒进箱子。
        for (boolean fluid : new boolean[]{false, true}) {
            var needs = fluid ? run.remainingFluidsToLoad : run.remainingItemsToLoad;
            var bulk = needs.entrySet().stream().filter(e -> e.getValue() > 0 && !e.getKey().isSmelteryFluid()
                    && (container == null || !container.accepts(e.getKey())))
                    .max(Map.Entry.comparingByValue()).orElse(null);
            if (bulk == null || fluid && needs.size() != 1) continue;
            var material = bulk.getKey();
            var ports = run.isMultiblock() ? (fluid ? machine.inputHatches : machine.inputBuses) : List.of(machine.pos);
            for (var port : ports) for (var feeder : GtMachineInspector.autoInputs(world, port, fluid)) {
                if (busy.contains(feeder.pos()) || machine.outputBuses.contains(feeder.pos())
                        || machine.outputHatches.contains(feeder.pos())) continue;
                var line = ProductionLine.feeder(machine.pos, machine.displayName, feeder.pos(), material);
                if (!rules.isLinePermitted(line)) continue;
                run.boundLine = line;
                run.autoFeed = new AutomaticFeed(port, feeder, material, 1 + (bulk.getValue() - 1) / run.stage.batches);
                WorkshopObservations.get().requestStorage(feeder.pos());
                com.gtnhrts.FailureLog.event("自动进料 " + feeder.pos() + " → " + port + " " + material.displayName
                        + " ×" + bulk.getValue());
                return true;
            }
        }
        return false;
    }

    public boolean connected(World world) {
        return GtMachineInspector.autoInputs(world, port, material.isFluid()).contains(feeder);
    }

    public void delivered(int amount, long now) {
        credited += amount;
        inBox += amount;
        highWater = Math.max(highWater, inBox);
        writtenAt = changedAt = now;
        stalled = false;
    }

    void observe(boolean working, int output, long now) {
        if (credited <= 0) return;
        var observations = WorkshopObservations.get();
        observations.watchStorage(feeder.pos());
        var sample = observations.contents(feeder.pos());
        if (working || collected != output) {
            collected = output;
            changedAt = now;
            stalled = false;
        }
        if (sample == null || !sample.complete() || sample.observedMs() <= Math.max(writtenAt, sampledAt)) return;
        long stock = 0;
        for (var item : sample.entries()) if (material.matches(item.key())) stock += item.amount();
        sample((int) Math.min(inBox, stock), sample.observedMs());
    }

    void sample(int amount, long time) {
        if (inBox != amount || sampledAt == 0 || time - sampledAt > 5000) changedAt = time;
        sampledAt = time;
        inBox = amount;
        // 只有现场连续看到余料不动、机器也没有加工进展，才把剩余物品改送机内。
        stalled = inBox > 0 && time - changedAt >= 10000;
    }

    public boolean refill(long now) {
        long low = Math.min(highWater / 4L, Math.max(perBatch * 2L, material.isFluid() ? 0 : 64));
        return !stalled && (inBox <= low || now - Math.max(writtenAt, sampledAt) > 5000);
    }

    public int recover() { return stalled ? inBox : 0; }
    public boolean firstDelivery() { return credited == 0; }

    public void restore(ActiveMachineRun run, int taken) {
        int count = Math.min(credited, taken);
        var remaining = material.isFluid() ? run.remainingFluidsToLoad : run.remainingItemsToLoad;
        remaining.merge(material, count, Integer::sum);
        credited -= count;
        inBox = Math.max(0, inBox - count);
    }
}
