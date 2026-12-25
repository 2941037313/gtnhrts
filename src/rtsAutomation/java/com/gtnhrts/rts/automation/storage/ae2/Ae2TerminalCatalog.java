package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory binding directory from server-confirmed window/grid observations to stable
 * Ae2TerminalIdentity values. The directory is main-thread/single-writer and holds no static
 * state. Binding requires a non-placeholder WindowIdentity (windowId/openSeq/slotCount positive,
 * non-empty layout digest, matching terminal type and position) and a confirmed grid key.
 * bindingSeq is monotonic per storage id: equal sequence with the same terminal is idempotent,
 * lower sequence (old session) or same sequence with a different terminal is rejected as 005.
 */
public final class Ae2TerminalCatalog {

    public record BindResult(Optional<Ae2TerminalIdentity> identity, String diagnosticCode) {

        public BindResult {
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(diagnosticCode, "diagnosticCode");
            if (diagnosticCode.isEmpty() && identity.isEmpty()) {
                throw new IllegalArgumentException("successful binding needs an identity");
            }
            if (!diagnosticCode.isEmpty() && identity.isPresent()) {
                throw new IllegalArgumentException("failed binding cannot expose an identity");
            }
            if (!diagnosticCode.isEmpty() && !Ae2Codes.isAllowedDiagnostic(diagnosticCode)) {
                throw new IllegalArgumentException("unsupported binding diagnostic");
            }
        }

        public boolean success() {
            return diagnosticCode.isEmpty();
        }

        static BindResult bound(Ae2TerminalIdentity identity) {
            return new BindResult(Optional.of(identity), "");
        }

        static BindResult failed(String code) {
            return new BindResult(Optional.empty(), code);
        }
    }

    private final Map<StorageId, Ae2TerminalIdentity> bindings = new HashMap<>();

    /** Validates window + grid + terminal, then binds/renews the stable identity. */
    public BindResult bind(Ae2TerminalRef terminal, Ae2GridKey grid, long bindingSeq, WindowIdentity window) {
        Objects.requireNonNull(terminal, "terminal");
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(window, "window");
        if (!terminal.supported()) {
            return BindResult.failed(Ae2Codes.RTS_RES_003);
        }
        if (window.windowId() <= 0 || window.openSeq() <= 0 || window.slotCount() <= 0
                || window.layoutDigest().isBlank() || window.layoutDigest().length() > 256
                || window.layoutDigest().chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                || !window.target().equals(terminal.pos())
                || !window.containerType().equals(terminal.terminalType())) {
            return BindResult.failed(Ae2Codes.RTS_RES_005);
        }
        if (bindingSeq <= 0) {
            return BindResult.failed(Ae2Codes.RTS_RES_005);
        }
        StorageId storageId = Ae2TerminalIdentity.storageIdFor(grid, terminal.terminalType());
        Ae2TerminalIdentity existing = bindings.get(storageId);
        if (existing != null) {
            if (bindingSeq < existing.bindingSeq()) {
                return BindResult.failed(Ae2Codes.RTS_RES_005);
            }
            if (bindingSeq == existing.bindingSeq()) {
                if (existing.terminal().equals(terminal) && existing.grid().equals(grid)) {
                    return BindResult.bound(existing);
                }
                return BindResult.failed(Ae2Codes.RTS_RES_005);
            }
        }
        Ae2TerminalIdentity identity = new Ae2TerminalIdentity(storageId, grid, terminal, bindingSeq);
        bindings.put(storageId, identity);
        return BindResult.bound(identity);
    }

    public Optional<Ae2TerminalIdentity> find(StorageId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(bindings.get(id));
    }

    public Optional<Ae2TerminalIdentity> identityFor(StorageRef ref) {
        if (ref == null || !Ae2Codes.PROVIDER_ID.equals(ref.providerId())) {
            return Optional.empty();
        }
        return find(ref.id());
    }

    public Map<StorageId, Ae2TerminalIdentity> bindings() {
        return Collections.unmodifiableMap(new HashMap<>(bindings));
    }

    public int size() {
        return bindings.size();
    }

    public boolean invalidate(StorageId id) {
        return id != null && bindings.remove(id) != null;
    }

    public void clear() {
        bindings.clear();
    }
}
