package com.gtnhrts.rts.automation.interact.actions;

/** Single-block break loop: rechecks target/tool/protection every tick, never drops or AoEs. */
public final class BreakBlockAction extends ActionDriver {
    @Override
    public ActionReceipt reconcile(ActionContext context, ActionRequest request) {
        // Read-only recovery from the current P029 snapshot; never sends input or opens windows.
        java.util.Optional<com.gtnhrts.rts.api.world.WorldQuery> query = context.find(
                com.gtnhrts.rts.api.world.WorldQuery.class);
        if (query.isEmpty()) return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "query-unavailable");
        try {
            int dim = Integer.parseInt(request.required("dim"));
            com.gtnhrts.rts.api.world.WorldSnapshot view = query.get().snapshot(
                    new com.gtnhrts.rts.api.world.ViewScope(dim,
                            new com.gtnhrts.rts.api.world.WorldPos(dim, target(request)), 4));
            if (view == null) return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "snapshot-unavailable");
            com.gtnhrts.rts.api.world.BlockView current = null;
            for (com.gtnhrts.rts.api.world.BlockView block : view.blocks()) {
                if (block.pos().equals(target(request))) current = block;
            }
            if (current == null || !current.loaded()) {
                return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "target-not-loaded");
            }
            if (current.passable()) {
                return new ActionReceipt(context.instructionIdText(), ActionKind.BREAK, ActionStatus.ACCEPTED,
                        ActionRecovery.merge(context, "reconcile", "broken-readback",
                                "block_after", current.blockId() + "|" + current.stateKey(), "replay", "forbidden"),
                        context.tick(), "");
            }
            String expected = request.get("expectedBlockId");
            if (expected != null && !expected.equals(current.blockId())) {
                return new ActionReceipt(context.instructionIdText(), ActionKind.BREAK, ActionStatus.REJECTED,
                        ActionRecovery.merge(context, "reconcile", "target-replaced",
                                "block_after", current.blockId() + "|" + current.stateKey(), "replay", "forbidden"),
                        context.tick(), ActionCodes.TARGET_CHANGED);
            }
            return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "target-still-present");
        } catch (RuntimeException unavailable) {
            return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "reconcile-read-failed");
        }
    }

    @Override
    protected ActionReceipt performReady(ActionContext context) {
        ActionRequest req = context.request();
        int maxTicks = Integer.parseInt(req.get("maxBreakTicks"));
        int used = context.attachment("breakTicks", Integer.class).orElse(0);
        if (used >= maxTicks) {
            return failed(context, ActionCodes.UNCONFIRMED, "max-break-ticks", ActionStatus.UNKNOWN);
        }
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, target(req), face(req),
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "break-recheck-failed", ActionStatus.REJECTED);
        context.attach("aim", aim);
        HeldToolView held = null;
        java.util.Optional<HeldToolProbe> probe = context.find(HeldToolProbe.class);
        if (probe.isPresent()) {
            try {
                held = probe.get().read(aim.snapshot(), HeldToolProbe.Hand.MAIN).orElse(null);
            } catch (RuntimeException unavailable) {
                held = null;
            }
        }
        ToolChecker.Verdict tool = ToolChecker.check(held, new ToolRequirement(req.get("toolClass"),
                Integer.parseInt(req.get("minHarvestLevel")), Integer.parseInt(req.get("minDurability")), false));
        if (!tool.ok()) return failed(context, tool.code(), tool.reason(), ActionStatus.REJECTED);
        context.evidence("tool_durability", held.durability());
        ActionProtectionGuard.Verdict protection = ActionProtectionGuard.check(context, target(req), "BREAK",
                aim.snapshot().revision(), true);
        if (!protection.allowed()) {
            return failed(context, protection.code(), protection.reason(), ActionStatus.REJECTED);
        }
        BlockActionPort port = context.find(BlockActionPort.class).orElseGet(SyntheticBlockActionPort::new);
        ActionReceipt receipt;
        try {
            receipt = port.perform(context, aim, context.tick());
        } catch (RuntimeException unavailable) {
            return failed(context, ActionCodes.UNCONFIRMED, "break-port-failed", ActionStatus.UNKNOWN);
        }
        if (receipt == null) return failed(context, ActionCodes.UNCONFIRMED, "break-no-receipt", ActionStatus.UNKNOWN);
        if (receipt.status() != ActionStatus.NOT_SENT && receipt.status() != ActionStatus.REJECTED) {
            context.markEffectSent();
        }
        if (receipt.status() == ActionStatus.SENT && receipt.code().isEmpty()) {
            used++;
            context.attach("breakTicks", used);
            context.evidence("break_ticks", used);
            if (used >= maxTicks) {
                return failed(context, ActionCodes.UNCONFIRMED, "max-break-ticks", ActionStatus.UNKNOWN);
            }
        } else if (receipt.status() == ActionStatus.ACCEPTED) {
            context.state(ActionState.DONE);
        }
        return receipt;
    }
}
