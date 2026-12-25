package com.gtnhrts.rts.addons.ai.provider;

/** Synchronous provider port intended to run on P132's bounded background worker, never the main thread. */
public interface ProviderClient {
    ProviderResult chat(ProviderRequest request, CancelToken cancel, StreamSink sink);
}
