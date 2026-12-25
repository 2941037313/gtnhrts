package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Optional;

/** Read-only observed wire signal/connection/colour adapter. Unknown or unreadable is Optional.empty. */
@FunctionalInterface
public interface WireSignalReader {
    Optional<WireObservedCell> read(GridPos pos);
}
