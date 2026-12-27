package com.gtnhrts.ui.screen;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.world.BlockPos3;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable targets for one batch. A scroll position or a group badge is never an address. */
final class DeviceSelection {
    private final Map<BlockPos3, Device> devices = new LinkedHashMap<>();
    private final Map<String, ProductionLine> lines = new LinkedHashMap<>();
    private Object visible;
    private int revision;

    int revision() { return revision; }
    int size() { return devices.size() + lines.size(); }
    List<Device> devices() { return List.copyOf(devices.values()); }
    List<ProductionLine> lines() { return List.copyOf(lines.values()); }

    int selectedCount(Group group) {
        int count = 0;
        for (var row : group.members()) if (devices.containsKey(row.station().pos)) count++;
        return count;
    }

    boolean checked(Group group) { return selectedCount(group) == group.count(); }

    boolean checked(ProductionLine line) { return lines.get(line.id) == line; }

    void toggle(Group group) {
        boolean uncheck = checked(group);
        for (var row : group.members()) {
            if (uncheck) devices.remove(row.station().pos);
            else devices.put(row.station().pos, row);
        }
        revision++;
    }

    void toggle(ProductionLine line) {
        if (checked(line)) lines.remove(line.id);
        else lines.put(line.id, line);
        revision++;
    }

    void selectDevices(List<Group> groups) {
        devices.clear();
        for (var group : groups) for (var row : group.members()) devices.put(row.station().pos, row);
        revision++;
    }

    void selectLines(List<ProductionLine> found) {
        lines.clear();
        for (var line : found) lines.put(line.id, line);
        revision++;
    }

    // Reconcile only when the visible result changes, never once per frame.
    void retainDevices(List<Group> groups) {
        if (visible == groups) return;
        visible = groups;
        if (devices.isEmpty()) return;
        var live = new java.util.HashSet<BlockPos3>();
        for (var group : groups) {
            for (var row : group.members()) {
                var old = devices.get(row.station().pos);
                if (old != null && DeviceAccess.sameDevice(old, row.station(), row.partner(), row.network()))
                    live.add(row.station().pos);
            }
        }
        if (devices.keySet().retainAll(live)) revision++;
    }

    void retainLines(List<ProductionLine> found) {
        if (visible == found) return;
        visible = found;
        if (lines.isEmpty()) return;
        var live = new java.util.HashSet<String>();
        for (var line : found) if (checked(line)) live.add(line.id);
        if (lines.keySet().retainAll(live)) revision++;
    }
}
