package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Version-1 JSON lines for the command intent stream. Only the Gson 2.2.4-compatible surface is
 * used: {@code new JsonParser().parse(String)} for reading and hand-built {@link JsonObject} trees
 * for writing. Raw arguments and attribute values are deliberately absent from the record.
 */
public final class CommandRecords {

    public static final String RECORD = "command";
    public static final int VERSION = 1;
    public static final String PHASE_BEGIN = "BEGIN";
    public static final String PHASE_RESULT = "RESULT";

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+");
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    private CommandRecords() {
    }

    /** Canonical argument digest: SHA-256 over name and length-prefixed sorted arguments. */
    public static String argsDigest(String name, Map<String, String> args) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(args, "args");
        StringBuilder canonical = new StringBuilder(name).append('\n');
        for (Map.Entry<String, String> entry : new TreeMap<>(args).entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "arg key");
            String value = Objects.requireNonNull(entry.getValue(), "arg value");
            canonical.append(key.length()).append(':').append(key).append('=')
                    .append(value.length()).append(':').append(value).append('\n');
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return "sha256:" + HexFormat.of().formatHex(
                    digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public static String beginLine(RtsCommand command, long atTick, List<String> attributeKeys) {
        return encode(command, atTick, attributeKeys, PHASE_BEGIN, null);
    }

    public static String resultLine(RtsCommand command, long atTick, List<String> attributeKeys,
            CommandResult result) {
        Objects.requireNonNull(result, "result");
        return encode(command, atTick, attributeKeys, PHASE_RESULT, result);
    }

    private static String encode(RtsCommand command, long atTick, List<String> attributeKeys,
            String phase, CommandResult result) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(attributeKeys, "attributeKeys");
        if (atTick < 0L) {
            throw new IllegalArgumentException("atTick must be >= 0");
        }
        JsonObject root = new JsonObject();
        root.add("record", new JsonPrimitive(RECORD));
        root.add("v", new JsonPrimitive(VERSION));
        root.add("phase", new JsonPrimitive(phase));
        root.add("id", new JsonPrimitive(command.id().canonical()));
        root.add("name", new JsonPrimitive(command.name()));
        root.add("origin", new JsonPrimitive(command.origin().name()));
        root.add("actor", new JsonPrimitive(command.actor()));
        root.add("argsDigest", new JsonPrimitive(argsDigest(command.name(), command.args())));
        root.add("atTick", new JsonPrimitive(atTick));
        JsonArray keys = new JsonArray();
        for (String key : attributeKeys) {
            keys.add(new JsonPrimitive(Objects.requireNonNull(key, "attribute key")));
        }
        root.add("attributeKeys", keys);
        if (result != null) {
            JsonObject encodedResult = new JsonObject();
            encodedResult.add("accepted", new JsonPrimitive(result.accepted()));
            encodedResult.add("code", new JsonPrimitive(result.code()));
            encodedResult.add("messageKey", new JsonPrimitive(result.messageKey()));
            JsonObject data = new JsonObject();
            for (Map.Entry<String, String> entry : new TreeMap<>(result.data()).entrySet()) {
                data.add(entry.getKey(), new JsonPrimitive(entry.getValue()));
            }
            encodedResult.add("data", data);
            encodedResult.add("revision", new JsonPrimitive(result.revision()));
            root.add("result", encodedResult);
        }
        return root.toString();
    }

    /**
     * Decodes one stream line. Valid JSON objects owned by other record kinds are ignored
     * ({@link Optional#empty()}); malformed command records throw {@link CommandCodecException}.
     */
    public static Optional<ParsedRecord> decode(String line) {
        if (line == null) {
            throw new CommandCodecException("null-line");
        }
        JsonElement parsed;
        try {
            parsed = new JsonParser().parse(line);
        } catch (RuntimeException malformed) {
            throw new CommandCodecException("invalid-json", malformed);
        }
        if (parsed == null || parsed.isJsonNull()) {
            return Optional.empty();
        }
        if (!parsed.isJsonObject()) {
            return Optional.empty();
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonElement record = root.get("record");
        if (record == null || !record.isJsonPrimitive() || !record.getAsJsonPrimitive().isString()) {
            return Optional.empty();
        }
        if (!RECORD.equals(record.getAsString())) {
            return Optional.empty();
        }
        try {
            return Optional.of(decodeCommand(root));
        } catch (CommandCodecException invalid) {
            throw invalid;
        } catch (RuntimeException invalid) {
            throw new CommandCodecException("malformed-command-record", invalid);
        }
    }

    private static ParsedRecord decodeCommand(JsonObject root) {
        if (integer(root, "v") != VERSION) {
            throw new CommandCodecException("unsupported-record-version");
        }
        String phase = string(root, "phase");
        if (!PHASE_BEGIN.equals(phase) && !PHASE_RESULT.equals(phase)) {
            throw new CommandCodecException("unknown-phase");
        }
        CommandId id = CommandId.parse(string(root, "id"));
        String name = string(root, "name");
        if (!NAME.matcher(name).matches()) {
            throw new CommandCodecException("invalid-command-name");
        }
        CommandOrigin origin = CommandOrigin.valueOf(string(root, "origin"));
        String actor = string(root, "actor");
        if (actor.isEmpty()) {
            throw new CommandCodecException("empty-actor");
        }
        String argsDigest = string(root, "argsDigest");
        if (!DIGEST.matcher(argsDigest).matches()) {
            throw new CommandCodecException("invalid-args-digest");
        }
        long atTick = integer(root, "atTick");
        List<String> attributeKeys = stringArray(root, "attributeKeys");
        if (PHASE_BEGIN.equals(phase)) {
            if (root.has("result")) {
                throw new CommandCodecException("begin-with-result");
            }
            return new ParsedRecord(false, id, name, origin, actor, argsDigest, atTick,
                    attributeKeys, null);
        }
        JsonObject resultObject = object(root, "result");
        boolean accepted = bool(resultObject, "accepted");
        String code = string(resultObject, "code");
        String messageKey = string(resultObject, "messageKey");
        JsonObject dataObject = object(resultObject, "data");
        LinkedHashMap<String, String> data = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : dataObject.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()
                    || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new CommandCodecException("non-string-data-value");
            }
            data.put(entry.getKey(), entry.getValue().getAsString());
        }
        long revision = integer(resultObject, "revision");
        if (revision < 0L) {
            throw new CommandCodecException("negative-revision");
        }
        CommandResult result = new CommandResult(id, accepted, code, messageKey, data, revision);
        return new ParsedRecord(true, id, name, origin, actor, argsDigest, atTick,
                attributeKeys, result);
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new CommandCodecException("expected-string:" + key);
        }
        return value.getAsString();
    }

    private static boolean bool(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new CommandCodecException("expected-boolean:" + key);
        }
        return value.getAsBoolean();
    }

    private static long integer(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new CommandCodecException("expected-number:" + key);
        }
        return value.getAsLong();
    }

    private static JsonObject object(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonObject()) {
            throw new CommandCodecException("expected-object:" + key);
        }
        return value.getAsJsonObject();
    }

    private static List<String> stringArray(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonArray()) {
            throw new CommandCodecException("expected-array:" + key);
        }
        JsonArray array = value.getAsJsonArray();
        List<String> result = new ArrayList<>();
        for (JsonElement element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new CommandCodecException("non-string-array-element");
            }
            String text = element.getAsString();
            if (result.contains(text)) {
                throw new CommandCodecException("duplicate-attribute-key");
            }
            result.add(text);
        }
        return List.copyOf(result);
    }

    /**
     * One decoded command record. {@code result} is null for BEGIN and non-null for RESULT.
     */
    public record ParsedRecord(
            boolean resultPhase,
            CommandId id,
            String name,
            CommandOrigin origin,
            String actor,
            String argsDigest,
            long atTick,
            List<String> attributeKeys,
            CommandResult result) {

        public ParsedRecord {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(actor, "actor");
            Objects.requireNonNull(argsDigest, "argsDigest");
            attributeKeys = List.copyOf(Objects.requireNonNull(attributeKeys, "attributeKeys"));
            if (resultPhase && result == null) {
                throw new IllegalArgumentException("RESULT record needs a result");
            }
            if (!resultPhase && result != null) {
                throw new IllegalArgumentException("BEGIN record cannot carry a result");
            }
        }
    }
}
