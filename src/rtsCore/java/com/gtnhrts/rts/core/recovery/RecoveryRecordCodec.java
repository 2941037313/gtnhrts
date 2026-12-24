package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict version-1 whitelist codec for recovery records; no sensitive fields or logging. */
public final class RecoveryRecordCodec implements Codec<RecoveryRecord> {
    private static final Set<String> ROOT_KEYS = Set.of("formatVersion", "observedAtTick",
            "worldRevision", "phase", "completed", "outcomes", "unconfirmedInstructions",
            "diagnosticCodes");
    private static final Set<String> OUTCOME_KEYS = Set.of("taskId", "disposition");
    private static final int MAX_LIST = 4096;

    @Override public int dataVersion() { return 1; }

    @Override
    public Json encode(EncodeContext ctx, RecoveryRecord value) {
        if (value == null) throw new DataCodecException("value", "recovery record is null");
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("formatVersion", num(value.formatVersion()));
        root.put("observedAtTick", num(value.observedAtTick()));
        root.put("worldRevision", num(value.worldRevision()));
        root.put("phase", new Json.Str(value.phase().name()));
        root.put("completed", new Json.Bool(value.completed()));
        List<Json> outcomes = new ArrayList<>();
        for (RecoveryTaskOutcome outcome : value.outcomes()) {
            Map<String, Json> entry = new LinkedHashMap<>();
            entry.put("taskId", new Json.Str(outcome.taskId().canonical()));
            entry.put("disposition", new Json.Str(outcome.disposition().name()));
            outcomes.add(new Json.Obj(entry));
        }
        root.put("outcomes", new Json.Arr(outcomes));
        List<Json> unconfirmed = new ArrayList<>();
        for (InstructionId id : value.unconfirmedInstructions()) {
            unconfirmed.add(new Json.Str(id.canonical()));
        }
        root.put("unconfirmedInstructions", new Json.Arr(unconfirmed));
        List<Json> diagnostics = new ArrayList<>();
        for (String code : value.diagnosticCodes()) diagnostics.add(new Json.Str(code));
        root.put("diagnosticCodes", new Json.Arr(diagnostics));
        return new Json.Obj(root);
    }

    @Override
    public RecoveryRecord decode(DecodeContext ctx, Json json) {
        Map<String, Json> root = object(json, "record", ROOT_KEYS);
        int version = (int) longNum(root.get("formatVersion"), "formatVersion");
        if (version != 1) throw new DataCodecException("formatVersion", "unsupported recovery record version");
        long observed = longNum(root.get("observedAtTick"), "observedAtTick");
        long revision = longNum(root.get("worldRevision"), "worldRevision");
        RecoveryPhase phase = enumValue(RecoveryPhase.class, string(root.get("phase"), "phase"), "phase");
        boolean completed = bool(root.get("completed"), "completed");
        List<RecoveryTaskOutcome> outcomes = new ArrayList<>();
        for (Json item : array(root.get("outcomes"), "outcomes")) {
            int index = outcomes.size();
            String path = "outcomes[" + index + "]";
            Map<String, Json> entry = object(item, path, OUTCOME_KEYS);
            TaskId taskId = taskId(string(entry.get("taskId"), path + ".taskId"), path + ".taskId");
            RecoveryTaskOutcome.Disposition disposition = enumValue(
                    RecoveryTaskOutcome.Disposition.class,
                    string(entry.get("disposition"), path + ".disposition"), path + ".disposition");
            outcomes.add(new RecoveryTaskOutcome(taskId, disposition));
        }
        List<InstructionId> unconfirmed = new ArrayList<>();
        int u = 0;
        for (Json item : array(root.get("unconfirmedInstructions"), "unconfirmedInstructions")) {
            String path = "unconfirmedInstructions[" + u++ + "]";
            String text = string(item, path);
            try {
                unconfirmed.add(InstructionId.parse(text));
            } catch (RuntimeException failure) {
                throw new DataCodecException(path, "invalid InstructionId");
            }
        }
        List<String> diagnostics = new ArrayList<>();
        int d = 0;
        for (Json item : array(root.get("diagnosticCodes"), "diagnosticCodes")) {
            String path = "diagnosticCodes[" + d++ + "]";
            String code = string(item, path);
            if (code.isEmpty() || code.length() > 128) throw new DataCodecException(path, "invalid diagnostic code");
            diagnostics.add(code);
        }
        try {
            return new RecoveryRecord(version, observed, revision, phase, completed, outcomes,
                    unconfirmed, diagnostics);
        } catch (RuntimeException failure) {
            throw new DataCodecException("record", "recovery record invariant failed");
        }
    }

    private static Json num(long value) { return new Json.Num(BigDecimal.valueOf(value)); }

    private static Map<String, Json> object(Json json, String path, Set<String> keys) {
        if (!(json instanceof Json.Obj obj)) throw new DataCodecException(path, "expected object");
        if (!obj.fields().keySet().equals(keys)) throw new DataCodecException(path, "unknown or missing fields");
        return obj.fields();
    }

    private static List<Json> array(Json json, String path) {
        if (!(json instanceof Json.Arr arr)) throw new DataCodecException(path, "expected array");
        if (arr.items().size() > MAX_LIST) throw new DataCodecException(path, "array too large");
        return arr.items();
    }

    private static String string(Json json, String path) {
        if (!(json instanceof Json.Str str)) throw new DataCodecException(path, "expected string");
        if (str.value().length() > 512) throw new DataCodecException(path, "string too long");
        return str.value();
    }

    private static boolean bool(Json json, String path) {
        if (!(json instanceof Json.Bool b)) throw new DataCodecException(path, "expected boolean");
        return b.value();
    }

    private static long longNum(Json json, String path) {
        if (!(json instanceof Json.Num n)) throw new DataCodecException(path, "expected integer");
        try {
            BigInteger value = n.value().toBigIntegerExact();
            return value.longValueExact();
        } catch (ArithmeticException failure) {
            throw new DataCodecException(path, "integer out of range");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String text, String path) {
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException failure) {
            throw new DataCodecException(path, "unknown enum value");
        }
    }

    private static TaskId taskId(String text, String path) {
        try {
            return TaskId.parse(text);
        } catch (RuntimeException failure) {
            throw new DataCodecException(path, "invalid TaskId");
        }
    }
}
