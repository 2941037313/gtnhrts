package com.gtnhrts.rts.core.module.config;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** NIO implementation: same-directory temp file, fsync, atomic move and backup; failures keep the old file. */
public final class NioConfigFileOps implements ConfigFileOps {

    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final Path baseDirectory;

    public NioConfigFileOps(Path baseDirectory) {
        this.baseDirectory = baseDirectory.toAbsolutePath().normalize();
    }

    private Path resolve(String relativePath) {
        Path resolved = baseDirectory.resolve(relativePath).normalize();
        if (!resolved.startsWith(baseDirectory)) {
            throw new IllegalArgumentException("path escapes data root");
        }
        return resolved;
    }

    @Override
    public Optional<String> read(String relativePath) throws IOException {
        Path path = resolve(relativePath);
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        return Optional.of(Files.readString(path, StandardCharsets.UTF_8));
    }

    @Override
    public void writeAtomic(String relativePath, String content) throws IOException {
        Path target = resolve(relativePath);
        Files.createDirectories(target.getParent());
        long pid = ProcessHandle.current().pid();
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + pid + "-" + SEQUENCE.incrementAndGet());
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IOException("atomic move is not supported for " + target, unsupported);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best effort cleanup; the old target was never replaced
            }
            throw failure;
        }
    }

    @Override
    public void backup(String relativePath) throws IOException {
        Path source = resolve(relativePath);
        if (!Files.exists(source)) {
            return;
        }
        Path backup = source.resolveSibling(source.getFileName() + ".bak");
        byte[] bytes = Files.readAllBytes(source);
        Files.write(backup, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    @Override
    public void delete(String relativePath) throws IOException {
        Files.deleteIfExists(resolve(relativePath));
    }

    @Override
    public List<String> list(String relativeDirectory) throws IOException {
        Path dir = resolve(relativeDirectory);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.forEach(path -> names.add(path.getFileName().toString()));
        }
        Collections.sort(names);
        return List.copyOf(names);
    }

    @Override
    public void writeSecret(String relativePath, String value) throws IOException {
        Path target = resolve(relativePath);
        Files.createDirectories(target.getParent());
        try {
            Files.setPosixFilePermissions(target.getParent(), PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException unsupported) {
            // Windows: rely on the current-user ACL inherited from the private data root.
        }
        writeAtomic(relativePath, value);
        try {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException unsupported) {
            // Windows ACL equivalent is provided by the filesystem; no POSIX mode exists.
        }
    }
}
