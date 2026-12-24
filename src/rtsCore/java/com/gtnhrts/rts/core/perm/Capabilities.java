package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Frozen capability names and namespace ownership rules. No mutable state. */
public final class Capabilities {

    public static final String COMMAND_SUBMIT = "command.submit";
    public static final String COMMAND_CONTROL = "command.control";
    public static final String TASK_CREATE = "task.create";
    public static final String STORAGE_READ = "storage.read";
    public static final String STORAGE_WRITE = "storage.write";
    public static final String BUILD_MODIFY = "build.modify";
    public static final String MODULE_SERVICE = "module.service";
    public static final String MODULE_COMMAND = "module.command";
    public static final String TASK_KIND = "task.kind";
    public static final String UI_PAGE = "ui.page";
    public static final String AI_TOOL = "ai.tool";
    public static final String HTTP_ROUTE = "http.route";
    public static final String SECRET_READ = "secret.read";
    public static final String DATA_NAMESPACE = "data.namespace";

    private static final List<String> ALL = List.of(
            COMMAND_SUBMIT, COMMAND_CONTROL, TASK_CREATE, STORAGE_READ, STORAGE_WRITE, BUILD_MODIFY,
            MODULE_SERVICE, MODULE_COMMAND, TASK_KIND, UI_PAGE, AI_TOOL, HTTP_ROUTE, SECRET_READ,
            DATA_NAMESPACE);
    private static final Set<String> KNOWN = immutableOrdered(ALL);
    private static final Set<String> PLAYER = immutableOrdered(ALL.subList(0, 6));
    private static final List<String> ADMIN_PREFIXES = List.of("perm.", "module.", "config.", "data.");

    private Capabilities() {
    }

    public static Set<String> known() {
        return KNOWN;
    }

    public static Set<String> allowedForPlayer() {
        return PLAYER;
    }

    public static Set<String> allowedForModule() {
        return KNOWN;
    }

    public static boolean isKnown(String capability) {
        return capability != null && KNOWN.contains(capability);
    }

    /** True for stable administrative command prefixes: perm., module., config., data. */
    public static boolean isAdminCommand(String commandName) {
        Objects.requireNonNull(commandName, "commandName");
        for (String prefix : ADMIN_PREFIXES) {
            if (commandName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** True when the namespace is one of the module's own roots or a descendant on a segment boundary. */
    public static boolean ownsNamespace(ModuleId owner, String namespace) {
        Objects.requireNonNull(owner, "owner");
        return ownsNamespace(owner.value(), namespace);
    }

    public static boolean ownsNamespace(String moduleId, String namespace) {
        if (moduleId == null || moduleId.isEmpty() || namespace == null || namespace.isEmpty()) {
            return false;
        }
        for (String root : new String[] {
                moduleId, "addons." + moduleId, "modules." + moduleId,
                "modules/" + moduleId, "rts." + moduleId
        }) {
            if (covers(root, namespace)) {
                return true;
            }
        }
        return false;
    }

    /** True when any granted root covers the requested namespace on a segment boundary. */
    public static boolean namespaceCovered(Set<String> grantedNamespaces, String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        if (grantedNamespaces == null || grantedNamespaces.isEmpty() || namespace.isEmpty()) {
            return false;
        }
        for (String granted : grantedNamespaces) {
            if (granted != null && covers(granted, namespace)) {
                return true;
            }
        }
        return false;
    }

    public static boolean namespaceCovered(String grantedNamespace, String namespace) {
        return grantedNamespace != null
                && !grantedNamespace.isEmpty()
                && namespace != null
                && !namespace.isEmpty()
                && covers(grantedNamespace, namespace);
    }

    private static boolean covers(String root, String namespace) {
        return namespace.equals(root) || namespace.startsWith(root + ".") || namespace.startsWith(root + "/");
    }

    private static Set<String> immutableOrdered(List<String> values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }
}
