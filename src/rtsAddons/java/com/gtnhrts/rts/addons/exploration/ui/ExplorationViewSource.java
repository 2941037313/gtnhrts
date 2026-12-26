package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Read-only view port. A future P117/P107 adapter maps SurveyStore snapshots and P029 loaded facts
 * into SourceView; this package never reads world/store storage and never writes survey data.
 */
@FunctionalInterface
public interface ExplorationViewSource {
    Optional<SourceView> read(String viewKey);

    record Probe(int x, int z, boolean loaded) {
    }

    record RadarInput(int centerX, int centerY, int centerZ, int radius, List<Probe> probes) {
        public RadarInput {
            if (radius < 0) throw new IllegalArgumentException("negative radar radius");
            probes = List.copyOf(Objects.requireNonNull(probes, "probes"));
            for (Probe probe : probes) Objects.requireNonNull(probe, "probe");
        }
    }

    record SourceView(String scopeKey, int dimension, long worldRevision, long surveyRevision, long observedAtTick,
            List<Deposit> deposits, List<OreEvidence> evidence, List<ScanResult> scans,
            List<ExplorationRoute> routes, RadarInput radar, ScanPanelView scan, boolean stale,
            String unavailableReason) {
        public SourceView {
            if (scopeKey == null || scopeKey.isBlank()) throw new IllegalArgumentException("scopeKey required");
            if (dimension < 0 || worldRevision < 0 || surveyRevision < 0 || observedAtTick < 0) {
                throw new IllegalArgumentException("negative source revision or dimension");
            }
            deposits = List.copyOf(Objects.requireNonNull(deposits, "deposits"));
            evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
            scans = List.copyOf(Objects.requireNonNull(scans, "scans"));
            routes = List.copyOf(Objects.requireNonNull(routes, "routes"));
            Objects.requireNonNull(radar, "radar");
            Objects.requireNonNull(scan, "scan");
        }
    }
}
