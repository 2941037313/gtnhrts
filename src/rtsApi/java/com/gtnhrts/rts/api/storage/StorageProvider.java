package com.gtnhrts.rts.api.storage;

/** Read-only storage adapter; never clicks or mutates. Unknown containers are rejected or read as UNKNOWN. */
public interface StorageProvider {

    String providerId();

    boolean supports(StorageRef ref);

    StorageSnapshot read(StorageRef ref, long tick);
}
