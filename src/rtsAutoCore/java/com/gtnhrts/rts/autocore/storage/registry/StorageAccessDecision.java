package com.gtnhrts.rts.autocore.storage.registry;

import java.util.Objects;

/** Pure access result; allowed is only this layer's approval, never window/receipt confirmation. */
public record StorageAccessDecision(
        boolean allowed,
        StorageAccessMode effectiveMode,
        String reasonCode,
        String messageKey) {

    public StorageAccessDecision {
        Objects.requireNonNull(effectiveMode, "effectiveMode");
        reasonCode = reasonCode == null ? "" : reasonCode;
        messageKey = messageKey == null ? "" : messageKey;
    }

    public static StorageAccessDecision allow(StorageAccessMode mode) {
        return new StorageAccessDecision(true, mode, "", "");
    }

    public static StorageAccessDecision allow(StorageAccessMode mode, String code, String messageKey) {
        return new StorageAccessDecision(true, mode, code, messageKey);
    }

    public static StorageAccessDecision deny(StorageAccessMode mode, String code, String messageKey) {
        return new StorageAccessDecision(false, mode, code, messageKey);
    }

    public static StorageAccessDecision deny(String code, String messageKey) {
        return new StorageAccessDecision(false, StorageAccessMode.DENIED, code, messageKey);
    }
}
