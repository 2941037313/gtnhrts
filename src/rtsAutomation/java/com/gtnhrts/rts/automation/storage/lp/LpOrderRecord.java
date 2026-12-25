package com.gtnhrts.rts.automation.storage.lp;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Durable order intent/baseline/confirmed progress only. No live plan, station or inventory
 * details. remaining is always originalCount minus confirmed arrivals; submittedAtTick=-1 means
 * no send evidence exists yet (RECORDED or unsent STALE).
 */
public record LpOrderRecord(
        String orderId,
        String worldKey,
        UUID playerId,
        String itemKey,
        int originalCount,
        int remaining,
        int baselineObserved,
        String tableRef,
        LpOrderPhase phase,
        long createdAtTick,
        long submittedAtTick,
        long lastConfirmedTick,
        String evidenceRef) {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");

    public LpOrderRecord {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(worldKey, "worldKey");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(itemKey, "itemKey");
        Objects.requireNonNull(tableRef, "tableRef");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(evidenceRef, "evidenceRef");
        if (!ID.matcher(orderId).matches()) {
            throw new IllegalArgumentException("invalid orderId");
        }
        if (worldKey.isEmpty() || worldKey.length() > 128 || hasControl(worldKey)) {
            throw new IllegalArgumentException("invalid worldKey");
        }
        if (itemKey.isEmpty() || itemKey.length() > 2048 || hasControl(itemKey)) {
            throw new IllegalArgumentException("invalid itemKey");
        }
        if (originalCount <= 0 || originalCount > 2_000_000_000) {
            throw new IllegalArgumentException("originalCount must be > 0");
        }
        if (remaining < 0 || remaining > originalCount) {
            throw new IllegalArgumentException("remaining out of range");
        }
        if (baselineObserved < 0) {
            throw new IllegalArgumentException("baselineObserved must be >= 0");
        }
        if (tableRef.isEmpty() || tableRef.length() > 256 || hasControl(tableRef)) {
            throw new IllegalArgumentException("invalid tableRef");
        }
        if (createdAtTick < 0 || submittedAtTick < -1 || lastConfirmedTick < 0) {
            throw new IllegalArgumentException("invalid order ticks");
        }
        if (evidenceRef.length() > 256 || hasControl(evidenceRef)) {
            throw new IllegalArgumentException("invalid evidenceRef");
        }
        if (phase == LpOrderPhase.RECORDED && (submittedAtTick != -1L || remaining != originalCount)) {
            throw new IllegalArgumentException("RECORDED must be unsent with full remaining");
        }
        if (phase == LpOrderPhase.FULFILLED && remaining != 0) {
            throw new IllegalArgumentException("FULFILLED requires remaining=0");
        }
        if (phase != LpOrderPhase.RECORDED && phase != LpOrderPhase.STALE && submittedAtTick < 0) {
            throw new IllegalArgumentException("submitted phase requires submittedAtTick >= 0");
        }
        if (phase == LpOrderPhase.PARTIAL && (remaining <= 0 || remaining >= originalCount)) {
            throw new IllegalArgumentException("PARTIAL requires 0 < remaining < originalCount");
        }
    }

    public boolean outstanding() {
        return phase.outstanding();
    }

    public boolean submitted() {
        return submittedAtTick >= 0;
    }

    private static boolean hasControl(String text) {
        return text.chars().anyMatch(c -> c < 0x20 || c == 0x7f);
    }
}
