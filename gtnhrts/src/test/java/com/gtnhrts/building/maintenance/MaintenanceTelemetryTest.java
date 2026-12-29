package com.gtnhrts.building.maintenance;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S5 P1 纯逻辑测试：快照 / 告警去重 / 观察复制与探测合并 / 身份比较 / 工具快照。 */
class MaintenanceTelemetryTest {
    private static final BlockPos3 POS = new BlockPos3(10, 64, 20);

    private static StationWatch watch(String id, WatchState state) {
        StationWatch w = StationWatch.create("world", 0, POS, "GT_SINGLEBLOCK", "gt.recipe.macerator",
                "Macerator", WatchSource.MANUAL, "", 100L);
        w.id = id;
        w.state = state;
        return w;
    }

    // ------------------------------------------------------------------
    //  Snapshot
    // ------------------------------------------------------------------

    @Test
    void snapshotCountsEveryStateAndCopiesEntries() {
        List<StationWatch> watches = new ArrayList<>();
        watches.add(watch("a", WatchState.HEALTHY));
        watches.add(watch("b", WatchState.NEED_MAINTENANCE));
        watches.add(watch("c", WatchState.UNKNOWN));
        watches.add(watch("d", WatchState.MISSING));
        watches.add(watch("e", WatchState.PAUSED));
        StationWatch disabled = watch("f", WatchState.BLOCKED);
        disabled.enabled = false;
        watches.add(disabled);

        Map<String, WatchEvaluation> evals = new HashMap<>();
        evals.put("b", new WatchEvaluation(WatchState.HEALTHY, WatchState.NEED_MAINTENANCE,
                Collections.singletonList(WatchIssue.MAINTENANCE_REQUIRED), "need", 0, 0, 0, false,
                false, false, true, true));

        MaintenanceSnapshot snap = MaintenanceSnapshot.of("world", 0, watches, evals, 500L);
        assertEquals(6, snap.total);
        assertEquals(5, snap.enabled);
        assertEquals(1, snap.healthy);
        assertEquals(1, snap.unknown);
        assertEquals(3, snap.problem);
        assertEquals(1, snap.count(WatchState.HEALTHY));
        assertEquals(1, snap.count(WatchState.NEED_MAINTENANCE));
        assertEquals(1, snap.count(WatchState.MISSING));
        assertEquals(1, snap.count(WatchState.BLOCKED));
        assertEquals(1, snap.count(WatchState.PAUSED));
        assertEquals(0, snap.count(WatchState.REPAIRING));
        assertEquals(WatchState.values().length, snap.byState.size(),
                "every WatchState is present, including zeros");
        assertEquals(500L, snap.sampledAt);

        MaintenanceSnapshot.Entry b = null;
        for (MaintenanceSnapshot.Entry e : snap.entries) if ("b".equals(e.id)) b = e;
        assertNotNull(b);
        assertEquals(WatchState.NEED_MAINTENANCE, b.state);
        assertEquals(Collections.singletonList("MAINTENANCE_REQUIRED"), b.issueCodes);
        assertEquals("need", b.detail);
        assertEquals(POS, b.pos);
        assertEquals("MANUAL", b.source);

        // Snapshot entries are copies: later mutations of the watch do not leak into the snapshot.
        watches.get(1).state = WatchState.HEALTHY;
        watches.get(1).detail = "changed";
        assertEquals(WatchState.NEED_MAINTENANCE, b.state);
        assertEquals("need", b.detail);
    }

    @Test
    void emptySnapshotIsAllZero() {
        MaintenanceSnapshot snap = MaintenanceSnapshot.empty();
        assertEquals(0, snap.total);
        assertEquals(0, snap.count(WatchState.UNKNOWN));
        assertTrue(snap.entries.isEmpty());
        assertTrue(snap.byState.size() == WatchState.values().length);
    }

    // ------------------------------------------------------------------
    //  Alert dedupe
    // ------------------------------------------------------------------

    private static WatchEvaluation warning(WatchState state, boolean alert) {
        return new WatchEvaluation(WatchState.HEALTHY, state,
                Collections.singletonList(WatchIssue.MAINTENANCE_REQUIRED), "detail", 0L, 0, 0L,
                false, false, false, true, alert);
    }

    @Test
    void sameIssueCodeIsSuppressedUntilCooldownThenAllowed() {
        MaintenancePolicy p = MaintenancePolicy.defaults();
        StationWatch w = new StationWatch();
        w.id = "w";
        w.lastIssueCode = "MAINTENANCE_REQUIRED";
        WatchEvaluation ev = warning(WatchState.NEED_MAINTENANCE, true);

        assertTrue(MaintenanceAlerts.shouldPublish(w, ev, 1_000L, p));
        assertEquals("MAINTENANCE_REQUIRED", w.lastAlertedCode);
        assertEquals(1_000L, w.lastAlertAt);

        assertFalse(MaintenanceAlerts.shouldPublish(w, ev, 1_000L + p.alertCooldownMs - 1L, p));
        assertEquals(1_000L, w.lastAlertAt, "suppressed alert must not move lastAlertAt");

        assertTrue(MaintenanceAlerts.shouldPublish(w, ev, 1_000L + p.alertCooldownMs, p));
        assertEquals(1_000L + p.alertCooldownMs, w.lastAlertAt);
    }

    @Test
    void newIssueCodeAlertsImmediately() {
        MaintenancePolicy p = MaintenancePolicy.defaults();
        StationWatch w = new StationWatch();
        w.id = "w";
        w.lastIssueCode = "MAINTENANCE_REQUIRED";
        WatchEvaluation ev = warning(WatchState.NEED_MAINTENANCE, true);
        assertTrue(MaintenanceAlerts.shouldPublish(w, ev, 1_000L, p));

        w.lastIssueCode = "STRUCTURE_BROKEN";
        assertTrue(MaintenanceAlerts.shouldPublish(w, ev, 2_000L, p));
        assertEquals("STRUCTURE_BROKEN", w.lastAlertedCode);
        assertEquals(2_000L, w.lastAlertAt);
    }

    @Test
    void evaluatedButNotRecommendedAlertDoesNotTouchDedupeState() {
        StationWatch w = new StationWatch();
        w.id = "w";
        w.lastIssueCode = "MAINTENANCE_REQUIRED";
        w.lastAlertedCode = "MAINTENANCE_REQUIRED";
        w.lastAlertAt = 5_000L;
        assertFalse(MaintenanceAlerts.shouldPublish(w, warning(WatchState.HEALTHY, false),
                1_000_000L, MaintenancePolicy.defaults()));
        assertEquals(5_000L, w.lastAlertAt);
        assertEquals("MAINTENANCE_REQUIRED", w.lastAlertedCode);
    }

    // ------------------------------------------------------------------
    //  Observation copy + controller probe merge
    // ------------------------------------------------------------------

    @Test
    void toBuilderCopiesEveryField() {
        MaintenanceObservation o = MaintenanceObservation.builder("t", 42L, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).stationPermitted(true).deviceSupported(true).multiblock(true)
                .controllerSynced(true).controllerErrors(63).maintenanceConfirmed(true)
                .hatchPresent(true).hatchPermitted(true).powerSwitchOn(false)
                .active(true).underpowered(false).powerSuspect(true).hasInputs(true).outputBlocked(false)
                .storedEu(100L).euCapacity(200L)
                .toolboxInInventory(true).ductTapeInInventory(false).malletInInventory(true)
                .toolboxInStorage(false).ductTapeInStorage(true).malletInStorage(false)
                .build();
        MaintenanceObservation copy = o.toBuilder().build();
        assertEquals(o.targetId, copy.targetId);
        assertEquals(o.sampledAt, copy.sampledAt);
        assertEquals(o.presence, copy.presence);
        assertEquals(o.identityMatches, copy.identityMatches);
        assertEquals(o.stationPermitted, copy.stationPermitted);
        assertEquals(o.deviceSupported, copy.deviceSupported);
        assertEquals(o.multiblock, copy.multiblock);
        assertEquals(o.controllerSynced, copy.controllerSynced);
        assertEquals(o.controllerErrors, copy.controllerErrors);
        assertEquals(o.maintenanceConfirmed, copy.maintenanceConfirmed);
        assertEquals(o.hatchPresent, copy.hatchPresent);
        assertEquals(o.hatchPermitted, copy.hatchPermitted);
        assertEquals(o.powerSwitchOn, copy.powerSwitchOn);
        assertEquals(o.active, copy.active);
        assertEquals(o.underpowered, copy.underpowered);
        assertEquals(o.powerSuspect, copy.powerSuspect);
        assertEquals(o.hasInputs, copy.hasInputs);
        assertEquals(o.outputBlocked, copy.outputBlocked);
        assertEquals(o.storedEu, copy.storedEu);
        assertEquals(o.euCapacity, copy.euCapacity);
        assertEquals(o.toolboxInInventory, copy.toolboxInInventory);
        assertEquals(o.ductTapeInInventory, copy.ductTapeInInventory);
        assertEquals(o.malletInInventory, copy.malletInInventory);
        assertEquals(o.toolboxInStorage, copy.toolboxInStorage);
        assertEquals(o.ductTapeInStorage, copy.ductTapeInStorage);
        assertEquals(o.malletInStorage, copy.malletInStorage);
    }

    @Test
    void controllerProbeOverridesOnlyControllerFields() {
        MaintenanceObservation base = MaintenanceObservation.builder("t", 42L,
                        MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).stationPermitted(true).multiblock(true)
                .toolboxInInventory(true)
                .build();
        MaintenanceObservation merged = MaintenanceInspector.withControllerProbe(base, 0, Boolean.TRUE,
                false, true, true);
        assertEquals(Boolean.TRUE, merged.controllerSynced);
        assertEquals(Integer.valueOf(0), merged.controllerErrors);
        assertEquals(Boolean.TRUE, merged.powerSwitchOn);
        assertEquals(Boolean.FALSE, merged.maintenanceConfirmed);
        assertEquals(Boolean.TRUE, merged.hatchPresent);
        assertEquals(Boolean.TRUE, merged.hatchPermitted);
        assertEquals(Boolean.TRUE, merged.identityMatches);
        assertEquals(Boolean.TRUE, merged.toolboxInInventory);
        assertEquals("t", merged.targetId);

        // With errors==0 and powerSwitch on, the merged observation is confirmed healthy.
        assertEquals(WatchState.HEALTHY, MaintenanceRules.classify(merged, MaintenanceRules.evaluate(merged)));

        MaintenanceObservation poweredOff = MaintenanceInspector.withControllerProbe(base, 0, Boolean.FALSE,
                false, true, true);
        List<WatchIssue> issues = MaintenanceRules.evaluate(poweredOff);
        assertTrue(issues.contains(WatchIssue.WORK_DISABLED));
        assertEquals(WatchState.DISABLED, MaintenanceRules.classify(poweredOff, issues));

        // powerSwitch unknown (passive sync only) must never become HEALTHY.
        MaintenanceObservation passive = MaintenanceInspector.withControllerProbe(base, 0, null,
                false, true, true);
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(passive, MaintenanceRules.evaluate(passive)));
    }

    // ------------------------------------------------------------------
    //  Identity
    // ------------------------------------------------------------------

    @Test
    void identityComparisonIsStrictOnTypeMachineMetaAndTier() {
        StationWatch w = StationWatch.create("world", 0, POS, "GT_SINGLEBLOCK", "gt.recipe.macerator",
                "Macerator", WatchSource.MANUAL, "", 0L);
        w.metaTileId = 31001;
        w.tier = 2;
        WorldStation live = WorldStation.gtMachine(POS, "gt.recipe.macerator", "Macerator", 2, 31001, -1);
        assertEquals(Boolean.TRUE, MaintenanceInspector.matchesIdentity(w, live));

        WorldStation otherMachine = WorldStation.gtMachine(POS, "gt.recipe.compressor", "Compressor", 2, 31001, -1);
        assertEquals(Boolean.FALSE, MaintenanceInspector.matchesIdentity(w, otherMachine));

        WorldStation wrongTier = WorldStation.gtMachine(POS, "gt.recipe.macerator", "Macerator", 3, 31001, -1);
        assertEquals(Boolean.FALSE, MaintenanceInspector.matchesIdentity(w, wrongTier));

        WorldStation wrongType = WorldStation.gtMultiblock(POS, "gt.recipe.macerator", "Macerator", 2, 31001,
                0, false, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList());
        assertEquals(Boolean.FALSE, MaintenanceInspector.matchesIdentity(w, wrongType));

        // Unknown expectations (-1) are not compared.
        StationWatch loose = StationWatch.create("world", 0, POS, "GT_SINGLEBLOCK", "gt.recipe.macerator",
                "Macerator", WatchSource.MANUAL, "", 0L);
        loose.metaTileId = -1;
        loose.tier = -1;
        assertEquals(Boolean.TRUE, MaintenanceInspector.matchesIdentity(loose, live));
        assertNull(MaintenanceInspector.matchesIdentity(loose, null));
    }

    // ------------------------------------------------------------------
    //  ToolAvailability
    // ------------------------------------------------------------------

    @Test
    void unknownToolSnapshotIsAllNull() {
        MaintenanceInspector.ToolAvailability t = MaintenanceInspector.ToolAvailability.unknown();
        assertNull(t.toolboxInInventory);
        assertNull(t.ductTapeInInventory);
        assertNull(t.malletInInventory);
        assertNull(t.toolboxInStorage);
        assertNull(t.ductTapeInStorage);
        assertNull(t.malletInStorage);
        assertFalse(t.needsStorageTool());
    }

    @Test
    void storageToolOnlyWhenNotInInventory() {
        MaintenanceInspector.ToolAvailability none = new MaintenanceInspector.ToolAvailability(
                false, false, false, false, false, false);
        assertFalse(none.needsStorageTool());
        MaintenanceInspector.ToolAvailability storage = new MaintenanceInspector.ToolAvailability(
                false, false, false, true, false, false);
        assertTrue(storage.needsStorageTool());
        MaintenanceInspector.ToolAvailability both = new MaintenanceInspector.ToolAvailability(
                false, true, false, false, true, false);
        assertFalse(both.needsStorageTool());
    }
}
