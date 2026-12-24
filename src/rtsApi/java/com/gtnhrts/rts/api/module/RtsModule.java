package com.gtnhrts.rts.api.module;

public interface RtsModule {

    ModuleDescriptor descriptor();

    void onLoad(RtsContext ctx);

    default void onEnable(RtsContext ctx) {}

    default void onDisable(RtsContext ctx) {}

    default void onUnload(RtsContext ctx) {}
}
