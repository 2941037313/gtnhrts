package com.gtnhrts.rts.automation.recipe.favorite;

import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportOptions;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportPlan;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteNaming;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.RecoveryResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Serial in-process repository over one P009-backed {@link FavoriteStore}. All mutations use
 * P009 CAS; an import is planned from the currently loaded list and only saved when it adds new
 * favorites. Explicit backup restore uses P009's recovery action and then reloads.
 */
public final class FavoriteRepository {

    private final FavoriteStore store;
    private final FavoriteLimits limits;
    private final String ownerScope;

    public FavoriteRepository(DataStore dataStore, ScopeId scope, DiagnosticSink sink) {
        Objects.requireNonNull(dataStore, "dataStore");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(sink, "sink");
        this.store = new FavoriteStore(dataStore, scope, sink);
        this.limits = FavoriteLimits.DEFAULT;
        this.ownerScope = ScopeKey.of(scope).value();
    }

    public FavoriteStore store() {
        return store;
    }

    public String ownerScope() {
        return ownerScope;
    }

    public synchronized FavoriteList load() {
        store.load();
        return store.list();
    }

    public synchronized FavoriteList list() {
        return store.list();
    }

    public synchronized FavoriteStore.State state() {
        return store.state();
    }

    public synchronized String lastCode() {
        return store.lastCode();
    }

    public synchronized String underlyingCode() {
        return store.underlyingCode();
    }

    private void ensureReady() {
        if (store.state() == FavoriteStore.State.UNLOADED) {
            store.load();
        }
        if (store.state() != FavoriteStore.State.READY) {
            throw new FavoriteException(FavoriteCodes.READ_ONLY, FavoriteCodes.READ_ONLY_KEY);
        }
    }

    /**
     * Adds a favorite to the repository's own scope. The caller cannot spoof ownerScope: it is
     * rebound and checksummed here. Identical same-name content is deduplicated; collisions with
     * different content keep both via deterministic id/name suffixes.
     */
    public synchronized FavoriteEntry add(FavoriteEntry draft) {
        Objects.requireNonNull(draft, "draft");
        ensureReady();
        FavoriteEntry candidate = draft.withOwnerScope(ownerScope);
        FavoriteList current = store.list();
        String semantic = candidate.semanticSignature();
        for (FavoriteEntry existing : current.entries()) {
            if (existing.semanticSignature().equals(semantic) && existing.name().equals(candidate.name())) {
                return existing;
            }
        }
        if (current.size() >= limits.maxEntries()) {
            throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
        }
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (FavoriteEntry existing : current.entries()) {
            ids.add(existing.id());
            names.add(existing.name());
        }
        String id = candidate.id();
        String name = candidate.name();
        if (ids.contains(id)) {
            id = FavoriteNaming.uniqueId(id, ids, limits.maxIdLength());
        }
        if (names.contains(name)) {
            name = FavoriteNaming.uniqueName(name, names, limits.maxNameLength());
        }
        if (!id.equals(candidate.id())) {
            candidate = candidate.withId(id);
        }
        if (!name.equals(candidate.name())) {
            candidate = candidate.withName(name);
        }
        List<FavoriteEntry> next = new ArrayList<>(current.entries());
        next.add(candidate);
        saveOrThrow(current.withEntries(next));
        return candidate;
    }

    public synchronized boolean remove(String id) {
        Objects.requireNonNull(id, "id");
        ensureReady();
        FavoriteList current = store.list();
        Optional<FavoriteEntry> found = current.findById(id);
        if (found.isEmpty()) {
            return false;
        }
        List<FavoriteEntry> next = new ArrayList<>(current.entries());
        next.removeIf(entry -> entry.id().equals(id));
        saveOrThrow(current.withEntries(next));
        return true;
    }

    public synchronized FavoriteImportPlan planImport(RecipeCatalog catalog, byte[] data,
            FavoriteImportOptions options) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(options, "options");
        ensureReady();
        return FavoriteImporter.plan(store.list(), catalog, data, options, ownerScope, limits);
    }

    /** Plans and, only if new favorites are proposed, commits one CAS save. */
    public synchronized FavoriteImportPlan importFavorites(RecipeCatalog catalog, byte[] data,
            FavoriteImportOptions options) {
        FavoriteImportPlan plan = planImport(catalog, data, options);
        if (plan.needsWrite()) {
            saveOrThrow(plan.after());
        }
        return plan;
    }

    private void saveOrThrow(FavoriteList candidate) {
        if (store.save(candidate)) {
            return;
        }
        String underlying = store.underlyingCode();
        if ("RTS-DATA-005".equals(underlying)) {
            throw new FavoriteException(FavoriteCodes.CONFLICT, FavoriteCodes.CONFLICT_KEY);
        }
        if (FavoriteCodes.READ_ONLY.equals(store.lastCode())) {
            throw new FavoriteException(FavoriteCodes.READ_ONLY, FavoriteCodes.READ_ONLY_KEY);
        }
        throw new FavoriteException(FavoriteCodes.WRITE_FAILED, FavoriteCodes.WRITE_FAILED_KEY);
    }

    public synchronized List<Backup> backups() {
        return store.dataStore().backups(store.key());
    }

    /**
     * Explicit user rollback to the most recent P009 backup (the previous saved list). P009 keeps
     * the displaced current file in quarantine; this method never silently rolls back by itself.
     */
    public synchronized boolean rollbackLastBackup() {
        if (store.state() == FavoriteStore.State.UNLOADED) {
            store.load();
        }
        List<Backup> backups;
        try {
            backups = store.dataStore().backups(store.key());
        } catch (RuntimeException failure) {
            return false;
        }
        if (backups == null || backups.isEmpty()) {
            return false;
        }
        Backup last = backups.stream()
                .max(Comparator.comparing((Backup backup) -> backup.createdAt() == null ? "" : backup.createdAt())
                        .thenComparing(backup -> backup.file() == null ? "" : backup.file()))
                .orElse(null);
        if (last == null) {
            return false;
        }
        RecoveryResult result;
        try {
            result = store.dataStore().recover(store.key(), RecoveryAction.RESTORE_BACKUP, last);
        } catch (RuntimeException failure) {
            return false;
        }
        if (result == null || !result.accepted()) {
            return false;
        }
        store.reload();
        return store.state() == FavoriteStore.State.READY;
    }

    public synchronized void close() {
        store.close();
    }
}
