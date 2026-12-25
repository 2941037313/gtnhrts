package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

/** Read-only work facts port; absence or exception means unknown, never empty. */
@FunctionalInterface
public interface WorkFactsSource {
    Optional<WorkFacts> read(GridPos target, long revision);
}
