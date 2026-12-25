package com.gtnhrts.rts.autocore.interact;

import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.nav.NavAabb;
import com.gtnhrts.rts.autocore.nav.NavBlock;
import com.gtnhrts.rts.autocore.nav.NavCollision;
import com.gtnhrts.rts.autocore.nav.NavMoveGenerator;
import com.gtnhrts.rts.autocore.nav.NavWorld;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stateless pure target-face, click-point, reach and local standing planner. It consumes P039
 * collision/standing support validation; never moves, clicks, opens, reserves or reads a live world.
 */
public final class TargetReachabilityPlanner {
    private static final double EPS = 1.0e-7d;
    private static final String LIQUID_TAG = "rts:liquid";

    private record Safe(NavMoveGenerator.State state, int dx, int dy, int dz, double baseCost) { }

    private record Region(int index, BlockFace face, double uMin, double uMax, double vMin, double vMax) { }

    private record Click(AimRay ray, double eyeReach) { }

    public ReachabilityVerdict resolve(WorldSnapshot view, TargetReachRequest request, BlockFace preferredFace,
            ReachPolicy policy) {
        if (view == null || request == null || policy == null) throw new IllegalArgumentException("resolve input");
        LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
        List<BlockFace> tried = new ArrayList<>();
        WorldPos targetPos = request.target();
        BlockPos target = targetPos.pos();
        if (targetPos.dimension() != view.dimension()) {
            evidence.put("reason", "dimensionMismatch");
            return ReachabilityVerdict.failure("RTS-INT-007", evidence, tried);
        }
        if (!request.shape().pos().equals(targetPos)) {
            evidence.put("reason", "shapePositionMismatch");
            return ReachabilityVerdict.failure("RTS-INT-007", evidence, tried);
        }
        Map<BlockPos, BlockView> byPos = new LinkedHashMap<>();
        BlockView targetView = null;
        for (BlockView block : view.blocks()) {
            if (block.pos().equals(target)) targetView = block;
            byPos.putIfAbsent(block.pos(), block);
        }
        if (targetView == null || !targetView.loaded()) {
            evidence.put("reason", targetView == null ? "targetAbsent" : "targetUnloaded");
            evidence.put("stand.count", "0");
            return ReachabilityVerdict.failure("RTS-INT-001", evidence, tried);
        }
        if (view.observation().worldRevision() != view.revision()
                || view.observation().observedAtTick() != view.tick() || !trusted(view.observation().confidence())
                || targetView.observation().worldRevision() != view.revision()
                || targetView.observation().observedAtTick() != view.tick()
                || !trusted(targetView.observation().confidence())) {
            evidence.put("reason", "staleOrUnconfirmedObservation");
            return ReachabilityVerdict.failure("RTS-INT-007", evidence, tried);
        }
        if (!request.shape().clickable()) {
            evidence.put("reason", "noClickShape");
            evidence.put("stand.count", "0");
            return ReachabilityVerdict.failure("RTS-INT-016", evidence, tried);
        }
        NavWorld world;
        try {
            world = compile(view, request, byPos);
        } catch (RuntimeException invalidModel) {
            evidence.put("reason", "modelInvalid");
            return ReachabilityVerdict.failure("RTS-INT-007", evidence, tried);
        }
        NavMoveGenerator generator = new NavMoveGenerator(world, MovementPolicy.standard(), false);
        List<Safe> safe = safeStates(view, request, policy, generator, byPos);
        evidence.put("stand.count", Integer.toString(safe.size()));
        if (safe.isEmpty()) {
            evidence.put("reason", "noSafeStanding");
            return ReachabilityVerdict.failure("RTS-INT-002", evidence, tried);
        }
        long effectiveMm = policy.effectiveReachMm(request.maxReachMm());
        List<BlockFace> order = faceOrder(preferredFace, policy.maxFaceCandidates());
        int blockedFaces = 0;
        for (BlockFace face : order) {
            tried.add(face);
            if (regions(request.shape(), face, policy.edgeInsetBlocks()).isEmpty()) continue;
            List<StandingSpot> accepted = new ArrayList<>();
            for (Safe candidate : safe) {
                Click click = click(view, request.shape(), face, candidate, policy);
                if (click == null || click.eyeReach() * 1000.0d > effectiveMm + 1.0e-6d) continue;
                if (!visible(view, request.shape(), target, face, click.ray(), byPos)) continue;
                double cost = candidate.baseCost() + (face == preferredFace ? 0.0d : 0.5d);
                accepted.add(new StandingSpot(new WorldPos(view.dimension(), candidate.state().pos()),
                        facing(target, candidate.state()), click.ray().aimX(), click.ray().aimY(),
                        click.ray().aimZ(), click.eyeReach(), cost));
            }
            accepted.sort(Comparator.comparingDouble(StandingSpot::cost)
                    .thenComparingInt(s -> s.feet().pos().x()).thenComparingInt(s -> s.feet().pos().y())
                    .thenComparingInt(s -> s.feet().pos().z()).thenComparingInt(s -> face.ordinal()));
            if (!accepted.isEmpty()) {
                List<StandingSpot> capped = List.copyOf(accepted.subList(0,
                        Math.min(policy.maxStandingCandidates(), accepted.size())));
                evidence.put("face", face.name());
                evidence.put("face.fallback", Boolean.toString(preferredFace != null && face != preferredFace));
                evidence.put("reach.mm", Long.toString(effectiveMm));
                evidence.put("tried.faces", joinFaces(tried));
                evidence.put("ray.blocked", "false");
                return new ReachabilityVerdict("", evidence, tried, capped.get(0), capped);
            }
            blockedFaces++;
        }
        evidence.put("reach.mm", Long.toString(effectiveMm));
        evidence.put("tried.faces", joinFaces(tried));
        evidence.put("ray.blocked", Boolean.toString(blockedFaces > 0));
        evidence.put("reason", "noReachableClickPoint");
        return ReachabilityVerdict.failure("RTS-INT-003", evidence, tried);
    }

    /**
     * Local safe positions that currently reach at least one clickable face, across faces. Positions
     * are deduplicated by feet and ranked by base cost (no preferred-face bonus), then coordinates.
     */
    public List<StandingSpot> standingSpots(WorldSnapshot view, TargetReachRequest request, ReachPolicy policy) {
        if (view == null || request == null || policy == null) throw new IllegalArgumentException("standing input");
        LinkedHashMap<BlockPos, StandingSpot> unique = new LinkedHashMap<>();
        ReachPolicy oneFace = new ReachPolicy(policy.maxReachMm(), policy.eyeHeightBlocks(),
                policy.horizontalRadius(), policy.verticalRadius(), policy.maxStandingCandidates(), 1,
                policy.edgeInsetBlocks());
        for (BlockFace face : BlockFace.values()) {
            if (unique.size() >= policy.maxStandingCandidates()) break;
            ReachabilityVerdict verdict = resolve(view, request, face, oneFace);
            if (!verdict.success()) continue;
            for (StandingSpot spot : verdict.candidates()) {
                StandingSpot existing = unique.get(spot.feet().pos());
                if (existing == null || spot.cost() < existing.cost()) unique.put(spot.feet().pos(), spot);
            }
        }
        List<StandingSpot> out = new ArrayList<>(unique.values());
        out.sort(Comparator.comparingDouble(StandingSpot::cost)
                .thenComparingInt(s -> s.feet().pos().x()).thenComparingInt(s -> s.feet().pos().y())
                .thenComparingInt(s -> s.feet().pos().z()).thenComparingInt(s -> s.facing().ordinal()));
        return List.copyOf(out.subList(0, Math.min(policy.maxStandingCandidates(), out.size())));
    }

    private static boolean trusted(Confidence confidence) {
        return confidence == Confidence.OBSERVED || confidence == Confidence.CONFIRMED;
    }

    private static NavWorld compile(WorldSnapshot view, TargetReachRequest request,
            Map<BlockPos, BlockView> byPos) {
        List<NavBlock> blocks = new ArrayList<>();
        BlockPos target = request.target().pos();
        for (BlockView block : byPos.values()) {
            BlockPos pos = block.pos();
            if (!block.loaded()) {
                blocks.add(new NavBlock(pos, false, List.of(), false, false, false, false, false, false,
                        block.blockId()));
            } else if (pos.equals(target)) {
                List<NavAabb> boxes = localCollision(request.shape().collisionBoxes(), pos);
                blocks.add(new NavBlock(pos, true, boxes, false, false, false, false, false, false,
                        block.blockId()));
            } else if (block.tags().contains(LIQUID_TAG)) {
                blocks.add(new NavBlock(pos, true, List.of(), false, false, false, true, false, false,
                        block.blockId()));
            } else if (block.passable()) {
                blocks.add(new NavBlock(pos, true, List.of(), false, false, false, false, false, false,
                        block.blockId()));
            } else {
                blocks.add(new NavBlock(pos, true, List.of(new NavAabb(0, 0, 0, 1, 1, 1)), false, false,
                        false, false, false, false, block.blockId()));
            }
        }
        return new NavWorld(view.revision(), view.dimension(), blocks);
    }

    private static List<NavAabb> localCollision(List<Aabb> boxes, BlockPos pos) {
        List<NavAabb> out = new ArrayList<>();
        for (Aabb box : boxes) {
            if (box.maxX() - box.minX() <= 0.0d || box.maxY() - box.minY() <= 0.0d
                    || box.maxZ() - box.minZ() <= 0.0d) continue;
            out.add(new NavAabb(box.minX() - pos.x(), box.minY() - pos.y(), box.minZ() - pos.z(),
                    box.maxX() - pos.x(), box.maxY() - pos.y(), box.maxZ() - pos.z()));
        }
        return out;
    }

    private static List<Safe> safeStates(WorldSnapshot view, TargetReachRequest request, ReachPolicy policy,
            NavMoveGenerator generator, Map<BlockPos, BlockView> byPos) {
        BlockPos target = request.target().pos();
        List<Safe> safe = new ArrayList<>();
        for (NavMoveGenerator.State state : generator.standingStates()) {
            if (Math.abs(state.feetY() - Math.rint(state.feetY())) > EPS) continue;
            int dx = state.x() - target.x();
            int dy = (int) Math.rint(state.feetY()) - target.y();
            int dz = state.z() - target.z();
            if (Math.abs(dx) > policy.horizontalRadius() || Math.abs(dz) > policy.horizontalRadius()
                    || Math.abs(dy) > policy.verticalRadius()) continue;
            NavAabb body = NavCollision.playerBox(state.x(), state.feetY(), state.z());
            Aabb absoluteBody = new Aabb(body.minX(), body.minY(), body.minZ(), body.maxX(), body.maxY(), body.maxZ());
            boolean bad = false;
            // Explicit full target collision test catches boxes not contained in their own cell
            // (P039 per-cell collision folds boxes by owning block; target shape is authoritative).
            for (Aabb targetBox : request.shape().collisionBoxes()) {
                if (absoluteBody.intersects(targetBox)) {
                    bad = true;
                    break;
                }
            }
            if (bad) continue;
            for (Aabb entity : request.shape().entityBoxes()) {
                if (absoluteBody.intersects(entity)) {
                    bad = true;
                    break;
                }
            }
            if (bad) continue;
            int minX = (int) Math.floor(absoluteBody.minX());
            int maxX = (int) Math.floor(Math.nextDown(absoluteBody.maxX()));
            int minY = (int) Math.floor(absoluteBody.minY());
            int maxY = (int) Math.floor(Math.nextDown(absoluteBody.maxY()));
            int minZ = (int) Math.floor(absoluteBody.minZ());
            int maxZ = (int) Math.floor(Math.nextDown(absoluteBody.maxZ()));
            for (int x = minX; x <= maxX && !bad; x++) {
                for (int y = minY; y <= maxY && !bad; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockView block = byPos.get(new BlockPos(x, y, z));
                        if (block != null && block.tags().contains(LIQUID_TAG)) {
                            bad = true;
                            break;
                        }
                    }
                }
            }
            if (bad) continue;
            double base = Math.sqrt((double) dx * dx + (double) dz * dz) + 0.25d * Math.abs(dy);
            safe.add(new Safe(state, dx, dy, dz, base));
        }
        safe.sort(Comparator.comparingDouble(Safe::baseCost)
                .thenComparingInt(s -> s.state().x()).thenComparingInt(s -> s.state().floorY())
                .thenComparingInt(s -> s.state().z()));
        return safe;
    }

    private static List<BlockFace> faceOrder(BlockFace preferredFace, int limit) {
        List<BlockFace> order = new ArrayList<>();
        if (preferredFace != null) order.add(preferredFace);
        for (BlockFace face : BlockFace.values()) {
            if (face != preferredFace && order.size() < limit) order.add(face);
        }
        if (order.size() > limit) return List.copyOf(order.subList(0, limit));
        return order;
    }

    private static List<Region> regions(BlockShape shape, BlockFace face, double inset) {
        List<Region> out = new ArrayList<>();
        for (int i = 0; i < shape.clickBoxes().size(); i++) {
            Aabb box = shape.clickBoxes().get(i);
            double u1;
            double u2;
            double v1;
            double v2;
            switch (face) {
                case DOWN, UP -> {
                    u1 = box.minX() + inset;
                    u2 = box.maxX() - inset;
                    v1 = box.minZ() + inset;
                    v2 = box.maxZ() - inset;
                }
                case NORTH, SOUTH -> {
                    u1 = box.minX() + inset;
                    u2 = box.maxX() - inset;
                    v1 = box.minY() + inset;
                    v2 = box.maxY() - inset;
                }
                case WEST, EAST -> {
                    u1 = box.minZ() + inset;
                    u2 = box.maxZ() - inset;
                    v1 = box.minY() + inset;
                    v2 = box.maxY() - inset;
                }
                default -> throw new IllegalArgumentException("face");
            }
            if (u1 <= u2 + 1.0e-12d && v1 <= v2 + 1.0e-12d) {
                out.add(new Region(i, face, u1, u2, v1, v2));
            }
        }
        return out;
    }

    private static Click click(WorldSnapshot view, BlockShape shape, BlockFace face, Safe candidate,
            ReachPolicy policy) {
        double eyeX = candidate.state().x() + 0.5d;
        double eyeY = candidate.state().feetY() + policy.eyeHeightBlocks();
        double eyeZ = candidate.state().z() + 0.5d;
        Region best = null;
        double bestX = 0.0d;
        double bestY = 0.0d;
        double bestZ = 0.0d;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (Region region : regions(shape, face, policy.edgeInsetBlocks())) {
            Aabb box = shape.clickBoxes().get(region.index());
            double x;
            double y;
            double z;
            switch (face) {
                case DOWN -> {
                    x = clamp(eyeX, region.uMin(), region.uMax());
                    y = box.minY();
                    z = clamp(eyeZ, region.vMin(), region.vMax());
                }
                case UP -> {
                    x = clamp(eyeX, region.uMin(), region.uMax());
                    y = box.maxY();
                    z = clamp(eyeZ, region.vMin(), region.vMax());
                }
                case NORTH -> {
                    x = clamp(eyeX, region.uMin(), region.uMax());
                    y = clamp(eyeY, region.vMin(), region.vMax());
                    z = box.minZ();
                }
                case SOUTH -> {
                    x = clamp(eyeX, region.uMin(), region.uMax());
                    y = clamp(eyeY, region.vMin(), region.vMax());
                    z = box.maxZ();
                }
                case WEST -> {
                    x = box.minX();
                    y = clamp(eyeY, region.vMin(), region.vMax());
                    z = clamp(eyeZ, region.uMin(), region.uMax());
                }
                case EAST -> {
                    x = box.maxX();
                    y = clamp(eyeY, region.vMin(), region.vMax());
                    z = clamp(eyeZ, region.uMin(), region.uMax());
                }
                default -> throw new IllegalArgumentException("face");
            }
            double dx = x - eyeX;
            double dy = y - eyeY;
            double dz = z - eyeZ;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= 1.0e-18d) continue;
            if (d2 < bestDistance - 1.0e-12d) {
                best = region;
                bestX = x;
                bestY = y;
                bestZ = z;
                bestDistance = d2;
            }
        }
        if (best == null) return null;
        try {
            return new Click(new AimRay(eyeX, eyeY, eyeZ, bestX, bestY, bestZ), Math.sqrt(bestDistance));
        } catch (IllegalArgumentException degenerate) {
            return null;
        }
    }

    private static boolean visible(WorldSnapshot view, BlockShape shape, BlockPos target, BlockFace expected,
            AimRay ray, Map<BlockPos, BlockView> byPos) {
        Optional<AimRay.Hit> hit = ray.firstHit(shape);
        if (hit.isEmpty() || hit.get().face() == null) return false;
        // The first clicked target face must be exactly the planned face and at the click point.
        if (hit.get().face() != expected) return false;
        if (Math.abs(hit.get().distance() - ray.distance()) > 2.0e-4d) return false;
        double dx = ray.dx();
        double dy = ray.dy();
        double dz = ray.dz();
        double stop = Math.min(hit.get().distance(), ray.distance());
        for (double distance = 0.01d; distance < stop - 1.0e-6d; distance += 0.02d) {
            BlockPos cell = new BlockPos((int) Math.floor(ray.eyeX() + dx * distance),
                    (int) Math.floor(ray.eyeY() + dy * distance),
                    (int) Math.floor(ray.eyeZ() + dz * distance));
            if (cell.equals(target)) continue;
            BlockView block = byPos.get(cell);
            if (block == null || !block.loaded()) return false;
            if (block.blocksSight()) return false;
        }
        return true;
    }

    private static BlockFace facing(BlockPos target, NavMoveGenerator.State feet) {
        int dx = target.x() - feet.x();
        int dz = target.z() - feet.z();
        if (dx == 0 && dz == 0) return BlockFace.NORTH;
        if (Math.abs(dx) >= Math.abs(dz)) return dx > 0 ? BlockFace.EAST : BlockFace.WEST;
        return dz > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String joinFaces(List<BlockFace> faces) {
        StringBuilder builder = new StringBuilder();
        for (BlockFace face : faces) {
            if (builder.length() > 0) builder.append(',');
            builder.append(face.name());
        }
        return builder.toString();
    }
}
