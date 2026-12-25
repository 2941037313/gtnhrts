package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.TargetResolver;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.List;
import java.util.Optional;

/** Reuses P040 TargetResolver and P029 snapshot to verify current face, sight/reach and stand. */
public final class TargetAimVerifier {
    public record Verdict(String code, InteractionTarget target, StandingSpot spot, WorldSnapshot snapshot) {
        public boolean ok() { return code.isEmpty(); }
    }
    private TargetAimVerifier() { }

    public static Verdict verify(ActionContext context, BlockPos targetPos, BlockFace preferredFace,
            String expectedBlockId, String expectedStateKey, long requestMaxReachMm) {
        if (context == null || targetPos == null || preferredFace == null || requestMaxReachMm <= 0L) {
            return failed(ActionCodes.INVALID_ARGS);
        }
        Optional<WorldQuery> query = context.find(WorldQuery.class);
        Optional<TargetResolver> resolver = context.find(TargetResolver.class);
        if (query.isEmpty() || resolver.isEmpty()) return failed(ActionCodes.INT_STALE);
        try {
            int dim = Integer.parseInt(context.request().required("dim"));
            WorldSnapshot snapshot = null;
            // Query the range around the current player; fall back to the target as center if needed.
            WorldPos center = null;
            for (int attempt = 0; attempt < 2 && snapshot == null; attempt++) {
                if (attempt == 0) {
                    WorldSnapshot peek = query.get().snapshot(new ViewScope(dim, new WorldPos(dim, targetPos), 4));
                    if (peek != null) center = peek.player().feet();
                }
                if (center == null) center = new WorldPos(dim, targetPos);
                try {
                    snapshot = query.get().snapshot(new ViewScope(dim, center, 8));
                } catch (RuntimeException first) {
                    if (attempt == 1) return failed(ActionCodes.INT_STALE);
                }
            }
            if (snapshot == null || snapshot.dimension() != dim) return failed(ActionCodes.INT_STALE);
            BlockView targetView = view(snapshot, targetPos);
            if (targetView == null) return failed(ActionCodes.INT_NO_STANDING);
            if (!targetView.loaded() || targetView.blockId().isEmpty()) return failed(ActionCodes.INT_NO_STANDING);
            if (expectedBlockId != null && !expectedBlockId.equals(targetView.blockId())
                    || expectedStateKey != null && !expectedStateKey.equals(targetView.stateKey())) {
                return failed(ActionCodes.TARGET_CHANGED);
            }
            if (!exposed(snapshot, targetPos, preferredFace)) return failed(ActionCodes.INT_BLOCKED);
            WorldPos targetWorld = new WorldPos(dim, targetPos);
            PlayerView player = snapshot.player();
            if (player.feet().dimension() != dim || player.eye().dimension() != dim) return failed(ActionCodes.INT_STALE);
            Optional<InteractionTarget> resolved = resolver.get().resolve(snapshot, player.feet(),
                    targetPos, preferredFace);
            if (resolved == null || resolved.isEmpty()) return failed(ActionCodes.INT_NO_STANDING);
            InteractionTarget target = resolved.get();
            if (!target.pos().equals(targetWorld) || target.face() != preferredFace) {
                return failed(ActionCodes.INT_BLOCKED);
            }
            List<StandingSpot> spots = resolver.get().standingSpots(snapshot, target, MovementPolicy.standard());
            if (spots == null || spots.isEmpty()) return failed(ActionCodes.INT_NO_STANDING);
            long limit = Math.min(requestMaxReachMm, target.maxReachMm());
            StandingSpot chosen = null;
            for (StandingSpot spot : spots) {
                if (spot == null || !Double.isFinite(spot.eyeReach()) || spot.eyeReach() < 0.0d) continue;
                if (spot.eyeReach() * 1000.0d > limit + 1.0e-6d) continue;
                if (chosen == null || spot.feet().equals(player.feet())) {
                    chosen = spot;
                    if (spot.feet().equals(player.feet())) break;
                }
            }
            if (chosen == null) return failed(ActionCodes.INT_BLOCKED);
            return new Verdict("", target, chosen, snapshot);
        } catch (RuntimeException unavailable) {
            return failed(ActionCodes.INT_STALE);
        }
    }

    private static boolean exposed(WorldSnapshot snapshot, BlockPos target, BlockFace face) {
        int dx = 0, dy = 0, dz = 0;
        switch (face) {
            case DOWN -> dy = -1;
            case UP -> dy = 1;
            case NORTH -> dz = -1;
            case SOUTH -> dz = 1;
            case WEST -> dx = -1;
            case EAST -> dx = 1;
        }
        BlockView adjacent = view(snapshot, new BlockPos(target.x() + dx, target.y() + dy, target.z() + dz));
        return adjacent != null && adjacent.loaded() && adjacent.passable() && !adjacent.tags().contains("rts:liquid");
    }

    private static BlockView view(WorldSnapshot snapshot, BlockPos pos) {
        for (BlockView block : snapshot.blocks()) if (block.pos().equals(pos)) return block;
        return null;
    }

    public static Verdict failed(String code) {
        return new Verdict(code, null, null, null);
    }
}
