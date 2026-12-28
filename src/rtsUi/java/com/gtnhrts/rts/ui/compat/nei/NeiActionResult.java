package com.gtnhrts.rts.ui.compat.nei;

import java.util.Objects;

/**
 * Result of a request originating on a NEI surface. {@link Status#OPENED} only means the R2 view
 * accepted the request or the whitelisted PLAYER_UI command was handed to the command path; it
 * never means a task started, stock was reserved, or an order succeeded.
 */
public record NeiActionResult(Status status, String code, String messageKey, String requestId) {

    public enum Status {
        OPENED,
        INCOMPATIBLE,
        ERROR
    }

    public NeiActionResult {
        Objects.requireNonNull(status, "status");
        code = code == null ? "" : code;
        messageKey = messageKey == null ? "" : messageKey;
        requestId = requestId == null ? "" : requestId;
    }

    public static NeiActionResult opened(String requestId) {
        return new NeiActionResult(Status.OPENED, "", "", requestId);
    }

    public static NeiActionResult incompatible(String code, String messageKey) {
        return new NeiActionResult(Status.INCOMPATIBLE, code, messageKey, "");
    }

    public static NeiActionResult error(String code, String messageKey, String requestId) {
        return new NeiActionResult(Status.ERROR, code, messageKey, requestId);
    }

    public boolean opened() {
        return status == Status.OPENED;
    }
}
