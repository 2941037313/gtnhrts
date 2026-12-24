package com.gtnhrts.rts.api.core;

public record InstructionPolicy(boolean worldMutating, int timeoutTicks, boolean cancelOnYield) {

    public InstructionPolicy {
        if (timeoutTicks <= 0) {
            throw new IllegalArgumentException("timeoutTicks must be > 0");
        }
    }

    public static InstructionPolicy query(int timeoutTicks) {
        return new InstructionPolicy(false, timeoutTicks, true);
    }

    public static InstructionPolicy world(int timeoutTicks, boolean cancelOnYield) {
        return new InstructionPolicy(true, timeoutTicks, cancelOnYield);
    }
}
