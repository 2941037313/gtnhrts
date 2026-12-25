package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Versioned, checksummed favorites transfer object. It intentionally carries no owner scope
 * identity, coordinates, player/account, server address, inventory, task or blueprint data; every
 * entry is sanitized to the literal {@code "export"} owner before its checksum is computed.
 */
public record FavoriteExport(int formatVersion, String generator, List<FavoriteEntry> entries,
        String checksum) {

    public static final int CURRENT_FORMAT_VERSION = FavoriteRules.CURRENT_FORMAT;
    public static final String GENERATOR = FavoriteJson.GENERATOR;

    public FavoriteExport {
        if (formatVersion > CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_TOO_NEW, FavoriteCodes.TOO_NEW_KEY);
        }
        if (formatVersion != CURRENT_FORMAT_VERSION) {
            throw new FavoriteException(FavoriteCodes.FORMAT_UNSUPPORTED,
                    FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        if (!GENERATOR.equals(generator)) {
            throw new FavoriteException(FavoriteCodes.FORMAT_UNSUPPORTED,
                    FavoriteCodes.UNSUPPORTED_FORMAT_KEY);
        }
        Objects.requireNonNull(entries, "entries");
        List<FavoriteEntry> copy = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (FavoriteEntry entry : entries) {
            Objects.requireNonNull(entry, "entry");
            if (!FavoriteRules.EXPORT_OWNER.equals(entry.ownerScope())) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            if (!ids.add(entry.id())) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            copy.add(entry);
        }
        entries = List.copyOf(copy);
        Objects.requireNonNull(checksum, "checksum");
        String actual = FavoriteJson.exportChecksum(formatVersion, generator, entries);
        if (!actual.equals(checksum)) {
            throw new FavoriteException(FavoriteCodes.CORRUPT, FavoriteCodes.CORRUPT_KEY);
        }
    }

    public static FavoriteExport create(List<FavoriteEntry> entries) {
        Objects.requireNonNull(entries, "entries");
        if (entries.isEmpty()) {
            throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
        }
        List<FavoriteEntry> sanitized = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (FavoriteEntry entry : entries) {
            Objects.requireNonNull(entry, "entry");
            if (!ids.add(entry.id())) {
                throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
            }
            sanitized.add(entry.withOwnerScope(FavoriteRules.EXPORT_OWNER));
        }
        String checksum = FavoriteJson.exportChecksum(CURRENT_FORMAT_VERSION, GENERATOR, sanitized);
        return new FavoriteExport(CURRENT_FORMAT_VERSION, GENERATOR, sanitized, checksum);
    }
}
