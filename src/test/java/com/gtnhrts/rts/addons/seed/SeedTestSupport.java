package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.LongFunction;

/** Shared fake model/snapshot helpers. Lives in the seed package to use the package test capability. */
final class SeedTestSupport {

    static final String GAME = "1.7.10";
    static final String GTNH = "2.9.3";
    static final String MODEL_ID = "test-model";
    static final String MODEL_VERSION = "1.0";
    static final String OTHER_MODEL_ID = "other-model";
    static final String OTHER_MODEL_VERSION = "2.0";
    static final ScopeId SCOPE = ScopeId.solo("SeedTestWorld");
    static final String SCOPE_KEY = ScopeKey.of(SCOPE).value();
    static final ScanScope BOX = ScanScope.of(0, 0, 0, 15, 64, 15);
    static final ScanScope SMALL_BOX = ScanScope.of(0, 0, 0, 3, 8, 3);
    static final Set<DepositKind> ALL_KINDS = Set.of(DepositKind.VEIN, DepositKind.OIL_FIELD);
    static final Set<DepositKind> VEIN_ONLY = Set.of(DepositKind.VEIN);
    static final String SECRET_TEXT = "RAW-SEED-TEXT-DO-NOT-LEAK";

    private SeedTestSupport() {
    }

    static SeedInput input(long value) {
        return new SeedInput(value);
    }

    static SeedSession session(long seedValue) {
        return new SeedSession(SeedSessionId.random(), new SeedInput(seedValue), SCOPE, 0);
    }

    static SeedModel.Prediction vein(int x1, int y1, int z1, int x2, int y2, int z2, String ore) {
        return new SeedModel.Prediction(DepositKind.VEIN, new ScanScope(x1, y1, z1, x2, y2, z2),
                ore, null, null, null);
    }

    static SeedModel.Prediction singletonVein(int x, int y, int z, String ore) {
        return vein(x, y, z, x, y, z, ore);
    }

    static SeedModel.Prediction oil(int x, int y, int z, int maxX, int maxY, int maxZ, String fluid,
            Double pressure, Double yield) {
        return new SeedModel.Prediction(DepositKind.OIL_FIELD, new ScanScope(x, y, z, maxX, maxY, maxZ),
                null, fluid, pressure, yield);
    }

    static Deposit measured(String id, String ore, int samples, long first, long last, ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, ore, null, EvidenceGrade.MEASURED, samples,
                first, last, "world-snapshot", null, null, null, null, null, null);
    }

    static Deposit measuredOil(String id, String fluid, double pressure, double yield, long tick,
            ScanScope bounds) {
        return new Deposit(id, DepositKind.OIL_FIELD, 0, bounds, null, fluid, EvidenceGrade.MEASURED, 1,
                tick, tick, "world-snapshot", pressure, yield, null, null, null, null);
    }

    static Deposit inferred(String id, String ore, long tick, ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, ore, null, EvidenceGrade.INFERRED, 1,
                tick, tick, "vein-rule", null, null, null, null, null, null);
    }

    static Deposit depleted(String id, String ore, long tick, ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, ore, null, EvidenceGrade.DEPLETED, 1,
                tick, tick, "world-snapshot", null, null, null, null, null, "verified depleted");
    }

    static Deposit predicted(String id, String ore, String modelId, String modelVersion, String digest,
            ScanScope bounds) {
        return new Deposit(id, DepositKind.VEIN, 0, bounds, ore, null, EvidenceGrade.PREDICTED, 0,
                0L, 0L, "seed-predict:" + modelId + "@" + modelVersion + "#" + digest.substring(0, 8),
                null, null, modelId, modelVersion, digest, null);
    }

    static ScanResult completeScan(ScanScope box, long tick, long worldRevision) {
        int volume = (int) box.volume();
        return new ScanResult(SCOPE_KEY, 0, box, tick, worldRevision, volume, volume, volume, 0, 0,
                false, true, List.of(), List.of());
    }

    static SeedPredictionRequest predictionRequest(SeedSessionId id, String modelId, String version) {
        return new SeedPredictionRequest(id, SCOPE_KEY, 0, BOX, ALL_KINDS, modelId, version,
                SeedPredictionRequest.DEFAULT_MAX_CHUNKS, SeedPredictionRequest.DEFAULT_MAX_DEPOSITS);
    }

    static SeedPredictionRequest predictionRequest(SeedSessionId id, String modelId, String version,
            ScanScope box, Set<DepositKind> kinds, int maxChunks, int maxDeposits) {
        return new SeedPredictionRequest(id, SCOPE_KEY, 0, box, kinds, modelId, version, maxChunks, maxDeposits);
    }

    static SeedInferenceRequest inferenceRequest(long rangeStart, int span, String modelId, String version) {
        return new SeedInferenceRequest(rangeStart, span, 0, BOX, VEIN_ONLY, modelId, version,
                SeedInferenceRequest.MAX_CANDIDATES, SeedInferenceRequest.MAX_OBSERVED);
    }

    static SeedModelRegistry registry(SeedModel... models) {
        SeedModelRegistry registry = new SeedModelRegistry(GAME, GTNH);
        for (SeedModel model : models) {
            if (!registry.register(model)) {
                throw new IllegalStateException("test model rejected: " + model.id() + "@" + model.version());
            }
        }
        return registry;
    }

    static SurveySnapshot snapshot(List<Deposit> deposits, List<ScanResult> scans) {
        return new SurveySnapshot(SCOPE_KEY, 0, 1L, deposits, List.of(), scans);
    }

    /** Deterministic fake whose prediction list is a function of the canonical seed value. */
    static final class TestModel implements SeedModel {
        final String id;
        final String version;
        String digest;
        LongFunction<List<Prediction>> generator;
        boolean selfTestPasses = true;
        long vectorSeed = 7L;
        int vectorDimension = 0;
        ScanScope vectorBox = BOX;
        Set<DepositKind> vectorKinds = ALL_KINDS;
        List<Prediction> vectorExpected;
        String vectorDigest;
        String randomAlgorithm = "test-prng";
        String oreTableVersion = "ore-v1";
        String oilFieldTableVersion = "oil-v1";
        Set<String> gameVersions = Set.of(GAME);
        Set<String> gtnhVersions = Set.of(GTNH);
        int predictCalls;

        TestModel(String id, String version, LongFunction<List<Prediction>> generator) {
            this.id = id;
            this.version = version;
            this.digest = "digest-" + id + "-" + version;
            this.generator = generator;
        }

        TestModel selfTest(boolean passes) {
            this.selfTestPasses = passes;
            return this;
        }

        TestModel vectorExpected(List<Prediction> expected) {
            this.vectorExpected = expected;
            return this;
        }

        TestModel vectorDigest(String wrongDigest) {
            this.vectorDigest = wrongDigest;
            return this;
        }

        TestModel gameVersions(Set<String> versions) {
            this.gameVersions = versions;
            return this;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String version() {
            return version;
        }

        @Override
        public Set<String> supportedGameVersions() {
            return gameVersions;
        }

        @Override
        public Set<String> supportedGtnhVersions() {
            return gtnhVersions;
        }

        @Override
        public String randomAlgorithm() {
            return randomAlgorithm;
        }

        @Override
        public String oreTableVersion() {
            return oreTableVersion;
        }

        @Override
        public String oilFieldTableVersion() {
            return oilFieldTableVersion;
        }

        @Override
        public String digest() {
            return digest;
        }

        @Override
        public SelfTestVector selfTestVector() {
            List<Prediction> expected = vectorExpected == null ? generator.apply(vectorSeed) : vectorExpected;
            return new SelfTestVector(GAME, GTNH, vectorDigest == null ? digest : vectorDigest,
                    new SeedInput(vectorSeed), vectorDimension, vectorBox, vectorKinds, expected);
        }

        @Override
        public boolean selfTest(SelfTestVector vector) {
            return selfTestPasses;
        }

        @Override
        public List<Prediction> predict(SeedInput input, PredictionContext context) {
            predictCalls++;
            return generator.apply(input.seedValueForModel());
        }
    }

    static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }
    }

    static final class RecordingPort implements PredictionWritePort {
        final List<SeedPredictionBatch> batches = new ArrayList<>();
        boolean fail;
        int calls;
        ScopeId lastScope;

        @Override
        public void writeBatch(ScopeId scope, SeedPredictionBatch batch) {
            calls++;
            if (fail) {
                throw new IllegalStateException("simulated atomic storage rejection " + SECRET_TEXT);
            }
            lastScope = scope;
            batches.add(batch);
        }
    }
}
