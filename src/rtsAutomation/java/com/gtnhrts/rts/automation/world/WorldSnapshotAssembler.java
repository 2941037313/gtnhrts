package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Deterministic snapshot assembly from pure read records. No Minecraft type is referenced here.
 * Scope validation happens before any block, tile or entity read; an invalid scope never produces a
 * partial snapshot or advances the revision. Every visible cell appears in x,y,z order, including
 * explicit unknown placeholders for unloaded chunks and failed reads.
 */
public final class WorldSnapshotAssembler {

    private final WorldSnapshotDiagnostics diagnostics;

    public WorldSnapshotAssembler(DiagnosticSink diagnostics) {
        this.diagnostics = new WorldSnapshotDiagnostics(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    WorldSnapshotDiagnostics diagnostics() {
        return diagnostics;
    }

    public WorldSnapshot snapshot(WorldReadSource source, ViewScope scope, WorldQueryPolicy policy,
            List<MachineClassifier> classifiers, WorldRevisionTracker tracker, long tick) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(classifiers, "classifiers");
        Objects.requireNonNull(tracker, "tracker");
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        List<MachineClassifier> classifierList = new ArrayList<>();
        for (MachineClassifier classifier : classifiers) {
            classifierList.add(Objects.requireNonNull(classifier, "classifier"));
        }
        Bounds bounds = bounds(scope, source, policy);

        Optional<String> identityOptional = source.worldIdentity();
        if (identityOptional == null || identityOptional.isEmpty() || identityOptional.get().isEmpty()) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_NO_WORLD, scope.dimension(), 0,
                    scope.radius(), Severity.ERROR);
            throw new IllegalStateException("RTS-INT-007 no-world: world identity unavailable");
        }
        String identity = identityOptional.get();
        Optional<RawPlayer> playerOptional = source.readPlayer();
        if (playerOptional == null || playerOptional.isEmpty()) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_NO_PLAYER, scope.dimension(), 0,
                    scope.radius(), Severity.ERROR);
            throw new IllegalStateException("RTS-INT-007 no-player: player unavailable");
        }
        RawPlayer rawPlayer = playerOptional.get();
        PlayerView player = new PlayerView(rawPlayer.eye(), rawPlayer.feet(), rawPlayer.facing(),
                rawPlayer.onGround(), rawPlayer.canFly(), rawPlayer.openWindowId());

        Map<BlockPos, RawBlock> rawBlocks = new LinkedHashMap<>();
        List<Cell> cells = new ArrayList<>();
        int unloadedCount = 0;
        int readFailedCount = 0;
        for (BlockPos pos : positions(bounds)) {
            boolean chunkLoaded;
            try {
                chunkLoaded = source.chunkLoaded(pos.x() >> 4, pos.z() >> 4);
            } catch (Throwable failure) {
                chunkLoaded = false;
                readFailedCount++;
                cells.add(Cell.failed(pos));
                continue;
            }
            if (!chunkLoaded) {
                unloadedCount++;
                cells.add(Cell.unloaded(pos));
                continue;
            }
            RawBlock raw;
            try {
                raw = source.readBlock(pos.x(), pos.y(), pos.z());
                if (raw == null) {
                    throw new IllegalStateException("null raw block");
                }
            } catch (Throwable failure) {
                readFailedCount++;
                cells.add(Cell.failed(pos));
                continue;
            }
            rawBlocks.put(pos, raw);
            cells.add(Cell.loaded(pos, raw));
        }

        List<RawTile> tiles = loadedTiles(source, bounds, scope, policy.maxTiles());
        List<MachineCandidate> candidates = new ArrayList<>();
        int classifierFailures = 0;
        int classifierEvents = 0;
        for (RawTile tile : tiles) {
            RawBlock rawBlock = rawBlocks.get(tile.pos());
            if (rawBlock == null) {
                continue;
            }
            for (MachineClassifier classifier : classifierList) {
                Optional<MachineObservation> result;
                try {
                    result = classifier.classify(rawBlock, tile, tick);
                } catch (Throwable failure) {
                    classifierFailures++;
                    classifierEvents++;
                    diagnostics.emit(WorldSnapshotDiagnostics.REASON_CLASSIFIER_FAILED,
                            scope.dimension(), 1, scope.radius(), Severity.WARN);
                    break;
                }
                if (result == null) {
                    classifierFailures++;
                    classifierEvents++;
                    diagnostics.emit(WorldSnapshotDiagnostics.REASON_CLASSIFIER_FAILED,
                            scope.dimension(), 1, scope.radius(), Severity.WARN);
                    break;
                }
                if (result.isPresent()) {
                    MachineObservation observation = result.get();
                    if (observation == null) {
                        classifierFailures++;
                        classifierEvents++;
                        diagnostics.emit(WorldSnapshotDiagnostics.REASON_CLASSIFIER_FAILED,
                                scope.dimension(), 1, scope.radius(), Severity.WARN);
                        break;
                    }
                    candidates.add(new MachineCandidate(tile.pos(), observation));
                    break;
                }
            }
        }
        candidates.sort(Comparator.comparing((MachineCandidate c) -> c.pos.x())
                .thenComparingInt(c -> c.pos.y()).thenComparingInt(c -> c.pos.z())
                .thenComparing(c -> c.observation.machineId()));

        boolean partial = unloadedCount > 0 || readFailedCount > 0 || classifierFailures > 0;
        if (unloadedCount > 0) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_UNLOADED_CHUNK, scope.dimension(),
                    unloadedCount, scope.radius(), Severity.WARN);
        }
        if (readFailedCount > 0) {
            diagnostics.emit(WorldSnapshotDiagnostics.REASON_BLOCK_READ_FAILED, scope.dimension(),
                    readFailedCount, scope.radius(), Severity.WARN);
        }
        String fingerprint = fingerprint(identity, scope.dimension(), cells, tiles, candidates);
        long revision = tracker.observe(identity, scope.dimension(), fingerprint, tick);
        Observation overall = new Observation(tick, revision,
                partial ? "world.partial" : "world.live",
                partial ? Confidence.UNKNOWN : Confidence.OBSERVED);

        List<BlockView> blocks = new ArrayList<>(cells.size());
        for (Cell cell : cells) {
            if (cell.raw != null) {
                RawBlock raw = cell.raw;
                Set<String> tags = new LinkedHashSet<>(raw.tags());
                if (raw.air()) {
                    tags.add(BlockStateKeys.TAG_AIR);
                }
                blocks.add(new BlockView(cell.pos, raw.blockId(), raw.stateKey(), true,
                        raw.passable(), raw.standable(), raw.blocksSight(), raw.canBreak(),
                        raw.canPlace(), Collections.unmodifiableSet(tags), overall));
            } else if (cell.failed) {
                blocks.add(new BlockView(cell.pos, "", "", false, false, false, false, false, false,
                        Set.of(BlockStateKeys.TAG_READ_FAILED),
                        new Observation(tick, revision, "world.read-failed", Confidence.UNKNOWN)));
            } else {
                blocks.add(new BlockView(cell.pos, "", "", false, false, false, false, false, false,
                        Set.of(BlockStateKeys.TAG_UNLOADED),
                        new Observation(tick, revision, "world.unloaded", Confidence.UNKNOWN)));
            }
        }
        List<MachineView> machines = new ArrayList<>(candidates.size());
        for (MachineCandidate candidate : candidates) {
            MachineObservation observation = candidate.observation;
            machines.add(new MachineView(new WorldPos(scope.dimension(), candidate.pos),
                    observation.machineId(), observation.tier(), observation.formed(),
                    observation.maintenanceDue(), observation.powered(), overall));
        }
        return new WorldSnapshot(revision, scope.dimension(), tick, overall, player, blocks, machines);
    }

    private static List<RawTile> loadedTiles(WorldReadSource source, Bounds bounds, ViewScope scope,
            int maxTiles) {
        List<RawTile> raw = source.readTiles(scope);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<RawTile> result = new ArrayList<>();
        for (RawTile tile : raw) {
            if (tile == null || tile.pos() == null || !inScope(tile.pos().x(), tile.pos().y(),
                    tile.pos().z(), bounds)) {
                continue;
            }
            boolean loaded;
            try {
                loaded = source.chunkLoaded(tile.pos().x() >> 4, tile.pos().z() >> 4);
            } catch (Throwable failure) {
                loaded = false;
            }
            if (loaded) {
                result.add(tile);
            }
        }
        result.sort(Comparator.comparingInt((RawTile t) -> t.pos().x())
                .thenComparingInt(t -> t.pos().y()).thenComparingInt(t -> t.pos().z())
                .thenComparing(RawTile::typeId).thenComparing(RawTile::blockId)
                .thenComparing(RawTile::inventoryLike));
        if (result.size() > maxTiles) {
            throw new IllegalArgumentException("tile count exceeds policy maxTiles");
        }
        return List.copyOf(result);
    }

    private static String fingerprint(String identity, int dimension, List<Cell> cells,
            List<RawTile> tiles, List<MachineCandidate> machines) {
        StringBuilder canonical = new StringBuilder();
        field(canonical, "identity", identity);
        canonical.append("dim=").append(dimension).append('|');
        canonical.append("blocks=");
        for (Cell cell : cells) {
            boolean loaded = cell.raw != null;
            canonical.append(loaded ? '1' : '0').append(',');
            field(canonical, "id", loaded ? cell.raw.blockId() : "");
            field(canonical, "state", loaded ? cell.raw.stateKey() : "");
            canonical.append(';');
        }
        canonical.append("|tiles=");
        for (RawTile tile : tiles) {
            canonical.append(tile.pos().x()).append(',').append(tile.pos().y()).append(',')
                    .append(tile.pos().z()).append(',');
            field(canonical, "type", tile.typeId());
            canonical.append(tile.inventoryLike() ? '1' : '0').append(';');
        }
        canonical.append("|machines=");
        for (MachineCandidate candidate : machines) {
            MachineObservation m = candidate.observation;
            canonical.append(candidate.pos.x()).append(',').append(candidate.pos.y()).append(',')
                    .append(candidate.pos.z()).append(',');
            field(canonical, "machine", m.machineId());
            canonical.append("tier=").append(m.tier()).append(",formed=").append(m.formed().name())
                    .append(",maintenance=").append(m.maintenanceDue().name())
                    .append(",powered=").append(m.powered().name()).append(';');
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static void field(StringBuilder out, String name, String value) {
        out.append(name).append('=').append(value.length()).append(':').append(value).append(',');
    }

    static Bounds bounds(ViewScope scope, WorldReadSource source, WorldQueryPolicy policy) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(policy, "policy");
        if (scope.dimension() != source.dimension()) {
            throw new IllegalArgumentException("scope dimension does not match world source");
        }
        if (scope.radius() < 0 || scope.radius() > policy.maxRadius()) {
            throw new IllegalArgumentException("scope radius exceeds policy");
        }
        long radius = scope.radius();
        BlockPos center = scope.center().pos();
        long minX = (long) center.x() - radius;
        long maxX = (long) center.x() + radius;
        long minZ = (long) center.z() - radius;
        long maxZ = (long) center.z() + radius;
        if (minX < Integer.MIN_VALUE || maxX > Integer.MAX_VALUE
                || minZ < Integer.MIN_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("scope horizontal bounds overflow");
        }
        int minY = (int) Math.max(0L, (long) center.y() - radius);
        int maxY = (int) Math.min(255L, (long) center.y() + radius);
        long yCount = maxY >= minY ? (long) maxY - minY + 1L : 0L;
        long volume = (maxX - minX + 1L) * (maxZ - minZ + 1L) * yCount;
        if (volume > policy.maxBlocks()) {
            throw new IllegalArgumentException("scope volume exceeds policy maxBlocks");
        }
        return new Bounds((int) minX, (int) maxX, minY, maxY, (int) minZ, (int) maxZ,
                scope.radius(), scope.dimension());
    }

    static List<BlockPos> positions(Bounds bounds) {
        if (bounds.maxY < bounds.minY) {
            return List.of();
        }
        List<BlockPos> result = new ArrayList<>();
        for (int x = bounds.minX; x <= bounds.maxX; x++) {
            for (int y = bounds.minY; y <= bounds.maxY; y++) {
                for (int z = bounds.minZ; z <= bounds.maxZ; z++) {
                    result.add(new BlockPos(x, y, z));
                }
            }
        }
        return result;
    }

    static boolean inScope(int x, int y, int z, Bounds b) {
        return x >= b.minX && x <= b.maxX && y >= b.minY && y <= b.maxY
                && z >= b.minZ && z <= b.maxZ;
    }

    static boolean inHorizontalScope(int x, int z, Bounds b) {
        return x >= b.minX && x <= b.maxX && z >= b.minZ && z <= b.maxZ;
    }

    /** Package-visible validated integer bounds; never exposed as API. */
    static final class Bounds {
        final int minX;
        final int maxX;
        final int minY;
        final int maxY;
        final int minZ;
        final int maxZ;
        final int radius;
        final int dimension;

        Bounds(int minX, int maxX, int minY, int maxY, int minZ, int maxZ, int radius, int dimension) {
            this.minX = minX;
            this.maxX = maxX;
            this.minY = minY;
            this.maxY = maxY;
            this.minZ = minZ;
            this.maxZ = maxZ;
            this.radius = radius;
            this.dimension = dimension;
        }
    }

    private static final class Cell {
        final BlockPos pos;
        final RawBlock raw;
        final boolean failed;

        private Cell(BlockPos pos, RawBlock raw, boolean failed) {
            this.pos = pos;
            this.raw = raw;
            this.failed = failed;
        }

        static Cell loaded(BlockPos pos, RawBlock raw) {
            return new Cell(pos, raw, false);
        }

        static Cell unloaded(BlockPos pos) {
            return new Cell(pos, null, false);
        }

        static Cell failed(BlockPos pos) {
            return new Cell(pos, null, true);
        }
    }

    private static final class MachineCandidate {
        final BlockPos pos;
        final MachineObservation observation;

        MachineCandidate(BlockPos pos, MachineObservation observation) {
            this.pos = pos;
            this.observation = observation;
        }
    }
}
