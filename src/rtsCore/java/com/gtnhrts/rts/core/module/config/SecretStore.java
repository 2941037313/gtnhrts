package com.gtnhrts.rts.core.module.config;

import java.io.IOException;

/** Isolated secret storage; values never participate in cfg snapshots, backups or diagnostics. */
public interface SecretStore {

    boolean isConfigured(String key);

    String read(String key) throws IOException;

    void write(String key, String value) throws IOException;

    void delete(String key) throws IOException;
}
