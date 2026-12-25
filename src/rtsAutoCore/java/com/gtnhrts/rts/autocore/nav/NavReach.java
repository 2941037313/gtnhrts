package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Pure standing-position evidence for one target face; no target selection or click is performed. */
public final class NavReach {
    public record Candidate(StandingSpot spot, NavMoveGenerator.State state) {
        public Candidate {
            if (spot == null || state == null) throw new IllegalArgumentException("candidate");
        }
    }

    public record Assessment(List<Candidate> candidates, boolean safePositions, boolean targetLoaded) {
        public Assessment {
            candidates = List.copyOf(candidates);
        }
    }

    private NavReach() { }

    public static List<StandingSpot> candidates(NavWorld world, InteractionTarget target, MovementPolicy policy) {
        List<StandingSpot> out = new ArrayList<>();
        for (Candidate candidate : assess(world, target, policy).candidates()) out.add(candidate.spot());
        return List.copyOf(out);
    }

    public static boolean reachable(NavWorld world, InteractionTarget target, MovementPolicy policy) {
        return !assess(world, target, policy).candidates().isEmpty();
    }

    public static Assessment assess(NavWorld world, InteractionTarget target, MovementPolicy policy) {
        if (world == null || target == null || policy == null) throw new IllegalArgumentException("reach input");
        BlockPos targetPos = target.pos().pos();
        NavBlock targetBlock = world.blockAt(targetPos).orElse(null);
        if (target.pos().dimension() != world.dimension() || targetBlock == null || !targetBlock.loaded()) {
            return new Assessment(List.of(), false, false);
        }
        Aim aim = aim(target);
        NavMoveGenerator generator = new NavMoveGenerator(world, policy, false);
        NavAabb targetCube = new NavAabb(targetPos.x(), targetPos.y(), targetPos.z(),
                targetPos.x() + 1.0d, targetPos.y() + 1.0d, targetPos.z() + 1.0d);
        double maxReach = target.maxReachMm() / 1000.0d;
        boolean anySafe = false;
        List<Candidate> accepted = new ArrayList<>();
        for (NavMoveGenerator.State state : generator.standingStates()) {
            NavAabb body = NavCollision.playerBox(state.x(), state.feetY(), state.z());
            if (body.intersects(targetCube)) continue;
            // "Beside the target" for the no-safe-position versus blocked classification:
            // positions in the immediate 5x5 neighbourhood around the target block column.
            if (Math.abs(state.x() - targetPos.x()) <= 2 && Math.abs(state.z() - targetPos.z()) <= 2
                    && state.floorY() >= targetPos.y() - 2 && state.floorY() <= targetPos.y() + 3) {
                anySafe = true;
            }
            double eyeX = state.x() + 0.5d;
            double eyeY = state.feetY() + NavCollision.EYE_HEIGHT;
            double eyeZ = state.z() + 0.5d;
            double dx = aim.x() - eyeX;
            double dy = aim.y() - eyeY;
            double dz = aim.z() - eyeZ;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (!Double.isFinite(distance) || distance > maxReach + 1.0e-9d) continue;
            if (policy.requireLineOfSight() && !lineClear(world, eyeX, eyeY, eyeZ, aim, targetPos)) continue;
            StandingSpot spot = new StandingSpot(new WorldPos(world.dimension(), state.pos()),
                    facing(dx, dz), aim.x(), aim.y(), aim.z(), distance, 0.0d);
            accepted.add(new Candidate(spot, state));
        }
        accepted.sort(Comparator.comparingDouble((Candidate c) -> c.spot().eyeReach())
                .thenComparingInt(c -> c.state().x()).thenComparingInt(c -> c.state().floorY())
                .thenComparingInt(c -> c.state().z()).thenComparingDouble(c -> c.state().feetY()));
        return new Assessment(accepted, anySafe, true);
    }

    private record Aim(double x, double y, double z) { }

    private static Aim aim(InteractionTarget target) {
        BlockPos p = target.pos().pos();
        double x = p.x() + 0.5d;
        double y = p.y() + 0.5d;
        double z = p.z() + 0.5d;
        switch (target.face()) {
            case DOWN -> y = p.y();
            case UP -> y = p.y() + 1.0d;
            case NORTH -> z = p.z();
            case SOUTH -> z = p.z() + 1.0d;
            case WEST -> x = p.x();
            case EAST -> x = p.x() + 1.0d;
            default -> throw new IllegalArgumentException("face");
        }
        return new Aim(x, y, z);
    }

    private static BlockFace facing(double dx, double dz) {
        if (Math.abs(dx) < 1.0e-12d && Math.abs(dz) < 1.0e-12d) return BlockFace.NORTH;
        if (Math.abs(dx) >= Math.abs(dz)) return dx >= 0.0d ? BlockFace.EAST : BlockFace.WEST;
        return dz >= 0.0d ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    private static boolean lineClear(NavWorld world, double ex, double ey, double ez, Aim aim, BlockPos target) {
        double dx = aim.x() - ex;
        double dy = aim.y() - ey;
        double dz = aim.z() - ez;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(1, (int) Math.ceil(distance / 0.05d));
        for (int i = 1; i < steps; i++) {
            double t = (double) i / (double) steps;
            BlockPos cell = new BlockPos((int) Math.floor(ex + dx * t), (int) Math.floor(ey + dy * t),
                    (int) Math.floor(ez + dz * t));
            if (cell.equals(target)) continue;
            NavBlock block = world.blockAt(cell).orElse(null);
            if (block == null || !block.loaded()) return false;
            if (block.blocksSight()) return false;
        }
        return true;
    }
}
