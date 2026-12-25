package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.architect.build.place.PlaceRetryPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure demolition rule engine over an injected host bridge; never breaks blocks itself. */
public final class DemolitionExecutor {
    private final InteractionDemolitionBridge bridge; private final List<Occupancy> occupancy; private final PlaceRetryPolicy retry = new PlaceRetryPolicy();
    private final Map<String,State> memory = new LinkedHashMap<>();
    private static final class State { int attempts; DemolitionReceipt last; boolean everDelivered; State(int a, DemolitionReceipt r, boolean d) { attempts = a; last = r; everDelivered = d; } }
    public DemolitionExecutor(InteractionDemolitionBridge bridge, java.util.Collection<Occupancy> occupancy) { this.bridge = bridge; this.occupancy = occupancy == null ? List.of() : List.copyOf(occupancy); }
    public List<DemolitionReceipt> execute(DemolitionOrder order, List<DemolitionTarget> orderedTargets, BuildWorldView world, ProtectionPolicy protection,
            DemolitionImpactList impact, ToolCapability tool, boolean contentsHandled, boolean usageConfirmed, boolean sourcesReadable,
            boolean atPlayerFeet, boolean liquid, boolean unbreakable, boolean aoeRequested, boolean slotsAvailable,
            int worldDimension, long plannedRevision, long tick, CancelToken cancel, DemolitionReceiptSink sink) {
        Objects.requireNonNull(order); Objects.requireNonNull(orderedTargets); Objects.requireNonNull(world); Objects.requireNonNull(protection); Objects.requireNonNull(impact); Objects.requireNonNull(sink);
        CancelToken token = cancel == null ? CancelToken.none() : cancel; List<DemolitionReceipt> out = new ArrayList<>();
        if (orderedTargets.isEmpty()) return List.of();
        if (!order.confirmed()) { for (DemolitionTarget t : orderedTargets) { DemolitionReceipt r = receipt(order, t, null, DemolitionOutcome.BLOCKED, 1, world.revision(), "RTS-BLD-032", Map.of("reason", "unconfirmed"), tick); sink.accept(r); out.add(r); } return List.copyOf(out); }
        String global = null;
        if (world.revision() != plannedRevision) global = "RTS-BLD-035";
        else if (worldDimension != order.dimension()) global = "RTS-BLD-015";
        else if (impact.blocksUnsafe(contentsHandled, usageConfirmed, sourcesReadable)) global = "RTS-BLD-032";
        if (global != null) {
            DemolitionOutcome outcome = global.equals("RTS-BLD-035") ? DemolitionOutcome.STALE : DemolitionOutcome.BLOCKED;
            for (DemolitionTarget t : orderedTargets) { DemolitionReceipt r = receipt(order, t, null, outcome, 1, world.revision(), global, Map.of("reason", "globalPrecheck"), tick); sink.accept(r); out.add(r); }
            return List.copyOf(out);
        }
        boolean stop = false; String stopCode = "";
        for (int i = 0; i < orderedTargets.size(); i++) {
            DemolitionTarget t = orderedTargets.get(i); String key = key(order, t); State old = memory.get(key);
            if (old != null && old.last != null && isStable(old.last)) { out.add(old.last); continue; }
            int attempt = old == null ? 1 : old.attempts + 1;
            if (stop) { DemolitionReceipt r = receipt(order, t, safeBlock(world, t.pos()), DemolitionOutcome.SKIPPED, attempt, world.revision(), stopCode, Map.of("reason", "stoppedAfterPreviousFailure"), tick); sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r); continue; }
            if (token.isCancelled()) { DemolitionReceipt r = receipt(order, t, null, DemolitionOutcome.SKIPPED, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", "cancelledBefore"), tick); sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r); stop = true; stopCode = "RTS-BLD-032"; continue; }
            boolean member = false; for (DemolitionTarget declared : order.targets()) if (declared.pos().equals(t.pos()) && declared.expected().equals(t.expected())) { member = true; break; }
            if (!member) { DemolitionReceipt r = receipt(order, t, null, DemolitionOutcome.BLOCKED, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", "targetNotInOrder"), tick); sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r); stop = true; stopCode = "RTS-BLD-032"; continue; }
            BlockIdentity actual = safeBlock(world, t.pos());
            boolean wasDelivered = old != null && old.everDelivered;
            if (actual == null && wasDelivered) { DemolitionReceipt r = receipt(order, t, null, DemolitionOutcome.ALREADY_REMOVED, attempt, world.revision(), "", Map.of("reason", "priorDeliveredReadbackEmpty"), tick); sink.accept(remember(key, r, true)); out.add(r); continue; }
            if (actual == null) { DemolitionReceipt r = fail(order, t, null, attempt, world.revision(), "RTS-BLD-019", Map.of("reason", "noPrecedentEmpty"), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = "RTS-BLD-019"; continue; }
            if (!actual.equals(t.expected())) { DemolitionReceipt r = fail(order, t, actual, attempt, world.revision(), "RTS-BLD-019", Map.of("reason", "identityMismatch", "observedBlockId", actual.blockId()), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = "RTS-BLD-019"; continue; }
            if (!world.chunkLoaded(t.pos())) { DemolitionReceipt r = fail(order, t, actual, attempt, world.revision(), "RTS-BLD-016", Map.of("reason", "chunkUnloaded"), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = "RTS-BLD-016"; continue; }
            ProtectionVerdict verdict;
            try { verdict = protection.check(t.pos(), "REMOVE", world.revision()); } catch (RuntimeException unknown) { verdict = null; }
            String blockedBy = null; for (Occupancy o : occupancy) if (o != null && o.pos().equals(t.pos())) blockedBy = "explicitOccupancy";
            if (blockedBy != null) { DemolitionReceipt r = fail(order, t, actual, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", blockedBy), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = "RTS-BLD-032"; continue; }
            if (verdict == null || verdict.decision() != ProtectionDecision.ALLOW) {
                String code = verdict != null && verdict.decision() == ProtectionDecision.DENY ? "RTS-BLD-017" : "RTS-BLD-018";
                DemolitionReceipt r = fail(order, t, actual, attempt, world.revision(), code, Map.of("reason", "protectionNotAllowed"), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = code; continue;
            }
            DemolitionSafetyGate.Check safe = DemolitionSafetyGate.evaluate(t, verdict, tool, atPlayerFeet, liquid, unbreakable, aoeRequested, slotsAvailable);
            if (!safe.ok()) { DemolitionReceipt r = fail(order, t, actual, attempt, world.revision(), safe.code(), Map.of("reason", safe.reason()), tick, old); sink.accept(r); out.add(r); stop = true; stopCode = safe.code(); continue; }
            if (bridge == null || !bridge.supports()) { DemolitionReceipt r = receipt(order, t, actual, DemolitionOutcome.BLOCKED, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", "bridgeUnsupported"), tick); sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r); stop = true; stopCode = "RTS-BLD-032"; continue; }
            DemolitionRequest request = new DemolitionRequest(order, t); InteractionDemolitionBridge.Dispatch d;
            try { d = bridge.submit(request); } catch (RuntimeException failure) { d = new InteractionDemolitionBridge.Dispatch(false, "RTS-BLD-034", Map.of("retryable", "true", "reason", "bridgeThrew")); }
            if (d == null) { DemolitionReceipt r = receipt(order, t, actual, DemolitionOutcome.BLOCKED, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", "nullDispatch"), tick); sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r); stop = true; stopCode = "RTS-BLD-032"; continue; }
            if (d.delivered()) { old = new State(attempt, old == null ? null : old.last, true); }
            InteractionDemolitionBridge.Readback rb = null; try { rb = bridge.readback(request); } catch (RuntimeException failure) { rb = null; }
            DemolitionReceipt r;
            if (d.delivered()) {
                if (rb == null || !rb.available()) r = fail(order, t, actual, attempt, world.revision(), "RTS-BLD-032", Map.of("reason", "readbackUnavailableAfterDelivery"), tick, old);
                else if (rb.observed() == null) r = receipt(order, t, actual, DemolitionOutcome.REMOVED, attempt, world.revision(), "", Map.of("delivered", "true", "readback", "empty"), tick);
                else r = fail(order, t, rb.observed(), attempt, world.revision(), "RTS-BLD-019", Map.of("reason", "readbackStillPresent", "observedBlockId", rb.observed().blockId()), tick, old);
            } else if (rb != null && rb.available() && rb.observed() == null && old != null && old.everDelivered) {
                r = receipt(order, t, actual, DemolitionOutcome.ALREADY_REMOVED, attempt, world.revision(), "", Map.of("reason", "priorDeliveredReadbackEmpty"), tick);
            } else {
                String code = d.code() == null || d.code().isEmpty() ? "RTS-BLD-032" : d.code();
                if (code.equals("RTS-BLD-033") || code.equals("RTS-BLD-021")) r = fail(order, t, actual, attempt, world.revision(), code, d.evidence(), tick, old);
                else r = fail(order, t, actual, attempt, world.revision(), code, d.evidence(), tick, old);
            }
            boolean cancelAfter = token.isCancelled();
            sink.accept(remember(key, r, old != null && old.everDelivered)); out.add(r);
            if (r.outcome() == DemolitionOutcome.FAILED || r.outcome() == DemolitionOutcome.BLOCKED || cancelAfter) { stop = true; stopCode = cancelAfter && r.errorCode().isEmpty() ? "RTS-BLD-032" : r.errorCode(); }
        }
        return List.copyOf(out);
    }
    private DemolitionReceipt fail(DemolitionOrder order, DemolitionTarget t, BlockIdentity obs, int attempt, long rev, String code, Map<String,String> evidence, long tick, State old) {
        PlaceRetryPolicy.Verdict v = retry.afterFailure(attempt, code, evidence);
        Map<String,String> ev = new LinkedHashMap<>(evidence); ev.put("retryDecision", v.decision().name()); ev.put("backoffTicks", Integer.toString(v.delayTicks()));
        if (v.decision() == PlaceRetryPolicy.Decision.EXHAUSTED) { ev.put("exhausted", "true"); ev.remove("retryable"); return rememberReceiptOnly(order, t, obs, DemolitionOutcome.FAILED, attempt, rev, "RTS-BLD-034", ev, tick, old, true); }
        return rememberReceiptOnly(order, t, obs, DemolitionOutcome.FAILED, attempt, rev, code, ev, tick, old, false);
    }
    private DemolitionReceipt rememberReceiptOnly(DemolitionOrder o, DemolitionTarget t, BlockIdentity obs, DemolitionOutcome out, int att, long rev, String code, Map<String,String> ev, long tick, State old, boolean exhausted) {
        DemolitionReceipt r = receipt(o, t, obs, out, att, rev, code, ev, tick);
        // Store retryable receipt so the next tick can retry; permanent failures are stable.
        memory.put(key(o, t), new State(att, r, old != null && old.everDelivered));
        return r;
    }
    private DemolitionReceipt remember(String key, DemolitionReceipt r, boolean delivered) { memory.put(key, new State(r.attempt(), r, delivered)); return r; }
    private static boolean isTransient(DemolitionReceipt r) { return r.outcome() == DemolitionOutcome.FAILED && "true".equals(r.evidence().get("retryable")) && !"true".equals(r.evidence().get("exhausted")); }
    private static boolean isSuccess(DemolitionReceipt r) { return r.outcome() == DemolitionOutcome.REMOVED || r.outcome() == DemolitionOutcome.ALREADY_REMOVED; }
    private static boolean isStable(DemolitionReceipt r) { return isSuccess(r) || (r.outcome() != DemolitionOutcome.FAILED) || !isTransient(r); }
    private static String key(DemolitionOrder o, DemolitionTarget t) { return o.orderId() + "|" + t.pos().x() + "," + t.pos().y() + "," + t.pos().z() + "|" + t.expected(); }
    private static BlockIdentity safeBlock(BuildWorldView world, GridPos pos) { try { return world.blockAt(pos); } catch (RuntimeException unavailable) { return null; } }
    private static DemolitionReceipt receipt(DemolitionOrder o, DemolitionTarget t, BlockIdentity obs, DemolitionOutcome outc, int att, long rev, String code, Map<String,String> ev, long tick) {
        return new DemolitionReceipt(o.orderId(), o.dimension(), t.pos(), t.expected(), obs, outc, code, att, rev, ev, tick);
    }
}
