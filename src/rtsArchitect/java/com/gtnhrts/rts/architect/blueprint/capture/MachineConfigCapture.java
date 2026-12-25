package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Resolves machine identity/tier/config from the P054 catalog and observed allow-listed config
 * values. Only a unique catalog match supplies machineId and its maxTier validates observed tier;
 * no default machine, tier, mode or config is invented. Unknown/ambiguous catalog or invalid
 * config value drops only that field and records RTS-BLD-014 (field name, never value). Observed
 * safe config values remain when a plain block has no catalog entry.
 */
public final class MachineConfigCapture {

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_./:+-]{1,128}");
    private static final Set<String> MACHINE_HINT_KEYS = Set.of("machineId", "tier", "recipe", "circuit",
            "voltageTier", "parallel", "overclock", "maintenance", "autoInput", "autoOutput", "inputMode",
            "outputMode");
    private static final Set<String> BOOLEAN_KEYS = Set.of("enabled", "autoInput", "autoOutput");
    private static final Set<String> STRING_KEYS = Set.of("recipe", "mode", "inputMode", "outputMode",
            "maintenance");

    public record Result(Map<String, String> config, boolean machineLike, boolean matched,
            boolean requiresStructure) {

        public Result {
            Objects.requireNonNull(config, "config");
            config = Collections.unmodifiableMap(new TreeMap<>(config));
        }
    }

    private MachineConfigCapture() {
    }

    /**
     * @param filteredConfig allow-listed config part from {@link CapturePrivacyFilter}
     */
    public static Result capture(String blockId, String stateKey, BlockEntityCapture.BlockObservation observation,
            Map<String, String> filteredConfig, MachineCatalogLookup lookup, GridPos local,
            CaptureIssueCollector collector) {
        Objects.requireNonNull(blockId, "blockId");
        Objects.requireNonNull(stateKey, "stateKey");
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(filteredConfig, "filteredConfig");
        Objects.requireNonNull(lookup, "lookup");
        Objects.requireNonNull(collector, "collector");
        TreeMap<String, String> config = new TreeMap<>(filteredConfig);
        boolean hinted = false;
        for (String key : observation.rawFields().keySet()) {
            if (MACHINE_HINT_KEYS.contains(key)) {
                hinted = true;
                break;
            }
        }
        boolean machineLike = !observation.typeId().isEmpty() || hinted;
        MachineCatalogLookup.Result found = lookup.lookup(blockId, stateKey, observation.typeId());
        if (found.status() == MachineCatalogLookup.Status.MATCHED) {
            MachineCatalogEntry entry = found.entry().orElseThrow();
            String rawMachineId = config.get("machineId");
            if (rawMachineId != null && !rawMachineId.equals(entry.machineId())) {
                collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local, "field machineId conflict");
            }
            config.put("machineId", entry.machineId());
            int maxTier = entry.spec().maxTier();
            String rawTier = config.get("tier");
            if (rawTier != null) {
                Integer tier = parseInteger(rawTier);
                if (tier == null || tier < 1 || maxTier <= 0 || tier > maxTier) {
                    collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local, "field tier");
                    config.remove("tier");
                } else {
                    config.put("tier", Integer.toString(tier));
                }
            }
            String rawCircuit = config.get("circuit");
            if (rawCircuit != null) {
                Integer circuit = parseInteger(rawCircuit);
                boolean allowed = circuit != null && entry.spec().circuitCapable() && entry.circuitRange() != null
                        && entry.circuitRange().contains(circuit);
                if (!allowed) {
                    collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local, "field circuit");
                    config.remove("circuit");
                } else {
                    config.put("circuit", Integer.toString(circuit));
                }
            }
            validateCommon(config, maxTier, local, collector);
            return new Result(config, true, true, entry.requiresStructure());
        }
        if (found.status() == MachineCatalogLookup.Status.AMBIGUOUS || machineLike) {
            collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local,
                    found.status() == MachineCatalogLookup.Status.AMBIGUOUS
                            ? "machine catalog ambiguous" : "machine catalog unknown");
            // Never trust or invent a machine identity when the catalog cannot identify it.
            config.remove("machineId");
            config.remove("tier");
            validateCommon(config, -1, local, collector);
            return new Result(config, true, false, false);
        }
        validateCommon(config, -1, local, collector);
        return new Result(config, false, false, false);
    }

    private static void validateCommon(TreeMap<String, String> config, int maxTier, GridPos local,
            CaptureIssueCollector collector) {
        List<String> keys = new ArrayList<>(config.keySet());
        for (String key : keys) {
            if (key.equals("machineId") || key.equals("tier")) {
                continue;
            }
            String value = config.get(key);
            boolean keep = true;
            if (BOOLEAN_KEYS.contains(key)) {
                if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
                    config.put(key, value.toLowerCase(java.util.Locale.ROOT));
                } else {
                    keep = false;
                }
            } else if (STRING_KEYS.contains(key)) {
                keep = value != null && TOKEN.matcher(value).matches();
            } else if (key.equals("voltageTier")) {
                Integer number = parseInteger(value);
                keep = number != null && number >= 0 && number <= 1_000_000
                        && (maxTier < 0 || number <= maxTier);
                if (keep) {
                    config.put(key, Integer.toString(number));
                }
            } else if (key.equals("parallel")) {
                Integer number = parseInteger(value);
                keep = number != null && number >= 1 && number <= 1_000_000;
                if (keep) {
                    config.put(key, Integer.toString(number));
                }
            } else if (key.equals("overclock")) {
                Integer number = parseInteger(value);
                keep = number != null && number >= 0 && number <= 1_000_000;
                if (keep) {
                    config.put(key, Integer.toString(number));
                }
            } else if (key.equals("circuit")) {
                Integer number = parseInteger(value);
                keep = number != null && number >= 1 && number <= 24;
                if (keep) {
                    config.put(key, Integer.toString(number));
                }
            } else if (BlueprintKeys.isConfig(key)) {
                keep = false;
            }
            if (!keep) {
                collector.warning(CaptureIssueCollector.CODE_UNREADABLE, local, "field " + safeKey(key));
                config.remove(key);
            }
        }
    }

    private static Integer parseInteger(String raw) {
        if (raw == null || !raw.matches("[+-]?[0-9]{1,9}")) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    private static String safeKey(String key) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(key.length(), 64); i++) {
            char c = key.charAt(i);
            out.append(c < 0x21 || c > 0x7e ? '_' : c);
        }
        return out.toString();
    }
}
