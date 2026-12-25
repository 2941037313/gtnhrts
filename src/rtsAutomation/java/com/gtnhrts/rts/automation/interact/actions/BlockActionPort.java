package com.gtnhrts.rts.automation.interact.actions;

/**
 * Package-internal neutral port for non-window actions. It is not an API/InteractionPort method:
 * implementations may only emit P044 synthetic input and read P029 back.
 */
public interface BlockActionPort {
    ActionReceipt perform(ActionContext context, TargetAimVerifier.Verdict aim, long tick);
    void release(ActionContext context, String reason);
}
