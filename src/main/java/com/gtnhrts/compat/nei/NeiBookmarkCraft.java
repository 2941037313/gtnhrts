package com.gtnhrts.compat.nei;

import codechicken.nei.FastTransferManager;
import codechicken.nei.api.IOverlayHandler;
import codechicken.nei.guihook.GuiContainerManager;
import codechicken.nei.recipe.DefaultOverlayHandler;
import codechicken.nei.recipe.IRecipeHandler;
import codechicken.nei.recipe.RecipeHandlerRef;
import codechicken.nei.recipe.ShapedRecipeHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.ClickPrediction;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.RecipeStep;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** NEI bookmark crafting, scoped to a single material allocation from the existing order.
 * The bookmark worker itself expects an on-screen GUI and can block waiting for ServerSync.
 * Use its RecipeHandlerRef.craft entry point on a single wave and yield at the server boundary. */
public final class NeiBookmarkCraft extends DefaultOverlayHandler {
    private final List<Slot> grid;
    private final Map<Slot, List<Slot>> sources;
    private final BooleanSupplier ready;
    private final int batches;
    private boolean filled;

    private NeiBookmarkCraft(List<Slot> grid, Map<Slot, List<Slot>> sources, int batches, BooleanSupplier ready) {
        super(grid.get(0).xDisplayPosition - 25, grid.get(0).yDisplayPosition - 6);
        this.grid = grid;
        this.sources = sources;
        this.batches = batches;
        this.ready = ready;
    }

    private RecipeHandlerRef bookmark(ItemStack output) {
        var handler = new ShapedRecipeHandler() {
            @Override public boolean hasOverlay(GuiContainer gui, Container container, int index) { return true; }
            @Override public IOverlayHandler getOverlayHandler(GuiContainer gui, int index) {
                return NeiBookmarkCraft.this;
            }
        };
        Object[] ingredients = new Object[9];
        for (var source : sources.entrySet()) {
            for (var slot : source.getValue()) {
                var stack = source.getKey().getStack().copy();
                stack.stackSize = 1;
                ingredients[grid.indexOf(slot)] = stack;
            }
        }
        handler.arecipes.add(handler.new CachedShapedRecipe(3, 3, ingredients, output));
        return RecipeHandlerRef.of(handler, 0);
    }

    @Override
    protected List<Slot> getSourceSlots(GuiContainer gui) {
        return new ArrayList<>(sources.keySet());
    }

    @Override
    protected boolean clearIngredients(GuiContainer gui, IRecipeHandler handler) {
        // The job owns cleanup and checks tool returns itself. Never sweep an adjacent chest.
        return grid.stream().noneMatch(Slot::getHasStack);
    }

    @Override
    public int transferRecipe(GuiContainer gui, IRecipeHandler handler, int index, int multiplier) {
        if (filled || multiplier != batches || !clearIngredients(gui, handler)) return 0;
        var clicks = new GuiClickDriver();
        clicks.setFastBurstEnabled(true);
        for (var source : sources.entrySet()) {
            int planned = clicks.enqueueMultiSlotDistribute(gui.inventorySlots, source.getKey(), source.getValue(), batches);
            if (planned != source.getValue().size() * batches) return 0;
        }
        filled = true;
        clicks.sendMatrixOverlay(gui.inventorySlots, (slot, button, mode) ->
                FastTransferManager.clickSlot(gui, slot, button, mode));
        // DefaultOverlayHandler.craft sleeps when the server is still computing the result.
        // Return zero to yield the grid to CraftStationAction instead of blocking the client thread.
        var result = getCraftingResultSlot(gui);
        return result != null && result.getHasStack() && result.canTakeStack(gui.mc.thePlayer)
                && gui.mc.thePlayer.inventory.getItemStack() == null && ready.getAsBoolean() ? batches : 0;
    }

    /** A true result means clicks were sent. Receipt checks, not the NEI boolean, credit the order. */
    public static boolean tryCraft(Minecraft mc, Container window, RecipeStep recipe, List<Slot> grid,
                                   Map<Slot, List<Slot>> sources, int batches, BooleanSupplier ready) {
        var gui = HeadlessContainerHelper.getActiveHeadlessGui();
        if (!(gui instanceof GuiCrafting || gui != null && gui.getClass().getName().endsWith(".CraftingStationGui"))
                || window != gui.inventorySlots || window.windowId <= 0 || window != mc.thePlayer.openContainer
                || grid.size() != 9 || sources.isEmpty() || batches < 1 || !ClickReceipts.dispatching()
                || mc.thePlayer.inventory.getItemStack() != null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || ClickReceipts.live().unsettled()) return false;
        int id = window.windowId;
        var previous = mc.currentScreen;
        Boolean bogo = null;
        boolean started = false;
        try {
            var output = ItemKeyAdapter.toStack(recipe.primaryOutput);
            if (output == null || output.hasTagCompound() || output.isItemStackDamageable()) return false;
            output = output.copy();
            output.stackSize = recipe.primaryOutputCount;
            // During this synchronous call NEI must see the real server GUI. Never open a second screen.
            mc.currentScreen = gui;
            if (GuiContainerManager.getManager(gui) == null && gui instanceof GuiCrafting)
                gui.setWorldAndResolution(mc, gui.width, gui.height);
            if (GuiContainerManager.getManager(gui) == null || window != mc.thePlayer.openContainer
                    || gui.inventorySlots != window || id != window.windowId) return false;
            var overlay = new NeiBookmarkCraft(grid, sources, batches, ready);
            var ref = overlay.bookmark(output);
            var before = new ArrayList<ItemStack>(window.inventorySlots.size());
            for (Object entry : window.inventorySlots) before.add(ItemStack.copyItemStack(((Slot) entry).getStack()));
            bogo = HeadlessContainerHelper.setBogoCanTakeStack(true);
            var receipts = ClickReceipts.live();
            receipts.beginOverlay(mc.getNetHandler(), window, id);
            started = true;
            boolean sent;
            try {
                ref.craft(gui, batches);
            } finally {
                sent = receipts.endOverlay();
            }
            if (window != mc.thePlayer.openContainer || window != gui.inventorySlots || id != window.windowId
                    || mc.thePlayer.inventory.getItemStack() != null || mc.currentScreen != gui)
                throw new ClickReceipts.Hold("NEI 合成期间窗口或光标发生变化");
            if (sent) ClickPrediction.recordOverlay(mc.thePlayer.inventory, window, before);
            else if (overlay.filled) throw new ClickReceipts.Hold("NEI 未返回合成点击回执");
            return sent;
        } catch (ClickReceipts.Hold hold) {
            throw hold;
        } catch (RuntimeException | LinkageError ex) {
            if (started) {
                GtnhRtsMod.LOG.warn("[CraftStation] NEI craft interrupted", ex);
                throw new ClickReceipts.Hold("NEI 合成中断，请核对合成格");
            }
            GtnhRtsMod.LOG.debug("[CraftStation] NEI bookmark integration unavailable", ex);
            return false;
        } finally {
            if (mc.currentScreen == gui) mc.currentScreen = previous;
            if (Boolean.FALSE.equals(bogo)) HeadlessContainerHelper.setBogoCanTakeStack(false);
        }
    }
}
