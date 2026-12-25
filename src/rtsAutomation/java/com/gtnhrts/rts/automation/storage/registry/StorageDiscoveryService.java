package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.storage.registry.CatalogAssembler;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.ProviderDescriptorRegistry;
import com.gtnhrts.rts.autocore.storage.registry.StorageAccessMode;
import com.gtnhrts.rts.autocore.storage.registry.StorageCandidate;
import com.gtnhrts.rts.autocore.storage.registry.StorageCapability;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.autocore.storage.registry.StorageCategory;
import com.gtnhrts.rts.automation.world.TileEntityIdentity;
import com.gtnhrts.rts.automation.world.WorldTileEntityQuery;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** Read-only discovery over P029 snapshots/TE identities; never opens containers or forces chunks. */
public final class StorageDiscoveryService {
    private static final String SESSION = "storage-discovery";
    private static final Comparator<BlockPos> POS_ORDER = Comparator.comparingInt(BlockPos::x)
            .thenComparingInt(BlockPos::y).thenComparingInt(BlockPos::z);
    private final WorldQuery world;
    private final WorldTileEntityQuery tileQuery;
    private final Function<ViewScope, String> scopeKeys;
    private final DiagnosticSink diagnostics;
    private final ProviderDescriptorRegistry descriptors;

    public StorageDiscoveryService(WorldQuery world, WorldTileEntityQuery tileQuery,
            DiagnosticSink diagnostics) {
        this(world, tileQuery, StorageDiscoveryService::defaultScopeKey, diagnostics,
                new ProviderDescriptorRegistry());
    }

    public StorageDiscoveryService(WorldQuery world, WorldTileEntityQuery tileQuery, String scopeKey,
            DiagnosticSink diagnostics) {
        this(world, tileQuery, scope -> scopeKey, diagnostics, new ProviderDescriptorRegistry());
        if (scopeKey == null || scopeKey.isBlank()) throw new IllegalArgumentException("scopeKey must not be blank");
    }

    public StorageDiscoveryService(WorldQuery world, WorldTileEntityQuery tileQuery,
            Function<ViewScope, String> scopeKeys, DiagnosticSink diagnostics,
            ProviderDescriptorRegistry descriptors) {
        this.world = Objects.requireNonNull(world, "world");
        this.tileQuery = Objects.requireNonNull(tileQuery, "tileQuery");
        this.scopeKeys = Objects.requireNonNull(scopeKeys, "scopeKeys");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.descriptors = Objects.requireNonNull(descriptors, "descriptors");
    }

    public DiscoveryResult discover(ViewScope scope, CatalogPolicy policy, long tick) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(policy, "policy");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        String scopeKey = scopeKeys.apply(scope);
        if (scopeKey == null || scopeKey.isBlank()) throw new IllegalArgumentException("scopeKey must not be blank");
        ViewScope queryScope = new ViewScope(scope.dimension(), scope.center(),
                Math.min(scope.radius(), policy.scanRadius()));
        WorldSnapshot snapshot;
        try {
            snapshot = world.snapshot(queryScope);
        } catch (RuntimeException failure) {
            snapshot = null;
        }
        if (snapshot == null) {
            StorageCatalog catalog = CatalogAssembler.assemble(scopeKey, scope.dimension(), 0L, tick, 0L,
                    List.of(), policy, descriptors, true);
            return finish(catalog);
        }
        if (snapshot.dimension() != scope.dimension()) {
            StorageCatalog catalog = CatalogAssembler.assemble(scopeKey, scope.dimension(), snapshot.revision(),
                    tick, 0L, List.of(), policy, descriptors, true);
            return finish(catalog);
        }
        List<String> discoveryErrors = new ArrayList<>();
        boolean partial = snapshot.observation().confidence() != com.gtnhrts.rts.api.world.Confidence.CONFIRMED
                && snapshot.observation().confidence() != com.gtnhrts.rts.api.world.Confidence.OBSERVED;
        if (partial) discoveryErrors.add("RTS-INT-007");
        List<TileEntityIdentity> tiles;
        try {
            tiles = tileQuery.tilesIn(queryScope, tick);
            if (tiles == null) tiles = List.of();
        } catch (RuntimeException failure) {
            tiles = List.of();
            partial = true;
            discoveryErrors.add("RTS-INT-007");
            discoveryErrors.add("RTS-RES-003");
        }
        Map<BlockPos, TileEntityIdentity> tileByPos = new LinkedHashMap<>();
        for (TileEntityIdentity tile : tiles) if (tile != null) tileByPos.put(tile.pos(), tile);
        List<BlockView> loaded = new ArrayList<>();
        for (BlockView block : snapshot.blocks()) {
            if (block == null) continue;
            if (!block.loaded()) {
                partial = true;
                continue;
            }
            loaded.add(block);
        }
        loaded.sort(Comparator.comparing(BlockView::pos, POS_ORDER));
        Map<BlockPos, StorageClassification> classified = new LinkedHashMap<>();
        for (BlockView block : loaded) {
            java.util.Optional<StorageClassification> classification = DefaultStorageClassifier.classify(block,
                    tileByPos.get(block.pos()), descriptors, tick);
            if (classification != null && classification.isPresent()) {
                classified.put(block.pos(), classification.get());
            }
        }
        List<StorageCandidate> candidates = new ArrayList<>();
        Set<BlockPos> visited = new LinkedHashSet<>();
        long observedAt = snapshot.observation().observedAtTick();
        for (BlockView block : loaded) {
            BlockPos pos = block.pos();
            if (visited.contains(pos)) continue;
            StorageClassification classification = classified.get(pos);
            if (classification == null) continue;
            visited.add(pos);
            List<BlockPos> memberPositions = new ArrayList<>();
            memberPositions.add(pos);
            if (classification.category() == StorageCategory.CONTAINER) {
                BlockView partner = adjacentDoublePartner(block, loaded, visited, classified, classification);
                if (partner != null) {
                    memberPositions.add(partner.pos());
                    visited.add(partner.pos());
                }
            }
            memberPositions.sort(POS_ORDER);
            candidates.add(new StorageCandidate(memberPositions.get(0), memberPositions,
                    classification.category(), classification.providerId(), classification.source(),
                    classification.confidence(), classification.accessMode(), classification.capabilities(),
                    classification.networkKey(), classification.reasonCode(), observedAt));
        }
        if (policy.includePlayerInventory() && snapshot.player() != null) {
            BlockPos anchor = snapshot.player().feet().pos();
            String playerKey = java.util.UUID.nameUUIDFromBytes(
                    ("gtnhrts-r2/player-inventory/v1:" + scopeKey).getBytes(StandardCharsets.UTF_8)).toString();
            candidates.add(new StorageCandidate(anchor, List.of(anchor), StorageCategory.PLAYER_INVENTORY,
                    "player.inventory", Source.PLAYER_INVENTORY, Confidence.OBSERVED,
                    StorageAccessMode.READ_WRITE,
                    java.util.Collections.unmodifiableSet(EnumSet.of(StorageCapability.READ,
                            StorageCapability.WITHDRAW, StorageCapability.DEPOSIT,
                            StorageCapability.PLAYER_SLOTS)),
                    playerKey, null, observedAt));
        }
        candidates.sort(Comparator.comparing(StorageCandidate::anchor, POS_ORDER)
                .thenComparing(StorageCandidate::providerId)
                .thenComparing(c -> c.blocks().toString()));
        if (candidates.size() > policy.maxCandidates()) {
            candidates = new ArrayList<>(candidates.subList(0, policy.maxCandidates()));
            partial = true;
            discoveryErrors.add("RTS-INT-007");
        }
        StorageCatalog catalog = CatalogAssembler.assemble(scopeKey, scope.dimension(), snapshot.revision(),
                observedAt, 0L, candidates, policy, descriptors, partial);
        if (!discoveryErrors.isEmpty()) {
            LinkedHashSet<String> codes = new LinkedHashSet<>(discoveryErrors);
            codes.addAll(catalog.diagnosticCodes());
            catalog = new StorageCatalog(catalog.scopeKey(), catalog.dimension(), catalog.worldRevision(),
                    catalog.observedAtTick(), catalog.revision(), catalog.entries(), List.copyOf(codes),
                    catalog.truncated(), catalog.partialCoverage());
        }
        return finish(catalog);
    }

    private static BlockView adjacentDoublePartner(BlockView block, List<BlockView> loaded,
            Set<BlockPos> visited, Map<BlockPos, StorageClassification> classified,
            StorageClassification classification) {
        BlockPos p = block.pos();
        List<BlockPos> neighbors = List.of(new BlockPos(p.x() + 1, p.y(), p.z()),
                new BlockPos(p.x() - 1, p.y(), p.z()),
                new BlockPos(p.x(), p.y(), p.z() + 1),
                new BlockPos(p.x(), p.y(), p.z() - 1));
        for (BlockView candidate : loaded) {
            if (candidate == block || visited.contains(candidate.pos())) continue;
            if (!neighbors.contains(candidate.pos())) continue;
            if (!candidate.blockId().equals(block.blockId())) continue;
            StorageClassification other = classified.get(candidate.pos());
            if (other != null && other.providerId().equals(classification.providerId())
                    && other.category() == classification.category()) return candidate;
        }
        return null;
    }

    private DiscoveryResult finish(StorageCatalog catalog) {
        LinkedHashSet<String> diagnosticsAll = new LinkedHashSet<>(catalog.diagnosticCodes());
        StorageDiscoveryDiagnostics.emitAll(diagnostics, SESSION, List.copyOf(diagnosticsAll));
        return new DiscoveryResult(catalog, List.copyOf(diagnosticsAll));
    }

    private static String defaultScopeKey(ViewScope scope) {
        String text = "gtnhrts-r2/discovery-scope/v1\n" + scope.dimension() + "\n"
                + scope.center().dimension() + "\n" + scope.center().pos().x() + "\n"
                + scope.center().pos().y() + "\n" + scope.center().pos().z() + "\n" + scope.radius();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            final char[] digits = "0123456789abcdef".toCharArray();
            StringBuilder out = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                int value = digest[i] & 0xff;
                out.append(digits[value >>> 4]).append(digits[value & 0x0f]);
            }
            return "view:" + out;
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 unavailable", missing);
        }
    }
}
