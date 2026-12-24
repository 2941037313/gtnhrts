package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Sanitized in-memory projection: only hashes, redacted target/tool metadata and state are retained. */
public final class AiStore {
    public record StoredRequest(String requestId, String tool, String targetRef, long quantity, String scope,
            String argsHash, String planHash, ToolRequestState state) {}
    private final Map<String, StoredRequest> records = new LinkedHashMap<>();
    public synchronized void save(ToolCallRequest request, ToolRequestState state) {
        Objects.requireNonNull(request, "request"); Objects.requireNonNull(state, "state");
        String targetRef = request.target().replaceAll("[^A-Za-z0-9_.:/-]", "_");
        if (targetRef.length() > 64) targetRef = targetRef.substring(0, 64);
        records.put(request.requestId(), new StoredRequest(request.requestId(), request.tool(), targetRef,
                request.quantity(), request.scope(), ApprovalService.hashCanonical(request.args()),
                ApprovalService.hashCanonical(request.plan()), state));
    }
    public synchronized List<StoredRequest> all() { return List.copyOf(records.values()); }
    public synchronized StoredRequest find(String requestId) { return records.get(requestId); }
    public synchronized void clear() { records.clear(); }
}
