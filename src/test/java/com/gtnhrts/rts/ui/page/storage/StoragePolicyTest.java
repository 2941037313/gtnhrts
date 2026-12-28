package com.gtnhrts.rts.ui.page.storage;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class StoragePolicyTest {
    private static UiCommand last(StorageTestFixture f) { return f.commands.get(f.commands.size() - 1); }
    private static void release(StorageTestFixture f, String revision) { f.actions.observeRevision(f.state, revision); }

    @Test
    void rulesRegionsAndPassiveSemanticsAreReadOnlyStableAndNotLocallyReordered() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        assertEquals(List.of("allow-list", "deny-list", "passive-list"),
                f.policyView.visible(f.state).stream().map(StoragePolicyView.Rule::listId).toList(),
                "source order is kept; UI never reorders by priority");
        assertEquals("rts.ui.storage.policy.allow", StoragePolicyView.modeKey(StoragePolicyView.Mode.ALLOW));
        assertEquals("rts.ui.storage.policy.deny", StoragePolicyView.modeKey(StoragePolicyView.Mode.DENY));
        assertEquals("rts.ui.storage.policy.passive", StoragePolicyView.modeKey(StoragePolicyView.Mode.PASSIVE));
        assertTrue(f.policyView.rules().get(2).passive());
        assertEquals("rts.ui.storage.policy.passive", StoragePolicyView.passiveNoticeKey());
        assertEquals(List.of("region-home", "region-temple", "region-farm"),
                f.regionView.visible(f.state).stream().map(StorageRegionView.Region::regionId).toList());
        assertEquals(3, f.regionView.regions().size());
        assertTrue(f.regionView.regions().get(2).passive());
        assertTrue(f.regionView.regions().get(2).passiveProtection());
        assertEquals("rts.ui.storage.policy.allow", StorageRegionView.ruleKey(StorageRegionView.RuleMode.ALLOW));
        assertEquals("rts.ui.storage.policy.deny", StorageRegionView.ruleKey(StorageRegionView.RuleMode.DENY));
        assertEquals("rts.ui.storage.policy.passive", StorageRegionView.ruleKey(StorageRegionView.RuleMode.PASSIVE));
        f.state.setFilter(StorageViewState.FILTER_MODE, "PASSIVE", 0L);
        assertEquals(List.of("passive-list"), f.policyView.visible(f.state).stream().map(StoragePolicyView.Rule::listId).toList());
        assertEquals(List.of("region-farm"), f.regionView.visible(f.state).stream().map(StorageRegionView.Region::regionId).toList());
        f.state.setFilter(StorageViewState.FILTER_MODE, "", 0L);
        f.page.refresh();
        assertFalse(f.policyView.readOnly());
        assertFalse(f.regionView.readOnly());
        List<String> text = f.renderText(StorageTabs.POLICY, 1200, 600);
        assertTrue(text.stream().anyMatch(s -> s.contains("rts.ui.storage.policy.passive")));
        assertTrue(text.stream().noneMatch(s -> s.contains("coordinates") || s.contains("policyRegion box")));
    }

    @Test
    void workspaceActionsValidateWhitelistAndDeleteNeedsOneShotConfirmation() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        StorageActions.Outcome created = f.actions.workspace(f.state, "create", "", "New workspace");
        assertTrue(created.submitted());
        assertTrue(created.awaitingVerification());
        UiCommand create = last(f);
        assertEquals(StorageActions.WORKSPACE, create.type());
        assertEquals(CommandOrigin.PLAYER_UI, create.origin());
        assertFalse(create.dryRun());
        assertNull(create.confirmToken());
        assertEquals(Map.of("action", "create", "name", "New workspace"), create.args());
        assertFalse(create.requestId().isBlank());
        int count = f.commands.size();
        StorageActions.Outcome duplicate = f.actions.workspace(f.state, "create", "", "New workspace");
        assertFalse(duplicate.submitted());
        assertEquals(StorageActions.CODE_UNCERTAIN, duplicate.code());
        assertEquals(count, f.commands.size(), "pending intent is not resubmitted");
        release(f, "r2");
        assertFalse(f.actions.isPending("workspace.create||New workspace"));

        assertTrue(f.actions.workspace(f.state, "select", "ws-a", "").submitted());
        assertEquals(Map.of("action", "select", "workspaceId", "ws-a"), last(f).args());
        release(f, "r3");
        assertTrue(f.actions.workspace(f.state, "rename", "ws-a", "Renamed").submitted());
        assertEquals(Map.of("action", "rename", "workspaceId", "ws-a", "name", "Renamed"), last(f).args());
        release(f, "r4");
        assertTrue(f.actions.workspace(f.state, "rename", "ws-a", "").code().equals(StorageActions.CODE_REJECTED));
        assertTrue(f.actions.workspace(f.state, "unknown", "ws-a", "").code().equals(StorageActions.CODE_REJECTED));

        int beforeDelete = f.commands.size();
        StorageActions.Outcome wait = f.actions.workspace(f.state, "delete", "ws-a", "");
        assertTrue(wait.awaitingConfirmation());
        assertFalse(wait.submitted());
        assertFalse(wait.dialogId().isEmpty());
        assertEquals(beforeDelete, f.commands.size(), "no delete command before confirmation");
        assertEquals(1, f.confirms.requests.size());
        assertEquals("rts.ui.storage.confirm.delete", f.confirms.requests.get(0).messageKey());
        assertTrue(f.confirms.requests.get(0).dangerous());
        // Cancellation/unresolved confirmation never submits and never reuses a dialog id.
        assertTrue(f.actions.pollConfirmation(f.state).awaitingConfirmation());
        assertEquals(beforeDelete, f.commands.size());
        assertTrue(f.actions.cancelConfirmation());
        assertTrue(f.actions.pollConfirmation(f.state).code().equals(StorageActions.CODE_REJECTED));
        assertEquals(beforeDelete, f.commands.size());

        StorageActions.Outcome wait2 = f.actions.workspace(f.state, "delete", "ws-a", "");
        assertTrue(wait2.awaitingConfirmation());
        f.confirms.approve(wait2.dialogId());
        StorageActions.Outcome confirmed = f.actions.pollConfirmation(f.state);
        assertTrue(confirmed.submitted());
        assertEquals(beforeDelete + 1, f.commands.size());
        UiCommand deleted = last(f);
        assertEquals(Map.of("action", "delete", "workspaceId", "ws-a"), deleted.args());
        assertEquals(wait2.dialogId(), deleted.confirmToken());
        StorageActions.Outcome replay = f.actions.pollConfirmation(f.state);
        assertFalse(replay.submitted());
        assertEquals(beforeDelete + 1, f.commands.size(), "confirmation delivered exactly once");
    }

    @Test
    void regionAndListEditingSendOnlyWhitelistedIdKeyPriorityAndKeepDraftsOnFailure() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        assertTrue(f.actions.region(f.state, "create", "region-new", "ALLOW", 12, "WHITELIST").submitted());
        UiCommand createRegion = last(f);
        assertEquals(StorageActions.REGION, createRegion.type());
        assertEquals(Map.of("action", "create", "regionId", "region-new", "rule", "ALLOW",
                "priority", 12, "listMode", "WHITELIST"), createRegion.args());
        assertFalse(createRegion.args().containsKey("x") || createRegion.args().containsKey("box"));
        release(f, "r2");
        assertTrue(f.actions.region(f.state, "update", "region-home", "PASSIVE", 1, "NONE").submitted());
        assertEquals("PASSIVE", last(f).args().get("rule"));
        release(f, "r3");
        int count = f.commands.size();
        assertEquals(StorageActions.CODE_REJECTED, f.actions.region(f.state, "update", "region-home", "BOGUS", 1, "NONE").code());
        assertEquals(StorageActions.CODE_REJECTED, f.actions.region(f.state, "update", "region-home", "ALLOW", -1, "NONE").code());
        assertEquals(StorageActions.CODE_REJECTED, f.actions.region(f.state, "update", "region-home", "ALLOW", 1, "INVALID").code());
        assertEquals(StorageActions.CODE_REJECTED, f.actions.region(f.state, "update", "", "ALLOW", 1, "NONE").code());
        assertEquals(count, f.commands.size());
        assertTrue(f.actions.region(f.state, "enable", "region-home", null, null, null).submitted());
        assertEquals(Map.of("action", "enable", "regionId", "region-home"), last(f).args());
        release(f, "r4");
        assertTrue(f.actions.region(f.state, "disable", "region-home", null, null, null).submitted());
        assertEquals("disable", last(f).args().get("action"));
        release(f, "r5");

        int beforeDelete = f.commands.size();
        StorageActions.Outcome wait = f.actions.region(f.state, "delete", "region-temple", null, null, null);
        assertTrue(wait.awaitingConfirmation());
        assertEquals(beforeDelete, f.commands.size());
        f.confirms.approve(wait.dialogId());
        assertTrue(f.actions.pollConfirmation(f.state).submitted());
        UiCommand deletedRegion = last(f);
        assertEquals(Map.of("action", "delete", "regionId", "region-temple"), deletedRegion.args());
        assertEquals(wait.dialogId(), deletedRegion.confirmToken());
        release(f, "r6");

        assertTrue(f.actions.listAdd(f.state, "allow-list", "item", "minecraft:gold_ingot").submitted());
        assertEquals(Map.of("action", "add", "listId", "allow-list", "targetKind", "item",
                "targetKey", "minecraft:gold_ingot"), last(f).args());
        release(f, "r7");
        assertTrue(f.actions.listRemove(f.state, "allow-list", "item", "minecraft:iron_ingot").submitted());
        assertEquals("remove", last(f).args().get("action"));
        release(f, "r8");
        int beforeClear = f.commands.size();
        assertEquals(StorageActions.CODE_REJECTED, f.actions.listAdd(f.state, "allow-list", "item", "").code());
        assertEquals(StorageActions.CODE_REJECTED, f.actions.listAdd(f.state, "", "item", "x").code());
        StorageActions.Outcome clearWait = f.actions.listClear(f.state, "deny-list");
        assertTrue(clearWait.awaitingConfirmation());
        assertEquals(beforeClear, f.commands.size());
        f.actions.cancelConfirmation();
        assertEquals(beforeClear, f.commands.size(), "cancelled clear never sends");
        StorageActions.Outcome clearWait2 = f.actions.listClear(f.state, "deny-list");
        f.confirms.approve(clearWait2.dialogId());
        assertTrue(f.actions.pollConfirmation(f.state).submitted());
        assertEquals(Map.of("action", "clear", "listId", "deny-list"), last(f).args());
        assertEquals(clearWait2.dialogId(), last(f).confirmToken());
        release(f, "r9");

        // A source rejection never mutates optimistic state and keeps the draft for retry.
        f.state.setDraft(StorageViewState.DRAFT_RENAME, "Keep this draft", 0L);
        f.rejectNext(StorageActions.CODE_REJECTED);
        StorageActions.Outcome failed = f.actions.workspace(f.state, "rename", "ws-a", "Keep this draft");
        assertFalse(failed.submitted());
        assertEquals(StorageActions.CODE_REJECTED, failed.code());
        assertFalse(f.actions.anyPending(), "rejected outcome releases pending without replay");
        assertEquals("Workspace A", f.workspaceView.find("ws-a").name(), "no optimistic rename");
        assertEquals("Keep this draft", f.state.draft(StorageViewState.DRAFT_RENAME));
        assertEquals("", f.state.draft(StorageViewState.DRAFT_LIST_TARGET));
    }

    @Test
    void permissionGrantRevokeOnlySendsCommandsAndPendingOrUnknownNeverAllows() {
        StorageTestFixture f = new StorageTestFixture().refresh();
        assertTrue(f.permissionView.allows("ws-a", StoragePage.PERM_PERMISSION_MANAGE));
        assertDependsOnSource(f);
        assertTrue(f.actions.permission(f.state, "grant", "ws-a", "team", "storage.temp").submitted());
        UiCommand grant = last(f);
        assertEquals(StorageActions.PERMISSION, grant.type());
        assertEquals(Map.of("action", "grant", "workspaceId", "ws-a", "subject", "team",
                "permissionKey", "storage.temp"), grant.args());
        assertNull(grant.confirmToken());
        int count = f.commands.size();
        assertFalse(f.actions.permission(f.state, "grant", "ws-a", "team", "storage.temp").submitted());
        assertEquals(count, f.commands.size());
        release(f, "r2");
        assertTrue(f.actions.permission(f.state, "revoke", "ws-a", "team", "storage.temp").submitted());
        assertEquals("revoke", last(f).args().get("action"));
        release(f, "r3");
        assertEquals(StorageActions.CODE_REJECTED, f.actions.permission(f.state, "grant", "ws-a", "", "k").code());
        assertEquals(StorageActions.CODE_REJECTED, f.actions.permission(f.state, "allow", "ws-a", "team", "k").code());
        assertEquals(count + 1, f.commands.size());

        f.permissionSnapshot = new StoragePermissionView.Snapshot("r4", List.of(
                new StoragePermissionView.Permission("p1", "ws-a", "team", StoragePage.PERM_PERMISSION_MANAGE,
                        StoragePermissionView.Status.UNKNOWN, "policy", true, true, true)), true);
        f.refresh();
        f.rejectNext("RTS-UI-003");
        StorageActions.Outcome rejected = f.actions.permission(f.state, "grant", "ws-a", "team", "storage.temp");
        assertFalse(rejected.submitted());
        assertEquals(StorageActions.CODE_REJECTED, rejected.code());
        assertFalse(f.permissionView.allows("ws-a", StoragePage.PERM_PERMISSION_MANAGE));
        assertFalse(f.page.canInvoke("ws-a", StoragePage.PERM_PERMISSION_MANAGE));
        assertEquals("rts.ui.storage.permission.unknown", StoragePermissionView.statusKey(StoragePermissionView.Status.UNKNOWN));
        assertEquals("rts.ui.storage.permission.denied", StoragePermissionView.statusKey(StoragePermissionView.Status.DENIED));
    }

    private static void assertDependsOnSource(StorageTestFixture f) {
        StoragePermissionView.Permission p = f.permissionView.find("ws-a", "team", StoragePage.PERM_PERMISSION_MANAGE);
        assertEquals("policy", p.source());
        assertTrue(p.canGrant() && p.canRevoke());
    }
}
