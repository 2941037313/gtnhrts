package com.gtnhrts.rts.test.addons.exploration.mining.fakes;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Self-contained pure-classpath contract fixtures. rtsAddons is intentionally absent from
 * rtsPureTest's compile classpath, so production mining rules are tested in r2Test
 * MiningModuleSmokeTest; these fixtures test only basic invariants without pretending to call
 * production types.
 */
public final class PureMiningBasics {
    public static final Observation OBS = new Observation(10L, 1L, "pure-reference", Confidence.CONFIRMED);

    public record FaceChoice(BlockPos target, BlockPos access, BlockFace face, String oreKey, long distance) {
    }

    public record Route(List<BlockPos> steps, boolean safe) {
    }

    private PureMiningBasics() {
    }

    public static BlockView block(BlockPos pos, String id, boolean loaded, boolean passable, boolean standable,
            boolean blocksSight, String... tags) {
        return new BlockView(pos, id, id + "#state", loaded, passable, standable, blocksSight, false, false,
                Set.of(tags), OBS);
    }

    public static BlockPos offset(BlockPos pos, BlockFace face) {
        return switch (face) {
            case DOWN -> new BlockPos(pos.x(), pos.y() - 1, pos.z());
            case UP -> new BlockPos(pos.x(), pos.y() + 1, pos.z());
            case NORTH -> new BlockPos(pos.x(), pos.y(), pos.z() - 1);
            case SOUTH -> new BlockPos(pos.x(), pos.y(), pos.z() + 1);
            case WEST -> new BlockPos(pos.x() - 1, pos.y(), pos.z());
            case EAST -> new BlockPos(pos.x() + 1, pos.y(), pos.z());
        };
    }

    public static boolean hazard(BlockView block) {
        return block == null || !block.loaded() || block.tags().contains("rts:hazard")
                || block.blockId().contains("lava") || block.blockId().contains("water")
                || block.blockId().contains("sand");
    }

    /** Reference deterministic face fixture: measured ore, loaded visible passable access, no hazard. */
    public static List<FaceChoice> exposedChoices(BlockPos ore, String oreKey, BlockPos player,
            Map<BlockPos, BlockView> blocks) {
        BlockView target = blocks.get(ore);
        if (target == null || !target.loaded() || target.passable() || !target.blockId().equals(oreKey)) return List.of();
        List<FaceChoice> out = new ArrayList<>();
        for (BlockFace face : BlockFace.values()) {
            BlockPos access = offset(ore, face);
            BlockView block = blocks.get(access);
            if (block == null || !block.loaded() || !block.passable() || hazard(block)) continue;
            long distance = Math.abs((long) player.x() - access.x()) + Math.abs((long) player.y() - access.y())
                    + Math.abs((long) player.z() - access.z());
            out.add(new FaceChoice(ore, access, face, oreKey, distance));
        }
        out.sort(Comparator.comparingLong(FaceChoice::distance).thenComparingInt(c -> c.target().x())
                .thenComparingInt(c -> c.target().y()).thenComparingInt(c -> c.target().z())
                .thenComparingInt(c -> c.face().ordinal()));
        return List.copyOf(out);
    }

    public static boolean safeStand(BlockPos pos, Map<BlockPos, BlockView> blocks) {
        BlockView feet = blocks.get(pos);
        BlockView head = blocks.get(new BlockPos(pos.x(), pos.y() + 1, pos.z()));
        BlockView below = blocks.get(new BlockPos(pos.x(), pos.y() - 1, pos.z()));
        return feet != null && head != null && below != null && feet.loaded() && head.loaded() && below.loaded()
                && feet.passable() && head.passable() && below.standable() && !hazard(feet) && !hazard(head)
                && !hazard(below);
    }

    /** Same-height cardinal walk-only fixture; never carves or builds. */
    public static Route retreat(BlockPos from, BlockPos goal, Map<BlockPos, BlockView> blocks, int maxSteps) {
        List<BlockPos> seen = new ArrayList<>();
        List<BlockPos> queue = new ArrayList<>();
        List<BlockPos> parents = new ArrayList<>();
        if (!safeStand(from, blocks) || !safeStand(goal, blocks)) return new Route(List.of(), false);
        queue.add(from);
        seen.add(from);
        for (int head = 0; head < queue.size(); head++) {
            BlockPos cur = queue.get(head);
            if (cur.equals(goal)) {
                List<BlockPos> steps = new ArrayList<>();
                BlockPos cursor = goal;
                while (true) {
                    steps.add(0, cursor);
                    if (cursor.equals(from)) break;
                    int index = seen.indexOf(cursor);
                    if (index <= 0) return new Route(List.of(), false);
                    cursor = parents.get(index - 1);
                }
                return new Route(List.copyOf(steps), steps.size() - 1 <= maxSteps);
            }
            if (seen.size() > maxSteps + 2) continue;
            for (BlockPos next : List.of(new BlockPos(cur.x(), cur.y(), cur.z() - 1),
                    new BlockPos(cur.x(), cur.y(), cur.z() + 1), new BlockPos(cur.x() - 1, cur.y(), cur.z()),
                    new BlockPos(cur.x() + 1, cur.y(), cur.z()))) {
                if (seen.contains(next) || !safeStand(next, blocks)) continue;
                seen.add(next);
                parents.add(cur);
                queue.add(next);
            }
        }
        return new Route(List.of(), false);
    }

    public static boolean validRequestParams(Map<String, String> params, int policyMaxOre) {
        Set<String> allowed = Set.of("depositId", "dimension", "maxOreBlocks", "returnStorage");
        if (!params.keySet().equals(allowed)) return false;
        try {
            int max = Integer.parseInt(params.get("maxOreBlocks"));
            Integer.parseInt(params.get("dimension"));
            return max >= 1 && max <= policyMaxOre && !params.get("depositId").isBlank()
                    && !params.get("returnStorage").isBlank();
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public record ProgressWindow(long windowStartTick, int windows, boolean stopped) {
    }

    public static ProgressWindow observeWindow(ProgressWindow state, long tick, boolean confirmedProgress,
            boolean inFlight, int noProgressTicks, int maxWindows) {
        if (state.stopped()) return state;
        if (confirmedProgress) return new ProgressWindow(tick, 0, false);
        if (inFlight || tick - state.windowStartTick() < noProgressTicks) return state;
        int windows = state.windows() + 1;
        return new ProgressWindow(tick, windows, windows >= maxWindows);
    }
}
