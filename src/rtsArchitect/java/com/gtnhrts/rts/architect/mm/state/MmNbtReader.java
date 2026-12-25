package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;

/**
 * Strict, bounded, read-only projection of a neutral compound copy onto the frozen NBT whitelist:
 * {@code placeMode, coordA, coordB, coordC, arraySpan, transform, cable, charge,
 * installedUpgrades}. Unknown/dangerous keys are never read into the snapshot. The input map,
 * nested maps and lists are only inspected, never modified or retained as a handle.
 */
public final class MmNbtReader {

    public static final String REJECTED_CODE = "RTS-BLD-028";
    public static final int MAX_DEPTH = 32;
    public static final int MAX_NODES = 8192;
    public static final int MAX_STRING_LENGTH = 65_536;
    public static final int MAX_COLLECTION_SIZE = 4096;
    public static final int MAX_UPGRADES = 256;
    public static final Set<String> WHITELIST_KEYS = Set.of("placeMode", "coordA", "coordB", "coordC",
            "arraySpan", "transform", "cable", "charge", "installedUpgrades");

    public enum Status {
        OK,
        REJECTED
    }

    public record Result(Status status, MmNbtSnapshot snapshot, String code, List<String> notes) {

        public Result {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(notes, "notes");
            if (status == Status.OK && (!code.isEmpty() || !notes.isEmpty())) {
                throw new IllegalArgumentException("an OK result has no code or notes");
            }
            if (status == Status.REJECTED && !REJECTED_CODE.equals(code)) {
                throw new IllegalArgumentException("a rejected result must use RTS-BLD-028");
            }
            TreeSet<String> sorted = new TreeSet<>();
            for (String note : notes) {
                sorted.add(Objects.requireNonNull(note, "note"));
            }
            notes = List.copyOf(sorted);
        }

        public boolean ok() {
            return status == Status.OK;
        }
    }

    private static final class Reject extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String note;

        Reject(String note) {
            super(note, null, false, false);
            this.note = note;
        }
    }

    private MmNbtReader() {
    }

    /**
     * Reads a neutral NBT-like compound. Null means "no NBT supplied" and yields an empty snapshot
     * (missing fields are denied later by the adapter); any malformed, unsupported or over-limit
     * tree yields REJECTED / RTS-BLD-028 with stable notes and no partial snapshot.
     */
    public static Result read(Map<String, ?> raw) {
        if (raw == null) {
            return new Result(Status.OK, MmNbtSnapshot.empty(), "", List.of());
        }
        try {
            validateTree(raw, 1, new int[] {0});
            return new Result(Status.OK, extract(raw), "", List.of());
        } catch (Reject reject) {
            return new Result(Status.REJECTED, MmNbtSnapshot.empty(), REJECTED_CODE, List.of(reject.note));
        }
    }

    private static void validateTree(Object value, int depth, int[] nodes) {
        if (depth > MAX_DEPTH) {
            throw new Reject("nbtDepthExceeded");
        }
        if (++nodes[0] > MAX_NODES) {
            throw new Reject("nbtNodeLimitExceeded");
        }
        if (value == null) {
            throw new Reject("nbtNullValue");
        }
        if (value instanceof String text) {
            if (text.length() > MAX_STRING_LENGTH) {
                throw new Reject("nbtStringTooLong");
            }
            return;
        }
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            return;
        }
        if (value instanceof Float || value instanceof Double) {
            double number = ((Number) value).doubleValue();
            if (!Double.isFinite(number)) {
                throw new Reject("nbtNonFiniteNumber");
            }
            return;
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > MAX_COLLECTION_SIZE) {
                throw new Reject("nbtCollectionTooLarge");
            }
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.isEmpty() || key.length() > 256) {
                    throw new Reject("nbtInvalidKey");
                }
                validateTree(entry.getValue(), depth + 1, nodes);
            }
            return;
        }
        if (value instanceof List<?> list) {
            if (list.size() > MAX_COLLECTION_SIZE) {
                throw new Reject("nbtCollectionTooLarge");
            }
            for (Object element : list) {
                validateTree(element, depth + 1, nodes);
            }
            return;
        }
        throw new Reject("nbtUnsupportedValueType");
    }

    private static MmNbtSnapshot extract(Map<String, ?> raw) {
        Optional<String> placeMode = raw.containsKey("placeMode")
                ? Optional.of(requireToken(raw.get("placeMode"), "placeMode", "invalidPlaceMode", 128))
                : Optional.empty();
        Optional<GridPos> coordA = optionalGrid(raw, "coordA");
        Optional<GridPos> coordB = optionalGrid(raw, "coordB");
        Optional<GridPos> coordC = optionalGrid(raw, "coordC");
        Optional<GridPos> arraySpan = optionalGrid(raw, "arraySpan");
        Optional<String> cable = raw.containsKey("cable")
                ? Optional.of(requireToken(raw.get("cable"), "cable", "invalidCable", 128))
                : Optional.empty();
        OptionalLong charge;
        if (raw.containsKey("charge")) {
            long value = requireIntegral(raw.get("charge"), "charge", "invalidCharge");
            if (value < 0) {
                throw new Reject("invalidCharge");
            }
            charge = OptionalLong.of(value);
        } else {
            charge = OptionalLong.empty();
        }
        Optional<Transform> transform;
        if (raw.containsKey("transform")) {
            transform = Optional.of(parseTransform(raw.get("transform")));
        } else {
            transform = Optional.empty();
        }
        Optional<Set<String>> upgrades;
        if (raw.containsKey("installedUpgrades")) {
            upgrades = Optional.of(parseUpgrades(raw.get("installedUpgrades")));
        } else {
            upgrades = Optional.empty();
        }
        return new MmNbtSnapshot(placeMode, coordA, coordB, coordC, arraySpan, transform, cable, charge, upgrades);
    }

    private static String requireToken(Object value, String field, String note, int maxLength) {
        if (!(value instanceof String text) || text.isEmpty() || text.length() > maxLength || text.isBlank()) {
            throw new Reject(note);
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new Reject(note);
            }
        }
        return text;
    }

    private static Optional<GridPos> optionalGrid(Map<String, ?> raw, String field) {
        if (!raw.containsKey(field)) {
            return Optional.empty();
        }
        return Optional.of(parseGrid(raw.get(field), field));
    }

    private static GridPos parseGrid(Object value, String field) {
        if (!(value instanceof Map<?, ?> map) || map.size() != 3
                || !map.containsKey("x") || !map.containsKey("y") || !map.containsKey("z")) {
            throw new Reject("invalidCoordinate:" + field);
        }
        int x = requireInt(map.get("x"), field);
        int y = requireInt(map.get("y"), field);
        int z = requireInt(map.get("z"), field);
        return new GridPos(x, y, z);
    }

    private static int requireInt(Object value, String field) {
        long number = requireIntegral(value, field, "invalidCoordinate:" + field);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new Reject("invalidCoordinate:" + field);
        }
        return (int) number;
    }

    private static long requireIntegral(Object value, String field, String note) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        throw new Reject(note);
    }

    private static Transform parseTransform(Object value) {
        if (!(value instanceof Map<?, ?> map) || map.size() != 3 || !map.containsKey("forward")
                || !map.containsKey("up") || !map.containsKey("mirrorMask")) {
            throw new Reject("invalidTransform:missingField");
        }
        Object forward = map.get("forward");
        Object up = map.get("up");
        Object mask = map.get("mirrorMask");
        if (!(forward instanceof String) || !(up instanceof String)) {
            throw new Reject("invalidTransform:fieldType");
        }
        long maskValue;
        try {
            maskValue = requireIntegral(mask, "mirrorMask", "invalidTransform:mirrorMaskType");
        } catch (Reject reject) {
            throw new Reject(reject.note);
        }
        if (maskValue < Integer.MIN_VALUE || maskValue > Integer.MAX_VALUE) {
            throw new Reject("invalidTransform:mirrorMaskOutOfRange");
        }
        String problem = MmTransformReader.problem((String) forward, (String) up, (int) maskValue);
        if (!problem.isEmpty()) {
            throw new Reject("invalidTransform:" + problem);
        }
        return MmTransformReader.read((String) forward, (String) up, (int) maskValue).orElseThrow();
    }

    private static Set<String> parseUpgrades(Object value) {
        if (!(value instanceof List<?> list)) {
            throw new Reject("invalidInstalledUpgrades");
        }
        if (list.size() > MAX_UPGRADES) {
            throw new Reject("tooManyInstalledUpgrades");
        }
        Set<String> upgrades = new LinkedHashSet<>();
        for (Object element : list) {
            if (!(element instanceof String text)) {
                throw new Reject("invalidInstalledUpgrades");
            }
            upgrades.add(requireToken(text, "installedUpgrades", "invalidInstalledUpgrades", 128));
        }
        return Collections.unmodifiableSet(upgrades);
    }
}
