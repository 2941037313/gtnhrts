package com.gtnhrts.rts.automation.storage.flow;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** automation.deposit: move player stock into one explicit physical target storage. */
public final class DepositInstructionHandler extends StorageFlowHandlerBase {
    public DepositInstructionHandler(StorageFlowOrchestrator.Factory factory) {
        super(FlowKind.DEPOSIT, factory);
    }
}
