package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintPrivacy;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintValidator;
import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintFormat;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * P093 read-only capture pipeline:
 * normalize bounds -> dimension/limit/loaded gates -> one fixed P029 snapshot revision -> per-cell
 * block identity + whitelisted BE/config/cover/orientation/roles -> anchor -> privacy check ->
 * immutable P006/P079 Blueprint + diagnostic evidence. It never writes worlds/NBT/files/libraries,
 * never reads containers/energy/fluids/networks/players, and never produces a partial blueprint on
 * failure. Preflight/anchor failures yield {@code RTS-BLD-006/007/016/014/001} and no blueprint.
 */
public final class BlueprintCapture {

    private BlueprintCapture() {
    }

    public static CaptureResult capture(CaptureRequest request, WorldSnapshot snapshot,
            BlockEntityCapture.ReadSource source, MachineCatalog catalog) {
        return capture(request, snapshot, source, catalog, BlueprintCaptureSpec.standard());
    }

    public static CaptureResult capture(CaptureRequest request, WorldSnapshot snapshot,
            BlockEntityCapture.ReadSource source, MachineCatalog catalog, BlueprintCaptureSpec baseSpec) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(baseSpec, "baseSpec");
        BlueprintCaptureSpec spec = new BlueprintCaptureSpec(request.limits(), baseSpec.allowedBeFields(),
                baseSpec.forbiddenRoots(), baseSpec.singleBlockRule(), baseSpec.multiblockRule());
        CaptureIssueCollector collector = new CaptureIssueCollector();
        CaptureRequest.Bounds bounds = request.bounds();
        if (snapshot.dimension() != request.dimension()) {
            return failure(snapshot, request, CaptureIssueCollector.CODE_BOUNDS, "dimensionMismatch",
                    collector, new GridPos(0, 0, 0), 0, 0, 0);
        }
        long maxDim = Math.min((long) request.limits().maxDimension(), (long) BlueprintLimits.MAX_DIM);
        long maxCells = Math.min((long) request.limits().maxCells(), (long) BlueprintLimits.MAX_CELLS);
        if (bounds.sizeX() > maxDim || bounds.sizeY() > maxDim || bounds.sizeZ() > maxDim
                || bounds.volume() > maxCells) {
            return failure(snapshot, request, CaptureIssueCollector.CODE_LIMIT, "limitExceeded", collector,
                    new GridPos(0, 0, 0), 0, 0, 0);
        }
        GridPos size = bounds.localSize();
        Map<BlockPos, BlockView> loadedBlocks = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null && block.loaded()) {
                loadedBlocks.putIfAbsent(block.pos(), block);
            }
        }
        int unloaded = 0;
        for (long x = bounds.min().x(); x <= bounds.max().x(); x++) {
            for (long y = bounds.min().y(); y <= bounds.max().y(); y++) {
                for (long z = bounds.min().z(); z <= bounds.max().z(); z++) {
                    if (!loadedBlocks.containsKey(new BlockPos((int) x, (int) y, (int) z))) {
                        unloaded++;
                    }
                }
            }
        }
        if (unloaded > 0) {
            collector.blocker(CaptureIssueCollector.CODE_UNLOADED, null, "unloaded cells");
            return failure(snapshot, request, CaptureIssueCollector.CODE_UNLOADED,
                    "unloadedCells:" + unloaded, collector, size, 0, 0, 0);
        }

        MachineCatalogLookup lookup = new MachineCatalogLookup(catalog);
        Map<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
        Map<GridPos, CaptureAnchorResolver.RoleProbe> roleProbes = new LinkedHashMap<>();
        int missing = 0;
        int privacyDropped = 0;
        boolean catalogRequiresStructure = false;
        for (long x = bounds.min().x(); x <= bounds.max().x(); x++) {
            for (long y = bounds.min().y(); y <= bounds.max().y(); y++) {
                for (long z = bounds.min().z(); z <= bounds.max().z(); z++) {
                    BlockPos world = new BlockPos((int) x, (int) y, (int) z);
                    BlockView block = loadedBlocks.get(world);
                    GridPos local = bounds.local(world);
                    BlockEntityCapture.BlockObservation observation;
                    try {
                        observation = source.read(world, block);
                    } catch (Throwable failure) {
                        if (failure instanceof VirtualMachineError || failure instanceof ThreadDeath) {
                            if (failure instanceof Error error) {
                                throw error;
                            }
                        }
                        return failure(snapshot, request, CaptureIssueCollector.CODE_UNREADABLE,
                                "sourceFailed", collector, size, 0, 0, privacyDropped);
                    }
                    if (observation == null) {
                        return failure(snapshot, request, CaptureIssueCollector.CODE_UNREADABLE,
                                "sourceFailed", collector, size, 0, 0, privacyDropped);
                    }
                    if (!observation.knownBlock()) {
                        missing++;
                        collector.warning(CaptureIssueCollector.CODE_MISSING, local, "unknown block");
                        roleProbes.put(local, CaptureAnchorResolver.RoleProbe.none());
                        cells.put(local, new BlueprintCell(local, block.blockId(), observation.meta(), Map.of(),
                                Map.of(), Map.of(), List.of(StructureRole.ANY)));
                        continue;
                    }
                    BlockEntityCapture.Projection projection = BlockEntityCapture.project(block, observation, spec,
                            local, collector);
                    privacyDropped += projection.privacyFieldsDropped();
                    TreeMap<String, String> props = new TreeMap<>(projection.props());
                    TreeMap<String, String> config = new TreeMap<>(projection.config());
                    TreeMap<String, String> beFields = new TreeMap<>(projection.beFields());
                    boolean machineLike;
                    if (projection.readable()) {
                        roleProbes.put(local, observation.role());
                        MachineConfigCapture.Result machine = MachineConfigCapture.capture(block.blockId(),
                                block.stateKey(), observation, projection.config(), lookup, local, collector);
                        machineLike = machine.machineLike();
                        config = new TreeMap<>(machine.config());
                        if (machine.matched()) {
                            catalogRequiresStructure |= machine.requiresStructure();
                        }
                        CoverCapture.Result covers = CoverCapture.capture(observation.covers(), local, collector);
                        props.putAll(covers.props());
                    } else {
                        MachineCatalogLookup.Result catalogResult = lookup.lookup(block.blockId(), block.stateKey(),
                                observation.typeId());
                        machineLike = !observation.typeId().isEmpty() || catalogResult.matched();
                        roleProbes.put(local, machineLike ? CaptureAnchorResolver.RoleProbe.unreadable()
                                : CaptureAnchorResolver.RoleProbe.none());
                        if (catalogResult.matched()) {
                            catalogRequiresStructure |= catalogResult.entry().orElseThrow().requiresStructure();
                        }
                    }
                    CaptureOrientationResolver.Result orientation = CaptureOrientationResolver.resolve(
                            observation.properties());
                    if (!orientation.problem().isEmpty()) {
                        collector.warning(CaptureIssueCollector.CODE_UNSUPPORTED, local,
                                "orientation " + orientation.problem());
                    } else if (orientation.present()) {
                        props.put("facing", orientation.face().name());
                    } else if (machineLike) {
                        collector.warning(CaptureIssueCollector.CODE_UNSUPPORTED, local, "orientation missing");
                    }
                    // Other allow-listed real block-state properties (axis/half/connections/ae_facing/
                    // output_face, etc.) are captured from the block state, never from raw BE fields.
                    for (Map.Entry<String, String> property : observation.properties().entrySet()) {
                        String key = property.getKey();
                        String value = property.getValue();
                        if (key == null || value == null) {
                            continue;
                        }
                        String normalized = key.trim().toLowerCase(java.util.Locale.ROOT);
                        if (normalized.equals("facing") || normalized.equals("frontfacing")
                                || normalized.equals("upwards_facing")) {
                            continue;
                        }
                        if (com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys.isAllowedProp(normalized)
                                && value.length() <= 128 && value.chars().noneMatch(c -> c < 0x20 || c == 0x7f)) {
                            props.putIfAbsent(normalized, value);
                        }
                    }
                    List<StructureRole> roles;
                    if (!observation.readable()) {
                        roles = List.of();
                    } else {
                        roles = new ArrayList<>(observation.role().roles());
                    }
                    cells.put(local, new BlueprintCell(local, block.blockId(), projection.meta(), props, config,
                            beFields, roles));
                }
            }
        }

        CaptureAnchorResolver.Outcome anchorOutcome = CaptureAnchorResolver.resolve(size, roleProbes,
                catalogRequiresStructure, spec, collector);
        if (!anchorOutcome.success()) {
            return failure(snapshot, request, anchorOutcome.failureCode(), "anchor unresolved", collector, size,
                    cells.size(), missing, privacyDropped);
        }
        BlueprintAnchor anchor = anchorOutcome.anchor().orElseThrow();
        String sourceName = CapturePrivacyFilter.sanitizeSourceName(request.sourceName());
        String sourceHash = sourceHash(snapshot.revision(), size, anchor, cells);
        BlueprintBuilderFacade builder = new BlueprintBuilderFacade(request.limits(), sourceName, sourceHash, size,
                anchor);
        for (BlueprintCell cell : cells.values()) {
            builder.cell(cell);
        }
        for (BlueprintIssue issue : collector.issues()) {
            builder.issue(issue);
        }
        Blueprint blueprint;
        try {
            blueprint = builder.build();
        } catch (RuntimeException failure) {
            return failure(snapshot, request, CaptureIssueCollector.CODE_UNREADABLE, "modelInvalid", collector, size,
                    cells.size(), missing, privacyDropped);
        }
        if (!BlueprintPrivacy.assertClean(blueprint).isEmpty()
                || !BlueprintValidator.blocking(blueprint, request.limits()).isEmpty()
                || blueprint.meta().missingCount() != missing) {
            return failure(snapshot, request, CaptureIssueCollector.CODE_UNREADABLE, "modelInvalid", collector, size,
                    cells.size(), missing, privacyDropped);
        }
        CaptureResult.CaptureEvidence evidence = new CaptureResult.CaptureEvidence(snapshot.revision(),
                request.dimension(), request.firstCorner(), request.secondCorner(), size, cells.size(), missing,
                privacyDropped, collector.codes(), List.of());
        return CaptureResult.success(blueprint, evidence);
    }

    /** Thin local use of P079 BlueprintBuilder, keeping all construction in this file. */
    private static final class BlueprintBuilderFacade {
        private final com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder delegate;

        BlueprintBuilderFacade(BlueprintLimits limits, String sourceName, String sourceHash, GridPos size,
                BlueprintAnchor anchor) {
            delegate = new com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder(limits)
                    .name(sourceName).sourceName(sourceName).format(BlueprintFormat.R2_JSON)
                    .formatVersion(BlueprintLimits.R2_BLUEPRINT_FORMAT_VERSION).sourceHash(sourceHash)
                    .size(size.x(), size.y(), size.z()).anchor(anchor);
        }

        void cell(BlueprintCell cell) {
            delegate.cell(cell);
        }

        void issue(BlueprintIssue issue) {
            delegate.issue(issue);
        }

        Blueprint build() {
            return delegate.build();
        }
    }

    private static CaptureResult failure(WorldSnapshot snapshot, CaptureRequest request, String code, String note,
            CaptureIssueCollector collector, GridPos size, int cellCount, int missingCount, int privacyDropped) {
        collector.blocker(code, null, note);
        CaptureResult.CaptureEvidence evidence = new CaptureResult.CaptureEvidence(snapshot.revision(),
                request.dimension(), request.firstCorner(), request.secondCorner(), size, cellCount, missingCount,
                privacyDropped, collector.codes(), List.of(note));
        return CaptureResult.failure(code, evidence);
    }

    private static String sourceHash(long revision, GridPos size, BlueprintAnchor anchor,
            Map<GridPos, BlueprintCell> cells) {
        StringBuilder data = new StringBuilder("rts.capture.source.v1\n");
        data.append(revision).append('\n').append(size.x()).append(',').append(size.y()).append(',')
                .append(size.z()).append('\n');
        data.append(anchor.pivot().local().x()).append(',').append(anchor.pivot().local().y()).append(',')
                .append(anchor.pivot().local().z()).append('\n');
        data.append(anchor.controllerCell().isPresent() ? "c" : "-");
        if (anchor.controllerCell().isPresent()) {
            GridPos c = anchor.controllerCell().get();
            data.append(',').append(c.x()).append(',').append(c.y()).append(',').append(c.z());
        }
        data.append('\n');
        for (BlueprintCell cell : cells.values()) {
            data.append(cell.local().x()).append(',').append(cell.local().y()).append(',').append(cell.local().z())
                    .append('|').append(cell.blockId()).append('|').append(cell.meta()).append('|');
            appendMap(data, cell.props());
            data.append('|');
            appendMap(data, cell.config());
            data.append('|');
            appendMap(data, cell.beFields());
            data.append('|');
            for (StructureRole role : com.gtnhrts.rts.archcore.blueprint.model.BlueprintRoles.normalize(
                    cell.roles())) {
                data.append(role.name()).append(',');
            }
            data.append('\n');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data.toString().getBytes(
                    StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return "sha256:" + hex;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void appendMap(StringBuilder data, Map<String, String> map) {
        for (Map.Entry<String, String> entry : new TreeMap<>(map).entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            data.append(key.length()).append(':').append(key).append('=').append(value.length()).append(':')
                    .append(value).append(';');
        }
    }
}
