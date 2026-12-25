package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.machine.MachineDiagnostics;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Immutable station scan result carrying its revision, observation, diagnostics and limit flag. */
public record StationSnapshot(
        long worldRevision,
        long tick,
        Observation observation,
        List<Station> stations,
        List<PlanDiagnostic> diagnostics,
        boolean truncated) {

    private static final Comparator<Station> STATION_ORDER = Comparator
            .comparingInt((Station station) -> station.pos().dimension())
            .thenComparingInt(station -> station.pos().pos().x())
            .thenComparingInt(station -> station.pos().pos().y())
            .thenComparingInt(station -> station.pos().pos().z())
            .thenComparing(station -> station.spec().machineId())
            .thenComparing(station -> station.id().value());

    public StationSnapshot {
        if (worldRevision < 0L) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        Objects.requireNonNull(observation, "observation");
        List<Station> stationCopy = new ArrayList<>(Objects.requireNonNull(stations, "stations").size());
        for (Station station : stations) {
            stationCopy.add(Objects.requireNonNull(station, "station"));
        }
        stationCopy.sort(STATION_ORDER);
        stations = Collections.unmodifiableList(stationCopy);
        diagnostics = MachineDiagnostics.sorted(Objects.requireNonNull(diagnostics, "diagnostics"));
    }
}
