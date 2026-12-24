package com.gtnhrts.rts.core.control;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import java.util.Objects;

/** Single-writer player-control state machine; all methods are main-thread only. */
public final class ControlStateMachine implements PlayerControl {

    private static final String OWNERSHIP_REQUIRED = "RTS-CORE-011";

    private long worldRevision;
    private ControlOwner owner;
    private Reason reason;
    private long sinceTick;
    private long revision;
    private ControlLease lease;
    private long nextLeaseId = 1L;
    private ControlTransition lastTransition;

    public ControlStateMachine(long initialWorldRevision) {
        if (initialWorldRevision < 0L) {
            throw new IllegalArgumentException("initialWorldRevision must be non-negative");
        }
        this.worldRevision = initialWorldRevision;
        this.owner = ControlOwner.AUTO;
        this.reason = Reason.NONE;
        this.lastTransition = new ControlTransition(
                ControlOwner.AUTO, ControlOwner.AUTO, Reason.NONE, Reason.NONE,
                ControlCause.INIT, true, "", 0L, 0L, false);
    }

    @Override
    public ControlOwner owner() {
        return owner;
    }

    @Override
    public Reason reason() {
        return reason;
    }

    @Override
    public long sinceTick() {
        return sinceTick;
    }

    @Override
    public boolean canAutoRun() {
        return owner == ControlOwner.AUTO;
    }

    @Override
    public PlayerControlState state() {
        return new PlayerControlState(owner, reason, sinceTick, revision, lease);
    }

    @Override
    public void requestPlayerOwnership(Reason requestedReason, long tick) {
        Objects.requireNonNull(requestedReason, "reason");
        requireTick(tick);
        if (!isOwnershipReason(requestedReason)) {
            throw new IllegalArgumentException("unsupported player ownership reason: " + requestedReason);
        }
        if (owner == ControlOwner.PAUSED || owner == ControlOwner.STOPPED) {
            recordNoop(tick);
            return;
        }
        ControlOwner target = requestedReason == Reason.MANUAL_INPUT ? ControlOwner.PLAYER : ControlOwner.WAITING_PLAYER;
        if (owner == target && reason == requestedReason) {
            recordNoop(tick);
            return;
        }
        apply(target, requestedReason, ControlCause.PLAYER_OWNERSHIP, tick, null);
    }

    @Override
    public void requestPause(Reason requestedReason, long tick) {
        Objects.requireNonNull(requestedReason, "reason");
        if (requestedReason != Reason.USER_PAUSE) {
            throw new IllegalArgumentException("only USER_PAUSE may request a pause");
        }
        requireTick(tick);
        if (owner == ControlOwner.PAUSED || owner == ControlOwner.STOPPED) {
            recordNoop(tick);
            return;
        }
        apply(ControlOwner.PAUSED, Reason.USER_PAUSE, ControlCause.PAUSE, tick, null);
    }

    @Override
    public void requestResume(long tick) {
        requireTick(tick);
        if (owner == ControlOwner.AUTO) {
            recordNoop(tick);
            return;
        }
        if (owner == ControlOwner.PLAYER || owner == ControlOwner.WAITING_PLAYER) {
            recordRejected(tick);
            return;
        }
        apply(ControlOwner.AUTO, Reason.NONE, ControlCause.RESUME, tick, null);
    }

    @Override
    public void requestEmergencyStop(long tick) {
        requireTick(tick);
        if (owner == ControlOwner.STOPPED) {
            recordNoop(tick);
            return;
        }
        apply(ControlOwner.STOPPED, Reason.EMERGENCY_STOP, ControlCause.EMERGENCY_STOP, tick, null);
    }

    @Override
    public void requestAutoAfterPlayer(long tick) {
        requireTick(tick);
        if (owner != ControlOwner.PLAYER && owner != ControlOwner.WAITING_PLAYER) {
            recordRejected(tick);
            return;
        }
        apply(ControlOwner.AUTO, Reason.NONE, ControlCause.AUTO_AFTER_PLAYER, tick, null);
    }

    @Override
    public ControlLease acquireAuto(TaskId taskId, long tick) {
        Objects.requireNonNull(taskId, "taskId");
        requireTick(tick);
        if (owner != ControlOwner.AUTO || lease != null) {
            recordRejected(tick);
            return null;
        }
        ControlLease acquired = new ControlLease(nextLeaseId++, taskId, tick, worldRevision);
        apply(ControlOwner.AUTO, reason, ControlCause.LEASE_ACQUIRED, tick, acquired);
        return acquired;
    }

    @Override
    public boolean releaseAuto(ControlLease candidate, long tick) {
        Objects.requireNonNull(candidate, "lease");
        requireTick(tick);
        if (lease == null || !lease.equals(candidate)) {
            recordRejected(tick);
            return false;
        }
        apply(owner, reason, ControlCause.LEASE_RELEASED, tick, null);
        return true;
    }

    /** Reports the latest world revision; invalidates a lease bound to a different revision. */
    public boolean onWorldRevision(long worldRevision, long tick) {
        requireNonNegative(worldRevision, "worldRevision");
        requireTick(tick);
        if (worldRevision == this.worldRevision) {
            recordNoop(tick);
            return false;
        }
        this.worldRevision = worldRevision;
        if (lease != null && lease.worldRevision() != worldRevision) {
            apply(owner, reason, ControlCause.LEASE_INVALIDATED, tick, null);
            return true;
        }
        recordNoop(tick);
        return false;
    }

    public ControlTransition lastTransition() {
        return lastTransition;
    }

    public long worldRevision() {
        return worldRevision;
    }

    public ControlLease currentLease() {
        return lease;
    }

    private static boolean isOwnershipReason(Reason value) {
        return value == Reason.MANUAL_INPUT
                || value == Reason.GUI_OPEN
                || value == Reason.DIMENSION_CHANGE
                || value == Reason.WORLD_EXIT
                || value == Reason.SESSION_LOST
                || value == Reason.RECOVERY;
    }

    private static void requireTick(long tick) {
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be non-negative");
        }
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0L) {
            throw new IllegalArgumentException(name + " must be non-negative");
        }
    }

    private void apply(ControlOwner targetOwner, Reason targetReason, ControlCause cause, long tick,
            ControlLease targetLease) {
        ControlOwner oldOwner = owner;
        Reason oldReason = reason;
        ControlLease oldLease = lease;
        long nextRevision = revision + 1L;
        boolean leaseChanged = !Objects.equals(oldLease, targetLease);
        owner = targetOwner;
        reason = targetReason;
        lease = targetLease;
        sinceTick = tick;
        revision = nextRevision;
        lastTransition = new ControlTransition(oldOwner, targetOwner, oldReason, targetReason, cause,
                true, "", tick, nextRevision, leaseChanged);
    }

    private void recordNoop(long tick) {
        lastTransition = new ControlTransition(owner, owner, reason, reason, ControlCause.NOOP,
                true, "", tick, revision, false);
    }

    private void recordRejected(long tick) {
        lastTransition = new ControlTransition(owner, owner, reason, reason, ControlCause.REJECTED,
                false, OWNERSHIP_REQUIRED, tick, revision, false);
    }
}
