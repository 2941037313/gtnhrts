package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Frozen built-in grants. PLAYER and core baselines are never replaceable by contributions. */
public final class PermissionBaseline {

    private static final Set<String> SUPPORT_MODULES = Set.of(
            "exploration", "seed", "crops", "bees", "research", "quest", "devtools");

    private PermissionBaseline() {
    }

    /**
     * Builds baseline grants for the local player and each registered built-in module.
     * Unknown module ids receive no baseline grant (explicit contributions remain possible).
     */
    public static List<CapabilityGrant> grants(
            UUID localPlayerId, ScopeId scope, Set<ModuleId> knownModules) {
        Objects.requireNonNull(localPlayerId, "localPlayerId");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(knownModules, "knownModules");
        try {
            List<ModuleId> modules = new ArrayList<>(knownModules);
            modules.sort(Comparator.comparing(ModuleId::value));
            List<CapabilityGrant> grants = new ArrayList<>();
            grants.add(new CapabilityGrant(
                    PermissionSubject.player(localPlayerId, scope),
                    Capabilities.allowedForPlayer(), Set.of(), Set.of("*")));
            for (ModuleId module : modules) {
                CapabilityGrant grant = moduleGrant(module);
                if (grant != null) {
                    grants.add(grant);
                }
            }
            grants.sort(Comparator.comparing(grant -> grant.subject().ref()));
            return List.copyOf(grants);
        } catch (IllegalArgumentException invalidBaseline) {
            throw new IllegalStateException("permission baseline is invalid", invalidBaseline);
        }
    }

    private static CapabilityGrant moduleGrant(ModuleId module) {
        String id = module.value();
        PermissionSubject subject = PermissionSubject.module(module);
        switch (id) {
            case "core":
                return grant(subject,
                        set(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                                Capabilities.TASK_KIND, Capabilities.COMMAND_SUBMIT,
                                Capabilities.COMMAND_CONTROL, Capabilities.TASK_CREATE),
                        Set.of("core"), Set.of("*"));
            case "ui":
                return grant(subject, set(Capabilities.UI_PAGE), Set.of(), Set.of());
            case "automation":
                return grant(subject,
                        set(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                                Capabilities.TASK_KIND, Capabilities.STORAGE_READ,
                                Capabilities.STORAGE_WRITE, Capabilities.BUILD_MODIFY),
                        Set.of(), Set.of());
            case "architect":
                return grant(subject,
                        set(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                                Capabilities.TASK_KIND, Capabilities.STORAGE_READ,
                                Capabilities.BUILD_MODIFY, Capabilities.UI_PAGE),
                        Set.of(), Set.of());
            case "ai":
                return grant(subject,
                        set(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                                Capabilities.TASK_KIND, Capabilities.UI_PAGE, Capabilities.AI_TOOL,
                                Capabilities.HTTP_ROUTE, Capabilities.SECRET_READ,
                                Capabilities.DATA_NAMESPACE),
                        set("modules/ai", "addons.ai", "rts.ai"), Set.of());
            default:
                if (SUPPORT_MODULES.contains(id)) {
                    return grant(subject,
                            set(Capabilities.MODULE_SERVICE, Capabilities.MODULE_COMMAND,
                                    Capabilities.TASK_KIND, Capabilities.STORAGE_READ,
                                    Capabilities.UI_PAGE, Capabilities.DATA_NAMESPACE),
                            set("modules/" + id, "rts." + id, "addons." + id), Set.of());
                }
                return null;
        }
    }

    private static CapabilityGrant grant(
            PermissionSubject subject, Set<String> capabilities, Set<String> namespaces, Set<String> commands) {
        return new CapabilityGrant(subject, capabilities, namespaces, commands);
    }

    private static Set<String> set(String... values) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        Collections.addAll(ordered, values);
        return Collections.unmodifiableSet(ordered);
    }
}
