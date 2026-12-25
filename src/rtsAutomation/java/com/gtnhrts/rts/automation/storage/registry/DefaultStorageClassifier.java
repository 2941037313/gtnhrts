package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import com.gtnhrts.rts.automation.world.TileEntityIdentity;
import java.util.Optional;
import java.util.Set;

/** Default read-only classifier over loaded P029 blocks/TE identities and registered descriptors. */
public final class DefaultStorageClassifier {
    private DefaultStorageClassifier() { }

    public static Optional<StorageClassification> classify(BlockView block, TileEntityIdentity tile,
            ProviderDescriptorRegistry descriptors, long tick) {
        if (block == null || !block.loaded() || descriptors == null) return Optional.empty();
        if (tile != null && !tile.pos().equals(block.pos())) tile = null;
        StorageProviderDescriptor descriptor = descriptors.matching(block.blockId(),
                tile == null ? null : tile.typeId()).stream().findFirst().orElse(null);
        if (descriptor != null) {
            Source source = sourceFor(descriptor.category());
            boolean networkUnknown = (descriptor.networkScoped() || descriptor.requiresNetworkIdentity());
            if (networkUnknown) {
                return Optional.of(new StorageClassification(descriptor.category(), descriptor.providerId(),
                        source, Confidence.UNKNOWN, StorageAccessMode.READ_ONLY,
                        descriptor.capabilities(), null, "RTS-RES-013"));
            }
            return Optional.of(new StorageClassification(descriptor.category(), descriptor.providerId(),
                    source, Confidence.OBSERVED, descriptor.maxAccess(), descriptor.capabilities(),
                    null, null));
        }
        if (tile != null && tile.inventoryLike()) {
            return Optional.of(new StorageClassification(StorageCategory.UNKNOWN, "unknown",
                    Source.INFERRED, Confidence.UNKNOWN, StorageAccessMode.READ_ONLY,
                    Set.of(StorageCapability.READ), null, "RTS-RES-003"));
        }
        return Optional.empty();
    }

    private static Source sourceFor(StorageCategory category) {
        return switch (category) {
            case PLAYER_INVENTORY -> Source.PLAYER_INVENTORY;
            case MACHINE -> Source.MACHINE;
            case TANK -> Source.MACHINE;
            case AE2_TERMINAL -> Source.AE2_TERMINAL;
            case LP_REQUEST_TABLE -> Source.LP_REQUEST_TABLE;
            case CONTAINER -> Source.CONTAINER;
            case UNKNOWN -> Source.INFERRED;
        };
    }
}
