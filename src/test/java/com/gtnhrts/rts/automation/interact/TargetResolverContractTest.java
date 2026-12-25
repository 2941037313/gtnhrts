package com.gtnhrts.rts.automation.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.MoveKind;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.MachineView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.Aabb;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.automation.interact.target.DefaultTargetResolver;
import com.gtnhrts.rts.automation.interact.target.DefaultTargetTypeClassifier;
import com.gtnhrts.rts.automation.interact.target.P029TargetShapeSource;
import com.gtnhrts.rts.automation.interact.target.TargetResolvePolicy;
import com.gtnhrts.rts.automation.interact.target.TargetShapeSource;
import com.gtnhrts.rts.automation.world.BlockCollision;
import com.gtnhrts.rts.automation.world.Box;
import com.gtnhrts.rts.automation.world.EntityOccupancy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class TargetResolverContractTest {
    private static final Observation OBS = new Observation(5L, 7L, "test", Confidence.OBSERVED);
    private static final WorldPos TARGET = new WorldPos(0, new BlockPos(0, 65, 0));
    private static final WorldPos FEET = new WorldPos(0, new BlockPos(0, 65, -2));
    private static final Aabb CUBE = new Aabb(0, 65, 0, 1, 66, 1);

    private static BlockView blockView(int x, int y, int z, String id, boolean loaded, boolean passable, boolean sight) {
        Set<String> tags = id.equals("minecraft:air") ? Set.of("rts:air", "rts:replaceable") : Set.of();
        Observation obs = loaded ? OBS : new Observation(5L, 7L, "unloaded", Confidence.UNKNOWN);
        return new BlockView(new BlockPos(x, y, z), id, "m0", loaded, passable, loaded && !passable, sight,
                loaded && !passable, passable, tags, obs);
    }

    private static final class Scene {
        final Map<BlockPos, BlockView> blocks = new java.util.LinkedHashMap<>();
        final List<MachineView> machines = new ArrayList<>();
        Scene() {
            for (int x = -6; x <= 6; x++) {
                for (int z = -6; z <= 6; z++) {
                    blocks.put(new BlockPos(x, 64, z), blockView(x, 64, z, "minecraft:stone", true, false, true));
                    for (int y = 65; y <= 67; y++) {
                        if (x == 0 && y == 65 && z == 0) continue;
                        blocks.put(new BlockPos(x, y, z), blockView(x, y, z, "minecraft:air", true, true, false));
                    }
                }
            }
            blocks.put(TARGET.pos(), blockView(0, 65, 0, "test:machine", true, false, true));
        }
        Scene put(BlockView value) {
            blocks.put(value.pos(), value);
            return this;
        }
        WorldSnapshot view() {
            return snapshot(OBS);
        }
        WorldSnapshot snapshot(Observation obs) {
            return new WorldSnapshot(7L, 0, 5L, obs,
                    new PlayerView(new WorldPos(0, new BlockPos(0, 66, -2)), FEET,
                            BlockFace.SOUTH, true, false, 0L), new ArrayList<>(blocks.values()), new ArrayList<>(machines));
        }
    }

    private static BlockShape fullShape() {
        return new BlockShape(TARGET, List.of(CUBE), List.of(CUBE), List.of());
    }

    private static WorldSnapshot blockedWestView() {
        Scene scene = new Scene();
        for (int z = -4; z <= 4; z++) for (int y = 65; y <= 67; y++)
            scene.put(blockView(-1, y, z, "minecraft:stone", true, false, true));
        return scene.view();
    }

    private static MovementPolicy navPolicy() {
        return new MovementPolicy(EnumSet.allOf(MoveKind.class), 20000, 250L, 3, 40, 1.5, true);
    }

    @Test
    void defaultResolverReturnsInjectedTypeFaceAndShowsFallbackEvidence() {
        AtomicInteger reads = new AtomicInteger();
        TargetShapeSource source = (view, target) -> {
            reads.incrementAndGet();
            return Optional.of(fullShape());
        };
        DefaultTargetResolver resolver = new DefaultTargetResolver(TargetResolvePolicy.defaults(source));
        WorldSnapshot view = new Scene().view();
        var first = resolver.resolveDetailed(view, FEET, TARGET.pos(), BlockFace.WEST);
        assertTrue(first.verdict().success(), first.verdict().code() + " " + first.verdict().evidence());
        assertTrue(first.target().isPresent());
        assertEquals(TARGET, first.target().get().pos());
        assertEquals(BlockFace.WEST, first.target().get().face());
        assertEquals("test:machine", first.target().get().expectedType());
        assertEquals(4500L, first.target().get().maxReachMm());
        assertTrue(first.target().get().requiredCapabilities().isEmpty());
        assertEquals(1, reads.get(), "one shape read per resolution");
        assertEquals(first.target(), resolver.resolve(view, FEET, TARGET.pos(), BlockFace.WEST));
        assertEquals(2, reads.get(), "no cross-call cache; next call reads once again");
        assertEquals("WEST", first.verdict().evidence().get("face"));
        assertEquals("false", first.verdict().evidence().get("face.fallback"));
        WorldSnapshot blocked = blockedWestView();
        var fallback = resolver.resolveDetailed(blocked, FEET, TARGET.pos(), BlockFace.WEST);
        assertTrue(fallback.verdict().success(), fallback.verdict().code() + " " + fallback.verdict().evidence());
        assertTrue(fallback.target().isPresent());
        assertFalse(fallback.target().get().face() == BlockFace.WEST);
        assertEquals("true", fallback.verdict().evidence().get("face.fallback"));
        assertEquals(BlockFace.WEST, fallback.verdict().triedFaces().get(0));
        assertEquals(3, reads.get());
    }

    @Test
    void resolveChecksOriginDimensionRevisionObservationBeforeShapeRead() {
        AtomicInteger reads = new AtomicInteger();
        TargetShapeSource source = (view, target) -> {
            reads.incrementAndGet();
            return Optional.of(fullShape());
        };
        DefaultTargetResolver resolver = new DefaultTargetResolver(source);
        WorldSnapshot view = new Scene().view();
        var wrongOrigin = resolver.resolveDetailed(view, new WorldPos(0, new BlockPos(1, 65, -2)),
                TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", wrongOrigin.verdict().code());
        assertEquals("originMismatch", wrongOrigin.verdict().evidence().get("reason"));
        assertTrue(wrongOrigin.target().isEmpty());
        var wrongDimension = resolver.resolveDetailed(view, new WorldPos(1, new BlockPos(0, 65, -2)),
                TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", wrongDimension.verdict().code());
        Observation stale = new Observation(5L, 6L, "stale", Confidence.OBSERVED);
        var staleResult = resolver.resolveDetailed(new Scene().snapshot(stale), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", staleResult.verdict().code());
        assertEquals("staleOrUnconfirmedObservation", staleResult.verdict().evidence().get("reason"));
        Scene staleScene = new Scene();
        BlockView fresh = blockView(0, 65, 0, "test:machine", true, false, true);
        staleScene.put(new BlockView(fresh.pos(), fresh.blockId(), fresh.stateKey(), true, false, true, true,
                true, false, Set.of(), new Observation(5L, 8L, "newer", Confidence.OBSERVED)));
        var oldTarget = resolver.resolveDetailed(staleScene.snapshot(OBS), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", oldTarget.verdict().code());
        assertEquals("targetObservationMismatch", oldTarget.verdict().evidence().get("reason"));
        assertEquals(0, reads.get(), "stale/invalid origin never calls shape source");
        assertTrue(resolver.standingSpots(new Scene().snapshot(stale),
                new com.gtnhrts.rts.api.interact.InteractionTarget(TARGET, BlockFace.WEST, "test:machine",
                        Set.of(), 4500L), navPolicy()).isEmpty());
        assertEquals(0, reads.get());
    }

    @Test
    void missingUnloadedTargetAndMissingShapeUseDistinctFailClosedCodes() {
        AtomicInteger reads = new AtomicInteger();
        TargetShapeSource source = (view, target) -> {
            reads.incrementAndGet();
            return Optional.of(fullShape());
        };
        DefaultTargetResolver resolver = new DefaultTargetResolver(source);
        Scene missing = new Scene();
        missing.blocks.remove(TARGET.pos());
        var absent = resolver.resolveDetailed(missing.view(), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-001", absent.verdict().code());
        assertEquals("targetAbsent", absent.verdict().evidence().get("reason"));
        Scene unloaded = new Scene().put(blockView(0, 65, 0, "", false, false, false));
        var unknown = resolver.resolveDetailed(unloaded.snapshot(new Observation(5L, 7L, "partial",
                Confidence.UNKNOWN)), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-001", unknown.verdict().code());
        assertEquals("targetUnloaded", unknown.verdict().evidence().get("reason"));
        assertEquals(0, reads.get());
        DefaultTargetResolver noShape = new DefaultTargetResolver((view, target) -> {
            reads.incrementAndGet();
            return Optional.empty();
        });
        var unavailable = noShape.resolveDetailed(new Scene().view(), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", unavailable.verdict().code());
        assertEquals("shapeUnavailable", unavailable.verdict().evidence().get("reason"));
        assertEquals(1, reads.get());
        DefaultTargetResolver throwsRaw = new DefaultTargetResolver((view, target) -> {
            throw new IllegalStateException("secret shape exception text");
        });
        var error = throwsRaw.resolveDetailed(new Scene().view(), FEET, TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", error.verdict().code());
        assertEquals("shapeReadFailed", error.verdict().evidence().get("reason"));
        assertFalse(error.verdict().toString().contains("secret"));
        TargetShapeSource wrongPos = (view, target) -> Optional.of(new BlockShape(new WorldPos(0, new BlockPos(9, 9, 9)),
                List.of(CUBE), List.of(CUBE), List.of()));
        var mismatch = new DefaultTargetResolver(wrongPos).resolveDetailed(new Scene().view(), FEET,
                TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-007", mismatch.verdict().code());
        assertEquals("shapePositionMismatch", mismatch.verdict().evidence().get("reason"));
    }

    @Test
    void classifierAndCapabilityGatesUseInjectionAndNeverGuessContainerType() {
        AtomicInteger reads = new AtomicInteger();
        TargetShapeSource source = (view, target) -> {
            reads.incrementAndGet();
            return Optional.of(fullShape());
        };
        TargetResolvePolicy noType = new TargetResolvePolicy(source, (view, target) -> Optional.empty(),
                ReachPolicy.defaults(), Set.of(), Set.of());
        var missingType = new DefaultTargetResolver(noType).resolveDetailed(new Scene().view(), FEET,
                TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-016", missingType.verdict().code());
        assertEquals("expectedTypeUnavailable", missingType.verdict().evidence().get("reason"));
        TargetResolvePolicy incapable = new TargetResolvePolicy(source, new DefaultTargetTypeClassifier(),
                ReachPolicy.defaults(), Set.of("openWindow"), Set.of("useItem"));
        var cap = new DefaultTargetResolver(incapable).resolveDetailed(new Scene().view(), FEET,
                TARGET.pos(), BlockFace.WEST);
        assertEquals("RTS-INT-016", cap.verdict().code());
        assertEquals("capabilityUnsupported", cap.verdict().evidence().get("reason"));
        assertTrue(cap.target().isEmpty());
        assertEquals(0, reads.get(), "unsupported type/capability never reads geometry");
        TargetResolvePolicy capable = new TargetResolvePolicy(source, new DefaultTargetTypeClassifier(),
                ReachPolicy.defaults(), Set.of("openWindow"), Set.of("openWindow", "useItem"));
        DefaultTargetResolver resolver = new DefaultTargetResolver(capable);
        var ok = resolver.resolveDetailed(new Scene().view(), FEET, TARGET.pos(), BlockFace.WEST);
        assertTrue(ok.target().isPresent());
        assertEquals(Set.of("openWindow"), ok.target().get().requiredCapabilities());
        assertThrows(UnsupportedOperationException.class, () -> ok.target().get().requiredCapabilities().clear());
        assertEquals(1, reads.get());
        Scene machine = new Scene();
        machine.machines.add(new MachineView(TARGET, "gregtech:machine.controller", 1, TriState.YES,
                TriState.NO, TriState.YES, OBS));
        assertEquals(Optional.of("gregtech:machine.controller"),
                new DefaultTargetTypeClassifier().expectedType(machine.view(), TARGET.pos()));
        assertEquals(Optional.of("test:machine"),
                new DefaultTargetTypeClassifier().expectedType(new Scene().view(), TARGET.pos()));
        assertEquals(Optional.empty(), new DefaultTargetTypeClassifier().expectedType(new Scene().view(),
                new BlockPos(99, 99, 99)));
        assertThrows(IllegalArgumentException.class, () -> new TargetResolvePolicy(null,
                new DefaultTargetTypeClassifier(), ReachPolicy.defaults(), Set.of(), Set.of()));
    }

    @Test
    void standingSpotsUsesResolvedTargetFaceOnlyAndIgnoresMovementExecutionRules() {
        AtomicInteger reads = new AtomicInteger();
        TargetShapeSource source = (view, target) -> {
            reads.incrementAndGet();
            return Optional.of(fullShape());
        };
        DefaultTargetResolver resolver = new DefaultTargetResolver(source);
        WorldSnapshot view = new Scene().view();
        var resolved = resolver.resolve(view, FEET, TARGET.pos(), BlockFace.WEST).orElseThrow();
        assertEquals(1, reads.get());
        List<StandingSpot> spots = resolver.standingSpots(view, resolved, navPolicy());
        assertEquals(2, reads.get(), "one shape read in standingSpots");
        assertFalse(spots.isEmpty());
        assertTrue(spots.size() <= 8);
        assertEquals(new BlockPos(-1, 65, 0), spots.get(0).feet().pos());
        assertEquals(1.0d, spots.get(0).cost(), 0.000001d);
        for (int i = 1; i < spots.size(); i++) assertTrue(spots.get(i - 1).cost() <= spots.get(i).cost());
        for (StandingSpot spot : spots) {
            int towardX = -spot.feet().pos().x();
            int towardZ = -spot.feet().pos().z();
            BlockFace expected = Math.abs(towardX) >= Math.abs(towardZ)
                    ? (towardX > 0 ? BlockFace.EAST : BlockFace.WEST)
                    : (towardZ > 0 ? BlockFace.SOUTH : BlockFace.NORTH);
            assertEquals(expected, spot.facing(), "facing follows feet-to-target horizontal dominant axis");
        }
        var wrongType = new com.gtnhrts.rts.api.interact.InteractionTarget(TARGET, BlockFace.WEST,
                "other:type", Set.of(), 4500L);
        assertTrue(resolver.standingSpots(view, wrongType, navPolicy()).isEmpty());
        DefaultTargetResolver noShape = new DefaultTargetResolver((v, t) -> Optional.empty());
        assertTrue(noShape.standingSpots(view, resolved, navPolicy()).isEmpty());
        assertTrue(resolver.standingSpots(view, resolved, null).isEmpty());
        assertTrue(resolver.standingSpots(null, resolved, navPolicy()).isEmpty());
        assertEquals(2, reads.get(), "invalid calls do not read shape again");
        MovementPolicy noMoves = new MovementPolicy(Set.of(MoveKind.FALL), 1, 1L, 0, 1, 0.1d, false);
        assertEquals(spots, resolver.standingSpots(view, resolved, noMoves),
                "local eye reach is independent of path movement/execution policy");
    }

    @Test
    void p029ShapeSourceWrapsCollisionAndNonPlayerOccupancyExactlyOncePerRead() {
        AtomicReference<ViewScope> collisionScope = new AtomicReference<>();
        AtomicReference<ViewScope> entityScope = new AtomicReference<>();
        AtomicReference<Long> collisionTick = new AtomicReference<>();
        AtomicReference<Long> entityTick = new AtomicReference<>();
        BlockCollision targetCollision = new BlockCollision(TARGET.pos(), true,
                List.of(new Box(0, 65.5, 0, 1, 66, 1)),
                List.of(new Box(0.1, 65, 0.1, 0.9, 66, 0.9)));
        BlockCollision other = new BlockCollision(new BlockPos(5, 65, 5), true, List.of(), List.of());
        WorldSnapshot view = new Scene().view();
        P029TargetShapeSource source = new P029TargetShapeSource(
                (scope, tick) -> {
                    collisionScope.set(scope);
                    collisionTick.set(tick);
                    return List.of(other, targetCollision);
                },
                (scope, tick) -> {
                    entityScope.set(scope);
                    entityTick.set(tick);
                    return List.of(
                            new EntityOccupancy(FEET, new Box(0.2, 65, 0.2, 0.8, 66.8, 0.8), "minecraft:player", true),
                            new EntityOccupancy(TARGET, new Box(0.3, 66, 0.3, 0.7, 67.5, 0.7), "test:mob", false));
                });
        BlockShape shape = source.read(view, TARGET).orElseThrow();
        assertEquals(TARGET, shape.pos());
        assertEquals(List.of(new Aabb(0.1, 65, 0.1, 0.9, 66, 0.9)), shape.clickBoxes());
        assertEquals(List.of(new Aabb(0, 65.5, 0, 1, 66, 1)), shape.collisionBoxes());
        assertEquals(List.of(new Aabb(0.3, 66, 0.3, 0.7, 67.5, 0.7)), shape.entityBoxes(),
                "player occupancy is excluded, non-player AABBs retained");
        assertEquals(new ViewScope(0, TARGET, 0), collisionScope.get());
        assertEquals(new ViewScope(0, TARGET, P029TargetShapeSource.DEFAULT_ENTITY_RADIUS), entityScope.get());
        assertEquals(5L, collisionTick.get());
        assertEquals(5L, entityTick.get());
        assertEquals(Optional.empty(), source.read(view, new WorldPos(1, TARGET.pos())));
        AtomicInteger calls = new AtomicInteger();
        P029TargetShapeSource unloaded = new P029TargetShapeSource(
                (scope, tick) -> List.of(new BlockCollision(TARGET.pos(), false, List.of(), List.of())),
                (scope, tick) -> { calls.incrementAndGet(); return List.of(); });
        assertEquals(Optional.empty(), unloaded.read(view, TARGET));
        assertEquals(0, calls.get(), "unloaded collision never asks occupied entities/guesses shape");
        P029TargetShapeSource throwsRaw = new P029TargetShapeSource(
                (scope, tick) -> { throw new IllegalStateException("secret raw geometry"); },
                (scope, tick) -> List.of());
        assertEquals(Optional.empty(), throwsRaw.read(view, TARGET));
        assertThrows(IllegalArgumentException.class, () -> new P029TargetShapeSource(null,
                (scope, tick) -> List.of()));
        assertThrows(IllegalArgumentException.class, () -> new P029TargetShapeSource(
                (scope, tick) -> List.of(), null));
    }
}
