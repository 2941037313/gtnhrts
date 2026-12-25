package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure export planning: selection, privacy sanitization, versioned canonical JSON and size cap. */
public final class FavoriteExporter {

    private FavoriteExporter() {}

    public static List<FavoriteEntry> select(FavoriteList list, List<String> ids) {
        Objects.requireNonNull(list, "list");
        Objects.requireNonNull(ids, "ids");
        if (ids.isEmpty()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        List<FavoriteEntry> selected = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            Objects.requireNonNull(id, "id");
            if (!seen.add(id)) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            FavoriteEntry entry = list.findById(id).orElseThrow(() ->
                    new FavoriteException(FavoriteCodes.NOT_FOUND, FavoriteCodes.NOT_FOUND_KEY));
            selected.add(entry);
        }
        return List.copyOf(selected);
    }

    public static FavoriteExportPreview preview(List<FavoriteEntry> selected) {
        return preview(selected, FavoriteLimits.DEFAULT);
    }

    public static FavoriteExportPreview preview(List<FavoriteEntry> selected, FavoriteLimits limits) {
        Objects.requireNonNull(selected, "selected");
        Objects.requireNonNull(limits, "limits");
        if (selected.isEmpty()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        if (selected.size() > limits.maxEntries()) {
            throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
        }
        List<FavoriteEntry> checked = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (FavoriteEntry entry : selected) {
            Objects.requireNonNull(entry, "entry");
            if (!ids.add(entry.id()) || !names.add(entry.name())) {
                throw new FavoriteException(FavoriteCodes.CONFLICT, FavoriteCodes.CONFLICT_KEY);
            }
            FavoriteRules.requireWithinLimits(entry, limits);
            checked.add(entry);
        }
        FavoriteExport export = FavoriteExport.create(checked);
        Json.Obj json = FavoriteJson.encodeExport(export);
        byte[] bytes = CanonicalJson.bytes(json);
        if (bytes.length > limits.maxBytes()) {
            throw new FavoriteException(FavoriteCodes.LIMIT, FavoriteCodes.LIMIT_KEY);
        }
        return new FavoriteExportPreview(export, bytes);
    }
}
