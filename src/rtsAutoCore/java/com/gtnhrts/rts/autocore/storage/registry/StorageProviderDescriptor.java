package com.gtnhrts.rts.autocore.storage.registry;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record StorageProviderDescriptor(
        String providerId,
        StorageCategory category,
        StorageAccessMode maxAccess,
        Set<StorageCapability> capabilities,
        Set<String> blockIds,
        Set<String> tileTypeIds,
        boolean networkScoped,
        boolean requiresNetworkIdentity,
        int priority) {
    private static final Pattern PROVIDER_ID = Pattern.compile("[a-z0-9_.-]+");
    private static final Pattern BLOCK_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public StorageProviderDescriptor {
        Objects.requireNonNull(providerId, "providerId");
        if (!PROVIDER_ID.matcher(providerId).matches() || providerId.equals("unknown")) {
            throw new IllegalArgumentException("invalid or reserved providerId");
        }
        Objects.requireNonNull(category, "category");
        if (category == StorageCategory.UNKNOWN) throw new IllegalArgumentException("UNKNOWN is reserved for unregistered providers");
        Objects.requireNonNull(maxAccess, "maxAccess");
        capabilities = immutableSet(capabilities, "capabilities");
        blockIds = normalizeBlocks(blockIds);
        tileTypeIds = normalizeStrings(tileTypeIds, "tileTypeIds");
    }

    static Set<String> normalizeBlocks(Set<String> source) {
        Objects.requireNonNull(source, "blockIds");
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String raw : source) {
            if (raw == null) throw new NullPointerException("blockId");
            String id = raw.toLowerCase(Locale.ROOT);
            if (!BLOCK_ID.matcher(id).matches()) throw new IllegalArgumentException("invalid blockId: " + raw);
            out.add(id);
        }
        return Collections.unmodifiableSet(out);
    }

    static Set<String> normalizeStrings(Set<String> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String raw : source) {
            if (raw == null) throw new NullPointerException(name);
            String value = raw;
            if (value.isBlank() || value.length() > 256) throw new IllegalArgumentException("invalid " + name);
            out.add(value);
        }
        return Collections.unmodifiableSet(out);
    }

    private static <T> Set<T> immutableSet(Set<T> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashSet<T> copy = new LinkedHashSet<>();
        for (T value : source) {
            if (value == null) throw new NullPointerException(name);
            copy.add(value);
        }
        return Collections.unmodifiableSet(copy);
    }
}
