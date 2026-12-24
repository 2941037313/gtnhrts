package com.gtnhrts.rts.api.ledger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Ledger denial carrying a stable RTS-RES-NNN code, a message key and diagnostic arguments.
 * Callers convert it to a Diagnostic; exception text is not shown to players.
 */
public class ReservationDeniedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String errorCode;
    private final String messageKey;
    private final Map<String, String> args;

    public ReservationDeniedException(String errorCode) {
        this(errorCode, "", Collections.<String, String>emptyMap(), null);
    }

    public ReservationDeniedException(String errorCode, String messageKey) {
        this(errorCode, messageKey, Collections.<String, String>emptyMap(), null);
    }

    public ReservationDeniedException(String errorCode, String messageKey, Map<String, String> args) {
        this(errorCode, messageKey, args, null);
    }

    public ReservationDeniedException(
            String errorCode, String messageKey, Map<String, String> args, Throwable cause) {
        super(Objects.requireNonNull(errorCode, "errorCode")
                + (messageKey == null || messageKey.isEmpty() ? "" : " " + messageKey), cause);
        if (!errorCode.matches("RTS-RES-[0-9]{3}")) {
            throw new IllegalArgumentException("errorCode must be RTS-RES-NNN");
        }
        Objects.requireNonNull(messageKey, "messageKey");
        this.errorCode = errorCode;
        this.messageKey = messageKey;
        this.args = copyArgs(args);
    }

    private static Map<String, String> copyArgs(Map<String, String> source) {
        Objects.requireNonNull(source, "args");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "args key"),
                    Objects.requireNonNull(entry.getValue(), "args value"));
        }
        return Collections.unmodifiableMap(copy);
    }

    public String errorCode() {
        return errorCode;
    }

    public String messageKey() {
        return messageKey;
    }

    public Map<String, String> args() {
        return args;
    }
}
