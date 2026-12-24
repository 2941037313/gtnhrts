package com.gtnhrts.rts.core.action;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Explicit deterministic JSON codec for journal records. Only the frozen field whitelist is
 * accepted; Gson is used solely through its 2.2.4-compatible tree API.
 */
public final class IntentCodec {

    private static final String DECODE_KEY = "rts.core.action.log.decode";
    private static final Set<String> FIELDS = Set.of(
            "formatVersion", "seq", "kind", "instructionId", "taskId", "taskRevision", "handlerKind",
            "args", "policy", "status", "code", "messageKey", "evidence", "observedAtTick", "recordedAtTick");
    private static final Set<String> POLICY_FIELDS = Set.of("worldMutating", "timeoutTicks", "cancelOnYield");
    private static final String INTEGER = "-?(?:0|[1-9][0-9]*)";

    public String encode(IntentRecord record) {
        Objects.requireNonNull(record, "record");
        StringBuilder json = new StringBuilder(256);
        json.append('{');
        field(json, "formatVersion").append(record.formatVersion());
        json.append(',');
        field(json, "seq").append(record.seq());
        json.append(',');
        field(json, "kind").append(quote(record.kind().name()));
        json.append(',');
        field(json, "instructionId").append(quote(record.instructionId().canonical()));
        json.append(',');
        field(json, "taskId").append(quote(record.taskId().canonical()));
        json.append(',');
        field(json, "taskRevision").append(record.taskRevision());
        json.append(',');
        field(json, "handlerKind").append(quote(record.handlerKind()));
        json.append(',');
        field(json, "args").append(map(record.args()));
        json.append(',');
        field(json, "policy").append(policy(record.policy()));
        json.append(',');
        field(json, "status").append(quote(record.status().name()));
        json.append(',');
        field(json, "code").append(quote(record.code()));
        json.append(',');
        field(json, "messageKey").append(quote(record.messageKey()));
        json.append(',');
        field(json, "evidence").append(map(record.evidence()));
        json.append(',');
        field(json, "observedAtTick").append(record.observedAtTick());
        json.append(',');
        field(json, "recordedAtTick").append(record.recordedAtTick());
        json.append('}');
        return json.toString();
    }

    public IntentRecord decode(String json) {
        if (json == null) {
            throw failure("nullJson");
        }
        JsonElement root;
        try {
            root = new JsonParser().parse(json);
        } catch (RuntimeException malformed) {
            throw failure("malformedJson");
        }
        if (root == null || !root.isJsonObject()) {
            throw failure("notObject");
        }
        JsonObject obj = root.getAsJsonObject();
        if (obj.entrySet().size() != FIELDS.size()) {
            throw failure("unknownOrMissingField");
        }
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (!FIELDS.contains(entry.getKey())) {
                throw failure("unknownField");
            }
        }
        int formatVersion = integer(obj, "formatVersion");
        long seq = longInteger(obj, "seq");
        IntentRecordKind kind = enumValue(obj, "kind", IntentRecordKind.class);
        InstructionId instructionId = instructionId(obj, "instructionId");
        TaskId taskId = taskId(obj, "taskId");
        long taskRevision = longInteger(obj, "taskRevision");
        String handlerKind = string(obj, "handlerKind");
        Map<String, String> args = nullableMap(obj, "args");
        InstructionPolicy policy = nullablePolicy(obj, "policy");
        InstructionStatus status = enumValue(obj, "status", InstructionStatus.class);
        String code = string(obj, "code");
        String messageKey = string(obj, "messageKey");
        Map<String, String> evidence = mapValue(obj, "evidence");
        long observedAtTick = longInteger(obj, "observedAtTick");
        long recordedAtTick = longInteger(obj, "recordedAtTick");
        try {
            return new IntentRecord(formatVersion, seq, kind, instructionId, taskId, taskRevision,
                    handlerKind, args, policy, status, code, messageKey, evidence, observedAtTick,
                    recordedAtTick);
        } catch (RuntimeException invalid) {
            throw failure("invalidRecord");
        }
    }

    private static StringBuilder field(StringBuilder json, String name) {
        return json.append(quote(name)).append(':');
    }

    private static String map(Map<String, String> values) {
        if (values == null) {
            return "null";
        }
        TreeMap<String, String> sorted = new TreeMap<>(values);
        StringBuilder out = new StringBuilder(32);
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append(quote(entry.getKey())).append(':').append(quote(entry.getValue()));
        }
        return out.append('}').toString();
    }

    private static String policy(InstructionPolicy policy) {
        if (policy == null) {
            return "null";
        }
        return "{\"cancelOnYield\":" + policy.cancelOnYield()
                + ",\"timeoutTicks\":" + policy.timeoutTicks()
                + ",\"worldMutating\":" + policy.worldMutating() + "}";
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u");
                        String hex = Integer.toHexString(c);
                        for (int pad = hex.length(); pad < 4; pad++) {
                            out.append('0');
                        }
                        out.append(hex);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static JsonElement raw(JsonObject obj, String name) {
        JsonElement value = obj.get(name);
        if (value == null) {
            throw failure("missingField");
        }
        return value;
    }

    private static String string(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (!value.isJsonPrimitive() || !((JsonPrimitive) value).isString()) {
            throw failure("typeMismatch");
        }
        return value.getAsString();
    }

    private static boolean bool(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (!value.isJsonPrimitive() || !((JsonPrimitive) value).isBoolean()) {
            throw failure("typeMismatch");
        }
        return value.getAsBoolean();
    }

    private static long longInteger(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (!value.isJsonPrimitive() || !((JsonPrimitive) value).isNumber()) {
            throw failure("typeMismatch");
        }
        String raw = value.getAsString();
        if (raw == null || !raw.matches(INTEGER)) {
            throw failure("notInteger");
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException overflow) {
            throw failure("integerOverflow");
        }
    }

    private static int integer(JsonObject obj, String name) {
        long value = longInteger(obj, name);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw failure("integerOverflow");
        }
        return (int) value;
    }

    private static <E extends Enum<E>> E enumValue(JsonObject obj, String name, Class<E> type) {
        String raw = string(obj, name);
        try {
            return Enum.valueOf(type, raw);
        } catch (IllegalArgumentException unknown) {
            throw failure("unknownEnumValue");
        }
    }

    private static InstructionId instructionId(JsonObject obj, String name) {
        String raw = string(obj, name);
        try {
            return InstructionId.parse(raw);
        } catch (RuntimeException invalid) {
            throw failure("invalidInstructionId");
        }
    }

    private static TaskId taskId(JsonObject obj, String name) {
        String raw = string(obj, name);
        try {
            return TaskId.parse(raw);
        } catch (RuntimeException invalid) {
            throw failure("invalidTaskId");
        }
    }

    private static Map<String, String> mapValue(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (!value.isJsonObject()) {
            throw failure("typeMismatch");
        }
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
            JsonElement item = entry.getValue();
            if (!item.isJsonPrimitive() || !((JsonPrimitive) item).isString()) {
                throw failure("typeMismatch");
            }
            result.put(entry.getKey(), item.getAsString());
        }
        return result;
    }

    private static Map<String, String> nullableMap(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (value.isJsonNull()) {
            return null;
        }
        return mapValue(obj, name);
    }

    private static InstructionPolicy nullablePolicy(JsonObject obj, String name) {
        JsonElement value = raw(obj, name);
        if (value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonObject()) {
            throw failure("typeMismatch");
        }
        JsonObject policy = value.getAsJsonObject();
        if (policy.entrySet().size() != POLICY_FIELDS.size()) {
            throw failure("invalidPolicy");
        }
        for (Map.Entry<String, JsonElement> entry : policy.entrySet()) {
            if (!POLICY_FIELDS.contains(entry.getKey())) {
                throw failure("invalidPolicy");
            }
        }
        boolean worldMutating = bool(policy, "worldMutating");
        int timeoutTicks = integer(policy, "timeoutTicks");
        boolean cancelOnYield = bool(policy, "cancelOnYield");
        try {
            return new InstructionPolicy(worldMutating, timeoutTicks, cancelOnYield);
        } catch (RuntimeException invalid) {
            throw failure("invalidPolicy");
        }
    }

    private static IntentLogException failure(String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operation", "decode");
        fields.put("reason", reason);
        return new IntentLogException(ActionCodes.INTENT_LOG, DECODE_KEY, fields);
    }
}
