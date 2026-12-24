package com.gtnhrts.rts.api.ui;

public interface UiHost {

    void requestRender();

    void openScreen(PageId p);

    void closeScreen();

    boolean isScreenOpen();

    void capturePointer(boolean on);

    void setTextInput(boolean on, int x, int y, int w, int h);

    void publish(Overlay o);

    void clearOverlays(PageId owner);
}
