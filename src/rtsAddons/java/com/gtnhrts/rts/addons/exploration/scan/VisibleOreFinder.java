package com.gtnhrts.rts.addons.exploration.scan;

import com.gtnhrts.rts.api.exploration.OreVision;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Finds ore blocks visible from at least one non-opaque neighbouring face. It never treats an
 * absent neighbour, an unloaded block or an opaque wall as exposure, and it reads only the
 * supplied snapshot. The injected matcher decides which block ids/tags count as ore.
 */
public final class VisibleOreFinder implements OreVision {

    private static final String TAG_UNLOADED = "rts:unloaded";
    private static final String TAG_READ_FAILED = "rts:read-failed";
    private final Predicate<BlockView> oreMatcher;

    public VisibleOreFinder(Predicate<BlockView> oreMatcher) {
        this.oreMatcher = Objects.requireNonNull(oreMatcher, "oreMatcher");
    }

    @Override
    public List<VisibleOre> visibleOres(WorldSnapshot snapshot, ScanScope box) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(box, "box");
        Map<BlockPos, BlockView> byPosition = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                byPosition.putIfAbsent(block.pos(), block);
            }
        }
        List<VisibleOre> found = new ArrayList<>();
        for (BlockView block : snapshot.blocks()) {
            if (block == null || !box.contains(block.pos()) || !readable(block)) {
                continue;
            }
            boolean ore;
            try {
                ore = oreMatcher.test(block);
            } catch (RuntimeException rejected) {
                ore = false;
            }
            if (!ore) {
                continue;
            }
            EnumSet<BlockFace> faces = EnumSet.noneOf(BlockFace.class);
            for (BlockFace face : BlockFace.values()) {
                BlockView neighbour = byPosition.get(neighbour(block.pos(), face));
                if (neighbour != null && readable(neighbour) && !neighbour.blocksSight()) {
                    faces.add(face);
                }
            }
            if (!faces.isEmpty()) {
                found.add(new VisibleOre(block.pos(), block.blockId(), faces, block.observation()));
            }
        }
        found.sort(Comparator.comparingInt((VisibleOre ore) -> ore.pos().x())
                .thenComparingInt(ore -> ore.pos().y()).thenComparingInt(ore -> ore.pos().z())
                .thenComparing(VisibleOre::oreKey));
        return List.copyOf(found);
    }

    private static boolean readable(BlockView block) {
        return block.loaded() && !block.blockId().isEmpty() && !block.blockId().trim().isEmpty()
                && !block.tags().contains(TAG_UNLOADED) && !block.tags().contains(TAG_READ_FAILED);
    }

    private static BlockPos neighbour(BlockPos pos, BlockFace face) {
        return switch (face) {
            case DOWN -> new BlockPos(pos.x(), pos.y() - 1, pos.z());
            case UP -> new BlockPos(pos.x(), pos.y() + 1, pos.z());
            case NORTH -> new BlockPos(pos.x(), pos.y(), pos.z() - 1);
            case SOUTH -> new BlockPos(pos.x(), pos.y(), pos.z() + 1);
            case WEST -> new BlockPos(pos.x() - 1, pos.y(), pos.z());
            case EAST -> new BlockPos(pos.x() + 1, pos.y(), pos.z());
        };
    }
}
