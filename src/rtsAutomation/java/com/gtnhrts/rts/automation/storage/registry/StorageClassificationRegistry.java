package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.automation.world.TileEntityIdentity;
import java.util.Objects;
import java.util.Optional;

/** Thin classification seam so discovery callers can share one descriptor registry. */
public final class StorageClassificationRegistry {
    private final ProviderDescriptorRegistry descriptors;
    public StorageClassificationRegistry(ProviderDescriptorRegistry descriptors) {
        this.descriptors = Objects.requireNonNull(descriptors, "descriptors");
    }
    public ProviderDescriptorRegistry descriptors() { return descriptors; }
    public Optional<StorageClassification> classify(BlockView block, TileEntityIdentity tile, long tick) {
        return DefaultStorageClassifier.classify(block, tile, descriptors, tick);
    }
    public Optional<StorageClassification> classify(BlockView block, TileEntityIdentity tile,
            ProviderDescriptorRegistry supplied, long tick) {
        return DefaultStorageClassifier.classify(block, tile,
                supplied == null ? descriptors : supplied, tick);
    }
}
