package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** automation.surplus: move held stock above keep thresholds to a target and preserve the rest. */
public final class SurplusInstructionHandler extends StorageFlowHandlerBase {
    public SurplusInstructionHandler(StorageFlowOrchestrator.Factory factory) {
        super(FlowKind.SURPLUS, factory);
    }
}
