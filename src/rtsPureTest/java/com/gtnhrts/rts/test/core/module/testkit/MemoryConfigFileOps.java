package com.gtnhrts.rts.test.core.module.testkit;

import com.gtnhrts.rts.core.module.config.ConfigFileOps;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** In-memory file primitive fake with deterministic write/backup fault injection. */
public final class MemoryConfigFileOps implements ConfigFileOps {

    private final Map<String, String> files = new TreeMap<>();
    private final Map<String, String> backups = new TreeMap<>();
    public boolean failWrites;
    public boolean failBackups;
    public boolean failReads;

    @Override
    public Optional<String> read(String relativePath) throws IOException {
        if (failReads) {
            throw new IOException("injected read failure");
        }
        return Optional.ofNullable(files.get(relativePath));
    }

    @Override
    public void writeAtomic(String relativePath, String content) throws IOException {
        if (failWrites) {
            throw new IOException("injected write failure");
        }
        files.put(relativePath, content);
    }

    @Override
    public void backup(String relativePath) throws IOException {
        if (failBackups) {
            throw new IOException("injected backup failure");
        }
        String existing = files.get(relativePath);
        if (existing != null) {
            backups.put(relativePath, existing);
            files.put(relativePath + ".bak", existing);
        }
    }

    @Override
    public void delete(String relativePath) {
        files.remove(relativePath);
    }

    @Override
    public List<String> list(String relativeDirectory) {
        String prefix = relativeDirectory.endsWith("/") ? relativeDirectory : relativeDirectory + "/";
        List<String> result = new ArrayList<>();
        for (String path : new LinkedHashMap<>(files).keySet()) {
            if (path.startsWith(prefix)) {
                result.add(path);
            }
        }
        return List.copyOf(result);
    }

    public Map<String, String> files() {
        return java.util.Collections.unmodifiableMap(new TreeMap<>(files));
    }

    public Map<String, String> backups() {
        return java.util.Collections.unmodifiableMap(new TreeMap<>(backups));
    }

    public void put(String relativePath, String content) {
        files.put(relativePath, content);
    }
}
