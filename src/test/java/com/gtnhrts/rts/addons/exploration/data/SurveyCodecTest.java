package com.gtnhrts.rts.addons.exploration.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class SurveyCodecTest {

    private static final String SCOPE = "solo/s_surveycodec-12345678";
    private final SurveyCodec codec = new SurveyCodec();

    private SurveySnapshot richSnapshot() {
        Deposit vein = ExplorationFixture.measured("vein-1", ExplorationFixture.ORE, 2, 10, 30);
        Deposit oil = new Deposit("oil-1", DepositKind.OIL_FIELD, 0, ExplorationFixture.VEIN_BOX, null,
                "fluid:oil", EvidenceGrade.INFERRED, 1, 12, 28, "seep-rule", 101.5, 2.25,
                null, null, null, null);
        Deposit prediction = ExplorationFixture.predicted("pred-1", ExplorationFixture.OTHER_ORE, 14, 15);
        OreEvidence evidence = ExplorationFixture.measuredEvidence("ev-1", "vein-1",
                new BlockPos(1, 11, 1), ExplorationFixture.ORE, 20);
        ScanResult scan = new ScanResult(SCOPE, 0, ExplorationFixture.VEIN_BOX, 30, 7, 64, 64, 64, 0, 0,
                false, true, List.of(evidence), List.of());
        return new SurveySnapshot(SCOPE, 0, 9, List.of(prediction, oil, vein), List.of(evidence), List.of(scan));
    }

    @Test
    void richSnapshotRoundTripsAndPreservesAllOptionalFields() {
        SurveySnapshot snapshot = richSnapshot();
        Json encoded = codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), snapshot);
        SurveySnapshot decoded = codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), encoded);
        assertEquals(snapshot, decoded);
        assertEquals(3, decoded.deposits().size());
        assertEquals(101.5, decoded.deposit("oil-1").orElseThrow().pressureKpa());
        assertEquals(2.25, decoded.deposit("oil-1").orElseThrow().yieldMbPerTick());
        assertEquals(EvidenceGrade.PREDICTED, decoded.deposit("pred-1").orElseThrow().grade());
        assertEquals("test-model", decoded.deposit("pred-1").orElseThrow().modelId());
        assertEquals(EvidenceGrade.MEASURED, decoded.evidence().get(0).grade());
        assertEquals(Confidence.OBSERVED, decoded.evidence().get(0).confidence());
        assertEquals(64, decoded.scans().get(0).maxBlocks());
        assertEquals(snapshot, codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE),
                codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), decoded)));
    }

    @Test
    void emptySnapshotRoundTrips() {
        SurveySnapshot empty = new SurveySnapshot(SCOPE, 3, 0, List.of(), List.of(), List.of());
        Json encoded = codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), empty);
        assertEquals(empty, codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), encoded));
    }

    @Test
    void wrongContextAndUnsupportedVersionAreRejected() {
        SurveySnapshot snapshot = richSnapshot();
        assertThrows(DataCodecException.class,
                () -> codec.encode(new EncodeContext(SurveyCodec.KIND, "solo/s_other-00000000"), snapshot));
        assertThrows(DataCodecException.class,
                () -> codec.encode(new EncodeContext("other-kind", SCOPE), snapshot));
        Json good = codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), snapshot);
        Map<String, Json> wrongScope = copy((Json.Obj) good);
        wrongScope.put("scope", new Json.Str("solo/s_other-00000000"));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(wrongScope)));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext("other-kind", SCOPE), good));
        Map<String, Json> newer = copy((Json.Obj) good);
        newer.put("formatVersion", new Json.Num(BigDecimal.valueOf(2)));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(newer)));
        Map<String, Json> older = copy((Json.Obj) good);
        older.put("formatVersion", new Json.Num(BigDecimal.ZERO));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(older)));
    }

    @Test
    void unknownMissingOrWronglyTypedFieldsFailClosedWithPath() {
        Json good = codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), richSnapshot());
        Map<String, Json> extra = copy((Json.Obj) good);
        extra.put("unexpected", new Json.Str("x"));
        DataCodecException extraFailure = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(extra)));
        assertEquals("$", extraFailure.fieldPath());

        Map<String, Json> missing = copy((Json.Obj) good);
        missing.remove("evidence");
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(missing)));

        Map<String, Json> wrongType = copy((Json.Obj) good);
        wrongType.put("revision", new Json.Str("9"));
        assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(wrongType)));

        List<Json> deposits = new ArrayList<>(
                ((Json.Arr) ((Json.Obj) good).fields().get("deposits")).items());
        Map<String, Json> firstDeposit = copy((Json.Obj) deposits.get(0));
        firstDeposit.put("grade", new Json.Str("GUESSED"));
        deposits.set(0, new Json.Obj(firstDeposit));
        Map<String, Json> badGrade = copy((Json.Obj) good);
        badGrade.put("deposits", new Json.Arr(deposits));
        DataCodecException gradeFailure = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(badGrade)));
        assertTrue(gradeFailure.fieldPath().startsWith("deposits[0].grade"));
    }

    @Test
    void codecRejectsRecordThatBreaksDomainInvariant() {
        SurveySnapshot snapshot = richSnapshot();
        Map<String, Json> encoded = copy((Json.Obj) codec.encode(new EncodeContext(SurveyCodec.KIND, SCOPE), snapshot));
        encoded.put("dimension", new Json.Num(BigDecimal.valueOf(4)));
        DataCodecException failure = assertThrows(DataCodecException.class,
                () -> codec.decode(new DecodeContext(SurveyCodec.KIND, SCOPE), new Json.Obj(encoded)));
        assertEquals("$", failure.fieldPath());
    }

    private static Map<String, Json> copy(Json.Obj source) {
        return new LinkedHashMap<>(source.fields());
    }
}
