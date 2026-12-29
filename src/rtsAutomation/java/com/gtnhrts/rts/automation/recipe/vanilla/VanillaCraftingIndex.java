package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Client-thread cached, real vanilla crafting-table recipe index.
 *
 * <p>It combines the existing {@link VanillaRecipeReader} / {@link McVanillaRecipeScanner} pipeline
 * with a step-1 view that only exposes 3x3-table crafting recipes (shaped and shapeless) plus their
 * exact grid layouts. Smelting/IC2/custom-workbench recipes stay out of the first-step catalog so a
 * crafting preview can never silently route through an excluded machine. {@link #refresh(long)}
 * rescans and advances {@link #revision()}; read accessors use the immutable cached state and never
 * touch the game registry. {@link #ensureLoaded(long)} performs the initial scan lazily.
 */
public final class VanillaCraftingIndex implements Step1RecipeSource {

    public static final String CATALOG_ID = "step1.vanilla.crafting";
    public static final String CRAFTING_TABLE_GROUP = "crafting.table";

    private static final State EMPTY = new State(0L, -1L, false,
            new RecipeCatalog(CATALOG_ID, 0L, List.of(), List.of()),
            CraftingGridLayoutIndex.empty(), Map.of(), Map.of(), Map.of());

    private final VanillaRecipeReader reader;
    private final RecipeModelLimits modelLimits;
    private final VanillaReadLimits readLimits;
    private volatile State state = EMPTY;
    private final Object scanLock = new Object();

    public VanillaCraftingIndex(VanillaRecipeScanner scanner) {
        this(scanner, RecipeModelLimits.standard(), VanillaReadLimits.standard());
    }

    public VanillaCraftingIndex(VanillaRecipeScanner scanner, RecipeModelLimits modelLimits,
            VanillaReadLimits readLimits) {
        this.reader = new VanillaRecipeReader(Objects.requireNonNull(scanner, "scanner"));
        this.modelLimits = Objects.requireNonNull(modelLimits, "modelLimits");
        this.readLimits = Objects.requireNonNull(readLimits, "readLimits");
    }

    /**
     * Rescans the registry and publishes a new immutable index state. Every call advances
     * {@link #revision()} so preview freshness can detect a refreshed catalog; the scan itself stays
     * on the caller's (client) thread.
     */
    public long refresh(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        synchronized (scanLock) {
            long nextRevision = state.revision() + 1L;
            RecipeReadContext context = new RecipeReadContext(CATALOG_ID, nextRevision, tick,
                    modelLimits, readLimits);
            VanillaRecipeReadResult result = reader.readAll(context);
            State next = project(nextRevision, tick, result);
            state = next;
            return nextRevision;
        }
    }

    /** Loads the initial scan once; later registry changes require an explicit {@link #refresh}. */
    public long ensureLoaded(long tick) {
        State current = state;
        if (current.loaded()) return current.revision();
        synchronized (scanLock) {
            current = state;
            if (current.loaded()) return current.revision();
            return refresh(tick);
        }
    }

    public boolean loaded() {
        return state.loaded();
    }

    public long refreshedAtTick() {
        return state.refreshedAtTick();
    }

    /** Full cached step-1 crafting catalog used for planning (crafting-table recipes only). */
    public RecipeCatalog catalog() {
        return state.catalog();
    }

    /** Cached grid layouts for shaped crafting recipes. */
    public CraftingGridLayoutIndex layouts() {
        return state.layouts();
    }

    /** Read-only diagnostics from the latest scan (unreadable/NBT/wildcard/limit evidence). */
    public List<PlanDiagnostic> diagnostics() {
        return state.catalog().diagnostics();
    }

    @Override public long revision() {
        return state.revision();
    }

    @Override public Optional<Recipe> recipe(RecipeId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(state.byId().get(id));
    }

    @Override public List<Recipe> recipesProducing(ResourceKey output) {
        if (output == null) return List.of();
        return state.byOutput().getOrDefault(output, List.of());
    }

    /**
     * All cached crafting recipes that output any metadata variant of the given item id, in
     * deterministic recipe-id order. Used by read-only UI lookup where the caller only knows the
     * registry id of the selected item.
     */
    public List<Recipe> recipesProducingItem(String itemId) {
        if (itemId == null || itemId.isEmpty()) return List.of();
        return state.byItemId().getOrDefault(itemId, List.of());
    }

    @Override public Optional<GridLayout> layout(RecipeId id) {
        if (id == null) return Optional.empty();
        CraftingGridLayout layout = state.layouts().layoutOf(id).orElse(null);
        if (layout == null) return Optional.empty();
        Recipe recipe = state.byId().get(id);
        if (recipe == null) return Optional.empty();
        for (Integer index : layout.slotToInput()) {
            if (index != null && (index < -1 || index >= recipe.inputs().size())) return Optional.empty();
        }
        return Optional.of(new GridLayout(layout.recipeId(), layout.width(), layout.height(),
                layout.slotToInput()));
    }

    private State project(long revision, long tick, VanillaRecipeReadResult result) {
        RecipeCatalog raw = result.catalog();
        List<Recipe> kept = new ArrayList<>();
        for (Recipe recipe : raw.recipes()) {
            if (isCraftingTableRecipe(recipe)) kept.add(recipe);
        }
        kept.sort((left, right) -> left.id().canonical().compareTo(right.id().canonical()));
        RecipeCatalog catalog = new RecipeCatalog(CATALOG_ID, revision, kept,
                craftingDiagnostics(raw.diagnostics()));
        CraftingGridLayoutIndex layouts = new CraftingGridLayoutIndex(
                filterLayouts(result.layouts(), kept));
        LinkedHashMap<RecipeId, Recipe> byId = new LinkedHashMap<>();
        LinkedHashMap<ResourceKey, List<Recipe>> byOutput = new LinkedHashMap<>();
        LinkedHashMap<String, List<Recipe>> byItemId = new LinkedHashMap<>();
        for (Recipe recipe : kept) {
            byId.put(recipe.id(), recipe);
            LinkedHashMap<String, ResourceKey> keys = new LinkedHashMap<>();
            LinkedHashMap<String, ItemKey> itemIds = new LinkedHashMap<>();
            for (com.gtnhrts.rts.api.recipe.OutputSpec output : recipe.outputs()) {
                ResourceKey key = output.item() != null ? output.item() : output.fluid();
                if (key != null) keys.putIfAbsent(key.canonical(), key);
                if (output.item() != null) {
                    itemIds.putIfAbsent(output.item().itemId(), output.item());
                }
            }
            for (ResourceKey key : keys.values()) {
                byOutput.computeIfAbsent(key, ignored -> new ArrayList<>()).add(recipe);
            }
            for (String itemId : itemIds.keySet()) {
                byItemId.computeIfAbsent(itemId, ignored -> new ArrayList<>()).add(recipe);
            }
        }
        LinkedHashMap<ResourceKey, List<Recipe>> frozenOutput = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, List<Recipe>> entry : byOutput.entrySet()) {
            frozenOutput.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        LinkedHashMap<String, List<Recipe>> frozenByItemId = new LinkedHashMap<>();
        for (Map.Entry<String, List<Recipe>> entry : byItemId.entrySet()) {
            frozenByItemId.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new State(revision, tick, true, catalog, layouts, Collections.unmodifiableMap(byId),
                Collections.unmodifiableMap(frozenOutput), Collections.unmodifiableMap(frozenByItemId));
    }

    private static boolean isCraftingTableRecipe(Recipe recipe) {
        return recipe != null
                && recipe.kind() == RecipeKind.CRAFTING
                && CRAFTING_TABLE_GROUP.equals(recipe.machineGroup())
                && VanillaRecipeDiagnostics.VANILLA_CRAFTING.equals(recipe.sourceId());
    }

    /**
     * Keeps diagnostics that describe the crafting provider itself (unreadable/NBT/wildcard slots,
     * invalid grids, scan failure, limits). Smelting/IC2/custom-workbench diagnostics must not
     * poison or block a crafting-only plan.
     */
    private static List<PlanDiagnostic> craftingDiagnostics(List<PlanDiagnostic> diagnostics) {
        List<PlanDiagnostic> out = new ArrayList<>();
        for (PlanDiagnostic diagnostic : diagnostics) {
            String node = diagnostic.nodeKey();
            if (VanillaRecipeDiagnostics.VANILLA_CRAFTING.equals(node) || "vanilla".equals(node)) {
                out.add(diagnostic);
            }
        }
        return List.copyOf(out);
    }

    private static List<CraftingGridLayout> filterLayouts(CraftingGridLayoutIndex layouts,
            List<Recipe> kept) {
        java.util.Set<RecipeId> ids = new java.util.HashSet<>();
        for (Recipe recipe : kept) ids.add(recipe.id());
        List<CraftingGridLayout> out = new ArrayList<>();
        for (CraftingGridLayout layout : layouts.all()) {
            if (ids.contains(layout.recipeId())) out.add(layout);
        }
        return out;
    }

    private record State(long revision, long refreshedAtTick, boolean loaded, RecipeCatalog catalog,
            CraftingGridLayoutIndex layouts, Map<RecipeId, Recipe> byId,
            Map<ResourceKey, List<Recipe>> byOutput, Map<String, List<Recipe>> byItemId) {
    }
}
