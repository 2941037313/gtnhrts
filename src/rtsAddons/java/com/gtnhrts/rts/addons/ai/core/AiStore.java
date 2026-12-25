package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.math.BigDecimal;
import java.util.*;

/** Sanitized P009 projection: hashes/opaque refs/state only. Failures never overwrite the last good record. */
public final class AiStore {
    public record StoredRequest(String requestId, String tool, String targetRef, long quantity, String scope,
            String argsHash, String planHash, ToolRequestState state) {}
    public static final String KIND = "ai-state";
    private static final Codec<StoredRequest> CODEC = new Codec<>() {
        @Override public int dataVersion() { return 1; }
        @Override public Json encode(EncodeContext ctx, StoredRequest r) {
            Map<String, Json> f = new LinkedHashMap<>();
            f.put("requestId", new Json.Str(r.requestId())); f.put("tool", new Json.Str(r.tool()));
            f.put("targetRef", new Json.Str(r.targetRef())); f.put("quantity", new Json.Num(BigDecimal.valueOf(r.quantity())));
            f.put("scope", new Json.Str(r.scope())); f.put("argsHash", new Json.Str(r.argsHash()));
            f.put("planHash", new Json.Str(r.planHash())); f.put("state", new Json.Str(r.state().name()));
            return new Json.Obj(f);
        }
        @Override public StoredRequest decode(DecodeContext ctx, Json json) {
            if (!(json instanceof Json.Obj o)) throw new DataCodecException("$", "object required");
            try {
                return new StoredRequest(str(o, "requestId"), str(o, "tool"), str(o, "targetRef"),
                        ((Json.Num) o.fields().get("quantity")).value().longValueExact(), str(o, "scope"),
                        str(o, "argsHash"), str(o, "planHash"), ToolRequestState.valueOf(str(o, "state")));
            } catch (RuntimeException bad) { throw new DataCodecException("$", "invalid stored AI request"); }
        }
        private String str(Json.Obj o, String key) { return ((Json.Str) o.fields().get(key)).value(); }
    };
    private final Map<String, StoredRequest> records = new LinkedHashMap<>();
    private final Map<String, Long> nextVersions = new LinkedHashMap<>();
    private final Set<String> corruptHashes = new LinkedHashSet<>();
    private boolean unavailable;
    private final DataStore store;
    private final ScopeId scope;
    private final DiagnosticSink diagnostics;
    private int diagnosticSeq;

    /** Legacy memory-only projection; integration must use the P009 constructor. */
    public AiStore() { this.store = null; this.scope = null; this.diagnostics = null; }
    public AiStore(DataStore store, ScopeId scope, DiagnosticSink diagnostics) {
        this.store = Objects.requireNonNull(store, "store"); this.scope = Objects.requireNonNull(scope, "scope");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics"); reload();
    }
    private static String hash(String requestId) { return ApprovalService.hashCanonical(Map.of("id", requestId)).substring(0, 32); }
    private static String versionName(String hash, long version) { return "req-" + hash + "-" + String.format("%08d", version); }
    private DataKey key(String requestId, long version) { return new DataKey(scope, DataKey.NO_DIMENSION, KIND, versionName(hash(requestId), version)); }
    public synchronized void reload() {
        records.clear(); nextVersions.clear(); corruptHashes.clear(); unavailable = false;
        if (store == null) return;
        try {
            Map<String, Integer> loadedVersion = new HashMap<>();
            Map<String, Long> maxVersion = new HashMap<>();
            for (DataKey k : store.list(scope, DataKey.NO_DIMENSION, KIND)) {
                if (k == null || !KIND.equals(k.kind()) || k.name() == null || !k.name().matches("req-[0-9a-f]{32}-[0-9]{8}")) continue;
                String name = k.name();
                int split = name.lastIndexOf('-');
                String h = name.substring(4, split);
                long version;
                try { version = Long.parseLong(name.substring(split + 1)); } catch (NumberFormatException bad) { continue; }
                maxVersion.merge(h, version, Math::max);
                try {
                    Optional<StoredRequest> loaded = store.handle(k, CODEC).load();
                    if (loaded.isEmpty() || !hash(loaded.get().requestId()).equals(h)) {
                        corruptHashes.add(h);
                        emit("RTS-AI-002", "rts.ai.core.store.corruptRecordPreserved", name);
                        continue;
                    }
                    int known = loadedVersion.getOrDefault(h, 0);
                    if (version >= known && !corruptHashes.contains(h)) {
                        records.put(loaded.get().requestId(), loaded.get());
                        loadedVersion.put(h, (int) version);
                    }
                } catch (RuntimeException corrupt) {
                    corruptHashes.add(h);
                    emit("RTS-AI-002", "rts.ai.core.store.corruptRecordPreserved", name);
                }
            }
            for (Map.Entry<String, Long> e : maxVersion.entrySet()) nextVersions.put(e.getKey(), e.getValue() + 1);
        } catch (RuntimeException failure) { unavailable = true; emit("RTS-AI-002", "rts.ai.core.store.loadFailed", null); }
    }
    public synchronized boolean save(ToolCallRequest request, ToolRequestState state) {
        Objects.requireNonNull(request, "request"); Objects.requireNonNull(state, "state");
        String requestId = request.requestId();
        if (store == null) { records.put(requestId, project(request, state)); return true; }
        String h = hash(requestId);
        if (unavailable || corruptHashes.contains(h)) { emit("RTS-AI-003", "rts.ai.core.store.corruptRecordPreserved", h); return false; }
        StoredRequest next = project(request, state);
        long version = nextVersions.getOrDefault(h, 1L);
        try {
            StoreHandle<StoredRequest> handle = store.handle(key(requestId, version), CODEC);
            handle.save(next, null);
            records.put(requestId, next); nextVersions.put(h, version + 1L); return true;
        } catch (RuntimeException failure) {
            emit("RTS-AI-001", "rts.ai.core.store.saveFailed", h); return false;
        }
    }
    private static StoredRequest project(ToolCallRequest request, ToolRequestState state) {
        String targetRef = "ref-" + ApprovalService.hashCanonical(Map.of("target", request.target())).substring(0, 24);
        return new StoredRequest(request.requestId(), request.tool(), targetRef, request.quantity(), request.scope(),
                ApprovalService.hashCanonical(request.args()), ApprovalService.hashCanonical(request.plan()), state);
    }
    private void emit(String code, String messageKey, String ref) {
        if (diagnostics == null) return;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("messageKey", messageKey); if (ref != null) fields.put("record", ref);
        try { diagnostics.emit(new DiagnosticEvent(0L, 0L, "ai", code, Severity.ERROR, null, "ai-core", fields, null, null)); }
        catch (RuntimeException ignored) {}
    }
    public synchronized List<StoredRequest> all() { return List.copyOf(records.values()); }
    public synchronized StoredRequest find(String requestId) { return records.get(requestId); }
    public synchronized void clear() { records.clear(); nextVersions.clear(); corruptHashes.clear(); unavailable = false; }
}
