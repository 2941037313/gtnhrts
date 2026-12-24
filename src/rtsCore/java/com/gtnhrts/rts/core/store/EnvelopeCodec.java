package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataEnvelope;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** Seven-field envelope codec, checksum and bounded canonical payload validation. */
public final class EnvelopeCodec {

    public static final int FORMAT_VERSION = 1;
    public static final int MAX_DEPTH = 32;
    public static final int MAX_NODES = 200_000;
    public static final int MAX_STRING = 65_536;
    private static final Set<String> FIELDS = Set.of("formatVersion", "dataVersion", "kind", "scope",
            "writtenAt", "checksum", "payload");

    private EnvelopeCodec() {}

    public static <T> byte[] encode(Codec<T> codec, String kind, String scope, T value, String writtenAt) {
        try {
            Json payload = codec.encode(new EncodeContext(kind, scope), value);
            validateTree(payload);
            byte[] payloadBytes = CanonicalJson.bytes(payload);
            String checksum = "sha256:" + sha256(payloadBytes);
            Json.Obj root = new Json.Obj(new java.util.LinkedHashMap<>(Map.of(
                    "formatVersion", integer(FORMAT_VERSION),
                    "dataVersion", integer(codec.dataVersion()),
                    "kind", new Json.Str(kind),
                    "scope", new Json.Str(scope),
                    "writtenAt", new Json.Str(writtenAt),
                    "checksum", new Json.Str(checksum),
                    "payload", payload)));
            return CanonicalJson.bytes(root);
        } catch (DataStoreException failure) {
            throw failure;
        } catch (DataCodecException failure) {
            throw invalid("encode", failure.fieldPath());
        } catch (RuntimeException failure) {
            throw invalid("encode", "payload");
        }
    }

    public static <T> DataEnvelope<T> decode(byte[] bytes, Codec<T> codec, String expectedKind,
            String expectedScope) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            throw invalid("parse", "bom");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw invalid("parse", "utf8");
        }
        Json parsed;
        try {
            parsed = CanonicalJson.parse(text);
        } catch (RuntimeException failure) {
            throw invalid("parse", "json");
        }
        if (!(parsed instanceof Json.Obj root)) {
            throw invalid("envelope", "top");
        }
        if (root.fields().size() != 7 || !root.fields().keySet().equals(FIELDS)) {
            throw invalid("envelope", "fields");
        }
        int formatVersion = strictInt(root.fields().get("formatVersion"), "formatVersion");
        int dataVersion = strictInt(root.fields().get("dataVersion"), "dataVersion");
        String kind = strictStr(root.fields().get("kind"), "kind");
        String scope = strictStr(root.fields().get("scope"), "scope");
        String writtenAt = strictStr(root.fields().get("writtenAt"), "writtenAt");
        String checksum = strictStr(root.fields().get("checksum"), "checksum");
        Json payload = root.fields().get("payload");
        if (formatVersion > FORMAT_VERSION) {
            throw new DataStoreException("RTS-DATA-002", "rts.core.data.diag.tooNew", Map.of("formatVersion", String.valueOf(formatVersion)));
        }
        if (formatVersion != FORMAT_VERSION) {
            throw invalid("formatVersion", String.valueOf(formatVersion));
        }
        if (dataVersion > codec.dataVersion()) {
            throw new DataStoreException("RTS-DATA-002", "rts.core.data.diag.tooNew", Map.of("dataVersion", String.valueOf(dataVersion)));
        }
        if (dataVersion < codec.dataVersion()) {
            throw new DataStoreException("RTS-DATA-007", "rts.core.data.diag.migrationRequired", Map.of(
                    "dataVersion", String.valueOf(dataVersion), "expected", String.valueOf(codec.dataVersion())));
        }
        if (!writtenAt.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z")) {
            throw invalid("writtenAt", "format");
        }
        if (!expectedKind.equals(kind) || !expectedScope.equals(scope)) {
            throw invalid("identity", "kind/scope");
        }
        byte[] payloadBytes;
        try {
            validateTree(payload);
            payloadBytes = CanonicalJson.bytes(payload);
        } catch (DataStoreException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invalid("payload", "canonical");
        }
        String actual = "sha256:" + sha256(payloadBytes);
        if (!actual.equals(checksum)) {
            throw new DataStoreException("RTS-DATA-001", "rts.core.data.diag.corrupt", Map.of("field", "checksum"));
        }
        try {
            T decoded = codec.decode(new DecodeContext(kind, scope), payload);
            if (decoded == null) {
                throw invalid("payload", "nullDecoded");
            }
            return new DataEnvelope<>(formatVersion, dataVersion, kind, scope, writtenAt, checksum, decoded);
        } catch (DataCodecException failure) {
            throw new DataStoreException("RTS-DATA-001", "rts.core.data.diag.codec", Map.of("field", failure.fieldPath()));
        } catch (DataStoreException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new DataStoreException("RTS-DATA-001", "rts.core.data.diag.codec", Map.of("field", "payload"));
        }
    }

    public static void validateTree(Json payload) {
        walk(payload, 1, new int[] {0});
    }

    private static void walk(Json value, int depth, int[] nodes) {
        if (depth > MAX_DEPTH) {
            throw limit("depth", String.valueOf(depth));
        }
        if (++nodes[0] > MAX_NODES) {
            throw limit("nodes", String.valueOf(nodes[0]));
        }
        if (value instanceof Json.Str s) {
            if (s.value().length() > MAX_STRING) {
                throw limit("string", String.valueOf(s.value().length()));
            }
        } else if (value instanceof Json.Obj object) {
            for (Map.Entry<String, Json> entry : object.fields().entrySet()) {
                if (entry.getKey().length() > MAX_STRING) {
                    throw limit("string", String.valueOf(entry.getKey().length()));
                }
                walk(entry.getValue(), depth + 1, nodes);
            }
        } else if (value instanceof Json.Arr array) {
            for (Json item : array.items()) {
                walk(item, depth + 1, nodes);
            }
        } else if (value instanceof Json.Num n) {
            if (n.value().signum() == 0 && n.value().scale() == 0 && n.value().toString().startsWith("-")) {
                throw invalid("number", "negativeZero");
            }
        }
    }

    private static Json.Num integer(int value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static int strictInt(Json json, String field) {
        if (!(json instanceof Json.Num n)) {
            throw invalid(field, "type");
        }
        try {
            return n.value().intValueExact();
        } catch (ArithmeticException failure) {
            throw invalid(field, "integer");
        }
    }

    private static String strictStr(Json json, String field) {
        if (!(json instanceof Json.Str s)) {
            throw invalid(field, "type");
        }
        return s.value();
    }

    private static DataStoreException invalid(String field, String detail) {
        return new DataStoreException("RTS-DATA-001", "rts.core.data.diag.corrupt", Map.of("field", field, "detail", detail));
    }

    private static DataStoreException limit(String field, String detail) {
        return new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit", Map.of("field", field, "detail", detail));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
