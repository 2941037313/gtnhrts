package com.gtnhrts.rts.autocore.policy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure mapper for already-parsed legacy rows. It never opens a legacy file, never edits the source,
 * never enables rules implicitly and reports unknown/unsupported keys as unmapped.
 */
public final class LegacyPolicyMapper {
    private static final String NO_FETCH = "storage_filter.noFetch";
    private static final String NO_DEPOSIT = "storage_filter.noDeposit";

    public LegacyPolicyResult map(int dimension, Map<String, String> legacyRows) {
        PolicyRules.requireDimension(dimension);
        if (legacyRows == null) throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        TreeMap<String, String> rows = new TreeMap<>();
        for (Map.Entry<String, String> entry : legacyRows.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
            }
            rows.put(entry.getKey(), entry.getValue());
        }
        List<PolicyImportIssue> issues = new ArrayList<>();
        boolean defaultNoFetch = false;
        boolean defaultNoDeposit = false;
        if (rows.containsKey(NO_FETCH)) {
            Boolean value = bool(rows.get(NO_FETCH));
            if (value == null) issues.add(PolicyImportIssue.unmapped(NO_FETCH));
            else defaultNoFetch = value;
        }
        if (rows.containsKey(NO_DEPOSIT)) {
            Boolean value = bool(rows.get(NO_DEPOSIT));
            if (value == null) issues.add(PolicyImportIssue.unmapped(NO_DEPOSIT));
            else defaultNoDeposit = value;
        }
        String machineMode = PolicySettings.DEFAULT_LEGACY_MACHINE_MODE;
        if (rows.containsKey("machineMode")) {
            String value = rows.get("machineMode").trim();
            if ("LINKED".equals(value) || "UNLINKED".equals(value)) machineMode = value;
            else issues.add(PolicyImportIssue.unmapped("machineMode"));
        }
        List<PolicyRegion> regions = new ArrayList<>();
        List<StorageRule> storage = new ArrayList<>();
        List<MachineRule> machines = new ArrayList<>();
        AccessMode restricted = AccessMode.FULL;
        if (defaultNoFetch && defaultNoDeposit) restricted = AccessMode.NONE;
        else if (defaultNoFetch) restricted = AccessMode.DEPOSIT_ONLY;
        else if (defaultNoDeposit) restricted = AccessMode.FETCH_ONLY;
        for (Map.Entry<String, String> row : rows.entrySet()) {
            String key = row.getKey();
            String value = row.getValue();
            if (key.equals(NO_FETCH) || key.equals(NO_DEPOSIT) || key.equals("machineMode")) continue;
            try {
                if (key.equals("storage_filter.whitelist")) {
                    List<String> keys = names(value);
                    if (keys == null || keys.isEmpty()) {
                        issues.add(PolicyImportIssue.unmapped(key));
                    } else {
                        for (String storageKey : keys) {
                            storage.add(new StorageRule(storageKey, dimension, ListMode.WHITELIST, restricted));
                        }
                    }
                } else if (key.equals("storage_filter.blacklist") || key.equals("blacklist.storage")) {
                    List<String> keys = names(value);
                    if (keys == null || keys.isEmpty()) {
                        issues.add(PolicyImportIssue.unmapped(key));
                    } else {
                        for (String storageKey : keys) {
                            storage.add(new StorageRule(storageKey, dimension, ListMode.BLACKLIST, AccessMode.FULL));
                        }
                    }
                } else if (key.equals("machine.whitelist") || key.equals("storage_filter.machineWhitelist")) {
                    List<String> keys = names(value);
                    if (keys == null || keys.isEmpty()) issues.add(PolicyImportIssue.unmapped(key));
                    else for (String machineKey : keys) machines.add(new MachineRule(machineKey, dimension, ListMode.WHITELIST));
                } else if (key.equals("machine.blacklist") || key.equals("blacklist.machines")) {
                    List<String> keys = names(value);
                    if (keys == null || keys.isEmpty()) issues.add(PolicyImportIssue.unmapped(key));
                    else for (String machineKey : keys) machines.add(new MachineRule(machineKey, dimension, ListMode.BLACKLIST));
                } else if (key.startsWith("workspace.")) {
                    String id = key.substring("workspace.".length());
                    PolicyBox box = bounds(value);
                    if (box == null) issues.add(PolicyImportIssue.unmapped(key));
                    else {
                        regions.add(new PolicyRegion(id, RegionKind.WORKSPACE, dimension, box,
                                TargetMask.BOTH, ListMode.NONE, true));
                    }
                } else if (key.startsWith("blacklist.area.")) {
                    String id = key.substring("blacklist.area.".length());
                    PolicyBox box = bounds(value);
                    if (box == null) issues.add(PolicyImportIssue.unmapped(key));
                    else {
                        regions.add(new PolicyRegion(id, RegionKind.AREA_LIST, dimension, box,
                                TargetMask.BOTH, ListMode.BLACKLIST, true));
                    }
                } else if (key.startsWith("gtPorts.")) {
                    // Port bindings are owned by P055/P144, not storage policy.
                    issues.add(PolicyImportIssue.unmapped(key));
                } else {
                    issues.add(PolicyImportIssue.unmapped(key));
                }
            } catch (IllegalArgumentException invalid) {
                issues.add(PolicyImportIssue.unmapped(key));
            }
        }
        if (defaultNoFetch || defaultNoDeposit) {
            boolean anyWhitelist = storage.stream().anyMatch(r -> r.listMode() == ListMode.WHITELIST);
            if (!anyWhitelist) {
                storage.add(new StorageRule("*", dimension, ListMode.WHITELIST, restricted));
            }
        }
        List<PolicySettings> settings = new ArrayList<>();
        PolicySettings defaults = PolicySettings.defaults(dimension);
        settings.add(new PolicySettings(dimension, defaults.allowAe2Wireless(),
                defaults.allowLpRequestTable(), machineMode));
        PolicyRules rules;
        try {
            rules = new PolicyRules(regions, storage, machines, settings);
        } catch (IllegalArgumentException invalid) {
            issues.add(PolicyImportIssue.unmapped("legacyPolicy"));
            rules = new PolicyRules(List.of(), List.of(), List.of(), settings);
        }
        issues.sort(java.util.Comparator.comparing(PolicyImportIssue::sourceKey));
        return new LegacyPolicyResult(rules, issues);
    }

    private static Boolean bool(String value) {
        if ("true".equalsIgnoreCase(value.trim())) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(value.trim())) return Boolean.FALSE;
        return null;
    }

    private static List<String> names(String value) {
        if (value.isBlank()) return null;
        TreeSet<String> names = new TreeSet<>();
        for (String part : value.split(",", -1)) {
            String name = part.trim();
            if (name.isEmpty()) return null;
            // Reuse PolicyRules validation without constructing an exception with raw value.
            try {
                PolicyRules.requireKey(name);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
            names.add(name);
        }
        return List.copyOf(names);
    }

    private static PolicyBox bounds(String value) {
        String[] parts = value.trim().split(",", -1);
        if (parts.length != 6) return null;
        try {
            int[] n = new int[6];
            for (int i = 0; i < 6; i++) n[i] = Integer.parseInt(parts[i].trim());
            return new PolicyBox(n[0], n[1], n[2], n[3], n[4], n[5]);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
