package com.gtnhrts.rts.core.store;

public enum RecoveryAction {
    KEEP_READONLY,
    REBUILD_FROM_DEFAULT,
    RESTORE_BACKUP,
    ABANDON_AND_UNBLOCK
}
