package com.gtnhrts.rts.ui.page.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ModuleSettingsTest {
    private static ModuleDescriptor desc(String id, boolean required, boolean defaultOn, Set<ModuleId> requires, Set<String> optional) {
        return new ModuleDescriptor(new ModuleId(id), "1.0.0", ModuleSide.CLIENT, required, defaultOn, requires, optional, 1, 1);
    }
    private static ModuleStatus status(String id, ModuleState state, String reason, String key, List<String> missing) { return new ModuleStatus(new ModuleId(id), "1.0.0", state, reason, key, missing, false, 1L); }
    private static final ModuleId CORE = new ModuleId("core"), AUTOMATION = new ModuleId("automation"), TRANSFER = new ModuleId("transfer"), EXTRA = new ModuleId("extra");
    @Test void requiredStandardModulesCannotBeDisabledAndOptionalAvailabilityExplainsMissingDependencies() {
        List<ModuleDescriptor> desc = List.of(desc("core", true, true, Set.of(), Set.of()), desc("automation", false, true, Set.of(CORE), Set.of()), desc("transfer", false, false, Set.of(CORE), Set.of("optional-lib")), desc("extra", false, false, Set.of(), Set.of()));
        List<ModuleStatus> statuses = List.of(status("core", ModuleState.ENABLED, "", "", List.of()), status("automation", ModuleState.ENABLED, "", "", List.of()), status("transfer", ModuleState.UNAVAILABLE, "MODULE_MISSING", "rts.core.module.missingOptional", List.of("optional-lib")));
        ModuleListView list = new ModuleListView(desc, statuses, id -> false, Set.of(TRANSFER));
        assertEquals("core", list.rows().get(0).id().value()); assertTrue(list.rows().get(0).required());
        ModuleRow automation = list.find(AUTOMATION).orElseThrow(); assertTrue(automation.required()); assertTrue(automation.enabled());
        var blockCore = list.detail(CORE).requestDisable(true, false); assertFalse(blockCore.allowed()); assertEquals("RTS-MOD-010", blockCore.code()); assertEquals("rts.ui.settings.module.required", blockCore.messageKey());
        var blockStandard = list.detail(AUTOMATION).requestDisable(true, false); assertFalse(blockStandard.allowed()); assertEquals("RTS-MOD-010", blockStandard.code());
        ModuleRow transfer = list.find(TRANSFER).orElseThrow(); assertTrue(transfer.unavailable()); assertEquals("MODULE_MISSING", transfer.reasonCode()); assertEquals(List.of("optional-lib"), transfer.missing()); assertTrue(transfer.dataRetained());
        var force = list.detail(TRANSFER).requestEnable(true); assertFalse(force.allowed()); assertEquals("RTS-MOD-010", force.code()); assertEquals("rts.ui.settings.module.unavailable", force.messageKey());
        ModuleRow extra = list.find(EXTRA).orElseThrow(); assertEquals(ModuleState.UNAVAILABLE, extra.state()); assertEquals("MODULE_MISSING", extra.reasonCode()); assertEquals("rts.ui.settings.module.unavailable", extra.messageKey()); assertFalse(extra.enabled());
    }
    @Test void enableDisableRequireConfirmationFlagsInFlightUnconfirmedAndDataRetention() {
        List<ModuleDescriptor> desc = List.of(desc("transfer", false, false, Set.of(), Set.of()), desc("extra", false, false, Set.of(), Set.of()));
        boolean[] inFlight = {false};
        List<ModuleStatus> disabled = List.of(status("transfer", ModuleState.DISABLED, "", "", List.of()), status("extra", ModuleState.ENABLED, "", "", List.of()));
        ModuleListView list = new ModuleListView(desc, disabled, id -> inFlight[0] && id.equals(TRANSFER), Set.of(TRANSFER));
        var detail = list.detail(TRANSFER);
        var unconfirmed = detail.requestEnable(false); assertFalse(unconfirmed.allowed()); assertTrue(unconfirmed.confirmationRequired()); assertEquals("rts.ui.settings.confirm.enable", unconfirmed.messageKey());
        var allowed = detail.requestEnable(true); assertTrue(allowed.allowed()); assertEquals("rts.module.enable", allowed.commandType()); assertEquals("transfer", allowed.args().get("module")); assertEquals("rts.ui.settings.module.reenableReview", allowed.noticeKey());
        var cmd = detail.command("m-1", allowed); assertEquals("rts.module.enable", cmd.type()); assertEquals("rts.module.enable", cmd.type()); assertEquals("transfer", cmd.args().get("module")); assertEquals("PLAYER_UI", cmd.origin().name());
        var extraDetail = list.detail(EXTRA);
        assertTrue(extraDetail.requestDisable(false, false).confirmationRequired());
        var ok = extraDetail.requestDisable(true, false); assertTrue(ok.allowed()); assertEquals("rts.module.disable", ok.commandType()); assertEquals("rts.ui.settings.module.dataRetained", ok.noticeKey());
        inFlight[0] = true; var busyList = new ModuleListView(desc, disabled, id -> inFlight[0], Set.of(TRANSFER)); var busy = busyList.detail(EXTRA).requestDisable(true, false); assertFalse(busy.allowed()); assertEquals("rts.ui.settings.module.inFlight", busy.messageKey()); assertFalse(busyList.detail(EXTRA).requestDisable(true, true).allowed());
        inFlight[0] = false; var unconfirmedOps = extraDetail.requestDisable(true, true); assertFalse(unconfirmedOps.allowed()); assertEquals("rts.ui.settings.module.unconfirmed", unconfirmedOps.messageKey());
        assertFalse(extraDetail.requestEnable(true).allowed());
    }
}
