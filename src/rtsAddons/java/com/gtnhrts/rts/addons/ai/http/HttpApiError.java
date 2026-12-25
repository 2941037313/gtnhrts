package com.gtnhrts.rts.addons.ai.http;

/** Typed error response contract: only code/messageKey/requestId, never upstream bodies, paths, secrets or stacks. */
public final class HttpApiError extends RuntimeException {
    public static final String MODULE_DISABLED = "RTS-AI-001", PROVIDER = "RTS-AI-002", HTTP_DISABLED = "RTS-AI-006", AUTH = "RTS-AI-007";
    public static final String FORBIDDEN = "RTS-AI-008", BAD_REQUEST = "RTS-AI-009", RATE = "RTS-AI-010", TOO_LARGE = "RTS-AI-011";
    public static final String BAD_ROUTE = "RTS-AI-012", TOOL_UNKNOWN = "RTS-AI-013", ARGS = "RTS-AI-014", APPROVAL_REQUIRED = "RTS-AI-015";
    public static final String APPROVAL_MISMATCH = "RTS-AI-016", APPROVAL_USED = "RTS-AI-017", APPROVAL_DENIED = "RTS-AI-018";
    public static final String CANCELLED = "RTS-AI-019", UNCERTAIN = "RTS-AI-020";
    private final int status; private final String code; private final String messageKey;
    public HttpApiError(int status, String code, String messageKey) {
        super(code + ":" + messageKey);
        if (status < 400 || code == null || !code.matches("RTS-AI-[0-9]{3}") || messageKey == null || !messageKey.startsWith("rts.ai.http.")) throw new IllegalArgumentException("invalid HTTP API error");
        this.status = status; this.code = code; this.messageKey = messageKey;
    }
    public int status() { return status; }
    public String code() { return code; }
    public String messageKey() { return messageKey; }
    public String responseJson(String requestId) {
        String safe = requestId != null && requestId.matches("[A-Za-z0-9._-]{1,64}") ? requestId : "unknown";
        return "{\"code\":\"" + code + "\",\"messageKey\":\"" + messageKey + "\",\"requestId\":\"" + safe + "\"}";
    }
    @Override public String toString() { return "HttpApiError[status=" + status + ",code=" + code + "]"; }
    public static HttpApiError auth() { return new HttpApiError(401, AUTH, "rts.ai.http.error.auth"); }
    public static HttpApiError forbidden() { return new HttpApiError(403, FORBIDDEN, "rts.ai.http.error.forbidden"); }
    public static HttpApiError badRequest() { return new HttpApiError(400, BAD_REQUEST, "rts.ai.http.error.badRequest"); }
    public static HttpApiError tooLarge() { return new HttpApiError(413, TOO_LARGE, "rts.ai.http.error.tooLarge"); }
    public static HttpApiError rate() { return new HttpApiError(429, RATE, "rts.ai.http.error.rateLimited"); }
    public static HttpApiError route(int status) { return new HttpApiError(status, BAD_ROUTE, status == 405 ? "rts.ai.http.error.methodNotAllowed" : "rts.ai.http.error.notFound"); }
}
