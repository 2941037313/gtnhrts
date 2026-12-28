package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.StageFlag;
import java.util.*;

/** Pure batch/concurrency bound. Cannot change a PlanStage; overflow or shared feed only reduces waves. */
public final class BatchAllocator {
    public record Wave(int index, int batches, int batchSize) { }
    public record MachineSlice(int index, int batches, int batchSize) { }
    public record Allocation(int batchSize, int totalBatches, int concurrency, int waves, boolean singleFeed,
            int machineCapacity, int maxConcurrentMachines, String code) { }
    public Allocation allocate(PlanStage stage, int batchQuantum, int machineSlotCapacity, int maxConcurrentMachines, boolean sharedInput) {
        Objects.requireNonNull(stage, "stage");
        if (batchQuantum <= 0 || machineSlotCapacity <= 0 || maxConcurrentMachines <= 0)
            return new Allocation(0, stage.batches(), 0, 0, false, 0, 0, "RTS-RES-016");
        int size = Math.min(batchQuantum, machineSlotCapacity);
        int perMachine = Math.max(1, machineSlotCapacity / size);
        if (sharedInput || stage.flags().contains(StageFlag.SHARED_PORT)) {
            int concurrency = 1;
            return new Allocation(size, stage.batches(), concurrency, (stage.batches() + perMachine - 1) / perMachine,
                    sharedInput, perMachine, Math.min(maxConcurrentMachines, 32), "");
        }
        int machinesNeeded = (stage.batches() + perMachine - 1) / perMachine;
        int concurrency = Math.min(Math.min(machinesNeeded, maxConcurrentMachines), 32);
        int waves = (stage.batches() + perMachine * concurrency - 1) / (perMachine * concurrency);
        return new Allocation(size, stage.batches(), concurrency, waves, false, perMachine, Math.min(maxConcurrentMachines, 32), "");
    }
    public List<Wave> waves(PlanStage stage, int batchQuantum, int machineSlotCapacity, int maxConcurrentMachines, boolean sharedInput) {
        Allocation a = allocate(stage, batchQuantum, machineSlotCapacity, maxConcurrentMachines, sharedInput);
        List<Wave> out = new ArrayList<>();
        int remaining = stage.batches(), wave = 0;
        while (remaining > 0 && a.concurrency() > 0) {
            int thisWave = 0;
            for (int m = 0; m < a.concurrency() && remaining > 0; m++) { int n = Math.min(a.machineCapacity(), remaining); out.add(new Wave(wave, n, a.batchSize())); remaining -= n; thisWave += n; }
            if (thisWave == 0) break; wave++;
        }
        return List.copyOf(out);
    }
    /** Concrete same-stage slices for separate MachineRuns; shared input collapses to one slice per wave. */
    public List<MachineSlice> slices(PlanStage stage, int batchQuantum, int machineSlotCapacity, int maxConcurrentMachines, boolean sharedInput) {
        Allocation a = allocate(stage, batchQuantum, machineSlotCapacity, maxConcurrentMachines, sharedInput);
        List<MachineSlice> out = new ArrayList<>();
        if (!a.code().isEmpty() || a.batchSize() <= 0) return List.of();
        int machine = 0, remaining = stage.batches();
        while (remaining > 0) {
            int take = Math.min(a.machineCapacity(), remaining);
            out.add(new MachineSlice(machine++, take, a.batchSize()));
            remaining -= take;
        }
        return List.copyOf(out);
    }
}
