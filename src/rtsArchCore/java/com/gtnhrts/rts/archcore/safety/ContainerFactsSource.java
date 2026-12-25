package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

@FunctionalInterface
public interface ContainerFactsSource {
    Optional<ContainerFacts> read(GridPos pos, long revision);
}
