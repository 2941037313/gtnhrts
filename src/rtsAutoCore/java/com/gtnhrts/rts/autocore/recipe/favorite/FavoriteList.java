package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable, internally canonical list for one owner scope. Entries are ordered by id; id and
 * display name are unique. A change increments the in-memory revision, while P009 remains the
 * authority for durable revisions/checksums and CAS.
 */
public record FavoriteList(int formatVersion, long revision, List<FavoriteEntry> entries) {

    public static final int CURRENT_FORMAT_VERSION = 1;

    public FavoriteList {
        if (formatVersion > CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_TOO_NEW, FavoriteCodes.TOO_NEW_KEY);
        }
        if (formatVersion != CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_UNSUPPORTED,
                    FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        if (revision < 0) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        List<FavoriteEntry> sorted = new ArrayList<>();
        for (FavoriteEntry entry : Objects.requireNonNull(entries, "entries")) {
            sorted.add(Objects.requireNonNull(entry, "entry"));
        }
        sorted.sort(Comparator.comparing(FavoriteEntry::id));
        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        String owner = null;
        for (FavoriteEntry entry : sorted) {
            if (!ids.add(entry.id()) || !names.add(entry.name())) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            if (owner == null) {
                owner = entry.ownerScope();
            } else if (!owner.equals(entry.ownerScope())) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
        }
        entries = List.copyOf(sorted);
    }

    public static FavoriteList empty() {
        return new FavoriteList(CURRENT_FORMAT_VERSION, 0L, List.of());
    }

    public static FavoriteList empty(String ownerScope) {
        FavoriteRules.requireOwnerScope(ownerScope);
        return empty();
    }

    public Optional<FavoriteEntry> findById(String id) {
        if (id == null) {
            return Optional.empty();
        }
        for (FavoriteEntry entry : entries) {
            if (entry.id().equals(id)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public Optional<FavoriteEntry> findByName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (FavoriteEntry entry : entries) {
            if (entry.name().equals(name)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    public String ownerScope() {
        return entries.isEmpty() ? "" : entries.get(0).ownerScope();
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public FavoriteList withEntries(Collection<FavoriteEntry> replacement) {
        Objects.requireNonNull(replacement, "replacement");
        FavoriteList candidate = new FavoriteList(formatVersion, revision, new ArrayList<>(replacement));
        if (candidate.entries.equals(entries)) {
            return this;
        }
        return new FavoriteList(formatVersion, revision + 1, candidate.entries);
    }
}
