package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.ext.Contribution;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.LinkedHashSet;

/** Startup-only deterministic assembler of baseline grants and module contributions. */
public final class PermissionPolicyAssembler {

    private long revision;

    public synchronized PermissionAssembly assemble(
            UUID localPlayerId,
            ScopeId scope,
            Set<ModuleId> knownModules,
            List<Contribution<CapabilityGrant>> declarations,
            boolean testOriginAllowed) {
        Objects.requireNonNull(localPlayerId, "localPlayerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(knownModules, "knownModules");
        Objects.requireNonNull(declarations, "declarations");

        List<CapabilityGrant> baseline;
        try {
            baseline = PermissionBaseline.grants(localPlayerId, scope, knownModules);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("permission baseline is invalid", failure);
        }
        Map<String, CapabilityGrant> chosen = new LinkedHashMap<>();
        Map<String, Boolean> fromBaseline = new LinkedHashMap<>();
        Map<String, Boolean> augmented = new LinkedHashMap<>();
        for (CapabilityGrant grant : baseline) {
            chosen.put(grant.subject().ref(), grant);
            fromBaseline.put(grant.subject().ref(), Boolean.TRUE);
        }
        List<PermissionIssue> issues = new ArrayList<>();
        List<Contribution<CapabilityGrant>> ordered = new ArrayList<>();
        for (Contribution<CapabilityGrant> declaration : declarations) {
            if (declaration != null) {
                ordered.add(declaration);
            }
        }
        ordered.sort(Comparator
                .comparingInt((Contribution<CapabilityGrant> c) -> c.priority()).reversed()
                .thenComparing(c -> c.owner().value())
                .thenComparing(c -> c.value().subject().ref()));

        for (Contribution<CapabilityGrant> contribution : ordered) {
            CapabilityGrant grant = contribution.value();
            PermissionSubject subject = grant.subject();
            String ref = subject.ref();
            ModuleId owner = contribution.owner();
            if (subject.kind() == SubjectKind.PLAYER) {
                issues.add(issue(ref, "", "baseline"));
                continue;
            }
            if (!owner.equals(subject.moduleId()) || !knownModules.contains(owner)) {
                issues.add(issue(ref, "", "owner-mismatch"));
                continue;
            }
            if ("core".equals(owner.value())) {
                CapabilityGrant existing = chosen.get(ref);
                if (existing != null && existing.equals(grant)) {
                    continue;
                }
                issues.add(issue(ref, "", "baseline"));
                continue;
            }
            PermissionIssue semantic = semanticIssue(grant);
            if (semantic != null) {
                issues.add(semantic);
                continue;
            }
            CapabilityGrant existing = chosen.get(ref);
            if (existing != null) {
                if (alreadyIncluded(existing, grant)) {
                    continue;
                }
                if (!Boolean.TRUE.equals(fromBaseline.get(ref))
                        || Boolean.TRUE.equals(augmented.get(ref))) {
                    issues.add(issue(ref, "", "duplicate"));
                    continue;
                }
                // A module may extend its own non-protected baseline once (e.g. P130 command whitelist).
                chosen.put(ref, merge(existing, grant));
                augmented.put(ref, Boolean.TRUE);
                continue;
            }
            chosen.put(ref, grant);
            fromBaseline.put(ref, Boolean.FALSE);
        }

        revision++;
        PermissionPolicy policy = new PermissionPolicy(
                revision, localPlayerId, scope, knownModules, new ArrayList<>(chosen.values()),
                testOriginAllowed);
        return new PermissionAssembly(policy, issues);
    }

    private static boolean alreadyIncluded(CapabilityGrant existing, CapabilityGrant extra) {
        return existing.capabilities().containsAll(extra.capabilities())
                && existing.namespaces().containsAll(extra.namespaces())
                && existing.commands().containsAll(extra.commands());
    }

    private static CapabilityGrant merge(CapabilityGrant base, CapabilityGrant extra) {
        LinkedHashSet<String> capabilities = new LinkedHashSet<>(base.capabilities());
        capabilities.addAll(extra.capabilities());
        LinkedHashSet<String> namespaces = new LinkedHashSet<>(base.namespaces());
        namespaces.addAll(extra.namespaces());
        LinkedHashSet<String> commands = new LinkedHashSet<>(base.commands());
        commands.addAll(extra.commands());
        return new CapabilityGrant(base.subject(), capabilities, namespaces, commands);
    }

    /** Assembly-time constraints beyond individual grant construction. */
    private static PermissionIssue semanticIssue(CapabilityGrant grant) {
        String ref = grant.subject().ref();
        String moduleId = grant.subject().moduleId().value();
        if (grant.capabilities().contains(Capabilities.HTTP_ROUTE) && !"ai".equals(moduleId)) {
            return issue(ref, Capabilities.HTTP_ROUTE, "capability");
        }
        if (grant.capabilities().contains(Capabilities.SECRET_READ) && grant.namespaces().isEmpty()) {
            return issue(ref, Capabilities.SECRET_READ, "namespace");
        }
        for (String namespace : grant.namespaces()) {
            if (!Capabilities.ownsNamespace(moduleId, namespace)) {
                return issue(ref, "", "namespace");
            }
        }
        boolean core = "core".equals(moduleId);
        for (String command : grant.commands()) {
            if ("*".equals(command) && !core) {
                return issue(ref, "", "command");
            }
            String base = command.endsWith(".*")
                    ? command.substring(0, command.length() - 2)
                    : command;
            String adminProbe = command.endsWith(".*") ? base + "." : base;
            if (!"*".equals(command) && Capabilities.isAdminCommand(adminProbe)) {
                return issue(ref, "", "command");
            }
        }
        return null;
    }

    private static PermissionIssue issue(String subjectRef, String capability, String detail) {
        return new PermissionIssue(PermissionCodes.INVALID_DECLARATION, subjectRef, capability,
                "rts.core.perm.issue.008", detail);
    }
}
