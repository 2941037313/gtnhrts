package com.gtnhrts.rts.autocore.storage.registry;

public enum StorageAccessMode {
    DENIED(0), READ_ONLY(1), READ_WRITE(2);
    private final int privilege;
    StorageAccessMode(int privilege) { this.privilege = privilege; }
    /** Lower privilege wins; vetoes can only downgrade. */
    public StorageAccessMode min(StorageAccessMode other) {
        return other == null || privilege <= other.privilege ? this : other;
    }
    public boolean allowsWrite() { return this == READ_WRITE; }
}
