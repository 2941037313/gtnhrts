package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.archcore.structure.StructureTemplate;
import com.gtnhrts.rts.archcore.structure.StructureTemplateRegistry;
import com.gtnhrts.rts.autocore.machine.MachineCatalog;
import com.gtnhrts.rts.autocore.machine.MachineCatalogEntry;
import java.util.*;

/** P054 machineId -> P084 templateId binding. Real GT machineId table is only fixture-aligned here. */
public final class MachineTemplateResolver {
    public record Binding(String machineId, String templateId, StructureTemplate template,
            boolean requiresStructure, MachineCatalogEntry.MaintenanceMode maintenanceMode) { }
    private static final Map<String, String> FALLBACK = Map.of(
            "gt.ebf", "gt.ebf", "gt.vacuum_freezer", "gt.vacuum_freezer",
            "railcraft.coke_oven", "railcraft.coke_oven", "railcraft.blast_furnace", "railcraft.blast_furnace",
            "railcraft.water_tank", "railcraft.water_tank", "tconstruct.smeltery", "tconstruct.smeltery",
            "tinkers.smeltery", "tconstruct.smeltery");
    private final MachineCatalog catalog;
    private final StructureTemplateRegistry registry;
    public MachineTemplateResolver(MachineCatalog catalog) {
        this(catalog, StructureTemplateRegistry.builtin());
    }
    public MachineTemplateResolver(MachineCatalog catalog, StructureTemplateRegistry registry) {
        this.catalog = catalog;
        this.registry = Objects.requireNonNull(registry, "registry");
    }
    public static MachineTemplateResolver builtin() { return new MachineTemplateResolver(null); }
    public Optional<Binding> resolve(String machineId) {
        if (machineId == null || machineId.isBlank()) return Optional.empty();
        Boolean requires = true; MachineCatalogEntry.MaintenanceMode mode = MachineCatalogEntry.MaintenanceMode.REQUIRED;
        if (catalog != null) {
            Optional<MachineCatalogEntry> entry = catalog.byId(machineId);
            if (entry.isEmpty()) return Optional.empty();
            requires = entry.get().requiresStructure();
            mode = entry.get().maintenanceMode();
            if (!requires) return Optional.empty();
        }
        String templateId = catalog != null ? mappedTemplateId(machineId, requires) : FALLBACK.get(machineId);
        if (templateId == null) return Optional.empty();
        Optional<StructureTemplate> template = registry.byId(templateId);
        if (template.isEmpty()) return Optional.empty();
        return Optional.of(new Binding(machineId, templateId, template.get(), requires, mode));
    }
    private static String mappedTemplateId(String machineId, boolean requires) {
        if (!requires) return null;
        return switch (machineId) {
            case "gt.ebf" -> "gt.ebf";
            case "gt.vacuum_freezer" -> "gt.vacuum_freezer";
            case "railcraft.coke_oven" -> "railcraft.coke_oven";
            case "railcraft.blast_furnace" -> "railcraft.blast_furnace";
            case "railcraft.water_tank" -> "railcraft.water_tank";
            case "tconstruct.smeltery", "tinkers.smeltery" -> "tconstruct.smeltery";
            default -> null;
        };
    }
}
