package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataEnvelope;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Multi-key logical change: preflight, staged files, durable WAL COMMIT, then idempotent application. */
final class StoreBatchImpl implements StoreBatch {

    private static final DateTimeFormatter WRITTEN = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC);
    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();

    private final DataRoot root;
    private final KindRegistry kinds;
    private final StoreFileOps ops;
    private final Clock clock;
    private final DiagnosticSink sink;
    private final String sessionId;
    private final FileJournal journal;
    private final ScopeId scope;
    private final List<Entry<?>> entries = new ArrayList<>();
    private boolean closed;

    StoreBatchImpl(DataStoreImpl store, DataRoot root, KindRegistry kinds, StoreFileOps ops, Clock clock,
            DiagnosticSink sink, String sessionId, FileJournal journal, ScopeId scope) {
        this.root = root;
        this.kinds = kinds;
        this.ops = ops;
        this.clock = clock;
        this.sink = sink;
        this.sessionId = sessionId;
        this.journal = journal;
        this.scope = scope;
    }

    private record Entry<T>(DataKey key, Codec<T> codec, T value, String expected, KindSpec spec, Path target) {}

    @Override
    public <T> void put(DataKey key, Codec<T> codec, T value, String expectedChecksum) {
        if (closed) {
            throw new IllegalStateException("batch closed");
        }
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(value, "value");
        if (!scope.equals(key.scope())) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidKey");
        }
        for (Entry<?> existing : entries) {
            if (existing.key().equals(key)) {
                throw new IllegalArgumentException("duplicate batch key");
            }
        }
        KindSpec spec;
        Path target;
        try {
            spec = kinds.require(key);
            target = ScopePaths.data(root, key, spec);
        } catch (RuntimeException invalid) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidKey");
        }
        entries.add(new Entry<>(key, codec, value, expectedChecksum, spec, target));
    }

    @Override
    public BatchResult commit() {
        if (closed) {
            throw new IllegalStateException("batch closed");
        }
        if (entries.isEmpty()) {
            closed = true;
            return new BatchResult(null, 0);
        }
        String id = "cs-" + clock.millis() + "-" + ProcessHandle.current().pid() + "-" + SEQ.incrementAndGet();
        String writtenAt = WRITTEN.format(clock.instant());
        Path stagedDir = ScopePaths.stagedDir(root, id);
        List<String> walLines = new ArrayList<>();
        List<byte[]> encoded = new ArrayList<>();
        List<DataKey> keys = new ArrayList<>();
        Map<DataKey, String> expectedMap = new LinkedHashMap<>();
        List<Path> stagedPaths = new ArrayList<>();
        List<String> newChecksums = new ArrayList<>();
        try {
            for (Entry<?> raw : entries) {
                EntryTyped checked = encodeChecked(raw, writtenAt);
                keys.add(raw.key());
                expectedMap.put(raw.key(), raw.expected());
                encoded.add(checked.bytes());
                newChecksums.add(checked.checksum());
            }
            ops.createDirectories(stagedDir);
            for (int i = 0; i < entries.size(); i++) {
                Entry<?> entry = entries.get(i);
                String targetRel = root.directory().relativize(entry.target().normalize()).toString().replace('\\', '/');
                Path staged = stagedDir.resolve(DataStoreImpl.encode(targetRel) + ".staged");
                ops.writeNew(staged, encoded.get(i));
                ops.forceFile(staged);
                stagedPaths.add(staged);
            }
            String begin = FileJournal.beginLine(id, keys, expectedMap);
            walLines.add(begin);
            journal.begin(scope, id, keys, expectedMap);
            for (int i = 0; i < entries.size(); i++) {
                String put = FileJournal.putLine(entries.get(i).key(), newChecksums.get(i), stagedPaths.get(i));
                walLines.add(put);
                journal.put(scope, id, entries.get(i).key(), newChecksums.get(i), stagedPaths.get(i));
            }
            String digest = FileJournal.digest(walLines);
            journal.commit(scope, id, entries.size(), digest);
        } catch (DataStoreException failure) {
            cleanup(stagedDir);
            try {
                ops.delete(ScopePaths.wal(root, scope, id));
            } catch (IOException | RuntimeException ignored) {
            }
            closed = true;
            throw failure;
        } catch (IOException failure) {
            cleanup(stagedDir);
            try {
                ops.delete(ScopePaths.wal(root, scope, id));
            } catch (IOException | RuntimeException ignored) {
            }
            closed = true;
            throw new DataStoreException("RTS-DATA-004", "rts.core.data.diag.walFailed");
        }
        try {
            for (int i = 0; i < entries.size(); i++) {
                Entry<?> entry = entries.get(i);
                if (ops.exists(entry.target())) {
                    backupOld(entry);
                }
                replace(entry.target(), encoded.get(i));
            }
            journal.applied(scope, id, true);
            cleanup(stagedDir);
            journal.prune(scope, 2);
            closed = true;
            return new BatchResult(id, entries.size());
        } catch (IOException | RuntimeException failure) {
            closed = true;
            throw new DataStoreException("RTS-DATA-004", "rts.core.data.diag.applyFailed",
                    Map.of("changeSetId", id));
        }
    }

    private record EntryTyped(byte[] bytes, String checksum) {}

    @SuppressWarnings("unchecked")
    private <T> EntryTyped encodeChecked(Entry<?> raw, String writtenAt) {
        Entry<T> entry = (Entry<T>) raw;
        try {
            String current = null;
            if (ops.exists(entry.target())) {
                byte[] old = ops.readAllBytes(entry.target());
                if (old.length > entry.spec().maxBytes()) {
                    throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit");
                }
                current = EnvelopeCodec.decode(old, entry.codec(), entry.key().kind(), ScopeKey.of(scope).value()).checksum();
            }
            if (!Objects.equals(entry.expected(), current)) {
                throw new DataStoreException("RTS-DATA-005", "rts.core.data.diag.conflict");
            }
            byte[] bytes = EnvelopeCodec.encode(entry.codec(), entry.key().kind(), ScopeKey.of(scope).value(),
                    entry.value(), writtenAt);
            if (bytes.length > entry.spec().maxBytes()) {
                throw new DataStoreException("RTS-DATA-003", "rts.core.data.diag.limit");
            }
            DataEnvelope<T> decoded = EnvelopeCodec.decode(bytes, entry.codec(), entry.key().kind(),
                    ScopeKey.of(scope).value());
            return new EntryTyped(bytes, decoded.checksum());
        } catch (DataStoreException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new DataStoreException("RTS-DATA-004", "rts.core.data.diag.io");
        }
    }

    private void backupOld(Entry<?> entry) throws IOException {
        byte[] old = ops.readAllBytes(entry.target());
        String checksum;
        int version;
        try {
            DataEnvelope<?> envelope = EnvelopeCodec.decode(old, (Codec<Object>) entry.codec(), entry.key().kind(),
                    ScopeKey.of(scope).value());
            checksum = envelope.checksum();
            version = envelope.dataVersion();
        } catch (RuntimeException failure) {
            return;
        }
        if (entry.spec().keepBackups() == 0) {
            return;
        }
        String utc = WRITTEN.format(clock.instant()).replaceAll("[-:]", "");
        Path backup = ScopePaths.backup(root, entry.key(), version, utc, checksum);
        ops.createDirectories(backup.getParent());
        if (!ops.exists(backup)) {
            ops.writeNew(backup, old);
            ops.forceFile(backup);
        }
    }

    private void replace(Path target, byte[] bytes) throws IOException {
        ops.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                + "-" + SEQ.incrementAndGet());
        try {
            ops.writeNew(temp, bytes);
            ops.forceFile(temp);
            ops.moveAtomic(temp, target);
            ops.forceDir(target.getParent());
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
    }

    private void cleanup(Path stagedDir) {
        try {
            if (ops.exists(stagedDir)) {
                ops.deleteDir(stagedDir);
            }
        } catch (IOException ignored) {
        }
    }

    @Override
    public void cancel() {
        entries.clear();
        closed = true;
    }
}
