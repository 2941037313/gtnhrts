package com.gtnhrts.rts.autocore.item;

import java.util.Objects;

/** Stable identity/NBT failure with a safe diagnostic reason; never contains raw NBT or names. */
public final class ItemIdentityException extends RuntimeException {

    public static final String UNKNOWN_OR_INVALID = "RTS-RES-003";
    public static final String INVALID_NBT = "RTS-RES-015";
    private final String code;
    private final String reason;
    private final long limit;

    public ItemIdentityException(String code, String reason) {
        this(code, reason, 0L);
    }

    public ItemIdentityException(String code, String reason, long limit) {
        super(Objects.requireNonNull(code, "code") + ":" + Objects.requireNonNull(reason, "reason"));
        if (!UNKNOWN_OR_INVALID.equals(code) && !INVALID_NBT.equals(code)) {
            throw new IllegalArgumentException("unsupported item identity code " + code);
        }
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
        this.code = code;
        this.reason = reason;
        this.limit = limit;
    }

    public String code() {
        return code;
    }

    public String reason() {
        return reason;
    }

    /** Numeric limit for too-deep/too-many/too-long, otherwise zero. */
    public long limit() {
        return limit;
    }
}
