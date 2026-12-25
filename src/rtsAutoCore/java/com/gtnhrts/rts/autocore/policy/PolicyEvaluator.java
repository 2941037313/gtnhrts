package com.gtnhrts.rts.autocore.policy;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Pure policy evaluator. Priority: passive protection, workspace scope and explicit remote gates
 * first; then dedicated rule versus area lists. Blacklist/direction restrictions beat grants;
 * simultaneous grant and restriction is reported as RTS-POL-007 instead of silently choosing.
 */
public final class PolicyEvaluator {
    public static final String AE2_WIRELESS_PREFIX = "ae2.wireless";
    public static final String LP_REQUEST_TABLE_PREFIX = "lp.request_table";

    public enum Action {
        FETCH,
        DEPOSIT,
        CONFIGURE,
        PLACE,
        BREAK
    }

    public PolicyEvaluator() {
    }

    public PolicyVerdict evaluate(PolicySnapshot snapshot, int dimension, TargetMask targetKind,
            String targetKey, GridPos pos, Action action, long revision, boolean worldLoaded,
            boolean targetKnown) {
        long currentRevision = snapshot == null ? 0L : snapshot.revision();
        if (snapshot == null || !worldLoaded || !targetKnown || targetKind == null
                || targetKind == TargetMask.BOTH || action == null || targetKey == null
                || targetKey.isBlank() || pos == null || dimension < -128 || dimension > 127) {
            return PolicyVerdict.unknown(currentRevision, "unknownTarget");
        }
        if (snapshot.revision() != revision) {
            return PolicyVerdict.unknown(currentRevision, "staleRevision");
        }
        PolicyRules rules = snapshot.rules();
        List<PolicyRegion> applicable = new ArrayList<>();
        for (PolicyRegion region : rules.regions()) {
            if (region.enabled() && region.dimension() == dimension
                    && region.targetMask().covers(targetKind)) {
                applicable.add(region);
            }
        }
        // Passive protection is a protection fact and is never released by a workspace or list.
        for (PolicyRegion region : applicable) {
            if (region.isPassive() && region.box().contains(pos.x(), pos.y(), pos.z())) {
                return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                        "passiveProtected", java.util.Set.of());
            }
        }
        boolean hasWorkspace = false;
        boolean insideWorkspace = false;
        for (PolicyRegion region : applicable) {
            if (region.kind() != RegionKind.WORKSPACE) continue;
            hasWorkspace = true;
            if (region.box().contains(pos.x(), pos.y(), pos.z())) insideWorkspace = true;
        }
        if (hasWorkspace && !insideWorkspace) {
            return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                    "workspaceMiss", java.util.Set.of());
        }
        PolicySettings settings = rules.settingsFor(dimension);
        boolean ae2Wireless = targetKey.startsWith(AE2_WIRELESS_PREFIX);
        boolean lpTable = targetKey.startsWith(LP_REQUEST_TABLE_PREFIX);
        if (ae2Wireless) {
            if (!settings.allowAe2Wireless()) {
                return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                        "ae2WirelessDisabled", java.util.Set.of());
            }
            if (!hasWhitelist(rules, dimension, targetKind)) {
                return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                        "whitelistRequired", java.util.Set.of());
            }
        }
        if (lpTable && !settings.allowLpRequestTable()) {
            return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                    "lpRequestTableDisabled", java.util.Set.of());
        }

        List<String> grants = new ArrayList<>();
        List<String> denies = new ArrayList<>();
        boolean directionDenied = false;
        boolean blacklisted = false;
        boolean listNone = false;
        if (targetKind == TargetMask.STORAGE) {
            StorageRule rule = dedicatedStorage(rules, dimension, targetKey);
            if (rule != null) {
                String id = "storage:" + rule.storageKey() + "@" + dimension;
                switch (rule.listMode()) {
                    case WHITELIST -> grants.add(id);
                    case BLACKLIST -> {
                        denies.add(id);
                        blacklisted = true;
                    }
                    case NONE -> {
                        denies.add(id);
                        listNone = true;
                    }
                }
                if (deniesDirection(rule.accessMode(), action)) {
                    if (!denies.contains(id)) denies.add(id);
                    directionDenied = true;
                }
            }
        } else {
            MachineRule rule = dedicatedMachine(rules, dimension, targetKey);
            if (rule != null) {
                String id = "machine:" + rule.machineKey() + "@" + dimension;
                switch (rule.listMode()) {
                    case WHITELIST -> grants.add(id);
                    case BLACKLIST -> {
                        denies.add(id);
                        blacklisted = true;
                    }
                    case NONE -> {
                        denies.add(id);
                        listNone = true;
                    }
                }
            }
        }
        for (PolicyRegion region : applicable) {
            if (region.kind() != RegionKind.AREA_LIST || !region.box().contains(pos.x(), pos.y(), pos.z())) {
                continue;
            }
            String id = "region:" + region.id();
            switch (region.listMode()) {
                case WHITELIST -> grants.add(id);
                case BLACKLIST -> {
                    denies.add(id);
                    blacklisted = true;
                }
                case NONE -> {
                    denies.add(id);
                    listNone = true;
                }
            }
        }
        if (!grants.isEmpty() && !denies.isEmpty()) {
            TreeSet<String> ids = new TreeSet<>();
            ids.addAll(grants);
            ids.addAll(denies);
            return PolicyVerdict.deny(currentRevision, PolicyCodes.CONFLICT, "conflict", ids);
        }
        if (!denies.isEmpty()) {
            String reason = directionDenied ? "directionDenied" : (blacklisted ? "blacklisted" : "listNone");
            return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE, reason, java.util.Set.of());
        }
        if (!grants.isEmpty()) {
            return PolicyVerdict.allow(currentRevision, "allowed");
        }
        if (hasWhitelist(rules, dimension, targetKind)) {
            return PolicyVerdict.deny(currentRevision, PolicyCodes.DENIED_BY_SCOPE,
                    "whitelistMiss", java.util.Set.of());
        }
        return PolicyVerdict.allow(currentRevision, "defaultUnrestricted");
    }

    public PolicyVerdict evaluate(PolicySnapshot snapshot, int dimension, TargetMask targetKind,
            String targetKey, GridPos pos, Action action, long revision, boolean worldLoaded) {
        return evaluate(snapshot, dimension, targetKind, targetKey, pos, action, revision, worldLoaded, true);
    }

    private static StorageRule dedicatedStorage(PolicyRules rules, int dimension, String targetKey) {
        StorageRule wildcard = null;
        for (StorageRule rule : rules.storageRules()) {
            if (rule.dimension() != dimension) continue;
            if (rule.storageKey().equals(targetKey)) return rule;
            if ("*".equals(rule.storageKey())) wildcard = rule;
        }
        return wildcard;
    }

    private static MachineRule dedicatedMachine(PolicyRules rules, int dimension, String targetKey) {
        MachineRule wildcard = null;
        for (MachineRule rule : rules.machineRules()) {
            if (rule.dimension() != dimension) continue;
            if (rule.machineKey().equals(targetKey)) return rule;
            if ("*".equals(rule.machineKey())) wildcard = rule;
        }
        return wildcard;
    }

    private static boolean deniesDirection(AccessMode access, Action action) {
        return switch (action) {
            case FETCH -> !access.permitsFetch();
            case DEPOSIT -> !access.permitsDeposit();
            case CONFIGURE -> access != AccessMode.FULL;
            case PLACE, BREAK -> false;
        };
    }

    private static boolean hasWhitelist(PolicyRules rules, int dimension, TargetMask targetKind) {
        if (targetKind == TargetMask.STORAGE) {
            for (StorageRule rule : rules.storageRules()) {
                if (rule.dimension() == dimension && rule.listMode() == ListMode.WHITELIST) return true;
            }
        } else if (targetKind == TargetMask.MACHINE) {
            for (MachineRule rule : rules.machineRules()) {
                if (rule.dimension() == dimension && rule.listMode() == ListMode.WHITELIST) return true;
            }
        }
        for (PolicyRegion region : rules.regions()) {
            if (region.enabled() && region.dimension() == dimension
                    && region.kind() == RegionKind.AREA_LIST && region.listMode() == ListMode.WHITELIST
                    && region.targetMask().covers(targetKind)) {
                return true;
            }
        }
        return false;
    }
}
