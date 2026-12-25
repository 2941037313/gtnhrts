package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Persists UI-state slices through a UI-owned port. The pure UI module has no storage implementation dependency;
 * P014/P115/main supplies a SliceStore adapter backed by P009 DataStore + UiStateCodec (via
 * UiStateCodec.codec()), and owns the DataKey/scope mapping.
 */
public final class UiStateRepository {
    public record LoadResult(UiStateSnapshot snapshot, boolean present, boolean readOnly, String code) {}
    /** Version token returned by a load and required for compare-and-swap save; null means absent. */
    public record Versioned(UiStateSnapshot snapshot, String versionToken) {
        public Versioned {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(versionToken, "versionToken");
            if (versionToken.isEmpty()) throw new IllegalArgumentException("versionToken must not be empty");
        }
    }
    /** UI-owned persistence port implemented outside the pure UI module (P014/P115/main adapter). */
    public interface SliceStore {
        SliceHandle handle(String name);
    }
    public interface SliceHandle {
        Optional<Versioned> load();
        /** expectedVersion is the token from the last load/save, or null when the key is new. */
        String save(UiStateSnapshot value, String expectedVersion);
        void close();
    }
    /** Adapter-visible failure carrying an underlying stable code such as RTS-DATA-001/005. */
    public static final class StoreFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;
        public StoreFailure(String code) { super(Objects.requireNonNull(code, "code")); this.code = code; }
        public StoreFailure(String code, Throwable cause) { super(Objects.requireNonNull(code, "code"), cause); this.code = code; }
        public String code() { return code; }
    }

    private final SliceStore store;
    private final ScopeId scope;
    private final DiagnosticSink diagnostics;
    private final Map<String, SliceHandle> handles = new HashMap<>();
    private final Map<String, String> versionTokens = new HashMap<>();
    private final Set<String> readOnly = new HashSet<>();

    public UiStateRepository(SliceStore store, ScopeId scope, DiagnosticSink diagnostics) {
        this.store = Objects.requireNonNull(store, "store");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }
    public ScopeId scope() { return scope; }
    public boolean isReadOnly(String name) { return readOnly.contains(name); }

    public LoadResult load(String name) {
        if (!validName(name)) { report("RTS-UI-004", "load", name, null); readOnly.add(String.valueOf(name)); return new LoadResult(null, false, true, "RTS-UI-004"); }
        if (readOnly.contains(name)) return new LoadResult(UiStateCodec.defaultFor(name), false, true, "RTS-UI-004");
        try {
            Optional<Versioned> loaded = handle(name).load();
            if (loaded == null) throw new StoreFailure("RTS-DATA-004");
            if (loaded.isEmpty()) { versionTokens.remove(name); return new LoadResult(UiStateCodec.defaultFor(name), false, false, ""); }
            Versioned value = loaded.get();
            versionTokens.put(name, value.versionToken());
            return new LoadResult(value.snapshot(), true, false, "");
        } catch (Throwable failure) {
            readOnly.add(name);
            report("RTS-UI-004", "load", name, failure instanceof StoreFailure sf ? sf.code() : "RTS-DATA-004");
            return new LoadResult(UiStateCodec.defaultFor(name), false, true, "RTS-UI-004");
        }
    }

    public boolean save(UiStateSnapshot snapshot) {
        Objects.requireNonNull(snapshot);
        String name = snapshot.name();
        if (readOnly.contains(name) || !validName(name)) return false;
        try {
            String next = handle(name).save(snapshot, versionTokens.get(name));
            if (next == null || next.isEmpty()) throw new StoreFailure("RTS-DATA-004");
            versionTokens.put(name, next);
            return true;
        } catch (Throwable failure) {
            report("RTS-UI-004", "save", name, failure instanceof StoreFailure sf ? sf.code() : "RTS-DATA-004");
            return false;
        }
    }

    public void close() {
        for (SliceHandle handle : handles.values()) {
            try { handle.close(); } catch (Throwable ignored) { }
        }
        handles.clear();
    }

    private SliceHandle handle(String name) {
        SliceHandle existing = handles.get(name);
        if (existing != null) return existing;
        SliceHandle created = store.handle(name);
        if (created == null) throw new StoreFailure("RTS-DATA-004");
        handles.put(name, created);
        return created;
    }

    private static boolean validName(String name) { return name != null && ("navigation".equals(name) || name.matches("[a-z0-9][a-z0-9._-]{0,63}")); }

    private void report(String code, String op, String name, String underlying) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("page", String.valueOf(name)); f.put("operation", op); if (underlying != null) f.put("cause", underlying);
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.runtime", code, Severity.ERROR, "ui.state." + op, "ui", f, null, null));
            if (underlying != null) diagnostics.emit(new DiagnosticEvent(0L, 0L, "ui.runtime", underlying, Severity.ERROR, "ui.state." + op, "ui", new LinkedHashMap<>(f), null, null));
        } catch (Throwable ignored) { }
    }
}
