package com.gtnhrts.rts.automation.interact.actions;

/** The five frozen automation instruction kinds owned by P046. */
public enum ActionKind {
    USE("automation.use"), PLACE("automation.place"), BREAK("automation.break"),
    ATTACK("automation.attack"), CONFIGURE("automation.configure");
    private final String instructionKind;
    ActionKind(String instructionKind) { this.instructionKind = instructionKind; }
    public String instructionKind() { return instructionKind; }
    public static ActionKind fromInstructionKind(String kind) {
        for (ActionKind value : values()) if (value.instructionKind.equals(kind)) return value;
        return null;
    }
}
