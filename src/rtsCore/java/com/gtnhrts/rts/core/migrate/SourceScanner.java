package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Bounded read-only tree walker on injected StoreFileOps; never follows symlinks or mutates sources. */
public final class SourceScanner {
    public static final int DEFAULT_MAX_FILES = 512;
    public static final long DEFAULT_MAX_BYTES = 16L * 1024L * 1024L;
    private final StoreFileOps ops;
    private final int maxFiles;
    private final long maxBytes;

    public SourceScanner(StoreFileOps ops) { this(ops, DEFAULT_MAX_FILES, DEFAULT_MAX_BYTES); }
    public SourceScanner(StoreFileOps ops, int maxFiles, long maxBytes) {
        this.ops = Objects.requireNonNull(ops, "ops");
        if (maxFiles <= 0 || maxBytes <= 0) throw new IllegalArgumentException("limits must be positive");
        this.maxFiles = maxFiles;
        this.maxBytes = maxBytes;
    }
    public int maxFiles() { return maxFiles; }
    public long maxBytes() { return maxBytes; }

    public record ScanOutcome(List<FileSnapshot> files, List<String> warnings) {
        public ScanOutcome {
            files = List.copyOf(files);
            warnings = List.copyOf(warnings);
        }
    }

    public ScanOutcome scan(Path root) {
        List<FileSnapshot> files = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        try {
            Path normalized = root.toAbsolutePath().normalize();
            if (!ops.exists(normalized)) {
                warnings.add("source-root-missing");
                return new ScanOutcome(files, warnings);
            }
            if (ops.isSymbolicLink(normalized)) {
                warnings.add("source-root-symlink-skipped");
                return new ScanOutcome(files, warnings);
            }
            walk(normalized, normalized, "", files, warnings);
        } catch (IOException | RuntimeException failure) {
            warnings.add("scan-failed:" + failure.getClass().getSimpleName());
        }
        files.sort((a, b) -> a.relativePath().compareTo(b.relativePath()));
        return new ScanOutcome(files, warnings);
    }

    private void walk(Path root, Path directory, String prefix, List<FileSnapshot> files, List<String> warnings)
            throws IOException {
        for (Path child : ops.list(directory)) {
            String rel = prefix.isEmpty() ? child.getFileName().toString() : prefix + "/" + child.getFileName();
            if (ops.isSymbolicLink(child)) {
                warnings.add("symlink-skipped:" + rel);
                continue;
            }
            byte[] bytes = null;
            try {
                bytes = ops.readAllBytes(child);
            } catch (IOException maybeDirectory) {
                List<Path> nested = ops.list(child);
                if (!nested.isEmpty()) {
                    walk(root, child, rel, files, warnings);
                    continue;
                }
                warnings.add("unreadable:" + rel);
                continue;
            }
            if (files.size() >= maxFiles) {
                warnings.add("file-count-limit-exceeded");
                return;
            }
            if (bytes.length > maxBytes) {
                warnings.add("file-too-large:" + rel);
                continue;
            }
            files.add(new FileSnapshot(rel, bytes.length, ImportCodec.sha256(bytes), 0L));
        }
    }

    public byte[] read(Path root, String relative) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(relative).normalize();
        if (!target.startsWith(base) || target.equals(base)) throw new IOException("path escapes source root");
        Path current = base;
        for (Path part : base.relativize(target)) {
            current = current.resolve(part);
            if (ops.exists(current) && ops.isSymbolicLink(current)) throw new IOException("symlink refused");
        }
        if (!ops.exists(target)) throw new IOException("missing source");
        if (ops.size(target) > maxBytes) throw new IOException("file exceeds limit");
        return ops.readAllBytes(target);
    }
}
