package com.gtnhrts.rts.autocore.storage.registry;

/** Requested access direction; every non-READ intent requires READ_WRITE and its capability. */
public enum StorageIntent {
    READ,
    WITHDRAW,
    DEPOSIT;

    public boolean isWrite() {
        return this != READ;
    }

    public boolean writes() {
        return isWrite();
    }

    public StorageCapability requiredCapability() {
        return switch (this) {
            case READ -> StorageCapability.READ;
            case WITHDRAW -> StorageCapability.WITHDRAW;
            case DEPOSIT -> StorageCapability.DEPOSIT;
        };
    }
}
