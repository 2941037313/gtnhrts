package com.gtnhrts.rts.core.view;

@FunctionalInterface
public interface ViewSubscriber<T> {

    void onView(ViewSnapshot<T> snapshot);
}
