package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.api.blueprint.Face;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Maps only real block-state orientation properties ({@code facing}, {@code frontfacing},
 * {@code upwards_facing}) to one of the frozen six {@link Face} values. Missing orientation is
 * reported as absent (callers decide whether a machine requires it); an unparseable or conflicting
 * value is a problem. Never defaults to NORTH and never consults BE/NBT fields.
 */
public final class CaptureOrientationResolver {

    private static final Set<String> ORIENTATION_KEYS = Set.of("facing", "frontfacing", "upwards_facing");

    public record Result(boolean present, Face face, String problem) {

        public Result {
            Objects.requireNonNull(problem, "problem");
            if (present && (face == null || !problem.isEmpty())) {
                throw new IllegalArgumentException("a present orientation needs a face and no problem");
            }
            if (!present && face != null) {
                throw new IllegalArgumentException("an absent/invalid orientation cannot carry a face");
            }
        }

        public boolean valid() {
            return problem.isEmpty();
        }

        static Result absent() {
            return new Result(false, null, "");
        }

        static Result problem(String token) {
            return new Result(false, null, token);
        }

        static Result present(Face face) {
            return new Result(true, face, "");
        }
    }

    private CaptureOrientationResolver() {
    }

    public static Result resolve(Map<String, String> properties) {
        Objects.requireNonNull(properties, "properties");
        Map<String, String> normalized = new HashMap<>();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            if (entry.getKey() != null) {
                normalized.put(entry.getKey().trim().toLowerCase(java.util.Locale.ROOT), entry.getValue());
            }
        }
        TreeSet<Face> observed = new TreeSet<>();
        boolean sawKey = false;
        for (String key : ORIENTATION_KEYS) {
            if (!normalized.containsKey(key)) {
                continue;
            }
            sawKey = true;
            String raw = normalized.get(key);
            if (raw == null) {
                return Result.problem("invalidFacingValue");
            }
            Face face = faceOrNull(raw);
            if (face == null) {
                return Result.problem("unsupportedFacing");
            }
            observed.add(face);
        }
        if (!sawKey) {
            return Result.absent();
        }
        if (observed.size() > 1) {
            return Result.problem("conflictingFacing");
        }
        return Result.present(observed.first());
    }

    public static Face faceOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
        for (Face face : Face.values()) {
            if (face.name().equals(value)) {
                return face;
            }
        }
        return null;
    }
}
