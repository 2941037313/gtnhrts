package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** First-registration-wins descriptor registry with canonical block/tile ownership rules. */
public final class ProviderDescriptorRegistry {

    private final DiagnosticSink diagnostics;
    private final Map<String, Registration> descriptors = new LinkedHashMap<>();
    private final Map<String, String> blockOwners = new LinkedHashMap<>();
    private final Map<String, String> tileOwners = new LinkedHashMap<>();

    public ProviderDescriptorRegistry(DiagnosticSink diagnostics) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ProviderDescriptorRegistry() {
        this(event -> { });
    }

    public synchronized boolean register(StorageProviderDescriptor descriptor, String ownerModule) {
        Objects.requireNonNull(descriptor, "descriptor");
        if (ownerModule == null || ownerModule.trim().isEmpty()) {
            reject(descriptor, "invalid-owner", String.valueOf(ownerModule));
            return false;
        }
        String providerId = descriptor.providerId();
        if (descriptors.containsKey(providerId)) {
            reject(descriptor, "duplicate-provider", ownerModule);
            return false;
        }
        for (String blockId : descriptor.blockIds()) {
            if (blockOwners.containsKey(blockId)) {
                reject(descriptor, "block-rule-conflict", ownerModule);
                return false;
            }
        }
        for (String tileType : descriptor.tileTypeIds()) {
            if (tileOwners.containsKey(tileType)) {
                reject(descriptor, "tile-rule-conflict", ownerModule);
                return false;
            }
        }
        descriptors.put(providerId, new Registration(descriptor, ownerModule));
        for (String blockId : descriptor.blockIds()) {
            blockOwners.put(blockId, providerId);
        }
        for (String tileType : descriptor.tileTypeIds()) {
            tileOwners.put(tileType, providerId);
        }
        return true;
    }

    public boolean register(StorageProviderDescriptor descriptor, ModuleId ownerModule) {
        return register(descriptor, Objects.requireNonNull(ownerModule, "ownerModule").value());
    }

    public synchronized boolean unregister(String providerId) {
        if (providerId == null) {
            return false;
        }
        Registration removed = descriptors.remove(providerId);
        if (removed == null) {
            return false;
        }
        blockOwners.entrySet().removeIf(entry -> entry.getValue().equals(providerId));
        tileOwners.entrySet().removeIf(entry -> entry.getValue().equals(providerId));
        return true;
    }

    public synchronized Optional<StorageProviderDescriptor> find(String providerId) {
        Registration registration = providerId == null ? null : descriptors.get(providerId);
        return registration == null ? Optional.empty() : Optional.of(registration.descriptor());
    }

    public synchronized Optional<String> ownerOf(String providerId) {
        Registration registration = providerId == null ? null : descriptors.get(providerId);
        return registration == null ? Optional.empty() : Optional.of(registration.ownerModule());
    }

    public synchronized List<StorageProviderDescriptor> all() {
        List<StorageProviderDescriptor> result = new ArrayList<>();
        for (Registration registration : descriptors.values()) {
            result.add(registration.descriptor());
        }
        result.sort(Comparator.comparing(StorageProviderDescriptor::providerId));
        return List.copyOf(result);
    }

    /** Descriptors whose registered block or tile rule matches, highest priority then id. */
    public synchronized List<StorageProviderDescriptor> matching(String blockId, String tileTypeId) {
        Map<String, StorageProviderDescriptor> matched = new LinkedHashMap<>();
        if (blockId != null) {
            String owner = blockOwners.get(blockId);
            if (owner != null) {
                matched.put(owner, descriptors.get(owner).descriptor());
            }
        }
        if (tileTypeId != null) {
            String owner = tileOwners.get(tileTypeId);
            if (owner != null) {
                matched.put(owner, descriptors.get(owner).descriptor());
            }
        }
        List<StorageProviderDescriptor> result = new ArrayList<>(matched.values());
        result.sort(Comparator.comparingInt(StorageProviderDescriptor::priority).reversed()
                .thenComparing(StorageProviderDescriptor::providerId));
        return List.copyOf(result);
    }

    private void reject(StorageProviderDescriptor descriptor, String reason, String owner) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("provider_id", descriptor.providerId());
        fields.put("owner_module", owner == null ? "" : owner);
        fields.put("reason", reason);
        fields.put("message_key", "rts.core.storage.descriptorRejected");
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.storage.registry", "RTS-MOD-010",
                    Severity.WARN, null, "rts", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }

    private record Registration(StorageProviderDescriptor descriptor, String ownerModule) {
    }
}
