package com.gtnhrts.oresim.miner;

import com.gtnhrts.baritone.api.BlockPos3;
import java.util.HashSet;
import java.util.Set;

/** 一条矿脉一次接近过程。只有确认到达入口，才会生成掘进目标。 */
final class MiningApproach {
    enum Leg { TRAVEL, ENTRY, ASCEND, DESCEND }
    interface Terrain {
        int travelY(int x, int z);
        default int entranceY(int x, int z) { return travelY(x,z); }
        int surfaceY(int x, int z);
        boolean usableShaftFloor(int x, int y, int z);
    }

    private final int west, east, north, south, workY;
    private final Set<BlockPos3> rejected = new HashSet<>();
    private boolean entered;
    boolean ready;
    private final TargetProgress progress = new TargetProgress();
    private int shaftEndY;
    private BlockPos3 oreFace;
    BlockPos3 entry, target;
    Leg leg;

    MiningApproach(int west, int eastExclusive, int north, int southExclusive, int workY) {
        this.west = west;
        this.east = eastExclusive - 1;
        this.north = north;
        this.south = southExclusive - 1;
        this.workY = Math.min(254, workY);
    }

    boolean digging() { return leg == Leg.ASCEND || leg == Leg.DESCEND; }

    boolean stalled(BlockPos3 feet, float damage) {
        return progress.stalled(feet, target, damage);
    }

    void arrived() {
        if (leg == Leg.ENTRY) entered = true;
        target = null;
    }

    boolean atEntrance() { return entered; }

    void setOreFace(BlockPos3 ore) {
        oreFace = ore;
        shaftEndY = Math.min(shaftEndY, ore.y + 1);
    }

    void onLand(BlockPos3 feet) {
        if (entered && (feet.x < west || feet.x > east || feet.z < north || feet.z > south)) {
            entered = ready = false;
            entry = target = null;
        }
    }

    void reject() {
        BlockPos3 failed = entry != null ? entry : target;
        if (failed != null) rejected.add(failed);
        entered = ready = false;
        entry = target = null;
    }

    boolean select(BlockPos3 feet, Terrain terrain) {
        onLand(feet);
        if (target != null) return true;
        if (west > east || north > south || rejected.size() >= 8) return false;
        int edgeX = clamp(feet.x, west, east), edgeZ = clamp(feet.z, north, south);
        if (!entered) {
            double distance = Math.hypot(edgeX - feet.x, edgeZ - feet.z);
            if (distance > 32) {
                // 中间路点落在宽河里时，继续沿前进方向找已加载的干岸。
                leg = Leg.TRAVEL;
                int limit = (int) Math.min(72, Math.ceil(distance));
                for (int step = 24; target == null; step = Math.min(step + 16, limit)) {
                    int x = feet.x + (int) Math.round(step * (edgeX - feet.x) / distance);
                    int z = feet.z + (int) Math.round(step * (edgeZ - feet.z) / distance);
                    target = chooseTravel(x, z, x-10, x+10, z-10, z+10, feet, terrain);
                    if (step == limit) break;
                }
            } else {
                leg = Leg.ENTRY;
                entry = chooseTravel(edgeX, edgeZ, west, east, north, south, feet, terrain);
                target = entry;
                if (entry != null) {
                    int surface = terrain.surfaceY(entry.x, entry.z);
                    int goalY = oreFace == null ? workY : Math.min(workY, oreFace.y + 1);
                    shaftEndY = surface > 0 ? Math.min(surface, goalY) : goalY;
                }
            }
        } else {
            if (feet.y == shaftEndY) {
                ready = true;
                return true;
            }
            int dy = clamp(shaftEndY - feet.y, -8, 8);
            int aimX = oreFace == null ? (west + east) / 2 : oreFace.x;
            int aimZ = oreFace == null ? (north + south) / 2 : oreFace.z;
            int x = clamp(feet.x + clamp(aimX - feet.x, -Math.abs(dy), Math.abs(dy)), west, east);
            int z = clamp(feet.z + clamp(aimZ - feet.z, -Math.abs(dy), Math.abs(dy)), north, south);
            int y = feet.y + dy;
            leg = dy > 0 ? Leg.ASCEND : Leg.DESCEND;
            double best = Double.POSITIVE_INFINITY;
            for (int sx = Math.max(west,x-5); sx <= Math.min(east,x+5); sx++) {
                for (int sz = Math.max(north,z-5); sz <= Math.min(south,z+5); sz++) {
                    double score = Math.hypot(sx-x, sz-z);
                    if (score < best && terrain.usableShaftFloor(sx,y,sz)) {
                        target = new BlockPos3(sx,y,sz);
                        best = score;
                    }
                }
            }
        }
        progress.reset();
        return target != null;
    }

    private BlockPos3 chooseTravel(int cx, int cz, int x0, int x1, int z0, int z1, BlockPos3 feet, Terrain terrain) {
        int limit = Math.max(Math.max(cx-x0,x1-cx), Math.max(cz-z0,z1-cz));
        for (int radius=0; radius<=limit; radius++) {
            BlockPos3 best = null;
            double bestScore = Double.POSITIVE_INFINITY;
            for (int x=Math.max(x0,cx-radius); x<=Math.min(x1,cx+radius); x++) {
                for (int z=Math.max(z0,cz-radius); z<=Math.min(z1,cz+radius); z++) {
                    if (Math.max(Math.abs(x-cx), Math.abs(z-cz)) != radius || excluded(x,z)) continue;
                    int y = leg == Leg.ENTRY ? terrain.entranceY(x,z) : terrain.travelY(x,z);
                    if (y < 1) continue;
                    BlockPos3 p = new BlockPos3(x,y,z);
                    double score = p.distSq(feet);
                    if (score < bestScore) { bestScore = score; best = p; }
                }
            }
            if (best != null) return best;
        }
        return null;
    }

    private boolean excluded(int x, int z) {
        for (BlockPos3 p : rejected) {
            if (Math.abs(x-p.x) <= 2 && Math.abs(z-p.z) <= 2) return true;
        }
        return false;
    }

    private static int clamp(int n, int lo, int hi) { return Math.max(lo, Math.min(hi,n)); }
}
