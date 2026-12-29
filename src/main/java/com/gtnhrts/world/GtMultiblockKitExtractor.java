package com.gtnhrts.world;

import com.gtnewhorizon.structurelib.structure.IStructureElement;
import com.gtnewhorizon.structurelib.structure.IStructureElementChain;
import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.MultiblockKitSpec;
import com.gtnhrts.production.recipe.MultiblockKitSpec.CasingSlot;
import com.gtnhrts.production.recipe.MultiblockKitSpec.Limit;
import com.gtnhrts.production.recipe.MultiblockKitSpec.Part;
import gregtech.api.GregTechAPI;
import gregtech.api.enums.HatchElement;
import gregtech.api.enums.Materials;
import gregtech.api.interfaces.IHatchElement;
import gregtech.api.metatileentity.implementations.MTEEnhancedMultiBlockBase;
import gregtech.api.metatileentity.implementations.MTEHatch;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import gregtech.api.metatileentity.implementations.MTETooltipMultiBlockBase;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusInput;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchSteamBusOutput;
import gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.base.MTEHatchCustomFluidBase;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Client thread only. Project StructureLib's placement descriptions without constructing, checking,
 * spawning hints, supplying a world/player, or invoking any hatch adder on the registered prototype.
 */
public final class GtMultiblockKitExtractor {
    private static final Map<ItemKey, MultiblockKitSpec> CACHE = new HashMap<>();
    private static final Map<Object, List<ItemKey>> HATCHES = new HashMap<>();
    private static final String STEAM = "steam";
    private static final Pattern RANGE = Pattern.compile("(\\d+)\\s*(?:[-–~～]\\s*\\d+|\\+)");

    private GtMultiblockKitExtractor() {}

    public static MultiblockKitSpec find(ItemKey key) {
        if (key == null || !"gregtech:gt.blockmachines".equals(key.registryId)) return null;
        if (CACHE.containsKey(key)) return CACHE.get(key);
        MultiblockKitSpec spec = null;
        try {
            var machines = GregTechAPI.METATILEENTITIES;
            if (key.meta >= 0 && key.meta < machines.length && machines[key.meta] instanceof MTEMultiBlockBase multi) {
                // Some add-ons expose the same public accessor on their own base class.
                Object definition = multi instanceof MTEEnhancedMultiBlockBase<?> enhanced
                        ? enhanced.getStructureDefinition() : multi.getClass().getMethod("getStructureDefinition").invoke(multi);
                if (definition instanceof StructureDefinition<?> def) spec = new Projection(key, multi).read(def);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // An optional add-on may require a placed tile or a different StructureLib API.
        }
        CACHE.put(key, spec);
        return spec;
    }

    private record Slot(List<ItemKey> blocks, Set<String> roles) {}

    record Symbol(IStructureElement<?> element, int count) {}

    static Map<Character, Symbol> symbols(StructureDefinition<?> def, String name) {
        var shape = def.getShapes().get(name);
        var elements = def.getStructureFor(name);
        if (shape.length() != elements.length) throw new IllegalArgumentException();
        var symbols = new LinkedHashMap<Character, Symbol>();
        for (int i = 0; i < elements.length; i++) {
            char c = shape.charAt(i);
            if (elements[i].isNavigating() || c == '~' || c == '-' || c == ' ') continue;
            var previous = symbols.get(c);
            symbols.put(c, new Symbol(elements[i], previous == null ? 1 : previous.count + 1));
        }
        return symbols;
    }

    private static final class Projection {
        final ItemKey controller;
        final MTEMultiBlockBase machine;
        final Map<String, IHatchElement<?>> roles = new LinkedHashMap<>();
        final Map<Slot, Integer> slots = new LinkedHashMap<>();
        boolean approximate;
        boolean tower;

        Projection(ItemKey key, MTEMultiBlockBase machine) {
            this.controller = key;
            this.machine = machine;
            register(HatchElement.values());
            // GT++ steam roles are protected nested enums. Read public enum values, never invoke adders.
            for (Class<?> type = machine.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    for (var nested : type.getDeclaredClasses()) {
                        if (nested.isEnum() && IHatchElement.class.isAssignableFrom(nested))
                            register((IHatchElement<?>[]) nested.getEnumConstants());
                    }
                } catch (RuntimeException | LinkageError ignored) { approximate = true; }
            }
        }

        void register(IHatchElement<?>[] elements) {
            for (var element : elements) roles.putIfAbsent(element.getDescriptionLangKey(), element);
        }

        MultiblockKitSpec read(StructureDefinition<?> def) {
            var shapes = def.getShapes();
            var rules = GtStructurePorts.rules(controller.meta, machine.getClass().getSimpleName(), def);
            approximate |= shapes.size() > 1;
            tower = shapes.keySet().containsAll(List.of("base", "layerHint", "topHint"));
            if (tower) {
                // Shortest constructable tower, one output per floor. "layer" is the check-only alternative.
                for (var name : List.of("base", "layerHint", "topHint")) {
                    var mask = rules.stream().filter(rule -> rule.piece().equals(name.equals("base") ? name : "layer"))
                            .findFirst().map(GtStructurePorts.Rule::roles).orElse(Map.of());
                    piece(def, name, mask);
                }
            } else if (!rules.isEmpty()) {
                String first = rules.stream().map(GtStructurePorts.Rule::variant).filter(v -> !v.equals("*"))
                        .findFirst().orElse("*");
                for (var rule : rules) if (rule.variant().equals("*") || first.equals(rule.variant()))
                    piece(def, rule.piece(), rule.roles());
            } else if (shapes.size() == 1) piece(def, shapes.keySet().iterator().next(), Map.of());
            else if (shapes.containsKey("main")) piece(def, "main", Map.of());
            else return null;
            return assemble();
        }

        void piece(StructureDefinition<?> def, String name, Map<Character, String> masks) {
            symbols(def, name).forEach((c, symbol) -> {
                var accepted = new LinkedHashSet<String>();
                for (char mask : masks.getOrDefault(c, "").toCharArray()) {
                    if (mask == 'S') accepted.add(STEAM);
                    else if (mask == 'I' || mask == 'O') {
                        String steam = mask == 'I' ? "hatch.input_bus.tier.steam" : "hatch.output_bus.tier.steam";
                        if (roles.containsKey(steam)) accepted.add(steam);
                    } else {
                        IHatchElement<?> role = switch (mask) {
                            case 'i' -> HatchElement.InputBus;
                            case 'o' -> HatchElement.OutputBus;
                            case 'f' -> HatchElement.InputHatch;
                            case 'g' -> HatchElement.OutputHatch;
                            case 'e' -> HatchElement.Energy;
                            case 'm' -> HatchElement.Maintenance;
                            default -> null;
                        };
                        if (role != null) accepted.add(role.getDescriptionLangKey());
                    }
                }
                var blocks = new LinkedHashSet<ItemKey>();
                describe(symbol.element, blocks, accepted);
                if (blocks.isEmpty() && accepted.isEmpty()) approximate = true;
                else slots.merge(new Slot(List.copyOf(blocks), accepted), symbol.count, Integer::sum);
            });
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        void describe(IStructureElement element, Set<ItemKey> blocks, Set<String> accepted) {
            if (element instanceof IStructureElementChain<?> chain) {
                for (var child : chain.fallbacks()) describe(child, blocks, accepted);
                return;
            }
            try {
                List<String> descriptions = element.getDescription(machine);
                if (descriptions != null)
                    for (var key : descriptions) if (roles.containsKey(key)) accepted.add(key);
            } catch (RuntimeException | LinkageError ignored) { /* still try the block fallback */ }
            try {
                ItemStack trigger = machine.getStackForm(1).copy();
                for (int tier = 1; tier <= 64; tier++) {
                    trigger.stackSize = tier;
                    var place = element.getBlocksToPlace(machine, null, 0, 0, 0, trigger, null);
                    if (place == null || place.getStacks() == null) break;
                    int previous = blocks.size();
                    for (var stack : place.getStacks()) {
                        if (stack == null || stack.getItem() == null) continue;
                        var key = ItemKeyAdapter.fromStack(stack.copy());
                        if (key != null && !key.equals(controller)) blocks.add(key);
                        if (blocks.size() >= 128) return;
                    }
                    if (blocks.size() == previous) break;
                }
            } catch (RuntimeException | LinkageError ignored) { /* preserve resolved tiers */ }
        }

        List<ItemKey> variants(String role) {
            try {
                return HATCHES.computeIfAbsent(role.equals(STEAM) ? STEAM : roles.get(role), key -> scan(role));
            } catch (RuntimeException | LinkageError ignored) {
                approximate = true;
                return List.of();
            }
        }

        List<ItemKey> scan(String role) {
            var hatches = new ArrayList<MTEHatch>();
            for (var tile : GregTechAPI.METATILEENTITIES) {
                if (!(tile instanceof MTEHatch hatch)) continue;
                if (role.equals(STEAM)) {
                    if (hatch instanceof MTEHatchCustomFluidBase fluid && fluid.mLockedFluid == Materials.Steam.mGas)
                        hatches.add(hatch);
                    continue;
                }
                var type = roles.get(role);
                if (type instanceof HatchElement && (hatch instanceof MTEHatchSteamBusInput
                        || hatch instanceof MTEHatchSteamBusOutput)) continue;
                if (type.matchesHatch(hatch) && type.mteBlacklist().stream().noneMatch(c -> c.isInstance(hatch)))
                    hatches.add(hatch);
            }
            // Prefer a plain GT hatch over special-purpose subclasses of the same voltage.
            hatches.sort(Comparator.comparingInt((MTEHatch h) -> role.equals(STEAM)
                    || roles.get(role).mteClasses().contains(h.getClass()) ? 0 : 1).thenComparingInt(h -> h.mTier));
            var result = new LinkedHashSet<ItemKey>();
            for (var hatch : hatches) {
                try {
                    var item = ItemKeyAdapter.fromStack(hatch.getStackForm(1));
                    if (item != null) result.add(item);
                } catch (RuntimeException | LinkageError ignored) { /* broken optional variant */ }
            }
            return List.copyOf(result);
        }

        MultiblockKitSpec assemble() {
            var parts = new ArrayList<Part>();
            var shellCounts = new LinkedHashMap<ItemKey, Integer>();
            slots.forEach((slot, n) -> {
                if (!slot.roles.isEmpty()) for (var key : slot.blocks) shellCounts.merge(key, n, Integer::sum);
            });
            var shell = shellCounts.entrySet().stream().max(Map.Entry.comparingByValue())
                    .map(Map.Entry::getKey).orElse(null);
            // A tier available at every shell position is an alternative casing, not an extra insert.
            var shellVariants = new LinkedHashSet<ItemKey>();
            if (shell != null) {
                shellVariants.add(shell);
                slots.keySet().stream().filter(slot -> slot.blocks.contains(shell)).findFirst()
                        .ifPresent(slot -> shellVariants.addAll(slot.blocks));
                for (var slot : slots.keySet()) if (slot.blocks.contains(shell)) shellVariants.retainAll(slot.blocks);
            }
            var groups = new LinkedHashMap<Set<String>, Integer>();
            int total = 0;
            for (var entry : slots.entrySet()) {
                var slot = entry.getKey();
                int n = entry.getValue();
                if (slot.blocks.isEmpty()) {
                    var variants = slot.roles.stream().flatMap(role -> variants(role).stream()).distinct().toList();
                    if (!variants.isEmpty()) parts.add(Part.fixed("", variants, n));
                    else approximate = true;
                } else if (shell != null && slot.blocks.contains(shell)) {
                    if (slot.blocks.size() > shellVariants.size()) {
                        // One tiered insert among shell alternatives (e.g. the coil around a pipe).
                        var inserts = slot.blocks.stream().filter(item -> !shellVariants.contains(item)).toList();
                        parts.add(Part.fixed("", inserts, 1));
                        n--;
                        approximate = true;
                    }
                    total += n;
                    groups.merge(slot.roles, n, Integer::sum);
                } else {
                    if (!slot.roles.isEmpty()) approximate = true;
                    parts.add(Part.fixed("", slot.blocks, n));
                }
            }
            if (shell == null) return parts.isEmpty() ? null
                    : new MultiblockKitSpec(controller, null, parts, List.of(), approximate);
            int minimum = minimum(machine, shell);
            if (minimum < 0 || minimum > total) {
                approximate = true;
                minimum = Math.max(0, total - groups.keySet().stream().flatMap(Set::stream).distinct().toList().size());
            }
            var limits = new ArrayList<Limit>();
            var keys = new LinkedHashSet<String>();
            for (var group : groups.keySet()) keys.addAll(group);
            var restricted = new LinkedHashMap<Set<String>, Integer>();
            for (var group : groups.entrySet()) {
                var elsewhere = new LinkedHashSet<>(keys);
                elsewhere.removeAll(group.getKey());
                if (!elsewhere.isEmpty()) restricted.put(elsewhere, total - group.getValue());
            }
            restricted.forEach((set, n) -> limits.add(new Limit(set, n)));
            int left = total - minimum;
            for (var role : keys) {
                var variants = variants(role);
                if (variants.isEmpty()) {
                    approximate = true;
                    continue;
                }
                int capacity = groups.entrySet().stream().filter(g -> g.getKey().contains(role))
                        .mapToInt(Map.Entry::getValue).sum();
                boolean single = role.equals(STEAM) || role.equals(HatchElement.Maintenance.getDescriptionLangKey());
                int max = single ? Math.min(1, capacity) : capacity;
                int desired = tower && role.equals(HatchElement.OutputHatch.getDescriptionLangKey()) ? 2 : 1;
                int count = Math.min(left, Math.min(desired, max));
                for (var limit : limits) {
                    if (!limit.roles().contains(role)) continue;
                    int occupied = parts.stream().filter(p -> p.consumesCasing() && limit.roles().contains(p.role()))
                            .mapToInt(Part::count).sum();
                    count = Math.min(count, Math.max(0, limit.slots() - occupied));
                }
                if (count < desired) approximate = true;
                parts.add(new Part(role, variants, count, single ? count : 0, max, true));
                left -= count;
            }
            return new MultiblockKitSpec(controller, new CasingSlot(shell, total, minimum,
                    List.copyOf(shellVariants)), parts, limits, approximate);
        }
    }

    static int minimum(MTEMultiBlockBase machine, ItemKey shell) {
        try {
            return machine instanceof MTETooltipMultiBlockBase tooltip
                    ? minimum(tooltip.getSecondaryDescription(), shell.displayName) : -1;
        } catch (RuntimeException | LinkageError ignored) { return -1; }
    }

    static int minimum(String[] lines, String name) {
        int fallback = -1, ranges = 0;
        for (var line : lines) {
            if (line == null) continue;
            String plain = line.replaceAll("§.", "");
            var range = RANGE.matcher(plain);
            if (!range.find()) continue;
            int bound = Integer.parseInt(range.group(1));
            if (plain.contains(name.replaceAll("§.", ""))) return bound;
            if (range.group().endsWith("+")) continue; // e.g. "1+ Energy Hatch"
            fallback = bound;
            ranges++;
        }
        return ranges == 1 ? fallback : -1;
    }
}
