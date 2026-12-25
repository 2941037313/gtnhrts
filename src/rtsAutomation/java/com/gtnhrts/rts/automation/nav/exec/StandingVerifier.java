package com.gtnhrts.rts.automation.nav.exec;

import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Conservative neutral final-pose check using only a P029 snapshot + P040 StandingSpot:
 * feet/head passable, ground standable, target loaded, eye reach and sampled line-of-sight.
 * It reads block facts from the snapshot; no Minecraft world/block class is consulted.
 */
public final class StandingVerifier {
    public record Verdict(boolean verified, String code, String reason) {
        public Verdict {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(reason, "reason");
        }

        static Verdict ok() {
            return new Verdict(true, "", "verified");
        }

        static Verdict fail(String code, String reason) {
            return new Verdict(false, code, reason);
        }
    }

    public Verdict verify(WorldSnapshot snapshot, NavigationRequest request, Path activePath,
            PathExecutionConfig config) {
        if (snapshot == null || request == null || activePath == null || config == null) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "missing-input");
        }
        if (snapshot.revision() != activePath.worldRevision()) {
            return Verdict.fail(PathExecutionDiagnostics.STALE, "stale-snapshot");
        }
        StandingSpot spot = activePath.standingSpot();
        if (spot == null) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "no-standing-spot");
        }
        WorldPos feet = snapshot.player().feet();
        if (!feet.equals(spot.feet()) || feet.dimension() != request.target().pos().dimension()) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "not-at-standing");
        }
        Map<BlockPos, BlockView> blocks = new HashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) {
                blocks.put(block.pos(), block);
            }
        }
        BlockPos feetPos = feet.pos();
        BlockPos headPos = new BlockPos(feetPos.x(), feetPos.y() + 1, feetPos.z());
        BlockPos groundPos = new BlockPos(feetPos.x(), feetPos.y() - 1, feetPos.z());
        BlockView feetBlock = blocks.get(feetPos);
        BlockView headBlock = blocks.get(headPos);
        BlockView groundBlock = blocks.get(groundPos);
        if (feetBlock == null || headBlock == null || groundBlock == null) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "stance-unknown");
        }
        if (!feetBlock.loaded() || !headBlock.loaded() || !groundBlock.loaded()
                || !feetBlock.passable() || !headBlock.passable() || !groundBlock.standable()) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "stance-unsafe");
        }
        WorldPos target = request.target().pos();
        BlockView targetBlock = blocks.get(target.pos());
        if (targetBlock == null || !targetBlock.loaded()) {
            return Verdict.fail(PathExecutionDiagnostics.NO_STANDING, "target-missing");
        }
        if (feetPos.equals(target.pos()) || headPos.equals(target.pos())) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "inside-target");
        }
        double eyeX = feetPos.x() + 0.5d;
        double eyeY = feetPos.y() + config.eyeHeight();
        double eyeZ = feetPos.z() + 0.5d;
        double dx = spot.aimX() - eyeX;
        double dy = spot.aimY() - eyeY;
        double dz = spot.aimZ() - eyeZ;
        double eyeReach = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Double.isFinite(eyeReach) || !Double.isFinite(spot.eyeReach())
                || Math.abs(eyeReach - spot.eyeReach()) > 0.05d
                || eyeReach * 1000.0d > request.target().maxReachMm() + 1.0e-6d) {
            return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "reach-invalid");
        }
        int samples = Math.max(1, (int) Math.ceil(eyeReach / 0.05d));
        BlockPos last = null;
        for (int i = 0; i <= samples; i++) {
            double t = (double) i / samples;
            int x = (int) Math.floor(eyeX + dx * t);
            int y = (int) Math.floor(eyeY + dy * t);
            int z = (int) Math.floor(eyeZ + dz * t);
            BlockPos pos = new BlockPos(x, y, z);
            if (pos.equals(last)) {
                continue;
            }
            last = pos;
            if (pos.equals(target.pos())) {
                continue;
            }
            BlockView block = blocks.get(pos);
            if (block == null) {
                return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "los-unknown");
            }
            if (!block.loaded()) {
                return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "los-unloaded");
            }
            if (block.blocksSight()) {
                return Verdict.fail(PathExecutionDiagnostics.STANDING_UNVERIFIED, "los-blocked");
            }
        }
        return Verdict.ok();
    }
}
