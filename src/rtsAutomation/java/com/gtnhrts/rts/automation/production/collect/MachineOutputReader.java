package com.gtnhrts.rts.automation.production.collect;

import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Read-only output-port reader seam. C02 StorageService/fresh WindowSnapshot can back the probe;
 * a missing/unsynchronised read is an explicit unknown observation, never zero stock.
 */
public final class MachineOutputReader {
    public record Observation(boolean confirmed, long revision, Map<String, Integer> outputs,
            boolean blockedByInventory, String sourceRef) {
        public Observation {
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            outputs = counts(outputs, "outputs");
            Objects.requireNonNull(sourceRef, "sourceRef");
            if (sourceRef.isBlank()) throw new IllegalArgumentException("sourceRef must not be blank");
        }

        public static Observation unknown(String sourceRef) {
            return new Observation(false, 0L, Map.of(), false,
                    sourceRef == null || sourceRef.isBlank() ? "output.reader" : sourceRef);
        }

        public boolean empty() {
            if (!confirmed) return false;
            for (int amount : outputs.values()) {
                if (amount != 0) return false;
            }
            return true;
        }
    }

    @FunctionalInterface
    public interface Probe {
        Observation read(String stationId, String runId);
    }

    private final Probe probe;

    public MachineOutputReader(Probe probe) {
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    public Observation read(MachineRun run) {
        Objects.requireNonNull(run, "run");
        try {
            Observation observation = probe.read(run.stationId(), run.runId());
            return observation == null ? Observation.unknown("probe:null") : observation;
        } catch (RuntimeException unavailable) {
            return Observation.unknown("probe:unavailable");
        }
    }

    /** C02-backed read of one explicit output storage; UNKNOWN/ESTIMATED snapshot or entry fails closed. */
    public static MachineOutputReader forStorage(StorageService storage, StorageRef ref) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(ref, "ref");
        return new MachineOutputReader((stationId, runId) -> {
            StorageSnapshot snapshot;
            try {
                snapshot = storage.snapshot(ref);
            } catch (RuntimeException unavailable) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            if (snapshot == null || snapshot.confidence() != Confidence.CONFIRMED
                    && snapshot.confidence() != Confidence.OBSERVED) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            if (snapshot.source() == Source.CACHE || snapshot.source() == Source.INFERRED) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            LinkedHashMap<String, Integer> outputs = new LinkedHashMap<>();
            for (StorageEntry entry : snapshot.entries()) {
                if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) {
                    return Observation.unknown("storage:" + ref.id().value());
                }
                if (entry.amount() == 0) continue;
                if (entry.amount() > Integer.MAX_VALUE) {
                    return Observation.unknown("storage:" + ref.id().value());
                }
                String key = entry.key().canonical();
                long sum = (long) outputs.getOrDefault(key, 0) + entry.amount();
                if (sum > Integer.MAX_VALUE) return Observation.unknown("storage:" + ref.id().value());
                outputs.put(key, (int) sum);
            }
            return new Observation(true, snapshot.revision(), outputs, false, "storage:" + ref.id().value());
        });
    }

    private static Map<String, Integer> counts(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer amount = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || amount < 0) throw new IllegalArgumentException(name + " key/amount");
            if (amount > 0) copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }
}
