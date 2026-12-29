package com.gtnhrts.forge.ui;

import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.recipe.vanilla.McVanillaRecipeScanner;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import com.gtnhrts.rts.ui.page.recipe.RecipeBrowser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Client-thread read-only recipe browser backed by the real step-1 crafting index.
 *
 * <p>Lookup/tree use {@link VanillaCraftingIndex} (the same cached {@code McVanillaRecipeScanner}
 * pipeline the planner uses), never a second direct CraftingManager scan. Preview is delegated to the
 * world-scoped {@link RecipePlanSession} preview path (real stock/stations + PlanService), never to a
 * player-inventory-only scan, a fabricated station or a direct solver call.
 *
 * <p>Constructors: the no-arg constructor keeps the legacy UiModule wiring working with a real
 * lazily loaded index but no preview session (preview then returns an explicit unavailable line);
 * W7 should inject the current session supplier so lookup/tree/preview share the world session; the
 * two-argument constructor is for tests/fixtures.
 */
final class RecipeUiBridge implements RecipeBrowser {
    private static final int MAX_LINES = 64;

    /** Preview data port; a real session or W6 can provide the world-scoped preview result. */
    @FunctionalInterface
    interface PreviewPort {
        Optional<RecipePlanPreview> preview(RecipeId recipeId, int quantity);
    }

    private final Supplier<VanillaCraftingIndex> index;
    private final PreviewPort previews;

    /** Legacy wiring: real index (scanned lazily on first lookup), preview unavailable. */
    RecipeUiBridge() {
        VanillaCraftingIndex own = new VanillaCraftingIndex(new McVanillaRecipeScanner());
        this.index = () -> own;
        this.previews = (recipeId, quantity) -> Optional.empty();
    }

    /** W7 wiring: resolve the current world session at call time for index and preview facts. */
    RecipeUiBridge(Supplier<RecipePlanSession> sessions) {
        this.index = () -> {
            RecipePlanSession session = sessions.get();
            return session == null || session.closed() ? null : session.recipeIndex();
        };
        this.previews = (recipeId, quantity) -> {
            RecipePlanSession session = sessions.get();
            if (session == null || session.closed()) return Optional.empty();
            RecipePlanSession.PreviewOutcome outcome = session.preview(recipeId, quantity);
            return outcome.ok() && outcome.preview() != null ? Optional.of(outcome.preview())
                    : Optional.empty();
        };
    }

    /** Test/fixture wiring with an explicit real index and preview port. */
    RecipeUiBridge(VanillaCraftingIndex index, PreviewPort previews) {
        VanillaCraftingIndex fixed = java.util.Objects.requireNonNull(index, "index");
        this.index = () -> fixed;
        this.previews = java.util.Objects.requireNonNull(previews, "previews");
    }

    private VanillaCraftingIndex index() {
        return index.get();
    }

    @Override
    public void reset() {
        // The cached index belongs to the world session and is refreshed by W7; nothing to clear here.
    }

    @Override
    public Matches lookup(String id) {
        try {
            VanillaCraftingIndex index = index();
            if (index == null || id == null || id.isBlank()) {
                return new Matches(Status.UNAVAILABLE, List.of(), false);
            }
            index.ensureLoaded(0L);
            if (index.catalog().recipes().isEmpty()) {
                return new Matches(Status.UNAVAILABLE, List.of(), false);
            }
            List<Pattern> patterns = new ArrayList<>();
            for (Recipe recipe : index.recipesProducingItem(id)) {
                patterns.add(pattern(index, recipe));
            }
            return new Matches(Status.AVAILABLE, List.copyOf(patterns), false);
        } catch (RuntimeException | LinkageError unavailable) {
            return new Matches(Status.UNAVAILABLE, List.of(), false);
        }
    }

    private static Pattern pattern(VanillaCraftingIndex index, Recipe recipe) {
        return index.layout(recipe.id())
                .map(layout -> new Pattern(recipe, layout.width(), layout.slotToInput()))
                .orElseGet(() -> new Pattern(recipe, 0, List.of()));
    }

    @Override
    public List<Line> tree(Pattern pattern) {
        if (pattern == null) return List.of();
        List<Line> lines = new ArrayList<>();
        expand(pattern, 1, lines, new HashSet<>(), 0, new HashMap<>());
        if (lines.size() >= MAX_LINES) lines.add(new Line(0, "rts.ui.recipe.pattern.limited"));
        return List.copyOf(lines);
    }

    private Optional<Pattern> child(ItemKey key) {
        try {
            VanillaCraftingIndex index = index();
            if (index == null) return Optional.empty();
            List<Recipe> matches = index.recipesProducing(key);
            for (Recipe recipe : matches) {
                if (recipe.outputs().stream().anyMatch(output -> key.equals(output.item()))) {
                    return Optional.of(pattern(index, recipe));
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Unreadable child is simply not expanded; the parent line still renders.
        }
        return Optional.empty();
    }

    // One illustrative route; no inventory assumptions. Exact metadata only for child outputs.
    private void expand(Pattern parent, long batches, List<Line> lines, Set<ItemKey> path, int depth,
            Map<ItemKey, Optional<Pattern>> visited) {
        path.add(target(parent));
        var groups = new LinkedHashMap<com.gtnhrts.rts.api.recipe.Ingredient, Integer>();
        for (var input : parent.recipe().inputs()) groups.merge(input, input.count(), Integer::sum);
        for (var group : groups.entrySet()) {
            if (lines.size() >= MAX_LINES) break;
            var options = group.getKey().anyOfItems();
            if (options.isEmpty()) continue;
            var item = options.get(0);
            long amount = batches * group.getValue();
            String text = RecipeBrowser.itemLabel(item) + " ×" + amount
                    + (options.size() > 1 ? " (+" + (options.size() - 1) + ")" : "");
            if (path.contains(item)) {
                lines.add(new Line(depth, "rts.ui.recipe.pattern.cycle " + text));
                continue;
            }
            if (depth >= 5 || visited.size() >= 12) {
                lines.add(new Line(depth, "… " + text));
                continue;
            }
            lines.add(new Line(depth, text));
            if (item.meta() == 32767) continue;
            var child = visited.computeIfAbsent(item, this::child);
            if (child.isPresent()) {
                int yield = child.get().recipe().outputs().get(0).count();
                expand(child.get(), (amount + yield - 1) / yield, lines, path, depth + 1, visited);
            }
        }
        if (parent.recipe().fuel() != null && lines.size() < MAX_LINES) {
            lines.add(new Line(depth, "rts.ui.recipe.pattern.fuel "
                    + RecipeBrowser.itemLabel(parent.recipe().fuel().anyOfItems().get(0))));
        }
        path.remove(target(parent));
    }

    @Override
    public List<Line> preview(Pattern root) {
        if (root == null) return List.of(new Line(0, "rts.ui.recipe.plan.unavailable"));
        Optional<RecipePlanPreview> result;
        try {
            result = previews.preview(root.recipe().id(), 1);
        } catch (RuntimeException | LinkageError unavailable) {
            result = Optional.empty();
        }
        if (result == null || result.isEmpty()) {
            return List.of(new Line(0, "rts.ui.recipe.plan.unavailable"));
        }
        return project(result.get());
    }

    /** Formats a real stored preview into UI lines; no projection math is performed here. */
    static List<Line> project(RecipePlanPreview preview) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(0, preview.messageKey()));
        if ("none".equals(preview.shortageCompact()) && preview.materials().isEmpty()) {
            return List.copyOf(lines);
        }
        if (!"none".equals(preview.shortageCompact()) && preview.materials().isEmpty()) {
            lines.add(new Line(1, preview.shortageCompact()));
        }
        for (RecipePlanPreview.MaterialLine line : preview.materials()) {
            if (lines.size() >= MAX_LINES) {
                lines.add(new Line(0, "rts.ui.recipe.pattern.limited"));
                break;
            }
            String label = RecipePlanPreview.label(line.resource());
            String text = label + " ×" + line.required() + " / " + line.available()
                    + (line.shortage() ? " !" : "");
            lines.add(new Line(1, text));
        }
        return List.copyOf(lines);
    }

    private static ItemKey target(Pattern pattern) {
        return pattern.recipe().outputs().get(0).item();
    }
}
