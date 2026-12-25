package com.gtnhrts.rts.addons.exploration.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class SurveyMigratorTest {

    private static final String SCOPE = "solo/s_legacy-12345678";
    private final SurveyMigrator migrator = new SurveyMigrator();
    private final SurveyCodec codec = new SurveyCodec();

    @Test
    void legacyMeasuredStaysMeasuredAndLegacyPredictionGetsExplicitLegacyProvenance() {
        List<Json> oldDeposits = new ArrayList<>();
        oldDeposits.add(deposit("old-measured", "VEIN", 0, "gt:iron_ore", "MEASURED", 2, 10, 20,
                "legacy-survey", null, null));
        oldDeposits.add(deposit("old-prediction", "VEIN", 0, "gt:gold_ore", "PREDICTED", 0, 1, 2,
                "legacy-oresim-cache", null, null));
        oldDeposits.add(deposit("old-depleted", "OIL_FIELD", 0, "fluid:oil", "DEPLETED", 3, 5, 15,
                "legacy-survey", 101.25, 1.5));
        Json legacy = root(0, SCOPE, 0, 5, oldDeposits);

        SurveySnapshot migrated = migrator.migrateSnapshot(legacy);
        assertEquals(SCOPE, migrated.scope());
        assertEquals(0, migrated.dimension());
        assertEquals(5, migrated.revision());
        assertEquals(List.of("old-depleted", "old-measured", "old-prediction"),
                migrated.deposits().stream().map(Deposit::id).toList());
        assertTrue(migrated.evidence().isEmpty());
        assertTrue(migrated.scans().isEmpty());

        Deposit measured = migrated.deposit("old-measured").orElseThrow();
        assertEquals(EvidenceGrade.MEASURED, measured.grade());
        assertNull(measured.modelId());
        assertNull(measured.depletionReason());
        Deposit prediction = migrated.deposit("old-prediction").orElseThrow();
        assertEquals(EvidenceGrade.PREDICTED, prediction.grade());
        assertEquals(SurveyMigrator.LEGACY_MODEL_ID, prediction.modelId());
        assertEquals(SurveyMigrator.LEGACY_MODEL_VERSION, prediction.modelVersion());
        assertEquals(SurveyMigrator.LEGACY_MODEL_DIGEST, prediction.modelDigest());
        assertEquals("legacy-oresim-cache", prediction.source());
        assertEquals(EvidenceGrade.DEPLETED, migrated.deposit("old-depleted").orElseThrow().grade());
        assertEquals(SurveyMigrator.LEGACY_DEPLETION_REASON,
                migrated.deposit("old-depleted").orElseThrow().depletionReason());
        Deposit oil = migrated.deposit("old-depleted").orElseThrow();
        assertEquals(DepositKind.OIL_FIELD, oil.kind());
        assertEquals("fluid:oil", oil.primaryKey());
        assertEquals(101.25, oil.pressureKpa());
        assertEquals(1.5, oil.yieldMbPerTick());
        assertEquals(List.of("old-depleted"), migrated.needsRecheck(2_000, 30));
    }

    @Test
    void migratedPayloadIsStrictCurrentVersionAndRoundTripsThroughCodec() {
        List<Json> oldDeposits = new ArrayList<>();
        oldDeposits.add(deposit("old-measured", "VEIN", 2, "gt:iron_ore", "MEASURED", 2, 10, 20,
                "legacy-survey", null, null));
        Json legacy = root(0, SCOPE, 2, 7, oldDeposits);
        SurveySnapshot migrated = migrator.migrateSnapshot(legacy);
        Json current = migrator.migrate(legacy);
        SurveySnapshot decoded = codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), current);
        assertEquals(migrated, decoded);
        assertEquals(2, decoded.dimension());
        assertEquals(new BigDecimal(1), ((Json.Num) ((Json.Obj) current).fields().get("formatVersion")).value());
        assertThrows(DataCodecException.class, () -> migrator.migrate(current));
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), legacy));
    }

    @Test
    void legacyUnknownFieldAndBadVersionAreRejectedWithoutGuesswork() {
        Map<String, Json> broken = new LinkedHashMap<>(((Json.Obj) root(0, SCOPE, 0, 1, List.of())).fields());
        broken.put("unexpected", new Json.Str("x"));
        assertThrows(DataCodecException.class, () -> migrator.migrateSnapshot(new Json.Obj(broken)));
        assertThrows(DataCodecException.class,
                () -> migrator.migrateSnapshot(root(1, SCOPE, 0, 1, List.of())));
        Map<String, Json> wrongType = new LinkedHashMap<>(((Json.Obj) root(0, SCOPE, 0, 1, List.of())).fields());
        wrongType.put("dimension", new Json.Str("0"));
        assertThrows(DataCodecException.class, () -> migrator.migrateSnapshot(new Json.Obj(wrongType)));
    }

    private static Json root(int version, String scope, int dimension, long revision, List<Json> deposits) {
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("formatVersion", integer(version));
        root.put("scope", new Json.Str(scope));
        root.put("dimension", integer(dimension));
        root.put("revision", integer(revision));
        root.put("deposits", new Json.Arr(deposits));
        return new Json.Obj(root);
    }

    private static Json deposit(String id, String kind, int dimension, String key, String grade, int samples,
            long first, long last, String source, Double pressure, Double yield) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("id", new Json.Str(id));
        out.put("kind", new Json.Str(kind));
        out.put("dimension", integer(dimension));
        Map<String, Json> box = new LinkedHashMap<>();
        box.put("minX", integer(0));
        box.put("minY", integer(10));
        box.put("minZ", integer(0));
        box.put("maxX", integer(3));
        box.put("maxY", integer(13));
        box.put("maxZ", integer(3));
        out.put("bounds", new Json.Obj(box));
        out.put("key", new Json.Str(key));
        out.put("grade", new Json.Str(grade));
        out.put("samples", integer(samples));
        out.put("firstSeenTick", integer(first));
        out.put("lastSeenTick", integer(last));
        out.put("source", new Json.Str(source));
        out.put("pressureKpa", pressure == null ? new Json.Nil() : new Json.Num(BigDecimal.valueOf(pressure)));
        out.put("yieldMbPerTick", yield == null ? new Json.Nil() : new Json.Num(BigDecimal.valueOf(yield)));
        return new Json.Obj(out);
    }

    private static Json integer(long value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }
}
