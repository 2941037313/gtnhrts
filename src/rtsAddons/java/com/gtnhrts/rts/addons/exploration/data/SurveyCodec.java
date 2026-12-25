package com.gtnhrts.rts.addons.exploration.data;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Strict, versioned JSON-tree codec for survey snapshots. Unknown/missing fields, wrong JSON
 * types and broken domain invariants are rejected with a field path; nothing is clamped or
 * silently repaired. Number encoding is Gson-2.2.4 compatible because only the JDK value tree
 * is produced here.
 */
public final class SurveyCodec implements Codec<SurveySnapshot> {

    public static final int DATA_VERSION = 1;
    public static final String KIND = "survey";

    private static final Set<String> ROOT_KEYS = Set.of(
            "formatVersion", "scope", "dimension", "revision", "deposits", "evidence", "scans");
    private static final Set<String> BOX_KEYS = Set.of(
            "minX", "minY", "minZ", "maxX", "maxY", "maxZ");
    private static final Set<String> DEPOSIT_KEYS = Set.of(
            "id", "kind", "dimension", "bounds", "oreKey", "fluidKey", "grade", "samples",
            "firstSeenTick", "lastSeenTick", "source", "pressureKpa", "yieldMbPerTick",
            "modelId", "modelVersion", "modelDigest", "depletionReason");
    private static final Set<String> EVIDENCE_KEYS = Set.of(
            "id", "depositId", "dimension", "pos", "oreKey", "grade", "confidence", "samples",
            "observedAtTick", "worldRevision", "source", "playerId");
    private static final Set<String> POS_KEYS = Set.of("x", "y", "z");
    private static final Set<String> SCAN_KEYS = Set.of(
            "scope", "dimension", "box", "observedAtTick", "worldRevision", "maxBlocks",
            "consideredBlocks", "scannedBlocks", "skippedBlocks", "unloadedBlocks",
            "budgetExhausted", "complete", "hits", "diagnostics");
    private static final int MAX_DEPOSITS = 20_000;
    private static final int MAX_EVIDENCE = 65_536;
    private static final int MAX_SCANS = 20_000;
    private static final int MAX_HITS = 65_536;
    private static final int MAX_DIAGNOSTICS = 64;

    @Override
    public int dataVersion() {
        return DATA_VERSION;
    }

    @Override
    public Json encode(EncodeContext ctx, SurveySnapshot value) {
        if (ctx == null) {
            throw new DataCodecException("$", "encode context is required");
        }
        if (value == null) {
            throw new DataCodecException("$", "survey snapshot is required");
        }
        if (!KIND.equals(ctx.kind())) {
            throw new DataCodecException("kind", "survey codec cannot encode another kind");
        }
        if (!value.scope().equals(ctx.scope())) {
            throw new DataCodecException("scope", "snapshot scope does not match the data key");
        }
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("formatVersion", integer(DATA_VERSION));
        root.put("scope", new Json.Str(value.scope()));
        root.put("dimension", integer(value.dimension()));
        root.put("revision", integer(value.revision()));
        List<Json> deposits = new ArrayList<>();
        for (Deposit deposit : value.deposits()) {
            deposits.add(encodeDeposit(deposit));
        }
        root.put("deposits", new Json.Arr(deposits));
        List<Json> evidence = new ArrayList<>();
        for (OreEvidence item : value.evidence()) {
            evidence.add(encodeEvidence(item));
        }
        root.put("evidence", new Json.Arr(evidence));
        List<Json> scans = new ArrayList<>();
        for (ScanResult scan : value.scans()) {
            scans.add(encodeScan(scan));
        }
        root.put("scans", new Json.Arr(scans));
        return new Json.Obj(root);
    }

    @Override
    public SurveySnapshot decode(DecodeContext ctx, Json json) {
        if (ctx == null) {
            throw new DataCodecException("$", "decode context is required");
        }
        Map<String, Json> root = object(json, "$", ROOT_KEYS);
        int version = intNum(root.get("formatVersion"), "formatVersion");
        if (version != DATA_VERSION) {
            throw new DataCodecException("formatVersion", "unsupported survey schema version");
        }
        String scope = string(root.get("scope"), "scope", 256);
        if (!KIND.equals(ctx.kind())) {
            throw new DataCodecException("kind", "survey payload belongs to another kind");
        }
        if (!scope.equals(ctx.scope())) {
            throw new DataCodecException("scope", "snapshot scope does not match the data key");
        }
        int dimension = intNum(root.get("dimension"), "dimension");
        long revision = longNum(root.get("revision"), "revision");
        List<Json> depositJson = array(root.get("deposits"), "deposits", MAX_DEPOSITS);
        List<Deposit> deposits = new ArrayList<>(depositJson.size());
        for (int index = 0; index < depositJson.size(); index++) {
            deposits.add(decodeDeposit(depositJson.get(index), "deposits[" + index + "]"));
        }
        List<Json> evidenceJson = array(root.get("evidence"), "evidence", MAX_EVIDENCE);
        List<OreEvidence> evidence = new ArrayList<>(evidenceJson.size());
        for (int index = 0; index < evidenceJson.size(); index++) {
            evidence.add(decodeEvidence(evidenceJson.get(index), "evidence[" + index + "]"));
        }
        List<Json> scanJson = array(root.get("scans"), "scans", MAX_SCANS);
        List<ScanResult> scans = new ArrayList<>(scanJson.size());
        for (int index = 0; index < scanJson.size(); index++) {
            scans.add(decodeScan(scanJson.get(index), "scans[" + index + "]"));
        }
        try {
            return new SurveySnapshot(scope, dimension, revision, deposits, evidence, scans);
        } catch (RuntimeException invalid) {
            throw new DataCodecException("$", "survey snapshot invariant failed");
        }
    }

    // ── encoding ─────────────────────────────────────────────────────────────

    private static Json encodeDeposit(Deposit deposit) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("id", new Json.Str(deposit.id()));
        out.put("kind", new Json.Str(deposit.kind().name()));
        out.put("dimension", integer(deposit.dimension()));
        out.put("bounds", encodeBox(deposit.bounds()));
        out.put("oreKey", nullableString(deposit.oreKey()));
        out.put("fluidKey", nullableString(deposit.fluidKey()));
        out.put("grade", new Json.Str(deposit.grade().name()));
        out.put("samples", integer(deposit.samples()));
        out.put("firstSeenTick", integer(deposit.firstSeenTick()));
        out.put("lastSeenTick", integer(deposit.lastSeenTick()));
        out.put("source", new Json.Str(deposit.source()));
        out.put("pressureKpa", nullableNumber(deposit.pressureKpa()));
        out.put("yieldMbPerTick", nullableNumber(deposit.yieldMbPerTick()));
        out.put("modelId", nullableString(deposit.modelId()));
        out.put("modelVersion", nullableString(deposit.modelVersion()));
        out.put("modelDigest", nullableString(deposit.modelDigest()));
        out.put("depletionReason", nullableString(deposit.depletionReason()));
        return new Json.Obj(out);
    }

    private static Json encodeEvidence(OreEvidence item) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("id", new Json.Str(item.id()));
        out.put("depositId", nullableString(item.depositId()));
        out.put("dimension", integer(item.dimension()));
        out.put("pos", encodePos(item.pos()));
        out.put("oreKey", new Json.Str(item.oreKey()));
        out.put("grade", new Json.Str(item.grade().name()));
        out.put("confidence", new Json.Str(item.confidence().name()));
        out.put("samples", integer(item.samples()));
        out.put("observedAtTick", integer(item.observedAtTick()));
        out.put("worldRevision", integer(item.worldRevision()));
        out.put("source", new Json.Str(item.source()));
        out.put("playerId", nullableString(item.playerId()));
        return new Json.Obj(out);
    }

    private static Json encodeScan(ScanResult scan) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("scope", new Json.Str(scan.scope()));
        out.put("dimension", integer(scan.dimension()));
        out.put("box", encodeBox(scan.box()));
        out.put("observedAtTick", integer(scan.observedAtTick()));
        out.put("worldRevision", integer(scan.worldRevision()));
        out.put("maxBlocks", integer(scan.maxBlocks()));
        out.put("consideredBlocks", integer(scan.consideredBlocks()));
        out.put("scannedBlocks", integer(scan.scannedBlocks()));
        out.put("skippedBlocks", integer(scan.skippedBlocks()));
        out.put("unloadedBlocks", integer(scan.unloadedBlocks()));
        out.put("budgetExhausted", new Json.Bool(scan.budgetExhausted()));
        out.put("complete", new Json.Bool(scan.complete()));
        List<Json> hits = new ArrayList<>();
        for (OreEvidence hit : scan.hits()) {
            hits.add(encodeEvidence(hit));
        }
        out.put("hits", new Json.Arr(hits));
        List<Json> diagnostics = new ArrayList<>();
        for (String code : scan.diagnostics()) {
            diagnostics.add(new Json.Str(code));
        }
        out.put("diagnostics", new Json.Arr(diagnostics));
        return new Json.Obj(out);
    }

    private static Json encodeBox(ScanScope box) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("minX", integer(box.minX()));
        out.put("minY", integer(box.minY()));
        out.put("minZ", integer(box.minZ()));
        out.put("maxX", integer(box.maxX()));
        out.put("maxY", integer(box.maxY()));
        out.put("maxZ", integer(box.maxZ()));
        return new Json.Obj(out);
    }

    private static Json encodePos(BlockPos pos) {
        Map<String, Json> out = new LinkedHashMap<>();
        out.put("x", integer(pos.x()));
        out.put("y", integer(pos.y()));
        out.put("z", integer(pos.z()));
        return new Json.Obj(out);
    }

    private static Json integer(long value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static Json nullableString(String value) {
        return value == null ? new Json.Nil() : new Json.Str(value);
    }

    private static Json nullableNumber(Double value) {
        return value == null ? new Json.Nil() : new Json.Num(BigDecimal.valueOf(value));
    }

    // ── decoding ─────────────────────────────────────────────────────────────

    private static Deposit decodeDeposit(Json json, String path) {
        Map<String, Json> out = object(json, path, DEPOSIT_KEYS);
        String id = string(out.get("id"), path + ".id", 160);
        DepositKind kind = enumValue(DepositKind.class, out.get("kind"), path + ".kind");
        int dimension = intNum(out.get("dimension"), path + ".dimension");
        ScanScope bounds = decodeBox(out.get("bounds"), path + ".bounds");
        String oreKey = nullableString(out.get("oreKey"), path + ".oreKey", 256);
        String fluidKey = nullableString(out.get("fluidKey"), path + ".fluidKey", 256);
        EvidenceGrade grade = enumValue(EvidenceGrade.class, out.get("grade"), path + ".grade");
        int samples = intNum(out.get("samples"), path + ".samples");
        long firstSeen = longNum(out.get("firstSeenTick"), path + ".firstSeenTick");
        long lastSeen = longNum(out.get("lastSeenTick"), path + ".lastSeenTick");
        String source = string(out.get("source"), path + ".source", 256);
        Double pressure = nullableNumber(out.get("pressureKpa"), path + ".pressureKpa");
        Double yield = nullableNumber(out.get("yieldMbPerTick"), path + ".yieldMbPerTick");
        String modelId = nullableString(out.get("modelId"), path + ".modelId", 128);
        String modelVersion = nullableString(out.get("modelVersion"), path + ".modelVersion", 128);
        String modelDigest = nullableString(out.get("modelDigest"), path + ".modelDigest", 256);
        String depletionReason = nullableString(out.get("depletionReason"), path + ".depletionReason", 512);
        try {
            return new Deposit(id, kind, dimension, bounds, oreKey, fluidKey, grade, samples, firstSeen,
                    lastSeen, source, pressure, yield, modelId, modelVersion, modelDigest, depletionReason);
        } catch (RuntimeException invalid) {
            throw new DataCodecException(path, "invalid deposit");
        }
    }

    private static OreEvidence decodeEvidence(Json json, String path) {
        Map<String, Json> out = object(json, path, EVIDENCE_KEYS);
        String id = string(out.get("id"), path + ".id", 160);
        String depositId = nullableString(out.get("depositId"), path + ".depositId", 160);
        int dimension = intNum(out.get("dimension"), path + ".dimension");
        BlockPos pos = decodePos(out.get("pos"), path + ".pos");
        String oreKey = string(out.get("oreKey"), path + ".oreKey", 256);
        EvidenceGrade grade = enumValue(EvidenceGrade.class, out.get("grade"), path + ".grade");
        Confidence confidence = enumValue(Confidence.class, out.get("confidence"), path + ".confidence");
        int samples = intNum(out.get("samples"), path + ".samples");
        long observedAt = longNum(out.get("observedAtTick"), path + ".observedAtTick");
        long worldRevision = longNum(out.get("worldRevision"), path + ".worldRevision");
        String source = string(out.get("source"), path + ".source", 256);
        String playerId = nullableString(out.get("playerId"), path + ".playerId", 128);
        try {
            return new OreEvidence(id, depositId, dimension, pos, oreKey, grade, confidence, samples,
                    observedAt, worldRevision, source, playerId);
        } catch (RuntimeException invalid) {
            throw new DataCodecException(path, "invalid ore evidence");
        }
    }

    private static ScanResult decodeScan(Json json, String path) {
        Map<String, Json> out = object(json, path, SCAN_KEYS);
        String scope = string(out.get("scope"), path + ".scope", 256);
        int dimension = intNum(out.get("dimension"), path + ".dimension");
        ScanScope box = decodeBox(out.get("box"), path + ".box");
        long observedAt = longNum(out.get("observedAtTick"), path + ".observedAtTick");
        long worldRevision = longNum(out.get("worldRevision"), path + ".worldRevision");
        int maxBlocks = intNum(out.get("maxBlocks"), path + ".maxBlocks");
        int considered = intNum(out.get("consideredBlocks"), path + ".consideredBlocks");
        int scanned = intNum(out.get("scannedBlocks"), path + ".scannedBlocks");
        int skipped = intNum(out.get("skippedBlocks"), path + ".skippedBlocks");
        int unloaded = intNum(out.get("unloadedBlocks"), path + ".unloadedBlocks");
        boolean budget = bool(out.get("budgetExhausted"), path + ".budgetExhausted");
        boolean complete = bool(out.get("complete"), path + ".complete");
        List<Json> hitJson = array(out.get("hits"), path + ".hits", MAX_HITS);
        List<OreEvidence> hits = new ArrayList<>(hitJson.size());
        for (int index = 0; index < hitJson.size(); index++) {
            hits.add(decodeEvidence(hitJson.get(index), path + ".hits[" + index + "]"));
        }
        List<Json> diagnosticJson = array(out.get("diagnostics"), path + ".diagnostics", MAX_DIAGNOSTICS);
        List<String> diagnostics = new ArrayList<>(diagnosticJson.size());
        for (int index = 0; index < diagnosticJson.size(); index++) {
            diagnostics.add(string(diagnosticJson.get(index), path + ".diagnostics[" + index + "]", 128));
        }
        try {
            return new ScanResult(scope, dimension, box, observedAt, worldRevision, maxBlocks, considered,
                    scanned, skipped, unloaded, budget, complete, hits, diagnostics);
        } catch (RuntimeException invalid) {
            throw new DataCodecException(path, "invalid scan result");
        }
    }

    private static ScanScope decodeBox(Json json, String path) {
        Map<String, Json> out = object(json, path, BOX_KEYS);
        int minX = intNum(out.get("minX"), path + ".minX");
        int minY = intNum(out.get("minY"), path + ".minY");
        int minZ = intNum(out.get("minZ"), path + ".minZ");
        int maxX = intNum(out.get("maxX"), path + ".maxX");
        int maxY = intNum(out.get("maxY"), path + ".maxY");
        int maxZ = intNum(out.get("maxZ"), path + ".maxZ");
        try {
            return new ScanScope(minX, minY, minZ, maxX, maxY, maxZ);
        } catch (RuntimeException invalid) {
            throw new DataCodecException(path, "invalid scan box");
        }
    }

    private static BlockPos decodePos(Json json, String path) {
        Map<String, Json> out = object(json, path, POS_KEYS);
        return new BlockPos(intNum(out.get("x"), path + ".x"), intNum(out.get("y"), path + ".y"),
                intNum(out.get("z"), path + ".z"));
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

    private static String nullableString(Json json, String path, int maxLength) {
        if (json instanceof Json.Nil) {
            return null;
        }
        return string(json, path, maxLength);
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

    private static boolean bool(Json json, String path) {
        if (!(json instanceof Json.Bool flag)) {
            throw new DataCodecException(path, "expected boolean");
        }
        return flag.value();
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
