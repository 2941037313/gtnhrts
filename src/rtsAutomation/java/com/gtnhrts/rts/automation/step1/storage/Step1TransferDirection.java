package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.autocore.storage.flow.FlowKind;

/** The two player-facing storage transfer directions owned by W3. */
public enum Step1TransferDirection {
    FETCH("fetch", Step1StorageCodes.CMD_FETCH, "automation.fetch", FlowKind.FETCH),
    DEPOSIT("deposit", Step1StorageCodes.CMD_DEPOSIT, "automation.deposit", FlowKind.DEPOSIT);

    private final String token;
    private final String commandName;
    private final String instructionKind;
    private final FlowKind flowKind;

    Step1TransferDirection(String token, String commandName, String instructionKind, FlowKind flowKind) {
        this.token = token;
        this.commandName = commandName;
        this.instructionKind = instructionKind;
        this.flowKind = flowKind;
    }

    public String token() {
        return token;
    }

    public String commandName() {
        return commandName;
    }

    /** Existing P043 instruction kind ({@code automation.fetch}/{@code automation.deposit}). */
    public String instructionKind() {
        return instructionKind;
    }

    public FlowKind flowKind() {
        return flowKind;
    }

    public static Step1TransferDirection parse(String token) {
        if (token == null) throw new IllegalArgumentException("direction required");
        for (Step1TransferDirection direction : values()) {
            if (direction.token.equals(token)) return direction;
        }
        throw new IllegalArgumentException("unknown transfer direction");
    }
}
