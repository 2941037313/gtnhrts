package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Neutral P046 implementation of non-window actions: sends at most one synthetic mouse button per
 * call through P044 SyntheticInputPort and verifies via a fresh P029 snapshot plus held probe.
 * It never imports Minecraft, opens/writes windows, consumes inventory or fabricates acceptance.
 */
public final class SyntheticBlockActionPort implements BlockActionPort {
    @Override
    public ActionReceipt perform(ActionContext context, TargetAimVerifier.Verdict aim, long tick) {
        ActionKind kind = context.kind();
        if (context == null || aim == null || !aim.ok() || tick < 0L) {
            return receipt(context, ActionStatus.REJECTED, ActionCodes.INT_STALE, tick, "aim", "invalid");
        }
        Optional<SyntheticInputPort> input = context.find(SyntheticInputPort.class);
        Optional<PlayerControl> control = context.find(PlayerControl.class);
        if (input.isEmpty() || control.isEmpty()) {
            return receipt(context, ActionStatus.REJECTED, ActionCodes.UNSUPPORTED, tick,
                    "reason", "input-port-unavailable");
        }
        if (!control.get().canAutoRun()) {
            return receipt(context, ActionStatus.NOT_SENT, ActionCodes.INT_YIELDED, tick,
                    "reason", "not-auto");
        }
        WorldSnapshot before = aim.snapshot();
        BlockPos target = aim.target().pos().pos();
        BlockPos placement = placedPos(target, aim.target().face());
        BlockView beforeBlock = at(before, target);
        BlockView beforePlace = at(before, placement);
        Optional<HeldToolView> heldBefore = held(context, before, HeldToolProbe.Hand.MAIN);
        if (kind == ActionKind.USE && before.player().openWindowId() != 0L) {
            return receipt(context, ActionStatus.REJECTED, ActionCodes.UNSUPPORTED, tick,
                    "reason", "window-already-open");
        }
        int button = kind == ActionKind.USE || kind == ActionKind.PLACE ? 1 : 0;
        InputEvent event = new InputEvent(tick, InputKind.MOUSE_BUTTON, InputOwner.WORLD, 0, button,
                0.0d, 0.0d, true);
        boolean sent;
        try {
            sent = input.get().send(event, control.get());
        } catch (RuntimeException unavailable) {
            sent = false;
        }
        if (!sent) {
            context.evidence("input_accepted", "false");
            return receipt(context, ActionStatus.REJECTED, ActionCodes.REJECTED, tick,
                    "reason", "synthetic-input-rejected");
        }
        context.markEffectSent();
        context.evidence("input_accepted", "true");
        if (kind == ActionKind.ATTACK) {
            return receipt(context, ActionStatus.SENT, "", tick, "swing", "one");
        }
        WorldSnapshot after = read(context, before);
        if (after == null) {
            context.evidence("readback", "missing");
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                    "reason", "readback-unavailable");
        }
        context.evidence("window_id", after.player().openWindowId());
        if (after.player().openWindowId() != 0L) {
            input.get().releaseAll("use-window");
            context.evidence("window_opened", "true");
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNSUPPORTED, tick,
                    "reason", "use-opened-window");
        }
        return switch (kind) {
            case USE -> verifyUse(context, before, after, beforeBlock, heldBefore, tick);
            case PLACE -> verifyPlace(context, before, after, beforePlace, placement, heldBefore, tick);
            case BREAK -> verifyBreak(context, before, after, beforeBlock, heldBefore, tick);
            default -> receipt(context, ActionStatus.REJECTED, ActionCodes.UNSUPPORTED, tick,
                    "reason", "not-nonwindow-action");
        };
    }

    @Override
    public void release(ActionContext context, String reason) {
        if (context == null) return;
        try {
            context.find(SyntheticInputPort.class).ifPresent(port -> port.releaseAll(
                    reason == null ? "action" : reason));
        } catch (RuntimeException ignored) {
        }
    }

    private static ActionReceipt verifyUse(ActionContext context, WorldSnapshot before, WorldSnapshot after,
            BlockView beforeBlock, Optional<HeldToolView> heldBefore, long tick) {
        BlockPos target = contextTarget(context);
        BlockView afterBlock = at(after, target);
        Optional<HeldToolView> heldAfter = held(context, after, HeldToolProbe.Hand.MAIN);
        String blockBefore = token(beforeBlock);
        String blockAfter = token(afterBlock);
        String itemBefore = item(heldBefore);
        String itemAfter = item(heldAfter);
        context.evidence("block_before", blockBefore);
        context.evidence("block_after", blockAfter);
        context.evidence("item_before", itemBefore);
        context.evidence("item_after", itemAfter);
        if (beforeBlock == null || afterBlock == null) {
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                    "reason", "block-readback-missing");
        }
        if (!afterBlock.loaded()) {
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                    "reason", "block-unloaded");
        }
        boolean blockChanged = !beforeBlock.blockId().equals(afterBlock.blockId())
                || !beforeBlock.stateKey().equals(afterBlock.stateKey());
        boolean itemChanged = heldBefore.isPresent() && heldAfter.isPresent()
                && (!heldBefore.get().itemToken().equals(heldAfter.get().itemToken())
                || heldBefore.get().count() != heldAfter.get().count());
        if (blockChanged || itemChanged) {
            return receipt(context, ActionStatus.ACCEPTED, "", tick, "verified", "use-readback");
        }
        return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                "reason", "use-unchanged");
    }

    private static ActionReceipt verifyPlace(ActionContext context, WorldSnapshot before, WorldSnapshot after,
            BlockView beforePlace, BlockPos placement, Optional<HeldToolView> heldBefore, long tick) {
        BlockView afterPlace = at(after, placement);
        Optional<HeldToolView> heldAfter = held(context, after, HeldToolProbe.Hand.MAIN);
        context.evidence("block_before", token(beforePlace));
        context.evidence("block_after", token(afterPlace));
        context.evidence("item_before", item(heldBefore));
        context.evidence("item_after", item(heldAfter));
        if (afterPlace == null || !afterPlace.loaded()) {
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                    "reason", "placement-readback-missing");
        }
        boolean changed = beforePlace == null || !beforePlace.blockId().equals(afterPlace.blockId())
                || !beforePlace.stateKey().equals(afterPlace.stateKey());
        if (!changed) {
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.UNCONFIRMED, tick,
                    "reason", "placement-unchanged");
        }
        boolean consumed = heldBefore.isPresent() && heldAfter.isPresent()
                && (heldAfter.get().count() < heldBefore.get().count()
                || !heldAfter.get().itemToken().equals(heldBefore.get().itemToken()));
        if (consumed) return receipt(context, ActionStatus.ACCEPTED, "", tick, "verified", "place-readback");
        context.evidence("item_consumption", "unconfirmed");
        return receipt(context, ActionStatus.PARTIAL, ActionCodes.REJECTED, tick,
                "verified", "place-without-confirmed-consumption");
    }

    private static ActionReceipt verifyBreak(ActionContext context, WorldSnapshot before, WorldSnapshot after,
            BlockView beforeBlock, Optional<HeldToolView> heldBefore, long tick) {
        BlockPos target = contextTarget(context);
        BlockView afterBlock = at(after, target);
        Optional<HeldToolView> heldAfter = held(context, after, HeldToolProbe.Hand.MAIN);
        context.evidence("block_before", token(beforeBlock));
        context.evidence("block_after", token(afterBlock));
        context.evidence("tool_durability", heldAfter.map(h -> Integer.toString(h.durability())).orElse("unknown"));
        if (afterBlock == null || !afterBlock.loaded()) {
            return receipt(context, ActionStatus.UNKNOWN, ActionCodes.TARGET_CHANGED, tick,
                    "reason", "break-readback-missing");
        }
        boolean broken = afterBlock.passable() && (beforeBlock == null
                || !beforeBlock.blockId().equals(afterBlock.blockId())
                || !beforeBlock.stateKey().equals(afterBlock.stateKey()));
        if (broken) {
            if (heldBefore.isPresent() && heldAfter.isPresent()) {
                context.evidence("tool_durability_before", Integer.toString(heldBefore.get().durability()));
            }
            return receipt(context, ActionStatus.ACCEPTED, "", tick, "verified", "break-readback");
        }
        boolean changedOther = beforeBlock == null || !beforeBlock.blockId().equals(afterBlock.blockId())
                || !beforeBlock.stateKey().equals(afterBlock.stateKey());
        if (changedOther) {
            return receipt(context, ActionStatus.REJECTED, ActionCodes.TARGET_CHANGED, tick,
                    "reason", "break-target-replaced");
        }
        return receipt(context, ActionStatus.SENT, "", tick, "progress", "break-not-yet-confirmed");
    }

    private static BlockPos contextTarget(ActionContext context) {
        return new BlockPos(Integer.parseInt(context.request().required("x")),
                Integer.parseInt(context.request().required("y")),
                Integer.parseInt(context.request().required("z")));
    }

    private static Optional<HeldToolView> held(ActionContext context, WorldSnapshot snapshot, HeldToolProbe.Hand hand) {
        try {
            Optional<HeldToolProbe> probe = context.find(HeldToolProbe.class);
            if (probe.isEmpty()) return Optional.empty();
            Optional<HeldToolView> found = probe.get().read(snapshot, hand);
            return found == null ? Optional.empty() : found;
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }

    private static WorldSnapshot read(ActionContext context, WorldSnapshot before) {
        try {
            Optional<WorldQuery> query = context.find(WorldQuery.class);
            if (query.isEmpty()) return null;
            return query.get().snapshot(new ViewScope(before.dimension(), before.player().feet(), 8));
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static BlockView at(WorldSnapshot snapshot, BlockPos pos) {
        for (BlockView block : snapshot.blocks()) if (block.pos().equals(pos)) return block;
        return null;
    }

    private static BlockPos placedPos(BlockPos target, com.gtnhrts.rts.api.world.BlockFace face) {
        return switch (face) {
            case DOWN -> new BlockPos(target.x(), target.y() - 1, target.z());
            case UP -> new BlockPos(target.x(), target.y() + 1, target.z());
            case NORTH -> new BlockPos(target.x(), target.y(), target.z() - 1);
            case SOUTH -> new BlockPos(target.x(), target.y(), target.z() + 1);
            case WEST -> new BlockPos(target.x() - 1, target.y(), target.z());
            case EAST -> new BlockPos(target.x() + 1, target.y(), target.z());
        };
    }

    private static String token(BlockView view) {
        return view == null ? "missing" : view.blockId() + "|" + view.stateKey();
    }

    private static String item(Optional<HeldToolView> held) {
        return held.map(h -> h.itemToken() + "|" + h.count()).orElse("unknown");
    }

    private static ActionReceipt receipt(ActionContext context, ActionStatus status, String code, long tick,
            String... evidence) {
        Map<String, String> map = new LinkedHashMap<>(context.snapshotEvidence().entries());
        for (int i = 0; i + 1 < evidence.length; i += 2) map.put(evidence[i], evidence[i + 1]);
        return new ActionReceipt(context.instructionIdText(), context.kind(), status, new ActionEvidence(map), tick, code);
    }
}
