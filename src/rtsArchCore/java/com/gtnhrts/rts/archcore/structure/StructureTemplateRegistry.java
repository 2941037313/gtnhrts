package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.*;

/** Immutable registry; invalid templates are rejected from the map and reported as structured codes. */
public final class StructureTemplateRegistry {
    private final Map<String, StructureTemplate> byId;
    private final Map<StructureFamily, List<StructureTemplate>> byFamily;
    private final Map<String, String> machineAliases;
    private final List<StructureValidation> rejections;
    public StructureTemplateRegistry(Collection<StructureTemplate> candidates, Map<String, String> machineAliases) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(machineAliases, "machineAliases");
        TreeMap<String, StructureTemplate> accepted = new TreeMap<>();
        List<StructureValidation> rejected = new ArrayList<>();
        for (StructureTemplate template : candidates) {
            if (template == null) { rejected.add(StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "null template")); continue; }
            StructureValidation validation = template.validate();
            if (accepted.containsKey(template.templateId())) {
                rejected.add(StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "duplicate templateId:" + template.templateId()));
            } else if (validation.valid()) accepted.put(template.templateId(), template);
            else rejected.add(validation);
        }
        EnumMap<StructureFamily, List<StructureTemplate>> families = new EnumMap<>(StructureFamily.class);
        for (StructureFamily family : StructureFamily.values()) families.put(family, new ArrayList<>());
        for (StructureTemplate t : accepted.values()) families.get(t.family()).add(t);
        EnumMap<StructureFamily, List<StructureTemplate>> immutableFamilies = new EnumMap<>(StructureFamily.class);
        for (Map.Entry<StructureFamily, List<StructureTemplate>> e : families.entrySet())
            immutableFamilies.put(e.getKey(), List.copyOf(e.getValue()));
        TreeMap<String, String> aliases = new TreeMap<>();
        for (Map.Entry<String, String> e : machineAliases.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && accepted.containsKey(e.getValue()))
                aliases.put(e.getKey(), e.getValue());
        }
        this.byId = Collections.unmodifiableMap(accepted);
        this.byFamily = Collections.unmodifiableMap(immutableFamilies);
        this.machineAliases = Collections.unmodifiableMap(aliases);
        this.rejections = List.copyOf(rejected);
    }
    public static StructureTemplateRegistry builtin() {
        return new StructureTemplateRegistry(BuiltinTemplates.templates(), BuiltinTemplates.machineAliases());
    }
    public List<StructureTemplate> all() { return List.copyOf(byId.values()); }
    public Optional<StructureTemplate> byId(String templateId) { return Optional.ofNullable(byId.get(templateId)); }
    public List<StructureTemplate> byFamily(StructureFamily family) { return byFamily.getOrDefault(family, List.of()); }
    public Optional<StructureTemplate> byMachineId(String machineId) {
        if (machineId == null) return Optional.empty();
        String id = machineAliases.get(machineId);
        return Optional.ofNullable(byId.get(id == null ? machineId : id));
    }
    public List<StructureValidation> rejections() { return rejections; }
    public List<StructureDiagnostics> diagnostics() {
        List<StructureDiagnostics> out = new ArrayList<>();
        for (StructureTemplate template : byId.values()) {
            StructureDiagnostics base = StructureDiagnostics.of(template, template.validate());
            out.add(new StructureDiagnostics(base.templateId(), base.family(), base.roleCounts(), base.codes()));
        }
        return List.copyOf(out);
    }
}
