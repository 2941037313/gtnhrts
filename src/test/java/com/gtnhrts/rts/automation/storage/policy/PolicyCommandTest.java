package com.gtnhrts.rts.automation.storage.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.core.perm.CommandCheck;
import com.gtnhrts.rts.core.perm.ModuleCheck;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionService;
import com.gtnhrts.rts.core.perm.PlayerCheck;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class PolicyCommandTest {

    private static final class Permissions implements PermissionService {
        boolean allowed;

        Permissions(boolean allowed) {
            this.allowed = allowed;
        }

        @Override
        public PermissionDecision checkCommand(CommandCheck request) {
            return allowed ? PermissionDecision.allow(request.capability(), "origin:test", 1L) : null;
        }

        @Override
        public PermissionDecision checkPlayer(PlayerCheck request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PermissionDecision checkModule(ModuleCheck request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public com.gtnhrts.rts.core.perm.PermissionPolicy snapshot() {
            throw new UnsupportedOperationException();
        }
    }

    private static CommandId nextId() {
        return new CommandId(UUID.randomUUID());
    }

    private static RtsCommand command(CommandId id, String name, Map<String, String> args) {
        return new RtsCommand(id, name, args, CommandOrigin.PLAYER_UI, "local-player");
    }

    private static CommandResult execute(PolicyCommands commands, CommandId id, String name,
            Map<String, String> args) {
        RtsCommand cmd = command(id, name, args);
        CommandContext context = new CommandContext(id, CommandOrigin.PLAYER_UI, "local-player", 100L, Map.of());
        return commands.execute(context, cmd);
    }

    private static Map<String, String> args(String... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    private static Map<String, String> boxArgs(long expected, String id, int dimension, int max) {
        return args("expectedRevision", Long.toString(expected), "id", id, "dimension", Integer.toString(dimension),
                "minX", "0", "minY", "60", "minZ", "0", "maxX", Integer.toString(max), "maxY", "80", "maxZ", "16");
    }

    @Test
    void authorizedEditAddsRuleAndDuplicateCommandIdReturnsFirstResultWithoutDoubleWrite() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        CommandId firstId = nextId();
        Map<String, String> add = boxArgs(1L, "base", 0, 16);
        CommandResult result = execute(commands, firstId, "rts.policy.workspace.add", add);
        assertTrue(result.accepted());
        assertEquals("", result.code());
        assertEquals(2L, result.revision());
        assertEquals(firstId, result.id());
        assertEquals(2L, rig.repository.snapshot().orElseThrow().revision());
        PolicyRegion region = rig.repository.snapshot().orElseThrow().rules().regions().get(0);
        assertEquals("base", region.id());
        assertEquals(RegionKind.WORKSPACE, region.kind());
        assertEquals(1, rig.mainHandle.saves);
        assertEquals(0, rig.passiveHandle.saves, "no passive regions means passive dataset unchanged");

        CommandResult replay = execute(commands, firstId, "rts.policy.storage-rule.set",
                args("expectedRevision", "2", "storageKey", "chest:a", "dimension", "0",
                        "listMode", "WHITELIST", "accessMode", "FULL"));
        assertEquals(result, replay, "same CommandId returns first recorded result even if args differ");
        assertEquals(1, rig.mainHandle.saves);
        assertEquals(2L, rig.repository.snapshot().orElseThrow().revision());
    }

    @Test
    void duplicateAddSameContentIsNoOpButDifferentContentForSameIdIsRejected002() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        assertTrue(execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(1L, "base", 0, 16)).accepted());
        int saves = rig.mainHandle.saves;
        CommandResult same = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(2L, "base", 0, 16));
        assertTrue(same.accepted());
        assertEquals(2L, same.revision());
        assertEquals(saves, rig.mainHandle.saves);
        CommandResult different = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(2L, "base", 0, 20));
        assertFalse(different.accepted());
        assertEquals(PolicyCodes.INVALID_OR_DUPLICATE_RULE, different.code());
        assertEquals(PolicyCodes.INVALID_RULE_MESSAGE_KEY, different.messageKey());
        assertEquals(2L, rig.repository.snapshot().orElseThrow().revision());
        assertEquals(16, rig.repository.snapshot().orElseThrow().rules().regions().get(0).box().maxX());
    }

    @Test
    void allPolicyMutationCommandsRoundTripWithExpectedRevision() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        long revision = 1L;
        Map<String, String> workspace = boxArgs(revision, "base", 0, 16);
        CommandResult r = execute(commands, nextId(), "rts.policy.workspace.add", workspace);
        assertTrue(r.accepted()); revision = r.revision(); assertEquals(2L, revision);
        Map<String, String> list = args("expectedRevision", Long.toString(revision), "id", "area", "dimension", "0",
                "minX", "-5", "minY", "0", "minZ", "-5", "maxX", "5", "maxY", "255", "maxZ", "5",
                "listMode", "WHITELIST", "targetMask", "STORAGE");
        r = execute(commands, nextId(), "rts.policy.list.add", list); assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.storage-rule.set", args("expectedRevision", Long.toString(revision),
                "storageKey", "chest:iron", "dimension", "0", "listMode", "WHITELIST", "accessMode", "FETCH_ONLY"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.machine-rule.set", args("expectedRevision", Long.toString(revision),
                "machineKey", "furnace:a", "dimension", "0", "listMode", "BLACKLIST"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.settings.set", args("expectedRevision", Long.toString(revision),
                "dimension", "0", "allowAe2Wireless", "true", "allowLpRequestTable", "true"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.passive.add", args("expectedRevision", Long.toString(revision),
                "id", "line-a", "dimension", "0", "minX", "2", "minY", "60", "minZ", "2",
                "maxX", "8", "maxY", "80", "maxZ", "8", "kind", "PASSIVE_LINE"));
        assertTrue(r.accepted()); revision = r.revision();
        assertEquals(7L, revision);
        var rules = rig.repository.snapshot().orElseThrow().rules();
        assertEquals(ListMode.WHITELIST, rules.storageRules().get(0).listMode());
        assertEquals(AccessMode.FETCH_ONLY, rules.storageRules().get(0).accessMode());
        assertEquals("furnace:a", rules.machineRules().get(0).machineKey());
        PolicySettings settings = rules.settingsFor(0);
        assertTrue(settings.allowAe2Wireless());
        assertTrue(settings.allowLpRequestTable());
        assertEquals(RegionKind.PASSIVE_LINE, rules.regions().stream()
                .filter(x -> x.id().equals("line-a")).findFirst().orElseThrow().kind());
        assertTrue(rig.passiveHandle.value.regions().stream().allMatch(PolicyRegion::isPassive));
        assertEquals(1, rig.passiveHandle.saves, "passive dataset saved once for passive.add");

        r = execute(commands, nextId(), "rts.policy.machine-rule.remove",
                args("expectedRevision", Long.toString(revision), "machineKey", "furnace:a", "dimension", "0"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.storage-rule.remove",
                args("expectedRevision", Long.toString(revision), "storageKey", "chest:iron", "dimension", "0"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.list.remove",
                args("expectedRevision", Long.toString(revision), "id", "area"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.passive.remove",
                args("expectedRevision", Long.toString(revision), "id", "line-a"));
        assertTrue(r.accepted()); revision = r.revision();
        r = execute(commands, nextId(), "rts.policy.workspace.remove",
                args("expectedRevision", Long.toString(revision), "id", "base"));
        assertTrue(r.accepted()); revision = r.revision();
        assertEquals(12L, revision);
        var finalRules = rig.repository.snapshot().orElseThrow().rules();
        assertTrue(finalRules.regions().isEmpty());
        assertTrue(finalRules.storageRules().isEmpty());
        assertTrue(finalRules.machineRules().isEmpty());
    }

    @Test
    void unauthorizedMalformedAndStaleCommandsDoNotTouchMemoryOrFiles() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands denied = new PolicyCommands(rig.repository, new Permissions(false));
        CommandResult unauthorized = execute(denied, nextId(), "rts.policy.workspace.add", boxArgs(1L, "base", 0, 16));
        assertFalse(unauthorized.accepted());
        assertEquals(PolicyCodes.NOT_AUTHORIZED, unauthorized.code());
        assertEquals(PolicyCodes.PERMISSION_DENIED_MESSAGE_KEY, unauthorized.messageKey());
        assertEquals(0, rig.mainHandle.saves);
        assertEquals(1L, rig.repository.snapshot().orElseThrow().revision());

        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        CommandResult malformed = execute(commands, nextId(), "rts.policy.workspace.add",
                args("expectedRevision", "1", "id", "base"));
        assertFalse(malformed.accepted());
        assertEquals(PolicyCodes.INVALID_PARAMETER, malformed.code());
        CommandResult unknown = execute(commands, nextId(), "rts.policy.unknown.edit", boxArgs(1L, "base", 0, 16));
        assertFalse(unknown.accepted());
        assertEquals(PolicyCodes.INVALID_PARAMETER, unknown.code());
        CommandResult stale = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(9L, "base", 0, 16));
        assertFalse(stale.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, stale.code());
        assertEquals(PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY, stale.messageKey());
        assertEquals(0, rig.mainHandle.saves);
        assertEquals(1L, rig.repository.snapshot().orElseThrow().revision());
        assertTrue(rig.repository.snapshot().orElseThrow().rules().regions().isEmpty());
    }

    @Test
    void twoWritersWithSameExpectedRevisionOnlyFirstWinsAndSecondGets004() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        CommandResult first = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(1L, "alpha", 0, 8));
        assertTrue(first.accepted());
        assertEquals(2L, first.revision());
        CommandResult second = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(1L, "beta", 0, 8));
        assertFalse(second.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, second.code());
        assertEquals(2L, second.revision());
        var regions = rig.repository.snapshot().orElseThrow().rules().regions();
        assertEquals(1, regions.size());
        assertEquals("alpha", regions.get(0).id());
        assertEquals(1, rig.mainHandle.saves);
        assertEquals("alpha", rig.mainHandle.value.regions().get(0).id());
    }

    @Test
    void saveFailureReturns004KeepsOldSnapshotAndCachedRejectedRetryDoesNotWrite() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        rig.mainHandle.saveFailure = new DataStoreException("RTS-DATA-005", "conflict");
        CommandId id = nextId();
        Map<String, String> set = args("expectedRevision", "1", "storageKey", "chest:a", "dimension", "0",
                "listMode", "WHITELIST", "accessMode", "FULL");
        CommandResult failed = execute(commands, id, "rts.policy.storage-rule.set", set);
        assertFalse(failed.accepted());
        assertEquals(PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, failed.code());
        assertEquals(1L, rig.repository.snapshot().orElseThrow().revision());
        assertTrue(rig.repository.snapshot().orElseThrow().rules().storageRules().isEmpty());
        int attempts = rig.mainHandle.saves;
        rig.mainHandle.saveFailure = null;
        CommandResult cachedRetry = execute(commands, id, "rts.policy.storage-rule.set", set);
        assertEquals(failed, cachedRetry);
        assertEquals(attempts, rig.mainHandle.saves);
        CommandResult freshId = execute(commands, nextId(), "rts.policy.storage-rule.set", set);
        assertTrue(freshId.accepted());
        assertEquals(2L, freshId.revision());
        assertEquals(1, rig.repository.snapshot().orElseThrow().rules().storageRules().size());
    }

    @Test
    void readOnlyQuarantinedRepositoryRefusesEditWith003AndHandlerDelegates() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.mainHandle.loadFailure = new DataStoreException("RTS-DATA-002", "corrupt");
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, new Permissions(true));
        CommandResult denied = execute(commands, nextId(), "rts.policy.workspace.add", boxArgs(1L, "base", 0, 16));
        assertFalse(denied.accepted());
        assertEquals(PolicyCodes.READ_ONLY_OR_CORRUPT, denied.code());
        assertEquals(PolicyCodes.READ_ONLY_MESSAGE_KEY, denied.messageKey());
        assertEquals(0, rig.mainHandle.saves);
        assertTrue(rig.repository.snapshot().orElseThrow().readOnly());

        PolicyStoreQuarantineTest.Rig healthy = PolicyStoreQuarantineTest.rig();
        healthy.repository.load(1L);
        PolicyCommands normal = new PolicyCommands(healthy.repository, new Permissions(true));
        PolicyCommandHandler handler = new PolicyCommandHandler(normal);
        CommandId id = nextId();
        RtsCommand cmd = command(id, "rts.policy.workspace.add", boxArgs(1L, "base", 0, 12));
        CommandResult result = handler.handle(new CommandContext(id, CommandOrigin.PLAYER_UI, "local-player",
                5L, Map.of()), cmd);
        assertTrue(result.accepted());
        assertEquals(2L, result.revision());
        assertNotEquals(CommandResult.class, null);
        CommandRegistryImpl registry = new CommandRegistryImpl(event -> { });
        assertEquals(PolicyCommands.COMMANDS.size(),
                normal.register(registry, new ModuleId("automation.storage.policy")));
        assertTrue(registry.names().contains("rts.policy.storage-rule.set"));
        assertTrue(registry.names().contains("rts.policy.machine-rule.set"));
        assertEquals(PolicyCommands.COMMANDS.size(), registry.names().size());
    }

    @Test
    void realP025AssemblerAndDefaultServiceAuthorizeLocalPlayerAndRejectOtherActor() {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000101");
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000102");
        ScopeId scope = ScopeId.solo("save-p047-auth");
        var assembly = new PermissionPolicyAssembler().assemble(player, scope,
                Set.of(new ModuleId("core")), List.of(), false);
        assertTrue(assembly.issues().isEmpty());
        DefaultPermissionService service = new DefaultPermissionService(assembly.policy());
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyCommands commands = new PolicyCommands(rig.repository, service);
        CommandId allowedId = nextId();
        RtsCommand allowedCommand = new RtsCommand(allowedId, "rts.policy.workspace.add",
                boxArgs(1L, "real-auth-base", 0, 16), CommandOrigin.PLAYER_UI, player.toString());
        CommandResult allowed = commands.execute(new CommandContext(allowedId, CommandOrigin.PLAYER_UI,
                player.toString(), 1L, Map.of()), allowedCommand);
        assertTrue(allowed.accepted(), allowed.code() + " " + allowed.messageKey());
        assertEquals(2L, allowed.revision());
        assertEquals(1, rig.repository.snapshot().orElseThrow().rules().regions().size());

        CommandId deniedId = nextId();
        RtsCommand deniedCommand = new RtsCommand(deniedId, "rts.policy.workspace.add",
                boxArgs(2L, "real-auth-other", 0, 16), CommandOrigin.PLAYER_UI, other.toString());
        CommandResult denied = commands.execute(new CommandContext(deniedId, CommandOrigin.PLAYER_UI,
                other.toString(), 2L, Map.of()), deniedCommand);
        assertFalse(denied.accepted());
        assertEquals(PolicyCodes.NOT_AUTHORIZED, denied.code());
        assertEquals(2L, rig.repository.snapshot().orElseThrow().revision());
        assertEquals(1, rig.repository.snapshot().orElseThrow().rules().regions().size());
        assertEquals(1, rig.mainHandle.saves, "denied edit wrote nothing");
    }
}
