package com.gtnhrts.rts.api.core;

public interface CancelToken {

    boolean isCancelled();

    static CancelToken none() {
        return () -> false;
    }
}
