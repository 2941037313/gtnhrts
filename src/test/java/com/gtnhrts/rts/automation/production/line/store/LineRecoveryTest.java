package com.gtnhrts.rts.automation.production.line.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.Entry;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.LiveCheck;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.LiveObservation;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.LiveResult;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.LiveView;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.Report;
import com.gtnhrts.rts.automation.production.line.store.LineRecoveryService.Status;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.LoadState;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class LineRecoveryTest {
    @Test
    void onlyFreshEnabledNonPassiveConfirmedBindingsAreUsableAndQueriesNeverCache(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = LineBindingStoreTest.proxy("line-proxy", 1, true);
        LineBinding box = LineBindingStoreTest.blackBox("line-box", 1, true);
        LineBinding passive = LineBindingStoreTest.passiveBinding("line-passive", 1, List.of("gt:ingot"));
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        assertTrue(f.bindings.upsertBinding(box).isEmpty());
        assertTrue(f.bindings.upsertBinding(passive).isEmpty());
        assertTrue(f.passive.upsert(new PassiveLine("line-passive", "recipe.passive", List.of("gt:ingot"), false)).isEmpty());
        ExternalIoBinding io = LineBindingStoreTest.external("io-in", "line-proxy", IoRole.INPUT, proxy.inPort(),
                Map.of("gt:ingot", 6), 42L);
        assertTrue(f.externalIo.upsert(io, proxy).isEmpty());
        List<LineBinding> storedBefore = f.bindings.all();
        String checksumBefore = f.bindings.checksum();

        WorldSnapshot world = world(100L, 0);
        PortTopology topology = topology(7L);
        AtomicInteger viewCalls = new AtomicInteger();
        AtomicInteger checkCalls = new AtomicInteger();
        Map<String, LiveResult> results = new HashMap<>();
        LiveView view = () -> {
            viewCalls.incrementAndGet();
            return new LiveObservation(world, topology);
        };
        LiveCheck check = (binding, external, w, t) -> {
            checkCalls.incrementAndGet();
            assertEquals(world, w);
            assertEquals(topology, t);
            return results.getOrDefault(binding.lineId(), LiveResult.healthy());
        };
        LineRecoveryService service = new LineRecoveryService(f.bindings, f.externalIo, view, check, f.diagnostics::add);
        Report report = service.recover(f.scope);
        assertEquals(f.scope, report.scope());
        assertEquals(3L, report.storeRevision());
        assertEquals(100L, report.worldRevision());
        assertEquals(7L, report.topologyRevision());
        assertEquals(3, report.entries().size());
        assertEquals(Status.CONFIRMED, report.entry("line-proxy").orElseThrow().status());
        assertTrue(report.entry("line-proxy").orElseThrow().usable());
        assertEquals(Status.CONFIRMED, report.entry("line-box").orElseThrow().status());
        assertTrue(report.entry("line-box").orElseThrow().usable());
        Entry passiveEntry = report.entry("line-passive").orElseThrow();
        assertEquals(Status.STALE, passiveEntry.status(), "passive records never become executable/available supply");
        assertFalse(passiveEntry.usable());
        assertTrue(passiveEntry.reasons().contains("passive_read_only_no_supply"));
        assertEquals(List.of("line-proxy", "line-box"),
                report.confirmedBindings().stream().map(LineBinding::lineId).toList());
        assertEquals(List.of(io), report.confirmedExternalIo());
        assertEquals(1, report.stale().size());
        assertEquals(List.of(io), report.confirmedExternalIo(), "passive baseline never exposed as usable");
        assertEquals(1, viewCalls.get());
        assertEquals(2, checkCalls.get(), "passive record is never sent to an executable live check");
        assertEquals(storedBefore, f.bindings.all());
        assertEquals(checksumBefore, f.bindings.checksum());

        service.snapshot(f.scope);
        service.confirmed(f.scope);
        assertEquals(3, viewCalls.get(), "each read-model/confirmed call obtains a fresh live observation");
        assertEquals(6, checkCalls.get());

        LineBinding disabled = new LineBinding(proxy.lineId(), proxy.name(), proxy.mode(), false, proxy.dimension(),
                proxy.machinePos(), proxy.inPort(), proxy.outPort(), proxy.recipeRef(), proxy.passiveOutputKeys(),
                proxy.version());
        // setEnabled changes only the bit; disabled records remain stored for display.
        assertTrue(f.bindings.setEnabled("line-proxy", false).isEmpty());
        assertEquals(disabled.version(), f.bindings.binding("line-proxy").orElseThrow().version());
        Report disabledReport = service.recover(f.scope);
        Entry disabledEntry = disabledReport.entry("line-proxy").orElseThrow();
        assertFalse(disabledEntry.enabled());
        assertFalse(disabledEntry.usable());
        assertEquals(disabledReport.confirmedBindings().stream().map(LineBinding::lineId).toList(),
                List.of("line-box"));
        assertEquals(3, disabledReport.entries().size(), "disabled record is retained in report/snapshot");
        assertEquals(List.of("line-proxy", "line-box", "line-passive"),
                f.bindings.all().stream().map(LineBinding::lineId).toList());

        assertTrue(f.bindings.setEnabled("line-proxy", true).isEmpty());
        Report reenabled = service.recover(f.scope);
        assertTrue(reenabled.entry("line-proxy").orElseThrow().usable());
        assertEquals(List.of("line-proxy", "line-box"),
                reenabled.confirmedBindings().stream().map(LineBinding::lineId).toList());
        assertEquals(42L, f.externalIo.baseline("io-in").orElseThrow().observedAt(),
                "recovery/enable never rewrites/clears the stored baseline");
        assertEquals(io, f.externalIo.external("io-in").orElseThrow());
    }

    @Test
    void machineTypeDriftIsStaleMissingMachineIsMissingAndOriginalRecordsAreKept(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding a = LineBindingStoreTest.proxy("line-a", 1, true);
        LineBinding b = LineBindingStoreTest.proxy("line-b", 1, true);
        LineBinding c = LineBindingStoreTest.proxy("line-c", 1, true);
        assertTrue(f.bindings.upsertBinding(a).isEmpty());
        assertTrue(f.bindings.upsertBinding(b).isEmpty());
        assertTrue(f.bindings.upsertBinding(c).isEmpty());
        List<LineBinding> stored = f.bindings.all();
        String checksum = f.bindings.checksum();
        long revision = f.bindings.snapshot().revision();
        WorldSnapshot world = world(100L, 0);
        PortTopology topology = topology(7L);
        Map<String, LiveResult> results = new HashMap<>();
        results.put("line-b", new LiveResult(true, true, false, true, true, true, true,
                List.of("machine-type-changed")));
        results.put("line-c", new LiveResult(true, false, false, false, false, false, false,
                List.of("machine-block-absent")));
        LiveView view = () -> new LiveObservation(world, topology);
        LiveCheck check = (binding, external, w, t) -> results.getOrDefault(binding.lineId(), LiveResult.healthy());
        LineRecoveryService service = new LineRecoveryService(f.bindings, f.externalIo, view, check, f.diagnostics::add);
        Report report = service.recover(f.scope);
        assertEquals(Status.CONFIRMED, report.entry("line-a").orElseThrow().status());
        Entry drifted = report.entry("line-b").orElseThrow();
        assertEquals(Status.STALE, drifted.status());
        assertFalse(drifted.usable());
        assertTrue(drifted.reasons().contains("machine_type_drift"));
        assertTrue(drifted.reasons().contains("machine-type-changed"));
        Entry missing = report.entry("line-c").orElseThrow();
        assertEquals(Status.MISSING, missing.status());
        assertTrue(missing.reasons().contains("machine_missing"));
        assertTrue(missing.reasons().contains("machine-block-absent"));
        assertEquals(List.of("line-a"), report.confirmedBindings().stream().map(LineBinding::lineId).toList());
        assertEquals(List.of(drifted), report.stale());
        assertEquals(List.of(missing), report.missing());
        assertEquals(stored, f.bindings.all(), "STALE/MISSING never rewrite original records");
        assertEquals(checksum, f.bindings.checksum());
        assertEquals(revision, f.bindings.snapshot().revision());
        assertTrue(f.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".recovery-stale")
                && "line-b".equals(e.fields().get("lineId"))));
        assertTrue(f.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".recovery-missing")
                && "line-c".equals(e.fields().get("lineId"))));

        // Next recovery uses new live evidence; the store is still byte-for-byte unchanged.
        results.remove("line-b");
        results.put("line-c", new LiveResult(false, false, false, false, false, false, false,
                List.of("no-such-site")));
        Report next = service.recover(f.scope);
        assertEquals(List.of("line-a", "line-b"),
                next.confirmedBindings().stream().map(LineBinding::lineId).toList());
        assertEquals(Status.MISSING, next.entry("line-c").orElseThrow().status());
        assertEquals(stored, f.bindings.all());
        assertEquals(checksum, f.bindings.checksum());
        assertEquals(Status.MISSING, next.entries().stream().filter(e -> e.lineId().equals("line-c")).findFirst()
                .orElseThrow().status());
    }

    @Test
    void unavailableLiveWorldTopologyOrCheckDegradesToStaleWithoutExecutionOrThrow(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = LineBindingStoreTest.proxy("line-a", 1, true);
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        LiveCheck healthy = (binding, external, world, topology) -> LiveResult.healthy();
        LiveView throwing = () -> {
            throw new IllegalStateException("client not in world");
        };
        LineRecoveryService staleView = new LineRecoveryService(f.bindings, f.externalIo, throwing, healthy,
                f.diagnostics::add);
        Report unavailable = staleView.recover(f.scope);
        Entry entry = unavailable.entry("line-a").orElseThrow();
        assertEquals(Status.STALE, entry.status());
        assertTrue(entry.reasons().contains("live_world_unavailable"));
        assertTrue(entry.reasons().contains("live_topology_unavailable"));
        assertTrue(unavailable.confirmedBindings().isEmpty());
        assertEquals(-1L, unavailable.worldRevision());
        assertEquals(-1L, unavailable.topologyRevision());
        assertEquals(proxy, f.bindings.binding("line-a").orElseThrow());

        LiveView topologyMissing = () -> new LiveObservation(world(101L, 0), null);
        LineRecoveryService topoStale = new LineRecoveryService(f.bindings, f.externalIo, topologyMissing, healthy,
                f.diagnostics::add);
        Report noTopology = topoStale.recover(f.scope);
        assertEquals(Status.STALE, noTopology.entry("line-a").orElseThrow().status());
        assertTrue(noTopology.entry("line-a").orElseThrow().reasons().contains("live_topology_unavailable"));
        assertEquals(101L, noTopology.worldRevision());
        assertEquals(-1L, noTopology.topologyRevision());
        assertTrue(noTopology.confirmedBindings().isEmpty());

        LiveView present = () -> new LiveObservation(world(102L, 0), topology(8L));
        LiveCheck throwsCheck = (binding, external, world, topology) -> {
            throw new IllegalStateException("adapter failed");
        };
        Report failedCheck = new LineRecoveryService(f.bindings, f.externalIo, present, throwsCheck,
                f.diagnostics::add).recover(f.scope);
        assertEquals(Status.STALE, failedCheck.entry("line-a").orElseThrow().status());
        assertTrue(failedCheck.entry("line-a").orElseThrow().reasons().contains("live_check_unavailable"));
        assertTrue(failedCheck.confirmedBindings().isEmpty());

        LiveCheck nullCheck = (binding, external, world, topology) -> null;
        Report nullResult = new LineRecoveryService(f.bindings, f.externalIo, present, nullCheck,
                f.diagnostics::add).recover(f.scope);
        assertEquals(Status.STALE, nullResult.entry("line-a").orElseThrow().status());
        assertTrue(nullResult.entry("line-a").orElseThrow().reasons().contains("live_check_unavailable"));

        Report recovered = new LineRecoveryService(f.bindings, f.externalIo, present, healthy, f.diagnostics::add)
                .recover(f.scope);
        assertEquals(Status.CONFIRMED, recovered.entry("line-a").orElseThrow().status());
        assertEquals(List.of(proxy), recovered.confirmedBindings());
        assertEquals(102L, recovered.worldRevision());
        assertEquals(8L, recovered.topologyRevision());
        assertEquals(proxy, f.bindings.binding("line-a").orElseThrow());
    }

    @Test
    void persistedExternalBindingWithWrongRoleOrMissingLineCannotBeConfirmed(@TempDir Path tempDir) {
        LineStoreFixture f = new LineStoreFixture(tempDir);
        LineBinding proxy = LineBindingStoreTest.proxy("line-a", 1, true);
        assertTrue(f.bindings.upsertBinding(proxy).isEmpty());
        ExternalIoBinding badRole = LineBindingStoreTest.external("io-bad", "line-a", IoRole.INPUT, proxy.outPort(),
                Map.of("gt:ingot", 1), 5L);
        ExternalIoBinding orphan = LineBindingStoreTest.external("io-orphan", "line-missing", IoRole.INPUT,
                proxy.inPort(), Map.of(), 0L);
        // Simulate bad persisted rows (public store API would reject them).
        StoreHandle<Document> raw = f.dataStore.handle(ExternalIoStore.key(f.scope), new LineStoreCodec());
        raw.save(Document.current(1L, List.of(), List.of(badRole, orphan), List.of()), null);
        raw.close();
        f.externalIo.reload();
        assertEquals(LoadState.READY, f.externalIo.state());
        assertEquals(List.of(badRole, orphan), f.externalIo.all());

        LiveView view = () -> new LiveObservation(world(100L, 0), topology(7L));
        LineRecoveryService service = new LineRecoveryService(f.bindings, f.externalIo, view,
                (binding, external, w, t) -> LiveResult.healthy(), f.diagnostics::add);
        Report report = service.recover(f.scope);
        Entry entry = report.entry("line-a").orElseThrow();
        assertEquals(Status.STALE, entry.status());
        assertTrue(entry.reasons().contains("external_binding_invalid"));
        assertTrue(report.confirmedBindings().isEmpty());
        assertTrue(report.confirmedExternalIo().isEmpty());
        assertEquals(List.of(badRole), entry.externalIo(), "bad external row for this line is preserved in report");
        assertEquals(List.of(badRole, orphan), f.externalIo.all(), "bad/orphan external rows are never auto-deleted");
        assertTrue(f.diagnostics.stream().anyMatch(e -> e.reasonCode().endsWith(".recovery-missing")
                && "io-orphan".equals(e.fields().get("bindingId"))
                && "external_line_missing".equals(e.fields().get("reasons"))), "orphan external binding diagnosed");
        assertEquals(proxy, f.bindings.binding("line-a").orElseThrow(), "binding itself remains byte-for-byte stored");
        assertNotNull(f.externalIo.snapshot().checksum());
    }

    private static WorldSnapshot world(long revision, int dimension) {
        Observation obs = new Observation(10L, revision, "p069-test", Confidence.OBSERVED);
        WorldPos feet = new WorldPos(dimension, new BlockPos(0, 64, 0));
        PlayerView player = new PlayerView(feet, feet, BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, dimension, 10L, obs, player, List.of(), List.of());
    }

    private static PortTopology topology(long revision) {
        Observation obs = new Observation(10L, revision, "p069-test", Confidence.OBSERVED);
        return new PortTopology("topology-test", revision, List.of(), Map.of(), List.of(), obs);
    }
}
