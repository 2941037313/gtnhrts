package com.gtnhrts.rts.api.plan;

/** C05 execution-stage lifecycle. */
public enum StageState { PENDING, READY, CLAIMED, LOADING, CONFIGURING, STARTING, WAITING, COLLECTING, DRAINING, RELEASING, DONE, FAILED, CANCELLED }
