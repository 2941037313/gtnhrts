package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;

/** Single-cell place using only synthetic right input, held probe, P029 readback and protection. */
public final class PlaceBlockAction extends ActionDriver {
    @Override
    protected ActionReceipt performReady(ActionContext context) {
        ActionRequest req = context.request();
        if (Boolean.parseBoolean(req.get("sneak"))) {
            return failed(context, ActionCodes.UNSUPPORTED, "sneak-modifier-channel-unavailable", ActionStatus.REJECTED);
        }
        BlockPos clicked = target(req);
        BlockFace face = face(req);
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, clicked, face,
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "place-recheck-failed", ActionStatus.REJECTED);
        context.attach("aim", aim);
        BlockPos placement = placed(clicked, face);
        BlockView candidate = find(aim.snapshot(), placement);
        if (candidate == null || !candidate.loaded() || !candidate.passable()
                || candidate.tags().contains("rts:liquid")) {
            return failed(context, ActionCodes.TARGET_CHANGED, "placement-not-replaceable", ActionStatus.REJECTED);
        }
        java.util.Optional<HeldToolProbe> probe = context.find(HeldToolProbe.class);
        HeldToolView held = null;
        if (probe.isPresent()) {
            try {
                held = probe.get().read(aim.snapshot(), HeldToolProbe.Hand.MAIN).orElse(null);
            } catch (RuntimeException unavailable) {
                held = null;
            }
        }
        if (held == null || held.empty() || held.count() <= 0) {
            return failed(context, ActionCodes.TOOL_REQUIRED, "held-item-missing", ActionStatus.REJECTED);
        }
        String expected = req.get("itemToken");
        if (expected != null && !expected.equals(held.itemToken())) {
            return failed(context, ActionCodes.TARGET_CHANGED, "held-item-token-mismatch", ActionStatus.REJECTED);
        }
        ActionProtectionGuard.Verdict protection = ActionProtectionGuard.check(context, placement, "PLACE",
                aim.snapshot().revision(), true);
        if (!protection.allowed()) {
            return failed(context, protection.code(), protection.reason(), ActionStatus.REJECTED);
        }
        BlockActionPort port = context.find(BlockActionPort.class).orElseGet(SyntheticBlockActionPort::new);
        ActionReceipt receipt;
        try {
            receipt = port.perform(context, aim, context.tick());
        } catch (RuntimeException unavailable) {
            return failed(context, ActionCodes.UNCONFIRMED, "place-port-failed", ActionStatus.UNKNOWN);
        }
        if (receipt == null) return failed(context, ActionCodes.UNCONFIRMED, "place-no-receipt", ActionStatus.UNKNOWN);
        if (receipt.status() != ActionStatus.NOT_SENT && receipt.status() != ActionStatus.REJECTED) {
            context.markEffectSent();
        }
        if (receipt.status() == ActionStatus.ACCEPTED) context.state(ActionState.DONE);
        return receipt;
    }

    private static BlockPos placed(BlockPos p, BlockFace face) {
        return switch (face) {
            case DOWN -> new BlockPos(p.x(), p.y() - 1, p.z());
            case UP -> new BlockPos(p.x(), p.y() + 1, p.z());
            case NORTH -> new BlockPos(p.x(), p.y(), p.z() - 1);
            case SOUTH -> new BlockPos(p.x(), p.y(), p.z() + 1);
            case WEST -> new BlockPos(p.x() - 1, p.y(), p.z());
            case EAST -> new BlockPos(p.x() + 1, p.y(), p.z());
        };
    }

    private static BlockView find(com.gtnhrts.rts.api.world.WorldSnapshot view, BlockPos pos) {
        for (BlockView block : view.blocks()) if (block.pos().equals(pos)) return block;
        return null;
    }
}
