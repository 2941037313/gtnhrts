package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataEnvelope;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Durable pure-core data store implementing C09 load order, CAS, atomic backup, quarantine and WAL recovery. */
public final class DataStoreImpl implements DataStore {

    public static final int MAX_DEPTH = 32;
    public static final int MAX_NODES = 200_000;
    private static final DateTimeFormatter WRITTEN = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter BACKUP_UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final AtomicLong SEQ = new AtomicLong();

    private final DataRoot root;
    private final KindRegistry kinds;
    private final StoreFileOps ops;
    private final Clock clock;
    private final DiagnosticSink sink;
    private final String sessionId;
    private final FileJournal journal;
    private final ConcurrentHashMap<DataKey, Object> locks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DataKey, String> blocked = new ConcurrentHashMap<>();

    public DataStoreImpl(DataRoot root, KindRegistry kinds, StoreFileOps ops, Clock clock,
            DiagnosticSink sink, String sessionId) {
        this.root = Objects.requireNonNull(root, "root");
        this.kinds = Objects.requireNonNull(kinds, "kinds");
        this.ops = Objects.requireNonNull(ops, "ops");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.journal = new FileJournal(root, ops, sink, clock);
    }

    public FileJournal journal() {
        return journal;
    }

    public KindRegistry kinds() {
        return kinds;
    }

    private KindSpec spec(DataKey key) {
        try {
            return kinds.require(key);
        } catch (RuntimeException invalid) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidKey", Map.of("kind", key.kind()));
        }
    }

    private Path path(DataKey key, KindSpec spec) {
        try {
            Path path = ScopePaths.data(root, key, spec);
            verifyNoLinks(path);
            return path;
        } catch (DataStoreException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidKey");
        }
    }

    private void verifyNoLinks(Path path) {
        try {
            if (!path.normalize().startsWith(root.directory())) {
                throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidPath");
            }
            Path current = root.directory();
            Path relative = root.directory().relativize(path.normalize());
            for (Path part : relative) {
                current = current.resolve(part);
                if (ops.exists(current) && ops.isSymbolicLink(current)) {
                    throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.symlink");
                }
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private DataStoreException failure(String code, String messageKey, Throwable cause) {
        return new DataStoreException(code, messageKey);
    }

    private DataStoreException code(String code, String detail) {
        return new DataStoreException(code, "rts.core.data.diag." + code, Map.of("detail", detail));
    }

    private void emitWal(String code, String messageKey, Severity severity, Map<String, String> extra) {
        Map<String, String> fields = new LinkedHashMap<>(extra);
        fields.put("messageKey", messageKey);
        sink.emit(new DiagnosticEvent(0L, clock.millis(), "core", code, severity, null, sessionId, fields, null, null));
    }

    private void emit(DataKey key, String code, String messageKey, Severity severity, Map<String, String> extra) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("kind", key.kind());
        fields.put("name", key.name());
        fields.put("messageKey", messageKey);
        fields.putAll(extra);
        sink.emit(new DiagnosticEvent(0L, clock.millis(), "core", code, severity, null, sessionId, fields, null, null));
    }

    @Override
    public <T> StoreHandle<T> handle(DataKey key, Codec<T> codec) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(codec, "codec");
        spec(key);
        return new Handle<>(key, codec);
    }

    @Override
    public <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(codec, "codec");
        spec(key);
        return new ReadOnly<>(key, codec);
    }

    private final class ReadOnly<T> implements ReadOnlyHandle<T> {
        private final DataKey key;
        private final Codec<T> codec;
        private boolean closed;

        ReadOnly(DataKey key, Codec<T> codec) {
            this.key = key;
            this.codec = codec;
        }

        @Override
        public Optional<T> load() {
            if (closed) {
                throw new IllegalStateException("handle closed");
            }
            KindSpec spec = spec(key);
            Path file = path(key, spec);
            try {
                synchronized (lock(key)) {
                    if (!ops.exists(file)) {
                        return Optional.empty();
                    }
                    checkSize(file, spec, key);
                    return Optional.of(decode(key, codec, read(file)).payload());
                }
            } catch (IOException failure) {
                throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
            }
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final class Handle<T> implements StoreHandle<T> {
        private final DataKey key;
        private final Codec<T> codec;
        private boolean closed;

        Handle(DataKey key, Codec<T> codec) {
            this.key = key;
            this.codec = codec;
        }

        @Override
        public Optional<T> load() {
            ensureOpen();
            return loadInternal(key, codec, true);
        }

        @Override
        public Optional<String> currentChecksum() {
            ensureOpen();
            KindSpec spec = spec(key);
            Path file = path(key, spec);
            synchronized (lock(key)) {
                String block = blocked.get(key);
                if (block != null) {
                    throw code(block, "blocked");
                }
                try {
                    if (!ops.exists(file)) {
                        return Optional.empty();
                    }
                    long size = ops.size(file);
                    if (size > spec.maxBytes()) {
                        throw code("RTS-DATA-003", "size");
                    }
                    byte[] bytes = ops.readAllBytes(file);
                    // Same envelope/codec/kind/scope/checksum validation as load/save. This
                    // read-only probe never quarantines, rebuilds, deletes, blocks or emits.
                    return Optional.of(decode(key, codec, bytes).checksum());
                } catch (DataStoreException failure) {
                    throw failure;
                } catch (IOException failure) {
                    throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
                }
            }
        }

        @Override
        public String save(T value, String expectedChecksum) {
            ensureOpen();
            Objects.requireNonNull(value, "value");
            return saveInternal(key, codec, value, expectedChecksum);
        }

        @Override
        public Backup backup(String reason) {
            ensureOpen();
            return backupInternal(key, codec, reason);
        }

        @Override
        public void delete(String expectedChecksum) {
            ensureOpen();
            deleteInternal(key, codec, expectedChecksum);
        }

        @Override
        public void close() {
            closed = true;
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("handle closed");
            }
        }
    }

    private Object lock(DataKey key) {
        return locks.computeIfAbsent(key, ignored -> new Object());
    }

    @SuppressWarnings("unchecked")
    private <T> Optional<T> loadInternal(DataKey key, Codec<T> codec, boolean effects) {
        KindSpec spec = spec(key);
        Path file = path(key, spec);
        synchronized (lock(key)) {
            String block = blocked.get(key);
            if (block != null) {
                throw code(block, "blocked");
            }
            try {
                if (!ops.exists(file)) {
                    return Optional.empty();
                }
                long size = ops.size(file);
                if (size > spec.maxBytes()) {
                    throw code("RTS-DATA-003", "size");
                }
                byte[] bytes = ops.readAllBytes(file);
                try {
                    return Optional.of(decode(key, codec, bytes).payload());
                } catch (DataStoreException corrupt) {
                    if (!effects) {
                        throw corrupt;
                    }
                    switch (spec.policy()) {
                        case REBUILDABLE -> {
                            quarantine(key, spec, bytes);
                            safeDelete(file);
                            emit(key, corrupt.code(), "rts.core.data.diag.cache-rebuilt", Severity.INFO, Map.of());
                            return Optional.empty();
                        }
                        case QUARANTINE, FAIL_CLOSED -> {
                            if (!corrupt.code().equals("RTS-DATA-002") && !corrupt.code().equals("RTS-DATA-007")) {
                                quarantine(key, spec, bytes);
                            }
                            blocked.put(key, corrupt.code());
                            emit(key, corrupt.code(), corrupt.messageKey(), Severity.ERROR, corrupt.fields());
                            throw corrupt;
                        }
                        default -> throw corrupt;
                    }
                }
            } catch (DataStoreException failure) {
                throw failure;
            } catch (IOException failure) {
                throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
            }
        }
    }

    private void checkSize(Path file, KindSpec spec, DataKey key) {
        try {
            if (ops.size(file) > spec.maxBytes()) {
                throw code("RTS-DATA-003", "size");
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private byte[] read(Path file) {
        try {
            return ops.readAllBytes(file);
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private <T> DataEnvelope<T> decode(DataKey key, Codec<T> codec, byte[] bytes) {
        return EnvelopeCodec.decode(bytes, codec, key.kind(), ScopeKey.of(key.scope()).value());
    }

    private String utc() {
        return WRITTEN.format(clock.instant());
    }

    private String backupUtc() {
        return BACKUP_UTC.format(clock.instant());
    }

    private <T> String saveInternal(DataKey key, Codec<T> codec, T value, String expectedChecksum) {
        KindSpec spec = spec(key);
        Path file = path(key, spec);
        synchronized (lock(key)) {
            String block = blocked.get(key);
            if (block != null) {
                throw code("RTS-DATA-006", block);
            }
            try {
                String current = currentChecksum(key, codec, file, spec);
                if (!Objects.equals(expectedChecksum, current)) {
                    throw code("RTS-DATA-005", "conflict");
                }
                byte[] encoded = EnvelopeCodec.encode(codec, key.kind(), ScopeKey.of(key.scope()).value(), value, utc());
                if (encoded.length > spec.maxBytes()) {
                    throw code("RTS-DATA-003", "size");
                }
                DataEnvelope<T> envelope = EnvelopeCodec.decode(encoded, codec, key.kind(), ScopeKey.of(key.scope()).value());
                writeReplacing(key, spec, file, encoded, envelope.checksum(), envelope.dataVersion());
                return envelope.checksum();
            } catch (DataStoreException failure) {
                if (failure.code().equals("RTS-DATA-001") || failure.code().equals("RTS-DATA-003")
                        || failure.code().equals("RTS-DATA-002") || failure.code().equals("RTS-DATA-007")) {
                    if (blocked.containsKey(key)) {
                        throw code("RTS-DATA-006", blocked.get(key));
                    }
                }
                throw failure;
            }
        }
    }

    private <T> String currentChecksum(DataKey key, Codec<T> codec, Path file, KindSpec spec) {
        try {
            if (!ops.exists(file)) {
                return null;
            }
            try {
                return decode(key, codec, read(file)).checksum();
            } catch (DataStoreException corrupt) {
                if (spec.policy() == FailurePolicy.REBUILDABLE) {
                    quarantine(key, spec, read(file));
                    safeDelete(file);
                    emit(key, corrupt.code(), "rts.core.data.diag.cache-rebuilt", Severity.INFO, Map.of());
                    return null;
                }
                if (!corrupt.code().equals("RTS-DATA-002") && !corrupt.code().equals("RTS-DATA-007")) {
                    quarantine(key, spec, read(file));
                }
                blocked.put(key, corrupt.code());
                emit(key, corrupt.code(), corrupt.messageKey(), Severity.ERROR, corrupt.fields());
                throw code("RTS-DATA-006", corrupt.code());
            }
        } catch (DataStoreException failure) {
            throw failure;
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private void writeReplacing(DataKey key, KindSpec spec, Path file, byte[] bytes, String checksum, int dataVersion) {
        try {
            if (ops.exists(file)) {
                if (spec.keepBackups() > 0) {
                    writeBackup(key, spec, file, checksum, dataVersion, "save");
                }
            }
            ops.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                    + "-" + SEQ.incrementAndGet());
            try {
                ops.writeNew(temp, bytes);
                ops.forceFile(temp);
                ops.moveAtomic(temp, file);
                ops.forceDir(file.getParent());
            } catch (IOException | RuntimeException failure) {
                try {
                    if (ops.exists(temp)) {
                        ops.delete(temp);
                    }
                } catch (IOException ignored) {
                }
                throw failure("RTS-DATA-004", "rts.core.data.diag.writeFailed", failure);
            }
            if (spec.keepBackups() > 0) {
                pruneBackups(key, spec.keepBackups());
            }
        } catch (DataStoreException failure) {
            throw failure;
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.writeFailed", failure);
        }
    }

    private void writeBackup(DataKey key, KindSpec spec, Path file, String checksum, int dataVersion, String reason) {
        try {
            byte[] old = ops.readAllBytes(file);
            Path dir = ScopePaths.backup(root, key, dataVersion, backupUtc(), checksum).getParent();
            ops.createDirectories(dir);
            String name = dataVersion + "-" + backupUtc() + "-" + checksum.replace("sha256:", "").substring(0, 8);
            Path backup = dir.resolve(name + ".bak");
            if (ops.exists(backup)) {
                backup = dir.resolve(name + "-" + SEQ.incrementAndGet() + ".bak");
            }
            Path temp = backup.resolveSibling(backup.getFileName() + ".tmp-" + SEQ.incrementAndGet());
            try {
                ops.writeNew(temp, old);
                ops.forceFile(temp);
                ops.moveAtomic(temp, backup);
                ops.forceDir(dir);
            } catch (IOException | RuntimeException failure) {
                try {
                    if (ops.exists(temp)) {
                        ops.delete(temp);
                    }
                } catch (IOException ignored) {
                }
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw failure;
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.backupFailed", failure);
        }
    }

    private void pruneBackups(DataKey key, int keep) {
        try {
            List<Backup> list = backups(key);
            for (int i = 0; i < Math.max(0, list.size() - keep); i++) {
                ops.delete(ScopePaths.checked(root, list.get(i).file()));
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private <T> Backup backupInternal(DataKey key, Codec<T> codec, String reason) {
        KindSpec spec = spec(key);
        Path file = path(key, spec);
        synchronized (lock(key)) {
            try {
                if (!ops.exists(file)) {
                    throw code("RTS-DATA-001", "missing");
                }
                DataEnvelope<T> envelope = decode(key, codec, read(file));
                writeBackup(key, spec, file, envelope.checksum(), envelope.dataVersion(), reason);
                Path dir = ScopePaths.backup(root, key, envelope.dataVersion(), backupUtc(), envelope.checksum()).getParent();
                List<Path> files = new ArrayList<>(ops.list(dir));
                files.removeIf(path -> !path.getFileName().toString().endsWith(".bak") || path.getFileName().toString().contains(".tmp-"));
                files.sort(Comparator.comparing(path -> path.getFileName().toString()));
                Path chosen = files.isEmpty() ? file : files.get(files.size() - 1);
                byte[] raw = ops.readAllBytes(chosen);
                String rel = root.directory().relativize(chosen).toString().replace('\\', '/');
                return new Backup(rel, EnvelopeCodec.sha256(raw), envelope.dataVersion(), utc(), reason);
            } catch (DataStoreException failure) {
                throw failure;
            } catch (IOException failure) {
                throw failure("RTS-DATA-004", "rts.core.data.diag.backupFailed", failure);
            }
        }
    }

    private <T> void deleteInternal(DataKey key, Codec<T> codec, String expectedChecksum) {
        KindSpec spec = spec(key);
        Path file = path(key, spec);
        synchronized (lock(key)) {
            if (blocked.containsKey(key)) {
                throw code("RTS-DATA-006", blocked.get(key));
            }
            try {
                if (!ops.exists(file)) {
                    throw code("RTS-DATA-005", "missing");
                }
                DataEnvelope<T> envelope = decode(key, codec, read(file));
                if (!Objects.equals(expectedChecksum, envelope.checksum())) {
                    throw code("RTS-DATA-005", "conflict");
                }
                if (spec.keepBackups() > 0) {
                    writeBackup(key, spec, file, envelope.checksum(), envelope.dataVersion(), "delete");
                }
                ops.delete(file);
                ops.forceDir(file.getParent());
            } catch (DataStoreException failure) {
                throw failure;
            } catch (IOException failure) {
                throw failure("RTS-DATA-004", "rts.core.data.diag.deleteFailed", failure);
            }
        }
    }

    @Override
    public List<DataKey> list(ScopeId scope, int dimension, String kind) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(kind, "kind");
        DataKey probe = new DataKey(scope, dimension, kind, "probe");
        KindSpec spec = spec(probe);
        Path directory = path(probe, spec).getParent();
        List<DataKey> found = new ArrayList<>();
        try {
            if (!ops.exists(directory)) {
                return List.of();
            }
            for (Path path : ops.list(directory)) {
                String name = path.getFileName().toString();
                if (!name.endsWith(".rtsd") || name.contains(".tmp-") || name.contains(".bak") || name.contains(".bad")) {
                    continue;
                }
                String dataset = name.substring(0, name.length() - 5);
                DataKey candidate = new DataKey(scope, dimension, kind, dataset);
                try {
                    kinds.require(candidate);
                    found.add(candidate);
                } catch (RuntimeException ignored) {
                }
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
        found.sort(Comparator.comparing((DataKey k) -> k.name()));
        return List.copyOf(found);
    }

    @Override
    public List<Backup> backups(DataKey key) {
        KindSpec spec = spec(key);
        path(key, spec);
        Path dir = ScopePaths.backup(root, key, 0, backupUtc(), "00000000").getParent();
        List<Backup> result = new ArrayList<>();
        try {
            if (!ops.exists(dir)) {
                return List.of();
            }
            for (Path file : ops.list(dir)) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".bak") || name.contains(".tmp-")) {
                    continue;
                }
                String[] parts = name.substring(0, name.length() - 4).split("-", 3);
                int version = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
                String created = parts.length > 1 ? parts[1] : "";
                byte[] raw = ops.readAllBytes(file);
                result.add(new Backup(root.directory().relativize(file).toString().replace('\\', '/'),
                        EnvelopeCodec.sha256(raw), version, created, "save"));
            }
            result.sort(Comparator.comparing(Backup::file));
            return List.copyOf(result);
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof DataStoreException dse) {
                throw dse;
            }
            return List.of();
        }
    }

    private void quarantine(DataKey key, KindSpec spec, byte[] bytes) {
        try {
            String sha8 = EnvelopeCodec.sha256(bytes).substring(0, 8);
            Path target = ScopePaths.quarantine(root, key, backupUtc(), sha8);
            ops.createDirectories(target.getParent());
            if (!ops.exists(target)) {
                ops.writeNew(target, bytes);
                ops.forceFile(target);
            }
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private void safeDelete(Path path) {
        try {
            ops.delete(path);
        } catch (IOException ignored) {
        }
    }

    @Override
    public RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(action, "action");
        KindSpec spec = spec(key);
        Path file = path(key, spec);
        synchronized (lock(key)) {
            try {
                switch (action) {
                    case KEEP_READONLY -> {
                        return new RecoveryResult(true, null, "rts.core.data.diag.readonly");
                    }
                    case REBUILD_FROM_DEFAULT -> {
                        if (spec.policy() != FailurePolicy.QUARANTINE && spec.policy() != FailurePolicy.REBUILDABLE) {
                            return new RecoveryResult(false, "RTS-DATA-006", "rts.core.data.diag.recoveryDenied");
                        }
                        if (ops.exists(file)) {
                            quarantine(key, spec, read(file));
                            ops.delete(file);
                        }
                        blocked.remove(key);
                        return new RecoveryResult(true, null, "rts.core.data.diag.recovered");
                    }
                    case ABANDON_AND_UNBLOCK -> {
                        if (ops.exists(file)) {
                            quarantine(key, spec, read(file));
                            ops.delete(file);
                        }
                        blocked.remove(key);
                        return new RecoveryResult(true, null, "rts.core.data.diag.abandoned");
                    }
                    case RESTORE_BACKUP -> {
                        if (backup == null) {
                            return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.badBackup");
                        }
                        Path source;
                        try {
                            source = ScopePaths.checked(root, backup.file());
                        } catch (RuntimeException invalid) {
                            return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.badBackup");
                        }
                        if (!ops.exists(source)) {
                            return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.badBackup");
                        }
                        byte[] restored = ops.readAllBytes(source);
                        if (!EnvelopeCodec.sha256(restored).equals(backup.sha256())) {
                            return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.badBackup");
                        }
                        if (ops.exists(file)) {
                            quarantine(key, spec, read(file));
                        }
                        ops.createDirectories(file.getParent());
                        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                                + "-" + SEQ.incrementAndGet());
                        ops.writeNew(temp, restored);
                        ops.forceFile(temp);
                        ops.moveAtomic(temp, file);
                        ops.forceDir(file.getParent());
                        blocked.remove(key);
                        return new RecoveryResult(true, null, "rts.core.data.diag.restored");
                    }
                    default -> {
                        return new RecoveryResult(false, "RTS-DATA-006", "rts.core.data.diag.recoveryDenied");
                    }
                }
            } catch (IOException failure) {
                return new RecoveryResult(false, "RTS-DATA-004", "rts.core.data.diag.ioFailed");
            }
        }
    }

    @Override
    public StoreBatch batch(ScopeId scope) {
        return new StoreBatchImpl(this, root, kinds, ops, clock, sink, sessionId, journal, Objects.requireNonNull(scope, "scope"));
    }

    @Override
    public void recoverJournal() {
        Path dataDir = ScopePaths.checked(root, "journal/data");
        try {
            if (!ops.exists(dataDir)) {
                return;
            }
            scanWalDirectory(dataDir);
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private void scanWalDirectory(Path directory) throws IOException {
        for (Path child : ops.list(directory)) {
            String name = child.getFileName().toString();
            if (name.equals("staged") || name.equals("quarantine") || name.contains(".tmp-")) {
                continue;
            }
            if (name.endsWith(".wal")) {
                List<String> lines = journal.readLines(child);
                boolean committed = lines.stream().anyMatch(line -> line.startsWith("COMMIT|"));
                boolean applied = lines.stream().anyMatch("APPLIED"::equals);
                if (!committed) {
                    safeDelete(child);
                    try {
                        ops.deleteDir(ScopePaths.stagedDir(root, name.substring(0, name.length() - 4)));
                    } catch (IOException | RuntimeException ignored) {
                    }
                    emitWal("RTS-DATA-001", "rts.core.data.diag.walUncommitted", Severity.WARN, Map.of("wal", name));
                    continue;
                }
                if (!applied) {
                    recoverOne(child, lines);
                }
                continue;
            }
            List<Path> children = ops.list(child);
            if (!children.isEmpty()) {
                scanWalDirectory(child);
            }
        }
    }

    private void recoverOne(Path wal, List<String> lines) {
        try {
            String[] commit = lines.stream().filter(l -> l.startsWith("COMMIT|")).findFirst().orElseThrow().split("\\|");
            int count = Integer.parseInt(commit[1]);
            String expectedDigest = commit[2];
            if (!FileJournal.digest(lines).equals(expectedDigest)) {
                quarantineFile(wal, "badDigest");
                emitWal("RTS-DATA-001", "rts.core.data.diag.walBadDigest", Severity.ERROR, Map.of("wal", wal.getFileName().toString()));
                return;
            }
            List<String> puts = lines.stream().filter(l -> l.startsWith("PUT|")).toList();
            if (puts.size() != count) {
                quarantineFile(wal, "badCount");
                return;
            }
            String id = lines.get(0).split("\\|")[1];
            String[] begin = lines.get(0).split("\\|");
            Map<String, String> expected = new LinkedHashMap<>();
            for (int i = 3; i < begin.length; i++) {
                String[] pair = begin[i].split("=", 2);
                expected.put(pair[0], pair[1].equals("~") ? null : decode(pair[1]));
            }
            record Pending(Path target, Path staged, String newChecksum) {}
            List<Pending> pending = new ArrayList<>();
            for (String put : puts) {
                String[] parts = put.split("\\|", 4);
                String keyToken = parts[1];
                String newChecksum = decode(parts[2]);
                Path staged = Path.of(decode(parts[3]));
                if (!ops.exists(staged)) {
                    quarantineFile(wal, "missingStage");
                    return;
                }
                byte[] stagedBytes = ops.readAllBytes(staged);
                String stagedChecksum;
                try {
                    stagedChecksum = envelopeChecksum(stagedBytes);
                } catch (RuntimeException invalid) {
                    quarantineFile(wal, "badStageEnvelope");
                    return;
                }
                if (!newChecksum.equals(stagedChecksum)) {
                    quarantineFile(wal, "badStageChecksum");
                    return;
                }
                String fileName = staged.getFileName().toString();
                if (!fileName.endsWith(".staged")) {
                    quarantineFile(wal, "badStageName");
                    return;
                }
                String targetRel = decode(fileName.substring(0, fileName.length() - 7));
                Path target;
                try {
                    target = ScopePaths.checked(root, targetRel);
                } catch (RuntimeException invalid) {
                    quarantineFile(wal, "unsafeTarget");
                    return;
                }
                String current = ops.exists(target) ? envelopeChecksum(ops.readAllBytes(target)) : null;
                String old = expected.get(keyToken);
                if (!Objects.equals(current, newChecksum) && !Objects.equals(current, old)) {
                    quarantineFile(wal, "targetConflict");
                    return;
                }
                if (!Objects.equals(current, newChecksum)) {
                    pending.add(new Pending(target, staged, newChecksum));
                }
            }
            for (Pending item : pending) {
                ops.createDirectories(item.target.getParent());
                Path temp = item.target.resolveSibling(item.target.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                        + "-" + SEQ.incrementAndGet());
                ops.writeNew(temp, ops.readAllBytes(item.staged));
                ops.forceFile(temp);
                ops.moveAtomic(temp, item.target);
                ops.forceDir(item.target.getParent());
            }
            String content = String.join("\n", lines) + "\nAPPLIED\n";
            ops.delete(wal);
            ops.writeNew(wal, content.getBytes(StandardCharsets.UTF_8));
            ops.forceFile(wal);
            pruneWalDirectory(wal.getParent());
        } catch (Exception failure) {
            quarantineFile(wal, "recoverError");
            emitWal("RTS-DATA-001", "rts.core.data.diag.walReplayFailed", Severity.ERROR,
                    Map.of("wal", wal.getFileName().toString(), "detail", failure.getClass().getSimpleName()));
        }
    }

    private void pruneWalDirectory(Path dir) throws IOException {
        List<Path> applied = new ArrayList<>();
        for (Path path : ops.list(dir)) {
            String name = path.getFileName().toString();
            if (name.endsWith(".wal") && journal.readLines(path).stream().anyMatch("APPLIED"::equals)) {
                applied.add(path);
            }
        }
        applied.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (int i = 0; i < Math.max(0, applied.size() - 2); i++) {
            ops.delete(applied.get(i));
        }
    }

    private void quarantineFile(Path wal, String detail) {
        try {
            byte[] bytes = ops.readAllBytes(wal);
            Path q = ScopePaths.checked(root, "journal/data/quarantine/" + backupUtc() + "-" + EnvelopeCodec.sha256(bytes).substring(0, 8) + ".wal");
            ops.createDirectories(q.getParent());
            if (!ops.exists(q)) {
                ops.writeNew(q, bytes);
                ops.forceFile(q);
            }
            emitWal("RTS-DATA-001", "rts.core.data.diag.walQuarantined", Severity.ERROR,
                    Map.of("detail", detail, "wal", wal.getFileName().toString()));
        } catch (IOException ignored) {
        }
    }

    private String envelopeChecksum(byte[] bytes) {
        Json parsed = CanonicalJson.parse(new String(bytes, StandardCharsets.UTF_8));
        if (parsed instanceof Json.Obj obj && obj.fields().get("checksum") instanceof Json.Str s) {
            return s.value();
        }
        throw new IllegalArgumentException("no checksum");
    }

    private static String decode(String encoded) {
        return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    public static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
