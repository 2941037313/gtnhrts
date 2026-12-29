package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.automation.recipe.vanilla.CraftingGridLayout;
import com.gtnhrts.rts.automation.recipe.vanilla.FuelCandidate;
import com.gtnhrts.rts.automation.recipe.vanilla.RawCraftingEntry;
import com.gtnhrts.rts.automation.recipe.vanilla.RawFurnaceEntry;
import com.gtnhrts.rts.automation.recipe.vanilla.RecipeReadContext;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaCraftingIndex;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaReadLimits;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaRecipeMapper;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaRecipeSnapshot;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanFingerprint;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.page.recipe.RecipeBrowser;
import com.gtnhrts.rts.ui.page.recipe.RecipePage;
import com.gtnhrts.rts.ui.page.recipe.RecipeSearchView;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * W4/W6 boundary test: the bridge reads recipes from the real mapper-backed index and preview lines
 * only from a real {@link RecipePlanPreview}; the legacy player-only/fake-station solver path is gone.
 */
final class RecipeUiBridgeTest {
    private static final ItemKey PLANK = new ItemKey("minecraft:planks", 2, "");
    private static final ItemKey PLANK_BIRCH = new ItemKey("minecraft:planks", 1, "");
    private static final ItemKey STICK = new ItemKey("minecraft:stick", 0, "");
    private static final ItemKey FURNACE = new ItemKey("minecraft:furnace", 0, "");
    private static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    private static final RecipeReadContext READ = new RecipeReadContext("ui.test", 0, 0,
            RecipeModelLimits.standard(), VanillaReadLimits.standard());

    private static VanillaCraftingIndex sticksIndex() {
        RawCraftingEntry planks2 = sticks(PLANK);
        RawCraftingEntry planks1 = sticks(PLANK_BIRCH);
        VanillaCraftingIndex index = new VanillaCraftingIndex(ctx -> new VanillaRecipeSnapshot(0L,
                List.of(planks2, planks1), List.of(), List.of(), List.of(), List.of(), List.of()));
        index.ensureLoaded(0L);
        return index;
    }

    private static RawCraftingEntry sticks(ItemKey input) {
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 1, 2,
                List.of(List.of(input), List.of(input)), STICK, 4);
    }

    private static RawCraftingEntry furnace() {
        List<List<ItemKey>> slots = List.of(
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE),
                List.of(COBBLE), List.of(), List.of(COBBLE),
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE));
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3, slots, FURNACE, 1);
    }

    private static RecipeBrowser.Pattern patternOf(RawCraftingEntry raw, RawFurnaceEntry furnace,
            List<FuelCandidate> fuel) {
        VanillaRecipeSnapshot snapshot = new VanillaRecipeSnapshot(0L,
                raw == null ? List.of() : List.of(raw), List.of(),
                furnace == null ? List.of() : List.of(furnace), fuel, List.of(), List.of());
        var result = VanillaRecipeMapper.map(READ, snapshot);
        Recipe recipe = result.catalog().recipes().get(0);
        Optional<CraftingGridLayout> layout = result.layouts().layoutOf(recipe.id());
        return new RecipeBrowser.Pattern(recipe, layout.map(CraftingGridLayout::width).orElse(0),
                layout.map(CraftingGridLayout::slotToInput).orElse(List.of()));
    }

    private static RecipeBrowser.Pattern patternFor(VanillaCraftingIndex index, ItemKey material) {
        for (Recipe recipe : index.recipesProducingItem(STICK.itemId())) {
            if (recipe.inputs().get(0).anyOfItems().contains(material)) {
                var layout = index.layout(recipe.id()).orElseThrow();
                return new RecipeBrowser.Pattern(recipe, layout.width(), layout.slotToInput());
            }
        }
        throw new AssertionError("no fixture recipe for " + material);
    }

    private static RecipePlanPreview preview(ItemKey material, int required, int available,
            boolean shortage) {
        List<RecipePlanPreview.MaterialLine> materials = List.of(new RecipePlanPreview.MaterialLine(
                material, required, available, shortage, shortage ? "MISSING_RESOURCE" : ""));
        String shortageText = RecipePlanPreview.compactShortage(materials);
        RecipeId id = RecipeId.parse("vanilla:crafting/shaped/1x2/0123456789abcdef");
        return new RecipePlanPreview(new PlanId("plan-test"), id, STICK, 4, 1, 4, PlanStatus.READY,
                !shortage, !shortage, false,
                shortage ? "material_shortage" : "ready",
                shortage ? "RTS-PLAN-007" : "",
                shortage ? "rts.automation.step1.plan.preview_not_ready"
                        : "rts.automation.step1.plan.preview_ready",
                1L, 1L, 1L, 84L,
                new RecipePlanFingerprint("world:test", 1L, 1L, true, "s", 1L, "c", "st", "sg"),
                materials, List.of(), "", "", shortage ? shortageText : "none", 1L);
    }

    @Test
    void lookupUsesTheRealIndexAndRejectsUnloadedOrUnknownSources() {
        VanillaCraftingIndex index = sticksIndex();
        RecipeUiBridge bridge = new RecipeUiBridge(index, (id, q) -> Optional.empty());
        RecipeBrowser.Matches matches = bridge.lookup("minecraft:stick");
        assertEquals(RecipeBrowser.Status.AVAILABLE, matches.status());
        assertEquals(2, matches.patterns().size());
        for (RecipeBrowser.Pattern pattern : matches.patterns()) {
            assertEquals(RecipeBrowser.itemLabel(STICK), RecipeBrowser.itemLabel(pattern.recipe().outputs().get(0).item()));
            assertEquals(1, pattern.width());
            assertEquals(List.of(0, 1), pattern.slots());
        }
        RecipeBrowser.Matches none = bridge.lookup("minecraft:not_a_recipe_output");
        assertEquals(RecipeBrowser.Status.AVAILABLE, none.status());
        assertTrue(none.patterns().isEmpty());
        assertEquals(RecipeBrowser.Status.UNAVAILABLE, bridge.lookup(null).status());

        VanillaCraftingIndex empty = new VanillaCraftingIndex(ctx -> new VanillaRecipeSnapshot(0L,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of()));
        assertEquals(RecipeBrowser.Status.UNAVAILABLE,
                new RecipeUiBridge(empty, (id, q) -> Optional.empty()).lookup("minecraft:stick").status());
    }

    @Test
    void previewComesOnlyFromRealPreviewDataAndNeverFromAFakeStation() {
        VanillaCraftingIndex index = sticksIndex();
        RecipeBrowser.Pattern ready = patternFor(index, PLANK);
        RecipeBrowser.Pattern shortPattern = patternFor(index, PLANK_BIRCH);
        RecipeUiBridge bridge = new RecipeUiBridge(index, (id, quantity) -> {
            assertEquals(1, quantity);
            if (id.equals(ready.recipe().id())) return Optional.of(preview(PLANK, 2, 3, false));
            if (id.equals(shortPattern.recipe().id())) return Optional.of(preview(PLANK_BIRCH, 2, 1, true));
            return Optional.empty();
        });
        List<RecipeBrowser.Line> lines = bridge.preview(ready);
        assertEquals("rts.automation.step1.plan.preview_ready", lines.get(0).text());
        assertEquals("minecraft:planks@2 ×2 / 3", lines.get(1).text());
        assertEquals(1, lines.get(1).depth());

        List<RecipeBrowser.Line> shortage = bridge.preview(shortPattern);
        assertEquals("rts.automation.step1.plan.preview_not_ready", shortage.get(0).text());
        assertEquals("minecraft:planks@1 ×2 / 1 !", shortage.get(1).text());

        // No preview port data: explicit unavailable, never fabricated numbers.
        assertEquals("rts.ui.recipe.plan.unavailable",
                new RecipeUiBridge(index, (id, q) -> Optional.empty()).preview(ready).get(0).text());
        assertEquals("rts.ui.recipe.plan.unavailable",
                new RecipeUiBridge().preview(ready).get(0).text(),
                "legacy no-arg bridge must not fake a preview with player-only stock");
    }

    @Test
    void treeShowsFuelAndStopsCyclesWithoutCallingTheGame() {
        RecipeUiBridge bridge = new RecipeUiBridge();
        RecipeBrowser.Pattern furnace = patternOf(null, new RawFurnaceEntry(PLANK, STICK, 1),
                List.of(new FuelCandidate(new ItemKey("minecraft:coal", 0, ""), 1600)));
        assertNotNull(furnace.recipe().fuel());
        assertTrue(bridge.tree(furnace).stream().anyMatch(l -> l.text().startsWith("rts.ui.recipe.pattern.fuel")));

        RecipeBrowser.Pattern cycle = patternOf(sticks(STICK), null, List.of());
        assertEquals("rts.ui.recipe.pattern.cycle minecraft:stick@0 ×2", bridge.tree(cycle).get(0).text());
    }

    @Test
    void entriesShareSearchAndSelectionAndOnlyReadPreviewWhenRequested() {
        VanillaCraftingIndex index = sticksIndex();
        RecipeBrowser.Pattern planks2 = patternFor(index, PLANK);
        RecipeBrowser.Pattern planks1 = patternFor(index, PLANK_BIRCH);
        var real = new RecipeUiBridge(index, (id, q) -> Optional.of(preview(PLANK, 2, 3, false)));
        var browser = new RecipeBrowser() {
            int reads, checks;
            @Override public Matches lookup(String key) {
                assertEquals(STICK.itemId(), key);
                if (++reads == 1) return new Matches(Status.BUILDING, List.of(), false);
                return new Matches(Status.AVAILABLE, List.of(planks2, planks1), false);
            }
            @Override public List<Line> tree(Pattern pattern) {
                return real.tree(pattern);
            }
            @Override public List<Line> preview(Pattern pattern) {
                checks++;
                return real.preview(pattern);
            }
        };
        var desk = new RecipePage((q, s, r) -> RecipeSearchView.result(RecipeSearchView.SourceStatus.READY, List.of(
                new SearchItem(STICK.itemId(), "item", List.of("Stick"), "minecraft", "", "", 1),
                new SearchItem("fluid:water", "fluid", List.of("Water"), "minecraft", "", "", 0)), false, r, s), browser);
        var patterns = desk.patternsPage();
        var tree = desk.treePage();
        assertEquals("rts.recipe.patterns", patterns.page().value());
        assertEquals("rts.recipe.tree", tree.page().value());
        assertTrue(desk.searchView().submitNow(0, desk.state()));
        click(desk, render(desk, 804), "Stick");
        assertTrue(has(render(patterns, 408), "rts.ui.recipe.pattern.building"));
        assertTrue(patterns.tick(1));
        assertTrue(has(render(patterns, 408), "[1,1] minecraft:planks@2 ×1"));
        assertTrue(has(render(tree, 408), "minecraft:planks@2 ×2"));
        click(tree, render(tree, 804), ">");
        assertTrue(has(render(tree, 804), "minecraft:planks@1 ×2"));
        click(tree, render(tree, 804), "<");
        assertEquals(0, browser.checks);
        click(tree, render(tree, 408), "rts.ui.recipe.plan.check");
        assertTrue(has(render(tree, 408), "minecraft:planks@2 ×2 / 3"));
        assertEquals(1, browser.checks);
        click(tree, render(tree, 408), "rts.ui.recipe.pattern.back");
        click(tree, render(tree, 408), "Water");
        assertTrue(has(render(tree, 408), "rts.ui.recipe.pattern.unsupported"));
        assertEquals(2, browser.reads);
        assertFalse(desk.previewView().canOrder(desk.state()));
    }

    private static boolean has(Canvas2D canvas, String label) {
        return canvas.ops().stream().anyMatch(o -> label.equals(o.text()));
    }

    private static void click(CommanderPage page, Canvas2D canvas, String label) {
        var rect = canvas.ops().stream().filter(o -> label.equals(o.text())).findFirst().orElseThrow().rect();
        var event = new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', (int) (rect.x() + rect.w() / 2),
                (int) (rect.y() + rect.h() / 2), 0, 0, 0, false, "");
        assertTrue(page.input().handle(InputOwner.PAGE, event, null).handled());
    }

    private static Canvas2D render(CommanderPage page, int width) {
        var canvas = new Canvas2D();
        var text = new TextMeasurer() {
            @Override public double width(String value, double scale) { return value.length() * 6 * scale; }
            @Override public double lineHeight(double scale) { return 10 * scale; }
            @Override public double charWidth(int cp, double scale) { return 6 * scale; }
        };
        var bounds = new Rect(61, 42, width, 198);
        page.render(canvas, new CommanderPage.PageFrame(bounds, ThemeStyle.of(DefaultThemes.defaultTokens()), text, 1));
        assertTrue(canvas.invalidOps().isEmpty());
        for (var op : canvas.ops()) {
            var r = op.rect();
            assertTrue(r.x() >= bounds.x() && r.y() >= bounds.y() && r.x() + r.w() <= bounds.x() + width + 1e-6
                    && r.y() + r.h() <= bounds.y() + bounds.h() + 1e-6, op.toString());
            assertNotEquals("rts.ui.recipe.action.order", op.text());
        }
        return canvas;
    }
}
