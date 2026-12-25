package com.gtnhrts.rts.addons.ai.provider;
public interface StreamSink {
    void onDelta(String token);
    void onToolCall(ToolCall call);
    void onEnd(ProviderState state);
    void onError(ProviderError error);
    static StreamSink none() { return new StreamSink() {
        public void onDelta(String token) {} public void onToolCall(ToolCall call) {}
        public void onEnd(ProviderState state) {} public void onError(ProviderError error) {}
    }; }
}
