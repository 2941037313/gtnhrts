package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Strict lp-orders payload codec (dataVersion=1, exact 13 fields, no unknown fields/types). */
public final class LpOrderCodec implements Codec<LpOrderRecord> {

    private static final Set<String> FIELDS = Set.of("orderId", "worldKey", "playerId", "itemKey",
            "originalCount", "remaining", "baselineObserved", "tableRef", "phase", "createdAtTick",
            "submittedAtTick", "lastConfirmedTick", "evidenceRef");

    @Override
    public int dataVersion() {
        return LpCodes.DATA_VERSION;
    }

    @Override
    public Json encode(EncodeContext ctx, LpOrderRecord value) {
        if (ctx == null || value == null) {
            throw new IllegalArgumentException("context/value required");
        }
        Map<String, Json> fields = new LinkedHashMap<>();
        fields.put("orderId", new Json.Str(value.orderId()));
        fields.put("worldKey", new Json.Str(value.worldKey()));
        fields.put("playerId", new Json.Str(value.playerId().toString()));
        fields.put("itemKey", new Json.Str(value.itemKey()));
        fields.put("originalCount", new Json.Num(BigDecimal.valueOf(value.originalCount())));
        fields.put("remaining", new Json.Num(BigDecimal.valueOf(value.remaining())));
        fields.put("baselineObserved", new Json.Num(BigDecimal.valueOf(value.baselineObserved())));
        fields.put("tableRef", new Json.Str(value.tableRef()));
        fields.put("phase", new Json.Str(value.phase().name()));
        fields.put("createdAtTick", new Json.Num(BigDecimal.valueOf(value.createdAtTick())));
        fields.put("submittedAtTick", new Json.Num(BigDecimal.valueOf(value.submittedAtTick())));
        fields.put("lastConfirmedTick", new Json.Num(BigDecimal.valueOf(value.lastConfirmedTick())));
        fields.put("evidenceRef", new Json.Str(value.evidenceRef()));
        return new Json.Obj(fields);
    }

    @Override
    public LpOrderRecord decode(DecodeContext ctx, Json json) {
        if (ctx == null || json == null) {
            throw new DataCodecException("$", "context/json required");
        }
        if (!LpCodes.DATA_KIND.equals(ctx.kind())) {
            throw new DataCodecException("$", "unexpected data kind");
        }
        if (!(json instanceof Json.Obj object)) {
            throw new DataCodecException("$", "object expected");
        }
        Map<String, Json> fields = object.fields();
        for (String key : fields.keySet()) {
            if (!FIELDS.contains(key)) {
                throw new DataCodecException(key, "unknown field");
            }
        }
        for (String key : FIELDS) {
            if (!fields.containsKey(key)) {
                throw new DataCodecException(key, "missing field");
            }
        }
        String orderId = string(fields, "orderId");
        String worldKey = string(fields, "worldKey");
        String playerRaw = string(fields, "playerId");
        UUID playerId;
        try {
            playerId = UUID.fromString(playerRaw);
        } catch (IllegalArgumentException invalid) {
            throw new DataCodecException("playerId", "invalid uuid");
        }
        String itemKey = string(fields, "itemKey");
        int originalCount = intValue(fields, "originalCount");
        int remaining = intValue(fields, "remaining");
        int baselineObserved = intValue(fields, "baselineObserved");
        String tableRef = string(fields, "tableRef");
        LpOrderPhase phase;
        try {
            phase = LpOrderPhase.valueOf(string(fields, "phase"));
        } catch (IllegalArgumentException invalid) {
            throw new DataCodecException("phase", "unknown phase");
        }
        long createdAtTick = longValue(fields, "createdAtTick");
        long submittedAtTick = longValue(fields, "submittedAtTick");
        long lastConfirmedTick = longValue(fields, "lastConfirmedTick");
        String evidenceRef = string(fields, "evidenceRef");
        try {
            return new LpOrderRecord(orderId, worldKey, playerId, itemKey, originalCount, remaining,
                    baselineObserved, tableRef, phase, createdAtTick, submittedAtTick, lastConfirmedTick, evidenceRef);
        } catch (IllegalArgumentException invalid) {
            throw new DataCodecException("$", "invalid order record");
        }
    }

    private static String string(Map<String, Json> fields, String key) {
        Json value = fields.get(key);
        if (!(value instanceof Json.Str text)) {
            throw new DataCodecException(key, "string expected");
        }
        return text.value();
    }

    private static BigDecimal number(Map<String, Json> fields, String key) {
        Json value = fields.get(key);
        if (!(value instanceof Json.Num num)) {
            throw new DataCodecException(key, "number expected");
        }
        return num.value();
    }

    private static int intValue(Map<String, Json> fields, String key) {
        BigDecimal value = number(fields, key);
        if (value.stripTrailingZeros().scale() > 0) {
            throw new DataCodecException(key, "integer expected");
        }
        try {
            return value.intValueExact();
        } catch (ArithmeticException invalid) {
            throw new DataCodecException(key, "int range");
        }
    }

    private static long longValue(Map<String, Json> fields, String key) {
        BigDecimal value = number(fields, key);
        if (value.stripTrailingZeros().scale() > 0) {
            throw new DataCodecException(key, "integer expected");
        }
        try {
            return value.longValueExact();
        } catch (ArithmeticException invalid) {
            throw new DataCodecException(key, "long range");
        }
    }
}
