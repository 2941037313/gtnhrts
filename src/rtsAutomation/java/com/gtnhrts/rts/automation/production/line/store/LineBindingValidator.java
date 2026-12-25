package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Neutral C05 record validation and loaded-row sanitization. Only existing RTS-EXEC-013/014/015/016
 * are used; no RTS-BLD code is introduced. Duplicate persisted ids keep the first valid record.
 */
public final class LineBindingValidator {
    public static final String CODE_GENERAL = "RTS-EXEC-014";
    public static final String CODE_IN_FLIGHT = "RTS-EXEC-013";
    public static final String CODE_UNCONFIRMED = "RTS-EXEC-015";
    public static final String CODE_PASSIVE_OUTPUT = "RTS-EXEC-016";

    public record Rejection(String code, String reason, String detail, GridPos at) {
        public Rejection {
            if (!CODE_GENERAL.equals(code) && !CODE_IN_FLIGHT.equals(code)
                    && !CODE_UNCONFIRMED.equals(code) && !CODE_PASSIVE_OUTPUT.equals(code)) {
                throw new IllegalArgumentException("unknown line-store rejection code");
            }
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(detail, "detail");
        }
    }

    public record Accepted<T>(List<T> accepted, List<Rejection> rejected) {
        public Accepted {
            accepted = List.copyOf(accepted);
            rejected = List.copyOf(rejected);
        }

        public boolean hasRejected() {
            return !rejected.isEmpty();
        }
    }

    private LineBindingValidator() {
    }

    public static Rejection rejection(String code, String reason, String detail, GridPos at) {
        return new Rejection(code, reason, detail, at);
    }

    public static Optional<Rejection> validateBinding(LineBinding b) {
        if (b == null) return Optional.of(rejection(CODE_GENERAL, "invalid_binding", "binding-null", null));
        if (b.dimension() < 0) {
            return Optional.of(rejection(CODE_GENERAL, "invalid_dimension", "negative-dimension", b.machinePos()));
        }
        List<String> keys = b.passiveOutputKeys();
        if (b.mode() == LineMode.PASSIVE) {
            if (keys.isEmpty()) {
                return Optional.of(rejection(CODE_GENERAL, "invalid_passive_binding", "passive-keys-empty",
                        b.machinePos()));
            }
            if (!validKeys(keys)) {
                return Optional.of(rejection(CODE_GENERAL, "invalid_passive_binding", "passive-keys-invalid",
                        b.machinePos()));
            }
            // C05 requires non-null positions on every LineBinding; PASSIVE records do not interpret them.
            return Optional.empty();
        }
        if (!keys.isEmpty()) {
            return Optional.of(rejection(CODE_GENERAL, "invalid_binding", "passive-keys-on-nonpassive",
                    b.machinePos()));
        }
        if (b.inPort().equals(b.outPort())) {
            return Optional.of(rejection(CODE_GENERAL, "invalid_binding", "input-output-port-same",
                    b.inPort()));
        }
        if (b.mode() == LineMode.PROXY || b.mode() == LineMode.BLACK_BOX) {
            // C05 supplies non-null machine/ports for all modes. PROXY binds all three; BLACK_BOX only
            // interprets protocol ports (machinePos is retained/preserved for fidelity).
            if (b.recipeRef().isBlank()) {
                return Optional.of(rejection(CODE_GENERAL, "invalid_binding", "blank-recipe", b.machinePos()));
            }
            return Optional.empty();
        }
        return Optional.of(rejection(CODE_GENERAL, "invalid_binding", "unknown-mode", b.machinePos()));
    }

    public static Optional<Rejection> validateExternalShape(ExternalIoBinding io) {
        if (io == null) return Optional.of(rejection(CODE_GENERAL, "invalid_external_io", "external-null", null));
        return Optional.empty();
    }

    public static Optional<Rejection> validateExternal(ExternalIoBinding io, LineBinding line) {
        Optional<Rejection> shape = validateExternalShape(io);
        if (shape.isPresent()) return shape;
        if (line == null) {
            return Optional.of(rejection(CODE_GENERAL, "external_line_missing", "line-not-found", io.portPos()));
        }
        if (!io.lineId().equals(line.lineId())) {
            return Optional.of(rejection(CODE_GENERAL, "external_line_mismatch", "line-id-mismatch", io.portPos()));
        }
        switch (io.role()) {
            case INPUT -> {
                if (line.mode() == LineMode.PASSIVE) {
                    return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "passive-line-no-input", io.portPos()));
                }
                if (!io.portPos().equals(line.inPort())) {
                    return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "input-port-position-mismatch",
                            io.portPos()));
                }
            }
            case OUTPUT -> {
                if (line.mode() == LineMode.PASSIVE) {
                    return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "passive-line-no-normal-output",
                            io.portPos()));
                }
                if (!io.portPos().equals(line.outPort())) {
                    return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "output-port-position-mismatch",
                            io.portPos()));
                }
            }
            case PASSIVE_OUTPUT -> {
                if (line.mode() != LineMode.PASSIVE) {
                    return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "passive-output-requires-passive",
                            io.portPos()));
                }
                if (!io.portPos().equals(line.outPort())) {
                    return Optional.of(rejection(CODE_PASSIVE_OUTPUT, "role_mismatch",
                            "passive-output-port-position-mismatch", io.portPos()));
                }
            }
            default -> {
                return Optional.of(rejection(CODE_GENERAL, "role_mismatch", "unknown-role", io.portPos()));
            }
        }
        return Optional.empty();
    }

    public static Optional<Rejection> validatePassive(PassiveLine p) {
        if (p == null) {
            return Optional.of(rejection(CODE_PASSIVE_OUTPUT, "invalid_passive", "passive-null", null));
        }
        if (p.predictable()) {
            return Optional.of(rejection(CODE_PASSIVE_OUTPUT, "invalid_passive", "predictable-must-be-false", null));
        }
        if (p.outputKeys().isEmpty()) {
            return Optional.of(rejection(CODE_PASSIVE_OUTPUT, "invalid_passive", "passive-output-keys-empty", null));
        }
        if (!validKeys(p.outputKeys())) {
            return Optional.of(rejection(CODE_GENERAL, "invalid_passive", "passive-output-keys-invalid", null));
        }
        return Optional.empty();
    }

    private static boolean validKeys(List<String> keys) {
        Set<String> seen = new HashSet<>();
        for (String key : keys) {
            if (key == null || key.isBlank() || !seen.add(key)) return false;
        }
        return true;
    }

    public static Accepted<LineBinding> validateBindings(List<LineBinding> rows) {
        List<LineBinding> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (LineBinding b : rows) {
            if (b != null && !ids.add(b.lineId())) {
                rejected.add(rejection(CODE_GENERAL, "duplicate_line_id", "line-id:" + safe(b.lineId()),
                        b.machinePos()));
                continue;
            }
            Optional<Rejection> invalid = validateBinding(b);
            if (invalid.isPresent()) rejected.add(invalid.get());
            else accepted.add(b);
        }
        return new Accepted<>(accepted, rejected);
    }

    public static Accepted<ExternalIoBinding> validateExternalShapes(List<ExternalIoBinding> rows) {
        List<ExternalIoBinding> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (ExternalIoBinding io : rows) {
            if (io != null && !ids.add(io.bindingId())) {
                rejected.add(rejection(CODE_GENERAL, "duplicate_binding_id", "external-binding-id",
                        io.portPos()));
                continue;
            }
            Optional<Rejection> invalid = validateExternalShape(io);
            if (invalid.isPresent()) rejected.add(invalid.get());
            else accepted.add(io);
        }
        return new Accepted<>(accepted, rejected);
    }

    public static Accepted<ExternalIoBinding> validateExternalIos(List<ExternalIoBinding> rows,
            Map<String, LineBinding> lines) {
        List<ExternalIoBinding> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (ExternalIoBinding io : rows) {
            if (io != null && !ids.add(io.bindingId())) {
                rejected.add(rejection(CODE_GENERAL, "duplicate_binding_id", "external-binding-id",
                        io == null ? null : io.portPos()));
                continue;
            }
            Optional<Rejection> invalid = validateExternal(io, io == null ? null : lines.get(io.lineId()));
            if (invalid.isPresent()) rejected.add(invalid.get());
            else accepted.add(io);
        }
        return new Accepted<>(accepted, rejected);
    }

    public static Accepted<PassiveLine> validatePassives(List<PassiveLine> rows) {
        List<PassiveLine> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (PassiveLine p : rows) {
            if (p != null && !ids.add(p.lineId())) {
                rejected.add(rejection(CODE_GENERAL, "duplicate_passive_id", "passive-line-id", null));
                continue;
            }
            Optional<Rejection> invalid = validatePassive(p);
            if (invalid.isPresent()) rejected.add(invalid.get());
            else accepted.add(p);
        }
        return new Accepted<>(accepted, rejected);
    }

    public static List<Rejection> validateDocument(String kind, Document doc) {
        Objects.requireNonNull(kind, "kind");
        if (doc == null) return List.of(rejection(CODE_GENERAL, "invalid_document", "document-null", null));
        List<Rejection> rejected = new ArrayList<>();
        if (!LineStoreCodec.isKnownKind(kind)
                || !LineStoreCodec.KIND_BINDINGS.equals(kind) && !doc.bindings().isEmpty()
                || !LineStoreCodec.KIND_EXTERNAL_IO.equals(kind) && !doc.externalIo().isEmpty()
                || !LineStoreCodec.KIND_PASSIVE.equals(kind) && !doc.passive().isEmpty()) {
            rejected.add(rejection(CODE_GENERAL, "invalid_document", "wrong-dataset-kind", null));
            return List.copyOf(rejected);
        }
        for (String issue : doc.issues()) {
            rejected.add(rejection(CODE_GENERAL, "invalid_row", issue, null));
        }
        switch (kind) {
            case LineStoreCodec.KIND_BINDINGS -> rejected.addAll(validateBindings(doc.bindings()).rejected());
            case LineStoreCodec.KIND_EXTERNAL_IO ->
                    rejected.addAll(validateExternalShapes(doc.externalIo()).rejected());
            case LineStoreCodec.KIND_PASSIVE -> rejected.addAll(validatePassives(doc.passive()).rejected());
            default -> {
            }
        }
        return List.copyOf(rejected);
    }

    private static String safe(String value) {
        return value == null ? "null" : value.replaceAll("[^a-zA-Z0-9_.-]", "_");
    }
}
