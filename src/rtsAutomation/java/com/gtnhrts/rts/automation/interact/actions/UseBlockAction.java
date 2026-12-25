package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.world.BlockPos;

/** Non-window world use. It never clicks a window; an opened window becomes UNKNOWN/unusable. */
public final class UseBlockAction extends ActionDriver {
    @Override
    protected ActionReceipt performReady(ActionContext context) {
        ActionRequest req = context.request();
        if ("OFF".equals(req.get("hand"))) {
            return failed(context, ActionCodes.UNSUPPORTED, "offhand-input-channel-unavailable", ActionStatus.REJECTED);
        }
        if (Boolean.parseBoolean(req.get("sneak"))) {
            return failed(context, ActionCodes.UNSUPPORTED, "sneak-modifier-channel-unavailable", ActionStatus.REJECTED);
        }
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, target(req), face(req),
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "use-recheck-failed", ActionStatus.REJECTED);
        context.attach("aim", aim);
        ActionProtectionGuard.Verdict protection = ActionProtectionGuard.check(context, target(req),
                "CONFIGURE", aim.snapshot().revision(), false);
        if (!protection.allowed()) {
            return failed(context, protection.code(), protection.reason(), ActionStatus.REJECTED);
        }
        BlockActionPort port = context.find(BlockActionPort.class).orElseGet(SyntheticBlockActionPort::new);
        ActionReceipt receipt;
        try {
            receipt = port.perform(context, aim, context.tick());
        } catch (RuntimeException unavailable) {
            return failed(context, ActionCodes.UNCONFIRMED, "use-port-failed", ActionStatus.UNKNOWN);
        }
        if (receipt == null) return failed(context, ActionCodes.UNCONFIRMED, "use-no-receipt", ActionStatus.UNKNOWN);
        if (receipt.status() != ActionStatus.NOT_SENT && receipt.status() != ActionStatus.REJECTED) {
            context.markEffectSent();
        }
        if (receipt.status() == ActionStatus.ACCEPTED) {
            context.state(ActionState.DONE);
        }
        return receipt;
    }
}
