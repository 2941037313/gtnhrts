package com.gtnhrts.rts.core.view;

@FunctionalInterface
public interface ViewFailureHandler {

    void onFailure(ViewSubscriptionId id, ViewKey key, Throwable failure);
}
