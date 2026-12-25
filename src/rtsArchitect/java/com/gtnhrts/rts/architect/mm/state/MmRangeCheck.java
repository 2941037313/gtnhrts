package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Per-cell range/loaded/dimension check relative to the player's current eye position (never an
 * anchor). Every cell of the selection cuboid is checked and every rejected cell is listed with
 * its reasons; no cell is silently dropped and there is no partial acceptance. The declared array
 * span and transform are recorded separately by the adapter and are not expanded here.
 */
public final class MmRangeCheck {

    public static final String CODE_DIMENSION_MISMATCH = "RTS-BLD-015";
    public static final String CODE_CHUNK_UNLOADED = "RTS-BLD-016";
    public static final String CODE_OUT_OF_RANGE = "RTS-BLD-029";
    public static final int MAX_CHECKED_CELLS = 262_144;

    public record RejectedCell(GridPos pos, List<String> reasons) implements Comparable<RejectedCell> {

        public RejectedCell {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(reasons, "reasons");
            TreeSet<String> sorted = new TreeSet<>();
            for (String reason : reasons) {
                sorted.add(Objects.requireNonNull(reason, "reason"));
            }
            if (sorted.isEmpty()) {
                throw new IllegalArgumentException("a rejected cell needs at least one reason");
            }
            reasons = List.copyOf(sorted);
        }

        @Override
        public int compareTo(RejectedCell other) {
            int byX = Integer.compare(pos.x(), other.pos.x());
            if (byX != 0) {
                return byX;
            }
            int byY = Integer.compare(pos.y(), other.pos.y());
            return byY != 0 ? byY : Integer.compare(pos.z(), other.pos.z());
        }
    }

    public record Result(boolean allowed, int checkedCells, List<RejectedCell> rejectedCells,
            List<String> evidenceCodes, List<String> deniedReasons) {

        public Result {
            Objects.requireNonNull(rejectedCells, "rejectedCells");
            Objects.requireNonNull(evidenceCodes, "evidenceCodes");
            Objects.requireNonNull(deniedReasons, "deniedReasons");
            if (checkedCells < 0) {
                throw new IllegalArgumentException("checkedCells must be >= 0");
            }
            List<RejectedCell> cells = new ArrayList<>();
            for (RejectedCell cell : rejectedCells) {
                cells.add(Objects.requireNonNull(cell, "rejected cell"));
            }
            cells.sort(RejectedCell::compareTo);
            rejectedCells = List.copyOf(cells);
            if (allowed && !rejectedCells.isEmpty()) {
                throw new IllegalArgumentException("allowed requires no rejected cells");
            }
            if (!allowed && rejectedCells.isEmpty() && deniedReasons.isEmpty()) {
                throw new IllegalArgumentException("a non-allowed result needs rejected cells or a denial reason");
            }
            TreeSet<String> codes = new TreeSet<>();
            for (String code : evidenceCodes) {
                codes.add(Objects.requireNonNull(code, "evidence code"));
            }
            evidenceCodes = List.copyOf(codes);
            TreeSet<String> reasons = new TreeSet<>();
            for (String reason : deniedReasons) {
                reasons.add(Objects.requireNonNull(reason, "denied reason"));
            }
            deniedReasons = List.copyOf(reasons);
        }
    }

    private MmRangeCheck() {
    }

    /**
     * @param coordinates validated coordinates with an explicit dimension
     * @param snapshot P029 read-only world/player facts
     * @param rangeBlocks observed MM reach in blocks (must be > 0 for a meaningful check)
     */
    public static Result check(MmCoordinates.Result coordinates, WorldSnapshot snapshot, int rangeBlocks) {
        Objects.requireNonNull(coordinates, "coordinates");
        Objects.requireNonNull(snapshot, "snapshot");
        if (!coordinates.valid()) {
            throw new IllegalArgumentException("coordinates must be valid before a range check");
        }
        if (rangeBlocks < 0) {
            throw new IllegalArgumentException("rangeBlocks must be >= 0");
        }
        List<GridPos> present = new ArrayList<>();
        coordinates.coordA().ifPresent(present::add);
        coordinates.coordB().ifPresent(present::add);
        coordinates.coordC().ifPresent(present::add);
        if (present.isEmpty()) {
            return new Result(true, 0, List.of(), List.of(), List.of());
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (GridPos pos : present) {
            minX = Math.min(minX, pos.x());
            minY = Math.min(minY, pos.y());
            minZ = Math.min(minZ, pos.z());
            maxX = Math.max(maxX, pos.x());
            maxY = Math.max(maxY, pos.y());
            maxZ = Math.max(maxZ, pos.z());
        }
        long sizeX = (long) maxX - (long) minX + 1L;
        long sizeY = (long) maxY - (long) minY + 1L;
        long sizeZ = (long) maxZ - (long) minZ + 1L;
        long volume = sizeX * sizeY * sizeZ;
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0 || volume > MAX_CHECKED_CELLS) {
            return new Result(false, 0, List.of(), List.of(CODE_OUT_OF_RANGE),
                    List.of(CODE_OUT_OF_RANGE + ":SELECTION_TOO_LARGE"));
        }
        Map<BlockPos, BlockView> index = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                index.putIfAbsent(block.pos(), block);
            }
        }
        WorldPos eye = snapshot.player().eye();
        int snapshotDimension = snapshot.dimension();
        int selectionDimension = coordinates.dimension();
        long rangeSquared = (long) rangeBlocks * (long) rangeBlocks;
        List<RejectedCell> rejected = new ArrayList<>();
        for (long x = minX; x <= maxX; x++) {
            for (long y = minY; y <= maxY; y++) {
                for (long z = minZ; z <= maxZ; z++) {
                    GridPos cell = new GridPos((int) x, (int) y, (int) z);
                    TreeSet<String> reasons = new TreeSet<>();
                    if (selectionDimension != snapshotDimension || eye.dimension() != snapshotDimension) {
                        reasons.add(CODE_DIMENSION_MISMATCH + ":DIMENSION_MISMATCH");
                    } else {
                        long dx = (long) cell.x() - eye.pos().x();
                        long dy = (long) cell.y() - eye.pos().y();
                        long dz = (long) cell.z() - eye.pos().z();
                        long distanceSquared = dx * dx + dy * dy + dz * dz;
                        if (distanceSquared > rangeSquared) {
                            reasons.add(CODE_OUT_OF_RANGE + ":OUT_OF_RANGE");
                        }
                        BlockView view = index.get(new BlockPos(cell.x(), cell.y(), cell.z()));
                        if (view == null || !view.loaded()) {
                            reasons.add(CODE_CHUNK_UNLOADED + ":CHUNK_UNLOADED");
                        }
                    }
                    if (!reasons.isEmpty()) {
                        rejected.add(new RejectedCell(cell, new ArrayList<>(reasons)));
                    }
                }
            }
        }
        if (rejected.isEmpty()) {
            return new Result(true, (int) volume, List.of(), List.of(), List.of());
        }
        rejected.sort(RejectedCell::compareTo);
        TreeSet<String> evidence = new TreeSet<>();
        TreeSet<String> denied = new TreeSet<>();
        evidence.add(CODE_OUT_OF_RANGE);
        denied.add(CODE_OUT_OF_RANGE + ":CELL_REJECTED");
        for (RejectedCell cell : rejected) {
            for (String reason : cell.reasons()) {
                denied.add(reason);
                evidence.add(reason.substring(0, reason.indexOf(':')));
            }
        }
        return new Result(false, (int) volume, rejected, new ArrayList<>(evidence), new ArrayList<>(denied));
    }
}
