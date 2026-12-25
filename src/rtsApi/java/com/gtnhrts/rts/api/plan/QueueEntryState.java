package com.gtnhrts.rts.api.plan;

/** C05 queue-entry lifecycle. */
public enum QueueEntryState { QUEUED, PLANNING, EXECUTING, WAITING_MANUAL, COMPLETED, FAILED, CANCELLED }
