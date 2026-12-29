package com.gtnhrts.features.mining.automation;

import com.gtnhrts.world.BlockPos3;
import java.util.HashSet;
import java.util.Set;

/** 一条矿脉一次接近过程。先步行或开通道到入口，再在矿脉范围内升降。 */
final class MiningApproach {
    enum Leg { ENTRY, ASCEND, DESCEND }
    interface Terrain {
        int travelY(int x, int z);
        default int entranceY(int x, int z) { return travelY(x,z); }
        default int tunnelY(int x, int z) { return entranceY(x,z); }
        int surfaceY(int x, int z);
        boolean usableShaftFloor(int x, int y, int z);
    }

    private final int west, east, north, south, workY;
    private final Set<BlockPos3> rejected = new HashSet<>();
    private boolean entered;
    private boolean tunnel;
    private MiningArea tunnelBounds;
    boolean ready;
    private final TargetProgress progress = new TargetProgress();
    private int shaftEndY;
    private static final int MAX_DROP = 8;
    private int lowestY = Integer.MAX_VALUE;
    private int failedDescents;
    private final Set<BlockPos3> blockedLandings = new HashSet<>();

    private void observeDepth(int y) {
        if (y >= lowestY) return;
        lowestY = y;
        failedDescents = 0;
        blockedLandings.clear();
    }

    boolean retryDescent(BlockPos3 feet) {
        if (leg != Leg.DESCEND || target == null) return false;
        observeDepth(feet.y);
        blockedLandings.add(target);
        target = null;
        failedDescents++;
        return !exhausted();
    }

    boolean exhausted() { return failedDescents >= 4; }
    BlockPos3 entry, target;
    Leg leg;

    MiningApproach(int west, int eastExclusive, int north, int southExclusive, int workY) {
        this.west = west;
        this.east = eastExclusive - 1;
        this.north = north;
        this.south = southExclusive - 1;
        this.workY = Math.min(254, workY);
    }

    boolean digging() { return tunnel || leg == Leg.ASCEND || leg == Leg.DESCEND; }

    boolean tryTunnel() {
        if (target == null || digging()) return false;
        tunnel = true;
        entry = target = null;
        return true;
    }

    MiningArea tunnelBounds() {
        return tunnel && target != null ? tunnelBounds : null;
    }

    boolean stalled(BlockPos3 feet, float damage) {
        return progress.stalled(feet, target, damage);
    }

    void arrived() {
        if (leg == Leg.ENTRY) entered = true;
        if (leg == Leg.DESCEND && target != null) observeDepth(target.y);
        tunnel = false;
        target = null;
    }

    boolean atEntrance() { return entered; }

    void onLand(BlockPos3 feet) {
        if (entered && (feet.x < west || feet.x > east || feet.z < north || feet.z > south)) {
            entered = ready = false;
            entry = target = null;
        }
    }

    void reject() {
        BlockPos3 failed = entry != null ? entry : target;
        if (failed != null) rejected.add(failed);
        tunnel = false;
        entered = ready = false;
        entry = target = null;
    }

    boolean select(BlockPos3 feet, Terrain terrain) {
        if (exhausted()) return false;
        onLand(feet);
        if (target != null) return true;
        if (west > east || north > south || rejected.size() >= 8) return false;
        int edgeX = clamp(feet.x, west, east), edgeZ = clamp(feet.z, north, south);
        if (!entered) {
            selectHorizontal(feet, terrain, edgeX, edgeZ);
            if (target == null && !tunnel) {
                tunnel = true;
                selectHorizontal(feet, terrain, edgeX, edgeZ);
            }
            if (tunnel && target != null) {
                tunnelBounds = new MiningArea(Math.min(feet.x, target.x) - 2, Math.max(feet.x, target.x) + 3,
                        Math.min(feet.z, target.z) - 2, Math.max(feet.z, target.z) + 3,
                        Math.min(feet.y, target.y), Math.min(255, Math.max(feet.y, target.y) + 2));
            }
        } else {
            if (feet.y == shaftEndY) {
                ready = true;
                return true;
            }
            int dy = shaftEndY - feet.y;
            leg = dy > 0 ? Leg.ASCEND : Leg.DESCEND;
            if (dy > 0) {
                target = chooseShaftLanding(feet, terrain, dy);
            } else {
                observeDepth(feet.y);
                int drop = Math.min(-dy, MAX_DROP);
                if (failedDescents > 0) drop = Math.max(1, drop >> failedDescents);
                for (; drop > 0 && target == null; drop--) target = chooseShaftLanding(feet, terrain, -drop);
            }
        }
        progress.reset();
        return target != null;
    }

    private BlockPos3 chooseShaftLanding(BlockPos3 feet, Terrain terrain, int dy) {
        int run = Math.abs(dy);
        int x = clamp(feet.x + clamp((west + east) / 2 - feet.x, -run, run), west, east);
        int z = clamp(feet.z + clamp((north + south) / 2 - feet.z, -run, run), north, south);
        int y = feet.y + dy;
        double best = Double.POSITIVE_INFINITY;
        BlockPos3 landing = null;
        for (int sx = west; sx <= east; sx++) {
            for (int sz = north; sz <= south; sz++) {
                double distance = Math.hypot(sx-x, sz-z);
                if (dy < 0) {
                    // 一格水平步距配一格下降，接近边界时折返。避免把脚下竖井选成楼梯终点。
                    int horizontal = Math.abs(sx - feet.x) + Math.abs(sz - feet.z);
                    if (horizontal == 0 || horizontal > run + 2) continue;
                    distance += 3 * Math.abs(run - horizontal);
                }
                if (distance < best && terrain.usableShaftFloor(sx,y,sz)) {
                    var candidate = new BlockPos3(sx,y,sz);
                    if (blockedLandings.contains(candidate)) continue;
                    landing = candidate;
                    best = distance;
                }
            }
        }
        return landing;
    }

    private void selectHorizontal(BlockPos3 feet, Terrain terrain, int edgeX, int edgeZ) {
        leg = Leg.ENTRY;
        entry = chooseEntrance(edgeX, edgeZ, feet, terrain);
        target = entry;
        if (entry != null) {
            int surface = terrain.surfaceY(entry.x, entry.z);
            shaftEndY = surface > 0 ? Math.min(surface, workY) : workY;
        }
    }

    private BlockPos3 chooseEntrance(int cx, int cz, BlockPos3 feet, Terrain terrain) {
        int limit = Math.max(Math.max(cx-west,east-cx), Math.max(cz-north,south-cz));
        BlockPos3 nearbyAlternative = null;
        for (int radius=0; radius<=limit; radius++) {
            BlockPos3 best = null;
            double bestScore = Double.POSITIVE_INFINITY;
            for (int x=Math.max(west,cx-radius); x<=Math.min(east,cx+radius); x++) {
                for (int z=Math.max(north,cz-radius); z<=Math.min(south,cz+radius); z++) {
                    if (Math.max(Math.abs(x-cx), Math.abs(z-cz)) != radius) continue;
                    int y = tunnel ? terrain.tunnelY(x,z) : terrain.entranceY(x,z);
                    if (y < 1) continue;
                    BlockPos3 p = new BlockPos3(x,y,z);
                    if (rejected.contains(p)) continue;
                    if (nearRejected(p)) {
                        if (nearbyAlternative == null || p.distSq(feet) < nearbyAlternative.distSq(feet)) {
                            nearbyAlternative = p;
                        }
                        continue;
                    }
                    double score = p.distSq(feet);
                    if (score < bestScore) { bestScore = score; best = p; }
                }
            }
            if (best != null) return best;
        }
        return nearbyAlternative;
    }

    private boolean nearRejected(BlockPos3 candidate) {
        for (BlockPos3 p : rejected) {
            if (Math.abs(candidate.x-p.x) <= 2 && Math.abs(candidate.y-p.y) <= 2 && Math.abs(candidate.z-p.z) <= 2) return true;
        }
        return false;
    }

    private static int clamp(int n, int lo, int hi) { return Math.max(lo, Math.min(hi,n)); }
}
