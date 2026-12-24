package com.gtnhrts.rts.api.ui;

public interface MapProjection {

    double[] worldToScreen(double x, double y, double z);

    double[] screenToWorld(double sx, double sy, double anchorY);
}
