package com.gtnhrts.rts.test.core.perm;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.CapabilityGrant;
import com.gtnhrts.rts.core.perm.CommandCheck;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionCodes;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionPoints;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.perm.PermissionSubject;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PermissionCommandAuthorizationTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final ScopeId SCOPE = ScopeId.solo("save-a");
    private static final CommandId COMMAND = CommandId.of(
            UUID.fromString("00000000-0000-0000-0000-000000000201"));
    private static final ModuleId CORE = new ModuleId("core");
    private static final ModuleId AI = new ModuleId("ai");
    private static final ModuleId EXPLORATION = new ModuleId("exploration");

    private static DefaultPermissionService service(boolean testOrigin) {
        CapabilityGrant aiCommands = new CapabilityGrant(
                PermissionSubject.module(AI),
                Set.of(Capabilities.COMMAND_SUBMIT, Capabilities.COMMAND_CONTROL),
                Set.of("modules/ai"),
                Set.of("task.create", "task.*"));
        Contribution<CapabilityGrant> contribution =
                new Contribution<>(PermissionPoints.GRANT, AI, aiCommands, 10);
        var assembly = new PermissionPolicyAssembler().assemble(
                PLAYER, SCOPE, Set.of(CORE, AI, EXPLORATION), List.of(contribution), testOrigin);
        assertTrue(assembly.issues().isEmpty(), () -> assembly.issues().toString());
        return new DefaultPermissionService(assembly.policy());
    }

    private static CommandCheck request(CommandOrigin origin, String actor, String command, String capability) {
        return new CommandCheck(COMMAND, origin, actor, command, capability);
    }

    private static void assertDenied(PermissionDecision decision, String code, String subjectRef) {
        assertTrue(decision.denied());
        assertEquals(code, decision.reasonCode());
        assertEquals(PermissionCodes.messageKey(code), decision.messageKey());
        assertEquals(PermissionCodes.COMMAND_DENIED, decision.commandCode());
        assertEquals(subjectRef, decision.subjectRef());
    }

    @Test
    void playerOriginsRequireTheLocalPlayerUuid() {
        DefaultPermissionService service = service(false);
        assertTrue(service.checkCommand(request(CommandOrigin.PLAYER_UI, PLAYER.toString(),
                "task.create", Capabilities.COMMAND_SUBMIT)).allowed());
        assertEquals("", service.checkCommand(request(CommandOrigin.HOTKEY, PLAYER.toString(),
                "task.create", Capabilities.COMMAND_SUBMIT)).commandCode());
        assertDenied(service.checkCommand(request(CommandOrigin.CHAT, OTHER.toString(),
                "task.create", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.PLAYER_SCOPE_MISMATCH, "player:" + OTHER);
        PermissionDecision malformed = service.checkCommand(request(CommandOrigin.PLAYER_UI, "not-a-uuid",
                "task.create", Capabilities.COMMAND_SUBMIT));
        assertDenied(malformed, PermissionCodes.UNKNOWN_SUBJECT, "origin:PLAYER_UI");
        assertFalse(malformed.subjectRef().contains("not-a-uuid"));
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "player:" + PLAYER,
                "task.create", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.UNKNOWN_SUBJECT, "origin:MODULE");
    }

    @Test
    void aiHttpNeedsWhitelistedCommandAndSubmitCapability() {
        DefaultPermissionService service = service(false);
        assertTrue(service.checkCommand(request(CommandOrigin.AI_HTTP, "ai",
                "task.create", Capabilities.COMMAND_SUBMIT)).allowed());
        assertTrue(service.checkCommand(request(CommandOrigin.AI_HTTP, "http",
                "task.pause", Capabilities.COMMAND_CONTROL)).allowed());
        assertDenied(service.checkCommand(request(CommandOrigin.AI_HTTP, "ai",
                "queue.pause", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.COMMAND_NOT_ALLOWED, "module:ai");
        assertDenied(service.checkCommand(request(CommandOrigin.AI_HTTP, "ai",
                "task.create", Capabilities.BUILD_MODIFY)),
                PermissionCodes.ORIGIN_NOT_ALLOWED, "module:ai");
        assertDenied(service.checkCommand(request(CommandOrigin.AI_HTTP, "mallory",
                "task.create", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.UNKNOWN_SUBJECT, "origin:AI_HTTP");
        assertDenied(service.checkCommand(request(CommandOrigin.AI_HTTP, "ai",
                "config.set", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.ADMIN_ONLY, "module:ai");
    }

    @Test
    void recoveryOnlyControlsTaskOrRecoveryCommands() {
        DefaultPermissionService service = service(false);
        assertTrue(service.checkCommand(request(CommandOrigin.RECOVERY, "system",
                "task.pause", Capabilities.COMMAND_CONTROL)).allowed());
        assertTrue(service.checkCommand(request(CommandOrigin.RECOVERY, "system",
                "recovery.resume", Capabilities.COMMAND_CONTROL)).allowed());
        assertDenied(service.checkCommand(request(CommandOrigin.RECOVERY, "system",
                "task.create", Capabilities.COMMAND_SUBMIT)),
                PermissionCodes.ORIGIN_NOT_ALLOWED, "module:core");
        assertDenied(service.checkCommand(request(CommandOrigin.RECOVERY, "system",
                "queue.pause", Capabilities.COMMAND_CONTROL)),
                PermissionCodes.ORIGIN_NOT_ALLOWED, "module:core");
        assertDenied(service.checkCommand(request(CommandOrigin.RECOVERY, "player",
                "task.pause", Capabilities.COMMAND_CONTROL)),
                PermissionCodes.UNKNOWN_SUBJECT, "origin:RECOVERY");
    }

    @Test
    void testOriginIsGatedByPolicyFlag() {
        assertDenied(service(false).checkCommand(request(CommandOrigin.TEST, "tester",
                "task.pause", Capabilities.COMMAND_CONTROL)),
                PermissionCodes.ORIGIN_NOT_ALLOWED, "origin:TEST");
        DefaultPermissionService testService = service(true);
        assertTrue(testService.checkCommand(request(CommandOrigin.TEST, "tester",
                "task.pause", Capabilities.COMMAND_CONTROL)).allowed());
        assertTrue(testService.checkCommand(request(CommandOrigin.TEST, "tester",
                "config.set", Capabilities.COMMAND_SUBMIT)).allowed());
        assertTrue(testService.snapshot().testOriginAllowed());
    }

    @Test
    void moduleOriginRequiresRegisteredModuleAndRecognition() {
        DefaultPermissionService service = service(false);
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "module:ghost",
                "task.watch", Capabilities.MODULE_COMMAND)),
                PermissionCodes.UNKNOWN_SUBJECT, "origin:MODULE");
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "exploration",
                "task.watch", Capabilities.MODULE_COMMAND)),
                PermissionCodes.UNKNOWN_SUBJECT, "origin:MODULE");
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "module:exploration",
                "task.watch", Capabilities.MODULE_COMMAND)),
                PermissionCodes.COMMAND_NOT_ALLOWED, "module:exploration");
        assertTrue(service.checkCommand(request(CommandOrigin.MODULE, "module:core",
                "task.pause", Capabilities.COMMAND_CONTROL)).allowed());
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "module:exploration",
                "task.watch", "not.a.capability")),
                PermissionCodes.CAPABILITY_NOT_DECLARED, "module:exploration");
        assertDenied(service.checkCommand(request(CommandOrigin.MODULE, "module:exploration",
                "module.help", Capabilities.MODULE_COMMAND)),
                PermissionCodes.ADMIN_ONLY, "module:exploration");
    }

    @Test
    void playerAndCoreMayUseAdministrativeCommandsAndWildcard() {
        DefaultPermissionService service = service(false);
        assertTrue(service.checkCommand(request(CommandOrigin.PLAYER_UI, PLAYER.toString(),
                "perm.revoke", Capabilities.COMMAND_CONTROL)).allowed());
        assertTrue(service.checkCommand(request(CommandOrigin.HOTKEY, PLAYER.toString(),
                "config.set", Capabilities.COMMAND_SUBMIT)).allowed());
        assertTrue(service.checkCommand(request(CommandOrigin.MODULE, "module:core",
                "module.disable", Capabilities.COMMAND_CONTROL)).allowed());
    }

    @Test
    void unknownCapabilityIsRejectedBeforeGrantLookup() {
        DefaultPermissionService service = service(false);
        assertDenied(service.checkCommand(request(CommandOrigin.PLAYER_UI, PLAYER.toString(),
                "task.create", "unknown.capability")),
                PermissionCodes.CAPABILITY_NOT_DECLARED, "player:" + PLAYER);
        assertDenied(service.checkCommand(request(CommandOrigin.PLAYER_UI, PLAYER.toString(),
                "task.create", Capabilities.HTTP_ROUTE)),
                PermissionCodes.CAPABILITY_NOT_DECLARED, "player:" + PLAYER);
    }
}
