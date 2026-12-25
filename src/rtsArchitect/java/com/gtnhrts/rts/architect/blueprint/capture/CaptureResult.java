package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Capture outcome: a complete immutable {@link Blueprint} on success, or a frozen failure code
 * and no partial blueprint on failure. Evidence is diagnostic-only and never enters the blueprint.
 */
public record CaptureResult(Optional<Blueprint> blueprint, CaptureEvidence evidence, String failureCode) {

    public static final String NO_FAILURE = "";
    private static final Set<String> FAILURE_CODES = Set.of("RTS-BLD-001", "RTS-BLD-006", "RTS-BLD-007",
            "RTS-BLD-014", "RTS-BLD-016");
    private static final Pattern CODE = Pattern.compile("RTS-BLD-[0-9]{3}");

    /**
     * Diagnostic-only evidence: revision, dimension, original selection corners, normalized size,
     * counts, codes and stable notes. No NBT values, container contents, energy, player data or
     * world coordinates of cells are present. Selection corners are kept only as allowed
     * diagnostics; they are never copied to the Blueprint.
     */
    public record CaptureEvidence(long revision, int dimension, BlockPos firstCorner, BlockPos secondCorner,
            GridPos size, int cellCount, int missingCount, int privacyFieldsDropped, List<String> codes,
            List<String> notes) {

        public CaptureEvidence {
            if (revision < 0) {
                throw new IllegalArgumentException("revision must be >= 0");
            }
            Objects.requireNonNull(firstCorner, "firstCorner");
            Objects.requireNonNull(secondCorner, "secondCorner");
            Objects.requireNonNull(size, "size");
            if (cellCount < 0 || missingCount < 0 || privacyFieldsDropped < 0) {
                throw new IllegalArgumentException("counts must be >= 0");
            }
            TreeSet<String> codeCopy = new TreeSet<>();
            for (String code : Objects.requireNonNull(codes, "codes")) {
                String value = Objects.requireNonNull(code, "code");
                if (!CODE.matcher(value).matches()) {
                    throw new IllegalArgumentException("invalid evidence code");
                }
                codeCopy.add(value);
            }
            codes = List.copyOf(codeCopy);
            TreeSet<String> noteCopy = new TreeSet<>();
            for (String note : Objects.requireNonNull(notes, "notes")) {
                String value = Objects.requireNonNull(note, "note").trim();
                if (value.isEmpty() || value.length() > 160
                        || value.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                    throw new IllegalArgumentException("invalid evidence note");
                }
                noteCopy.add(value);
            }
            notes = List.copyOf(noteCopy);
        }
    }

    public CaptureResult {
        Objects.requireNonNull(blueprint, "blueprint");
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(failureCode, "failureCode");
        if (!failureCode.isEmpty() && !FAILURE_CODES.contains(failureCode)) {
            throw new IllegalArgumentException("unsupported capture failure code");
        }
        if (failureCode.isEmpty() && blueprint.isEmpty()) {
            throw new IllegalArgumentException("successful capture requires a blueprint");
        }
        if (!failureCode.isEmpty() && blueprint.isPresent()) {
            throw new IllegalArgumentException("failed capture must not expose a partial blueprint");
        }
    }

    public static CaptureResult success(Blueprint blueprint, CaptureEvidence evidence) {
        return new CaptureResult(Optional.of(Objects.requireNonNull(blueprint, "blueprint")), evidence, NO_FAILURE);
    }

    public static CaptureResult failure(String failureCode, CaptureEvidence evidence) {
        return new CaptureResult(Optional.empty(), evidence, Objects.requireNonNull(failureCode, "failureCode"));
    }

    public boolean success() {
        return failureCode.isEmpty();
    }
}
