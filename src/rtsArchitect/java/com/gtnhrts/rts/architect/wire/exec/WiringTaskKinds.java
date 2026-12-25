package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.core.TaskKind;

/** Frozen task kind and parameter names; no other instruction kinds are created. */
public final class WiringTaskKinds {
    public static final TaskKind TASK_KIND = new TaskKind("architect.wire");
    public static final String WIRING_ID = "wiringId";
    public static final String DIMENSION = "dimension";
    public static final String FAMILY = "family";
    public static final String CABLE_ID = "cableId";
    public static final String ENDPOINTS = "endpoints";
    public static final String CONSTRAINTS = "constraints";
    public static final String JUNCTION_ALLOWED = "junctionAllowed";
    public static final String REUSE_EXISTING = "reuseExisting";
    public static final String VIA = "via";
    public static final String SOURCE_STORAGE = "sourceStorage";
    private WiringTaskKinds() { }
}
