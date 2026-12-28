package com.gtnhrts.rts.autocore.production.queue;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Strict schema/serialization for payload queue.v1; bad rows become issues for sanitizer. */
public final class QueuePersistenceModel {

    public static final String SCHEMA_VERSION = "queue.v1";
    public static final String MISSING_QUEUE_ID = "__queue_id_missing__";

    private static final Set<String> TOP_FIELDS = Set.of("schemaVersion", "queueId", "scope",
            "selectedEntryId", "running", "paused", "revision", "entries");
    private static final Set<String> ENTRY_FIELDS = Set.of("entryId", "targetKey", "displayKey",
            "count", "tags", "manualTree", "pins", "confirmedDone", "state", "orderIndex");

    private QueuePersistenceModel() {
    }

    public static final class QueueDecodeException extends IllegalArgumentException {
        private final String reason;

        public QueueDecodeException(String reason) {
            super("RTS-EXEC-025 " + reason);
            this.reason = Objects.requireNonNull(reason, "reason");
        }

        public String reason() {
            return reason;
        }
    }

    public record Stored(ProductionQueue queue, List<String> issues) {
        public Stored {
            Objects.requireNonNull(queue, "queue");
            Objects.requireNonNull(issues, "issues");
            issues = List.copyOf(issues);
        }
    }

    public static Json.Obj encode(ProductionQueue queue) {
        Objects.requireNonNull(queue, "queue");
        LinkedHashMap<String, Json> fields = new LinkedHashMap<>();
        fields.put("schemaVersion", new Json.Str(SCHEMA_VERSION));
        fields.put("queueId", new Json.Str(queue.queueId()));
        fields.put("scope", new Json.Str(queue.scope().toString()));
        fields.put("selectedEntryId", queue.selectedEntryId() == null ? new Json.Nil()
                : new Json.Str(queue.selectedEntryId()));
        fields.put("running", new Json.Bool(queue.running()));
        fields.put("paused", new Json.Bool(queue.paused()));
        fields.put("revision", new Json.Num(BigDecimal.valueOf(queue.revision())));
        List<Json> rows = new ArrayList<>();
        for (QueueEntry entry : queue.entries()) {
            rows.add(encodeEntry(entry));
        }
        fields.put("entries", new Json.Arr(rows));
        return new Json.Obj(fields);
    }

    private static Json.Obj encodeEntry(QueueEntry entry) {
        LinkedHashMap<String, Json> row = new LinkedHashMap<>();
        row.put("entryId", new Json.Str(entry.entryId()));
        row.put("targetKey", new Json.Str(entry.targetKey()));
        row.put("displayKey", new Json.Str(entry.displayKey()));
        row.put("count", new Json.Num(BigDecimal.valueOf(entry.count())));
        List<Json> tags = new ArrayList<>();
        for (String tag : entry.tags()) {
            tags.add(new Json.Str(tag));
        }
        row.put("tags", new Json.Arr(tags));
        row.put("manualTree", new Json.Bool(entry.manualTree()));
        LinkedHashMap<String, Json> pins = new LinkedHashMap<>();
        TreeMap<String, String> ordered = new TreeMap<>(entry.pins());
        for (Map.Entry<String, String> pin : ordered.entrySet()) {
            pins.put(pin.getKey(), new Json.Str(pin.getValue()));
        }
        row.put("pins", new Json.Obj(pins));
        row.put("confirmedDone", new Json.Num(BigDecimal.valueOf(entry.confirmedDone())));
        row.put("state", new Json.Str(entry.state().name()));
        row.put("orderIndex", new Json.Num(BigDecimal.valueOf(entry.orderIndex())));
        return new Json.Obj(row);
    }

    public static Stored decode(Json json, ScopeId expectedScope) {
        Objects.requireNonNull(expectedScope, "expectedScope");
        if (!(json instanceof Json.Obj root) || !root.fields().keySet().equals(TOP_FIELDS)) {
            throw new QueueDecodeException("invalid_fields");
        }
        Map<String, Json> fields = root.fields();
        String schema = string(fields.get("schemaVersion"), "schemaVersion");
        if (!SCHEMA_VERSION.equals(schema)) {
            throw new QueueDecodeException("unsupported_schema");
        }
        String scope = string(fields.get("scope"), "scope");
        if (!scope.equals(expectedScope.toString())) {
            throw new QueueDecodeException("scope_mismatch");
        }
        List<String> issues = new ArrayList<>();
        String queueId = string(fields.get("queueId"), "queueId");
        if (queueId.isBlank()) {
            queueId = MISSING_QUEUE_ID;
            issues.add("missing_queue_id");
        }
        Json selectedJson = fields.get("selectedEntryId");
        String selected;
        if (selectedJson instanceof Json.Nil) {
            selected = null;
        } else if (selectedJson instanceof Json.Str str) {
            selected = str.value().isBlank() ? null : str.value();
            if (str.value().isBlank()) {
                issues.add("invalid_selected");
            }
        } else {
            throw new QueueDecodeException("invalid_selected");
        }
        boolean running = bool(fields.get("running"), "running");
        boolean paused = bool(fields.get("paused"), "paused");
        long revision = longNumber(fields.get("revision"), "revision", 0L);
        if (!(fields.get("entries") instanceof Json.Arr arr)) {
            throw new QueueDecodeException("invalid_entries");
        }
        List<QueueEntry> entries = new ArrayList<>();
        for (int index = 0; index < arr.items().size(); index++) {
            QueueEntry entry = decodeRow(arr.items().get(index), index, issues);
            if (entry != null) {
                entries.add(entry);
            }
        }
        ProductionQueue raw = new ProductionQueue(queueId, expectedScope, selected, entries, running,
                paused, revision);
        return new Stored(raw, issues);
    }

    private static QueueEntry decodeRow(Json json, int rowIndex, List<String> issues) {
        if (!(json instanceof Json.Obj obj) || !obj.fields().keySet().equals(ENTRY_FIELDS)) {
            issues.add("bad_row:" + rowIndex);
            return null;
        }
        Map<String, Json> fields = obj.fields();
        try {
            String entryId = string(fields.get("entryId"), "entryId");
            String targetKey = string(fields.get("targetKey"), "targetKey");
            String displayKey = string(fields.get("displayKey"), "displayKey");
            int count = intNumber(fields.get("count"), "count");
            if (entryId.isBlank() || targetKey.isBlank() || displayKey.isBlank() || count <= 0) {
                throw new QueueDecodeException("invalid_value");
            }
            if (!(fields.get("tags") instanceof Json.Arr tagsJson)) {
                throw new QueueDecodeException("invalid_tags");
            }
            List<String> tags = new ArrayList<>();
            for (Json tag : tagsJson.items()) {
                if (!(tag instanceof Json.Str str) || str.value().isBlank()) {
                    throw new QueueDecodeException("invalid_tag");
                }
                tags.add(str.value());
            }
            boolean manual = bool(fields.get("manualTree"), "manualTree");
            if (!(fields.get("pins") instanceof Json.Obj pinsJson)) {
                throw new QueueDecodeException("invalid_pins");
            }
            LinkedHashMap<String, String> pins = new LinkedHashMap<>();
            TreeMap<String, String> ordered = new TreeMap<>();
            for (Map.Entry<String, Json> pin : pinsJson.fields().entrySet()) {
                if (pin.getKey().isBlank() || !(pin.getValue() instanceof Json.Str str)
                        || str.value().isBlank()) {
                    throw new QueueDecodeException("invalid_pin");
                }
                ordered.put(pin.getKey(), str.value());
            }
            pins.putAll(ordered);
            int confirmedDone = intNumber(fields.get("confirmedDone"), "confirmedDone");
            if (confirmedDone < 0) {
                confirmedDone = 0;
                issues.add("negative_confirmed_done:" + rowIndex);
            }
            QueueEntryState state = QueueEntryState.valueOf(
                    string(fields.get("state"), "state"));
            int orderIndex = intNumber(fields.get("orderIndex"), "orderIndex");
            if (orderIndex < 0) {
                throw new QueueDecodeException("invalid_order_index");
            }
            return new QueueEntry(entryId, targetKey, displayKey, count, tags, manual,
                    Collections.unmodifiableMap(pins), confirmedDone, state, orderIndex);
        } catch (RuntimeException invalid) {
            issues.add("bad_row:" + rowIndex);
            return null;
        }
    }

    private static String string(Json json, String field) {
        if (!(json instanceof Json.Str str)) {
            throw new QueueDecodeException("invalid_" + field);
        }
        return str.value();
    }

    private static boolean bool(Json json, String field) {
        if (!(json instanceof Json.Bool bool)) {
            throw new QueueDecodeException("invalid_" + field);
        }
        return bool.value();
    }

    private static int intNumber(Json json, String field) {
        if (!(json instanceof Json.Num num)) {
            throw new QueueDecodeException("invalid_" + field);
        }
        try {
            return num.value().intValueExact();
        } catch (ArithmeticException invalid) {
            throw new QueueDecodeException("invalid_" + field);
        }
    }

    private static long longNumber(Json json, String field, long minimum) {
        if (!(json instanceof Json.Num num)) {
            throw new QueueDecodeException("invalid_" + field);
        }
        try {
            long value = num.value().longValueExact();
            if (value < minimum) {
                throw new QueueDecodeException("invalid_" + field);
            }
            return value;
        } catch (ArithmeticException invalid) {
            throw new QueueDecodeException("invalid_" + field);
        }
    }
}
