package com.gtnhrts.rts.test.core.command.testkit;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import java.util.Objects;

/** Minimal deterministic PlayerControl double recording emergency-stop requests for P015 tests. */
public final class FakePlayerControl implements PlayerControl {

    private ControlOwner owner = ControlOwner.AUTO;
    private Reason reason = Reason.NONE;
    private long sinceTick;
    private long revision = 1L;
    private ControlLease lease;
    private int emergencyStopCalls;
    private long lastEmergencyStopTick = -1L;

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
    public void requestPlayerOwnership(Reason why, long tick) {
        transition(ControlOwner.PLAYER, Objects.requireNonNull(why, "reason"), tick);
    }

    @Override
    public void requestPause(Reason why, long tick) {
        transition(ControlOwner.PAUSED, Objects.requireNonNull(why, "reason"), tick);
    }

    @Override
    public void requestResume(long tick) {
        transition(ControlOwner.AUTO, Reason.NONE, tick);
    }

    @Override
    public void requestEmergencyStop(long tick) {
        emergencyStopCalls++;
        lastEmergencyStopTick = tick;
        transition(ControlOwner.STOPPED, Reason.EMERGENCY_STOP, tick);
    }

    @Override
    public void requestAutoAfterPlayer(long tick) {
        transition(ControlOwner.AUTO, Reason.NONE, tick);
    }

    @Override
    public ControlLease acquireAuto(TaskId taskId, long tick) {
        Objects.requireNonNull(taskId, "taskId");
        if (owner != ControlOwner.AUTO) {
            throw new IllegalStateException("not AUTO");
        }
        lease = new ControlLease(revision++, taskId, tick, 0L);
        return lease;
    }

    @Override
    public boolean releaseAuto(ControlLease released, long tick) {
        if (lease != null && lease.equals(released)) {
            lease = null;
            revision++;
            sinceTick = tick;
            return true;
        }
        return false;
    }

    public int emergencyStopCalls() {
        return emergencyStopCalls;
    }

    public long lastEmergencyStopTick() {
        return lastEmergencyStopTick;
    }

    private void transition(ControlOwner nextOwner, Reason nextReason, long tick) {
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        owner = nextOwner;
        reason = nextReason;
        sinceTick = tick;
        revision++;
        lease = null;
    }
}
