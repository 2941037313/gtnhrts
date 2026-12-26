package com.gtnhrts.rts.automation.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.autocore.production.line.PassiveLineGuard;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Passive-line read-only observation. It never collects, never supplies stock and only emits an
 * explicitly marked DRAIN evidence receipt (readOnly=true;predictable=false;supply=false).
 */
public final class PassiveLineObserver {
    public record Observation(String lineId, String bindingId, boolean readable, long revision,
            Map<String, Integer> observed, boolean predictable, boolean supplyAllowed, String blockerCode,
            Receipt receipt) {
        public Observation {
            Objects.requireNonNull(lineId, "lineId");
            Objects.requireNonNull(bindingId, "bindingId");
            if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
            observed = copy(observed, "observed");
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (predictable || supplyAllowed) {
                throw new IllegalArgumentException("passive observation is never predictable/supply");
            }
            if (readable && receipt == null) throw new IllegalArgumentException("readable observation needs receipt");
        }

        public Map<String, Integer> confirmedStock() {
            return Map.of();
        }
    }

    private final LineOutputReader reader;

    public PassiveLineObserver(LineOutputReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    public Observation observe(PassiveLine line, ExternalIoBinding binding, long tick) {
        Objects.requireNonNull(line, "line");
        Objects.requireNonNull(binding, "binding");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        PassiveLineGuard.Decision guard = PassiveLineGuard.observe(line);
        if (!guard.allowed() || !line.lineId().equals(binding.lineId())) {
            return new Observation(line.lineId(), binding.bindingId(), false, 0L, Map.of(), false, false,
                    PassiveLineGuard.PASSIVE_LINE_EXPECTED, null);
        }
        if (binding.role() != IoRole.PASSIVE_OUTPUT) {
            return new Observation(line.lineId(), binding.bindingId(), false, 0L, Map.of(), false, false,
                    PassiveLineGuard.PASSIVE_LINE_EXPECTED, null);
        }
        LineOutputReader.Observation raw = reader.read(line.lineId(), binding.bindingId());
        if (!raw.confirmed()) {
            return new Observation(line.lineId(), binding.bindingId(), false, raw.revision(), Map.of(), false, false,
                    "RTS-EXEC-015", null);
        }
        TreeMap<String, Integer> filtered = new TreeMap<>();
        long total = 0L;
        for (String key : line.outputKeys()) {
            int amount = raw.counts().getOrDefault(key, 0);
            if (amount > 0) {
                filtered.put(key, amount);
                total += amount;
            }
        }
        if (total > Integer.MAX_VALUE) {
            return new Observation(line.lineId(), binding.bindingId(), false, raw.revision(), Map.of(), false, false,
                    "RTS-EXEC-015", null);
        }
        int observedTotal = (int) total;
        Receipt receipt = new Receipt(line.lineId() + ":PASSIVE:" + binding.bindingId() + ":" + tick,
                ReceiptKind.DRAIN, "passive:" + line.lineId(), observedTotal, observedTotal, ReceiptStatus.CONFIRMED,
                raw.sourceRef(), tick, "readOnly=true;predictable=false;supply=false");
        return new Observation(line.lineId(), binding.bindingId(), true, raw.revision(), filtered, false, false, "",
                receipt);
    }

    private static Map<String, Integer> copy(Map<String, Integer> source, String name) {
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
