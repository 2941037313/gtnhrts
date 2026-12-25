package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public record StorageClassification(
        StorageCategory category,
        String providerId,
        Source source,
        Confidence confidence,
        StorageAccessMode accessMode,
        Set<StorageCapability> capabilities,
        String networkKey,
        String reasonCode) {
    public StorageClassification {
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(providerId, "providerId");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(accessMode, "accessMode");
        Objects.requireNonNull(capabilities, "capabilities");
        LinkedHashSet<StorageCapability> caps = new LinkedHashSet<>();
        for (StorageCapability cap : capabilities) {
            if (cap == null) throw new NullPointerException("capability");
            caps.add(cap);
        }
        capabilities = Collections.unmodifiableSet(caps);
        if (networkKey != null && networkKey.isBlank()) throw new IllegalArgumentException("networkKey blank");
        if (reasonCode != null && reasonCode.isBlank()) throw new IllegalArgumentException("reasonCode blank");
    }
}
