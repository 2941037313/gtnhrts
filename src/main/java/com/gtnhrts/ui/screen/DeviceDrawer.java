package com.gtnhrts.ui.screen;

/** One per browser. Remember the user's choice independently of the visible data and the selected identity. */
final class DeviceDrawer<K> {
    private K selected;
    private boolean expanded;
    private boolean initial = true;

    K selected() { return selected; }
    boolean initial() { return initial; }
    boolean open() { return expanded && selected != null; }

    void select(K key) {
        selected = key;
        initial = false;
    }

    void expand(K key) {
        select(key);
        expanded = true;
    }

    void hide() { expanded = false; }

    void clear() {
        // Keep the drawer preference but never silently point a command at the next row.
        select(null);
    }
}
