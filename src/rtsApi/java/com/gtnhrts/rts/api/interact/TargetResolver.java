package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.StandingSpot;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.List;
import java.util.Optional;

public interface TargetResolver {

    Optional<InteractionTarget> resolve(
            WorldSnapshot view, WorldPos origin, BlockPos target, BlockFace preferredFace);

    List<StandingSpot> standingSpots(WorldSnapshot view, InteractionTarget target, MovementPolicy policy);
}
