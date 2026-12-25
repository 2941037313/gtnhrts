package com.gtnhrts.rts.autocore.recipe.favorite;

/** Stable P077 codes and message keys. No exception text or user data is ever put in a code. */
public final class FavoriteCodes {

    public static final String MODULE_ID = "automation.recipe.favorite";

    public static final String INVALID = "RTS-FAV-001";
    public static final String FORMAT_UNSUPPORTED = "RTS-FAV-002";
    public static final String FORMAT_TOO_NEW = "RTS-FAV-003";
    public static final String CORRUPT = "RTS-FAV-004";
    public static final String LIMIT = "RTS-FAV-005";
    public static final String CONFLICT = "RTS-FAV-006";
    public static final String READ_ONLY = "RTS-FAV-007";
    public static final String WRITE_FAILED = "RTS-FAV-008";
    public static final String NOT_FOUND = "RTS-FAV-009";
    public static final String IO = "RTS-FAV-010";

    public static final String INVALID_KEY = "rts.automation.favorite.diag.invalid";
    public static final String UNSUPPORTED_FORMAT_KEY = "rts.automation.favorite.diag.unsupported_format";
    public static final String TOO_NEW_KEY = "rts.automation.favorite.diag.too_new";
    public static final String CORRUPT_KEY = "rts.automation.favorite.diag.corrupt";
    public static final String LIMIT_KEY = "rts.automation.favorite.diag.limit";
    public static final String CONFLICT_KEY = "rts.automation.favorite.diag.conflict";
    public static final String READ_ONLY_KEY = "rts.automation.favorite.diag.read_only";
    public static final String WRITE_FAILED_KEY = "rts.automation.favorite.diag.write_failed";
    public static final String NOT_FOUND_KEY = "rts.automation.favorite.diag.not_found";
    public static final String IO_KEY = "rts.automation.favorite.diag.io";

    private FavoriteCodes() {}

    public static String messageKeyFor(FavoriteMatchStatus status) {
        if (status == null) {
            return INVALID_KEY;
        }
        return "rts.automation.favorite.match." + status.name().toLowerCase(java.util.Locale.ROOT);
    }
}
