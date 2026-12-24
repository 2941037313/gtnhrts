package com.gtnhrts.rts.test.core.perm;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.CapabilityGrant;
import com.gtnhrts.rts.core.perm.DefaultPermissionService;
import com.gtnhrts.rts.core.perm.ModuleCheck;
import com.gtnhrts.rts.core.perm.PermissionAssembly;
import com.gtnhrts.rts.core.perm.PermissionCodes;
import com.gtnhrts.rts.core.perm.PermissionIssue;
import com.gtnhrts.rts.core.perm.PermissionPoints;
import com.gtnhrts.rts.core.perm.PermissionPolicy;
import com.gtnhrts.rts.core.perm.PermissionPolicyAssembler;
import com.gtnhrts.rts.core.perm.PermissionSubject;
import com.gtnhrts.rts.core.perm.SubjectKind;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class PermissionPolicyAssemblyTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final ScopeId SCOPE = ScopeId.solo("save-a");
    private static final ModuleId CORE = new ModuleId("core");
    private static final ModuleId UI = new ModuleId("ui");
    private static final ModuleId AI = new ModuleId("ai");
    private static final ModuleId AUTOMATION = new ModuleId("automation");
    private static final ModuleId ARCHITECT = new ModuleId("architect");
    private static final ModuleId EXPLORATION = new ModuleId("exploration");
    private static final ModuleId SEED = new ModuleId("seed");
    private static final ModuleId CROPS = new ModuleId("crops");

    private static CapabilityGrant grant(ModuleId owner, Set<String> capabilities, Set<String> namespaces,
            Set<String> commands) {
        return new CapabilityGrant(PermissionSubject.module(owner), capabilities, namespaces, commands);
    }

    private static Contribution<CapabilityGrant> contribution(
            ModuleId owner, CapabilityGrant value, int priority) {
        return new Contribution<>(PermissionPoints.GRANT, owner, value, priority);
    }

    @Test
    void baselineGrantsMatchTheFrozenMatrix() {
        Set<ModuleId> known = Set.of(CORE, UI, AI, AUTOMATION, ARCHITECT, EXPLORATION, SEED, CROPS,
                new ModuleId("bees"), new ModuleId("research"), new ModuleId("quest"),
                new ModuleId("devtools"));
        PermissionPolicy policy = new PermissionPolicyAssembler()
                .assemble(PLAYER, SCOPE, known, List.of(), false).policy();
        assertEquals(13, policy.grants().size());
        List<String> refs = policy.grants().stream().map(g -> g.subject().ref()).toList();
        List<String> sorted = new ArrayList<>(refs);
        sorted.sort(String::compareTo);
        assertEquals(sorted, refs);
        assertEquals("rts.perm.grant", PermissionPoints.GRANT.id());
        assertEquals(CapabilityGrant.class, PermissionPoints.GRANT.type());

        CapabilityGrant player = policy.grantOf(PermissionSubject.player(PLAYER, SCOPE)).orElseThrow();
        assertEquals(List.copyOf(Capabilities.allowedForPlayer()), List.copyOf(player.capabilities()));
        assertEquals(Set.of("*"), player.commands());
        assertTrue(player.namespaces().isEmpty());
        assertEquals("player:" + PLAYER, player.subject().ref());
        assertEquals(PermissionSubject.player(PLAYER, SCOPE), player.subject());

        CapabilityGrant core = policy.grantOf(PermissionSubject.module(CORE)).orElseThrow();
        assertEquals(Set.of(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                Capabilities.TASK_KIND, Capabilities.COMMAND_SUBMIT, Capabilities.COMMAND_CONTROL,
                Capabilities.TASK_CREATE), core.capabilities());
        assertEquals(Set.of("core"), core.namespaces());
        assertEquals(Set.of("*"), core.commands());

        CapabilityGrant ui = policy.grantOf(PermissionSubject.module(UI)).orElseThrow();
        assertEquals(Set.of(Capabilities.UI_PAGE), ui.capabilities());
        assertTrue(ui.namespaces().isEmpty());
        assertTrue(ui.commands().isEmpty());

        CapabilityGrant automation = policy.grantOf(PermissionSubject.module(AUTOMATION)).orElseThrow();
        assertEquals(Set.of(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                Capabilities.TASK_KIND, Capabilities.STORAGE_READ, Capabilities.STORAGE_WRITE,
                Capabilities.BUILD_MODIFY), automation.capabilities());
        assertTrue(automation.namespaces().isEmpty());

        CapabilityGrant architect = policy.grantOf(PermissionSubject.module(ARCHITECT)).orElseThrow();
        assertEquals(Set.of(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                Capabilities.TASK_KIND, Capabilities.STORAGE_READ, Capabilities.BUILD_MODIFY,
                Capabilities.UI_PAGE), architect.capabilities());

        for (ModuleId support : List.of(EXPLORATION, SEED, CROPS, new ModuleId("bees"),
                new ModuleId("research"), new ModuleId("quest"), new ModuleId("devtools"))) {
            CapabilityGrant grant = policy.grantOf(PermissionSubject.module(support)).orElseThrow();
            String id = support.value();
            assertEquals(Set.of(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                    Capabilities.TASK_KIND, Capabilities.STORAGE_READ, Capabilities.UI_PAGE,
                    Capabilities.DATA_NAMESPACE), grant.capabilities());
            assertEquals(Set.of("modules/" + id, "rts." + id, "addons." + id), grant.namespaces());
            assertTrue(grant.commands().isEmpty());
        }

        CapabilityGrant ai = policy.grantOf(PermissionSubject.module(AI)).orElseThrow();
        assertEquals(Set.of(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND, Capabilities.TASK_KIND,
                Capabilities.UI_PAGE, Capabilities.AI_TOOL, Capabilities.HTTP_ROUTE,
                Capabilities.SECRET_READ, Capabilities.DATA_NAMESPACE), ai.capabilities());
        assertEquals(Set.of("modules/ai", "addons.ai", "rts.ai"), ai.namespaces());
        assertTrue(ai.commands().isEmpty());
        assertFalse(ai.hasCapability(Capabilities.COMMAND_SUBMIT));
        assertFalse(ai.hasCapability(Capabilities.COMMAND_CONTROL));
    }

    @Test
    void registeredCustomModuleHasNoImplicitBaselineGrant() {
        ModuleId custom = new ModuleId("custom-mod");
        PermissionPolicy policy = new PermissionPolicyAssembler()
                .assemble(PLAYER, SCOPE, Set.of(CORE, custom), List.of(), false).policy();
        assertEquals(2, policy.grants().size());
        assertTrue(policy.isKnownModule(custom));
        assertTrue(policy.grantOf(PermissionSubject.module(custom)).isEmpty());
        var service = new DefaultPermissionService(policy);
        assertEquals(PermissionCodes.NOT_GRANTED, service.checkModule(
                new ModuleCheck(custom, Capabilities.MODULE_SERVICE, "")).reasonCode());
    }

    @Test
    void sameAssemblerAdvancesRevisionPerSuccessfulCall() {
        PermissionPolicyAssembler assembler = new PermissionPolicyAssembler();
        PermissionAssembly first = assembler.assemble(PLAYER, SCOPE, Set.of(CORE), List.of(), false);
        PermissionAssembly second = assembler.assemble(PLAYER, SCOPE, Set.of(CORE), List.of(), true);
        assertEquals(1, first.policy().revision());
        assertEquals(2, second.policy().revision());
        assertEquals(first.policy().grants(), second.policy().grants());
        assertFalse(first.policy().testOriginAllowed());
        assertTrue(second.policy().testOriginAllowed());
        assertSame(first.policy(), new DefaultPermissionService(first.policy()).snapshot());
    }

    @Test
    void aiCommandWhitelistAugmentsItsBaselineOnce() {
        CapabilityGrant aiCommands = grant(AI,
                new LinkedHashSet<>(List.of(Capabilities.COMMAND_SUBMIT, Capabilities.COMMAND_CONTROL)),
                Set.of("modules/ai"), new LinkedHashSet<>(List.of("task.create", "task.*")));
        Contribution<CapabilityGrant> declaration = contribution(AI, aiCommands, 5);
        PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(
                PLAYER, SCOPE, Set.of(CORE, AI), List.of(declaration, declaration), false);
        assertTrue(assembly.issues().isEmpty(), () -> assembly.issues().toString());
        CapabilityGrant ai = assembly.policy().grantOf(PermissionSubject.module(AI)).orElseThrow();
        assertTrue(ai.hasCapability(Capabilities.COMMAND_SUBMIT));
        assertTrue(ai.hasCapability(Capabilities.COMMAND_CONTROL));
        assertTrue(ai.hasCapability(Capabilities.HTTP_ROUTE));
        assertTrue(ai.hasCapability(Capabilities.SECRET_READ));
        assertEquals(Set.of("task.create", "task.*"), ai.commands());
        assertTrue(ai.allowsCommand("task.create"));
        assertTrue(ai.allowsCommand("task.pause"));
        assertFalse(ai.allowsCommand("taskful.create"));
        assertFalse(ai.allowsCommand("queue.pause"));
        assertEquals(Set.of("modules/ai", "addons.ai", "rts.ai"), ai.namespaces());
    }

    @Test
    void highestPriorityContributionWinsAndLaterConflictBecomesIssue() {
        CapabilityGrant low = grant(SEED, Set.of(Capabilities.BUILD_MODIFY), Set.of(), Set.of());
        CapabilityGrant high = grant(SEED, Set.of(Capabilities.STORAGE_WRITE), Set.of(), Set.of());
        PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE,
                Set.of(SEED), List.of(contribution(SEED, low, 1), contribution(SEED, high, 50)), false);
        CapabilityGrant seed = assembly.policy().grantOf(PermissionSubject.module(SEED)).orElseThrow();
        assertTrue(seed.hasCapability(Capabilities.STORAGE_WRITE));
        assertFalse(seed.hasCapability(Capabilities.BUILD_MODIFY));
        assertEquals(1, assembly.issues().size());
        PermissionIssue issue = assembly.issues().get(0);
        assertEquals(PermissionCodes.INVALID_DECLARATION, issue.code());
        assertEquals("module:seed", issue.subjectRef());
        assertEquals("rts.core.perm.issue.008", issue.messageKey());
        assertEquals("duplicate", issue.detail());
    }

    @Test
    void identicalContributionsAreIdempotentAndDoNotProduceIssues() {
        CapabilityGrant extension = grant(EXPLORATION, Set.of(Capabilities.BUILD_MODIFY), Set.of(), Set.of());
        PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE,
                Set.of(EXPLORATION), List.of(contribution(EXPLORATION, extension, 3),
                        contribution(EXPLORATION, extension, 9)), false);
        assertTrue(assembly.issues().isEmpty());
        CapabilityGrant exploration = assembly.policy().grantOf(
                PermissionSubject.module(EXPLORATION)).orElseThrow();
        assertTrue(exploration.hasCapability(Capabilities.BUILD_MODIFY));
        assertTrue(exploration.hasCapability(Capabilities.STORAGE_READ));
        assertEquals(Set.of("modules/exploration", "rts.exploration", "addons.exploration"),
                exploration.namespaces());
        var service = new DefaultPermissionService(assembly.policy());
        assertTrue(service.checkModule(new ModuleCheck(EXPLORATION, Capabilities.BUILD_MODIFY, "")).allowed());
    }

    @Test
    void ownerMismatchUnknownModuleAndProtectedBaselinesBecomeIssues() {
        CapabilityGrant aiGrant = grant(AI, Set.of(Capabilities.COMMAND_SUBMIT), Set.of(), Set.of());
        CapabilityGrant ghost = grant(new ModuleId("ghost"), Set.of(Capabilities.MODULE_SERVICE), Set.of(), Set.of());
        CapabilityGrant coreOverride = grant(CORE, Set.of(Capabilities.TASK_CREATE), Set.of(), Set.of());
        CapabilityGrant playable = new CapabilityGrant(PermissionSubject.player(PLAYER, SCOPE),
                Set.of(Capabilities.TASK_CREATE), Set.of(), Set.of("*"));
        List<Contribution<CapabilityGrant>> declarations = List.of(
                contribution(EXPLORATION, aiGrant, 1),
                contribution(new ModuleId("ghost"), ghost, 2),
                contribution(CORE, coreOverride, 3),
                contribution(CORE, playable, 4));
        PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE,
                Set.of(CORE, AI, EXPLORATION), declarations, false);
        assertEquals(4, assembly.issues().size());
        assertEquals(List.of("module:ai", "module:core", "module:ghost", "player:" + PLAYER),
                assembly.issues().stream().map(PermissionIssue::subjectRef).toList());
        assertEquals("owner-mismatch", assembly.issues().get(0).detail());
        assertEquals("baseline", assembly.issues().get(1).detail());
        assertEquals("owner-mismatch", assembly.issues().get(2).detail());
        assertEquals("baseline", assembly.issues().get(3).detail());
        // Nothing invalid changed the retained policy.
        CapabilityGrant ai = assembly.policy().grantOf(PermissionSubject.module(AI)).orElseThrow();
        assertFalse(ai.hasCapability(Capabilities.COMMAND_SUBMIT));
        CapabilityGrant core = assembly.policy().grantOf(PermissionSubject.module(CORE)).orElseThrow();
        assertTrue(core.hasCapability(Capabilities.COMMAND_CONTROL));
        assertTrue(core.hasCapability(Capabilities.TASK_CREATE));
        assertEquals(Set.of("*"), core.commands());
        assertTrue(assembly.policy().grantOf(PermissionSubject.module(new ModuleId("ghost"))).isEmpty());
    }

    @Test
    void secretReadWithoutNamespacesIsRejectedAsDeclarationIssue() {
        CapabilityGrant bad = grant(EXPLORATION, Set.of(Capabilities.SECRET_READ), Set.of(), Set.of());
        PermissionAssembly assembly = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE,
                Set.of(EXPLORATION), List.of(contribution(EXPLORATION, bad, 1)), false);
        assertEquals(1, assembly.issues().size());
        assertEquals("namespace", assembly.issues().get(0).detail());
        assertEquals(Capabilities.SECRET_READ, assembly.issues().get(0).capability());
        assertFalse(assembly.policy().grantOf(PermissionSubject.module(EXPLORATION)).orElseThrow()
                .hasCapability(Capabilities.SECRET_READ));
    }

    @Test
    void grantConstructorRejectsMalformedOrDangerousDeclarations() {
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(), Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of("nonsense"), Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.HTTP_ROUTE),
                Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.STORAGE_READ),
                Set.of("modules/ai"), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.MODULE_COMMAND),
                Set.of(), Set.of("*")));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.MODULE_COMMAND),
                Set.of(), Set.of("module.disable")));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.MODULE_COMMAND),
                Set.of(), Set.of("config.*")));
        assertThrows(IllegalArgumentException.class, () -> grant(EXPLORATION, Set.of(Capabilities.MODULE_COMMAND),
                Set.of(), Set.of("bad command")));
        CapabilityGrant player = new CapabilityGrant(PermissionSubject.player(PLAYER, SCOPE),
                Set.of(Capabilities.TASK_CREATE), Set.of(), Set.of("*"));
        assertTrue(player.allowsCommand("task.create"));
        assertThrows(IllegalArgumentException.class, () -> new CapabilityGrant(
                PermissionSubject.player(PLAYER, SCOPE), Set.of(Capabilities.TASK_CREATE),
                Set.of("core"), Set.of("*")));
        assertThrows(IllegalArgumentException.class, () -> new CapabilityGrant(
                PermissionSubject.player(PLAYER, SCOPE), Set.of(Capabilities.TASK_CREATE),
                Set.of(), Set.of("bad command")));
        assertThrows(NullPointerException.class, () -> PermissionSubject.player(null, SCOPE));
        assertThrows(IllegalArgumentException.class, () -> new PermissionSubject(SubjectKind.PLAYER,
                PLAYER, AI, SCOPE));
    }

    @Test
    void issuesAreSortedBySubjectThenCapability() {
        CapabilityGrant badSeed = grant(SEED, Set.of(Capabilities.SECRET_READ), Set.of(), Set.of());
        CapabilityGrant badExploration = grant(EXPLORATION, Set.of(Capabilities.SECRET_READ), Set.of(), Set.of());
        List<PermissionIssue> issues = List.of(
                new PermissionIssue(PermissionCodes.INVALID_DECLARATION, "module:seed",
                        Capabilities.SECRET_READ, "rts.core.perm.issue.008", "namespace"),
                new PermissionIssue(PermissionCodes.INVALID_DECLARATION, "module:exploration",
                        "z.capability", "rts.core.perm.issue.008", "namespace"),
                new PermissionIssue(PermissionCodes.INVALID_DECLARATION, "module:exploration",
                        "a.capability", "rts.core.perm.issue.008", "namespace"));
        PermissionAssembly assembly = new PermissionAssembly(new PermissionPolicyAssembler().assemble(
                PLAYER, SCOPE, Set.of(EXPLORATION), List.of(), false).policy(), issues);
        assertEquals(List.of("a.capability", "z.capability", Capabilities.SECRET_READ),
                assembly.issues().stream().map(PermissionIssue::capability).toList());
        assertThrows(UnsupportedOperationException.class,
                () -> assembly.issues().add(issues.get(0)));
        // The actual assembler also reports both invalid contributions in sorted order.
        PermissionAssembly real = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE,
                Set.of(EXPLORATION, SEED), List.of(contribution(SEED, badSeed, 1),
                        contribution(EXPLORATION, badExploration, 2)), false);
        assertEquals(List.of("module:exploration", "module:seed"),
                real.issues().stream().map(PermissionIssue::subjectRef).toList());
    }

    @Test
    void deniedChecksDoNotMutatePolicyOrRequest() {
        var assembly = new PermissionPolicyAssembler().assemble(PLAYER, SCOPE, Set.of(EXPLORATION),
                List.of(), false);
        PermissionPolicy before = assembly.policy();
        var service = new DefaultPermissionService(before);
        var check = new ModuleCheck(EXPLORATION, Capabilities.BUILD_MODIFY, "");
        var first = service.checkModule(check);
        var second = service.checkModule(check);
        assertEquals(first, second);
        assertTrue(first.denied());
        assertSame(before, service.snapshot());
        assertEquals(List.of(), assembly.issues());
    }
}
