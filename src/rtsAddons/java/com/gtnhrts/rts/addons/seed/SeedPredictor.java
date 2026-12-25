package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Converts a verified model's raw predictions into a bounded, deterministic PREDICTED batch.
 * It clips to the request box, keeps only requested kinds, de-duplicates by (kind,key,bounds)
 * keeping the first, sorts stably and assigns digest-derived record ids. It never writes.
 */
public final class SeedPredictor {

    public static final int MAX_CHUNKS = 1024;
    public static final int MAX_DEPOSITS = 256;
    public static final int MAX_BOX_CHUNKS = 1024;

    private final SeedModelRegistry registry;

    public SeedPredictor(SeedModelRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Builds a batch for the active session. On any contract failure throws {@link Failure}
     * carrying a stable reason code; no partial batch or model fallback is produced.
     */
    public SeedPredictionBatch predict(SeedSession session, SeedPredictionRequest request) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(request, "request");
        if (!session.isActive() || !request.sessionId().equals(session.id())) {
            throw Failure.sessionInvalid();
        }
        if (!request.scopeKey().equals(session.scopeKey()) || request.dimension() != session.dimension()) {
            throw Failure.requestInvalid();
        }
        if (request.maxChunks() > MAX_CHUNKS) {
            throw Failure.budget(request.maxChunks(), MAX_CHUNKS);
        }
        if (request.maxDeposits() > MAX_DEPOSITS) {
            throw Failure.budget(request.maxDeposits(), MAX_DEPOSITS);
        }
        long chunks = SeedPredictionRequest.chunkCount(request.box());
        if (chunks > request.maxChunks()) {
            throw Failure.budget(chunks, request.maxChunks());
        }
        SeedModel model = registry.find(request.modelId(), request.modelVersion())
                .orElseThrow(Failure::modelUnavailable);
        SeedModel.PredictionContext context = new SeedModel.PredictionContext(registry.gameVersion(),
                registry.gtnhVersion(), request.dimension(), request.box(), request.kinds(),
                request.maxDeposits());
        List<SeedModel.Prediction> raw;
        try {
            raw = model.predict(session.inputForModel(), context);
        } catch (RuntimeException modelFailure) {
            throw Failure.modelUnavailable();
        }
        if (raw == null) {
            throw Failure.modelUnavailable();
        }
        if (raw.size() > request.maxDeposits()) {
            throw Failure.budget(raw.size(), request.maxDeposits());
        }
        List<SeedModel.Prediction> normalized = normalizePredictions(raw, request.box(),
                request.kinds(), request.maxDeposits());
        SeedPredictionBatch.Provenance provenance = new SeedPredictionBatch.Provenance(model.id(),
                model.version(), model.digest(), registry.gameVersion(), registry.gtnhVersion(),
                model.randomAlgorithm(), model.oreTableVersion(), model.oilFieldTableVersion());
        List<Deposit> deposits = new ArrayList<>(normalized.size());
        for (SeedModel.Prediction prediction : normalized) {
            deposits.add(toDeposit(provenance, request.dimension(), prediction));
        }
        return SeedPredictionBatch.create(provenance, deposits);
    }

    /**
     * Clip/filter/de-duplicate raw predictions and return them in a deterministic order.
     * Invalid entries fail the whole model output rather than being silently ignored.
     */
    static List<SeedModel.Prediction> normalizePredictions(List<SeedModel.Prediction> raw,
            ScanScope requestBox, Set<DepositKind> requestedKinds, int maxDeposits) {
        Objects.requireNonNull(requestBox, "requestBox");
        Objects.requireNonNull(requestedKinds, "requestedKinds");
        if (raw == null) {
            throw Failure.modelUnavailable();
        }
        if (raw.size() > maxDeposits) {
            throw Failure.budget(raw.size(), maxDeposits);
        }
        LinkedHashMap<String, SeedModel.Prediction> unique = new LinkedHashMap<>();
        for (SeedModel.Prediction prediction : raw) {
            if (prediction == null) {
                throw Failure.modelUnavailable();
            }
            if (!requestedKinds.contains(prediction.kind())) {
                continue;
            }
            ScanScope clipped = prediction.bounds().intersection(requestBox).orElse(null);
            if (clipped == null) {
                continue;
            }
            SeedModel.Prediction normalized = new SeedModel.Prediction(prediction.kind(), clipped,
                    prediction.oreKey(), prediction.fluidKey(), prediction.pressureKpa(),
                    prediction.yieldMbPerTick());
            String key = dedupKey(normalized);
            if (!unique.containsKey(key)) {
                unique.put(key, normalized);
                if (unique.size() > maxDeposits) {
                    throw Failure.budget(unique.size(), maxDeposits);
                }
            }
        }
        List<SeedModel.Prediction> result = new ArrayList<>(unique.values());
        result.sort(PREDICTION_ORDER);
        return List.copyOf(result);
    }

    private static Deposit toDeposit(SeedPredictionBatch.Provenance provenance, int dimension,
            SeedModel.Prediction prediction) {
        String id = "pred-" + sha256(idMaterial(provenance, dimension, prediction)).substring(0, 24);
        String digestPart = provenance.modelDigest().substring(0,
                Math.min(12, provenance.modelDigest().length()));
        String source = "seed-predict:" + provenance.modelId() + "@" + provenance.modelVersion()
                + "#" + digestPart;
        if (source.length() > 256) {
            source = source.substring(0, 256);
        }
        return new Deposit(id, prediction.kind(), dimension, prediction.bounds(), prediction.oreKey(),
                prediction.fluidKey(), EvidenceGrade.PREDICTED, 0, 0L, 0L, source,
                prediction.pressureKpa(), prediction.yieldMbPerTick(), provenance.modelId(),
                provenance.modelVersion(), provenance.modelDigest(), null);
    }

    private static String dedupKey(SeedModel.Prediction prediction) {
        ScanScope bounds = prediction.bounds();
        return prediction.kind().name() + '\0' + prediction.primaryKey() + '\0' + bounds.minX() + ','
                + bounds.minY() + ',' + bounds.minZ() + ',' + bounds.maxX() + ',' + bounds.maxY() + ','
                + bounds.maxZ();
    }

    private static String idMaterial(SeedPredictionBatch.Provenance provenance, int dimension,
            SeedModel.Prediction prediction) {
        ScanScope bounds = prediction.bounds();
        return "seed-prediction-id-v1\0" + provenance.modelId() + '\0' + provenance.modelVersion()
                + '\0' + provenance.modelDigest() + '\0' + dimension + '\0' + prediction.kind().name()
                + '\0' + prediction.primaryKey() + '\0' + bounds.minX() + ',' + bounds.minY() + ','
                + bounds.minZ() + ',' + bounds.maxX() + ',' + bounds.maxY() + ',' + bounds.maxZ();
    }

    private static final Comparator<SeedModel.Prediction> PREDICTION_ORDER = Comparator
            .comparingInt((SeedModel.Prediction prediction) -> prediction.kind().ordinal())
            .thenComparing(SeedModel.Prediction::primaryKey)
            .thenComparingInt(prediction -> prediction.bounds().minX())
            .thenComparingInt(prediction -> prediction.bounds().minY())
            .thenComparingInt(prediction -> prediction.bounds().minZ())
            .thenComparingInt(prediction -> prediction.bounds().maxX())
            .thenComparingInt(prediction -> prediction.bounds().maxY())
            .thenComparingInt(prediction -> prediction.bounds().maxZ());

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    /** Stable failure code with only budget numbers; never contains seed or model text. */
    public static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String reasonCode;
        private final long count;
        private final long limit;

        private Failure(String reasonCode, long count, long limit) {
            super(reasonCode);
            this.reasonCode = reasonCode;
            this.count = count;
            this.limit = limit;
        }

        static Failure sessionInvalid() {
            return new Failure(SeedDiagnostics.CODE_SESSION_INVALID, 0L, 0L);
        }

        static Failure requestInvalid() {
            return new Failure(SeedDiagnostics.CODE_REQUEST_INVALID, 0L, 0L);
        }

        static Failure modelUnavailable() {
            return new Failure(SeedDiagnostics.CODE_MODEL_UNAVAILABLE, 0L, 0L);
        }

        static Failure budget(long count, long limit) {
            return new Failure(SeedDiagnostics.CODE_BUDGET_EXCEEDED, Math.max(0L, count), Math.max(0L, limit));
        }

        public String reasonCode() {
            return reasonCode;
        }

        public long count() {
            return count;
        }

        public long limit() {
            return limit;
        }
    }
}
