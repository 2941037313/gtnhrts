package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Soft 64 KiB / hard 1 MiB streaming body cap, UTF-8 JSON depth<=8 and string<=8 KiB. */
public final class BodyReader {
    public static final int SOFT_LIMIT = 64 * 1024, HARD_LIMIT = 1024 * 1024, MAX_DEPTH = 8, MAX_STRING = 8192, MAX_CHAT_CHARS = 8000;
    private BodyReader() {}
    public static byte[] readLimited(InputStream input, int allowedBytes) throws IOException {
        if (input == null) throw new IOException("missing body"); int cap = Math.min(allowedBytes, HARD_LIMIT);
        ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int total = 0;
        while (true) {
            int n = input.read(buf); if (n < 0) break; total += n;
            if (total > cap) throw new IOException("body-too-large"); out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
    public static Json parseJson(byte[] bytes) {
        if (bytes == null || bytes.length > SOFT_LIMIT) throw new IllegalArgumentException("body-too-large");
        final String text; try { text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString(); }
        catch (java.nio.charset.CharacterCodingException bad) { throw new IllegalArgumentException("bad-json"); }
        Json root; try { root = CanonicalJson.parse(text); } catch (RuntimeException bad) { throw new IllegalArgumentException("bad-json"); }
        validate(root, 0); return root;
    }
    private static void validate(Json node, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("json-depth");
        if (node instanceof Json.Str s) { if (s.value().length() > MAX_STRING) throw new IllegalArgumentException("string-too-long"); }
        else if (node instanceof Json.Arr a) { if (a.items().size() > 256) throw new IllegalArgumentException("array-too-large"); for (Json item : a.items()) validate(item, depth + 1); }
        else if (node instanceof Json.Obj o) { if (o.fields().size() > 128) throw new IllegalArgumentException("object-too-large"); for (Map.Entry<String, Json> e : o.fields().entrySet()) { if (e.getKey().length() > 128) throw new IllegalArgumentException("key-too-long"); validate(e.getValue(), depth + 1); } }
        else if (node instanceof Json.Num n) { if (n.value().precision() > 32 || n.value().scale() > 16) throw new IllegalArgumentException("number-too-long"); }
    }
    public static void requireJsonContentType(String contentType) {
        if (contentType == null || !contentType.split(";")[0].trim().equalsIgnoreCase("application/json")) throw new IllegalArgumentException("non-json");
    }
    public static void validateChat(Json root) {
        if (!(root instanceof Json.Obj obj) || !(obj.fields().get("message") instanceof Json.Str msg)) throw new IllegalArgumentException("message-required");
        if (msg.value().isBlank() || msg.value().length() > MAX_CHAT_CHARS) throw new IllegalArgumentException("message-size");
    }
}
