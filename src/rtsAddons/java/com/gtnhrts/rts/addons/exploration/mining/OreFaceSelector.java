package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreVision;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Deterministic P117-backed face selection. Only a MEASURED target deposit's loaded visible ore
 * faces are candidates; hidden/unloaded/other ore/hazard-access faces are never selected.
 */
public final class OreFaceSelector {
    public record OreFace(BlockPos pos, BlockFace face, BlockPos accessPos, String oreKey, long distance,
            Observation observation) {
        public OreFace {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(face, "face");
            Objects.requireNonNull(accessPos, "accessPos");
            Objects.requireNonNull(oreKey, "oreKey");
            Objects.requireNonNull(observation, "observation");
            if (oreKey.isBlank() || distance < 0) throw new IllegalArgumentException("ore face invalid");
        }
    }

    public record Selection(Optional<OreFace> face, MiningStopReason stopReason, String detail) {
        public Selection {
            Objects.requireNonNull(face, "face");
            Objects.requireNonNull(detail, "detail");
            if (face.isPresent() && stopReason != null) throw new IllegalArgumentException("selected carries no stop");
            if (face.isEmpty() && stopReason == null) throw new IllegalArgumentException("rejected needs stop reason");
        }

        public static Selection selected(OreFace face) {
            return new Selection(Optional.of(face), null, "selected");
        }

        public static Selection rejected(MiningStopReason reason, String detail) {
            return new Selection(Optional.empty(), reason, detail);
        }
    }

    public Selection select(MiningTaskRequest request, WorldSnapshot snapshot, SurveySnapshot survey,
            MiningPolicy policy) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(survey, "survey");
        Objects.requireNonNull(policy, "policy");
        if (survey.dimension() != request.dimension() || snapshot.dimension() != request.dimension()) {
            return Selection.rejected(MiningStopReason.DEPOSIT_STALE, "dimension-mismatch");
        }
        Optional<Deposit> found = survey.deposit(request.depositId());
        if (found.isEmpty()) return Selection.rejected(MiningStopReason.NO_MEASURED_TARGET, "deposit-missing");
        Deposit deposit = found.get();
        if (deposit.dimension() != request.dimension()) {
            return Selection.rejected(MiningStopReason.DEPOSIT_STALE, "deposit-dimension-mismatch");
        }
        if (deposit.grade() == EvidenceGrade.DEPLETED) {
            return Selection.rejected(MiningStopReason.DEPLETED, "deposit-depleted");
        }
        if (deposit.grade() != EvidenceGrade.MEASURED) {
            return Selection.rejected(MiningStopReason.NO_MEASURED_TARGET, "grade-not-measured");
        }
        if (deposit.kind() != DepositKind.VEIN || deposit.oreKey() == null) {
            return Selection.rejected(MiningStopReason.NO_MEASURED_TARGET, "not-a-vein");
        }
        LinkedHashMap<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        for (BlockView block : snapshot.blocks()) {
            if (block != null) blocks.putIfAbsent(block.pos(), block);
        }
        List<OreVision.VisibleOre> visible = visibleOres(snapshot, deposit.bounds(), deposit.oreKey(), blocks);
        List<Candidate> candidates = new ArrayList<>();
        boolean sawHazardFace = false;
        BlockPos playerPos = snapshot.player().feet().pos();
        boolean sameDimension = snapshot.player().feet().dimension() == snapshot.dimension();
        for (OreVision.VisibleOre ore : visible) {
            if (!ore.oreKey().equals(deposit.oreKey())) continue;
            BlockView targetBlock = blocks.get(ore.pos());
            if (targetBlock == null || !targetBlock.loaded() || !targetBlock.blockId().equals(deposit.oreKey())) {
                continue;
            }
            for (BlockFace face : BlockFace.values()) {
                if (!ore.exposedFaces().contains(face)) continue;
                BlockPos access = MiningSafetyGuard.offset(ore.pos(), face);
                BlockView accessBlock = blocks.get(access);
                if (accessBlock == null || !accessBlock.loaded()) continue;
                if (!accessBlock.passable() || MiningSafetyGuard.isHazardBlock(accessBlock)) {
                    sawHazardFace = true;
                    continue;
                }
                long distance = sameDimension ? manhattan(playerPos, access) : Long.MAX_VALUE;
                candidates.add(new Candidate(new OreFace(ore.pos(), face, access, ore.oreKey(), distance,
                        ore.observation()), distance));
            }
        }
        if (candidates.isEmpty()) {
            return sawHazardFace ? Selection.rejected(MiningStopReason.HAZARD, "all-faces-hazardous")
                    : Selection.rejected(MiningStopReason.NO_EXPOSED_FACE, "no-exposed-clear-face");
        }
        candidates.sort(Comparator.comparingLong(Candidate::distance)
                .thenComparingInt(c -> c.face().pos().x()).thenComparingInt(c -> c.face().pos().y())
                .thenComparingInt(c -> c.face().pos().z()).thenComparingInt(c -> c.face().face().ordinal()));
        return Selection.selected(candidates.get(0).face());
    }

    private record Candidate(OreFace face, long distance) {
    }

    /** Local read-only implementation of the P117 OreVision interface; no hidden/unloaded visibility. */
    private static List<OreVision.VisibleOre> visibleOres(WorldSnapshot snapshot, com.gtnhrts.rts.api.exploration.ScanScope box,
            String oreKey, Map<BlockPos, BlockView> blocks) {
        List<OreVision.VisibleOre> found = new ArrayList<>();
        for (BlockView block : snapshot.blocks()) {
            if (block == null || !box.contains(block.pos()) || !readable(block) || !block.blockId().equals(oreKey)) {
                continue;
            }
            EnumSet<BlockFace> faces = EnumSet.noneOf(BlockFace.class);
            for (BlockFace face : BlockFace.values()) {
                BlockView neighbour = blocks.get(MiningSafetyGuard.offset(block.pos(), face));
                if (neighbour != null && readable(neighbour) && !neighbour.blocksSight()) faces.add(face);
            }
            if (!faces.isEmpty()) {
                found.add(new OreVision.VisibleOre(block.pos(), block.blockId(), Collections.unmodifiableSet(faces),
                        block.observation()));
            }
        }
        found.sort(Comparator.comparingInt((OreVision.VisibleOre ore) -> ore.pos().x())
                .thenComparingInt(ore -> ore.pos().y()).thenComparingInt(ore -> ore.pos().z())
                .thenComparing(OreVision.VisibleOre::oreKey));
        return List.copyOf(found);
    }

    private static boolean readable(BlockView block) {
        return block.loaded() && !block.blockId().isEmpty() && !block.blockId().trim().isEmpty()
                && !block.tags().contains("rts:unloaded") && !block.tags().contains("rts:read-failed");
    }

    private static long manhattan(BlockPos a, BlockPos b) {
        return Math.abs((long) a.x() - b.x()) + Math.abs((long) a.y() - b.y()) + Math.abs((long) a.z() - b.z());
    }
}
