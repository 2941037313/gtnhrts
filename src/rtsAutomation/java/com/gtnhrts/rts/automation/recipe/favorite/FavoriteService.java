package com.gtnhrts.rts.automation.recipe.favorite;

import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExportPreview;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportOptions;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportPlan;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteMatchStatus;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoritePolicy;
import com.gtnhrts.rts.core.store.Backup;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Thin explicit operation facade. It wires repository + pure exporter/importer + explicit file
 * exchange without registering commands/UI/runtimes. Nothing here starts work, changes a planner
 * policy implicitly, touches recipes/inventories, or performs network access.
 */
public final class FavoriteService {

    private final FavoriteRepository repository;
    private final FavoriteFileExchange exchange;

    public FavoriteService(FavoriteRepository repository, FavoriteFileExchange exchange) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.exchange = Objects.requireNonNull(exchange, "exchange");
    }

    public FavoriteList load() {
        return repository.load();
    }

    public FavoriteList list() {
        ensureLoaded();
        return repository.list();
    }

    public FavoriteEntry add(FavoriteEntry draft) {
        return repository.add(draft);
    }

    public boolean remove(String id) {
        return repository.remove(id);
    }

    private void ensureLoaded() {
        if (repository.state() == FavoriteStore.State.UNLOADED) {
            repository.load();
        }
    }

    public FavoriteExportPreview previewExport(List<String> ids) {
        ensureLoaded();
        List<FavoriteEntry> selected = FavoriteExporter.select(repository.list(), ids);
        return FavoriteExporter.preview(selected);
    }

    /** Explicit two-step export: preview first, then the caller commits the preview to a user path. */
    public FavoriteExportPreview exportToFile(List<String> ids, Path target) {
        FavoriteExportPreview preview = previewExport(ids);
        exchange.writeExportFile(target, preview);
        return preview;
    }

    public FavoriteImportPlan previewImport(Path source, RecipeCatalog catalog,
            FavoriteImportOptions options) {
        ensureLoaded();
        byte[] data;
        try {
            data = exchange.readImportFile(source);
        } catch (FavoriteException failure) {
            if (FavoriteCodes.LIMIT.equals(failure.code())) {
                return FavoriteImporter.reject(repository.list(),
                        FavoriteMatchStatus.LIMIT_EXCEEDED);
            }
            throw failure;
        }
        return repository.planImport(catalog, data, options);
    }

    public FavoriteImportPlan importFromFile(Path source, RecipeCatalog catalog,
            FavoriteImportOptions options) {
        ensureLoaded();
        byte[] data;
        try {
            data = exchange.readImportFile(source);
        } catch (FavoriteException failure) {
            if (FavoriteCodes.LIMIT.equals(failure.code())) {
                return FavoriteImporter.reject(repository.list(),
                        FavoriteMatchStatus.LIMIT_EXCEEDED);
            }
            throw failure;
        }
        return repository.importFavorites(catalog, data, options);
    }

    public boolean rollbackLastBackup() {
        return repository.rollbackLastBackup();
    }

    public List<Backup> backups() {
        return repository.backups();
    }

    public FavoritePolicy.Result effectivePolicy(PlanPolicy base, RecipeCatalog catalog) {
        ensureLoaded();
        return FavoritePolicy.apply(base, repository.list().entries(), catalog);
    }

    public Map<ResourceKey, List<RecipeId>> advisoryPreferences() {
        ensureLoaded();
        return FavoritePolicy.advisoryPreferences(repository.list().entries());
    }
}
