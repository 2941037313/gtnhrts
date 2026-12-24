package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Immutable copies of legacy sources under backups/imports/<importId>/files plus a JSON manifest. */
public final class BackupStore {
    private final Path backupsRoot;
    private final StoreFileOps ops;
    public BackupStore(Path backupsRoot, StoreFileOps ops) {
        this.backupsRoot = Objects.requireNonNull(backupsRoot, "backupsRoot").toAbsolutePath().normalize();
        this.ops = Objects.requireNonNull(ops, "ops");
    }
    public Path backupSources(String importId, Path sourceRoot, List<FileSnapshot> snapshots) throws IOException {
        if (importId == null || !importId.matches("[A-Za-z0-9._-]{1,64}")) throw new IOException("invalid importId");
        Objects.requireNonNull(sourceRoot, "sourceRoot");
        Objects.requireNonNull(snapshots, "snapshots");
        Path base = backupsRoot.resolve(importId).normalize();
        if (!base.startsWith(backupsRoot)) throw new IOException("backup escapes root");
        StringBuilder manifest = new StringBuilder("{\"importId\":\"").append(importId).append("\",\"files\":[");
        boolean first = true;
        for (FileSnapshot snapshot : snapshots) {
            String rel = snapshot.relativePath();
            if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..") || rel.contains("\\")) continue;
            Path source = sourceRoot.toAbsolutePath().normalize().resolve(rel).normalize();
            byte[] bytes = ops.readAllBytes(source);
            if (bytes.length != snapshot.bytes() || !ImportCodec.sha256(bytes).equals(snapshot.sha256())) {
                throw new IOException("source changed while backing up: " + rel);
            }
            Path target = base.resolve("files").resolve(rel).normalize();
            if (!target.startsWith(base)) throw new IOException("unsafe backup path");
            ops.createDirectories(target.getParent());
            ops.writeNew(target, bytes);
            ops.forceFile(target);
            if (!first) manifest.append(',');
            first = false;
            manifest.append("{\"path\":\"").append(escape(rel)).append("\",\"bytes\":").append(bytes.length)
                    .append(",\"sha256\":\"").append(snapshot.sha256()).append("\"}");
        }
        manifest.append("]}");
        Path manifestPath = base.resolve("manifest.json");
        ops.createDirectories(base);
        ops.writeNew(manifestPath, manifest.toString().getBytes(StandardCharsets.UTF_8));
        ops.forceFile(manifestPath);
        return base;
    }
    public Path directory(String importId) { return backupsRoot.resolve(importId).normalize(); }
    public String manifest(String importId) throws IOException {
        return new String(ops.readAllBytes(directory(importId).resolve("manifest.json")), StandardCharsets.UTF_8);
    }
    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
