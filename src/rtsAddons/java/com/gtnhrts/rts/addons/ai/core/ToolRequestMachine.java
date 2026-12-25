package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Write-tool requests require bound human approval; read/control skip approval; receipts alone finish EXECUTING. */
public final class ToolRequestMachine {
    public record Transition(boolean accepted, String code, ToolRequestState state) {}
    private static final class Record {
        final ToolCallRequest request; final boolean approvalRequired; final String approvalId;
        ToolRequestState state; boolean cancelRequested;
        Record(ToolCallRequest request, boolean approvalRequired, String approvalId, ToolRequestState state) {
            this.request = request; this.approvalRequired = approvalRequired; this.approvalId = approvalId; this.state = state;
        }
    }
    private final ToolRegistry registry; private final ApprovalService approvals;
    private final AiStore store;
    private final Map<String, Record> records = new LinkedHashMap<>();
    private boolean moduleEnabled = true;
    public ToolRequestMachine(ToolRegistry registry, ApprovalService approvals) {
        this(registry, approvals, null);
    }
    public ToolRequestMachine(ToolRegistry registry, ApprovalService approvals, AiStore store) {
        this.registry = Objects.requireNonNull(registry, "registry"); this.approvals = Objects.requireNonNull(approvals, "approvals");
        this.store = store;
    }
    private void persist(Record r) { if (store != null) store.save(r.request, r.state); }
    public synchronized ToolRequestState request(ToolCallRequest req) { return requestWithApproval(req, null, 0L); }
    public synchronized ToolRequestState requestWithApproval(ToolCallRequest req, String approvalId, long expiresAtMs) {
        Objects.requireNonNull(req, "req");
        if (!moduleEnabled) return ToolRequestState.CANCELLED;
        Record existing = records.get(req.requestId());
        if (existing != null) return existing.state;
        AiToolSpec spec = registry.find(req.tool()).orElseThrow(() -> new IllegalArgumentException("unknown or unauthorized tool"));
        boolean needed = spec.requiresApproval();
        if (needed) {
            if (approvalId == null || !approvals.createPending(approvalId, req, expiresAtMs)) throw new IllegalArgumentException("write tool requires fresh approval binding");
            records.put(req.requestId(), new Record(req, true, approvalId, ToolRequestState.PENDING));
            persist(records.get(req.requestId()));
            return ToolRequestState.PENDING;
        }
        records.put(req.requestId(), new Record(req, false, null, ToolRequestState.APPROVED));
        persist(records.get(req.requestId()));
        return ToolRequestState.APPROVED;
    }
    public synchronized Optional<ToolRequestState> state(String requestId) {
        Record r = records.get(requestId); return r == null ? Optional.empty() : Optional.of(r.state);
    }
    public synchronized Optional<ToolCallRequest> requestOf(String requestId) {
        Record r = records.get(requestId); return r == null ? Optional.empty() : Optional.of(r.request);
    }
    public synchronized Transition decide(String requestId, ApprovalDecision decision, boolean humanChannel, long nowMs) {
        Record r = records.get(requestId);
        if (r == null) return new Transition(false, "REQUEST_UNKNOWN", null);
        if (!r.approvalRequired) return new Transition(false, "APPROVAL_NOT_REQUIRED", r.state);
        if (r.state != ToolRequestState.PENDING) return new Transition(false, "STATE_INVALID", r.state);
        ApprovalService.Outcome outcome = approvals.decide(r.approvalId, decision, humanChannel, nowMs);
        if (!outcome.allowed()) {
            if ("APPROVAL_DENIED".equals(outcome.code())) { r.state = ToolRequestState.DENIED; return new Transition(false, outcome.code(), r.state); }
            return new Transition(false, outcome.code(), r.state);
        }
        r.state = ToolRequestState.APPROVED;
        persist(r);
        return new Transition(true, "", r.state);
    }
    public synchronized Transition beginExecute(String requestId, String approvalId, long nowMs) {
        Record r = records.get(requestId);
        if (r == null) return new Transition(false, "REQUEST_UNKNOWN", null);
        if (r.state != ToolRequestState.APPROVED) return new Transition(false, "STATE_INVALID", r.state);
        if (r.approvalRequired) {
            if (!Objects.equals(r.approvalId, approvalId)) return new Transition(false, "APPROVAL_MISMATCH", r.state);
            ApprovalService.Outcome outcome = approvals.consume(approvalId, r.request, nowMs);
            if (!outcome.allowed()) return new Transition(false, outcome.code(), r.state);
        }
        r.state = ToolRequestState.EXECUTING;
        persist(r);
        return new Transition(true, "", r.state);
    }
    public synchronized Transition complete(String requestId, ToolRequestState terminal, long nowMs) {
        Record r = records.get(requestId);
        if (r == null) return new Transition(false, "REQUEST_UNKNOWN", null);
        if (r.state != ToolRequestState.EXECUTING) return new Transition(false, "LATE_OR_DUPLICATE_RECEIPT_DROPPED", r.state);
        if (terminal != ToolRequestState.SUCCEEDED && terminal != ToolRequestState.FAILED && terminal != ToolRequestState.UNCERTAIN) {
            return new Transition(false, "INVALID_TERMINAL_RECEIPT", r.state);
        }
        r.state = terminal;
        persist(r);
        return new Transition(true, "", r.state);
    }
    synchronized Transition cancelInternal(String requestId, long nowMs) {
        Record r = records.get(requestId);
        if (r == null) return new Transition(false, "REQUEST_UNKNOWN", null);
        if (r.state == ToolRequestState.PENDING || r.state == ToolRequestState.APPROVED) {
            r.state = ToolRequestState.CANCELLED; r.cancelRequested = true;
            persist(r);
            return new Transition(true, "CANCELLED_UNSUBMITTED", r.state);
        }
        if (r.state == ToolRequestState.EXECUTING) {
            r.cancelRequested = true;
            persist(r);
            return new Transition(true, "CANCEL_REQUESTED_EXECUTING", r.state);
        }
        if (r.state == ToolRequestState.CANCELLED) return new Transition(true, "ALREADY_CANCELLED", r.state);
        return new Transition(false, "ALREADY_TERMINAL", r.state);
    }
    synchronized boolean cancelRequested(String requestId) {
        Record r = records.get(requestId); return r != null && r.cancelRequested;
    }
    /** Module disable/unload: unsubmitted requests cancel; submitted ones become UNCERTAIN and are reconciliation-only. */
    public synchronized Map<String, ToolRequestState> setModuleEnabled(boolean enabled) {
        moduleEnabled = enabled;
        if (!enabled) {
            for (Record r : records.values()) {
                if (r.state == ToolRequestState.PENDING || r.state == ToolRequestState.APPROVED) {
                    r.state = ToolRequestState.CANCELLED; r.cancelRequested = true;
                } else if (r.state == ToolRequestState.EXECUTING) {
                    r.state = ToolRequestState.UNCERTAIN;
                }
                persist(r);
            }
        }
        return states();
    }
    public synchronized boolean moduleEnabled() { return moduleEnabled; }
    public synchronized Map<String, ToolRequestState> states() {
        Map<String, ToolRequestState> out = new LinkedHashMap<>();
        for (Record r : records.values()) out.put(r.request.requestId(), r.state);
        return Map.copyOf(out);
    }
}
