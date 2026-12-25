package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Human-only approval binding with canonical SHA-256 hashes, expiry and single atomic consume. */
public final class ApprovalService {
    public record Outcome(boolean allowed, String code, ApprovalBinding binding) {}
    private enum Status { PENDING, APPROVED, DENIED, USED, EXPIRED }
    private static final class Record {
        final ApprovalBinding binding; Status status = Status.PENDING;
        Record(ApprovalBinding binding) { this.binding = binding; }
    }
    private final Map<String, Record> records = new LinkedHashMap<>();
    public static String hashCanonical(Map<String, String> values) {
        Objects.requireNonNull(values, "values");
        StringBuilder text = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : new TreeMap<>(values).entrySet()) {
            if (e.getKey() == null || e.getValue() == null) throw new IllegalArgumentException("null canonical field");
            if (!first) text.append(',');
            first = false;
            text.append('"').append(escape(e.getKey())).append("\":\"").append(escape(e.getValue())).append('"');
        }
        return ImportCodec.sha256(text.append('}').toString().getBytes(StandardCharsets.UTF_8));
    }
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
    public static ApprovalBinding bind(String approvalId, ToolCallRequest req, long expiresAtMs) {
        Objects.requireNonNull(req, "req");
        return new ApprovalBinding(approvalId, req.requestId(), req.tool(), req.target(), req.quantity(), req.scope(),
                hashCanonical(req.plan()), hashCanonical(req.args()), req.playerId(), req.sessionId(), expiresAtMs);
    }
    public synchronized boolean createPending(String approvalId, ToolCallRequest req, long expiresAtMs) {
        if (approvalId == null || approvalId.isBlank() || records.containsKey(approvalId) || req == null) return false;
        records.put(approvalId, new Record(bind(approvalId, req, expiresAtMs)));
        return true;
    }
    public synchronized ApprovalBinding binding(String approvalId) {
        Record r = records.get(approvalId);
        return r == null ? null : r.binding;
    }
    /** Only human UI or explicitly token-authenticated approval entry points may call with humanChannel=true. */
    public synchronized Outcome decide(String approvalId, ApprovalDecision decision, boolean humanChannel, long nowMs) {
        Record r = records.get(approvalId);
        if (r == null) return new Outcome(false, "APPROVAL_UNKNOWN", null);
        if (!humanChannel) return new Outcome(false, "APPROVAL_UNAUTHORIZED", r.binding);
        if (r.status == Status.PENDING && nowMs > r.binding.expiresAtMs()) { r.status = Status.EXPIRED; return new Outcome(false, "APPROVAL_EXPIRED", r.binding); }
        if (r.status != Status.PENDING) return new Outcome(false, "APPROVAL_REPLAY", r.binding);
        if (decision == ApprovalDecision.APPROVED) { r.status = Status.APPROVED; return new Outcome(true, "", r.binding); }
        if (decision == ApprovalDecision.DENIED) { r.status = Status.DENIED; return new Outcome(false, "APPROVAL_DENIED", r.binding); }
        return new Outcome(false, "APPROVAL_INVALID", r.binding);
    }
    public synchronized Outcome consume(String approvalId, ToolCallRequest req, long nowMs) {
        Record r = records.get(approvalId);
        if (r == null) return new Outcome(false, "APPROVAL_UNKNOWN", null);
        if (r.status != Status.APPROVED) {
            return new Outcome(false, r.status == Status.PENDING ? "APPROVAL_NOT_GRANTED" : "APPROVAL_REPLAY", r.binding);
        }
        if (nowMs > r.binding.expiresAtMs()) { r.status = Status.EXPIRED; return new Outcome(false, "APPROVAL_EXPIRED", r.binding); }
        ApprovalBinding actual = bind(approvalId, req, r.binding.expiresAtMs());
        if (!actual.equals(r.binding)) return new Outcome(false, "APPROVAL_MISMATCH", r.binding);
        r.status = Status.USED;
        return new Outcome(true, "", r.binding);
    }
}
