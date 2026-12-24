package com.gtnhrts.rts.api.nav;

import com.gtnhrts.rts.api.core.TaskId;

/** The single player-control state machine contract; implementations preserve manual priority. */
public interface PlayerControl {

    enum Reason {
        NONE,
        USER_PAUSE,
        EMERGENCY_STOP,
        MANUAL_INPUT,
        GUI_OPEN,
        DIMENSION_CHANGE,
        WORLD_EXIT,
        SESSION_LOST,
        RECOVERY
    }

    ControlOwner owner();

    Reason reason();

    long sinceTick();

    /** True only while owner is AUTO. */
    boolean canAutoRun();

    PlayerControlState state();

    void requestPlayerOwnership(Reason reason, long tick);

    void requestPause(Reason reason, long tick);

    void requestResume(long tick);

    void requestEmergencyStop(long tick);

    void requestAutoAfterPlayer(long tick);

    ControlLease acquireAuto(TaskId taskId, long tick);

    boolean releaseAuto(ControlLease lease, long tick);
}
