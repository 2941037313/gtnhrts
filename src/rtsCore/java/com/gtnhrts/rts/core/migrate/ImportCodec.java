package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;

/** Small pure helpers for version detection and canonical hashes; domain codecs stay in P144/P145. */
public final class ImportCodec {
    public static final int SUPPORTED_DATA_VERSION = 1;
    private ImportCodec() {}
    public static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }
    public static String canonicalJson(String json) {
        Json parsed = CanonicalJson.parse(json);
        return CanonicalJson.stringify(parsed);
    }
    public static String canonicalJsonHash(String json) {
        return sha256(canonicalJson(json).getBytes(StandardCharsets.UTF_8));
    }
    /** Returns declared dataVersion (default 1). Throws IllegalArgumentException when malformed. */
    public static int jsonDataVersion(String json) {
        Json parsed = CanonicalJson.parse(json);
        if (!(parsed instanceof Json.Obj obj)) throw new IllegalArgumentException("object required");
        Json value = obj.fields().get("dataVersion");
        if (value == null) return 1;
        if (!(value instanceof Json.Num num)) throw new IllegalArgumentException("numeric dataVersion required");
        try { return num.value().intValueExact(); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("integer dataVersion required"); }
    }
    public static boolean isTooNew(String json) { return jsonDataVersion(json) > SUPPORTED_DATA_VERSION; }
    public static String canonicalPropertiesHash(Properties properties) {
        List<String> names = new ArrayList<>();
        for (String name : properties.stringPropertyNames()) names.add(name);
        names.sort(String::compareTo);
        StringBuilder out = new StringBuilder();
        for (String name : names) {
            out.append(name).append('=').append(properties.getProperty(name)).append('\n');
        }
        return sha256(out.toString().getBytes(StandardCharsets.UTF_8));
    }
}
