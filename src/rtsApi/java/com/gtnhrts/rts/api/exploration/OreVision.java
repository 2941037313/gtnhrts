package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only visible-ore query used by P118. Only blocks observed in the supplied snapshot are
 * considered; a hidden ore, a missing neighbour or an unloaded chunk never counts as seen.
 */
public interface OreVision {

    List<VisibleOre> visibleOres(WorldSnapshot snapshot, ScanScope box);

    /** One loaded ore block with the non-opaque faces through which it is exposed. */
    record VisibleOre(BlockPos pos, String oreKey, Set<BlockFace> exposedFaces, Observation observation) {

        public VisibleOre {
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(oreKey, "oreKey");
            if (oreKey.trim().isEmpty()) {
                throw new IllegalArgumentException("oreKey must not be blank");
            }
            Objects.requireNonNull(exposedFaces, "exposedFaces");
            if (exposedFaces.isEmpty()) {
                throw new IllegalArgumentException("a visible ore needs at least one exposed face");
            }
            EnumSet<BlockFace> faces = EnumSet.noneOf(BlockFace.class);
            for (BlockFace face : exposedFaces) {
                faces.add(Objects.requireNonNull(face, "face"));
            }
            exposedFaces = Collections.unmodifiableSet(faces);
            Objects.requireNonNull(observation, "observation");
        }
    }
}
