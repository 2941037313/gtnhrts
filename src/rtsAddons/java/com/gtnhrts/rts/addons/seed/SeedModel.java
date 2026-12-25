package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Trusted, versioned deterministic prediction model. Implementations must be pure: the same
 * seed, context and model version yield the same predictions, without reading a world, files,
 * clocks or network. Models are registered and self-tested by {@link SeedModelRegistry}.
 *
 * <p>Models are trusted package code: the numeric seed is reached only through the package-private
 * capability on {@link SeedInput} and must never be logged, returned in a {@link Prediction}
 * or put into diagnostics. The three provenance fields on predictions are assigned by
 * {@link SeedPredictor} from the model and its digest.</p>
 */
public interface SeedModel {

    String id();

    String version();

    /** Exact Minecraft versions this model supports, for example {@code 1.7.10}. */
    Set<String> supportedGameVersions();

    /** Exact GTNH versions this model's tables were verified against. */
    Set<String> supportedGtnhVersions();

    /** Identifier of the deterministic PRNG/derivation schedule. */
    String randomAlgorithm();

    /** Version of the ore/vein rule and table constants. */
    String oreTableVersion();

    /** Version of the oil-field rule and table constants. */
    String oilFieldTableVersion();

    /** Digest covering the model constants, rules and fixed vectors. */
    String digest();

    /** Fixed test vector bundled with the model; its input prints redacted. */
    SelfTestVector selfTestVector();

    /** Returns true only when the fixed vector reproduces this model's declared result. */
    boolean selfTest(SelfTestVector vector);

    /**
     * Computes raw predictions. The implementation should respect {@code context.kinds},
     * {@code context.box} and {@code context.maxDeposits}, but the predictor still clips,
     * filters, deduplicates and enforces budgets before writing anything.
     */
    List<Prediction> predict(SeedInput input, PredictionContext context);

    /** Immutable generation request passed to a model; contains no raw seed value. */
    record PredictionContext(String gameVersion, String gtnhVersion, int dimension, ScanScope box,
            Set<DepositKind> kinds, int maxDeposits) {

        public PredictionContext {
            requireText(gameVersion, "gameVersion", 64);
            requireText(gtnhVersion, "gtnhVersion", 64);
            Objects.requireNonNull(box, "box");
            Objects.requireNonNull(kinds, "kinds");
            if (kinds.isEmpty()) {
                throw new IllegalArgumentException("kinds must not be empty");
            }
            for (DepositKind kind : kinds) {
                Objects.requireNonNull(kind, "kind");
            }
            kinds = Set.copyOf(kinds);
            if (maxDeposits <= 0) {
                throw new IllegalArgumentException("maxDeposits must be > 0");
            }
        }
    }

    /** One predicted vein or oil-field body before provenance/id conversion. */
    record Prediction(DepositKind kind, ScanScope bounds, String oreKey, String fluidKey,
            Double pressureKpa, Double yieldMbPerTick) {

        public Prediction {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(bounds, "bounds");
            if (kind == DepositKind.VEIN) {
                requireText(oreKey, "oreKey", 256);
                if (fluidKey != null) {
                    throw new IllegalArgumentException("vein prediction must not carry a fluidKey");
                }
            } else {
                requireText(fluidKey, "fluidKey", 256);
                if (oreKey != null) {
                    throw new IllegalArgumentException("oil prediction must not carry an oreKey");
                }
            }
            if (pressureKpa != null) {
                if (kind != DepositKind.OIL_FIELD) {
                    throw new IllegalArgumentException("only an oil prediction carries pressure");
                }
                requireFiniteNonNegative(pressureKpa, "pressureKpa");
            }
            if (yieldMbPerTick != null) {
                if (kind != DepositKind.OIL_FIELD) {
                    throw new IllegalArgumentException("only an oil prediction carries yield");
                }
                requireFiniteNonNegative(yieldMbPerTick, "yieldMbPerTick");
            }
        }

        public String primaryKey() {
            return kind == DepositKind.VEIN ? oreKey : fluidKey;
        }
    }

    /**
     * Fixed vector for registry validation. {@code modelDigest} must equal the model's declared
     * digest; {@code input} and expected predictions are test data, never persisted.
     */
    record SelfTestVector(String gameVersion, String gtnhVersion, String modelDigest, SeedInput input,
            int dimension, ScanScope box, Set<DepositKind> kinds, List<Prediction> expected) {

        public SelfTestVector {
            requireText(gameVersion, "gameVersion", 64);
            requireText(gtnhVersion, "gtnhVersion", 64);
            requireText(modelDigest, "modelDigest", 256);
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(box, "box");
            Objects.requireNonNull(kinds, "kinds");
            if (kinds.isEmpty()) {
                throw new IllegalArgumentException("kinds must not be empty");
            }
            for (DepositKind kind : kinds) {
                Objects.requireNonNull(kind, "kind");
            }
            kinds = Set.copyOf(kinds);
            Objects.requireNonNull(expected, "expected");
            expected = List.copyOf(expected);
            for (Prediction prediction : expected) {
                Objects.requireNonNull(prediction, "expected prediction");
            }
        }
    }

    private static void requireFiniteNonNegative(Double value, String field) {
        if (value.isNaN() || value.isInfinite() || value < 0.0d) {
            throw new IllegalArgumentException(field + " must be finite and >= 0");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
