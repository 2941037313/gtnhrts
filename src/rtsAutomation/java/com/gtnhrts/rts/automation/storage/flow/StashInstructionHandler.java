package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** automation.stash: keep goods in an authorized recorded physical storage. */
public final class StashInstructionHandler extends StorageFlowHandlerBase {
    public StashInstructionHandler(StorageFlowOrchestrator.Factory factory) {
        super(FlowKind.STASH, factory);
    }
}
