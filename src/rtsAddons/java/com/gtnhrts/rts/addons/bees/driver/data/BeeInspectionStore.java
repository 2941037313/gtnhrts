package com.gtnhrts.rts.addons.bees.driver.data;

import com.gtnhrts.rts.addons.bees.driver.BeeDriverDiagnostics;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Instance-local facade for the versioned bees run/check summaries. The injected backing is a
 * neutral persistence seam because P009/C09 has no registered {@code bees} kind yet; a real
 * adapter must own {@code modules/bees/<scope>/runs}. This class contains no file/network code.
 */
public final class BeeInspectionStore {
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9_.:-]{1,96}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");

    public enum LoadStatus { ABSENT, OK, CORRUPT, TOO_NEW, FAILED }
    public record LoadResult(LoadStatus status, BeeRunRecord record, String messageKey) {
        public LoadResult {
            Objects.requireNonNull(status, "status");
            if (status == LoadStatus.OK && record == null) throw new IllegalArgumentException("OK needs record");
            if (status != LoadStatus.OK && record != null) throw new IllegalArgumentException("non-OK has no record");
            messageKey = messageKey == null ? "" : messageKey;
        }
    }
    public enum SaveStatus { SAVED, BLOCKED, CONFLICT, FAILED }

    /** Persistence adapter seam; namespace is always under modules/bees/<scope>/runs. */
    public interface Backing {
        Optional<String> load(String namespace, String name);
        /** expectedRaw is null only for a create; a changed/absent value must conflict. */
        void save(String namespace, String name, String payload, String expectedRaw);
        final class ConflictException extends RuntimeException {
            public ConflictException() { super("conflict"); }
        }
    }

    private final Backing backing;
    private final String namespace;
    private final Map<String, String> lastRaw = new LinkedHashMap<>();
    private final Map<String, LoadStatus> blocked = new LinkedHashMap<>();

    public BeeInspectionStore(Backing backing, String scope) {
        this.backing = Objects.requireNonNull(backing, "backing");
        Objects.requireNonNull(scope, "scope");
        if (!SCOPE.matcher(scope).matches() || scope.contains("..")) throw new IllegalArgumentException("invalid scope");
        this.namespace = "modules/bees/" + scope + "/runs";
    }

    public String namespace() { return namespace; }

    public boolean readOnly(String runKey) { return blocked.containsKey(runKey); }

    public synchronized LoadResult load(String runKey) {
        validateName(runKey);
        LoadStatus prior = blocked.get(runKey);
        if (prior != null) return new LoadResult(prior, null, BeeDriverDiagnostics.messageKey(BeeDriverDiagnostics.RECORD_INVALID));
        Optional<String> raw;
        try { raw = Objects.requireNonNull(backing.load(namespace, runKey), "load result"); }
        catch (RuntimeException failure) {
            return new LoadResult(LoadStatus.FAILED, null, "rts.bees.driver.store.failed");
        }
        if (raw.isEmpty()) {
            lastRaw.remove(runKey);
            return new LoadResult(LoadStatus.ABSENT, null, "");
        }
        String text = raw.get();
        BeeRunRecord record;
        try { record = BeeRunCodec.decode(text); }
        catch (BeeRunCodec.CodecException failure) {
            LoadStatus status = failure.failure() == BeeRunCodec.Failure.TOO_NEW ? LoadStatus.TOO_NEW : LoadStatus.CORRUPT;
            blocked.put(runKey, status);
            return new LoadResult(status, null, BeeDriverDiagnostics.messageKey(BeeDriverDiagnostics.RECORD_INVALID));
        }
        lastRaw.put(runKey, text);
        return new LoadResult(LoadStatus.OK, record, "");
    }

    public synchronized SaveStatus save(BeeRunRecord record) {
        Objects.requireNonNull(record, "record");
        String key = record.runKey();
        validateName(key);
        if (blocked.containsKey(key)) return SaveStatus.BLOCKED;
        if (!lastRaw.containsKey(key)) {
            LoadResult loaded = load(key);
            if (loaded.status() == LoadStatus.CORRUPT || loaded.status() == LoadStatus.TOO_NEW) return SaveStatus.BLOCKED;
            if (loaded.status() == LoadStatus.FAILED) return SaveStatus.FAILED;
        }
        String payload;
        try { payload = BeeRunCodec.encode(record); }
        catch (RuntimeException invalid) { return SaveStatus.FAILED; }
        String expected = lastRaw.get(key);
        try {
            backing.save(namespace, key, payload, expected);
        } catch (Backing.ConflictException conflict) {
            return SaveStatus.CONFLICT;
        } catch (RuntimeException failure) {
            return SaveStatus.FAILED;
        }
        lastRaw.put(key, payload);
        return SaveStatus.SAVED;
    }

    private static void validateName(String runKey) {
        Objects.requireNonNull(runKey, "runKey");
        if (!NAME.matcher(runKey).matches() || runKey.contains("..")) throw new IllegalArgumentException("invalid run key");
    }
}
