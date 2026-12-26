package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** automation.return: return recorded stash items to recorded storages, with optional explicit fallback target. */
public final class ReturnInstructionHandler extends StorageFlowHandlerBase {
    public ReturnInstructionHandler(StorageFlowOrchestrator.Factory factory) {
        super(FlowKind.RETURN, factory);
    }
}
