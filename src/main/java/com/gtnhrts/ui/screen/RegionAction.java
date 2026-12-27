package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.api.ui.UnifiedBindDraft.Context;
import com.gtnhrts.api.ui.UnifiedBindDraft.Mode;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Device actions have the same name and direction in both world views. */
enum RegionAction {
    RESTORE_MACHINE("机器解除拉黑", "Unblock machines", "restore"),
    REMOVE_MACHINE("拉黑机器", "Blacklist machines", "remove"),
    RESTORE_STORAGE("仓储解除拉黑", "Unblock storage", "restore"),
    REMOVE_STORAGE("拉黑仓储", "Blacklist storage", "remove"),
    PROTECT("保护区域", "Protect area", "passive"),
    LINE("产线区域", "Production area", "line");

    private final String zh, en;
    final String preview;

    RegionAction(String zh, String en, String preview) {
        this.zh = zh;
        this.en = en;
        this.preview = preview;
    }

    static RegionAction devices(boolean storage, boolean remove) {
        if (storage) return remove ? REMOVE_STORAGE : RESTORE_STORAGE;
        return remove ? REMOVE_MACHINE : RESTORE_MACHINE;
    }

    static String baseTitle() { return zhEn("限定基地范围", "Base boundary"); }

    static UnifiedBindDraft baseBoundary(UnifiedBindDraft.Selection onSave) {
        return UnifiedBindDraft.select(Context.AREAS, Mode.SELECT, baseTitle(), onSave);
    }

    UnifiedBindDraft pickDevices(boolean area, UnifiedBindDraft.Selection onSave) {
        if (this == PROTECT || this == LINE) throw new IllegalStateException("Not a device action");
        Context target = machines() ? Context.MACHINES : Context.STORAGE;
        return UnifiedBindDraft.select(target, area, removing() ? Mode.REMOVE : Mode.RESTORE, label(), onSave);
    }

    String label() { return zhEn(zh, en); }

    boolean machines() { return this == REMOVE_MACHINE || this == RESTORE_MACHINE; }

    boolean removing() { return this == REMOVE_MACHINE || this == REMOVE_STORAGE; }
}
