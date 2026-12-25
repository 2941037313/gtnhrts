package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Stable catalogue entry: id is only derived from validated identity, never display text. */
public record StorageCatalogEntry(
        StorageRef ref,
        StorageId id,
        StorageCategory category,
        BlockPos anchor,
        List<BlockPos> blocks,
        Source source,
        Confidence confidence,
        StorageAccessMode accessMode,
        Set<StorageCapability> capabilities,
        boolean providerRegistered,
        boolean networkKnown,
        String reasonCode,
        String messageKey,
        long observedAtTick,
        long worldRevision) {

    public StorageCatalogEntry {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(id, "id");
        if (!ref.id().equals(id)) {
            throw new IllegalArgumentException("ref.id must equal id");
        }
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(anchor, "anchor");
        Objects.requireNonNull(blocks, "blocks");
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("blocks must not be empty");
        }
        List<BlockPos> positions = new ArrayList<>(blocks.size());
        for (BlockPos pos : blocks) {
            if (pos == null) {
                throw new IllegalArgumentException("blocks must not contain null");
            }
            positions.add(pos);
        }
        positions.sort(Comparator.comparingInt(BlockPos::x).thenComparingInt(BlockPos::y).thenComparingInt(BlockPos::z));
        positions = List.copyOf(new java.util.LinkedHashSet<>(positions));
        if (!positions.equals(List.copyOf(blocks))) {
            blocks = positions;
        }
        if (!blocks.contains(anchor)) {
            throw new IllegalArgumentException("anchor must belong to blocks");
        }
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(accessMode, "accessMode");
        Objects.requireNonNull(capabilities, "capabilities");
        EnumSet<StorageCapability> caps = EnumSet.noneOf(StorageCapability.class);
        for (StorageCapability capability : capabilities) {
            if (capability == null) {
                throw new IllegalArgumentException("capabilities must not contain null");
            }
            caps.add(capability);
        }
        capabilities = Collections.unmodifiableSet(caps);
        if (reasonCode != null && reasonCode.isEmpty()) {
            throw new IllegalArgumentException("reasonCode must be null or non-empty");
        }
        if (messageKey != null && messageKey.isEmpty()) {
            throw new IllegalArgumentException("messageKey must be null or non-empty");
        }
        if (observedAtTick < 0L || worldRevision < 0L) {
            throw new IllegalArgumentException("ticks/revisions must be >= 0");
        }
    }

    public String providerId() {
        return ref.providerId();
    }

    public StorageCatalogEntry withProviderRegistered(boolean registered) {
        return new StorageCatalogEntry(ref, id, category, anchor, blocks, source, confidence, accessMode,
                capabilities, registered, networkKnown, reasonCode, messageKey, observedAtTick, worldRevision);
    }
}
