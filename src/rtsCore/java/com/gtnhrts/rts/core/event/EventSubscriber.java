package com.gtnhrts.rts.core.event;

@FunctionalInterface
public interface EventSubscriber {

    void onEvent(DomainEvent event);
}
