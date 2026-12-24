package com.gtnhrts.rts.api.core;

public interface InstructionHandler {

    String kind();

    InstructionResult begin(InstructionContext c, Instruction i);

    InstructionResult tick(InstructionContext c);

    InstructionResult reconcile(InstructionContext c, Instruction i);
}
