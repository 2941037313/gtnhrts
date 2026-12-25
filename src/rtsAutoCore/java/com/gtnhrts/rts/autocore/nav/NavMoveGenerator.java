package com.gtnhrts.rts.autocore.nav;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic pure movement expansion over compiled boxes. Physical feet may be raised by a
 * collision top (for example 0.5 on a slab); C03 path positions report the containing integer cell.
 */
public final class NavMoveGenerator {
    public static final double STEP_LIMIT = 0.6d;
    public static final double JUMP_LIMIT = 1.0d;
    public static final double MAX_FALL = 3.0d;
    private static final double EPS = 1.0e-7d;
    private static final int[][] HORIZONTAL = {{0, -1}, {1, 0}, {0, 1}, {-1, 0}};
    private static final int[][] FLY = {{0, -1, 0}, {1, 0, 0}, {0, 0, 1}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};

    public record State(int x, int z, double feetY) {
        public State {
            if (!Double.isFinite(feetY)) throw new IllegalArgumentException("feetY");
            feetY = round(feetY);
        }

        public int floorY() {
            return (int) Math.floor(feetY + EPS);
        }

        public BlockPos pos() {
            return new BlockPos(x, floorY(), z);
        }
    }

    public record Move(State to, MoveKind kind, int ticks, double cost) {
    }

    private record Column(int x, int z) implements Comparable<Column> {
        @Override public int compareTo(Column other) {
            int c = Integer.compare(x, other.x);
            return c != 0 ? c : Integer.compare(z, other.z);
        }
    }

    private static final class ColumnData {
        final TreeSet<Double> supports = new TreeSet<>();
        final TreeSet<Integer> ladders = new TreeSet<>();
        final TreeSet<Integer> waters = new TreeSet<>();
    }

    private final NavWorld world;
    private final MovementPolicy policy;
    private final boolean mayOpenDoor;
    private final boolean canFly;
    private final boolean allowFly;
    private final boolean allowLadder;
    private final boolean allowSwim;
    private final TreeMap<Column, ColumnData> columns = new TreeMap<>();

    public NavMoveGenerator(NavWorld world, MovementPolicy policy, boolean canFly) {
        if (world == null || policy == null) throw new IllegalArgumentException("generator input");
        this.world = world;
        this.policy = policy;
        this.mayOpenDoor = policy.allowedMoves().contains(MoveKind.DOOR);
        this.canFly = canFly;
        this.allowFly = canFly && policy.allowedMoves().contains(MoveKind.FLY);
        this.allowLadder = policy.allowedMoves().contains(MoveKind.LADDER);
        this.allowSwim = policy.allowedMoves().contains(MoveKind.SWIM);
        compile();
    }

    private static double round(double value) {
        return Math.rint(value * 1_000_000.0d) / 1_000_000.0d + 0.0d;
    }

    private void compile() {
        for (NavBlock block : world.blocks()) {
            if (!block.loaded()) continue;
            BlockPos p = block.pos();
            ColumnData own = data(new Column(p.x(), p.z()));
            if (block.ladder() && !block.lava()) own.ladders.add(p.y());
            if (block.water() && !block.lava()) own.waters.add(p.y());
            if (block.lava()) continue;
            for (NavAabb box : block.collision()) {
                double top = round(p.y() + box.maxY());
                double maxX = p.x() + box.maxX();
                double minX = p.x() + box.minX();
                double maxZ = p.z() + box.maxZ();
                double minZ = p.z() + box.minZ();
                for (int x = p.x() - 1; x <= p.x() + 1; x++) {
                    for (int z = p.z() - 1; z <= p.z() + 1; z++) {
                        boolean overlapX = maxX > x + 0.2d + EPS && minX < x + 0.8d - EPS;
                        boolean overlapZ = maxZ > z + 0.2d + EPS && minZ < z + 0.8d - EPS;
                        if (overlapX && overlapZ) data(new Column(x, z)).supports.add(top);
                    }
                }
            }
        }
    }

    private ColumnData data(Column column) {
        return columns.computeIfAbsent(column, ignored -> new ColumnData());
    }

    private ColumnData data(int x, int z) {
        return columns.get(new Column(x, z));
    }

    public boolean fits(State state) {
        return state != null && NavCollision.fitsAt(world, state.x(), state.feetY(), state.z(), mayOpenDoor);
    }

    public boolean supported(State state) {
        ColumnData data = data(state.x(), state.z());
        return data != null && data.supports.contains(round(state.feetY()));
    }

    public boolean water(State state) {
        ColumnData data = data(state.x(), state.z());
        return data != null && data.waters.contains(state.floorY());
    }

    public boolean ladder(State state) {
        ColumnData data = data(state.x(), state.z());
        return data != null && data.ladders.contains(state.floorY());
    }

    public boolean door(State state) {
        for (int y = state.floorY(); y <= (int) Math.floor(state.feetY() + NavCollision.PLAYER_HEIGHT - EPS); y++) {
            NavBlock block = world.blockAt(new BlockPos(state.x(), y, state.z())).orElse(null);
            if (block != null && block.loaded() && block.openableDoor()) return true;
        }
        return false;
    }

    /** Candidate standing/swimming/climbing states near one column, filtered by geometry and policy. */
    public List<State> candidates(int x, int z, double minY, double maxY) {
        ColumnData data = data(x, z);
        if (data == null) return List.of();
        TreeSet<Double> ys = new TreeSet<>(data.supports);
        for (int y : data.ladders) ys.add((double) y);
        for (int y : data.waters) ys.add((double) y);
        List<State> out = new ArrayList<>();
        for (double y : ys) {
            if (y < minY - EPS || y > maxY + EPS) continue;
            State state = new State(x, z, y);
            if (fits(state)) out.add(state);
        }
        return List.copyOf(out);
    }

    /** All geometry-valid supported states, ordered by column and physical feet height. */
    public List<State> standingStates() {
        List<State> out = new ArrayList<>();
        for (Map.Entry<Column, ColumnData> entry : columns.entrySet()) {
            ColumnData data = entry.getValue();
            for (double y : data.supports) {
                State state = new State(entry.getKey().x, entry.getKey().z, y);
                if (fits(state) && !water(state)) out.add(state);
            }
        }
        return List.copyOf(out);
    }

    private boolean allowed(MoveKind kind) {
        return policy.allowedMoves().contains(kind);
    }

    private State state(State s, int dx, int dz, double y) {
        return new State(s.x() + dx, s.z() + dz, y);
    }

    private void add(List<Move> moves, Set<State> seen, State from, State to, MoveKind kind) {
        if (to.equals(from) || !seen.add(to) || !fits(to)) return;
        if (kind == MoveKind.JUMP) {
            if (!allowed(MoveKind.JUMP)) return;
            double rise = to.feetY() - from.feetY();
            if (rise <= STEP_LIMIT + EPS || rise > JUMP_LIMIT + EPS) return;
            // Raised takeoff box requires two-block clearance above the jumping cell.
            if (!NavCollision.fitsAt(world, from.x(), from.feetY() + rise, from.z(), mayOpenDoor)) return;
        } else if (kind == MoveKind.FALL) {
            if (!allowed(MoveKind.FALL) || to.feetY() >= from.feetY()) return;
            for (double y = from.feetY(); y > to.feetY() + EPS; y -= 0.05d) {
                if (!NavCollision.fitsAt(world, to.x(), Math.max(to.feetY(), y), to.z(), mayOpenDoor)) return;
            }
        } else if (!allowed(kind)) {
            return;
        }
        double cost = switch (kind) {
            case WALK -> 1.0d;
            case JUMP -> 1.5d;
            case FALL -> 0.5d;
            case DOOR -> 1.0d;
            case LADDER -> 1.0d;
            case SWIM -> 2.0d;
            case FLY -> 1.0d;
        };
        moves.add(new Move(to, kind, (int) Math.ceil(cost), cost));
    }

    /** Stable sorted expansion; never produces DIG/PLACE/BRIDGE and never reads Minecraft. */
    public List<Move> moves(State from) {
        if (!fits(from)) return List.of();
        List<Move> moves = new ArrayList<>();
        Set<State> seen = new HashSet<>();
        boolean fromWater = water(from);
        boolean fromDoor = door(from);
        boolean hasStance = supported(from) || ladder(from) || fromWater;
        for (int[] d : HORIZONTAL) {
            int nx = from.x() + d[0];
            int nz = from.z() + d[1];
            for (State to : candidates(nx, nz, from.feetY() - MAX_FALL - 0.02d, from.feetY() + JUMP_LIMIT + 0.02d)) {
                double delta = to.feetY() - from.feetY();
                boolean toWater = water(to);
                boolean toDoor = door(to);
                if (toWater || (fromWater && !toDoor)) {
                    if (delta >= -STEP_LIMIT - EPS && delta <= STEP_LIMIT + EPS) {
                        add(moves, seen, from, to, MoveKind.SWIM);
                    } else if (delta < -STEP_LIMIT - EPS && delta >= -MAX_FALL - EPS) {
                        add(moves, seen, from, to, MoveKind.FALL);
                    }
                } else if (toDoor) {
                    if (delta >= -STEP_LIMIT - EPS && delta <= STEP_LIMIT + EPS && mayOpenDoor) {
                        add(moves, seen, from, to, MoveKind.DOOR);
                    }
                } else if (!hasStance) {
                    continue;
                } else if (delta >= -STEP_LIMIT - EPS && delta <= STEP_LIMIT + EPS) {
                    add(moves, seen, from, to, MoveKind.WALK);
                } else if (delta > STEP_LIMIT + EPS && delta <= JUMP_LIMIT + EPS) {
                    add(moves, seen, from, to, MoveKind.JUMP);
                } else if (delta < -STEP_LIMIT - EPS && delta >= -MAX_FALL - EPS) {
                    add(moves, seen, from, to, MoveKind.FALL);
                }
            }
        }
        if (allowLadder && ladder(from)) {
            for (int dy = -1; dy <= 1; dy += 2) {
                double ny = from.feetY() + dy;
                State to = new State(from.x(), from.z(), ny);
                if (!ladder(to) || !fits(to)) continue;
                add(moves, seen, from, to, MoveKind.LADDER);
            }
            // Step off the bottom of a ladder onto supported ground within one block below.
            for (State to : candidates(from.x(), from.z(), from.feetY() - 1.01d, from.feetY() - 0.05d)) {
                if (supported(to) && !water(to)) add(moves, seen, from, to, MoveKind.LADDER);
            }
        } else if (allowLadder) {
            State up = new State(from.x(), from.z(), from.feetY() + 1.0d);
            if (ladder(up)) add(moves, seen, from, up, MoveKind.LADDER);
        }
        if (allowSwim && fromWater) {
            for (int dy = -1; dy <= 1; dy += 2) {
                double ny = from.feetY() + dy;
                State to = new State(from.x(), from.z(), ny);
                if (water(to)) add(moves, seen, from, to, MoveKind.SWIM);
            }
        }
        if (allowFly) {
            for (int[] d : FLY) {
                State to = new State(from.x() + d[0], from.z() + d[2], from.feetY() + d[1]);
                add(moves, seen, from, to, MoveKind.FLY);
            }
        }
        moves.sort(Comparator.comparingInt((Move m) -> m.to().x())
                .thenComparingInt(m -> m.to().floorY()).thenComparingInt(m -> m.to().z())
                .thenComparingDouble(m -> m.to().feetY()).thenComparingInt(m -> m.kind().ordinal()));
        return List.copyOf(moves);
    }

    public boolean mayOpenDoor() { return mayOpenDoor; }
    public boolean mayFly() { return allowFly; }
    public boolean canFly() { return canFly; }
}
