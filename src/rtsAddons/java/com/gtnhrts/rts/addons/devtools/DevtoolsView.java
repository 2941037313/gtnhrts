package com.gtnhrts.rts.addons.devtools;
public record DevtoolsView(boolean enabled, boolean recording, int bufferedEvents, long droppedEvents, int capacity) {}
