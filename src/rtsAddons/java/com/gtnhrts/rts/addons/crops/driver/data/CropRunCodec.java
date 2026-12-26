package com.gtnhrts.rts.addons.crops.driver.data;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.core.store.FailurePolicy;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.KindSpec;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict schemaVersion-1 JSON codec; corrupt/too-new data is rejected for quarantine, never overwritten. */
public final class CropRunCodec implements Codec<CropRunRecord> {
    public static final int VERSION = 1;
    public static final String KIND = "crops-run";
    public static final String OWNER = "crops";
    private static final Set<String> ROOT = Set.of("schemaVersion", "taskId", "planId", "completedRounds",
            "replans", "noProgressRounds", "waitStartedTick", "updatedAtTick");
    private static final int MAX_ROUNDS = 4096;

    @Override public int dataVersion() { return VERSION; }

    public static KindSpec kindSpec() {
        return new KindSpec(KIND, Set.of(ScopeKind.SOLO, ScopeKind.MULTIPLAYER, ScopeKind.PLAYER, ScopeKind.GLOBAL),
                false, FailurePolicy.QUARANTINE, OWNER, true, 2L * 1024L * 1024L, 2);
    }

    public static void register(KindRegistry registry) {
        registry.register(kindSpec());
    }

    @Override
    public Json encode(EncodeContext ctx, CropRunRecord value) {
        if (value == null) throw new DataCodecException("value", "run record is null");
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("schemaVersion", num(value.schemaVersion()));
        root.put("taskId", new Json.Str(value.taskId()));
        root.put("planId", new Json.Str(value.planId()));
        List<Json> rounds = new ArrayList<>();
        for (Integer index : value.completedRounds()) rounds.add(num(index));
        root.put("completedRounds", new Json.Arr(rounds));
        root.put("replans", num(value.replans()));
        root.put("noProgressRounds", num(value.noProgressRounds()));
        root.put("waitStartedTick", num(value.waitStartedTick()));
        root.put("updatedAtTick", num(value.updatedAtTick()));
        return new Json.Obj(root);
    }

    @Override
    public CropRunRecord decode(DecodeContext ctx, Json json) {
        Map<String, Json> root = object(json, "root", ROOT);
        int version = (int) longNum(root.get("schemaVersion"), "schemaVersion");
        if (version != VERSION) throw new DataCodecException("schemaVersion", "unsupported or too-new run record");
        String taskId = text(root.get("taskId"), "taskId", 128);
        String planId = text(root.get("planId"), "planId", 128);
        Json roundsJson = root.get("completedRounds");
        if (!(roundsJson instanceof Json.Arr arr) || arr.items().size() > MAX_ROUNDS) {
            throw new DataCodecException("completedRounds", "expected bounded array");
        }
        List<Integer> rounds = new ArrayList<>();
        int index = 0;
        for (Json item : arr.items()) {
            long value = longNum(item, "completedRounds[" + index + "]");
            if (value < 0 || value > MAX_ROUNDS) throw new DataCodecException("completedRounds[" + index + "]", "out of range");
            rounds.add((int) value);
            index++;
        }
        try {
            return new CropRunRecord(version, taskId, planId, rounds, intNum(root.get("replans"), "replans"),
                    intNum(root.get("noProgressRounds"), "noProgressRounds"),
                    longNum(root.get("waitStartedTick"), "waitStartedTick"),
                    longNum(root.get("updatedAtTick"), "updatedAtTick"));
        } catch (RuntimeException invalid) {
            throw new DataCodecException("record", "run record invariant failed");
        }
    }

    private static Json num(long value) { return new Json.Num(BigDecimal.valueOf(value)); }

    private static long longNum(Json json, String path) {
        if (!(json instanceof Json.Num num) || num.value().scale() > 0
                || num.value().compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0
                || num.value().compareTo(BigDecimal.ZERO) < 0) {
            throw new DataCodecException(path, "expected non-negative integer");
        }
        try {
            return num.value().longValueExact();
        } catch (ArithmeticException overflow) {
            throw new DataCodecException(path, "integer out of range");
        }
    }

    private static int intNum(Json json, String path) {
        long value = longNum(json, path);
        if (value > 1_000_000) throw new DataCodecException(path, "integer out of range");
        return (int) value;
    }

    private static String text(Json json, String path, int max) {
        if (!(json instanceof Json.Str str) || str.value().isBlank() || str.value().length() > max
                || !str.value().equals(str.value().strip())) {
            throw new DataCodecException(path, "invalid string");
        }
        return str.value();
    }

    private static Map<String, Json> object(Json json, String path, Set<String> keys) {
        if (!(json instanceof Json.Obj obj) || !obj.fields().keySet().equals(keys)) {
            throw new DataCodecException(path, "expected object with exact fields");
        }
        return obj.fields();
    }
}
