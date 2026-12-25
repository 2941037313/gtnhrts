package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.PathNode;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Maps one P039 node/move kind to neutral forward/jump/sneak keys + bounded look deltas. */
public final class MoveInputPlanner {
    public record MoveIntent(Set<Integer> keys, double yawDelta, double pitchDelta) {
        public MoveIntent {
            keys = Collections.unmodifiableSet(new LinkedHashSet<>(new java.util.TreeSet<>(
                    Objects.requireNonNull(keys, "keys"))));
            if (!Double.isFinite(yawDelta) || !Double.isFinite(pitchDelta)) {
                throw new IllegalArgumentException("look deltas must be finite");
            }
        }

        public static MoveIntent empty() {
            return new MoveIntent(Set.of(), 0.0d, 0.0d);
        }
    }

    public MoveIntent plan(PathNode node, WorldPos feet, BlockFace facing, PathExecutionConfig config) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(feet, "feet");
        Objects.requireNonNull(config, "config");
        if (node.move() == MoveKind.FLY) {
            throw new IllegalArgumentException("flight is never planned");
        }
        return switch (node.move()) {
            case WALK -> new WalkDriver().plan(node, feet, facing, config);
            case JUMP -> new JumpDriver().plan(node, feet, facing, config);
            case FALL -> new FallDriver().plan(node, feet, facing, config);
            case LADDER -> new LadderDriver().plan(node, feet, facing, config);
            case DOOR -> new DoorDriver().plan(node, feet, facing, config);
            case SWIM -> new SwimDriver().plan(node, feet, facing, config);
            case FLY -> throw new IllegalArgumentException("flight is never planned");
        };
    }

    static MoveIntent make(Set<Integer> keys, PathNode node, WorldPos feet, BlockFace facing,
            PathExecutionConfig config) {
        if (atNode(feet, node.pos(), config)) {
            return MoveIntent.empty();
        }
        int dx = node.pos().pos().x() - feet.pos().x();
        int dy = node.pos().pos().y() - feet.pos().y();
        int dz = node.pos().pos().z() - feet.pos().z();
        int yaw = 0;
        if (dx != 0 || dz != 0) {
            int targetYaw = dx > 0 ? 90 : dx < 0 ? 270 : dz < 0 ? 0 : 180;
            int currentYaw = yawOf(facing);
            int diff = ((targetYaw - currentYaw + 540) % 360) - 180;
            yaw = Math.max(-config.lookStepDeg(), Math.min(config.lookStepDeg(), diff));
        }
        int pitch = dy > 0 ? -config.lookStepDeg() : dy < 0 ? config.lookStepDeg() : 0;
        return new MoveIntent(Collections.unmodifiableSet(new LinkedHashSet<>(keys)), yaw, pitch);
    }

    static boolean atNode(WorldPos feet, WorldPos node, PathExecutionConfig config) {
        if (feet.dimension() != node.dimension()) {
            return false;
        }
        double dx = (double) node.pos().x() - feet.pos().x();
        double dy = (double) node.pos().y() - feet.pos().y();
        double dz = (double) node.pos().z() - feet.pos().z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz) <= config.nodeReachRadius();
    }

    private static int yawOf(BlockFace facing) {
        if (facing == null) {
            return 0;
        }
        return switch (facing) {
            case NORTH -> 0;
            case EAST -> 90;
            case SOUTH -> 180;
            case WEST -> 270;
            default -> 0;
        };
    }
}
