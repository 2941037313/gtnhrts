package com.gtnhrts.rts.addons.seed;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Explicitly populated registry for verified seed models. The registry has an immutable target
 * environment (Minecraft + GTNH versions); a model is accepted only when its declarations match
 * that environment, its digest matches its fixed vector and its self-test reproduces the
 * declared predictions. Duplicate (id,version) pairs are rejected, never overwritten.
 */
public final class SeedModelRegistry {

    public static final String DEFAULT_GAME_VERSION = "1.7.10";
    public static final String DEFAULT_GTNH_VERSION = "2.9.3";

    private final String gameVersion;
    private final String gtnhVersion;
    private final Map<Key, SeedModel> models = new LinkedHashMap<>();

    public SeedModelRegistry() {
        this(DEFAULT_GAME_VERSION, DEFAULT_GTNH_VERSION);
    }

    public SeedModelRegistry(String gameVersion, String gtnhVersion) {
        this.gameVersion = requireText(gameVersion, "gameVersion", 64);
        this.gtnhVersion = requireText(gtnhVersion, "gtnhVersion", 64);
    }

    public String gameVersion() {
        return gameVersion;
    }

    public String gtnhVersion() {
        return gtnhVersion;
    }

    /**
     * Validates and registers a model. Returns false for invalid declarations, environment
     * mismatch, digest/vector mismatch, failed self-test, malformed predictions or duplicates.
     * No exception text is surfaced because a malicious/broken model could contain seed data.
     */
    public synchronized boolean register(SeedModel model) {
        if (model == null) {
            return false;
        }
        try {
            if (!validText(model.id(), "[A-Za-z0-9][A-Za-z0-9._-]{0,63}", 64)
                    || !validText(model.version(), "[A-Za-z0-9][A-Za-z0-9._+-]{0,63}", 64)
                    || !validText(model.randomAlgorithm(), "[A-Za-z0-9._-]{1,64}", 64)
                    || !validText(model.oreTableVersion(), "[A-Za-z0-9._-]{1,64}", 64)
                    || !validText(model.oilFieldTableVersion(), "[A-Za-z0-9._-]{1,64}", 64)
                    || !validText(model.digest(), "[A-Za-z0-9._:+-]{1,256}", 256)) {
                return false;
            }
            Set<String> gameVersions = model.supportedGameVersions();
            Set<String> gtnhVersions = model.supportedGtnhVersions();
            if (gameVersions == null || gtnhVersions == null || !gameVersions.contains(gameVersion)
                    || !gtnhVersions.contains(gtnhVersion)) {
                return false;
            }
            SeedModel.SelfTestVector vector = model.selfTestVector();
            if (vector == null || !gameVersion.equals(vector.gameVersion())
                    || !gtnhVersion.equals(vector.gtnhVersion())
                    || !model.digest().equals(vector.modelDigest())) {
                return false;
            }
            if (!model.selfTest(vector)) {
                return false;
            }
            SeedModel.PredictionContext context = new SeedModel.PredictionContext(gameVersion, gtnhVersion,
                    vector.dimension(), vector.box(), vector.kinds(), SeedPredictor.MAX_DEPOSITS);
            List<SeedModel.Prediction> actual = SeedPredictor.normalizePredictions(
                    model.predict(vector.input(), context), vector.box(), vector.kinds(),
                    SeedPredictor.MAX_DEPOSITS);
            List<SeedModel.Prediction> expected = SeedPredictor.normalizePredictions(
                    vector.expected(), vector.box(), vector.kinds(), SeedPredictor.MAX_DEPOSITS);
            if (!actual.equals(expected)) {
                return false;
            }
            Key key = new Key(model.id(), model.version());
            if (models.containsKey(key)) {
                return false;
            }
            models.put(key, model);
            return true;
        } catch (RuntimeException invalidModel) {
            return false;
        }
    }

    /** Exact (id,version) lookup among verified models only. */
    public synchronized Optional<SeedModel> find(String id, String version) {
        if (id == null || version == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(models.get(new Key(id, version)));
    }

    /** Immutable verified models, sorted by id then version. */
    public synchronized List<SeedModel> models() {
        List<SeedModel> result = new ArrayList<>(models.values());
        result.sort(Comparator.comparing(SeedModel::id).thenComparing(SeedModel::version));
        return List.copyOf(result);
    }

    public synchronized int size() {
        return models.size();
    }

    private static boolean validText(String text, String pattern, int maxLength) {
        return text != null && text.length() <= maxLength && text.matches(pattern);
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
        return value;
    }

    private record Key(String id, String version) {
    }
}
