package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;

/** Captures only a press inside the task panel. A short click is dispatched on release. */
final class TaskPanelDrag {
    private boolean pressed, dragging;
    private int startX, startY, dx, dy;
    private double originX, originY;

    boolean manual() {
        return dragging || RtsConfig.taskPanelX >= 0 && RtsConfig.taskPanelY >= 0;
    }

    double x(double room) { return position(room, originX + dx, RtsConfig.taskPanelX); }
    double y(double room) { return position(room, originY + dy, RtsConfig.taskPanelY); }

    private double position(double room, double dragged, int saved) {
        return Math.max(0, Math.min(room, dragging ? dragged : room * saved / 10000.0));
    }

    void reset() { pressed = dragging = false; }

    boolean handle(TaskIslandPanel panel, int x, int y, int button, boolean down,
                   double left, double top, double roomX, double roomY) {
        return handle(panel, x, y, button, down, left, top, roomX, roomY, false);
    }

    boolean handle(TaskIslandPanel panel, int x, int y, int button, boolean down,
                   double left, double top, double roomX, double roomY, boolean insidePill) {
        if (button == 0 && down) {
            reset();
            if (!insidePill && !panel.contains(x, y)) return false;
            pressed = true;
            startX = x;
            startY = y;
            originX = left;
            originY = top;
            return true;
        }
        if (!pressed || button != -1 && button != 0) return false;
        dx = x - startX;
        dy = y - startY;
        dragging |= dx * dx + dy * dy > 16;
        if (button == 0) {
            if (dragging) {
                RtsConfig.taskPanelX = (int) Math.round(10000 * x(roomX) / Math.max(1, roomX));
                RtsConfig.taskPanelY = (int) Math.round(10000 * y(roomY) / Math.max(1, roomY));
                RtsConfig.save();
            } else panel.click(startX, startY, 0);
            reset();
        }
        return true;
    }
}
