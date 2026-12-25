package com.gtnhrts.navigation.pathing;

import com.gtnhrts.world.BlockPos3;

/** 把逐格的 A* 路线分成可连续操纵的航段。实际进度仍逐格记录，不跨过拐角或交互点。 */
final class FlightPath {
    private FlightPath() {}

    interface Clearance {
        boolean clear(int x, int y, int z);
    }

    static int target(PathResult path, int index, double speed, Clearance space) {
        MoveType first = path.moves.get(index);
        boolean vertical = first == MoveType.FLIGHT_UP || first == MoveType.FLIGHT_DOWN;
        if (!vertical && first.dy != 0) return index + 1;
        BlockPos3 start = path.positions.get(index);
        if (!vertical && !space.clear(start.x, start.y, start.z)) return index + 1;

        // 普通飞行只检查附近几格，快装备需要更早发现障碍。保留第一步给开门、挖掘等动作。
        int limit = Math.min(path.moves.size(), index + Math.min(32, 8 + (int) (speed * 12)));
        int end = index;
        boolean bent = false;
        for (int i = index; i < limit; i++) {
            MoveType move = path.moves.get(i);
            BlockPos3 p = path.positions.get(i + 1);
            if (vertical) {
                if (move != first) break;
            } else {
                if (move.dy != 0 || move.dx * first.dx + move.dz * first.dz <= 0) break;
                // 正交/斜向交替的直线可以连飞，真正的转弯不能抄近路。
                bent |= move != first;
                if (bent && !closeToLine(path, index, i + 1)) break;
                if (move.dx != 0 && move.dz != 0 && (!space.clear(p.x - move.dx, p.y, p.z)
                        || !space.clear(p.x, p.y, p.z - move.dz))) break;
                // 两侧贴墙或机器时缩短前瞻，以低速连续穿行，仍能逐格处理门和踏板。
                if (move.dx * move.dz == 0 && (!space.clear(p.x - move.dz, p.y, p.z + move.dx)
                        || !space.clear(p.x + move.dz, p.y, p.z - move.dx))) {
                    limit = Math.min(limit, Math.max(index + 2, i + 1));
                }
            }
            if (!space.clear(p.x, p.y, p.z)) break;
            end++;
        }
        return Math.max(index + 1, end);
    }

    private static boolean closeToLine(PathResult path, int start, int end) {
        BlockPos3 a = path.positions.get(start), b = path.positions.get(end);
        int dx = b.x - a.x, dz = b.z - a.z;
        double tolerance = 0.55 * Math.hypot(dx, dz);
        for (int i = start + 1; i < end; i++) {
            BlockPos3 p = path.positions.get(i);
            if (Math.abs((p.x - a.x) * dz - (p.z - a.z) * dx) > tolerance) return false;
        }
        return true;
    }

    static int progress(PathResult path, int index, int end, double x, int feetY, double z, double vx, double vz) {
        BlockPos3 start = path.positions.get(index), target = path.positions.get(end);
        int alongX = target.x - start.x, alongZ = target.z - start.z;
        double length = Math.hypot(alongX, alongZ);
        while (index < end) {
            MoveType move = path.moves.get(index);
            BlockPos3 next = path.positions.get(index + 1);
            double dx = next.x + 0.5 - x, dz = next.z + 0.5 - z;
            if (move == MoveType.FLIGHT_UP || move == MoveType.FLIGHT_DOWN) {
                if (Math.hypot(dx, dz) > 0.30 || (next.y - feetY) * move.dy > 0) break;
            } else if (feetY != next.y) {
                break;
            } else if (index + 1 == end) {
                // 转角和井口与落点使用同一余速、滑行距离限制，避免带着横向惯性进入下一段。
                if (!FlightMotion.centered(dx, dz, vx, vz)) break;
            } else {
                // 斜航时一刻可能越过多个正交/对角交替节点，必须沿整段方向投影。
                if (dx * alongX + dz * alongZ > 0.2 * length
                        || Math.abs(dx * alongZ - dz * alongX) > 1.1 * length) break;
            }
            index++;
        }
        return index;
    }
}
