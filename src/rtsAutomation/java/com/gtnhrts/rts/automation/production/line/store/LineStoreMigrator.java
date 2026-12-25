package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.automation.production.line.store.LineStoreCodec.Document;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure stepwise schema migration. Current documents pass through unchanged; valid legacy schema 1
 * documents are migrated to schema 2 with revision+1 and identical records/lists. Future, unknown,
 * corrupt-row or invalid documents are rejected so callers preserve the original P009 file.
 */
public final class LineStoreMigrator {
    public record Result(boolean migrated, Document document, List<String> problems) {
        public Result {
            problems = List.copyOf(Objects.requireNonNull(problems, "problems"));
        }

        public boolean accepted() {
            return document != null;
        }
    }

    private LineStoreMigrator() {
    }

    public static Result migrate(String kind, Document legacy) {
        if (!LineStoreCodec.isKnownKind(kind) || legacy == null) {
            return rejected("invalid-document");
        }
        int schema = legacy.schemaVersion();
        if (schema == LineStoreCodec.CURRENT_SCHEMA_VERSION) {
            List<LineBindingValidator.Rejection> invalid = LineBindingValidator.validateDocument(kind, legacy);
            if (!invalid.isEmpty()) return rejectedFrom(invalid);
            return new Result(false, legacy.withoutIssues(), List.of());
        }
        if (schema > LineStoreCodec.CURRENT_SCHEMA_VERSION) {
            return rejected("future-schema");
        }
        if (schema != LineStoreCodec.LEGACY_SCHEMA_VERSION) {
            return rejected("unsupported-schema");
        }
        if (legacy.revision() == Long.MAX_VALUE) {
            return rejected("revision-overflow");
        }
        List<LineBindingValidator.Rejection> invalid = LineBindingValidator.validateDocument(kind, legacy);
        if (!invalid.isEmpty()) return rejectedFrom(invalid);
        Document current = new Document(LineStoreCodec.CURRENT_SCHEMA_VERSION, legacy.revision() + 1L,
                legacy.bindings(), legacy.externalIo(), legacy.passive(), List.of());
        return new Result(true, current, List.of());
    }

    /** Kind-less convenience for already-separated single-dataset documents. */
    public static Result migrate(Document legacy) {
        if (legacy == null) return rejected("invalid-document");
        String kind;
        if (!legacy.bindings().isEmpty()) kind = LineStoreCodec.KIND_BINDINGS;
        else if (!legacy.externalIo().isEmpty()) kind = LineStoreCodec.KIND_EXTERNAL_IO;
        else if (!legacy.passive().isEmpty()) kind = LineStoreCodec.KIND_PASSIVE;
        else kind = LineStoreCodec.KIND_BINDINGS;
        return migrate(kind, legacy);
    }

    private static Result rejected(String problem) {
        return new Result(false, null, List.of(problem));
    }

    private static Result rejectedFrom(List<LineBindingValidator.Rejection> rejections) {
        List<String> problems = new ArrayList<>();
        for (LineBindingValidator.Rejection rejection : rejections) {
            problems.add(rejection.reason() + ":" + rejection.detail());
        }
        return new Result(false, null, problems);
    }
}
