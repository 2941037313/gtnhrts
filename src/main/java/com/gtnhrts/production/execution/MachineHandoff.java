package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import java.util.List;

/** A direct machine transfer has no player-inventory leg. Keep it out of both bag counters. */
final class MachineHandoff {
    private final ItemKey product;
    private MachineReading.Source source;
    private long last;
    private int initial = -1, peak;
    private boolean started;

    MachineHandoff(ItemKey product) { this.product = product; }

    void observe(MachineReading.Sample sample, boolean fed) {
        started |= fed;
        if (sample == null || sample.conflict()) return;
        var reading = sample.current();
        if (reading.observedMs() <= last || reading.source() == MachineReading.Source.MTEGUI) return;
        int count = 0;
        for (var row : reading.inputs()) {
            if (product.equals(row.key())) count = StageSupplies.add(count, row.amount());
        }
        // Only the integrated-server snapshot enumerates every input. Missing WAILA fields aren't zeros.
        if (count == 0 && reading.source() != MachineReading.Source.LOCAL) return;
        if (started && source != null && source != reading.source()) return;
        last = reading.observedMs();
        if (!started || initial < 0) {
            initial = peak = count;
            source = reading.source();
        } else {
            // A repeated sample or a fall followed by a refill cannot be counted twice.
            peak = Math.max(peak, count);
        }
    }

    int increase() { return initial < 0 ? 0 : peak - initial; }

    boolean connected(net.minecraft.world.World world, ActiveMachineRun producer) {
        var pos = producer.assignedStation.getTelemetryPos();
        if (!world.blockExists(pos.x, pos.y, pos.z) || !(world.getTileEntity(pos.x, pos.y, pos.z)
                instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity machine)) return false;
        var face = machine.getFrontFacing();
        if (face == null || face == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) return false;
        var ends = com.gtnhrts.world.GtMachineInspector.outlets(world,
                pos.offset(face.offsetX, face.offsetY, face.offsetZ), face, product.isFluid());
        return ends.contains(producer.outputReceiver.getTelemetryPos());
    }

    static PlannedStage consumer(PlannedStage producer, WorldStation receiver, List<PlannedStage> stages,
                                 boolean[] completed) {
        PlannedStage found = null;
        for (var candidate : stages) {
            if (completed[candidate.stageIndex] || !candidate.dependsOn.contains(producer.stageIndex)
                    || !candidate.consumedInputs.containsKey(producer.recipe.primaryOutput)) continue;
            // Dispatch must not lend one delivery to two recipes waiting for the same intermediate.
            if (found != null || candidate.station == null || candidate.station.type != StationType.GT_SINGLEBLOCK
                    || candidate.recipe.kind != RecipeStep.Kind.GT_MACHINE
                    || !candidate.station.pos.equals(receiver.pos) || candidate.station.metaTileId != receiver.metaTileId
                    || candidate.recipe.requiredCircuit >= 0 && candidate.recipe.requiredCircuit != receiver.configuredCircuit
                    || !candidate.requiredTools.isEmpty()) return null;
            for (int dep : candidate.dependsOn)
                if (dep != producer.stageIndex && !completed[dep]) return null;
            found = candidate;
        }
        return found;
    }

    /** Join both ends in one operation. Until then ordinary pickup and resupply stay available. */
    int transfer(ActiveMachineRun producer, ActiveMachineRun receiver) {
        if (!producer.loadedOnce || !producer.everSawActivity || producer.hasRemainingInputsToLoad()
                || producer.interruptedTransfer != null || producer.outputDrainReceipt != null
                || producer.stage.recipe.primaryFluidInCells() || producer.stage.recipe.outputChance < 10000
                || producer.stage.recipe.hasChancedInputs() || producer.checkingOldOutputs
                || !receiver.hasUntouchedInputs() || !producer.stage.recipe.primaryOutput.equals(product)) return 0;
        int need = producer.expectedHarvest() - producer.collectedOutput;
        if (need <= 0 || need > increase() || need > producer.uncollectedFedOutput()
                || need > receiver.stage.consumedInputs.getOrDefault(product, 0)) return 0;
        if (!receiver.manualInput(receiver.assignedStation.pos, product, need, peak)) return 0;
        producer.collectedOutput += need;
        producer.forwardedOutput += need;
        producer.recordMachineProgress();
        receiver.recordMachineProgress();
        return need;
    }
}
