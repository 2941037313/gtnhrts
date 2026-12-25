package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Stable read-only evidence for one MM observation: version/source/tick/revision/dimension,
 * primary failure code (empty on success), all supporting frozen codes, stable notes and the
 * explicit rejected cells from range checking. Never contains NBT values, inventory, energy
 * internals, chat prose or exception text.
 */
public record MmEvidence(long observedAtTick, long worldRevision, int dimension, String source,
        String modVersion, String primaryCode, List<String> codes, List<String> notes,
        List<GridPos> rejectedCells, int checkedCells) {

    public static final String CODE_MM_UNAVAILABLE = "RTS-BLD-027";
    public static final String CODE_MM_CAPABILITY_DENIED = "RTS-BLD-028";
    public static final String CODE_MM_OUT_OF_RANGE = "RTS-BLD-029";
    private static final Set<String> ALLOWED_CODES = Set.of("RTS-BLD-015", "RTS-BLD-016", "RTS-BLD-027",
            "RTS-BLD-028", "RTS-BLD-029");
    private static final Set<String> PRIMARY_CODES = Set.of("", CODE_MM_UNAVAILABLE, CODE_MM_CAPABILITY_DENIED,
            CODE_MM_OUT_OF_RANGE);

    public MmEvidence {
        if (observedAtTick < 0 || worldRevision < 0) {
            throw new IllegalArgumentException("observedAtTick and worldRevision must be >= 0");
        }
        Objects.requireNonNull(source, "source");
        if (source.isEmpty() || source.length() > 128) {
            throw new IllegalArgumentException("source must be 1..128 characters");
        }
        modVersion = Objects.requireNonNull(modVersion, "modVersion");
        if (modVersion.length() > 64) {
            throw new IllegalArgumentException("modVersion must be at most 64 characters");
        }
        Objects.requireNonNull(primaryCode, "primaryCode");
        if (!PRIMARY_CODES.contains(primaryCode)) {
            throw new IllegalArgumentException("primaryCode must be empty or a frozen MM code");
        }
        TreeSet<String> codeCopy = new TreeSet<>();
        for (String code : Objects.requireNonNull(codes, "codes")) {
            String present = Objects.requireNonNull(code, "code");
            if (!ALLOWED_CODES.contains(present)) {
                throw new IllegalArgumentException("unsupported evidence code");
            }
            codeCopy.add(present);
        }
        if (!primaryCode.isEmpty() && !codeCopy.contains(primaryCode)) {
            throw new IllegalArgumentException("primaryCode must be present in codes");
        }
        codes = List.copyOf(codeCopy);
        TreeSet<String> noteCopy = new TreeSet<>();
        for (String note : Objects.requireNonNull(notes, "notes")) {
            String present = Objects.requireNonNull(note, "note").trim();
            if (present.isEmpty() || present.length() > 180) {
                throw new IllegalArgumentException("note must be 1..180 characters");
            }
            for (int i = 0; i < present.length(); i++) {
                char c = present.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("note must not contain control characters");
                }
            }
            noteCopy.add(present);
        }
        notes = List.copyOf(noteCopy);
        List<GridPos> cells = new ArrayList<>();
        for (GridPos cell : Objects.requireNonNull(rejectedCells, "rejectedCells")) {
            cells.add(Objects.requireNonNull(cell, "rejected cell"));
        }
        cells.sort((left, right) -> {
            int byX = Integer.compare(left.x(), right.x());
            if (byX != 0) {
                return byX;
            }
            int byY = Integer.compare(left.y(), right.y());
            return byY != 0 ? byY : Integer.compare(left.z(), right.z());
        });
        rejectedCells = List.copyOf(new java.util.LinkedHashSet<>(cells));
        if (checkedCells < 0) {
            throw new IllegalArgumentException("checkedCells must be >= 0");
        }
    }

    public boolean success() {
        return primaryCode.isEmpty() && codes.isEmpty() && rejectedCells.isEmpty();
    }

    public boolean hasCode(String code) {
        return codes.contains(code);
    }
}
