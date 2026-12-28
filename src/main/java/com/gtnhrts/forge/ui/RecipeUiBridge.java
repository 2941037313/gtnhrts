package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import com.gtnhrts.rts.automation.recipe.vanilla.*;
import com.gtnhrts.rts.ui.page.recipe.RecipeBrowser;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.inventory.ContainerPlayer;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.*;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

/** Client-thread only. Index static output references in slices, normalize just the selected branches.
 * RegistryNamespaced is not a Map in 1.7.10; use mapped methods, not MCP-name reflection on MC. */
final class RecipeUiBridge implements RecipeBrowser {
    private static final int SLICE = 2048, MAX_ENTRIES = 200_000, MAX_VARIANTS = 32, MAX_LINES = 64;
    private static final RecipeReadContext READ = new RecipeReadContext("ui.crafting", 0, 0,
            RecipeModelLimits.standard(), VanillaReadLimits.standard());
    private record Source(ItemKey output, IRecipe crafting, RawFurnaceEntry furnace) { }
    private final Map<String, List<Source>> outputs = new HashMap<>();
    private final Map<String, Matches> mapped = new LinkedHashMap<>();
    private final Set<String> capped = new HashSet<>();
    private Iterator<IRecipe> crafting;
    private Iterator<Map.Entry<ItemStack, ItemStack>> furnace;
    private List<FuelCandidate> fuel = List.of();
    private int scanned;
    private boolean done, limited;

    @Override public void reset() {
        outputs.clear(); mapped.clear(); capped.clear();
        crafting = null; furnace = null; fuel = List.of();
        scanned = 0; done = limited = false;
    }

    @Override public Matches lookup(String id) {
        try {
            if (!done) advance();
            if (!done) return new Matches(Status.BUILDING, List.of(), false);
            if (outputs.isEmpty()) return new Matches(Status.UNAVAILABLE, List.of(), false);
            return matches(id);
        } catch (RuntimeException | LinkageError unavailable) {
            reset();
            return new Matches(Status.UNAVAILABLE, List.of(), false);
        }
    }

    private void advance() {
        if (crafting == null) {
            crafting = CraftingManager.getInstance().getRecipeList().iterator();
            furnace = FurnaceRecipes.smelting().getSmeltingList().entrySet().iterator();
            // A verified example fuel, not a claim about player stock or a complete list of fuels.
            try {
                var coal = new ItemStack(Items.coal);
                int burn = TileEntityFurnace.getItemBurnTime(coal);
                if (burn >= 200) fuel = List.of(new FuelCandidate(key(coal), burn));
            } catch (RuntimeException | LinkageError ignored) { /* Crafting is independent of smelting. */ }
        }
        for (int n = 0; n < SLICE; n++) {
            if (!crafting.hasNext() && !furnace.hasNext()) { done = true; break; }
            if (++scanned > MAX_ENTRIES) { done = limited = true; break; }
            if (crafting.hasNext()) {
                var recipe = crafting.next();
                if (recipe == null) continue;
                Class<?> type = recipe.getClass();
                // Subclasses can override matches/getCraftingResult (NBT, tools or dynamic outputs).
                if (type != ShapedRecipes.class && type != ShapelessRecipes.class
                        && type != ShapedOreRecipe.class && type != ShapelessOreRecipe.class) continue;
                try {
                    add(new Source(output(recipe.getRecipeOutput()), recipe, null));
                } catch (RuntimeException | LinkageError ignored) { /* Skip unreadable mod entries. */ }
            } else {
                var entry = furnace.next();
                if (fuel.isEmpty()) continue;
                try {
                    var out = output(entry.getValue());
                    add(new Source(out, null, new RawFurnaceEntry(key(entry.getKey()), out, entry.getValue().stackSize)));
                } catch (RuntimeException | LinkageError ignored) { /* Skip unreadable mod entries. */ }
            }
        }
    }

    private void add(Source source) {
        var id = source.output().itemId();
        var list = outputs.computeIfAbsent(id, ignored -> new ArrayList<>());
        if (list.size() < MAX_VARIANTS) list.add(source);
        else capped.add(id);
    }

    private Optional<Pattern> read(Source source) {
        try {
            var pattern = normalize(source.crafting() == null ? null : grid(source.crafting()), source.furnace(), fuel);
            if (pattern != null && target(pattern).equals(source.output())) return Optional.of(pattern);
        } catch (RuntimeException | LinkageError ignored) { /* One bad recipe must not hide the rest. */ }
        return Optional.empty();
    }

    private Matches matches(String id) {
        var cached = mapped.get(id);
        if (cached != null) return cached;
        var variants = new LinkedHashSet<Pattern>();
        for (var source : outputs.getOrDefault(id, List.of())) {
            read(source).ifPresent(variants::add);
        }
        var result = new Matches(Status.AVAILABLE, List.copyOf(variants), limited || capped.contains(id));
        if (mapped.size() >= 128) mapped.remove(mapped.keySet().iterator().next());
        mapped.put(id, result);
        return result;
    }

    // Map separately: different shaped layouts can share the mapper's content id.
    static Pattern normalize(RawCraftingEntry grid, RawFurnaceEntry furnace, List<FuelCandidate> fuel) {
        var snapshot = new VanillaRecipeSnapshot(0, grid == null ? List.of() : List.of(grid), List.of(),
                furnace == null ? List.of() : List.of(furnace), fuel, List.of(), List.of());
        var result = VanillaRecipeMapper.map(READ, snapshot);
        if (result.catalog().recipes().isEmpty()) return null;
        var recipe = result.catalog().recipes().get(0);
        return result.layouts().layoutOf(recipe.id()).map(l -> new Pattern(recipe, l.width(), l.slotToInput()))
                .orElseGet(() -> new Pattern(recipe, 0, List.of()));
    }

    private static ItemKey key(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.hasTagCompound()) throw new IllegalArgumentException();
        return new ItemKey(Item.itemRegistry.getNameForObject(stack.getItem()), stack.getItemDamage(), "");
    }

    private static ItemKey output(ItemStack stack) {
        var id = key(stack);
        if (stack.stackSize <= 0 || id.meta() == OreDictionary.WILDCARD_VALUE) throw new IllegalArgumentException();
        return id;
    }

    private static RawCraftingEntry grid(IRecipe recipe) {
        int width = 0, height = 0;
        List<?> cells;
        if (recipe instanceof ShapedRecipes shaped) {
            width = shaped.recipeWidth; height = shaped.recipeHeight;
            cells = Arrays.asList(shaped.recipeItems);
        } else if (recipe instanceof ShapedOreRecipe shaped) {
            // Forge exposes getInput(), but not dimensions, on this version.
            width = dimension(shaped, "width"); height = dimension(shaped, "height");
            cells = Arrays.asList(shaped.getInput());
        } else if (recipe instanceof ShapelessRecipes shapeless) cells = shapeless.recipeItems;
        else cells = ((ShapelessOreRecipe) recipe).getInput();
        if (cells.isEmpty() || cells.size() > 9) throw new IllegalArgumentException();
        var slots = new ArrayList<List<ItemKey>>();
        for (Object cell : cells) {
            if (cell == null && width > 0) slots.add(List.of());
            else if (cell instanceof ItemStack stack) slots.add(List.of(key(stack)));
            else if (cell instanceof List<?> alts && !alts.isEmpty() && alts.size() <= READ.modelLimits().maxAlternatives()) {
                slots.add(alts.stream().map(v -> key((ItemStack) v)).toList());
            } else throw new IllegalArgumentException();
        }
        var out = recipe.getRecipeOutput();
        return new RawCraftingEntry(width == 0 ? RawCraftingEntry.Shape.SHAPELESS : RawCraftingEntry.Shape.SHAPED,
                width, height, slots, output(out), out.stackSize);
    }

    private static int dimension(ShapedOreRecipe recipe, String field) {
        try {
            var f = ShapedOreRecipe.class.getDeclaredField(field);
            f.setAccessible(true);
            int value = f.getInt(recipe);
            if (value < 1 || value > 3) throw new IllegalArgumentException();
            return value;
        } catch (ReflectiveOperationException unavailable) { throw new IllegalArgumentException(unavailable); }
    }

    private static ItemKey target(Pattern p) { return p.recipe().outputs().get(0).item(); }

    @Override public List<Line> tree(Pattern pattern) {
        var lines = new ArrayList<Line>();
        expand(pattern, 1, lines, new HashSet<>(), 0, new HashMap<>());
        if (lines.size() >= MAX_LINES) lines.add(new Line(0, "rts.ui.recipe.pattern.limited"));
        return List.copyOf(lines);
    }

    // No more than two candidate conversions per branch; don't eagerly normalize 32 variants for each leaf.
    private Optional<Pattern> child(ItemKey key) {
        var cached = mapped.get(key.itemId());
        if (cached != null) return cached.patterns().stream().filter(p -> target(p).equals(key)).findFirst();
        return outputs.getOrDefault(key.itemId(), List.of()).stream().filter(s -> s.output().equals(key))
                .limit(2).map(this::read).flatMap(Optional::stream).findFirst();
    }

    // One illustrative route; no inventory assumptions. Exact metadata only for child outputs.
    private void expand(Pattern parent, long batches, List<Line> lines, Set<ItemKey> path, int depth,
            Map<ItemKey, Optional<Pattern>> visited) {
        path.add(target(parent));
        var groups = new LinkedHashMap<Ingredient, Integer>();
        for (var input : parent.recipe().inputs()) groups.merge(input, input.count(), Integer::sum);
        for (var group : groups.entrySet()) {
            if (lines.size() >= MAX_LINES) break;
            var options = group.getKey().anyOfItems();
            var item = options.get(0);
            long amount = batches * group.getValue();
            String text = RecipeBrowser.itemLabel(item) + " ×" + amount + (options.size() > 1 ? " (+" + (options.size()-1) + ")" : "");
            if (path.contains(item)) { lines.add(new Line(depth, "rts.ui.recipe.pattern.cycle " + text)); continue; }
            if (depth >= 5 || visited.size() >= 12) { lines.add(new Line(depth, "… " + text)); continue; }
            lines.add(new Line(depth, text));
            if (item.meta() == OreDictionary.WILDCARD_VALUE) continue;
            var child = visited.computeIfAbsent(item, this::child);
            if (child.isPresent()) {
                int yield = child.get().recipe().outputs().get(0).count();
                expand(child.get(), (amount + yield - 1) / yield, lines, path, depth + 1, visited);
            }
        }
        if (parent.recipe().fuel() != null && lines.size() < MAX_LINES) lines.add(new Line(depth,
                "rts.ui.recipe.pattern.fuel " + RecipeBrowser.itemLabel(parent.recipe().fuel().anyOfItems().get(0))));
        path.remove(target(parent));
    }

    @Override public List<Line> preview(Pattern root) {
        var player = Minecraft.getMinecraft().thePlayer;
        if (player == null || player.worldObj == null) return List.of(new Line(0, "rts.ui.recipe.plan.unavailable"));
        int side = player.openContainer instanceof ContainerWorkbench bench && bench.craftMatrix.getSizeInventory() == 9 ? 3
                : player.inventoryContainer instanceof ContainerPlayer bag && bag.craftMatrix.getSizeInventory() == 4 ? 2 : 0;
        var stock = new LinkedHashMap<ResourceKey, Integer>();
        for (var stack : player.inventory.mainInventory) {
            if (stack == null || stack.stackSize <= 0 || stack.hasTagCompound()) continue;
            stock.merge(key(stack), stack.stackSize, Math::addExact);
        }
        var pos = new WorldPos(player.dimension, new BlockPos((int) Math.floor(player.posX),
                (int) Math.floor(player.posY), (int) Math.floor(player.posZ)));
        return project(root, stock, side, pos, Math.max(0, player.worldObj.getTotalWorldTime()));
    }

    // Deliberately constrain this check to a single batch on an observed, open grid. No fake
    // workstation, warehouse, fuel inventory or command token. This result never enters a queue.
    static List<Line> project(Pattern root, Map<ResourceKey, Integer> inventory, int side, WorldPos pos, long tick) {
        var recipe = root.recipe();
        if (recipe.kind() != RecipeKind.CRAFTING || side < 2 || root.width() > side || root.slots().size() > side * root.width()
                || recipe.inputs().size() > side * side) return List.of(new Line(0, "rts.ui.recipe.plan.grid"));
        if (recipe.inputs().stream().flatMap(i -> i.anyOfItems().stream()).anyMatch(i -> i.meta() == 32767))
            return List.of(new Line(0, "rts.ui.recipe.plan.wildcard"));
        var stock = new LinkedHashMap<>(inventory);
        stock.remove(target(root)); // Preview one additional craft, not satisfaction from existing products.
        var observation = new Observation(tick, tick, "ui.player.grid", Confidence.OBSERVED);
        var group = recipe.machineGroup();
        int slots = side * side;
        var spec = new MachineSpec("player.grid", group, Set.of(RecipeKind.CRAFTING), 0, 0, false, false, slots, 1, 0, 0, 0, 0);
        var capability = new MachineCapability(0, 0, false, Set.of(), slots, 1, 0, 0, 0, true, Set.of(group), Evidence.CONFIRMED);
        var grid = new Station(new StationId("player.grid"), pos, spec, capability, TriState.YES, TriState.YES, false, Set.of(), observation);
        var policy = new PlanPolicy(PlanMode.PROJECTION, Map.of(target(root), recipe.id()), false, false, false, List.of(CostTerm.RECIPE_ID), "v1");
        var request = new PlanRequest(new PlanId("ui.preview"), 0, tick, new Goal(target(root), recipe.outputs().get(0).count()),
                stock, observation, new RecipeCatalog("ui.grid", tick, List.of(recipe), List.of()), List.of(grid),
                new PortTopology("ui.grid", tick, List.of(), Map.of(), List.of(), observation), policy, new PlanBudget(3, 96, 50, 1, 4, 64));
        var draft = new PlanCoreSolver().solve(request);
        if (!draft.ready() || draft.stages().size() != 1) return List.of(new Line(0, draft.outcome() == SearchOutcome.EXHAUSTED
                ? "rts.ui.recipe.plan.noRoute" : "rts.ui.recipe.plan.unavailable"));
        var result = new ArrayList<Line>();
        result.add(new Line(0, "rts.ui.recipe.plan.materials " + side + "×" + side + " · " + tick));
        draft.baseResourcesUsed().forEach((k, v) -> result.add(new Line(1,
                RecipeBrowser.itemLabel((ItemKey) k) + " ×" + v + " / " + stock.getOrDefault(k, 0))));
        return List.copyOf(result);
    }
}
