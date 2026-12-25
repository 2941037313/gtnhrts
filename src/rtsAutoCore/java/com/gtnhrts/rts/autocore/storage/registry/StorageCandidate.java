package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record StorageCandidate(
        BlockPos anchor,
        List<BlockPos> blocks,
        StorageCategory category,
        String providerId,
        Source source,
        Confidence confidence,
        StorageAccessMode accessMode,
        Set<StorageCapability> capabilities,
        String networkKey,
        String reasonCode,
        long observedAtTick) {
    private static final Pattern PROVIDER_ID = Pattern.compile("[a-z0-9_.-]+");

    public StorageCandidate {
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(blocks, "blocks").forEach(b -> Objects.requireNonNull(b, "block"));
        if (blocks.isEmpty()) throw new IllegalArgumentException("blocks must not be empty");
        List<BlockPos> copy = new ArrayList<>(blocks);
        copy.sort(Comparator.comparingInt(BlockPos::x).thenComparingInt(BlockPos::y).thenComparingInt(BlockPos::z));
        blocks = List.copyOf(copy);
        if (!blocks.contains(anchor)) throw new IllegalArgumentException("anchor must be one of blocks");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(providerId, "providerId");
        if (!PROVIDER_ID.matcher(providerId).matches()) throw new IllegalArgumentException("invalid providerId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(accessMode, "accessMode");
        Objects.requireNonNull(capabilities, "capabilities");
        LinkedHashSet<StorageCapability> caps = new LinkedHashSet<>();
        for (StorageCapability c : capabilities) {
            if (c == null) throw new IllegalArgumentException("capability must not be null");
            caps.add(c);
        }
        capabilities = Collections.unmodifiableSet(caps);
        if (networkKey != null && networkKey.isBlank()) throw new IllegalArgumentException("networkKey must not be blank");
        if (reasonCode != null && reasonCode.isBlank()) throw new IllegalArgumentException("reasonCode must not be blank");
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
}
