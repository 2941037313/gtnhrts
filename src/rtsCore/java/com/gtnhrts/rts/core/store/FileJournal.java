package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Durable line-oriented data WAL and append-only intent log. Does not interpret intent payloads. */
public final class FileJournal implements Journal {

    private static final AtomicLong TEMP_SEQ = new AtomicLong();
    private final DataRoot root;
    private final StoreFileOps ops;
    private final DiagnosticSink sink;
    private final Clock clock;
    private final AtomicLong seq = new AtomicLong();

    public FileJournal(DataRoot root, StoreFileOps ops, DiagnosticSink sink, Clock clock) {
        this.root = Objects.requireNonNull(root, "root");
        this.ops = Objects.requireNonNull(ops, "ops");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public static String token(DataKey key) {
        return key.dimension() + ":" + enc(key.kind()) + ":" + enc(key.name());
    }

    public static DataKey key(ScopeId scope, String token) {
        String[] parts = token.split(":", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("bad key token");
        }
        return new DataKey(scope, Integer.parseInt(parts[0]), dec(parts[1]), dec(parts[2]));
    }

    public static String beginLine(String changeSetId, List<DataKey> keys, Map<DataKey, String> expected) {
        StringBuilder line = new StringBuilder("BEGIN|").append(changeSetId).append('|').append(keys.size());
        for (DataKey key : keys) {
            String checksum = expected.get(key);
            line.append('|').append(token(key)).append('=').append(checksum == null ? "~" : enc(checksum));
        }
        return line.toString();
    }

    public static String putLine(DataKey key, String newChecksum, Path stagedFile) {
        return "PUT|" + token(key) + "|" + enc(newChecksum) + "|" + enc(stagedFile.toString());
    }

    public static String digest(List<String> lines) {
        StringBuilder all = new StringBuilder();
        for (String line : lines) {
            if (line.startsWith("BEGIN|") || line.startsWith("PUT|")) {
                all.append(line).append('\n');
            }
        }
        return EnvelopeCodec.sha256(all.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Path walPath(ScopeId scope, String changeSetId) {
        try {
            return ScopePaths.wal(root, scope, changeSetId);
        } catch (RuntimeException invalid) {
            throw new DataStoreException("RTS-DATA-010", "rts.core.data.diag.invalidKey");
        }
    }

    @Override
    public void begin(ScopeId scope, String changeSetId, List<DataKey> keys, Map<DataKey, String> expected) {
        Objects.requireNonNull(keys, "keys");
        Objects.requireNonNull(expected, "expected");
        writeFresh(walPath(scope, changeSetId), beginLine(changeSetId, keys, expected) + "\n");
    }

    @Override
    public void put(ScopeId scope, String changeSetId, DataKey key, String newChecksum, Path stagedFile) {
        appendWal(walPath(scope, changeSetId), putLine(key, newChecksum, stagedFile));
    }

    @Override
    public void commit(ScopeId scope, String changeSetId, int count, String digest) {
        Path path = walPath(scope, changeSetId);
        List<String> lines = readLines(path);
        long puts = lines.stream().filter(line -> line.startsWith("PUT|")).count();
        if (puts != count || !digest(lines).equals(digest)) {
            throw new DataStoreException("RTS-DATA-001", "rts.core.data.diag.walBadDigest");
        }
        appendWal(path, "COMMIT|" + count + "|" + digest);
    }

    public void applied(ScopeId scope, String changeSetId, boolean apply) {
        if (apply) {
            appendWal(walPath(scope, changeSetId), "APPLIED");
        }
    }

    @Override
    public boolean applied(ScopeId scope, String changeSetId) {
        return readLines(walPath(scope, changeSetId)).stream().anyMatch("APPLIED"::equals);
    }

    @Override
    public List<String> unapplied(ScopeId scope) {
        Path directory = walPath(scope, "probe").getParent();
        List<String> result = new ArrayList<>();
        try {
            for (Path path : ops.list(directory)) {
                String name = path.getFileName().toString();
                if (!name.endsWith(".wal") || name.contains(".tmp-")) {
                    continue;
                }
                List<String> lines = readLines(path);
                if (lines.stream().anyMatch(line -> line.startsWith("COMMIT|"))
                        && lines.stream().noneMatch("APPLIED"::equals)) {
                    result.add(name.substring(0, name.length() - 4));
                }
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
        result.sort(String::compareTo);
        return List.copyOf(result);
    }

    @Override
    public void prune(ScopeId scope, int keep) {
        int retained = Math.max(0, keep);
        Path directory = walPath(scope, "probe").getParent();
        try {
            List<Path> appliedFiles = new ArrayList<>();
            for (Path path : ops.list(directory)) {
                if (path.getFileName().toString().endsWith(".wal")
                        && readLines(path).stream().anyMatch("APPLIED"::equals)) {
                    appliedFiles.add(path);
                }
            }
            appliedFiles.sort(Comparator.comparing(p -> p.getFileName().toString()));
            int remove = Math.max(0, appliedFiles.size() - retained);
            for (int i = 0; i < remove; i++) {
                ops.delete(appliedFiles.get(i));
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    @Override
    public void appendIntent(ScopeId scope, String jsonLine) {
        Objects.requireNonNull(jsonLine, "jsonLine");
        if (jsonLine.indexOf('\n') >= 0 || jsonLine.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("intent line must not contain line breaks");
        }
        try {
            Path path = ScopePaths.intentLog(root, scope);
            String existing = ops.exists(path) ? new String(ops.readAllBytes(path), StandardCharsets.UTF_8) : "";
            replace(path, existing + jsonLine + "\n");
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    @Override
    public List<String> replayIntents(ScopeId scope) {
        Path path;
        try {
            path = ScopePaths.intentLog(root, scope);
            if (!ops.exists(path)) {
                return List.of();
            }
            String text = new String(ops.readAllBytes(path), StandardCharsets.UTF_8);
            if (!text.isEmpty() && !text.endsWith("\n")) {
                int cut = text.lastIndexOf('\n');
                String complete = cut < 0 ? "" : text.substring(0, cut + 1);
                emit("core", "RTS-DATA-001", "rts.core.data.diag.intentTruncated", Severity.WARN, "intent-tail");
                replace(path, complete);
                text = complete;
            }
            List<String> lines = new ArrayList<>();
            for (String line : text.split("\n")) {
                if (line.isEmpty()) {
                    continue;
                }
                try {
                    CanonicalJson.parse(line);
                } catch (RuntimeException invalid) {
                    emit("core", "RTS-DATA-001", "rts.core.data.diag.intentBadLine", Severity.WARN, "intent-line");
                    break;
                }
                lines.add(line);
            }
            return List.copyOf(lines);
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    @Override
    public void truncateIntents(ScopeId scope, long keepFromIndex) {
        Path path;
        try {
            path = ScopePaths.intentLog(root, scope);
            if (!ops.exists(path)) {
                return;
            }
            List<String> lines = replayIntents(scope);
            int from = (int) Math.max(0L, Math.min(keepFromIndex, lines.size()));
            StringBuilder out = new StringBuilder();
            for (int i = from; i < lines.size(); i++) {
                out.append(lines.get(i)).append('\n');
            }
            replace(path, out.toString());
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    List<String> readLines(Path path) {
        try {
            if (!ops.exists(path)) {
                return List.of();
            }
            String text = new String(ops.readAllBytes(path), StandardCharsets.UTF_8);
            List<String> lines = new ArrayList<>();
            for (String line : text.split("\r?\n")) {
                if (!line.isEmpty()) {
                    lines.add(line);
                }
            }
            return lines;
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private void appendWal(Path path, String line) {
        try {
            String existing = ops.exists(path) ? new String(ops.readAllBytes(path), StandardCharsets.UTF_8) : "";
            replace(path, existing + line + "\n");
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private void writeFresh(Path path, String content) {
        try {
            ops.createDirectories(path.getParent());
            if (!ops.exists(path)) {
                ops.writeNew(path, content.getBytes(StandardCharsets.UTF_8));
                ops.forceFile(path);
            } else {
                replace(path, content);
            }
        } catch (IOException failure) {
            throw failure("RTS-DATA-004", "rts.core.data.diag.io", failure);
        }
    }

    private void replace(Path target, String content) throws IOException {
        ops.createDirectories(target.getParent());
        Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                + "-" + TEMP_SEQ.incrementAndGet());
        try {
            ops.writeNew(temp, content.getBytes(StandardCharsets.UTF_8));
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
            throw failure;
        }
    }

    private DataStoreException failure(String code, String messageKey, Throwable cause) {
        return new DataStoreException(code, messageKey);
    }

    private void emit(String moduleId, String code, String messageKey, Severity severity, String detail) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("detail", detail);
        fields.put("messageKey", messageKey);
        sink.emit(new DiagnosticEvent(0L, clock.millis(), moduleId, code, severity, null, "data", fields, null, null));
    }

    private static String enc(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String text) {
        return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
    }
}
