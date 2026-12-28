package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.model.BeeCatalog;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Per-driver instance state only; never persisted as a task state and never shared/static.
 * All fields are bounded counters, observed model references or the one in-flight neutral action.
 */
public final class BeeRunState {
    public enum Phase { NEW, ACTIVE, WAITING, PLACED_PRINCESS, PAUSED, RECOVERED, CANCELLED, COMPLETE, FAILED }

    final BeeDriverParams params;
    final String runKey;
    Phase phase = Phase.NEW;
    int rounds, replans, collected;
    long totalWaitedTicks, waitStartedTick = -1L, wakeAtTick = -1L;
    BeePlanCursor cursor;
    List<BeeHiveInspector.HiveInspection> inspections = List.of();
    BeeStock lastStock = BeeStock.empty();
    BeeCatalog lastCatalog;
    Map<String, BeeHiveModel> lastModels = Map.of();
    BeeUnit pendingPrincess, pendingDrone;
    String pendingHiveId = "";
    String lastCode = "";
    long lastTick;

    public BeeRunState(BeeDriverParams params, String runKey) {
        this.params = Objects.requireNonNull(params, "params");
        this.runKey = Objects.requireNonNull(runKey, "runKey");
    }

    public BeeDriverParams params() { return params; }
    public String runKey() { return runKey; }
    public Phase phase() { return phase; }
    public int rounds() { return rounds; }
    public int replans() { return replans; }
    public int collected() { return collected; }
    public long totalWaitedTicks() { return totalWaitedTicks; }
    public BeePlanCursor cursor() { return cursor; }
    public List<BeeHiveInspector.HiveInspection> inspections() { return inspections; }
    public String lastCode() { return lastCode; }
    public long lastTick() { return lastTick; }
    public boolean waiting() { return phase == Phase.WAITING; }
    public long wakeAtTick() { return wakeAtTick; }
    public BeeUnit pendingPrincess() { return pendingPrincess; }
    public BeeUnit pendingDrone() { return pendingDrone; }
    public String pendingHiveId() { return pendingHiveId; }
}
