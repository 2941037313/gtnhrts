package com.gtnhrts.rts.core.update;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Objects;
import java.util.regex.Pattern;

/** Strict immutable release manifest. It is data, never instructions or executable content. */
public record UpdateManifest(Version version, String mcVersion, VersionRange gtnhRange, String url,
        String sha256, String notesUrl, long publishedAt, int minCoreApi) {
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    public static final int MAX_NOTES_URL = 512;
    public UpdateManifest {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(gtnhRange, "gtnhRange");
        if (mcVersion == null || mcVersion.isBlank() || mcVersion.length() > 64) throw new IllegalArgumentException("mcVersion");
        requireHttps(url, "url");
        requireHttps(notesUrl, "notesUrl");
        if (notesUrl.length() > MAX_NOTES_URL) throw new IllegalArgumentException("notesUrl too large");
        if (sha256 == null || !SHA.matcher(sha256).matches()) throw new IllegalArgumentException("sha256");
        if (publishedAt < 0 || minCoreApi < 0) throw new IllegalArgumentException("publishedAt/minCoreApi");
    }
    private static void requireHttps(String value, String name) {
        if (value == null || value.length() > 512 || !value.startsWith("https://") || value.contains(" ")
                || value.contains("@") || value.contains("?token=") || value.contains("secret"))
            throw new IllegalArgumentException(name + " must be clean https");
    }
    public static UpdateManifest fromJson(String body) {
        if (body == null || body.isBlank() || body.length() > 64 * 1024) throw new IllegalArgumentException("manifest body");
        JsonElement parsed = new JsonParser().parse(body);
        if (parsed == null || !parsed.isJsonObject()) throw new IllegalArgumentException("manifest object required");
        JsonObject o = parsed.getAsJsonObject();
        Version version = Version.parse(str(o, "version"));
        String mc = str(o, "mcVersion");
        VersionRange range = VersionRange.parse(str(o, "gtnhRange"));
        String url = str(o, "url");
        String sha = str(o, "sha256");
        String notes = str(o, "notesUrl");
        long published = num(o, "publishedAt");
        int api = (int) num(o, "minCoreApi");
        return new UpdateManifest(version, mc, range, url, sha, notes, published, api);
    }
    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(key);
        return e.getAsString();
    }
    private static long num(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(key);
        return e.getAsLong();
    }
}
