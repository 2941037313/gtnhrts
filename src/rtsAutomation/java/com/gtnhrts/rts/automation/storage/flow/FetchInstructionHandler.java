package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** automation.fetch: bring stock from explicit sources into the player inventory. */
public final class FetchInstructionHandler extends StorageFlowHandlerBase {
    public FetchInstructionHandler(StorageFlowOrchestrator.Factory factory) {
        super(FlowKind.FETCH, factory);
    }
}
