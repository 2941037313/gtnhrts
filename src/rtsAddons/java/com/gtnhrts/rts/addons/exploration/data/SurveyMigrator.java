package com.gtnhrts.rts.addons.exploration.data;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Explicit, one-shot migration from the pre-release survey payload (format 0) to current
 * format 1. P009 rejects older dataVersion with {@code RTS-DATA-007} rather than overwriting
 * it; this helper only transforms a backed-up payload supplied by the caller.
 *
 * <p>Format 0 had holes-only {@code formatVersion,scope,dimension,revision,deposits}; a deposit
 * had a single {@code key}. It had no evidence list, scan list or prediction model proof.
 * A format-0 PREDICTED record is kept predicted with explicit
 * {@code legacy-survey-v0} provenance and never becomes measured/inferred. DEPLETED records
 * receive the explicit legacy reason marker. No source file is read or written here.</p>
 */
public final class SurveyMigrator {

    public static final int LEGACY_FORMAT_VERSION = 0;
    public static final String LEGACY_MODEL_ID = "legacy-survey-v0";
    public static final String LEGACY_MODEL_VERSION = "0";
    public static final String LEGACY_MODEL_DIGEST = "legacy-v0-migrated";
    public static final String LEGACY_DEPLETION_REASON = "legacy-depleted-needs-recheck";

    private static final Set<String> LEGACY_ROOT_KEYS = Set.of(
            "formatVersion", "scope", "dimension", "revision", "deposits");
    private static final Set<String> LEGACY_DEPOSIT_KEYS = Set.of(
            "id", "kind", "dimension", "bounds", "key", "grade", "samples", "firstSeenTick",
            "lastSeenTick", "source", "pressureKpa", "yieldMbPerTick");
    private static final Set<String> BOX_KEYS = Set.of("minX", "minY", "minZ", "maxX", "maxY", "maxZ");
    private static final int MAX_DEPOSITS = 20_000;

    private final SurveyCodec codec = new SurveyCodec();

    /** Migrates a format-0 payload into the current format-1 JSON payload. */
    public Json migrate(Json legacyPayload) {
        return encode(migrateSnapshot(legacyPayload));
    }

    /** Decodes a format-0 payload into the current immutable snapshot model. */
    public SurveySnapshot migrateSnapshot(Json legacyPayload) {
        Map<String, Json> root = object(legacyPayload, "$", LEGACY_ROOT_KEYS);
        int version = intNum(root.get("formatVersion"), "formatVersion");
        if (version != LEGACY_FORMAT_VERSION) {
            throw new DataCodecException("formatVersion", "only legacy survey format 0 is accepted");
        }
        String scope = string(root.get("scope"), "scope", 256);
        int dimension = intNum(root.get("dimension"), "dimension");
        long revision = longNum(root.get("revision"), "revision");
        List<Json> legacyDeposits = array(root.get("deposits"), "deposits", MAX_DEPOSITS);
        List<Deposit> deposits = new ArrayList<>(legacyDeposits.size());
        for (int index = 0; index < legacyDeposits.size(); index++) {
            deposits.add(migrateDeposit(legacyDeposits.get(index), "deposits[" + index + "]"));
        }
        try {
            return new SurveySnapshot(scope, dimension, revision, deposits, List.of(), List.of());
        } catch (RuntimeException invalid) {
            throw new DataCodecException("$", "legacy survey invariant failed");
        }
    }

    /** Encodes a current snapshot with the current codec; used after successful migration. */
    public Json encode(SurveySnapshot snapshot) {
        return codec.encode(new EncodeContext(SurveyCodec.KIND, snapshot.scope()), snapshot);
    }

    private static Deposit migrateDeposit(Json json, String path) {
        Map<String, Json> out = object(json, path, LEGACY_DEPOSIT_KEYS);
        String id = string(out.get("id"), path + ".id", 160);
        DepositKind kind = enumValue(DepositKind.class, out.get("kind"), path + ".kind");
        int dimension = intNum(out.get("dimension"), path + ".dimension");
        ScanScope bounds = box(out.get("bounds"), path + ".bounds");
        String key = string(out.get("key"), path + ".key", 256);
        EvidenceGrade grade = enumValue(EvidenceGrade.class, out.get("grade"), path + ".grade");
        int samples = intNum(out.get("samples"), path + ".samples");
        long firstSeen = longNum(out.get("firstSeenTick"), path + ".firstSeenTick");
        long lastSeen = longNum(out.get("lastSeenTick"), path + ".lastSeenTick");
        String source = string(out.get("source"), path + ".source", 256);
        Double pressure = nullableNumber(out.get("pressureKpa"), path + ".pressureKpa");
        Double yield = nullableNumber(out.get("yieldMbPerTick"), path + ".yieldMbPerTick");
        String oreKey = kind == DepositKind.VEIN ? key : null;
        String fluidKey = kind == DepositKind.OIL_FIELD ? key : null;
        String modelId = grade == EvidenceGrade.PREDICTED ? LEGACY_MODEL_ID : null;
        String modelVersion = grade == EvidenceGrade.PREDICTED ? LEGACY_MODEL_VERSION : null;
        String modelDigest = grade == EvidenceGrade.PREDICTED ? LEGACY_MODEL_DIGEST : null;
        String depletionReason = grade == EvidenceGrade.DEPLETED ? LEGACY_DEPLETION_REASON : null;
        try {
            return new Deposit(id, kind, dimension, bounds, oreKey, fluidKey, grade, samples,
                    firstSeen, lastSeen, source, pressure, yield, modelId, modelVersion, modelDigest,
                    depletionReason);
        } catch (RuntimeException invalid) {
            throw new DataCodecException(path, "invalid legacy deposit");
        }
    }

    private static ScanScope box(Json json, String path) {
        Map<String, Json> out = object(json, path, BOX_KEYS);
        try {
            return new ScanScope(intNum(out.get("minX"), path + ".minX"), intNum(out.get("minY"), path + ".minY"),
                    intNum(out.get("minZ"), path + ".minZ"), intNum(out.get("maxX"), path + ".maxX"),
                    intNum(out.get("maxY"), path + ".maxY"), intNum(out.get("maxZ"), path + ".maxZ"));
        } catch (RuntimeException invalid) {
            if (invalid instanceof DataCodecException codecFailure) {
                throw codecFailure;
            }
            throw new DataCodecException(path, "invalid legacy box");
        }
    }

    private static Map<String, Json> object(Json json, String path, Set<String> keys) {
        if (!(json instanceof Json.Obj obj)) {
            throw new DataCodecException(path, "expected object");
        }
        if (!obj.fields().keySet().equals(keys)) {
            throw new DataCodecException(path, "missing or unknown fields");
        }
        return obj.fields();
    }

    private static List<Json> array(Json json, String path, int maximum) {
        if (!(json instanceof Json.Arr arr)) {
            throw new DataCodecException(path, "expected array");
        }
        if (arr.items().size() > maximum) {
            throw new DataCodecException(path, "array exceeds limit");
        }
        return arr.items();
    }

    private static String string(Json json, String path, int maxLength) {
        if (!(json instanceof Json.Str str)) {
            throw new DataCodecException(path, "expected string");
        }
        if (str.value().length() > maxLength) {
            throw new DataCodecException(path, "string too long");
        }
        return str.value();
    }

    private static Double nullableNumber(Json json, String path) {
        if (json instanceof Json.Nil) {
            return null;
        }
        if (!(json instanceof Json.Num num)) {
            throw new DataCodecException(path, "expected number or null");
        }
        double value = num.value().doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new DataCodecException(path, "non-finite number");
        }
        return value;
    }

    private static int intNum(Json json, String path) {
        long value = longNum(json, path);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new DataCodecException(path, "integer out of range");
        }
        return (int) value;
    }

    private static long longNum(Json json, String path) {
        if (!(json instanceof Json.Num num)) {
            throw new DataCodecException(path, "expected integer");
        }
        try {
            BigInteger value = num.value().toBigIntegerExact();
            return value.longValueExact();
        } catch (ArithmeticException failure) {
            throw new DataCodecException(path, "integer out of range");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Json json, String path) {
        String text = string(json, path, 128);
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException failure) {
            throw new DataCodecException(path, "unknown enum value");
        }
    }
}
