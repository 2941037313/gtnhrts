package com.gtnhrts.rts.api.ext;

public interface ExtensionPoint<T> {

    String id();

    Class<T> type();
}
