package com.gtnhrts.rts.test.core.perm;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.CommandCheck;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.ModuleCheck;
import com.gtnhrts.rts.core.perm.PermissionCodes;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionOutcomes;
import com.gtnhrts.rts.core.perm.PermissionPolicy;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.perm.PermissionSubject;
import com.gtnhrts.rts.core.perm.PlayerCheck;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PermissionDenialResultTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final ScopeId SCOPE = ScopeId.solo("save-a");
    private static final CommandId COMMAND = CommandId.of(
            UUID.fromString("00000000-0000-0000-0000-000000000201"));
    private static final ModuleId CORE = new ModuleId("core");
    private static final ModuleId AI = new ModuleId("ai");
    private static final ModuleId EXPLORATION = new ModuleId("exploration");

    private static DefaultPermissionService service() {
        PermissionPolicy policy = new PermissionPolicyAssembler().assemble(
                PLAYER, SCOPE, java.util.Set.of(CORE, AI, EXPLORATION), List.of(), false).policy();
        return new DefaultPermissionService(policy);
    }

    private static void assertSanitizedOutcome(
            PermissionDecision decision, String expectedCode, String expectedSubject) {
        assertTrue(decision.denied());
        assertEquals(expectedCode, decision.reasonCode());
        assertEquals("rts.core.perm.deny." + expectedCode.substring(expectedCode.length() - 3),
                decision.messageKey());
        assertEquals(expectedSubject, decision.subjectRef());
        assertEquals(PermissionCodes.COMMAND_DENIED, decision.commandCode());
        CommandResult result = PermissionOutcomes.commandDenied(COMMAND, decision, 77L);
        assertEquals(COMMAND, result.id());
        assertFalse(result.accepted());
        assertEquals("RTS-CORE-015", result.code());
        assertEquals(decision.messageKey(), result.messageKey());
        assertEquals(77L, result.revision());
        assertEquals(List.of("deny", "capability", "subject", "policyRevision"),
                List.copyOf(result.data().keySet()));
        assertEquals(expectedCode, result.data().get("deny"));
        assertEquals(decision.capability(), result.data().get("capability"));
        assertEquals(expectedSubject, result.data().get("subject"));
        assertEquals(Long.toString(decision.policyRevision()), result.data().get("policyRevision"));
        assertThrows(UnsupportedOperationException.class, () -> result.data().put("extra", "x"));
    }

    @Test
    void everyDenialCodeMapsToSanitizedCommandResult() {
        DefaultPermissionService service = service();
        PermissionDecision missing = service.checkModule(
                new ModuleCheck(EXPLORATION, Capabilities.BUILD_MODIFY, ""));
        assertSanitizedOutcome(missing, "RTS-PERM-001", "module:exploration");

        PermissionDecision unknown = service.checkCommand(new CommandCheck(COMMAND, CommandOrigin.PLAYER_UI,
                "secret-actor-token", "task.create", Capabilities.COMMAND_SUBMIT));
        assertSanitizedOutcome(unknown, "RTS-PERM-002", "origin:PLAYER_UI");
        assertFalse(unknown.toString().contains("secret-actor-token"));
        assertFalse(PermissionOutcomes.commandDenied(COMMAND, unknown, 1).data()
                .toString().contains("secret-actor-token"));

        PermissionDecision undeclared = service.checkModule(
                new ModuleCheck(AI, Capabilities.SECRET_READ, ""));
        assertSanitizedOutcome(undeclared, "RTS-PERM-003", "module:ai");

        PermissionDecision notWhitelisted = service.checkCommand(new CommandCheck(COMMAND, CommandOrigin.MODULE,
                "module:exploration", "task.watch", Capabilities.MODULE_COMMAND));
        assertSanitizedOutcome(notWhitelisted, "RTS-PERM-004", "module:exploration");

        PermissionDecision foreignNamespace = service.checkModule(
                new ModuleCheck(EXPLORATION, Capabilities.STORAGE_READ, "modules/ai/inventory"));
        assertSanitizedOutcome(foreignNamespace, "RTS-PERM-005", "module:exploration");

        PermissionDecision forbiddenOrigin = service.checkCommand(new CommandCheck(COMMAND,
                CommandOrigin.AI_HTTP, "ai", "task.create", Capabilities.BUILD_MODIFY));
        assertSanitizedOutcome(forbiddenOrigin, "RTS-PERM-006", "module:ai");

        PermissionDecision wrongPlayer = service.checkCommand(new CommandCheck(COMMAND, CommandOrigin.PLAYER_UI,
                OTHER.toString(), "task.create", Capabilities.COMMAND_SUBMIT));
        assertSanitizedOutcome(wrongPlayer, "RTS-PERM-007", "player:" + OTHER);

        PermissionDecision admin = service.checkCommand(new CommandCheck(COMMAND, CommandOrigin.AI_HTTP,
                "ai", "config.set", Capabilities.COMMAND_SUBMIT));
        assertSanitizedOutcome(admin, "RTS-PERM-009", "module:ai");
    }

    @Test
    void pluginOrPlayerOriginRejectsNonPlayerTestOrigin() {
        PermissionDecision origin = service().checkPlayer(new PlayerCheck(PLAYER, SCOPE,
                Capabilities.TASK_CREATE, CommandOrigin.MODULE));
        assertSanitizedOutcome(origin, "RTS-PERM-006", "origin:MODULE");
    }

    @Test
    void allowedDecisionHasNoCodeAndCannotBecomeADeniedOutcome() {
        DefaultPermissionService service = service();
        PermissionDecision allowed = service.checkCommand(new CommandCheck(COMMAND, CommandOrigin.PLAYER_UI,
                PLAYER.toString(), "task.create", Capabilities.COMMAND_SUBMIT));
        assertTrue(allowed.allowed());
        assertFalse(allowed.denied());
        assertEquals("", allowed.reasonCode());
        assertEquals("", allowed.messageKey());
        assertEquals("", allowed.commandCode());
        assertEquals("player:" + PLAYER, allowed.subjectRef());
        assertEquals(1, allowed.policyRevision());
        assertThrows(IllegalArgumentException.class,
                () -> PermissionOutcomes.commandDenied(COMMAND, allowed, 77L));
    }

    @Test
    void decisionConstructorEnforcesSanitizedShape() {
        assertThrows(IllegalArgumentException.class, () -> new PermissionDecision(false,
                "RTS-PERM-001", "wrong.key", "task.create", "player:" + PLAYER, 1));
        assertThrows(IllegalArgumentException.class, () -> new PermissionDecision(false,
                "RTS-PERM-008", "rts.core.perm.deny.008", "task.create", "player:" + PLAYER, 1));
        assertThrows(IllegalArgumentException.class, () -> new PermissionDecision(true,
                "RTS-PERM-001", "", "task.create", "player:" + PLAYER, 1));
        assertThrows(IllegalArgumentException.class, () -> new PermissionDecision(false,
                "RTS-PERM-001", "rts.core.perm.deny.001", "task.create", "unknown:raw", 1));
        assertThrows(IllegalArgumentException.class, () -> PermissionDecision.allow(
                "task.create", "player:" + PLAYER, -1));
        PermissionDecision allowed = PermissionDecision.allow("task.create", "player:" + PLAYER, 3);
        assertEquals("", allowed.commandCode());
        assertEquals(3, allowed.policyRevision());
    }

    @Test
    void languageKeysCoverEveryDenialCodeAndTheAssemblyIssue() {
        for (String code : List.of(PermissionCodes.NOT_GRANTED, PermissionCodes.UNKNOWN_SUBJECT,
                PermissionCodes.CAPABILITY_NOT_DECLARED, PermissionCodes.COMMAND_NOT_ALLOWED,
                PermissionCodes.NAMESPACE_NOT_OWNED, PermissionCodes.ORIGIN_NOT_ALLOWED,
                PermissionCodes.PLAYER_SCOPE_MISMATCH, PermissionCodes.ADMIN_ONLY)) {
            String key = PermissionCodes.messageKey(code);
            assertTrue(key.matches("rts\\.core\\.perm\\.deny\\.00[1-9]"));
            assertTrue(key.startsWith("rts.core.perm."));
        }
        assertEquals("rts.core.perm.deny.001", PermissionCodes.messageKey("RTS-PERM-001"));
        assertEquals("rts.core.perm.deny.009", PermissionCodes.messageKey("RTS-PERM-009"));
        assertThrows(IllegalArgumentException.class, () -> PermissionCodes.messageKey("RTS-CORE-015"));
    }

    @Test
    void checksAreDeterministicAcrossRepeatedCallsAndSnapshotIsUnchanged() {
        DefaultPermissionService service = service();
        PermissionPolicy snapshot = service.snapshot();
        CommandCheck request = new CommandCheck(COMMAND, CommandOrigin.AI_HTTP, "ai",
                "task.create", Capabilities.COMMAND_SUBMIT);
        PermissionDecision first = service.checkCommand(request);
        PermissionDecision second = service.checkCommand(request);
        assertEquals(first, second);
        assertTrue(first.denied());
        assertSame(snapshot, service.snapshot());
        assertEquals(snapshot.revision(), first.policyRevision());
        assertEquals(PermissionSubject.module(AI).ref(), first.subjectRef());
    }
}
