package com.gtnhrts.rts.automation.production.line.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Versioned P009 codec for the three line-store datasets. Schema 2 is current; schema 1 is a
 * flattened legacy record list read only through P009's read-only port for migration. Bad rows
 * are skipped into Document.issues while valid rows remain usable; a malformed document shape
 * still fails decode so P009 can preserve the original file.
 */
public final class LineStoreCodec implements Codec<LineStoreCodec.Document> {
    public static final int CURRENT_SCHEMA_VERSION = 2;
    public static final int LEGACY_SCHEMA_VERSION = 1;
    public static final String KIND_BINDINGS = "production-line-bindings";
    public static final String KIND_EXTERNAL_IO = "production-line-external-io";
    public static final String KIND_PASSIVE = "production-line-passive";
    public static final String NS_BINDINGS = "production/line/bindings";
    public static final String NS_EXTERNAL_IO = "production/line/external-io";
    public static final String NS_PASSIVE = "production/line/passive";
    public static final String TOO_NEW_MESSAGE_KEY = "rts.automation.production.line.store.tooNew";

    public enum LoadState {
        UNLOADED,
        READY,
        READ_ONLY,
        FAILED
    }

    public record Document(int schemaVersion, long revision, List<LineBinding> bindings,
            List<ExternalIoBinding> externalIo, List<PassiveLine> passive, List<String> issues) {
        public Document {
            if (schemaVersion < 0 || revision < 0) {
                throw new IllegalArgumentException("schemaVersion/revision must be >= 0");
            }
            bindings = List.copyOf(Objects.requireNonNull(bindings, "bindings"));
            externalIo = List.copyOf(Objects.requireNonNull(externalIo, "externalIo"));
            passive = List.copyOf(Objects.requireNonNull(passive, "passive"));
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        }

        public static Document empty() {
            return new Document(CURRENT_SCHEMA_VERSION, 0L, List.of(), List.of(), List.of(), List.of());
        }

        public static Document current(long revision, List<LineBinding> bindings,
                List<ExternalIoBinding> externalIo, List<PassiveLine> passive) {
            return new Document(CURRENT_SCHEMA_VERSION, revision, bindings, externalIo, passive, List.of());
        }

        public Document withoutIssues() {
            return new Document(schemaVersion, revision, bindings, externalIo, passive, List.of());
        }

        public Document withIssues(List<String> nextIssues) {
            return new Document(schemaVersion, revision, bindings, externalIo, passive, nextIssues);
        }

        public boolean hasIssues() {
            return !issues.isEmpty();
        }
    }

    private final int dataVersion;

    public LineStoreCodec() {
        this(CURRENT_SCHEMA_VERSION);
    }

    public LineStoreCodec(int dataVersion) {
        if (dataVersion != LEGACY_SCHEMA_VERSION && dataVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("unsupported line store schema version");
        }
        this.dataVersion = dataVersion;
    }

    public static LineStoreCodec legacy() {
        return new LineStoreCodec(LEGACY_SCHEMA_VERSION);
    }

    /**
     * One-shot P009 migration bridge for StoreHandle.save on a legacy envelope. P009 first asks
     * the codec version to decode the existing legacy file (dataVersion 1) and then encodes the
     * replacement current document (dataVersion 2); payload decoding dispatches by schemaVersion.
     * Each call returns a fresh bridge; it is used only for the single CAS migration save.
     */
    public static Codec<Document> migrationWriteCodec() {
        return new Codec<Document>() {
            private boolean legacyReadComplete;
            private final LineStoreCodec current = new LineStoreCodec();
            private final LineStoreCodec legacy = new LineStoreCodec(LEGACY_SCHEMA_VERSION);

            @Override
            public int dataVersion() {
                // P009 probes dataVersion more than once while validating the existing envelope.
                return legacyReadComplete ? CURRENT_SCHEMA_VERSION : LEGACY_SCHEMA_VERSION;
            }

            @Override
            public Json encode(EncodeContext ctx, LineStoreCodec.Document value) {
                return current.encode(ctx, value);
            }

            @Override
            public LineStoreCodec.Document decode(DecodeContext ctx, Json json) {
                Json.Obj root = object(json, "$");
                int schema = intField(root, "schemaVersion");
                legacyReadComplete = true;
                return schema == LEGACY_SCHEMA_VERSION ? legacy.decode(ctx, json) : current.decode(ctx, json);
            }
        };
    }

    @Override
    public int dataVersion() {
        return dataVersion;
    }

    @Override
    public Json encode(EncodeContext ctx, Document value) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(value, "value");
        requireKind(ctx.kind());
        if (value.schemaVersion() != dataVersion) {
            throw new DataCodecException("$.schemaVersion", "schema version mismatch");
        }
        requireOnlyKindRecords(ctx.kind(), value);
        LinkedHashMap<String, Json> root = new LinkedHashMap<>();
        root.put("schemaVersion", integer(value.schemaVersion()));
        root.put("revision", integer(value.revision()));
        if (dataVersion == LEGACY_SCHEMA_VERSION) {
            List<Json> records = new ArrayList<>();
            switch (ctx.kind()) {
                case KIND_BINDINGS -> value.bindings().forEach(b -> records.add(encodeLegacyBinding(b)));
                case KIND_EXTERNAL_IO -> value.externalIo().forEach(b -> records.add(encodeLegacyExternal(b)));
                case KIND_PASSIVE -> value.passive().forEach(b -> records.add(encodeLegacyPassive(b)));
                default -> throw new IllegalStateException();
            }
            root.put("records", new Json.Arr(records));
        } else {
            List<Json> bindings = new ArrayList<>();
            value.bindings().forEach(b -> bindings.add(encodeBinding(b)));
            List<Json> external = new ArrayList<>();
            value.externalIo().forEach(b -> external.add(encodeExternal(b)));
            List<Json> passive = new ArrayList<>();
            value.passive().forEach(b -> passive.add(encodePassive(b)));
            root.put("bindings", new Json.Arr(bindings));
            root.put("externalIo", new Json.Arr(external));
            root.put("passive", new Json.Arr(passive));
        }
        return new Json.Obj(root);
    }

    @Override
    public Document decode(DecodeContext ctx, Json json) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(json, "json");
        requireKind(ctx.kind());
        Json.Obj root = object(json, "$");
        int schema = intField(root, "schemaVersion");
        if (schema > CURRENT_SCHEMA_VERSION) {
            throw new DataStoreException("RTS-DATA-002", TOO_NEW_MESSAGE_KEY,
                    Map.of("schemaVersion", String.valueOf(schema)));
        }
        if (schema < LEGACY_SCHEMA_VERSION) {
            throw new DataCodecException("$.schemaVersion", "unsupported old schema");
        }
        if (schema != dataVersion) {
            throw new DataCodecException("$.schemaVersion", "schema version mismatch");
        }
        long revision = longField(root, "revision");
        if (revision < 0L) throw new DataCodecException("$.revision", "negative revision");
        List<LineBinding> bindings = new ArrayList<>();
        List<ExternalIoBinding> external = new ArrayList<>();
        List<PassiveLine> passive = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        if (schema == LEGACY_SCHEMA_VERSION) {
            Json.Arr records = arrayRequired(root, "records");
            for (int i = 0; i < records.items().size(); i++) {
                Json row = records.items().get(i);
                try {
                    switch (ctx.kind()) {
                        case KIND_BINDINGS -> bindings.add(decodeLegacyBinding(row, "$.records[" + i + "]"));
                        case KIND_EXTERNAL_IO -> external.add(decodeLegacyExternal(row, "$.records[" + i + "]"));
                        case KIND_PASSIVE -> passive.add(decodeLegacyPassive(row, "$.records[" + i + "]"));
                        default -> throw new IllegalStateException();
                    }
                } catch (RuntimeException badRow) {
                    issues.add("row-" + i + "-invalid");
                }
            }
        } else {
            Json.Arr b = arrayRequired(root, "bindings");
            Json.Arr e = arrayRequired(root, "externalIo");
            Json.Arr p = arrayRequired(root, "passive");
            if (!KIND_BINDINGS.equals(ctx.kind()) && !b.items().isEmpty()
                    || !KIND_EXTERNAL_IO.equals(ctx.kind()) && !e.items().isEmpty()
                    || !KIND_PASSIVE.equals(ctx.kind()) && !p.items().isEmpty()) {
                throw new DataCodecException("$", "records do not match dataset kind");
            }
            if (KIND_BINDINGS.equals(ctx.kind())) {
                for (int i = 0; i < b.items().size(); i++) {
                    try {
                        bindings.add(decodeBinding(b.items().get(i), "$.bindings[" + i + "]"));
                    } catch (RuntimeException badRow) {
                        issues.add("row-" + i + "-invalid");
                    }
                }
            } else if (KIND_EXTERNAL_IO.equals(ctx.kind())) {
                for (int i = 0; i < e.items().size(); i++) {
                    try {
                        external.add(decodeExternal(e.items().get(i), "$.externalIo[" + i + "]"));
                    } catch (RuntimeException badRow) {
                        issues.add("row-" + i + "-invalid");
                    }
                }
            } else {
                for (int i = 0; i < p.items().size(); i++) {
                    try {
                        passive.add(decodePassive(p.items().get(i), "$.passive[" + i + "]"));
                    } catch (RuntimeException badRow) {
                        issues.add("row-" + i + "-invalid");
                    }
                }
            }
        }
        return new Document(schema, revision, bindings, external, passive, issues);
    }

    /** Payload checksum via public P009 helpers; writtenAt is outside the checksum input. */
    public static String checksumOf(Document value, String kind, String scopeText) {
        Objects.requireNonNull(value, "value");
        LineStoreCodec codec = new LineStoreCodec(value.schemaVersion());
        String writtenAt = "1970-01-01T00:00:00Z";
        byte[] encoded = EnvelopeCodec.encode(codec, kind, scopeText, value, writtenAt);
        return EnvelopeCodec.decode(encoded, codec, kind, scopeText).checksum();
    }

    public static boolean isKnownKind(String kind) {
        return KIND_BINDINGS.equals(kind) || KIND_EXTERNAL_IO.equals(kind) || KIND_PASSIVE.equals(kind);
    }

    private static void requireKind(String kind) {
        if (!isKnownKind(kind)) throw new DataCodecException("$.kind", "unknown line store dataset kind");
    }

    private static void requireOnlyKindRecords(String kind, Document value) {
        if (!KIND_BINDINGS.equals(kind) && !value.bindings().isEmpty()
                || !KIND_EXTERNAL_IO.equals(kind) && !value.externalIo().isEmpty()
                || !KIND_PASSIVE.equals(kind) && !value.passive().isEmpty()) {
            throw new DataCodecException("$", "records do not match dataset kind");
        }
    }

    private static Json encodeBinding(LineBinding b) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("lineId", string(b.lineId()));
        o.put("name", string(b.name()));
        o.put("mode", string(b.mode().name()));
        o.put("enabled", new Json.Bool(b.enabled()));
        o.put("dimension", integer(b.dimension()));
        o.put("machinePos", pos(b.machinePos()));
        o.put("inPort", pos(b.inPort()));
        o.put("outPort", pos(b.outPort()));
        o.put("recipeRef", string(b.recipeRef()));
        o.put("passiveOutputKeys", strings(b.passiveOutputKeys()));
        o.put("version", integer(b.version()));
        return new Json.Obj(o);
    }

    private static Json encodeExternal(ExternalIoBinding b) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("bindingId", string(b.bindingId()));
        o.put("lineId", string(b.lineId()));
        o.put("role", string(b.role().name()));
        o.put("portPos", pos(b.portPos()));
        o.put("baseline", intMap(b.baseline()));
        o.put("observedAt", integer(b.observedAt()));
        return new Json.Obj(o);
    }

    private static Json encodePassive(PassiveLine p) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("lineId", string(p.lineId()));
        o.put("recipeRef", string(p.recipeRef()));
        o.put("outputKeys", strings(p.outputKeys()));
        o.put("predictable", new Json.Bool(p.predictable()));
        return new Json.Obj(o);
    }

    private static Json encodeLegacyBinding(LineBinding b) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("id", string(b.lineId()));
        o.put("label", string(b.name()));
        o.put("mode", string(b.mode().name()));
        o.put("on", new Json.Bool(b.enabled()));
        o.put("dim", integer(b.dimension()));
        o.put("machine", pos(b.machinePos()));
        o.put("in", pos(b.inPort()));
        o.put("out", pos(b.outPort()));
        o.put("recipe", string(b.recipeRef()));
        o.put("passiveKeys", strings(b.passiveOutputKeys()));
        o.put("ver", integer(b.version()));
        return new Json.Obj(o);
    }

    private static Json encodeLegacyExternal(ExternalIoBinding b) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("id", string(b.bindingId()));
        o.put("line", string(b.lineId()));
        o.put("role", string(b.role().name()));
        o.put("port", pos(b.portPos()));
        o.put("base", intMap(b.baseline()));
        o.put("seen", integer(b.observedAt()));
        return new Json.Obj(o);
    }

    private static Json encodeLegacyPassive(PassiveLine p) {
        LinkedHashMap<String, Json> o = new LinkedHashMap<>();
        o.put("id", string(p.lineId()));
        o.put("recipe", string(p.recipeRef()));
        o.put("keys", strings(p.outputKeys()));
        o.put("predictable", new Json.Bool(false));
        return new Json.Obj(o);
    }

    private static LineBinding decodeBinding(Json json, String path) {
        Json.Obj o = object(json, path);
        return new LineBinding(text(o, "lineId", path), text(o, "name", path), mode(o, "mode", path),
                bool(o, "enabled", path), integerValue(o, "dimension", path),
                position(o, "machinePos", path), position(o, "inPort", path), position(o, "outPort", path),
                text(o, "recipeRef", path), stringList(o, "passiveOutputKeys", path),
                integerValue(o, "version", path));
    }

    private static ExternalIoBinding decodeExternal(Json json, String path) {
        Json.Obj o = object(json, path);
        return new ExternalIoBinding(text(o, "bindingId", path), text(o, "lineId", path),
                role(o, "role", path), position(o, "portPos", path), intMap(o, "baseline", path),
                longValue(o, "observedAt", path));
    }

    private static PassiveLine decodePassive(Json json, String path) {
        Json.Obj o = object(json, path);
        boolean predictable = bool(o, "predictable", path);
        if (predictable) {
            throw new DataCodecException(path + ".predictable", "passive lines are never predictable");
        }
        return new PassiveLine(text(o, "lineId", path), text(o, "recipeRef", path),
                stringList(o, "outputKeys", path), false);
    }

    private static LineBinding decodeLegacyBinding(Json json, String path) {
        Json.Obj o = object(json, path);
        return new LineBinding(text(o, "id", path), text(o, "label", path), mode(o, "mode", path),
                bool(o, "on", path), integerValue(o, "dim", path), position(o, "machine", path),
                position(o, "in", path), position(o, "out", path), text(o, "recipe", path),
                stringList(o, "passiveKeys", path), integerValue(o, "ver", path));
    }

    private static ExternalIoBinding decodeLegacyExternal(Json json, String path) {
        Json.Obj o = object(json, path);
        return new ExternalIoBinding(text(o, "id", path), text(o, "line", path), role(o, "role", path),
                position(o, "port", path), intMap(o, "base", path), longValue(o, "seen", path));
    }

    private static PassiveLine decodeLegacyPassive(Json json, String path) {
        Json.Obj o = object(json, path);
        if (bool(o, "predictable", path)) {
            throw new DataCodecException(path + ".predictable", "passive lines are never predictable");
        }
        return new PassiveLine(text(o, "id", path), text(o, "recipe", path),
                stringList(o, "keys", path), false);
    }

    private static Json integer(long value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static Json string(String value) {
        return new Json.Str(value);
    }

    private static Json strings(List<String> values) {
        List<Json> out = new ArrayList<>();
        for (String value : values) out.add(string(value));
        return new Json.Arr(out);
    }

    private static Json pos(GridPos p) {
        return new Json.Arr(List.of(integer(p.x()), integer(p.y()), integer(p.z())));
    }

    private static Json intMap(Map<String, Integer> values) {
        LinkedHashMap<String, Json> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : new TreeMap<>(values).entrySet()) {
            out.put(e.getKey(), integer(e.getValue()));
        }
        return new Json.Obj(out);
    }

    private static Json.Obj object(Json json, String path) {
        if (json instanceof Json.Obj o) return o;
        throw new DataCodecException(path, "expected object");
    }

    private static Json.Arr array(Json json, String path) {
        if (json instanceof Json.Arr a) return a;
        throw new DataCodecException(path, "expected array");
    }

    private static Json field(Json.Obj o, String name, String path) {
        Json value = o.fields().get(name);
        if (value == null) throw new DataCodecException(path + "." + name, "missing field");
        return value;
    }

    private static Json.Arr arrayRequired(Json.Obj o, String name) {
        return array(field(o, name, "$"), "$." + name);
    }

    private static String stringValue(Json value, String path) {
        if (value instanceof Json.Str s) return s.value();
        throw new DataCodecException(path, "expected string");
    }

    private static String text(Json.Obj o, String name, String path) {
        return stringValue(field(o, name, path), path + "." + name);
    }

    private static boolean bool(Json.Obj o, String name, String path) {
        Json value = field(o, name, path);
        if (value instanceof Json.Bool b) return b.value();
        throw new DataCodecException(path + "." + name, "expected boolean");
    }

    private static long longValue(Json.Obj o, String name, String path) {
        Json value = field(o, name, path);
        if (!(value instanceof Json.Num num)) {
            throw new DataCodecException(path + "." + name, "expected integer");
        }
        try {
            return num.value().longValueExact();
        } catch (ArithmeticException bad) {
            throw new DataCodecException(path + "." + name, "expected integer");
        }
    }

    private static int integerValue(Json.Obj o, String name, String path) {
        long value = longValue(o, name, path);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new DataCodecException(path + "." + name, "int overflow");
        }
        return (int) value;
    }

    private static int intField(Json.Obj o, String name) {
        return integerValue(o, name, "$");
    }

    private static long longField(Json.Obj o, String name) {
        return longValue(o, name, "$");
    }

    private static GridPos position(Json.Obj o, String name, String path) {
        Json.Arr a = array(field(o, name, path), path + "." + name);
        if (a.items().size() != 3) throw new DataCodecException(path + "." + name, "expected [x,y,z]");
        int[] axes = new int[3];
        for (int i = 0; i < 3; i++) {
            Json item = a.items().get(i);
            if (!(item instanceof Json.Num num)) {
                throw new DataCodecException(path + "." + name + "[" + i + "]", "expected integer");
            }
            try {
                axes[i] = num.value().intValueExact();
            } catch (ArithmeticException bad) {
                throw new DataCodecException(path + "." + name + "[" + i + "]", "int overflow");
            }
        }
        return new GridPos(axes[0], axes[1], axes[2]);
    }

    private static List<String> stringList(Json.Obj o, String name, String path) {
        Json.Arr a = array(field(o, name, path), path + "." + name);
        List<String> out = new ArrayList<>(a.items().size());
        for (int i = 0; i < a.items().size(); i++) {
            out.add(stringValue(a.items().get(i), path + "." + name + "[" + i + "]"));
        }
        return out;
    }

    private static Map<String, Integer> intMap(Json.Obj o, String name, String path) {
        Json.Obj map = object(field(o, name, path), path + "." + name);
        LinkedHashMap<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Json> e : map.fields().entrySet()) {
            if (!(e.getValue() instanceof Json.Num num)) {
                throw new DataCodecException(path + "." + name + "." + e.getKey(), "expected integer");
            }
            try {
                out.put(e.getKey(), num.value().intValueExact());
            } catch (ArithmeticException bad) {
                throw new DataCodecException(path + "." + name + "." + e.getKey(), "int overflow");
            }
        }
        return out;
    }

    private static LineMode mode(Json.Obj o, String name, String path) {
        try {
            return LineMode.valueOf(text(o, name, path));
        } catch (IllegalArgumentException bad) {
            throw new DataCodecException(path + "." + name, "unknown line mode");
        }
    }

    private static IoRole role(Json.Obj o, String name, String path) {
        try {
            return IoRole.valueOf(text(o, name, path));
        } catch (IllegalArgumentException bad) {
            throw new DataCodecException(path + "." + name, "unknown io role");
        }
    }
}
