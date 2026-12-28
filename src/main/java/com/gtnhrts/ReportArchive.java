package com.gtnhrts;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.gtnhrts.production.execution.ProductionRecorder.Archive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

/** Worker-only encoding. Sanitize both JSON keys (item maps) and values before compression. */
final class ReportArchive {
    static final int LIMIT = 512 * 1024;
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final List<String> RINGS = List.of("decisions", "actions", "transfers", "machines");
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?i)playername|username|email|ip|server(?:ip|address)?|address|chat|path|uuid|credentials?");
    private static final Pattern HEX_ID = Pattern.compile("(?i)[0-9a-f]{16,}");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:^|[\\s=:\"(])(?:[a-z]:[\\\\/]|/[^\\s/]+/|~[/\\\\])|\\\\|"
            + "passphrase|passwd|private[_ -]?key|access[_ -]?key|session[_ -]?id|"
            + "(?:[\\da-f]{1,4}:){2,}[\\da-f]{0,4}:|::");

    private ReportArchive() {}

    static String encode(Archive archive, String player) throws IOException {
        Pattern name = player == null || player.isBlank() ? null : Pattern.compile(Pattern.quote(player),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        JsonObject root = sanitize(JSON.toJsonTree(archive), name).getAsJsonObject();
        String encoded = compress(root);
        if (encoded != null) return encoded;

        root.addProperty("trimmed", true);
        if (root.has("initialState")) root.getAsJsonObject("initialState").getAsJsonObject("data").remove("cachedStorage");
        for (int keep : new int[] {64, 16, 1}) {
            for (String key : RINGS) {
                JsonArray events = root.getAsJsonArray(key);
                JsonArray tail = new JsonArray();
                for (int i = Math.max(0, events.size() - keep); i < events.size(); i++) tail.add(events.get(i));
                root.add(key, tail);
            }
            encoded = compress(root);
            if (encoded != null) return encoded;
        }
        root.remove("initialState");
        root.remove("state");
        root.remove("reservations");
        return compress(root);
    }

    private static String compress(JsonObject root) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new OutputStreamWriter(new GZIPOutputStream(bytes), StandardCharsets.UTF_8)) {
            JSON.toJson(root, out);
        }
        return bytes.size() <= LIMIT ? Base64.getEncoder().encodeToString(bytes.toByteArray()) : null;
    }

    private static JsonElement sanitize(JsonElement value, Pattern player) {
        if (value.isJsonArray()) {
            JsonArray result = new JsonArray();
            for (JsonElement item : value.getAsJsonArray()) result.add(sanitize(item, player));
            return result;
        }
        if (value.isJsonObject()) {
            JsonObject result = new JsonObject();
            for (var field : value.getAsJsonObject().entrySet()) {
                String key = field.getKey();
                if (PRIVATE_KEY.matcher(key).matches() || sensitive(key)) continue;
                // Item-map keys contain the registry name and @meta. Preserve schema keys even
                // when a player has chosen a name such as "actions" or "data".
                if (key.indexOf('@') >= 0 || key.length() >= 16) key = redact(key, player);
                result.add(key, sanitize(field.getValue(), player));
            }
            return result;
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String text = value.getAsString();
            return new JsonPrimitive(sensitive(text) ? "[redacted]" : redact(text, player));
        }
        return value;
    }

    private static boolean sensitive(String text) {
        return text.length() > 8192 || text.indexOf('\0') >= 0 || PRIVATE.matcher(text).find()
                || FaultReports.EXCLUDED.matcher(text).find();
    }

    private static String redact(String text, Pattern player) {
        String clean = FaultReports.IDENTIFIER.matcher(text).replaceAll("[id]");
        clean = HEX_ID.matcher(clean).replaceAll("[id]");
        return player == null ? clean : player.matcher(clean).replaceAll("[player]");
    }
}
