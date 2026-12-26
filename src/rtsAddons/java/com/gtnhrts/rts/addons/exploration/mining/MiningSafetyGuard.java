package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Pure fail-closed safety evaluation over an explicit loaded snapshot and a planned retreat route. */
public final class MiningSafetyGuard {
    public record Decision(boolean safe, MiningStopReason reason, String detail) {
        public Decision {
            Objects.requireNonNull(detail, "detail");
            if (safe && reason != null) throw new IllegalArgumentException("safe decision has no reason");
            if (!safe && reason == null) throw new IllegalArgumentException("unsafe decision needs a reason");
        }
    }

    public static final String TAG_HAZARD = "rts:hazard";
    public static final String TAG_UNLOADED = "rts:unloaded";
    public static final String TAG_READ_FAILED = "rts:read-failed";

    private MiningSafetyGuard() {
    }

    public static boolean isHazardBlock(BlockView block) {
        if (block == null) return true;
        if (!block.loaded() || block.blockId().isBlank() || block.tags().contains(TAG_UNLOADED)
                || block.tags().contains(TAG_READ_FAILED)) return true;
        if (block.tags().contains(TAG_HAZARD) || block.tags().contains("rts:lava")
                || block.tags().contains("rts:water") || block.tags().contains("rts:fire")
                || block.tags().contains("rts:falling") || block.tags().contains("rts:unsafe")
                || block.tags().contains("rts:fluid") || block.tags().contains("rts:suffocating")) return true;
        String id = block.blockId().toLowerCase(Locale.ROOT);
        return id.contains("lava") || id.contains("water") || id.contains("fire")
                || id.contains("sand") || id.contains("gravel") || id.contains("fluid");
    }

    public static Decision evaluate(WorldSnapshot snapshot, OreFaceSelector.OreFace face, BlockPos standPos,
            RetreatPlanner.Route route, boolean externalDanger, MiningPolicy policy) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(face, "face");
        Objects.requireNonNull(standPos, "standPos");
        Objects.requireNonNull(policy, "policy");
        if (externalDanger) return new Decision(false, MiningStopReason.HAZARD, "external-danger");
        if (route == null || !route.safe() || route.steps().isEmpty() || !route.steps().get(0).equals(standPos)
                || route.ticks() > policy.retreatTimeoutTicks()) {
            return new Decision(false, MiningStopReason.NO_SAFE_ROUTE, "no-safe-retreat");
        }
        if (route.steps().size() - 1 > policy.retreatTimeoutTicks()) {
            return new Decision(false, MiningStopReason.NO_SAFE_ROUTE, "retreat-too-long");
        }
        Map<BlockPos, BlockView> blocks = byPos(snapshot);
        BlockPos target = face.pos();
        BlockPos access = face.accessPos();
        if (!isNeighbour(target, access, face.face())) {
            return new Decision(false, MiningStopReason.HAZARD, "access-face-mismatch");
        }
        BlockView targetBlock = blocks.get(target);
        if (targetBlock == null || !targetBlock.loaded() || targetBlock.passable() || isHazardBlock(targetBlock)) {
            return new Decision(false, MiningStopReason.HAZARD, "target-unsafe");
        }
        BlockPos feet = snapshot.player().feet().pos();
        if (target.equals(below(feet)) || target.equals(below(standPos))) {
            return new Decision(false, MiningStopReason.HAZARD, "support-under-player");
        }
        if (!safeStand(blocks, standPos)) {
            return new Decision(false, MiningStopReason.NO_SAFE_ROUTE, "unsafe-stand-position");
        }
        BlockView accessBlock = blocks.get(access);
        if (accessBlock == null || !accessBlock.loaded() || !accessBlock.passable() || isHazardBlock(accessBlock)) {
            return new Decision(false, MiningStopReason.HAZARD, "access-not-clear");
        }
        for (BlockFace direction : BlockFace.values()) {
            BlockPos neighbour = offset(target, direction);
            BlockView block = blocks.get(neighbour);
            if (block == null || !block.loaded() || block.tags().contains(TAG_UNLOADED)
                    || block.tags().contains(TAG_READ_FAILED)) {
                return new Decision(false, MiningStopReason.HAZARD, "unobserved-neighbour");
            }
            if (isHazardBlock(block)) {
                return new Decision(false, MiningStopReason.HAZARD, "hazard-neighbour");
            }
        }
        int dx = Math.abs(target.x() - standPos.x());
        int dy = Math.abs(target.y() - standPos.y());
        int dz = Math.abs(target.z() - standPos.z());
        int reach = Math.max(dx, Math.max(dy, dz));
        if (reach < 1 || reach > 4) {
            return new Decision(false, MiningStopReason.UNREACHABLE, "outside-reach");
        }
        return new Decision(true, null, "safe");
    }

    private static boolean safeStand(Map<BlockPos, BlockView> blocks, BlockPos standPos) {
        BlockView feet = blocks.get(standPos);
        BlockView head = blocks.get(new BlockPos(standPos.x(), standPos.y() + 1, standPos.z()));
        BlockView below = blocks.get(below(standPos));
        if (feet == null || !feet.loaded() || !feet.passable() || isHazardBlock(feet)) return false;
        if (head == null || !head.loaded() || !head.passable() || isHazardBlock(head)) return false;
        return below != null && below.loaded() && below.standable() && !isHazardBlock(below);
    }

    public static BlockPos below(BlockPos pos) {
        return new BlockPos(pos.x(), pos.y() - 1, pos.z());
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

    private static boolean isNeighbour(BlockPos target, BlockPos access, BlockFace face) {
        if (face == null) return false;
        return offset(target, face).equals(access);
    }

    private static Map<BlockPos, BlockView> byPos(WorldSnapshot snapshot) {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) map.putIfAbsent(block.pos(), block);
        }
        return map;
    }
}
