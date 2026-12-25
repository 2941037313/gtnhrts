package com.gtnhrts.rts.addons.ai.provider;
/** Stable sanitized error, never carries upstream body, headers, URL or credentials. */
public record ProviderError(String code, String messageKey, boolean retryable) {
    public static final String NOT_CONFIGURED = "RTS-AI-101";
    public static final String INVALID_CONFIG = "RTS-AI-102";
    public static final String MISSING_KEY = "RTS-AI-103";
    public static final String AUTH = "RTS-AI-104";
    public static final String RATE_LIMIT = "RTS-AI-105";
    public static final String SERVER = "RTS-AI-106";
    public static final String TIMEOUT = "RTS-AI-107";
    public static final String TRANSPORT = "RTS-AI-108";
    public static final String BAD_RESPONSE = "RTS-AI-109";
    public static final String STREAM_TRUNCATED = "RTS-AI-110";
    public static final String TOO_LARGE = "RTS-AI-111";
    public static final String CANCELLED = "RTS-AI-112";
    public static final String TOOL_INCOMPLETE = "RTS-AI-113";
    public static final String REDIRECT = "RTS-AI-114";
    public ProviderError { if (code == null || messageKey == null || !code.matches("RTS-AI-[0-9]{3}") || !messageKey.matches("rts\\.ai\\.provider\\.[a-z][A-Za-z0-9._-]*")) throw new IllegalArgumentException("invalid provider error"); }
    public static ProviderError of(String code, String key) { return new ProviderError(code, key, false); }
    public static ProviderError retryable(String code, String key) { return new ProviderError(code, key, true); }
}
