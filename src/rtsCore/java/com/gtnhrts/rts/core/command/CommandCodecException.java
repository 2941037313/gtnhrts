package com.gtnhrts.rts.core.command;

/** Raised internally when a persisted command record is malformed or inconsistent. */
public final class CommandCodecException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CommandCodecException(String message) {
        super(message);
    }

    public CommandCodecException(String message, Throwable cause) {
        super(message, cause);
    }
}
