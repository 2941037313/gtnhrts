package com.gtnhrts.rts.automation.interact.target;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.TargetResolver;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.interact.BlockShape;
import com.gtnhrts.rts.autocore.interact.ReachPolicy;
import com.gtnhrts.rts.autocore.interact.ReachabilityVerdict;
import com.gtnhrts.rts.autocore.interact.TargetReachRequest;
import com.gtnhrts.rts.autocore.interact.TargetReachabilityPlanner;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stateless main-thread TargetResolver boundary. It reads one snapshot and at most one shape once
 * per call, catches failures as stable evidence, and never clicks, opens, moves or reserves.
 */
public final class DefaultTargetResolver implements TargetResolver {
    public record Resolution(Optional<InteractionTarget> target, ReachabilityVerdict verdict) {
        public Resolution {
            if (target == null || verdict == null) throw new IllegalArgumentException("resolution");
        }
    }

    private final TargetResolvePolicy policy;
    private final TargetReachabilityPlanner planner = new TargetReachabilityPlanner();

    public DefaultTargetResolver(TargetResolvePolicy policy) {
        if (policy == null) throw new IllegalArgumentException("policy");
        this.policy = policy;
    }

    public DefaultTargetResolver(TargetShapeSource shapeSource) {
        this(TargetResolvePolicy.defaults(shapeSource));
    }

    public TargetResolvePolicy policy() {
        return policy;
    }

    @Override
    public Optional<InteractionTarget> resolve(WorldSnapshot view, WorldPos origin, BlockPos target,
            BlockFace preferredFace) {
        return resolveDetailed(view, origin, target, preferredFace).target();
    }

    public Resolution resolveDetailed(WorldSnapshot view, WorldPos origin, BlockPos target,
            BlockFace preferredFace) {
        try {
            return detailed(view, origin, target, preferredFace);
        } catch (Throwable unavailable) {
            return failure("RTS-INT-007", "resolverUnavailable");
        }
    }

    private Resolution detailed(WorldSnapshot view, WorldPos origin, BlockPos target, BlockFace preferredFace) {
        if (view == null || origin == null || target == null) return failure("RTS-INT-007", "invalidInput");
        if (!origin.equals(view.player().feet()) || origin.dimension() != view.dimension()
                || view.player().feet().dimension() != view.dimension()) {
            return failure("RTS-INT-007", "originMismatch");
        }
        BlockView targetView = null;
        for (BlockView block : view.blocks()) {
            if (block.pos().equals(target)) {
                targetView = block;
                break;
            }
        }
        if (targetView == null || !targetView.loaded()) {
            return failure("RTS-INT-001", targetView == null ? "targetAbsent" : "targetUnloaded");
        }
        if (view.observation().worldRevision() != view.revision()
                || view.observation().observedAtTick() != view.tick() || !trusted(view.observation().confidence())) {
            return failure("RTS-INT-007", "staleOrUnconfirmedObservation");
        }
        if (targetView.observation().worldRevision() != view.revision()
                || targetView.observation().observedAtTick() != view.tick()
                || !trusted(targetView.observation().confidence())) {
            return failure("RTS-INT-007", "targetObservationMismatch");
        }
        Optional<String> classified = policy.typeClassifier().expectedType(view, target);
        if (classified == null || classified.isEmpty()) return failure("RTS-INT-016", "expectedTypeUnavailable");
        if (!policy.capabilitiesSupported()) return failure("RTS-INT-016", "capabilityUnsupported");
        WorldPos targetPos = new WorldPos(view.dimension(), target);
        Optional<BlockShape> read;
        try {
            read = policy.shapeSource().read(view, targetPos);
        } catch (RuntimeException unavailable) {
            return failure("RTS-INT-007", "shapeReadFailed");
        }
        if (read == null || read.isEmpty()) return failure("RTS-INT-007", "shapeUnavailable");
        if (!read.get().pos().equals(targetPos)) return failure("RTS-INT-007", "shapePositionMismatch");
        TargetReachRequest request = new TargetReachRequest(targetPos, classified.get(),
                policy.reachPolicy().maxReachMm(), read.get());
        ReachabilityVerdict verdict = planner.resolve(view, request, preferredFace, policy.reachPolicy());
        if (!verdict.success()) return new Resolution(Optional.empty(), verdict);
        BlockFace face;
        try {
            face = BlockFace.valueOf(verdict.evidence().get("face"));
        } catch (RuntimeException invalidEvidence) {
            return failure("RTS-INT-007", "resolverEvidenceInvalid");
        }
        InteractionTarget resolved = new InteractionTarget(targetPos, face, classified.get(),
                policy.requiredCapabilities(), policy.reachPolicy().maxReachMm());
        return new Resolution(Optional.of(resolved), verdict);
    }

    @Override
    public List<StandingSpot> standingSpots(WorldSnapshot view, InteractionTarget target, MovementPolicy navPolicy) {
        if (view == null || target == null || navPolicy == null) return List.of();
        try {
            if (view.observation().worldRevision() != view.revision()
                    || view.observation().observedAtTick() != view.tick() || !trusted(view.observation().confidence())) {
                return List.of();
            }
            if (target.pos().dimension() != view.dimension() || !policy.capabilitiesSupported()) return List.of();
            Optional<String> classified = policy.typeClassifier().expectedType(view, target.pos().pos());
            if (classified == null || classified.isEmpty() || !classified.get().equals(target.expectedType())) {
                return List.of();
            }
            Optional<BlockShape> read = policy.shapeSource().read(view, target.pos());
            if (read == null || read.isEmpty() || !read.get().pos().equals(target.pos())) return List.of();
            ReachPolicy reach = policy.reachPolicy();
            TargetReachRequest request = new TargetReachRequest(target.pos(), target.expectedType(),
                    target.maxReachMm(), read.get());
            // standingSpots follows the already resolved target face only; no automatic re-face.
            ReachPolicy oneFace = new ReachPolicy(reach.maxReachMm(), reach.eyeHeightBlocks(),
                    reach.horizontalRadius(), reach.verticalRadius(), reach.maxStandingCandidates(), 1,
                    reach.edgeInsetBlocks());
            return planner.resolve(view, request, target.face(), oneFace).candidates();
        } catch (Throwable unavailable) {
            return List.of();
        }
    }

    private static boolean trusted(Confidence confidence) {
        return confidence == Confidence.OBSERVED || confidence == Confidence.CONFIRMED;
    }

    private static Resolution failure(String code, String reason) {
        Map<String, String> evidence = new LinkedHashMap<>();
        evidence.put("reason", reason);
        return new Resolution(Optional.empty(), ReachabilityVerdict.failure(code, evidence, List.of()));
    }
}
