package com.gtnhrts.rts.test.core.perm;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.ModuleCheck;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionPolicy;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.perm.PermissionCodes;
import com.gtnhrts.rts.core.perm.PermissionSubject;
import com.gtnhrts.rts.core.perm.PlayerCheck;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PermissionMatrixTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final ScopeId SCOPE = ScopeId.solo("save-a");
    private static final ModuleId CORE = new ModuleId("core");
    private static final ModuleId AI = new ModuleId("ai");
    private static final ModuleId EXPLORATION = new ModuleId("exploration");
    private static final ModuleId SEED = new ModuleId("seed");

    private static DefaultPermissionService service(boolean testOrigin) {
        PermissionPolicyAssembler assembler = new PermissionPolicyAssembler();
        var assembly = assembler.assemble(PLAYER, SCOPE,
                Set.of(CORE, AI, EXPLORATION, SEED), List.of(), testOrigin);
        assertTrue(assembly.issues().isEmpty());
        return new DefaultPermissionService(assembly.policy());
    }

    @Test
    void capabilityCatalogAndNamespaceRulesAreFrozen() {
        assertEquals(List.of("command.submit", "command.control", "task.create", "storage.read",
                "storage.write", "build.modify", "module.service", "module.command", "task.kind",
                "ui.page", "ai.tool", "http.route", "secret.read", "data.namespace"),
                List.copyOf(Capabilities.known()));
        assertEquals(List.of("command.submit", "command.control", "task.create", "storage.read",
                "storage.write", "build.modify"), List.copyOf(Capabilities.allowedForPlayer()));
        assertEquals(14, Capabilities.allowedForModule().size());
        assertTrue(Capabilities.isAdminCommand("perm.revoke"));
        assertTrue(Capabilities.isAdminCommand("module.disable"));
        assertTrue(Capabilities.isAdminCommand("config.set"));
        assertTrue(Capabilities.isAdminCommand("data.prune"));
        assertFalse(Capabilities.isAdminCommand("task.create"));
        assertTrue(Capabilities.ownsNamespace("exploration", "exploration"));
        assertTrue(Capabilities.ownsNamespace("exploration", "exploration.sub"));
        assertTrue(Capabilities.ownsNamespace("exploration", "modules.exploration.sub"));
        assertTrue(Capabilities.ownsNamespace("exploration", "modules/exploration/sub"));
        assertTrue(Capabilities.ownsNamespace("exploration", "rts.exploration.sub"));
        assertTrue(Capabilities.ownsNamespace("exploration", "addons.exploration.tool"));
        assertFalse(Capabilities.ownsNamespace("exploration", "modules/ai"));
        assertFalse(Capabilities.ownsNamespace("exploration", "modules/explorationx"));
        assertFalse(Capabilities.ownsNamespace("exploration", "rts.explorationx"));
        assertFalse(Capabilities.ownsNamespace("exploration", ""));
        assertTrue(Capabilities.namespaceCovered(Set.of("modules/ai", "rts.ai"), "modules/ai/secret"));
        assertTrue(Capabilities.namespaceCovered(Set.of("rts.ai"), "rts.ai.extra"));
        assertFalse(Capabilities.namespaceCovered(Set.of("modules/ai"), "modules/aix"));
        assertFalse(Capabilities.namespaceCovered(Set.of(), "modules/ai"));
    }

    @Test
    void localPlayerRunsNormalCommandsAndAdminCommandsForOwnScope() {
        DefaultPermissionService service = service(false);
        PermissionDecision allowed = service.checkPlayer(
                new PlayerCheck(PLAYER, SCOPE, Capabilities.TASK_CREATE, CommandOrigin.PLAYER_UI));
        assertTrue(allowed.allowed());
        assertFalse(allowed.denied());
        assertEquals("", allowed.reasonCode());
        assertEquals("", allowed.messageKey());
        assertEquals("", allowed.commandCode());
        assertEquals(1, allowed.policyRevision());
        assertEquals("player:" + PLAYER, allowed.subjectRef());
        for (CommandOrigin origin : List.of(CommandOrigin.PLAYER_UI, CommandOrigin.HOTKEY, CommandOrigin.CHAT)) {
            assertTrue(service.checkPlayer(
                    new PlayerCheck(PLAYER, SCOPE, Capabilities.BUILD_MODIFY, origin)).allowed());
        }
    }

    @Test
    void playerScopeIdentityAndOriginFailClosed() {
        DefaultPermissionService prod = service(false);
        PermissionDecision wrongPlayer = prod.checkPlayer(
                new PlayerCheck(OTHER, SCOPE, Capabilities.TASK_CREATE, CommandOrigin.PLAYER_UI));
        assertEquals(PermissionCodes.PLAYER_SCOPE_MISMATCH, wrongPlayer.reasonCode());
        assertEquals(PermissionCodes.messageKey(PermissionCodes.PLAYER_SCOPE_MISMATCH), wrongPlayer.messageKey());
        PermissionDecision wrongScope = prod.checkPlayer(new PlayerCheck(PLAYER, ScopeId.solo("save-b"),
                Capabilities.TASK_CREATE, CommandOrigin.CHAT));
        assertEquals(PermissionCodes.PLAYER_SCOPE_MISMATCH, wrongScope.reasonCode());
        for (CommandOrigin origin : List.of(CommandOrigin.AI_HTTP, CommandOrigin.MODULE,
                CommandOrigin.RECOVERY, CommandOrigin.TEST)) {
            PermissionDecision decision = prod.checkPlayer(
                    new PlayerCheck(PLAYER, SCOPE, Capabilities.TASK_CREATE, origin));
            assertTrue(decision.denied());
            assertEquals(PermissionCodes.ORIGIN_NOT_ALLOWED, decision.reasonCode());
            assertEquals("origin:" + origin.name(), decision.subjectRef());
        }
        assertTrue(service(true).checkPlayer(
                new PlayerCheck(PLAYER, SCOPE, Capabilities.TASK_CREATE, CommandOrigin.TEST)).allowed());
    }

    @Test
    void playerCannotUseModuleOnlyCapability() {
        PermissionDecision decision = service(false).checkPlayer(
                new PlayerCheck(PLAYER, SCOPE, Capabilities.UI_PAGE, CommandOrigin.PLAYER_UI));
        assertEquals(PermissionCodes.CAPABILITY_NOT_DECLARED, decision.reasonCode());
        assertTrue(decision.denied());
        assertEquals("player:" + PLAYER, decision.subjectRef());
    }

    @Test
    void moduleCapabilitiesAreLimitedToDeclaredBaseline() {
        DefaultPermissionService service = service(false);
        PermissionDecision missing = service.checkModule(
                new ModuleCheck(EXPLORATION, Capabilities.BUILD_MODIFY, ""));
        assertEquals(PermissionCodes.NOT_GRANTED, missing.reasonCode());
        PermissionDecision unknown = service.checkModule(
                new ModuleCheck(new ModuleId("ghost"), Capabilities.TASK_KIND, ""));
        assertEquals(PermissionCodes.UNKNOWN_SUBJECT, unknown.reasonCode());
        assertEquals("module:ghost", unknown.subjectRef());
        PermissionDecision http = service.checkModule(new ModuleCheck(EXPLORATION, Capabilities.HTTP_ROUTE, ""));
        assertEquals(PermissionCodes.CAPABILITY_NOT_DECLARED, http.reasonCode());
        assertTrue(service.checkModule(new ModuleCheck(AI, Capabilities.HTTP_ROUTE, "")).allowed());
        PermissionDecision unknownCap = service.checkModule(
                new ModuleCheck(EXPLORATION, "not.a.capability", ""));
        assertEquals(PermissionCodes.CAPABILITY_NOT_DECLARED, unknownCap.reasonCode());
    }

    @Test
    void moduleNamespaceMustBeOwnedAndGranted() {
        DefaultPermissionService service = service(false);
        PermissionDecision foreign = service.checkModule(
                new ModuleCheck(EXPLORATION, Capabilities.STORAGE_READ, "modules/ai/data"));
        assertEquals(PermissionCodes.NAMESPACE_NOT_OWNED, foreign.reasonCode());
        assertEquals("module:exploration", foreign.subjectRef());
        assertTrue(service.checkModule(new ModuleCheck(EXPLORATION, Capabilities.STORAGE_READ, "")).allowed());
        assertTrue(service.checkModule(new ModuleCheck(EXPLORATION, Capabilities.STORAGE_READ,
                "modules/exploration/page")).allowed());
        assertTrue(service.checkModule(new ModuleCheck(EXPLORATION, Capabilities.DATA_NAMESPACE,
                "modules/exploration/cache")).allowed());
        PermissionDecision ungranted = service.checkModule(new ModuleCheck(EXPLORATION,
                Capabilities.DATA_NAMESPACE, "rts.exploration.cache"));
        assertTrue(ungranted.allowed());
        PermissionDecision ownershipOnly = service.checkModule(new ModuleCheck(EXPLORATION,
                Capabilities.DATA_NAMESPACE, "exploration.extra"));
        assertEquals(PermissionCodes.NOT_GRANTED, ownershipOnly.reasonCode());
    }

    @Test
    void sensitiveCapabilitiesRequireANamespaceAndStayInsideGrant() {
        DefaultPermissionService service = service(false);
        assertEquals(PermissionCodes.CAPABILITY_NOT_DECLARED, service.checkModule(
                new ModuleCheck(AI, Capabilities.SECRET_READ, "")).reasonCode());
        assertEquals(PermissionCodes.CAPABILITY_NOT_DECLARED, service.checkModule(
                new ModuleCheck(AI, Capabilities.DATA_NAMESPACE, "")).reasonCode());
        assertTrue(service.checkModule(
                new ModuleCheck(AI, Capabilities.SECRET_READ, "modules/ai/token")).allowed());
        assertTrue(service.checkModule(
                new ModuleCheck(AI, Capabilities.DATA_NAMESPACE, "rts.ai.settings")).allowed());
        assertEquals(PermissionCodes.NAMESPACE_NOT_OWNED, service.checkModule(
                new ModuleCheck(AI, Capabilities.SECRET_READ, "modules/core/token")).reasonCode());
    }

    @Test
    void policySnapshotIsStableAndChecksHaveNoSideEffects() {
        DefaultPermissionService service = service(false);
        PermissionPolicy snapshot = service.snapshot();
        PlayerCheck request = new PlayerCheck(PLAYER, SCOPE, Capabilities.STORAGE_WRITE, CommandOrigin.CHAT);
        PermissionDecision first = service.checkPlayer(request);
        PermissionDecision second = service.checkPlayer(request);
        assertEquals(first, second);
        assertEquals(snapshot, service.snapshot());
        assertEquals(PermissionSubject.player(PLAYER, SCOPE).ref(), first.subjectRef());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.grants().add(snapshot.grants().get(0)));
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.knownModules().add(new ModuleId("other")));
    }
}
