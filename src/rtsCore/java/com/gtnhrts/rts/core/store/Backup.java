package com.gtnhrts.rts.core.store;

public record Backup(String file, String sha256, int dataVersion, String createdAt, String reason) {}
