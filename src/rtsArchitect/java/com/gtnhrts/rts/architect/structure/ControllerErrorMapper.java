package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.archcore.structure.ControllerErrorKind;
import java.util.Set;

/**
 * Frozen fixture/contract error table. Real GT5u mErrorDisplayID values are not verified on this host;
 * every id/version outside this conservative table maps to UNKNOWN, never guessed from localized text.
 */
public final class ControllerErrorMapper {
    public static final int RAW_NONE = 0;
    public static final int RAW_STRUCTURE_MISSING = 1;
    public static final int RAW_STRUCTURE_MISMATCH = 2;
    public static final int RAW_MAINTENANCE = 3;
    /** GT versions whose fixture table is explicitly recognized; other versions are unsupported/UNKNOWN. */
    public static final Set<String> SUPPORTED_GT_VERSIONS = Set.of("5.09.45.2", "5.09.46.0");
    private ControllerErrorMapper() { }
    public static ControllerErrorKind map(int rawErrorCode, String gtVersion) {
        if (rawErrorCode == RAW_NONE) return ControllerErrorKind.NONE;
        if (gtVersion == null || !SUPPORTED_GT_VERSIONS.contains(gtVersion)) return ControllerErrorKind.UNKNOWN;
        return switch (rawErrorCode) {
            case RAW_STRUCTURE_MISSING -> ControllerErrorKind.STRUCTURE_MISSING;
            case RAW_STRUCTURE_MISMATCH -> ControllerErrorKind.STRUCTURE_MISMATCH;
            case RAW_MAINTENANCE -> ControllerErrorKind.MAINTENANCE;
            default -> ControllerErrorKind.UNKNOWN;
        };
    }
}
