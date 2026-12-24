package com.gtnhrts.rts.core.event;

@FunctionalInterface
public interface EventFailureHandler {

    void onFailure(SubscriptionId id, DomainEvent event, Throwable failure);
}
