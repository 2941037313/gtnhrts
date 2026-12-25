package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.MachineRule;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.CommandCheck;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionService;
import com.gtnhrts.rts.core.command.CommandRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Synchronous command body for rts.policy.* edits. Permission is checked before parsing/mutation;
 * CommandId idempotency returns the first result, failed edits never change the repository.
 */
public final class PolicyCommands {
    public static final Set<String> COMMANDS = Set.of(
            "rts.policy.workspace.add", "rts.policy.workspace.remove",
            "rts.policy.list.add", "rts.policy.list.remove",
            "rts.policy.storage-rule.set", "rts.policy.storage-rule.remove",
            "rts.policy.machine-rule.set", "rts.policy.machine-rule.remove",
            "rts.policy.passive.add", "rts.policy.passive.remove",
            "rts.policy.settings.set");

    private final PolicyRepository repository;
    private final PermissionService permissions;
    private final Map<CommandId, CommandResult> results = new LinkedHashMap<>();

    public PolicyCommands(PolicyRepository repository, PermissionService permissions) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.permissions = permissions;
    }

    /** Registers the owned rts.policy.* names; first registration wins in P015 CommandRegistry. */
    public int register(CommandRegistry registry, ModuleId owner) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(owner, "owner");
        PolicyCommandHandler handler = new PolicyCommandHandler(this);
        int count = 0;
        for (String name : COMMANDS) {
            if (registry.register(name, owner, handler)) count++;
        }
        return count;
    }

    public synchronized CommandResult execute(CommandContext context, RtsCommand command) {
        if (command == null) throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        CommandId id = command.id();
        CommandResult prior = results.get(id);
        if (prior != null) return prior;
        long currentRevision = repository.snapshot().map(PolicySnapshot::revision).orElse(0L);
        CommandResult result;
        if (context == null || !context.id().equals(command.id()) || !COMMANDS.contains(command.name())) {
            result = reject(id, PolicyCodes.INVALID_PARAMETER, PolicyCodes.INVALID_RULE_MESSAGE_KEY, currentRevision);
        } else if (!authorized(context, command)) {
            result = reject(id, PolicyCodes.NOT_AUTHORIZED, PolicyCodes.PERMISSION_DENIED_MESSAGE_KEY, currentRevision);
        } else {
            result = mutate(id, command);
        }
        results.put(id, result);
        return result;
    }

    private boolean authorized(CommandContext context, RtsCommand command) {
        if (permissions == null) return false;
        try {
            PermissionDecision decision = permissions.checkCommand(new CommandCheck(command.id(),
                    command.origin(), command.actor(), command.name(), Capabilities.STORAGE_WRITE));
            return decision != null && decision.allowed();
        } catch (RuntimeException denied) {
            return false;
        }
    }

    private CommandResult mutate(CommandId id, RtsCommand command) {
        PolicySnapshot snapshot = repository.snapshot().orElse(null);
        long current = snapshot == null ? 0L : snapshot.revision();
        if (snapshot == null) {
            return reject(id, PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY, 0L);
        }
        Args args;
        long expected;
        try {
            args = new Args(command.args());
            expected = args.integer("expectedRevision");
            if (expected < 0L) throw new IllegalArgumentException("expectedRevision");
        } catch (IllegalArgumentException invalid) {
            return reject(id, PolicyCodes.INVALID_PARAMETER, PolicyCodes.INVALID_RULE_MESSAGE_KEY, current);
        }
        if (snapshot.readOnly()) {
            return reject(id, PolicyCodes.READ_ONLY_OR_CORRUPT, PolicyCodes.READ_ONLY_MESSAGE_KEY, current);
        }
        if (expected != snapshot.revision()) {
            return reject(id, PolicyCodes.REVISION_MISMATCH_OR_SAVE_FAILED, PolicyCodes.WRITE_BLOCKED_MESSAGE_KEY, current);
        }
        PolicyRules candidate;
        PolicyRules old = snapshot.rules();
        try {
            candidate = apply(old, command.name(), args);
        } catch (IllegalArgumentException invalid) {
            String code = invalid.getMessage() != null && invalid.getMessage().matches("RTS-POL-00[12]")
                    ? invalid.getMessage() : PolicyCodes.INVALID_PARAMETER;
            return reject(id, code, code.equals(PolicyCodes.INVALID_OR_DUPLICATE_RULE)
                    ? PolicyCodes.INVALID_RULE_MESSAGE_KEY : PolicyCodes.INVALID_RULE_MESSAGE_KEY, current);
        }
        if (candidate == null || candidate.equals(old)) {
            return accept(id, snapshot, candidate == null);
        }
        PolicyRepository.SaveOutcome saved = repository.save(candidate, expected, 0L);
        if (!saved.accepted()) {
            long revision = saved.snapshot() == null ? current : saved.snapshot().revision();
            return reject(id, saved.code(), saved.messageKey(), revision);
        }
        return accept(id, saved.snapshot(), true);
    }

    /**
     * @return new rules, or null for an idempotent no-op removal.
     */
    private PolicyRules apply(PolicyRules old, String name, Args a) {
        switch (name) {
            case "rts.policy.workspace.add":
                return addRegion(old, a, RegionKind.WORKSPACE, TargetMask.BOTH, ListMode.NONE, false);
            case "rts.policy.list.add": {
                ListMode mode = ListMode.valueOf(a.required("listMode"));
                TargetMask mask = a.optional("targetMask") == null
                        ? TargetMask.BOTH : TargetMask.valueOf(a.optional("targetMask"));
                return addRegion(old, a, RegionKind.AREA_LIST, mask, mode, false);
            }
            case "rts.policy.passive.add": {
                String kindText = a.optional("kind");
                RegionKind kind = kindText == null ? RegionKind.PASSIVE_PROTECTION : RegionKind.valueOf(kindText);
                if (kind != RegionKind.PASSIVE_PROTECTION && kind != RegionKind.PASSIVE_LINE) {
                    throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
                }
                return addRegion(old, a, kind, TargetMask.BOTH, ListMode.NONE, true);
            }
            case "rts.policy.workspace.remove":
            case "rts.policy.list.remove":
            case "rts.policy.passive.remove": {
                String id = a.required("id");
                List<PolicyRegion> regions = new ArrayList<>(old.regions());
                boolean removed = regions.removeIf(region -> region.id().equals(id));
                return removed ? old.withRegions(regions) : null;
            }
            case "rts.policy.storage-rule.set": {
                String key = a.required("storageKey");
                int dimension = a.dimension();
                StorageRule rule = new StorageRule(key, dimension, ListMode.valueOf(a.required("listMode")),
                        AccessMode.valueOf(a.required("accessMode")));
                List<StorageRule> rules = new ArrayList<>(old.storageRules());
                rules.removeIf(existing -> existing.dimension() == dimension && existing.storageKey().equals(key));
                rules.add(rule);
                return old.withStorageRules(rules);
            }
            case "rts.policy.storage-rule.remove": {
                String key = a.required("storageKey");
                int dimension = a.dimension();
                List<StorageRule> rules = new ArrayList<>(old.storageRules());
                boolean removed = rules.removeIf(r -> r.dimension() == dimension && r.storageKey().equals(key));
                return removed ? old.withStorageRules(rules) : null;
            }
            case "rts.policy.machine-rule.set": {
                String key = a.required("machineKey");
                int dimension = a.dimension();
                MachineRule rule = new MachineRule(key, dimension, ListMode.valueOf(a.required("listMode")));
                List<MachineRule> rules = new ArrayList<>(old.machineRules());
                rules.removeIf(existing -> existing.dimension() == dimension && existing.machineKey().equals(key));
                rules.add(rule);
                return old.withMachineRules(rules);
            }
            case "rts.policy.machine-rule.remove": {
                String key = a.required("machineKey");
                int dimension = a.dimension();
                List<MachineRule> rules = new ArrayList<>(old.machineRules());
                boolean removed = rules.removeIf(r -> r.dimension() == dimension && r.machineKey().equals(key));
                return removed ? old.withMachineRules(rules) : null;
            }
            case "rts.policy.settings.set": {
                int dimension = a.dimension();
                boolean wireless = a.bool("allowAe2Wireless");
                boolean lp = a.bool("allowLpRequestTable");
                String mode = a.optional("legacyMachineMode");
                PolicySettings settings = new PolicySettings(dimension, wireless, lp,
                        mode == null ? PolicySettings.DEFAULT_LEGACY_MACHINE_MODE : mode);
                List<PolicySettings> list = new ArrayList<>(old.settings());
                list.removeIf(existing -> existing.dimension() == dimension);
                list.add(settings);
                return old.withSettings(list);
            }
            default:
                throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        }
    }

    private PolicyRules addRegion(PolicyRules old, Args a, RegionKind kind, TargetMask mask,
            ListMode mode, boolean passive) {
        int dimension = a.dimension();
        PolicyRegion candidate = new PolicyRegion(a.required("id"), kind, dimension,
                new PolicyBox(a.integer("minX"), a.integer("minY"), a.integer("minZ"),
                        a.integer("maxX"), a.integer("maxY"), a.integer("maxZ")),
                mask, mode, a.optionalBool("enabled", true));
        if (a.optional("listMode") != null && !a.optional("listMode").equals(mode.name())) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
        for (PolicyRegion existing : old.regions()) {
            if (!existing.id().equals(candidate.id())) continue;
            if (existing.equals(candidate)) return old;
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
        List<PolicyRegion> regions = new ArrayList<>(old.regions());
        regions.add(candidate);
        return old.withRegions(regions);
    }

    private static CommandResult accept(CommandId id, PolicySnapshot snapshot, boolean changed) {
        return new CommandResult(id, true, "", "", Map.of("revision", Long.toString(snapshot.revision())),
                snapshot.revision());
    }

    private static CommandResult reject(CommandId id, String code, String messageKey, long revision) {
        return new CommandResult(id, false, code, messageKey, Map.of(), Math.max(0L, revision));
    }

    private static final class Args {
        private final Map<String, String> values;

        private Args(Map<String, String> values) {
            this.values = values;
        }

        private String required(String key) {
            String value = values.get(key);
            if (value == null || value.isBlank()) throw new IllegalArgumentException("missing " + key);
            return value;
        }

        private String optional(String key) {
            String value = values.get(key);
            return value == null || value.isBlank() ? null : value;
        }

        private int integer(String key) {
            try {
                return Integer.parseInt(required(key));
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("integer " + key);
            }
        }

        private int dimension() {
            return integer("dimension");
        }

        private boolean bool(String key) {
            String value = required(key);
            if ("true".equalsIgnoreCase(value)) return true;
            if ("false".equalsIgnoreCase(value)) return false;
            throw new IllegalArgumentException("boolean " + key);
        }

        private boolean optionalBool(String key, boolean fallback) {
            return optional(key) == null ? fallback : bool(key);
        }
    }
}
