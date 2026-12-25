package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageProvider;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.api.storage.StorageService;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.autocore.item.ResourceKeyValidator;
import com.gtnhrts.rts.autocore.storage.registry.CatalogAssembler;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessDecision;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessEvaluator;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessVeto;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalogEntry;
import com.gtnhrts.rts.autocore.storage.registry.StorageIntent;
import com.gtnhrts.rts.autocore.storage.registry.StorageProviderDescriptor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Session-scoped StorageService over registered providers; never treats cached previews as evidence. */
public final class StorageRegistry implements StorageService {
    private static final String MODULE_ID = "automation.storage.registry";
    private static final String SESSION = "storage-registry";
    private final WorldQuery world;
    private final ProviderDescriptorRegistry descriptors;
    private final DiagnosticSink diagnostics;
    private final Map<String, StorageProvider> providers = new LinkedHashMap<>();
    private final List<StorageAccessVeto> vetoes = new ArrayList<>();
    private final Map<StorageId, StorageSnapshot> snapshots = new LinkedHashMap<>();
    private StorageCatalog catalog;
    private long catalogRevision;
    private long clockTick;

    public StorageRegistry(WorldQuery world, DiagnosticSink diagnostics) {
        this(world, new ProviderDescriptorRegistry(), diagnostics);
    }

    public StorageRegistry(WorldQuery world, ProviderDescriptorRegistry descriptors,
            DiagnosticSink diagnostics) {
        this.world = Objects.requireNonNull(world, "world");
        this.descriptors = Objects.requireNonNull(descriptors, "descriptors");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public ProviderDescriptorRegistry descriptors() { return descriptors; }

    public boolean registerProvider(StorageProvider provider, StorageProviderDescriptor descriptor,
            String ownerModule) {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(descriptor, "descriptor");
        if (ownerModule == null || ownerModule.isBlank()) {
            emit("RTS-MOD-010");
            return false;
        }
        if (!provider.providerId().equals(descriptor.providerId()) || providers.containsKey(provider.providerId())) {
            emit("RTS-MOD-010");
            return false;
        }
        if (!descriptors.register(descriptor, ownerModule)) {
            return false;
        }
        providers.put(provider.providerId(), provider);
        refreshProviderRegistration();
        return true;
    }

    public boolean unregisterProvider(String providerId) {
        if (providerId == null) return false;
        StorageProvider removedProvider = providers.remove(providerId);
        boolean removedDescriptor = descriptors.unregister(providerId);
        if (removedProvider != null || removedDescriptor) {
            refreshProviderRegistration();
        }
        return removedProvider != null || removedDescriptor;
    }

    private void refreshProviderRegistration() {
        if (catalog == null) return;
        boolean changed = false;
        List<StorageCatalogEntry> updated = new ArrayList<>();
        for (StorageCatalogEntry entry : catalog.entries()) {
            boolean registered = false;
            StorageProvider candidateProvider = providers.get(entry.providerId());
            if (candidateProvider != null && descriptors.find(entry.providerId()).isPresent()) {
                try {
                    registered = candidateProvider.supports(entry.ref());
                } catch (RuntimeException failure) {
                    registered = false;
                }
            }
            if (registered == entry.providerRegistered()) {
                updated.add(entry);
                continue;
            }
            changed = true;
            if (registered) {
                updated.add(entry.withProviderRegistered(true));
            } else {
                updated.add(new StorageCatalogEntry(entry.ref(), entry.id(), entry.category(),
                        entry.anchor(), entry.blocks(), entry.source(), entry.confidence(),
                        StorageAccessMode.READ_ONLY, Set.of(), false, entry.networkKnown(),
                        "RTS-RES-003", "rts.core.storage.unregistered",
                        entry.observedAtTick(), entry.worldRevision()));
            }
        }
        if (changed) {
            catalog = new StorageCatalog(catalog.scopeKey(), catalog.dimension(), catalog.worldRevision(),
                    catalog.observedAtTick(), catalog.revision(), updated, catalog.diagnosticCodes(),
                    catalog.truncated(), catalog.partialCoverage());
        }
    }

    public boolean apply(DiscoveryResult result) {
        Objects.requireNonNull(result, "result");
        StorageCatalog incoming = result.catalog();
        long current;
        try {
            current = world.revision();
        } catch (RuntimeException failure) {
            emit("RTS-RES-003");
            return false;
        }
        if (incoming.worldRevision() < current
                || (catalog != null && incoming.worldRevision() < catalog.worldRevision())) {
            emit("RTS-RES-003");
            return false;
        }
        if (catalog == null || incoming.worldRevision() > catalog.worldRevision()
                || !incoming.scopeKey().equals(catalog.scopeKey())
                || incoming.dimension() != catalog.dimension()) {
            snapshots.clear();
        }
        catalogRevision++;
        java.util.LinkedHashSet<String> allCodes = new java.util.LinkedHashSet<>(incoming.diagnosticCodes());
        allCodes.addAll(result.diagnostics());
        catalog = new StorageCatalog(incoming.scopeKey(), incoming.dimension(), incoming.worldRevision(),
                incoming.observedAtTick(), catalogRevision, incoming.entries(), List.copyOf(allCodes),
                incoming.truncated(), incoming.partialCoverage());
        refreshProviderRegistration();
        clockTick = Math.max(clockTick, incoming.observedAtTick());
        for (String code : result.diagnostics()) emit(code);
        return true;
    }

    public Optional<StorageCatalog> catalog() { return Optional.ofNullable(catalog); }

    @Override
    public List<StorageRef> knownStorages() {
        if (catalog == null) return List.of();
        long current;
        try {
            current = world.revision();
        } catch (RuntimeException failure) {
            emit("RTS-RES-003");
            return List.of();
        }
        if (catalog.worldRevision() != current) {
            emit("RTS-RES-003");
            return List.of();
        }
        List<StorageRef> refs = new ArrayList<>();
        for (StorageCatalogEntry entry : catalog.entries()) refs.add(entry.ref());
        return List.copyOf(refs);
    }

    @Override
    public Optional<StorageSnapshot> cached(StorageId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(snapshots.get(id));
    }

    @Override
    public StorageProvider providerFor(StorageId id) {
        StorageCatalogEntry entry = catalog == null || id == null ? null : catalog.find(id).orElse(null);
        if (entry == null || !entry.providerRegistered()) throw unknownProvider(id);
        StorageProvider provider = providers.get(entry.ref().providerId());
        if (provider == null || descriptors.find(entry.ref().providerId()).isEmpty()) throw unknownProvider(id);
        try {
            if (!provider.supports(entry.ref())) throw unknownProvider(id);
        } catch (StorageRegistryException unsupported) {
            throw unsupported;
        } catch (RuntimeException failure) {
            throw unknownProvider(id);
        }
        return provider;
    }

    @Override
    public StorageSnapshot snapshot(StorageRef ref) {
        return snapshot(ref, clockTick);
    }

    public StorageSnapshot snapshot(StorageRef ref, long tick) {
        if (ref == null) throw new IllegalArgumentException("ref must not be null");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        clockTick = Math.max(clockTick, tick);
        StorageCatalogEntry known = catalog == null ? null : catalog.find(ref.id()).orElse(null);
        if (known == null || !known.providerId().equals(ref.providerId()) || !known.providerRegistered()) {
            emit("RTS-RES-003");
            return unknownSnapshot(ref, "RTS-RES-003");
        }
        StorageProvider provider = providers.get(ref.providerId());
        StorageProviderDescriptor descriptor = descriptors.find(ref.providerId()).orElse(null);
        if (provider == null || descriptor == null || !provider.supports(ref)) {
            StorageSnapshot unknown = unknownSnapshot(ref, "RTS-RES-003");
            emit("RTS-RES-003");
            return unknown;
        }
        StorageSnapshot observed;
        try {
            observed = provider.read(ref, tick);
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            StorageSnapshot unknown = unknownSnapshot(ref, "RTS-RES-003");
            emit("RTS-RES-003");
            return unknown;
        }
        if (!validSnapshot(ref, observed)) {
            StorageSnapshot unknown = unknownSnapshot(ref, "RTS-RES-003");
            emit("RTS-RES-003");
            return unknown;
        }
        if (observed.confidence() == Confidence.CONFIRMED || observed.confidence() == Confidence.OBSERVED) {
            StorageSnapshot prior = snapshots.get(observed.id());
            if (prior == null || observed.observedAt() >= prior.observedAt()) snapshots.put(observed.id(), observed);
        }
        return observed;
    }

    public StorageAccessDecision authorize(StorageRef ref, StorageIntent intent, long tick) {
        if (ref == null || intent == null || tick < 0L) {
            return StorageAccessDecision.deny("RTS-RES-003", "rts.automation.storage.registry.denied");
        }
        clockTick = Math.max(clockTick, tick);
        StorageProviderDescriptor descriptor = descriptors.find(ref.providerId()).orElse(null);
        boolean fresh = false;
        if (catalog != null) {
            try { fresh = catalog.worldRevision() == world.revision(); }
            catch (RuntimeException failure) { fresh = false; }
        }
        StorageAccessDecision decision;
        if (!fresh) {
            if (intent == StorageIntent.READ && descriptor != null
                    && providers.containsKey(ref.providerId())
                    && descriptor.maxAccess() != StorageAccessMode.DENIED
                    && descriptor.capabilities().contains(com.gtnhrts.rts.autocore.storage.registry.StorageCapability.READ)) {
                decision = StorageAccessDecision.allow(StorageAccessMode.READ_ONLY, "", "");
            } else {
                decision = StorageAccessDecision.deny(StorageAccessMode.DENIED, "RTS-RES-003", "rts.core.storage.stale");
            }
        } else {
            StorageCatalogEntry entry = catalog.find(ref.id()).orElse(null);
            if (entry == null || !entry.ref().providerId().equals(ref.providerId())) {
                decision = StorageAccessDecision.deny(StorageAccessMode.DENIED, "RTS-RES-003", "rts.core.storage.unknown");
            } else {
                decision = new StorageAccessEvaluator(diagnostics).evaluate(entry, intent, descriptors, List.copyOf(vetoes), tick);
            }
        }
        if (!decision.allowed()) emit(decision.reasonCode());
        return decision;
    }

    public void registerVeto(StorageAccessVeto veto) {
        vetoes.add(Objects.requireNonNull(veto, "veto"));
    }

    public void clearVetoes() { vetoes.clear(); }

    public List<StorageAccessVeto> vetoes() { return List.copyOf(vetoes); }

    private boolean validSnapshot(StorageRef ref, StorageSnapshot snapshot) {
        if (snapshot == null || !snapshot.id().equals(ref.id())) return false;
        Set<SlotRef> seenSlots = new LinkedHashSet<>();
        for (StorageEntry entry : snapshot.entries()) {
            if (entry == null || entry.amount() < 0) return false;
            if (entry.unit() != entry.key().unit()) return false;
            if (!entry.slot().storageId().equals(ref.id())) return false;
            if (!seenSlots.add(entry.slot())) return false;
            if (ResourceKeyValidator.problem(entry.key()).isPresent()) return false;
        }
        return true;
    }

    private StorageSnapshot unknownSnapshot(StorageRef ref, String code) {
        return new StorageSnapshot(ref.id(), clockTick, 0L, Source.DIRECT, Confidence.UNKNOWN,
                List.of(), List.of(code));
    }

    private StorageRegistryException unknownProvider(StorageId id) {
        return new StorageRegistryException("RTS-RES-003", "rts.automation.storage.registry.providerMissing",
                Map.of("storageId", id == null ? "unknown" : id.value()));
    }

    private void emit(String code) {
        if (code == null || code.isEmpty()) return;
        try {
            diagnostics.emit(new com.gtnhrts.rts.api.diag.DiagnosticEvent(0L, 0L, MODULE_ID, code,
                    com.gtnhrts.rts.api.diag.Severity.WARN, "storage-registry", SESSION,
                    Map.of("code", code), null, null));
        } catch (RuntimeException ignored) { }
    }
}
