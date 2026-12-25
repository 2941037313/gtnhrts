package com.gtnhrts.rts.api.ext.ai;
public enum ToolRequestState {
    PENDING, APPROVED, EXECUTING, SUCCEEDED, FAILED, UNCERTAIN, DENIED, CANCELLED;
    public boolean terminal() { return this == SUCCEEDED || this == FAILED || this == UNCERTAIN || this == DENIED || this == CANCELLED; }
    public boolean submitted() { return this == EXECUTING || this == SUCCEEDED || this == FAILED || this == UNCERTAIN; }
}
