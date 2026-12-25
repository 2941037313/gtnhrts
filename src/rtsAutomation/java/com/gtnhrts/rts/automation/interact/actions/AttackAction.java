package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Optional;

/**
 * Bounded single-entity attacks via injected read-only entity health probe plus P044 synthetic
 * left swing. Player/tamed targets are forbidden; no sweeping, AoE, taming or infinite swings.
 */
public final class AttackAction extends ActionDriver {
    public record EntityState(String entityId, String typeId, boolean player, boolean tamed,
            double health, boolean alive) {
        public EntityState {
            if (entityId == null || entityId.isEmpty() || typeId == null || !Double.isFinite(health)
                    || health < 0.0d) throw new IllegalArgumentException("entity state");
        }
    }

    /** Host-registered read-only entity probe; absence is an explicit unsupported fail-closed path. */
    @FunctionalInterface
    public interface EntityProbe {
        Optional<EntityState> read(WorldSnapshot view, String entityId, BlockPos target, long tick);
    }
    private record IdentityVerdict(String code, String reason) { }

    @Override
    protected ActionReceipt performReady(ActionContext context) {
        ActionRequest req = context.request();
        int maxSwings = Integer.parseInt(req.get("maxSwings"));
        int cooldown = Integer.parseInt(req.get("swingCooldownTicks"));
        int swings = context.attachment("swingCount", Integer.class).orElse(0);
        long readyAt = context.attachment("swingReadyAt", Long.class).orElse(0L);
        if (swings >= maxSwings) {
            return failed(context, ActionCodes.UNCONFIRMED, "max-swings-reached", ActionStatus.UNKNOWN);
        }
        if (context.tick() < readyAt) return running(context);
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, target(req), face(req),
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "attack-recheck-failed", ActionStatus.REJECTED);
        context.attach("aim", aim);
        Optional<EntityProbe> probe = context.find(EntityProbe.class);
        if (probe.isEmpty()) return failed(context, ActionCodes.UNSUPPORTED, "entity-probe-unavailable",
                ActionStatus.REJECTED);
        EntityState before;
        try {
            before = probe.get().read(aim.snapshot(), req.get("entityId"), target(req), context.tick()).orElse(null);
        } catch (RuntimeException unavailable) {
            before = null;
        }
        if (before == null) return failed(context, ActionCodes.INT_NO_STANDING, "entity-absent", ActionStatus.REJECTED);
        IdentityVerdict identity = validate(req, before);
        if (identity != null) {
            ActionStatus status = identity.code().equals(ActionCodes.INT_NO_STANDING)
                    ? ActionStatus.UNKNOWN : ActionStatus.REJECTED;
            return failed(context, identity.code(), identity.reason(), status);
        }
        context.evidence("entity_health_before", before.health());
        BlockActionPort port = context.find(BlockActionPort.class).orElseGet(SyntheticBlockActionPort::new);
        ActionReceipt swing;
        try {
            swing = port.perform(context, aim, context.tick());
        } catch (RuntimeException unavailable) {
            return failed(context, ActionCodes.UNCONFIRMED, "attack-port-failed", ActionStatus.UNKNOWN);
        }
        if (swing == null) return failed(context, ActionCodes.UNCONFIRMED, "attack-no-receipt", ActionStatus.UNKNOWN);
        if (swing.status() == ActionStatus.NOT_SENT || swing.status() == ActionStatus.REJECTED) return swing;
        context.markEffectSent();
        swings++;
        context.attach("swingCount", swings);
        context.attach("swingReadyAt", context.tick() + Math.max(0, cooldown));
        context.evidence("swings", swings);
        EntityState after;
        try {
            after = probe.get().read(aim.snapshot(), req.get("entityId"), target(req), context.tick()).orElse(null);
        } catch (RuntimeException unavailable) {
            after = null;
        }
        if (after == null) {
            return failed(context, ActionCodes.INT_NO_STANDING, "entity-disappeared", ActionStatus.REJECTED);
        }
        if (!after.alive() || after.health() <= 0.0d) {
            context.evidence("entity_health_after", "0");
            context.evidence("verified", "attack-readback");
            context.state(ActionState.DONE);
            return new ActionReceipt(context.instructionIdText(), ActionKind.ATTACK, ActionStatus.ACCEPTED,
                    context.snapshotEvidence(), context.tick(), "");
        }
        context.evidence("entity_health_after", after.health());
        if (after.health() < before.health() - 1.0e-9d) {
            context.evidence("verified", "attack-readback");
            context.state(ActionState.DONE);
            return new ActionReceipt(context.instructionIdText(), ActionKind.ATTACK, ActionStatus.ACCEPTED,
                    context.snapshotEvidence(), context.tick(), "");
        }
        if (swings >= maxSwings) {
            return failed(context, ActionCodes.UNCONFIRMED, "no-damage-max-swings", ActionStatus.UNKNOWN);
        }
        context.evidence("damage", "unconfirmed");
        return new ActionReceipt(context.instructionIdText(), ActionKind.ATTACK, ActionStatus.SENT,
                context.snapshotEvidence(), context.tick(), "");
    }

    private static IdentityVerdict validate(ActionRequest req, EntityState state) {
        if (!state.entityId().equals(req.get("entityId"))) {
            return new IdentityVerdict(ActionCodes.TARGET_CHANGED, "entity-identity");
        }
        String expectedType = req.get("entityType");
        if (expectedType != null && !expectedType.isEmpty() && !expectedType.equals(state.typeId())) {
            return new IdentityVerdict(ActionCodes.TARGET_CHANGED, "entity-type");
        }
        if (state.player() || state.tamed()) {
            return new IdentityVerdict(ActionCodes.TARGET_FORBIDDEN, "forbidden-target");
        }
        if (!state.alive() || state.health() <= 0.0d) {
            return new IdentityVerdict(ActionCodes.INT_NO_STANDING, "entity-not-alive");
        }
        return null;
    }
}
