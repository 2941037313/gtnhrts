package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.machine.MachineSpec;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Single-threaded catalog builder. Conflicting or invalid entries are excluded with diagnostics,
 * and the accepted entries are always ordered by machineId.
 */
public final class MachineCatalogBuilder {

    private static final Comparator<MachineSignature> SIGNATURE_ORDER = Comparator
            .comparing(MachineSignature::blockId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(MachineSignature::stateKey, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(MachineSignature::typeId, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final String catalogId;
    private final long revision;
    private final MachineCatalogLimits limits;
    private final List<MachineCatalogEntry> pending = new ArrayList<>();
    private List<PlanDiagnostic> diagnostics = List.of();

    public MachineCatalogBuilder(String catalogId, long revision, MachineCatalogLimits limits) {
        Objects.requireNonNull(catalogId, "catalogId");
        if (catalogId.isBlank()) {
            throw new IllegalArgumentException("catalogId must not be blank");
        }
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        this.catalogId = catalogId;
        this.revision = revision;
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public MachineCatalogBuilder(String catalogId, long revision) {
        this(catalogId, revision, MachineCatalogLimits.standard());
    }

    public MachineCatalogBuilder add(MachineCatalogEntry entry) {
        pending.add(Objects.requireNonNull(entry, "entry"));
        return this;
    }

    public List<PlanDiagnostic> diagnostics() {
        return diagnostics;
    }

    public MachineCatalog build() {
        List<PlanDiagnostic> found = new ArrayList<>();
        if (catalogId.length() > limits.maxStringChars()) {
            found.add(diagnostic(MachineDiagnostics.INVALID_CATALOG, catalogId, "field", "catalogId"));
            diagnostics = MachineDiagnostics.sorted(found);
            return emptyCatalog();
        }

        List<MachineCatalogEntry> sorted = new ArrayList<>(pending);
        sorted.sort(Comparator.comparing(MachineCatalogEntry::machineId));
        Map<String, List<MachineCatalogEntry>> byId = new LinkedHashMap<>();
        for (MachineCatalogEntry entry : sorted) {
            byId.computeIfAbsent(entry.machineId(), key -> new ArrayList<>()).add(entry);
        }
        List<MachineCatalogEntry> wellFormed = new ArrayList<>();
        for (Map.Entry<String, List<MachineCatalogEntry>> entry : byId.entrySet()) {
            List<MachineCatalogEntry> candidates = entry.getValue();
            if (candidates.size() > 1) {
                found.add(MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE,
                        PlanSeverity.ERROR, MachineDiagnostics.DUPLICATE_MACHINE, entry.getKey(),
                        Map.of("machineId", entry.getKey(), "count", candidates.size())));
                continue;
            }
            MachineCatalogEntry candidate = candidates.get(0);
            String invalidity = invalidity(candidate);
            if (invalidity != null) {
                found.add(diagnostic(MachineDiagnostics.INVALID_MACHINE, candidate.machineId(),
                        "field", invalidity));
                continue;
            }
            wellFormed.add(candidate);
        }

        Map<MachineSignature, TreeSet<String>> signatureOwners = new TreeMap<>(SIGNATURE_ORDER);
        for (MachineCatalogEntry entry : wellFormed) {
            for (MachineSignature signature : entry.signatures()) {
                signatureOwners.computeIfAbsent(signature, key -> new TreeSet<>()).add(entry.machineId());
            }
        }
        Set<String> conflicted = new TreeSet<>();
        for (Map.Entry<MachineSignature, TreeSet<String>> owner : signatureOwners.entrySet()) {
            if (owner.getValue().size() > 1) {
                for (String machineId : owner.getValue()) {
                    conflicted.add(machineId);
                    found.add(MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE,
                            PlanSeverity.ERROR, MachineDiagnostics.SIGNATURE_CONFLICT, machineId,
                            Map.of("signature", signatureText(owner.getKey()))));
                }
            }
        }

        List<MachineCatalogEntry> accepted = new ArrayList<>();
        TreeSet<String> groups = new TreeSet<>();
        for (MachineCatalogEntry entry : wellFormed) {
            if (conflicted.contains(entry.machineId())) {
                continue;
            }
            if (accepted.size() >= limits.maxMachines()) {
                found.add(MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE,
                        PlanSeverity.ERROR, MachineDiagnostics.CATALOG_LIMIT, entry.machineId(),
                        Map.of("limit", limits.maxMachines())));
                continue;
            }
            String group = entry.spec().machineGroup();
            if (!groups.contains(group) && groups.size() >= limits.maxGroups()) {
                found.add(MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE,
                        PlanSeverity.ERROR, MachineDiagnostics.GROUP_LIMIT, entry.machineId(),
                        Map.of("limit", limits.maxGroups())));
                continue;
            }
            accepted.add(entry);
            groups.add(group);
        }
        diagnostics = MachineDiagnostics.sorted(found);
        return new MachineCatalog(catalogId, revision, accepted);
    }

    private String invalidity(MachineCatalogEntry entry) {
        MachineSpec spec = entry.spec();
        if (spec.machineId().length() > limits.maxStringChars()) {
            return "machineId";
        }
        if (spec.machineGroup().length() > limits.maxStringChars()) {
            return "machineGroup";
        }
        if (!MachineTierTable.isValid(spec.maxTier())) {
            return "maxTier";
        }
        if (spec.maxHeatK() < 0 || spec.itemInSlots() < 0 || spec.itemOutSlots() < 0
                || spec.fluidInSlots() < 0 || spec.fluidOutSlots() < 0 || spec.fluidInCapMb() < 0
                || spec.fluidOutCapMb() < 0 || spec.recipeKinds().isEmpty()) {
            return "spec";
        }
        if (!spec.circuitCapable() && entry.circuitRange() != null) {
            return "circuitRange";
        }
        if (!entry.requiresStructure()
                && entry.maintenanceMode() != MachineCatalogEntry.MaintenanceMode.NONE) {
            return "maintenanceMode";
        }
        for (MachineSignature signature : entry.signatures()) {
            if (tooLong(signature.blockId()) || tooLong(signature.stateKey())
                    || tooLong(signature.typeId())) {
                return "signature";
            }
        }
        return null;
    }

    private boolean tooLong(String value) {
        return value != null && value.length() > limits.maxStringChars();
    }

    private PlanDiagnostic diagnostic(String reason, String nodeKey, String key, String value) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.ERROR,
                reason, nodeKey, Map.of(key, value));
    }

    private MachineCatalog emptyCatalog() {
        return new MachineCatalog(catalogId, revision, List.of());
    }

    private static String signatureText(MachineSignature signature) {
        return (signature.blockId() == null ? "*" : signature.blockId()) + "|"
                + (signature.stateKey() == null ? "*" : signature.stateKey()) + "|"
                + (signature.typeId() == null ? "*" : signature.typeId());
    }
}
