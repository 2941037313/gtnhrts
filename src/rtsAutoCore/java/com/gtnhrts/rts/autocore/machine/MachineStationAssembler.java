package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure station assembly from one catalog entry, anchor, reading and observation. */
public final class MachineStationAssembler {

    public record Assembly(Station station, List<PlanDiagnostic> issues) {
        public Assembly {
            Objects.requireNonNull(station, "station");
            issues = MachineDiagnostics.sorted(Objects.requireNonNull(issues, "issues"));
        }
    }

    private MachineStationAssembler() {
    }

    public static Station assemble(MachineCatalogEntry entry, WorldPos anchor,
            MachineReading reading, Observation observation) {
        return assembleChecked(entry, anchor, reading, observation).station();
    }

    public static Assembly assembleChecked(MachineCatalogEntry entry, WorldPos anchor,
            MachineReading reading, Observation observation) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(reading, "reading");
        Objects.requireNonNull(observation, "observation");
        MachineCapabilityResult result = MachineCapabilityResolver.resolve(entry, reading, observation);
        Station station = new Station(stationId(anchor, entry.machineId()), anchor, entry.spec(),
                result.capability(), MachineCapabilityResolver.structureState(entry, reading),
                MachineCapabilityResolver.maintenanceState(entry, reading),
                reading.active() == com.gtnhrts.rts.api.world.TriState.YES, Set.of(), observation);
        return new Assembly(station, result.issues());
    }

    public static StationId stationId(WorldPos anchor, String machineId) {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(machineId, "machineId");
        if (machineId.isEmpty()) {
            throw new IllegalArgumentException("machineId must not be empty");
        }
        return new StationId(machineId + "@" + anchor.dimension() + ":" + anchor.pos().x() + ","
                + anchor.pos().y() + "," + anchor.pos().z());
    }
}
