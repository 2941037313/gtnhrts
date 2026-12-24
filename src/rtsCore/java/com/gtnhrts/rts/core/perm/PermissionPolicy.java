package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Immutable assembled snapshot: one grant per subject, ordered by subject reference. */
public record PermissionPolicy(
        long revision,
        UUID localPlayerId,
        ScopeId scope,
        Set<ModuleId> knownModules,
        List<CapabilityGrant> grants,
        boolean testOriginAllowed) {

    public PermissionPolicy {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        Objects.requireNonNull(localPlayerId, "localPlayerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(knownModules, "knownModules");
        LinkedHashSet<ModuleId> known = new LinkedHashSet<>();
        for (ModuleId module : knownModules) {
            known.add(Objects.requireNonNull(module, "known module"));
        }
        knownModules = Collections.unmodifiableSet(known);
        Objects.requireNonNull(grants, "grants");
        List<CapabilityGrant> copy = new ArrayList<>();
        for (CapabilityGrant grant : grants) {
            copy.add(Objects.requireNonNull(grant, "grant"));
        }
        copy.sort(Comparator.comparing(grant -> grant.subject().ref()));
        Map<String, CapabilityGrant> seen = new LinkedHashMap<>();
        for (CapabilityGrant grant : copy) {
            if (seen.put(grant.subject().ref(), grant) != null) {
                throw new IllegalArgumentException("at most one grant per subject: " + grant.subject().ref());
            }
        }
        grants = List.copyOf(copy);
    }

    public Optional<CapabilityGrant> grantOf(PermissionSubject subject) {
        Objects.requireNonNull(subject, "subject");
        String ref = subject.ref();
        for (CapabilityGrant grant : grants) {
            if (grant.subject().ref().equals(ref)) {
                return Optional.of(grant);
            }
        }
        return Optional.empty();
    }

    public boolean isKnownModule(ModuleId moduleId) {
        Objects.requireNonNull(moduleId, "moduleId");
        return knownModules.contains(moduleId);
    }
}
