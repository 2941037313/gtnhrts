package com.gtnhrts.rts.core.migrate;

import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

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

    private record Pending(Path path, String relativePath) { }

    /**
     * Best-first traversal over canonical '/'-relative paths. The file-count cut is applied only
     * after that global order is established, so filesystem list order cannot change the kept set.
     */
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
            PriorityQueue<Pending> pending = new PriorityQueue<>(Comparator.comparing(Pending::relativePath));
            enqueue(normalized, "", pending);
            while (!pending.isEmpty()) {
                Pending next = pending.poll();
                Path child = next.path();
                String rel = next.relativePath();
                if (ops.isSymbolicLink(child)) {
                    warnings.add("symlink-skipped:" + rel);
                    continue;
                }
                byte[] bytes;
                try {
                    bytes = ops.readAllBytes(child);
                } catch (IOException maybeDirectory) {
                    List<Path> nested = ops.list(child);
                    if (!nested.isEmpty()) {
                        enqueue(child, rel, pending);
                        continue;
                    }
                    warnings.add("unreadable:" + rel);
                    continue;
                }
                if (files.size() >= maxFiles) {
                    warnings.add("file-count-limit-exceeded");
                    break;
                }
                if (bytes.length > maxBytes) {
                    warnings.add("file-too-large:" + rel);
                    continue;
                }
                files.add(new FileSnapshot(rel, bytes.length, ImportCodec.sha256(bytes), 0L));
            }
        } catch (IOException | RuntimeException failure) {
            warnings.add("scan-failed:" + failure.getClass().getSimpleName());
        }
        files.sort((a, b) -> a.relativePath().compareTo(b.relativePath()));
        return new ScanOutcome(files, warnings);
    }

    private void enqueue(Path directory, String prefix, PriorityQueue<Pending> pending) throws IOException {
        for (Path child : ops.list(directory)) {
            String name = child.getFileName() == null ? child.toString() : child.getFileName().toString();
            String rel = prefix.isEmpty() ? name : prefix + "/" + name;
            pending.add(new Pending(child, rel));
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
