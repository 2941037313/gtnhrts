package com.gtnhrts.rts.automation.storage.registry;

import java.util.Map;
import java.util.Objects;

public final class StorageRegistryException extends IllegalStateException {
    private final String code;
    private final String messageKey;
    private final Map<String, String> args;

    public StorageRegistryException(String code, String messageKey, Map<String, String> args) {
        super(Objects.requireNonNull(code, "code"));
        if (!code.equals("RTS-RES-003") && !code.equals("RTS-RES-013")) {
            throw new IllegalArgumentException("unsupported storage registry code");
        }
        this.code = code;
        this.messageKey = Objects.requireNonNull(messageKey, "messageKey");
        this.args = Map.copyOf(Objects.requireNonNull(args, "args"));
    }
    public StorageRegistryException(String code, String messageKey) {
        this(code, messageKey, Map.of());
    }
    public String code() { return code; }
    public String messageKey() { return messageKey; }
    public Map<String, String> args() { return args; }
}
