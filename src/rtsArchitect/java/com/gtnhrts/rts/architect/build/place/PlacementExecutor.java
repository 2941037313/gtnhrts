package com.gtnhrts.rts.architect.build.place;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure headless placement/replacement/configuration rule engine. Side effects exist only behind
 * the injected InteractionPlacementBridge; this class never touches MC/world/inventory/AE/P036.
 */
public final class PlacementExecutor {
    private static final class State { int attempts; PlacementReceipt last; State(int a, PlacementReceipt r) { attempts = a; last = r; } }
    private final InteractionPlacementBridge bridge; private final List<Occupancy> occupancy; private final PlaceRetryPolicy retry;
    private final Map<String,State> memory = new LinkedHashMap<>();
    public PlacementExecutor(InteractionPlacementBridge bridge, java.util.Collection<Occupancy> occupancy, PlaceRetryPolicy retry) {
        this.bridge = bridge; this.occupancy = occupancy == null ? List.of() : List.copyOf(occupancy); this.retry = Objects.requireNonNull(retry);
    }
    public List<PlacementReceipt> execute(BuildPlan plan, BuildSite site, BuildStep step, BuildWorldView world, ProtectionPolicy protection,
            Map<GridPos,BlockIdentity> baselines, long tick, CancelToken cancel, PlacementReceiptSink sink) {
        Objects.requireNonNull(plan); Objects.requireNonNull(site); Objects.requireNonNull(step); Objects.requireNonNull(world); Objects.requireNonNull(protection); Objects.requireNonNull(tickObject(tick));
        if (tick < 0) throw new IllegalArgumentException("tick");
        CancelToken token = cancel == null ? CancelToken.none() : cancel;
        PlaceTargetRecheck recheck = new PlaceTargetRecheck(plan, site, world, protection, occupancy, baselines == null ? Map.of() : baselines);
        List<PlacementReceipt> result = new ArrayList<>(); List<PlacementRequest> requests = new ArrayList<>(); List<PlacementCell> cells = step.cells();
        // Completed successful cells are never re-dispatched; counterpart P090 may repeat this call safely.
        List<PlacementReceipt> cached = new ArrayList<>(); boolean allSuccessCached = true;
        for (PlacementCell cell : cells) { State s = memory.get(key(plan, step, cell)); if (s != null && s.last != null && isStableTerminal(s.last)) cached.add(s.last); else { cached.add(null); allSuccessCached = false; } }
        if (!cells.isEmpty() && allSuccessCached) return List.copyOf(cached);
        boolean batch = step.atomic(); String unsupported = unsupportedReason(step);
        List<PlaceTargetRecheck.Check> checks = new ArrayList<>(); int attempt = 1;
        for (PlacementCell cell : cells) {
            State old = memory.get(key(plan, step, cell));
            if (old != null && old.last != null && isStableTerminal(old.last)) { checks.add(null); continue; }
            if (old != null) attempt = Math.max(attempt, old.attempts + 1);
            checks.add(unsupported == null ? recheck.check(cell) : new PlaceTargetRecheck.Check(false, "RTS-BLD-032", unsupported, null));
        }
        if (batch && cells.size() > 0) {
            PlacementReceipt firstFail = null;
            for (int i = 0; i < cells.size(); i++) {
                State old = memory.get(key(plan, step, cells.get(i)));
                if (cached.get(i) != null) continue;
                PlaceTargetRecheck.Check c = checks.get(i);
                if (!c.ok()) { firstFail = receipt(plan, step, cells.get(i), PlacementOutcome.BLOCKED, attempt, world.revision(), c.code(), Map.of("reason", c.reason()), tick); break; }
            }
            if (firstFail != null) {
                for (int i = 0; i < cells.size(); i++) {
                    if (cached.get(i) != null) { result.add(cached.get(i)); continue; }
                    PlacementReceipt r = i == indexOfFailure(checks, cached) ? firstFail : receipt(plan, step, cells.get(i), PlacementOutcome.SKIPPED, attempt, world.revision(), firstFail.errorCode(), Map.of("reason", "batchPrecheckFailed"), tick);
                    result.add(remember(plan, step, cells.get(i), r, false)); sink.accept(r);
                }
                return List.copyOf(result);
            }
        }
        // Non-atomic cells each recheck immediately before dispatch; atomic cells already rechecked all.
        for (int i = 0; i < cells.size(); i++) {
            PlacementCell cell = cells.get(i); PlacementRequest request = new PlacementRequest(plan, step, cell, baselines == null ? null : baselines.get(cell.target()));
            if (cached.get(i) != null) { result.add(cached.get(i)); continue; }
            if (token.isCancelled()) { PlacementReceipt r = receipt(plan, step, cell, PlacementOutcome.SKIPPED, Math.max(attempt, attempts(plan, step, cell) + 1), world.revision(), "RTS-BLD-032", Map.of("reason", "cancelledBefore"), tick); result.add(remember(plan, step, cell, r, false)); sink.accept(r); continue; }
            PlaceTargetRecheck.Check c = batch ? checks.get(i) : recheck.check(cell);
            if (!c.ok()) { PlacementReceipt r = receipt(plan, step, cell, PlacementOutcome.BLOCKED, nextAttempt(plan, step, cell), world.revision(), c.code(), Map.of("reason", c.reason()), tick); result.add(remember(plan, step, cell, r, false)); sink.accept(r); continue; }
            // Already expected: zero dispatch and zero material; config-bearing cells require trusted readback.
            if (PlaceBlockMatcher.sameIdentity(c.actual(), PlaceTargetRecheck.expectedAfter(cell)) && (cell.action() == CellAction.PLACE || cell.action() == CellAction.REPLACE || cell.action() == CellAction.CONFIGURE || cell.action() == CellAction.ALREADY_MATCHED || cell.action() == CellAction.KEEP)) {
                PlacementReceipt r = confirmExisting(request, cell, world.revision(), tick); result.add(remember(plan, step, cell, r, true)); sink.accept(r); continue;
            }
            if (bridge == null || !bridge.supports(cell.action())) { PlacementReceipt r = receipt(plan, step, cell, PlacementOutcome.BLOCKED, nextAttempt(plan, step, cell), world.revision(), "RTS-BLD-032", Map.of("reason", "bridgeUnsupported"), tick); result.add(remember(plan, step, cell, r, false)); sink.accept(r); continue; }
            requests.add(request);
        }
        if (batch && !requests.isEmpty()) return executeBatch(plan, step, world, requests, tick, token, sink, result, cells);
        for (int i = cells.size() - 1; i >= 0; i--) { } // retain original cell order below
        // Non-atomic dispatch in plan order; requests were appended in that order while cached/failed cells skipped.
        int requestCursor = 0;
        for (PlacementCell cell : cells) {
            int index = cells.indexOf(cell);
            if (cached.get(index) != null || checks.get(index) != null && !checks.get(index).ok() && !batch) continue;
            PlacementRequest request = new PlacementRequest(plan, step, cell, baselines == null ? null : baselines.get(cell.target()));
            if (!requests.contains(request)) continue;
            if (token.isCancelled()) { PlacementReceipt r = receipt(plan, step, cell, PlacementOutcome.SKIPPED, nextAttempt(plan, step, cell), world.revision(), "RTS-BLD-032", Map.of("reason", "cancelledBefore"), tick); sink.accept(remember(plan, step, cell, r, true)); result.add(r); continue; }
            InteractionPlacementBridge.Dispatch d;
            try { d = bridge.submit(request); } catch (RuntimeException failed) { d = new InteractionPlacementBridge.Dispatch(false, "RTS-BLD-034", Map.of("retryable", "true", "reason", "bridgeThrew")); }
            PlacementReceipt r = afterDispatch(request, cell, d, nextAttempt(plan, step, cell), world.revision(), tick);
            result.add(remember(plan, step, cell, r, true)); sink.accept(r); requestCursor++;
        }
        return List.copyOf(result);
    }
    private List<PlacementReceipt> executeBatch(BuildPlan plan, BuildStep step, BuildWorldView world, List<PlacementRequest> requests, long tick, CancelToken token, PlacementReceiptSink sink, List<PlacementReceipt> result, List<PlacementCell> cells) {
        InteractionPlacementBridge.BatchDispatch batch;
        try { batch = bridge.submitBatch(List.copyOf(requests)); } catch (RuntimeException failed) { batch = new InteractionPlacementBridge.BatchDispatch(false, List.of(), "RTS-BLD-032", Map.of("reason", "batchThrew")); }
        if (batch == null || !batch.batchAvailable()) {
            for (PlacementRequest q : requests) { PlacementReceipt r = receipt(plan, step, q.cell(), PlacementOutcome.BLOCKED, nextAttempt(plan, step, q.cell()), world.revision(), "RTS-BLD-032", Map.of("reason", "batchUnsupported"), tick); sink.accept(remember(plan, step, q.cell(), r, true)); result.add(r); }
            return List.copyOf(result);
        }
        Map<Integer,InteractionPlacementBridge.CellDispatch> byIndex = new LinkedHashMap<>(); int cursor = 0; for (PlacementRequest q : requests) { byIndex.put(cursor++, null); }
        // Bridge indexes are positions in the submitted request list; map them back to original cell indices.
        Map<PlacementRequest,InteractionPlacementBridge.CellDispatch> mapped = new LinkedHashMap<>();
        for (InteractionPlacementBridge.CellDispatch cd : batch.cells()) if (cd != null && cd.index() >= 0 && cd.index() < requests.size()) mapped.put(requests.get(cd.index()), cd);
        for (PlacementRequest q : requests) {
            InteractionPlacementBridge.CellDispatch cd = mapped.get(q);
            PlacementReceipt r;
            if (cd == null) r = receipt(plan, step, q.cell(), PlacementOutcome.BLOCKED, nextAttempt(plan, step, q.cell()), world.revision(), "RTS-BLD-032", Map.of("reason", "batchResultMissing"), tick);
            else {
                InteractionPlacementBridge.Dispatch d = new InteractionPlacementBridge.Dispatch(cd.delivered(), cd.code(), cd.evidence());
                r = afterDispatch(q, q.cell(), d, nextAttempt(plan, step, q.cell()), world.revision(), tick);
            }
            sink.accept(remember(plan, step, q.cell(), r, true)); result.add(r);
        }
        return List.copyOf(result);
    }
    private PlacementReceipt confirmExisting(PlacementRequest request, PlacementCell cell, long revision, long tick) {
        PlacementOutcome ok = cell.action() == CellAction.KEEP ? PlacementOutcome.KEPT : PlacementOutcome.ALREADY_MATCHED;
        if (cell.expectedConfig().isEmpty()) return withBefore(receipt(request.plan(), request.step(), cell, ok, nextAttempt(request.plan(), request.step(), cell), revision, "", Map.of("readback", "identityOnly"), tick), request.expectedBefore());
        InteractionPlacementBridge.Readback rb;
        try { rb = bridge == null ? null : bridge.readback(request); } catch (RuntimeException failed) { rb = null; }
        if (rb == null || !rb.available()) return fail(request, cell, revision, tick, PlacementOutcome.FAILED, "RTS-BLD-032", Map.of("reason", "readbackUnavailable"), false);
        if (!PlaceBlockMatcher.sameIdentity(rb.identity(), PlaceTargetRecheck.expectedAfter(cell))) return fail(request, cell, revision, tick, PlacementOutcome.FAILED, "RTS-BLD-019", Map.of("reason", "readbackIdentityMismatch"), false);
        if (!PlaceBlockMatcher.sameConfig(rb.config(), cell.expectedConfig())) return fail(request, cell, revision, tick, PlacementOutcome.FAILED, "RTS-BLD-019", Map.of("reason", "configMismatch", "diffKeys", PlaceBlockMatcher.configDifferences(rb.config(), cell.expectedConfig()).toString()), false);
        return withBefore(receipt(request.plan(), request.step(), cell, ok, nextAttempt(request.plan(), request.step(), cell), revision, "", Map.of("readback", "matched"), tick), request.expectedBefore());
    }
    private PlacementReceipt afterDispatch(PlacementRequest request, PlacementCell cell, InteractionPlacementBridge.Dispatch d, int attempt, long revision, long tick) {
        if (d == null) return failAttempt(request, cell, attempt, revision, tick, "RTS-BLD-032", Map.of("reason", "nullDispatch"));
        InteractionPlacementBridge.Readback rb = null;
        try { rb = bridge.readback(request); } catch (RuntimeException failed) { rb = null; }
        if (rb != null && rb.available()) {
            FieldDiff diff = diffReadback(rb, cell);
            if (diff.matches) return withBefore(receipt(request.plan(), request.step(), cell, PlacementOutcome.APPLIED, attempt, revision, "", Map.of("readback", "matched", "delivered", Boolean.toString(d.delivered())), tick), request.expectedBefore());
            if (d.delivered()) return failAttempt(request, cell, attempt, revision, tick, "RTS-BLD-019", Map.of("reason", diff.reason, "diffKeys", diff.keys, "delivered", "true"));
        }
        if (d.delivered()) return failAttempt(request, cell, attempt, revision, tick, "RTS-BLD-032", Map.of("reason", "readbackUnavailableAfterDelivery"));
        String code = d.code(); if (code == null || code.isEmpty()) code = "RTS-BLD-032";
        java.util.LinkedHashMap<String,String> ev = new java.util.LinkedHashMap<>(d.evidence()); ev.putIfAbsent("reason", "notDelivered");
        return failAttempt(request, cell, attempt, revision, tick, code, ev);
    }
    private record FieldDiff(boolean matches, String reason, String keys) { }
    private static FieldDiff diffReadback(InteractionPlacementBridge.Readback rb, PlacementCell cell) {
        if (!PlaceBlockMatcher.sameIdentity(rb.identity(), PlaceTargetRecheck.expectedAfter(cell))) return new FieldDiff(false, "readbackIdentityMismatch", "identity");
        if (!PlaceBlockMatcher.sameConfig(rb.config(), cell.expectedConfig())) return new FieldDiff(false, "configMismatch", PlaceBlockMatcher.configDifferences(rb.config(), cell.expectedConfig()).toString());
        return new FieldDiff(true, "", "");
    }
    private PlacementReceipt failAttempt(PlacementRequest request, PlacementCell cell, int attempt, long revision, long tick, String code, Map<String,String> evidence) {
        PlaceRetryPolicy.Verdict v = retry.afterFailure(attempt, code, evidence);
        Map<String,String> ev = new java.util.LinkedHashMap<>(evidence); ev.put("retryDecision", v.decision().name()); ev.put("backoffTicks", Integer.toString(v.delayTicks()));
        if (v.decision() == PlaceRetryPolicy.Decision.EXHAUSTED) { ev.put("exhausted", "true"); ev.remove("retryable"); return withBefore(receipt(request.plan(), request.step(), cell, PlacementOutcome.FAILED, attempt, revision, "RTS-BLD-034", ev, tick), request.expectedBefore()); }
        return withBefore(receipt(request.plan(), request.step(), cell, PlacementOutcome.FAILED, attempt, revision, v.errorCode(), ev, tick), request.expectedBefore());
    }
    private PlacementReceipt fail(PlacementRequest request, PlacementCell cell, long revision, long tick, PlacementOutcome outcome, String code, Map<String,String> evidence, boolean retryable) { return failAttempt(request, cell, nextAttempt(request.plan(), request.step(), cell), revision, tick, code, evidence); }
    private PlacementReceipt receipt(BuildPlan plan, BuildStep step, PlacementCell cell, PlacementOutcome outcome, int attempt, long revision, String code, Map<String,String> evidence, long tick) {
        return new PlacementReceipt(plan.planId(), plan.planHash(), step.index(), cell.target(), cell.copyIndex(), cell.action(), null, PlaceTargetRecheck.expectedAfter(cell), cell.expectedConfig(), outcome, attempt, revision, code, evidence, tick);
    }
    private static PlacementReceipt withBefore(PlacementReceipt r, BlockIdentity before) { return new PlacementReceipt(r.planId(), r.planHash(), r.stepIndex(), r.target(), r.copyIndex(), r.action(), before, r.expectedAfter(), r.expectedConfig(), r.outcome(), r.attempt(), r.observedRevision(), r.errorCode(), r.evidence(), r.atTick()); }
    private PlacementReceipt lastFor(BuildPlan p, BuildStep s, PlacementCell c) { State st = memory.get(key(p,s,c)); return st == null ? null : st.last; }
    private PlacementReceipt remember(BuildPlan p, BuildStep s, PlacementCell c, PlacementReceipt r, boolean replace) { String k = key(p,s,c); State st = memory.get(k); State next = new State(Math.max(r.attempt(), st == null ? 0 : st.attempts), r); memory.put(k, next); return r; }
    private int nextAttempt(BuildPlan p, BuildStep s, PlacementCell c) { PlacementReceipt prev = lastFor(p,s,c); State st = memory.get(key(p,s,c)); if (prev != null && isStableTerminal(prev) && !(isRetryableFailure(prev) && prev.attempt() <= PlaceRetryPolicy.MAX_RETRIES)) return prev.attempt(); return st == null ? 1 : st.attempts + 1; }
    private int attempts(BuildPlan p, BuildStep s, PlacementCell c) { State st = memory.get(key(p,s,c)); return st == null ? 0 : st.attempts; }
    private static boolean isRetryableFailure(PlacementReceipt r) { return r.outcome() == PlacementOutcome.FAILED && "true".equals(r.evidence().get("retryable")) && !"true".equals(r.evidence().get("exhausted")); }
    private static boolean isStableSuccess(PlacementReceipt r) { return r.outcome() == PlacementOutcome.APPLIED || r.outcome() == PlacementOutcome.ALREADY_MATCHED || r.outcome() == PlacementOutcome.KEPT; }
    private static boolean isStableTerminal(PlacementReceipt r) { return isStableSuccess(r) || (r.outcome() == PlacementOutcome.FAILED && !isRetryableFailure(r)); }
    private static String unsupportedReason(BuildStep step) { if (step.kind() == BuildStepKind.PLACE || step.kind() == BuildStepKind.REPLACE || step.kind() == BuildStepKind.CONFIGURE) return null; return step.kind() == BuildStepKind.REMOVE ? "removeOwnedByP092" : "stepKindUnsupported"; }
    private static int indexOfFailure(List<PlaceTargetRecheck.Check> checks, List<PlacementReceipt> cached) { for (int i = 0; i < checks.size(); i++) if (cached.get(i) == null && checks.get(i) != null && !checks.get(i).ok()) return i; return -1; }
    private static String key(BuildPlan p, BuildStep s, PlacementCell c) { return p.planId() + "|" + p.planHash() + "|" + s.index() + "|" + c.target().x() + "," + c.target().y() + "," + c.target().z() + "|" + c.copyIndex(); }
    private static Object tickObject(long tick) { return Long.valueOf(tick); }
}
