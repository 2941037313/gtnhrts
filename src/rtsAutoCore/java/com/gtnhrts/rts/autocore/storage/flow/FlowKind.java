package com.gtnhrts.rts.autocore.storage.flow;

/** Five P043 storage flows and their stable instruction kinds. */
public enum FlowKind {
    FETCH("automation.fetch"),
    DEPOSIT("automation.deposit"),
    STASH("automation.stash"),
    RETURN("automation.return"),
    SURPLUS("automation.surplus");

    private final String instructionKind;

    FlowKind(String instructionKind) {
        this.instructionKind = instructionKind;
    }

    public String instructionKind() {
        return instructionKind;
    }

    public static FlowKind fromInstructionKind(String value) {
        for (FlowKind kind : values()) {
            if (kind.instructionKind.equals(value)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("unknown storage flow kind");
    }
}
