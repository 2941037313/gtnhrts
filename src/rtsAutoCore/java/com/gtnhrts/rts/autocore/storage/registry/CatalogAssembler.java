package com.gtnhrts.rts.autocore.storage.registry;

import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Pure deterministic assembler: filter, validate identity, merge safe halves, cap and annotate. */
public final class CatalogAssembler {

    public static final String RESOURCE_DENIED = "RTS-RES-003";
    public static final String NETWORK_UNKNOWN = "RTS-RES-013";
    public static final String PARTIAL = "RTS-INT-007";
    public static final String DESCRIPTOR_CONFLICT = "RTS-MOD-010";

    public static String messageKey(String code) {
        if (code == null) {
            return "rts.core.storage.denied";
        }
        return switch (code) {
            case RESOURCE_DENIED -> "rts.core.storage.denied";
            case NETWORK_UNKNOWN -> "rts.core.storage.networkUnknown";
            case PARTIAL -> "rts.core.storage.partialCoverage";
            case DESCRIPTOR_CONFLICT -> "rts.core.storage.descriptorConflict";
            default -> "rts.core.storage." + code;
        };
    }

    private static final Comparator<BlockPos> POSITION = Comparator.comparingInt(BlockPos::x)
            .thenComparingInt(BlockPos::y).thenComparingInt(BlockPos::z);
    private static final Comparator<StorageCandidate> CANDIDATE = Comparator
            .comparing(StorageCandidate::anchor, POSITION)
            .thenComparing(StorageCandidate::providerId)
            .thenComparing(value -> value.networkKey() == null ? "" : value.networkKey())
            .thenComparing(value -> value.blocks().stream().min(POSITION).orElseThrow(), POSITION);

    public static StorageCatalog assemble(
            String scopeKey,
            int dimension,
            long worldRevision,
            long observedAtTick,
            long catalogRevision,
            List<StorageCandidate> candidates,
            CatalogPolicy policy,
            ProviderDescriptorRegistry descriptors,
            boolean partialCoverage) {
        if (scopeKey == null || scopeKey.trim().isEmpty()) {
            throw new IllegalArgumentException("scopeKey must not be blank");
        }
        if (worldRevision < 0L || observedAtTick < 0L || catalogRevision < 0L) {
            throw new IllegalArgumentException("revision/ticks must be >= 0");
        }
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(descriptors, "descriptors");
        List<StorageCandidate> ordered = new ArrayList<>();
        for (StorageCandidate candidate : candidates) {
            if (candidate == null) {
                throw new IllegalArgumentException("candidates must not contain null");
            }
            ordered.add(candidate);
        }
        ordered.sort(CANDIDATE);
        Map<StorageId, Aggregate> merged = new LinkedHashMap<>();
        LinkedHashSet<String> diagnostics = new LinkedHashSet<>();
        if (partialCoverage) {
            diagnostics.add(PARTIAL);
        }
        for (StorageCandidate candidate : ordered) {
            if (policy.denyProviderIds().contains(candidate.providerId())) {
                continue;
            }
            if (!policy.allowedCategories().contains(candidate.category())) {
                continue;
            }
            if (candidate.category() == StorageCategory.UNKNOWN
                    && policy.unknownAccess() == UnknownStorageAccess.EXCLUDE) {
                continue;
            }
            StorageCatalogEntry entry = buildEntry(scopeKey, dimension, worldRevision, observedAtTick,
                    candidate, descriptors);
            Aggregate existing = merged.get(entry.id());
            if (existing == null) {
                merged.put(entry.id(), new Aggregate(entry));
                if (entry.reasonCode() != null) {
                    diagnostics.add(entry.reasonCode());
                }
                continue;
            }
            StorageCatalogEntry mergedEntry = existing.merge(entry);
            if (mergedEntry == null) {
                diagnostics.add(DESCRIPTOR_CONFLICT);
            }
        }
        List<StorageCatalogEntry> entries = new ArrayList<>();
        for (Aggregate aggregate : merged.values()) {
            entries.add(aggregate.entry);
        }
        boolean truncated = entries.size() > policy.maxEntries();
        if (truncated) {
            entries = new ArrayList<>(entries.subList(0, policy.maxEntries()));
            diagnostics.add(PARTIAL);
        }
        return new StorageCatalog(scopeKey, dimension, worldRevision, observedAtTick, catalogRevision,
                entries, new ArrayList<>(diagnostics), truncated, partialCoverage);
    }

    private static StorageCatalogEntry buildEntry(
            String scopeKey,
            int dimension,
            long worldRevision,
            long observedAtTick,
            StorageCandidate candidate,
            ProviderDescriptorRegistry descriptors) {
        Optional<StorageProviderDescriptor> found = descriptors.find(candidate.providerId());
        StorageProviderDescriptor descriptor = found.orElse(null);
        boolean providerRegistered = descriptor != null;
        boolean networkRequired = descriptor != null
                ? descriptor.networkScoped() || descriptor.requiresNetworkIdentity()
                : candidate.category() == StorageCategory.AE2_TERMINAL
                        || candidate.category() == StorageCategory.LP_REQUEST_TABLE;
        boolean networkKnown = !networkRequired || candidate.networkKey() != null;
        StorageAccessMode access = candidate.accessMode();
        Confidence confidence = candidate.confidence();
        EnumSet<StorageCapability> capabilities = EnumSet.noneOf(StorageCapability.class);
        capabilities.addAll(candidate.capabilities());
        String reason = candidate.reasonCode();
        String message = null;
        if (!providerRegistered) {
            access = StorageAccessMode.READ_ONLY;
            capabilities.retainAll(EnumSet.of(StorageCapability.READ));
            reason = RESOURCE_DENIED;
            message = "rts.core.storage.unregistered";
        } else {
            access = access.min(descriptor.maxAccess());
            capabilities.retainAll(descriptor.capabilities());
            if (descriptor.category() != candidate.category() && candidate.category() != StorageCategory.UNKNOWN) {
                access = StorageAccessMode.READ_ONLY;
                reason = RESOURCE_DENIED;
                message = "rts.core.storage.categoryMismatch";
            }
        }
        if (candidate.category() == StorageCategory.UNKNOWN) {
            access = StorageAccessMode.READ_ONLY;
            if (reason == null) {
                reason = RESOURCE_DENIED;
                message = "rts.core.storage.unknown";
            }
        }
        if (networkRequired && !networkKnown) {
            access = StorageAccessMode.READ_ONLY;
            confidence = Confidence.UNKNOWN;
            if (providerRegistered) {
                reason = NETWORK_UNKNOWN;
                message = "rts.core.storage.networkUnknown";
            }
        }
        if (!providerRegistered && networkRequired && !networkKnown) {
            reason = NETWORK_UNKNOWN;
            message = "rts.core.storage.networkUnknown";
        }
        StorageId id = identity(scopeKey, dimension, candidate, descriptor);
        if (id == null) {
            id = StorageIdCodec.forBlock(scopeKey, dimension, candidate);
        }
        return new StorageCatalogEntry(new StorageRef(id, candidate.providerId()), id, candidate.category(),
                candidate.anchor(), candidate.blocks(), candidate.source(), confidence, access,
                capabilities, providerRegistered, networkKnown, reason, message,
                Math.max(candidate.observedAtTick(), observedAtTick), worldRevision);
    }

    private static StorageId identity(String scopeKey, int dimension, StorageCandidate candidate,
            StorageProviderDescriptor descriptor) {
        String providerId = candidate.providerId();
        String networkKey = candidate.networkKey();
        if ("player.inventory".equals(providerId) && networkKey != null) {
            try {
                return StorageIdCodec.forPlayerInventory(scopeKey, dimension, UUID.fromString(networkKey));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        boolean network = descriptor != null && descriptor.networkScoped()
                || candidate.category() == StorageCategory.AE2_TERMINAL
                || candidate.category() == StorageCategory.LP_REQUEST_TABLE;
        if (network && networkKey != null) {
            return StorageIdCodec.forNetwork(scopeKey, dimension, candidate.anchor(), providerId, networkKey);
        }
        return StorageIdCodec.forBlock(scopeKey, dimension, candidate);
    }

    private static final class Aggregate {
        private StorageCatalogEntry entry;

        private Aggregate(StorageCatalogEntry entry) {
            this.entry = entry;
        }

        private StorageCatalogEntry merge(StorageCatalogEntry incoming) {
            if (!entry.providerId().equals(incoming.providerId()) || entry.category() != incoming.category()) {
                return null;
            }
            if (!safeToMerge(entry.blocks(), incoming.blocks())) {
                return null;
            }
            LinkedHashSet<BlockPos> blocks = new LinkedHashSet<>(entry.blocks());
            blocks.addAll(incoming.blocks());
            List<BlockPos> list = new ArrayList<>(blocks);
            list.sort(POSITION);
            BlockPos anchor = list.get(0);
            EnumSet<StorageCapability> caps = EnumSet.copyOf(entry.capabilities());
            caps.retainAll(incoming.capabilities());
            StorageAccessMode access = entry.accessMode().min(incoming.accessMode());
            Confidence confidence = lower(entry.confidence(), incoming.confidence());
            String reason = entry.reasonCode() != null ? entry.reasonCode() : incoming.reasonCode();
            if (entry.reasonCode() != null && incoming.reasonCode() != null
                    && !entry.reasonCode().equals(incoming.reasonCode())) {
                reason = DENIED_PRIORITY(entry.reasonCode(), incoming.reasonCode());
            }
            String message = entry.messageKey() != null ? entry.messageKey() : incoming.messageKey();
            long observed = Math.max(entry.observedAtTick(), incoming.observedAtTick());
            boolean registered = entry.providerRegistered() && incoming.providerRegistered();
            boolean network = entry.networkKnown() && incoming.networkKnown();
            this.entry = new StorageCatalogEntry(entry.ref(), entry.id(), entry.category(), anchor, list,
                    entry.source(), confidence, access, caps, registered, network, reason, message,
                    observed, entry.worldRevision());
            return this.entry;
        }

        private static boolean safeToMerge(List<BlockPos> left, List<BlockPos> right) {
            for (BlockPos a : left) {
                for (BlockPos b : right) {
                    if (a.equals(b) || distanceManhattan(a, b) == 1) {
                        return true;
                    }
                }
            }
            return false;
        }

        private static int distanceManhattan(BlockPos a, BlockPos b) {
            long dx = (long) a.x() - b.x();
            long dy = (long) a.y() - b.y();
            long dz = (long) a.z() - b.z();
            long sum = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
            return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
        }

        private static Confidence lower(Confidence a, Confidence b) {
            return confidenceRank(a) <= confidenceRank(b) ? a : b;
        }

        private static int confidenceRank(Confidence confidence) {
            return switch (confidence) {
                case UNKNOWN -> 0;
                case ESTIMATED -> 1;
                case OBSERVED -> 2;
                case CONFIRMED -> 3;
            };
        }

        private static String DENIED_PRIORITY(String first, String second) {
            if (NETWORK_UNKNOWN.equals(first) || NETWORK_UNKNOWN.equals(second)) {
                return NETWORK_UNKNOWN;
            }
            return RESOURCE_DENIED;
        }
    }
}
