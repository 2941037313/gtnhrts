package com.gtnhrts.rts.autocore.policy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Canonical immutable aggregate; deterministic sorting is part of the persisted encoding. */
public record PolicyRules(
        List<PolicyRegion> regions,
        List<StorageRule> storageRules,
        List<MachineRule> machineRules,
        List<PolicySettings> settings) {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:*/-]{1,128}");

    public PolicyRules {
        regions = copyUniqueRegions(regions);
        storageRules = copyUniqueStorageRules(storageRules);
        machineRules = copyUniqueMachineRules(machineRules);
        settings = copyUniqueSettings(settings);
    }

    public static PolicyRules empty() {
        return new PolicyRules(List.of(), List.of(), List.of(), List.of());
    }

    public static PolicyRules of(List<PolicyRegion> regions, List<StorageRule> storageRules,
            List<MachineRule> machineRules, List<PolicySettings> settings) {
        return new PolicyRules(regions, storageRules, machineRules, settings);
    }

    public PolicyRules withRegions(List<PolicyRegion> replacement) {
        return new PolicyRules(replacement, storageRules, machineRules, settings);
    }

    public PolicyRules withStorageRules(List<StorageRule> replacement) {
        return new PolicyRules(regions, replacement, machineRules, settings);
    }

    public PolicyRules withMachineRules(List<MachineRule> replacement) {
        return new PolicyRules(regions, storageRules, replacement, settings);
    }

    public PolicyRules withSettings(List<PolicySettings> replacement) {
        return new PolicyRules(regions, storageRules, machineRules, replacement);
    }

    public PolicySettings settingsFor(int dimension) {
        for (PolicySettings value : settings) {
            if (value.dimension() == dimension) return value;
        }
        return PolicySettings.defaults(dimension);
    }

    static void requireDimension(int dimension) {
        if (dimension < -128 || dimension > 127) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
    }

    static void requireKey(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
    }

    private static <T> List<T> copyRequired(List<T> source, String name) {
        if (source == null) throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        List<T> copy = new ArrayList<>(source.size());
        for (T item : source) {
            if (item == null) throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
            copy.add(item);
        }
        return copy;
    }

    private static List<PolicyRegion> copyUniqueRegions(List<PolicyRegion> source) {
        List<PolicyRegion> copy = copyRequired(source, "regions");
        Set<String> ids = new LinkedHashSet<>();
        for (PolicyRegion region : copy) {
            if (!ids.add(region.id())) throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
        copy.sort(Comparator.comparing(PolicyRegion::id));
        return List.copyOf(copy);
    }

    private static List<StorageRule> copyUniqueStorageRules(List<StorageRule> source) {
        List<StorageRule> copy = copyRequired(source, "storageRules");
        Set<String> keys = new LinkedHashSet<>();
        for (StorageRule rule : copy) {
            if (!keys.add(rule.dimension() + "|" + rule.storageKey())) {
                throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
            }
        }
        copy.sort(Comparator.comparingInt(StorageRule::dimension).thenComparing(StorageRule::storageKey));
        return List.copyOf(copy);
    }

    private static List<MachineRule> copyUniqueMachineRules(List<MachineRule> source) {
        List<MachineRule> copy = copyRequired(source, "machineRules");
        Set<String> keys = new LinkedHashSet<>();
        for (MachineRule rule : copy) {
            if (!keys.add(rule.dimension() + "|" + rule.machineKey())) {
                throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
            }
        }
        copy.sort(Comparator.comparingInt(MachineRule::dimension).thenComparing(MachineRule::machineKey));
        return List.copyOf(copy);
    }

    private static List<PolicySettings> copyUniqueSettings(List<PolicySettings> source) {
        List<PolicySettings> copy = copyRequired(source, "settings");
        Map<Integer, PolicySettings> byDimension = new LinkedHashMap<>();
        for (PolicySettings value : copy) {
            if (byDimension.put(value.dimension(), value) != null) {
                throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
            }
        }
        copy.sort(Comparator.comparingInt(PolicySettings::dimension));
        return List.copyOf(copy);
    }
}
