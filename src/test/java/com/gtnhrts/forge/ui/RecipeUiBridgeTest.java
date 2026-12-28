package com.gtnhrts.forge.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.automation.recipe.vanilla.FuelCandidate;
import com.gtnhrts.rts.automation.recipe.vanilla.RawCraftingEntry;
import com.gtnhrts.rts.automation.recipe.vanilla.RawFurnaceEntry;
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
import org.junit.jupiter.api.Test;

final class RecipeUiBridgeTest {
    private static final ItemKey PLANK = new ItemKey("minecraft:planks", 2, "");
    private static final ItemKey STICK = new ItemKey("minecraft:stick", 0, "");
    private static final WorldPos POS = new WorldPos(0, new BlockPos(2, 64, 4));

    private static RecipeBrowser.Pattern sticks(ItemKey input) {
        return RecipeUiBridge.normalize(new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 1, 2,
                List.of(List.of(input), List.of(input)), STICK, 4), null, List.of());
    }

    @Test void projectsOnlyOneAdditionalBatchFromObservedStockAndGrid() {
        var pattern = sticks(PLANK);
        assertEquals(1, pattern.width());
        assertEquals(List.of(0, 1), pattern.slots());
        var result = RecipeUiBridge.project(pattern, Map.of(PLANK, 3, STICK, 16), 2, POS, 84);
        assertEquals("rts.ui.recipe.plan.materials 2×2 · 84", result.get(0).text());
        assertEquals("minecraft:planks@2 ×2 / 3", result.get(1).text());
        assertEquals("rts.ui.recipe.plan.noRoute", RecipeUiBridge.project(pattern, Map.of(PLANK, 1, STICK, 64), 2, POS, 84).get(0).text());
        assertEquals("rts.ui.recipe.plan.grid", RecipeUiBridge.project(pattern, Map.of(PLANK, 2), 0, POS, 84).get(0).text());
        assertEquals("rts.ui.recipe.plan.wildcard", RecipeUiBridge.project(sticks(new ItemKey(PLANK.itemId(), 32767, "")),
                Map.of(PLANK, 2), 2, POS, 84).get(0).text());
    }

    @Test void showsFuelAndStopsCyclesWithoutCallingTheGame() {
        var bridge = new RecipeUiBridge();
        var furnace = RecipeUiBridge.normalize(null, new RawFurnaceEntry(PLANK, STICK, 1),
                List.of(new FuelCandidate(new ItemKey("minecraft:coal", 0, ""), 1600)));
        assertNotNull(furnace.recipe().fuel());
        assertTrue(bridge.tree(furnace).stream().anyMatch(l -> l.text().startsWith("rts.ui.recipe.pattern.fuel")));
        assertEquals("rts.ui.recipe.plan.grid", RecipeUiBridge.project(furnace, Map.of(PLANK, 2), 3, POS, 84).get(0).text());
        assertEquals("rts.ui.recipe.pattern.cycle minecraft:stick@0 ×2", bridge.tree(sticks(STICK)).get(0).text());
    }

    @Test void entriesShareSearchAndSelectionAndOnlyReadPreviewWhenRequested() {
        var browser = new RecipeBrowser() {
            int reads, checks;
            @Override public Matches lookup(String key) {
                assertEquals(STICK.itemId(), key);
                if (++reads == 1) return new Matches(Status.BUILDING, List.of(), false);
                return new Matches(Status.AVAILABLE, List.of(sticks(PLANK), sticks(new ItemKey(PLANK.itemId(), 1, ""))), false);
            }
            @Override public List<Line> tree(Pattern pattern) { return new RecipeUiBridge().tree(pattern); }
            @Override public List<Line> preview(Pattern pattern) {
                checks++;
                return RecipeUiBridge.project(pattern, Map.of(PLANK, 3), 2, POS, 84);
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
        var event = new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', (int) (rect.x() + rect.w()/2),
                (int) (rect.y() + rect.h()/2), 0, 0, 0, false, "");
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
