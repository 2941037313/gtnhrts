package com.gtnhrts.rts.automation.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.LineBinding;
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
import java.util.TreeMap;

/** Fresh read-only observation of a line output box/port; unknown is never zero stock. */
public final class LineOutputReader {
    public record Observation(boolean confirmed, long revision, Map<String, Integer> counts,
            Map<String, Integer> remainingCapacity, boolean blockedByInventory, String sourceRef) {
        public Observation {
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            counts = nonNegative(counts, "counts");
            remainingCapacity = nonNegative(remainingCapacity, "remainingCapacity");
            Objects.requireNonNull(sourceRef, "sourceRef");
            if (sourceRef.isBlank()) throw new IllegalArgumentException("sourceRef must not be blank");
        }

        public static Observation unknown(String sourceRef) {
            return new Observation(false, 0L, Map.of(), Map.of(), false,
                    sourceRef == null || sourceRef.isBlank() ? "line.output.reader" : sourceRef);
        }

        public boolean empty() {
            if (!confirmed) return false;
            for (int amount : counts.values()) {
                if (amount != 0) return false;
            }
            return true;
        }
    }

    @FunctionalInterface
    public interface Probe {
        Observation read(String lineId, String bindingId);
    }

    private final Probe probe;

    public LineOutputReader(Probe probe) {
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    public Observation read(LineBinding line, ExternalIoBinding binding) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(binding, "binding");
        if (!line.lineId().equals(binding.lineId())) {
            return Observation.unknown("binding:line-mismatch");
        }
        return read(line.lineId(), binding.bindingId());
    }

    public Observation read(String lineId, String bindingId) {
        if (lineId == null || lineId.isBlank() || bindingId == null || bindingId.isBlank()) {
            return Observation.unknown("line.invalid-ref");
        }
        try {
            Observation observation = probe.read(lineId, bindingId);
            return observation == null ? Observation.unknown("probe:null") : observation;
        } catch (RuntimeException unavailable) {
            return Observation.unknown("probe:unavailable");
        }
    }

    /**
     * C02 snapshot-backed aggregate counts. Remaining box/capacity is supplied explicitly by the
     * binding/caller because StorageSnapshot does not expose empty slots; absent capacity = full.
     */
    public static LineOutputReader forStorage(StorageService storage, StorageRef ref,
            Map<String, Integer> remainingCapacityByKey) {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(ref, "ref");
        Map<String, Integer> capacity = nonNegative(remainingCapacityByKey == null ? Map.of()
                : remainingCapacityByKey, "remainingCapacityByKey");
        return new LineOutputReader((lineId, bindingId) -> {
            StorageSnapshot snapshot;
            try {
                snapshot = storage.snapshot(ref);
            } catch (RuntimeException unavailable) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            if (snapshot == null || (snapshot.confidence() != Confidence.CONFIRMED
                    && snapshot.confidence() != Confidence.OBSERVED)) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            if (snapshot.source() == Source.CACHE || snapshot.source() == Source.INFERRED) {
                return Observation.unknown("storage:" + ref.id().value());
            }
            TreeMap<String, Integer> counts = new TreeMap<>();
            for (StorageEntry entry : snapshot.entries()) {
                if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) {
                    return Observation.unknown("storage:" + ref.id().value());
                }
                if (entry.amount() == 0) continue;
                long sum = (long) counts.getOrDefault(entry.key().canonical(), 0) + entry.amount();
                if (sum > Integer.MAX_VALUE) return Observation.unknown("storage:" + ref.id().value());
                counts.put(entry.key().canonical(), (int) sum);
            }
            return new Observation(true, snapshot.revision(), counts, capacity, false,
                    "storage:" + ref.id().value());
        });
    }

    private static Map<String, Integer> nonNegative(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " key/amount");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
