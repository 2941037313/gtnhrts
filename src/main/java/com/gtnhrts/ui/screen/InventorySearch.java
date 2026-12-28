package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.ui.screen.TerminalCatalog.SearchMode;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Search state belongs to this GUI. Never retain NEI widgets across screens. */
final class InventorySearch {
    private SearchMode mode = TerminalCatalog.preference(RtsConfig.inventorySearchMode, SearchMode.NORMAL);
    private final Sync sync = new Sync();
    private boolean visible;
    private boolean initialized;
    private LiquidWidgets.TextInput field;

    static final class Sync {
        private String lastLocal, lastRemote, pendingEdit;
        record Change(String local, String remote) {}

        Change update(String local, String remote, boolean editingHere) {
            if (remote == null) return new Change(local, null);
            boolean first = lastLocal == null;
            if (pendingEdit != null) {
                local = pendingEdit;
                if (local.equals(remote)) pendingEdit = null;
                lastLocal = lastRemote = local;
                return new Change(local, pendingEdit);
            }
            if (!local.equals(remote)) {
                boolean useRemote = first ? local.isEmpty()
                        : !remote.equals(lastRemote) && (!editingHere || local.equals(lastLocal));
                if (useRemote) local = remote;
            }
            lastLocal = lastRemote = local;
            return new Change(local, local.equals(remote) ? null : local);
        }

        void edited(String value) {
            pendingEdit = value;
        }

        void close() {
            lastLocal = lastRemote = pendingEdit = null;
        }
    }

    void enter(LiquidWidgets ui, LiquidWidgets.TextInput input) {
        if (field != input) {
            field = input;
            field.onChange = this::edited;
        }
        if (!visible) {
            visible = true;
            if (!initialized && field.value.isEmpty() && mode.remember()) {
                field.value = RtsConfig.inventoryLastQuery;
                field.syncCaret();
            }
            initialized = true;
            if (mode.autoFocus() && !ui.hasFocusedInput() && !NeiBridge.isAnyTextFieldFocused()) ui.setFocusedInputId(field.id);
        }
        if (mode != SearchMode.NEI) return;
        String remote = NeiBridge.inventoryQuery();
        if (remote == null) return;
        var change = sync.update(field.value, remote, field.id.equals(ui.getFocusedInputId()));
        if (!field.value.equals(change.local())) {
            field.value = change.local();
            field.syncCaret();
        }
        if (change.remote() != null) NeiBridge.inventoryQuery(change.remote());
    }

    private void edited() {
        if (mode == SearchMode.NEI) {
            sync.edited(field.value);
            NeiBridge.inventoryQuery(field.value);
        }
        if (mode.remember()) save();
    }

    void leave() {
        if (!visible) return;
        visible = false;
        sync.close();
        save();
        if (!mode.remember() && field != null) {
            field.value = "";
            field.syncCaret();
        }
    }

    void cycle(int direction, LiquidWidgets ui) {
        if (mode == SearchMode.NEI) sync.close();
        mode = mode.next(direction);
        if (!NeiBridge.isCommanderNeiActive() && mode == SearchMode.NEI) mode = mode.next(direction);
        save();
        ui.setFocusedInputId(mode.autoFocus() && field != null ? field.id : null);
    }

    private void save() {
        String value = mode.remember() && field != null ? field.value : "";
        if (!value.equals(RtsConfig.inventoryLastQuery) || !mode.name().equals(RtsConfig.inventorySearchMode)) {
            RtsConfig.inventorySearchMode = mode.name();
            RtsConfig.inventoryLastQuery = value;
            RtsConfig.save();
        }
    }

    SearchMode mode() { return mode; }
    String description() {
        return switch (mode) {
            case NORMAL -> zhEn("点击搜索框再输入", "Click the search box to type");
            case FOCUS -> zhEn("打开库存后直接输入，下次打开时清空", "Focus on open, clear on close");
            case REMEMBER -> zhEn("打开库存后直接输入，保留上次的内容", "Focus and keep your last search");
            case NEI -> zhEn("保留搜索内容，同时更新 NEI 搜索框", "Remember search and sync with NEI");
        };
    }
}
