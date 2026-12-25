package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.architect.blueprint.format.*;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.RecoveryResult;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Single-writer facade for the GLOBAL blueprint library. All state changes go through P009 DataStore. */
public final class BlueprintLibraryService {
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
    private static final R2JsonFormat R2 = new R2JsonFormat();
    private final BlueprintLibraryStore store;
    private final Clock clock;
    private final BlueprintLibraryDiagnostics diagnostics;
    private final Map<String, String> purgeTokens = new HashMap<>();
    private final AtomicLong tokenSeq = new AtomicLong();

    public record Result<T>(boolean ok, T value, String code, String messageKey, long libraryRevision, String detail) {
        public static <T> Result<T> success(T value, long revision) { return new Result<>(true, value, "", "", revision, ""); }
        public static <T> Result<T> failure(String code, String messageKey, long revision, String detail) {
            return new Result<>(false, null, code == null ? "" : code, messageKey == null ? "" : messageKey, revision, detail == null ? "" : detail);
        }
    }
    public BlueprintLibraryService(BlueprintLibraryStore store, Clock clock, DiagnosticSink sink, String moduleId, String sessionId) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.diagnostics = new BlueprintLibraryDiagnostics(sink, clock, moduleId, sessionId);
    }
    public BlueprintLibraryService(BlueprintLibraryStore store, Clock clock, DiagnosticSink sink) {
        this(store, clock, sink, "architect-blueprint-library", "blueprint-library");
    }
    public BlueprintLibraryStore store() { return store; }
    private String now() { return UTC.format(clock.instant()); }

    public synchronized BlueprintLibraryView view() {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) {
            return new BlueprintLibraryView(0L, List.of(), Set.of(), true, loaded.errorCode(), loaded.errorMessageKey());
        }
        BlueprintLibrary library = loaded.library();
        List<BlueprintLibraryView.AssetView> assets = new ArrayList<>();
        for (BlueprintAsset asset : library.index().assets().values()) assets.add(assetView(asset));
        return new BlueprintLibraryView(library.index().libraryRevision(), assets, loaded.orphanAssets(), false, "", "");
    }
    private BlueprintLibraryView.AssetView assetView(BlueprintAsset asset) {
        String id = asset.meta().assetId();
        BlueprintLibraryStore.ContentLoad current = store.loadContent(id);
        boolean unreadable = !current.ok() || !current.present();
        long currentBytes = 0L, total = 0L;
        if (current.ok() && current.present()) {
            currentBytes = store.contentBytes(current.blueprint());
            total += currentBytes;
        }
        for (BlueprintVersion version : asset.versions()) {
            if (version.version() == asset.currentVersion()) continue;
            BlueprintLibraryStore.ContentLoad archived = store.loadContent(id + ".v" + version.version());
            if (!archived.ok() || !archived.present()) { unreadable = true; continue; }
            total += store.contentBytes(archived.blueprint());
        }
        return new BlueprintLibraryView.AssetView(asset.meta(), asset.currentVersion(), asset.versions(),
                asset.deleted(), unreadable, currentBytes, total);
    }
    public synchronized Result<List<BlueprintLibraryView.AssetView>> list(boolean includeDeleted) {
        BlueprintLibraryView view = view();
        if (view.quarantined()) return fail("list", null, view.libraryRevision(), view.quarantineCode(), view.quarantineMessageKey(), "");
        List<BlueprintLibraryView.AssetView> list = new ArrayList<>();
        for (BlueprintLibraryView.AssetView asset : view.assets()) if (includeDeleted || !asset.deleted()) list.add(asset);
        return Result.success(List.copyOf(list), view.libraryRevision());
    }
    public synchronized Result<BlueprintLibraryView.AssetView> get(String assetId) {
        BlueprintLibraryView view = view();
        if (view.quarantined()) return fail("get", assetId, view.libraryRevision(), view.quarantineCode(), view.quarantineMessageKey(), "");
        return view.find(assetId).map(a -> Result.<BlueprintLibraryView.AssetView>success(a, view.libraryRevision()))
                .orElseGet(() -> fail("get", assetId, view.libraryRevision(), LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found"));
    }
    public synchronized Result<Blueprint> readCurrent(String assetId) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return fail("readCurrent", assetId, 0L, loaded.errorCode(), loaded.errorMessageKey(), "library quarantined");
        BlueprintAsset asset = loaded.library().index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("readCurrent", assetId, loaded.library().index().libraryRevision(),
                LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, asset == null ? "asset not found" : "asset deleted");
        BlueprintLibraryStore.ContentLoad content = store.loadContent(assetId);
        if (!content.ok()) return fail("readCurrent", assetId, loaded.library().index().libraryRevision(), content.errorCode(),
                content.errorMessageKey(), "content unreadable");
        if (!content.present()) return fail("readCurrent", assetId, loaded.library().index().libraryRevision(),
                "RTS-DATA-001", LibraryCodes.UNREADABLE_KEY, "content missing");
        return Result.success(content.blueprint(), loaded.library().index().libraryRevision());
    }
    public synchronized Result<BlueprintEditSession> openEditSession(String assetId) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return fail("openEditSession", assetId, 0L, loaded.errorCode(), loaded.errorMessageKey(), "");
        BlueprintAsset asset = loaded.library().index().assets().get(assetId);
        if (asset == null) return fail("openEditSession", assetId, loaded.library().index().libraryRevision(), LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        if (asset.deleted()) return fail("openEditSession", assetId, loaded.library().index().libraryRevision(), LibraryCodes.EDIT_NOT_APPLICABLE, LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "asset deleted");
        return Result.success(new BlueprintEditSession(assetId, loaded.library().history(assetId)), loaded.library().index().libraryRevision());
    }
    /** Session-scoped commit entry; records the same persisted edit history as direct metadata operations. */
    public synchronized Result<BlueprintLibraryView.AssetView> commitEdit(BlueprintEditSession session, BlueprintEditOp operation) {
        if (session == null || operation == null || !session.assetId().equals(operation.assetId()))
            return fail("commitEdit", session == null ? null : session.assetId(), currentRevision(), LibraryCodes.EDIT_NOT_APPLICABLE,
                    LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "invalid edit session or operation");
        return switch (operation.op()) {
            case RENAME -> rename(operation.assetId(), operation.newName());
            case TAGS -> setTags(operation.assetId(), operation.newTags());
            case DESCRIPTION -> setDescription(operation.assetId(), operation.newDescription());
            case SWITCH_VERSION -> switchVersion(operation.assetId(), operation.newVersion());
        };
    }

    private record Normalized(Blueprint blueprint, String sourceName, String sourceHash, byte[] r2Bytes) { }
    private Normalized normalizeContent(Blueprint blueprint, String sourceNameOverride, String sourceHashOverride) {
        if (blueprint == null) return null;
        try {
            if (!BlueprintModel.isValid(blueprint)) return null;
            FormatResult written = R2.write(blueprint, FormatOptions.standard());
            if (!written.success() || written.encodedBytes() == null) return null;
            byte[] bytes = written.encodedBytes();
            if (bytes.length > BlueprintLibraryLimits.MAX_BLUEPRINT_BYTES) return null;
            FormatResult read = R2.read(bytes, FormatOptions.standard());
            if (!read.success() || read.blueprint().isEmpty()) return null;
            Blueprint normalized = read.blueprint().get();
            if (!BlueprintModel.isValid(normalized)) return null;
            String sourceName = sourceNameOverride != null && !sourceNameOverride.isBlank()
                    ? ZipSafety.sanitizeFileName(sourceNameOverride) : normalized.meta().sourceName();
            if (sourceName == null || sourceName.isBlank()) sourceName = "blueprint";
            if (sourceName.length() > 64) sourceName = sourceName.substring(0, 64);
            String sourceHash = sourceHashOverride != null && !sourceHashOverride.isBlank()
                    ? sourceHashOverride : normalized.meta().sourceHash();
            if (sourceHash == null || sourceHash.isBlank()) return null;
            return new Normalized(normalized, sourceName, sourceHash, bytes);
        } catch (RuntimeException invalid) {
            return null;
        }
    }
    private String normalizeName(String raw) {
        if (raw == null) return null;
        String value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC);
        if (value.isEmpty() || value.length() > BlueprintLibraryLimits.MAX_NAME_CHARS) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return null;
        }
        return value;
    }
    private List<String> normalizeTags(List<String> raw) {
        if (raw == null) return List.of();
        TreeSet<String> sorted = new TreeSet<>();
        for (String item : raw) {
            if (item == null) return null;
            String tag = Normalizer.normalize(item.trim(), Normalizer.Form.NFC);
            if (tag.isEmpty() || tag.length() > BlueprintLibraryLimits.MAX_TAG_CHARS) return null;
            for (int i = 0; i < tag.length(); i++) if (tag.charAt(i) < 0x20 || tag.charAt(i) == 0x7f) return null;
            sorted.add(tag);
            if (sorted.size() > BlueprintLibraryLimits.MAX_TAGS) return null;
        }
        return List.copyOf(sorted);
    }
    private String normalizeDescription(String raw) {
        String value = Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC);
        if (value.length() > BlueprintLibraryLimits.MAX_DESCRIPTION_CHARS) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20 && c != '\n') || c == 0x7f) return null;
        }
        return value;
    }
    private static boolean nameTaken(BlueprintLibraryIndex index, String name, String exceptAssetId) {
        for (BlueprintAsset asset : index.assets().values()) {
            if (asset.deleted()) continue;
            if (exceptAssetId != null && exceptAssetId.equals(asset.meta().assetId())) continue;
            if (asset.meta().name().equalsIgnoreCase(name)) return true;
        }
        return false;
    }
    private static Optional<BlueprintAsset> activeBySourceHash(BlueprintLibraryIndex index, String sourceHash) {
        for (BlueprintAsset asset : index.assets().values())
            if (!asset.deleted() && asset.meta().sourceHash().equals(sourceHash)) return Optional.of(asset);
        return Optional.empty();
    }
    private String assignAssetId(String sourceHash, String createdAt, BlueprintLibraryIndex index, Set<String> contentNames) {
        for (int seq = 0; seq < 10000; seq++) {
            String material = "r2-blueprint-asset/v1\0" + sourceHash + "\0" + createdAt + "\0" + seq;
            String id = "bp-" + BlueprintDigest.sha256(material.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
            if (!index.assets().containsKey(id) && !contentNames.contains(id)) return id;
        }
        throw new IllegalStateException("unable to allocate asset id");
    }
    private BlueprintLibrary withAsset(BlueprintLibrary library, BlueprintAsset asset, EditHistory history) {
        LinkedHashMap<String, BlueprintAsset> assets = new LinkedHashMap<>(library.index().assets());
        assets.put(asset.meta().assetId(), asset);
        TreeMap<String, EditHistory> histories = new TreeMap<>(library.histories());
        if (history == null || history.empty()) histories.remove(asset.meta().assetId());
        else histories.put(asset.meta().assetId(), history);
        BlueprintLibraryIndex index = new BlueprintLibraryIndex(library.index().libraryRevision(), assets, library.index().orphanAssets());
        return new BlueprintLibrary(index, histories);
    }
    private BlueprintLibrary withRevision(BlueprintLibrary library, long revision, Map<String, BlueprintAsset> assets,
            Map<String, EditHistory> histories) {
        BlueprintLibraryIndex index = new BlueprintLibraryIndex(revision, assets, library.index().orphanAssets());
        return new BlueprintLibrary(index, histories);
    }
    private BlueprintLibraryQuota.Usage usage(BlueprintLibrary library, Map<String, Blueprint> overrides) {
        long content = 0L;
        int active = 0;
        for (BlueprintAsset asset : library.index().assets().values()) {
            if (asset.deleted()) continue;
            active++;
            String id = asset.meta().assetId();
            for (BlueprintVersion version : asset.versions()) {
                String keyName = version.version() == asset.currentVersion() ? id : id + ".v" + version.version();
                Blueprint value = overrides.get(keyName);
                if (value == null) {
                    BlueprintLibraryStore.ContentLoad loaded = store.loadContent(keyName);
                    if (loaded.ok() && loaded.present()) value = loaded.blueprint();
                }
                if (value != null) {
                    long size = store.contentBytes(value);
                    if (size == Long.MAX_VALUE || content > Long.MAX_VALUE - size) content = Long.MAX_VALUE;
                    else content += size;
                }
            }
        }
        long index = store.indexBytes(library);
        long total = index == Long.MAX_VALUE || content > Long.MAX_VALUE - index ? Long.MAX_VALUE : content + index;
        return new BlueprintLibraryQuota.Usage(active, content, index, total);
    }
    private enum UsageCheck { OK, QUOTA, INDEX_BYTES_UNKNOWN }
    private UsageCheck checkQuota(String op, String assetId, long revision, BlueprintLibrary candidate, Map<String, Blueprint> overrides) {
        BlueprintLibraryQuota.Usage usage = usage(candidate, overrides);
        if (!BlueprintLibraryQuota.within(usage)) {
            fail(op, assetId, revision, LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, BlueprintLibraryQuota.summary(usage));
            return UsageCheck.QUOTA;
        }
        return UsageCheck.OK;
    }
    private <T> Result<T> fail(String op, String assetId, long revision, String code, String messageKey, String detail) {
        diagnostics.emit(op, assetId, revision, code, messageKey, detail == null || detail.isEmpty() ? Map.of() : Map.of("detail", truncate(detail)),
                com.gtnhrts.rts.api.diag.Severity.WARN);
        return Result.failure(code, messageKey, revision, detail);
    }
    private <T> Result<T> storageFailure(String op, String assetId, long revision, BlueprintLibraryStore.SaveResult save) {
        String code = save.code().isEmpty() ? "RTS-DATA-004" : save.code();
        return fail(op, assetId, revision, code, save.messageKey().isEmpty() ? LibraryCodes.RECOVERY_FAILED_KEY : save.messageKey(), "storage write failed");
    }
    private static String truncate(String detail) { return detail.length() > 120 ? detail.substring(0, 120) : detail; }
    private <T> Result<T> quarantinedFailure(String op, String assetId, BlueprintLibraryStore.LoadResult loaded) {
        return fail(op, assetId, 0L, loaded.errorCode().isEmpty() ? "RTS-DATA-001" : loaded.errorCode(),
                loaded.errorMessageKey().isEmpty() ? LibraryCodes.RECOVERY_FAILED_KEY : loaded.errorMessageKey(), "library is read-only quarantined");
    }
    private void info(String op, String assetId, long revision, String code, String messageKey, String detail) {
        diagnostics.emit(op, assetId, revision, code, messageKey, detail == null || detail.isEmpty() ? Map.of() : Map.of("detail", truncate(detail)), com.gtnhrts.rts.api.diag.Severity.INFO);
    }
    private Result<BlueprintLibraryView.AssetView> completed(String op, String assetId, long revision, String code, String messageKey) {
        BlueprintLibraryView view = view();
        BlueprintLibraryView.AssetView assetView = view.find(assetId).orElse(null);
        if (assetView == null) return fail(op, assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset view missing after write");
        if (!code.isEmpty()) info(op, assetId, revision, code, messageKey, "");
        return Result.success(assetView, revision);
    }

    public synchronized Result<BlueprintLibraryView.AssetView> add(Blueprint blueprint, String name, String description,
            List<String> tags, String sourceName, String sourceHash) {
        Normalized normalized = normalizeContent(blueprint, sourceName, sourceHash);
        if (normalized == null) return fail("add", null, currentRevision(), LibraryCodes.CONTENT_INVALID, LibraryCodes.CONTENT_INVALID_KEY, "invalid blueprint content");
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("add", null, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        Optional<BlueprintAsset> idempotent = activeBySourceHash(library.index(), normalized.sourceHash());
        if (idempotent.isPresent()) return Result.success(assetView(idempotent.get()), revision);
        String normalizedName = normalizeName(name);
        if (normalizedName == null) return fail("add", null, currentRevision(), LibraryCodes.NAME_INVALID, LibraryCodes.NAME_INVALID_KEY, "invalid name");
        String normalizedDescription = normalizeDescription(description);
        List<String> normalizedTags = normalizeTags(tags);
        if (normalizedDescription == null || normalizedTags == null) return fail("add", null, currentRevision(), LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, "invalid description or tags");
        if (nameTaken(library.index(), normalizedName, null)) return fail("add", null, revision, LibraryCodes.NAME_CONFLICT, LibraryCodes.NAME_CONFLICT_KEY, "active asset name conflict");
        long activeAssets = library.index().assets().values().stream().filter(a -> !a.deleted()).count();
        if (activeAssets >= BlueprintLibraryLimits.MAX_ASSETS)
            return fail("add", null, revision, LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, "asset count limit");
        String now = now();
        Set<String> contentNames = new HashSet<>(store.listContentNames());
        String assetId = assignAssetId(normalized.sourceHash(), now, library.index(), contentNames);
        BlueprintVersion version = new BlueprintVersion(1, now, normalized.sourceHash(), store.contentDigest(normalized.blueprint()), "add", true);
        BlueprintAssetMeta meta = new BlueprintAssetMeta(assetId, normalizedName, normalizedDescription, normalizedTags,
                normalized.blueprint().meta().format(), normalized.sourceName(), normalized.sourceHash(),
                normalized.blueprint().cells().size(), normalized.blueprint().meta().missingCount(), now, now);
        BlueprintAsset asset = new BlueprintAsset(meta, 1, List.of(version), Optional.empty());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), asset, EditHistory.none());
        if (checkQuota("add", assetId, revision, candidate, Map.of(assetId, normalized.blueprint())) != UsageCheck.OK)
            return Result.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, revision, "quota exceeded");
        BlueprintLibraryStore.SaveResult save = store.commit(candidate, loaded.checksum(),
                List.of(new BlueprintLibraryStore.ContentPut(assetId, normalized.blueprint(), null)));
        if (!save.success()) return storageFailure("add", assetId, revision, save);
        return completed("add", assetId, revision + 1, "", "");
    }

    public synchronized Result<BlueprintLibraryView.AssetView> replaceContent(String assetId, Blueprint blueprint) {
        Normalized normalized = normalizeContent(blueprint, null, null);
        if (normalized == null) return fail("replaceContent", assetId, currentRevision(), LibraryCodes.CONTENT_INVALID, LibraryCodes.CONTENT_INVALID_KEY, "invalid blueprint content");
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("replaceContent", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("replaceContent", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not active");
        if (asset.versions().size() >= BlueprintLibraryLimits.MAX_VERSIONS_PER_ASSET)
            return fail("replaceContent", assetId, revision, LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, "version count limit");
        BlueprintLibraryStore.ContentLoad current = store.loadContent(assetId);
        if (!current.ok() || !current.present()) return fail("replaceContent", assetId, revision, current.errorCode().isEmpty() ? "RTS-DATA-001" : current.errorCode(),
                LibraryCodes.UNREADABLE_KEY, "current content unreadable");
        String now = now();
        int oldVersion = asset.currentVersion();
        int nextVersionNum = asset.versions().stream().mapToInt(BlueprintVersion::version).max().orElse(0) + 1;
        List<BlueprintVersion> versions = new ArrayList<>();
        for (BlueprintVersion v : asset.versions()) versions.add(v.asCurrent(false));
        versions.add(new BlueprintVersion(nextVersionNum, now, normalized.sourceHash(), store.contentDigest(normalized.blueprint()), "replace", true));
        BlueprintAssetMeta oldMeta = asset.meta();
        BlueprintAssetMeta newMeta = new BlueprintAssetMeta(assetId, oldMeta.name(), oldMeta.description(), oldMeta.tags(),
                normalized.blueprint().meta().format(), normalized.sourceName(), normalized.sourceHash(),
                normalized.blueprint().cells().size(), normalized.blueprint().meta().missingCount(), oldMeta.createdAt(), now);
        BlueprintAsset updated = new BlueprintAsset(newMeta, nextVersionNum, versions, Optional.empty());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, library.history(assetId));
        String archiveName = assetId + ".v" + oldVersion;
        if (checkQuota("replaceContent", assetId, revision, candidate,
                Map.of(assetId, normalized.blueprint(), archiveName, current.blueprint())) != UsageCheck.OK)
            return Result.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, revision, "quota exceeded");
        BlueprintLibraryStore.SaveResult save = store.commit(candidate, loaded.checksum(), List.of(
                new BlueprintLibraryStore.ContentPut(archiveName, current.blueprint(), null),
                new BlueprintLibraryStore.ContentPut(assetId, normalized.blueprint(), current.blueprint())));
        if (!save.success()) return storageFailure("replaceContent", assetId, revision, save);
        return completed("replaceContent", assetId, revision + 1, "", "");
    }

    public synchronized Result<BlueprintLibraryView.AssetView> rename(String assetId, String newName) {
        String normalizedName = normalizeName(newName);
        if (normalizedName == null) return fail("rename", assetId, currentRevision(), LibraryCodes.NAME_INVALID, LibraryCodes.NAME_INVALID_KEY, "invalid name");
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("rename", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("rename", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not active");
        String oldName = asset.meta().name();
        if (oldName.equals(normalizedName)) return Result.success(assetView(asset), revision);
        if (nameTaken(library.index(), normalizedName, assetId)) return fail("rename", assetId, revision, LibraryCodes.NAME_CONFLICT, LibraryCodes.NAME_CONFLICT_KEY, "active name conflict");
        String now = now();
        EditHistory.Pushed pushed = library.history(assetId).push(BlueprintEditOp.rename(assetId, oldName, normalizedName));
        BlueprintAsset updated = new BlueprintAsset(new BlueprintAssetMeta(assetId, normalizedName, asset.meta().description(), asset.meta().tags(),
                asset.meta().format(), asset.meta().sourceName(), asset.meta().sourceHash(), asset.meta().cellCount(), asset.meta().missingCount(),
                asset.meta().createdAt(), now), asset.currentVersion(), asset.versions(), asset.deletedAt());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, pushed.history());
        if (pushed.droppedOldest()) info("rename", assetId, revision + 1, "RTS-LIB-007", LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "oldest undo entry dropped");
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("rename", assetId, revision, save);
        return completed("rename", assetId, revision + 1, "", "");
    }
    public synchronized Result<BlueprintLibraryView.AssetView> setTags(String assetId, List<String> tags) {
        List<String> normalizedTags = normalizeTags(tags);
        if (normalizedTags == null) return fail("setTags", assetId, currentRevision(), LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, "invalid tags");
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("setTags", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("setTags", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not active");
        if (asset.meta().tags().equals(normalizedTags)) return Result.success(assetView(asset), revision);
        String now = now();
        EditHistory.Pushed pushed = library.history(assetId).push(BlueprintEditOp.tags(assetId, asset.meta().tags(), normalizedTags));
        BlueprintAsset updated = new BlueprintAsset(new BlueprintAssetMeta(assetId, asset.meta().name(), asset.meta().description(), normalizedTags,
                asset.meta().format(), asset.meta().sourceName(), asset.meta().sourceHash(), asset.meta().cellCount(), asset.meta().missingCount(),
                asset.meta().createdAt(), now), asset.currentVersion(), asset.versions(), asset.deletedAt());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, pushed.history());
        if (pushed.droppedOldest()) info("setTags", assetId, revision + 1, "RTS-LIB-007", LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "oldest undo entry dropped");
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("setTags", assetId, revision, save);
        return completed("setTags", assetId, revision + 1, "", "");
    }
    public synchronized Result<BlueprintLibraryView.AssetView> setDescription(String assetId, String description) {
        String normalizedDescription = normalizeDescription(description);
        if (normalizedDescription == null) return fail("setDescription", assetId, currentRevision(), LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, "invalid description");
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("setDescription", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("setDescription", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not active");
        if (asset.meta().description().equals(normalizedDescription)) return Result.success(assetView(asset), revision);
        String now = now();
        EditHistory.Pushed pushed = library.history(assetId).push(BlueprintEditOp.description(assetId, asset.meta().description(), normalizedDescription));
        BlueprintAsset updated = new BlueprintAsset(new BlueprintAssetMeta(assetId, asset.meta().name(), normalizedDescription, asset.meta().tags(),
                asset.meta().format(), asset.meta().sourceName(), asset.meta().sourceHash(), asset.meta().cellCount(), asset.meta().missingCount(),
                asset.meta().createdAt(), now), asset.currentVersion(), asset.versions(), asset.deletedAt());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, pushed.history());
        if (pushed.droppedOldest()) info("setDescription", assetId, revision + 1, "RTS-LIB-007", LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "oldest undo entry dropped");
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("setDescription", assetId, revision, save);
        return completed("setDescription", assetId, revision + 1, "", "");
    }
    private long currentRevision() {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        return loaded.quarantined() ? 0L : loaded.library().index().libraryRevision();
    }

    public synchronized Result<BlueprintLibraryView.AssetView> switchVersion(String assetId, int targetVersion) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("switchVersion", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null || asset.deleted()) return fail("switchVersion", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not active");
        if (asset.findVersion(targetVersion).isEmpty()) return fail("switchVersion", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "version not found");
        if (asset.currentVersion() == targetVersion) return Result.success(assetView(asset), revision);
        EditHistory.Pushed pushed = library.history(assetId).push(BlueprintEditOp.switchVersion(assetId, asset.currentVersion(), targetVersion));
        if (pushed.droppedOldest()) info("switchVersion", assetId, revision + 1, "RTS-LIB-007", LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "oldest undo entry dropped");
        return switchInternal(loaded, asset, targetVersion, pushed.history(), "switchVersion", assetId);
    }
    private Result<BlueprintLibraryView.AssetView> switchInternal(BlueprintLibraryStore.LoadResult loaded, BlueprintAsset asset,
            int targetVersion, EditHistory newHistory, String op, String assetId) {
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        if (asset.findVersion(targetVersion).isEmpty()) return fail(op, assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "version not found");
        int oldVersion = asset.currentVersion();
        if (oldVersion == targetVersion) return Result.success(assetView(asset), revision);
        BlueprintLibraryStore.ContentLoad current = store.loadContent(assetId);
        if (!current.ok() || !current.present())
            return fail(op, assetId, revision, current.errorCode().isEmpty() ? "RTS-DATA-001" : current.errorCode(), LibraryCodes.UNREADABLE_KEY, "current content unreadable");
        String targetArchiveName = assetId + ".v" + targetVersion;
        BlueprintLibraryStore.ContentLoad target = store.loadContent(targetArchiveName);
        if (!target.ok() || !target.present())
            return fail(op, assetId, revision, target.errorCode().isEmpty() ? "RTS-DATA-001" : target.errorCode(), LibraryCodes.UNREADABLE_KEY, "target version unreadable");
        String now = now();
        List<BlueprintVersion> versions = new ArrayList<>();
        for (BlueprintVersion v : asset.versions()) versions.add(v.asCurrent(v.version() == targetVersion));
        BlueprintAsset updated = new BlueprintAsset(asset.meta().withUpdated(now), targetVersion, versions, asset.deletedAt());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, newHistory);
        String oldArchiveName = assetId + ".v" + oldVersion;
        if (checkQuota(op, assetId, revision, candidate, Map.of(assetId, target.blueprint(), oldArchiveName, current.blueprint())) != UsageCheck.OK)
            return Result.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, revision, "quota exceeded");
        BlueprintLibraryStore.SaveResult save = store.commit(candidate, loaded.checksum(), List.of(
                new BlueprintLibraryStore.ContentPut(oldArchiveName, current.blueprint(), null),
                new BlueprintLibraryStore.ContentPut(assetId, target.blueprint(), current.blueprint())));
        if (!save.success()) return storageFailure(op, assetId, revision, save);
        BlueprintLibraryStore.SaveResult removal = store.deleteContent(targetArchiveName);
        if (!removal.success()) info(op, assetId, revision + 1, removal.code(), LibraryCodes.ORPHAN_KEY, "target archive remains as orphan");
        return completed(op, assetId, revision + 1, "", "");
    }

    public synchronized Result<BlueprintLibraryView.AssetView> delete(String assetId) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("delete", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null) return fail("delete", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        if (asset.deleted()) return Result.success(assetView(asset), revision);
        String now = now();
        BlueprintAsset updated = new BlueprintAsset(asset.meta().withUpdated(now), asset.currentVersion(), asset.versions(), Optional.of(now));
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, EditHistory.none());
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("delete", assetId, revision, save);
        return completed("delete", assetId, revision + 1, LibraryCodes.ASSET_STATE, LibraryCodes.DELETED_KEY);
    }

    public synchronized Result<BlueprintLibraryView.AssetView> restore(String assetId) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("restore", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null) return fail("restore", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        if (!asset.deleted()) return Result.success(assetView(asset), revision);
        String name = asset.meta().name();
        if (nameTaken(library.index(), name, assetId)) return fail("restore", assetId, revision, LibraryCodes.NAME_CONFLICT, LibraryCodes.NAME_CONFLICT_KEY, "name now occupied");
        BlueprintLibraryStore.ContentLoad current = store.loadContent(assetId);
        if (!current.ok() || !current.present())
            return fail("restore", assetId, revision, current.errorCode().isEmpty() ? "RTS-DATA-001" : current.errorCode(), LibraryCodes.UNREADABLE_KEY, "content unreadable");
        String now = now();
        BlueprintAsset restored = new BlueprintAsset(asset.meta().withUpdated(now), asset.currentVersion(), asset.versions(), Optional.empty());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), restored, EditHistory.none());
        if (checkQuota("restore", assetId, revision, candidate, Map.of()) != UsageCheck.OK)
            return Result.failure(LibraryCodes.QUOTA_EXCEEDED, LibraryCodes.QUOTA_EXCEEDED_KEY, revision, "quota exceeded");
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("restore", assetId, revision, save);
        return completed("restore", assetId, revision + 1, LibraryCodes.ASSET_STATE, LibraryCodes.RESTORED_KEY);
    }

    /** One-time explicit purge confirmation token; the token is consumed only by a successful purge. */
    public synchronized String issuePurgeToken(String assetId) {
        if (assetId == null || assetId.isBlank()) throw new IllegalArgumentException("assetId required");
        String token = "purge:" + assetId + ":" + clock.millis() + ":" + tokenSeq.incrementAndGet();
        purgeTokens.put(assetId, token);
        return token;
    }
    public synchronized Result<BlueprintLibraryView.AssetView> purge(String assetId, String confirmToken) {
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("purge", assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null) return fail("purge", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        if (!asset.deleted()) return fail("purge", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset must be soft-deleted before purge");
        String issued = purgeTokens.get(assetId);
        if (confirmToken == null || issued == null || !issued.equals(confirmToken))
            return fail("purge", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "invalid or consumed confirm token");
        BlueprintLibraryView.AssetView before = assetView(asset);
        LinkedHashMap<String, BlueprintAsset> assets = new LinkedHashMap<>(library.index().assets());
        assets.remove(assetId);
        TreeMap<String, EditHistory> histories = new TreeMap<>(library.histories());
        histories.remove(assetId);
        BlueprintLibrary candidate = withRevision(library, revision + 1, assets, histories);
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure("purge", assetId, revision, save);
        purgeTokens.remove(assetId);
        List<String> names = new ArrayList<>();
        names.add(assetId);
        for (BlueprintVersion version : asset.versions()) names.add(assetId + ".v" + version.version());
        for (String name : names) {
            BlueprintLibraryStore.SaveResult delete = store.deleteContent(name);
            if (!delete.success()) info("purge", assetId, revision + 1, delete.code(), LibraryCodes.ORPHAN_KEY, "content file remains orphan");
        }
        info("purge", assetId, revision + 1, LibraryCodes.ASSET_STATE, LibraryCodes.PURGED_KEY, "");
        return Result.success(before, revision + 1);
    }

    public synchronized Result<Boolean> recoverFromBackup(String assetId, Backup backup, boolean confirm) {
        if (!confirm || backup == null) return fail("recoverFromBackup", assetId, currentRevision(), LibraryCodes.RECOVERY_FAILED, LibraryCodes.RECOVERY_FAILED_KEY, "explicit confirmation and backup required");
        if (assetId == null || assetId.isBlank()) {
            RecoveryResult result = store.recover(BlueprintLibraryStore.indexKey(), backup);
            if (!result.accepted()) return fail("recoverFromBackup", null, currentRevision(), LibraryCodes.RECOVERY_FAILED, LibraryCodes.RECOVERY_FAILED_KEY, result.code() == null ? "recovery rejected" : result.code());
            BlueprintLibraryStore.LoadResult after = store.load();
            if (after.quarantined()) return fail("recoverFromBackup", null, 0L, LibraryCodes.RECOVERY_FAILED, LibraryCodes.RECOVERY_FAILED_KEY, "index still quarantined");
            return Result.success(Boolean.TRUE, after.library().index().libraryRevision());
        }
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure("recoverFromBackup", assetId, loaded);
        long revision = loaded.library().index().libraryRevision();
        if (!loaded.library().index().assets().containsKey(assetId))
            return fail("recoverFromBackup", assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        RecoveryResult result = store.recover(BlueprintLibraryStore.contentKey(assetId), backup);
        if (!result.accepted()) return fail("recoverFromBackup", assetId, revision, LibraryCodes.RECOVERY_FAILED, LibraryCodes.RECOVERY_FAILED_KEY, result.code() == null ? "recovery rejected" : result.code());
        BlueprintLibraryStore.ContentLoad after = store.loadContent(assetId);
        if (!after.ok() || !after.present()) return fail("recoverFromBackup", assetId, revision, LibraryCodes.RECOVERY_FAILED, LibraryCodes.RECOVERY_FAILED_KEY, "restored content unreadable");
        info("recoverFromBackup", assetId, revision, "", LibraryCodes.RESTORED_KEY, "");
        return Result.success(Boolean.TRUE, revision);
    }
    public synchronized Optional<Backup> backupIndex(String reason) { return store.backupIndex(reason); }
    public synchronized Optional<Backup> backupAsset(String assetId, int version, String reason) {
        String name = version <= 0 ? assetId : assetId + ".v" + version;
        return store.backupContent(name, reason);
    }
    public synchronized List<Backup> indexBackups() { return store.indexBackups(); }
    public synchronized List<Backup> assetBackups(String assetId, int version) {
        String name = version <= 0 ? assetId : assetId + ".v" + version;
        return store.contentBackups(name);
    }

    public synchronized Result<BlueprintLibraryView.AssetView> undo(String assetId) { return historyStep(assetId, true); }
    public synchronized Result<BlueprintLibraryView.AssetView> redo(String assetId) { return historyStep(assetId, false); }
    private Result<BlueprintLibraryView.AssetView> historyStep(String assetId, boolean undo) {
        String opName = undo ? "undo" : "redo";
        BlueprintLibraryStore.LoadResult loaded = store.load();
        if (loaded.quarantined()) return quarantinedFailure(opName, assetId, loaded);
        BlueprintLibrary library = loaded.library();
        long revision = library.index().libraryRevision();
        BlueprintAsset asset = library.index().assets().get(assetId);
        if (asset == null) return fail(opName, assetId, revision, LibraryCodes.ASSET_STATE, LibraryCodes.ASSET_STATE_KEY, "asset not found");
        if (asset.deleted()) return fail(opName, assetId, revision, LibraryCodes.EDIT_NOT_APPLICABLE, LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "asset deleted");
        EditHistory history = library.history(assetId);
        Optional<EditHistory.Step> stepOpt = undo ? history.undo() : history.redo();
        if (stepOpt.isEmpty()) return fail(opName, assetId, revision, LibraryCodes.EDIT_NOT_APPLICABLE, LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "edit stack empty");
        EditHistory.Step step = stepOpt.get();
        BlueprintEditOp op = step.operation();
        if (op.op() == BlueprintEditOp.Op.SWITCH_VERSION) {
            int target = undo ? op.oldVersion() : op.newVersion();
            return switchInternal(loaded, asset, target, step.history(), opName, assetId);
        }
        String now = now();
        BlueprintAssetMeta oldMeta = asset.meta();
        BlueprintAssetMeta newMeta;
        switch (op.op()) {
            case RENAME -> {
                String targetName = undo ? op.oldName() : op.newName();
                if (!targetName.equals(oldMeta.name()) && nameTaken(library.index(), targetName, assetId))
                    return fail(opName, assetId, revision, LibraryCodes.NAME_CONFLICT, LibraryCodes.NAME_CONFLICT_KEY, "undo/redo name conflict");
                newMeta = new BlueprintAssetMeta(assetId, targetName, oldMeta.description(), oldMeta.tags(), oldMeta.format(),
                        oldMeta.sourceName(), oldMeta.sourceHash(), oldMeta.cellCount(), oldMeta.missingCount(), oldMeta.createdAt(), now);
            }
            case TAGS -> newMeta = new BlueprintAssetMeta(assetId, oldMeta.name(), oldMeta.description(),
                    undo ? op.oldTags() : op.newTags(), oldMeta.format(), oldMeta.sourceName(), oldMeta.sourceHash(),
                    oldMeta.cellCount(), oldMeta.missingCount(), oldMeta.createdAt(), now);
            case DESCRIPTION -> newMeta = new BlueprintAssetMeta(assetId, oldMeta.name(),
                    undo ? op.oldDescription() : op.newDescription(), oldMeta.tags(), oldMeta.format(), oldMeta.sourceName(),
                    oldMeta.sourceHash(), oldMeta.cellCount(), oldMeta.missingCount(), oldMeta.createdAt(), now);
            default -> { return fail(opName, assetId, revision, LibraryCodes.EDIT_NOT_APPLICABLE, LibraryCodes.EDIT_NOT_APPLICABLE_KEY, "unsupported op"); }
        }
        BlueprintAsset updated = new BlueprintAsset(newMeta, asset.currentVersion(), asset.versions(), asset.deletedAt());
        BlueprintLibrary candidate = withAsset(withRevision(library, revision + 1, library.index().assets(), library.histories()), updated, step.history());
        BlueprintLibraryStore.SaveResult save = store.saveIndex(candidate, loaded.checksum());
        if (!save.success()) return storageFailure(opName, assetId, revision, save);
        return completed(opName, assetId, revision + 1, "", "");
    }
}
