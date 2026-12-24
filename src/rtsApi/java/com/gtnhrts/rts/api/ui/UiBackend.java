package com.gtnhrts.rts.api.ui;

public interface UiBackend {

    String id();

    boolean available();

    UiState state();

    void attach(UiHost host);

    void detach();

    UiInputReply onInput(UiInputEvent e);

    void tick(long tick);
}
