package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.ui.UiCommand;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Module action gate. It returns commands only; P028/ConfigService owns actual enable/disable. */
public final class ModuleDetailView {
    public record Decision(boolean allowed, boolean confirmationRequired, String commandType, Map<String,Object> args, String code, String messageKey, String noticeKey) {
        public Decision { args = Map.copyOf(args); code = code == null ? "" : code; messageKey = messageKey == null ? "" : messageKey; noticeKey = noticeKey == null ? "" : noticeKey; }
    }
    private final ModuleRow row;
    public ModuleDetailView(ModuleRow row) { this.row = Objects.requireNonNull(row); }
    public ModuleRow row() { return row; }
    public Decision requestEnable(boolean confirmed) {
        if (row.enabled()) return deny("RTS-UI-003", "rts.ui.settings.module.alreadyEnabled");
        if (row.state() == ModuleState.UNAVAILABLE) return deny("RTS-MOD-010", "rts.ui.settings.module.unavailable");
        if (row.state() == ModuleState.FAILED) return deny("RTS-MOD-010", "rts.ui.settings.module.failed");
        if (!confirmed) return new Decision(false, true, "", Map.of(), "", "rts.ui.settings.confirm.enable", "");
        String notice = row.dataRetained() ? "rts.ui.settings.module.reenableReview" : "";
        return allow("rts.module.enable", notice);
    }
    public Decision requestDisable(boolean confirmed, boolean hasUnconfirmedOps) {
        if (row.required()) return deny("RTS-MOD-010", "rts.ui.settings.module.required");
        if (row.state() == ModuleState.UNAVAILABLE) return deny("RTS-MOD-010", "rts.ui.settings.module.unavailable");
        if (row.state() != ModuleState.ENABLED) return deny("RTS-UI-003", "rts.ui.settings.module.alreadyDisabled");
        if (row.hasInFlight()) return deny("RTS-UI-003", "rts.ui.settings.module.inFlight");
        if (hasUnconfirmedOps) return deny("RTS-UI-003", "rts.ui.settings.module.unconfirmed");
        if (!confirmed) return new Decision(false, true, "", Map.of(), "", "rts.ui.settings.confirm.disable", "");
        return allow("rts.module.disable", "rts.ui.settings.module.dataRetained");
    }
    private Decision allow(String type, String notice) { Map<String,Object> args = new LinkedHashMap<>(); args.put("module", row.id().value()); return new Decision(true, false, type, args, "", "", notice); }
    private static Decision deny(String code, String key) { return new Decision(false, false, "", Map.of(), code, key, ""); }
    public UiCommand command(String requestId, Decision decision) {
        Objects.requireNonNull(decision); if (!decision.allowed()) throw new IllegalStateException("module action not allowed");
        if (!"rts.module.enable".equals(decision.commandType()) && !"rts.module.disable".equals(decision.commandType())) throw new IllegalArgumentException("not a module command");
        return new UiCommand(Objects.requireNonNull(requestId), CommandOrigin.PLAYER_UI, decision.commandType(), decision.args(), null, false);
    }
}
