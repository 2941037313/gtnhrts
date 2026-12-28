package com.gtnhrts.rts.automation.production.lp;

import java.util.Objects;

/** Verifies arrival from three injected real-read deltas; clicks/assumptions never count. */
public final class LpArrivalVerifier {
    public record Observation(long tick, long drawerDrop, long tableRise, long playerRise,
            boolean receiptConfirmed, boolean inventoryFull) {
        public Observation {
            if (tick < 0L || drawerDrop < -1L || tableRise < -1L || playerRise < -1L) throw new IllegalArgumentException("arrival observation");
        }
    }
    public record Verification(boolean accepted, long confirmedDelta, boolean inventoryFull, boolean insufficient, String code) { }
    public Verification verify(Observation observation, long lastProgressTick) {
        Objects.requireNonNull(observation, "observation");
        if (lastProgressTick < 0L) throw new IllegalArgumentException("lastProgressTick");
        boolean insufficient = observation.tick() - lastProgressTick >= 20L;
        if (observation.drawerDrop() < 0L || observation.tableRise() < 0L || observation.playerRise() < 0L)
            return new Verification(false, 0L, observation.inventoryFull(), insufficient, "RTS-RES-017");
        if (!observation.receiptConfirmed()) return new Verification(false, 0L, observation.inventoryFull(), insufficient, "RTS-EXEC-008");
        long confirmed = Math.min(observation.drawerDrop(), Math.max(observation.tableRise(), observation.playerRise()));
        if (confirmed <= 0L) return new Verification(false, 0L, observation.inventoryFull(), insufficient, "RTS-EXEC-009");
        return new Verification(true, confirmed, observation.inventoryFull(), insufficient, observation.inventoryFull() ? "RTS-RES-016" : "RTS-EXEC-009");
    }
}
