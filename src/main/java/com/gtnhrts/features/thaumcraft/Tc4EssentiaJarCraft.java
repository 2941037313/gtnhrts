package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.features.thaumcraft.Tc4EssentiaRecovery.Status;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.WalkAndOpenAction;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.thaumcraft.EssentiaContainers.JAR;
import static com.gtnhrts.features.thaumcraft.EssentiaContainers.count;
import static com.gtnhrts.features.thaumcraft.EssentiaContainers.ordinary;

/** GTNH 的普通空罐是奥术合成。读取运行中的有序配方，借用背包里的法杖，完成后归还。 */
final class Tc4EssentiaJarCraft {
    private static final String BENCH = "thaumcraft.common.tiles.TileArcaneWorkbench";
    private static final String WINDOW = "thaumcraft.common.container.ContainerArcaneWorkbench";
    private static final String WAND = "thaumcraft.common.items.wands.ItemWandCasting";

    record Recipe(Object nativeRecipe, String research, Object cost, List<List<ItemKey>> choices) {
        boolean acceptsWand(ItemStack stack, EntityPlayer player) {
            if (!ThaumcraftMagicBridge.isWand(stack) || stack.stackSize != 1) return false;
            try {
                Class<?> type = Class.forName(WAND);
                if (!type.isInstance(stack.getItem())) return false;
                ItemStack copy = stack.copy();
                if (Boolean.TRUE.equals(type.getMethod("isStaff", ItemStack.class).invoke(copy.getItem(), copy)))
                    return false;
                // 与 ContainerArcaneWorkbench 的预览检查相同，false 不扣魔力。
                return Boolean.TRUE.equals(type.getMethod("consumeAllVisCrafting", ItemStack.class, EntityPlayer.class,
                        Class.forName("thaumcraft.api.aspects.AspectList"), boolean.class)
                        .invoke(copy.getItem(), copy, player, cost, false));
            } catch (ReflectiveOperationException | LinkageError ex) {
                return false;
            }
        }

        boolean matches(IInventory bench, Minecraft mc) {
            try {
                return Boolean.TRUE.equals(nativeRecipe.getClass().getMethod("matches",
                        IInventory.class, World.class, EntityPlayer.class)
                        .invoke(nativeRecipe, bench, mc.theWorld, mc.thePlayer));
            } catch (ReflectiveOperationException | LinkageError ex) {
                return false;
            }
        }
    }

    static Recipe findRecipe() {
        try {
            Object recipes = Class.forName("thaumcraft.api.ThaumcraftApi").getMethod("getCraftingRecipes").invoke(null);
            return readRecipe((List<?>) recipes);
        } catch (ReflectiveOperationException | LinkageError | ClassCastException ignored) {
            // 其他整合包仍可以通过普通生产队列提供自己的空罐配方。
            return null;
        }
    }

    static Recipe readRecipe(List<?> recipes) throws ReflectiveOperationException {
        Class<?> shaped = Class.forName("thaumcraft.api.crafting.ShapedArcaneRecipe");
        for (Object raw : recipes) {
            if (!shaped.isInstance(raw)) continue;
            ItemStack out = (ItemStack) shaped.getField("output").get(raw);
            if (!ordinary(out, JAR) || out.stackSize != 1) continue;
            Object[] grid = (Object[]) shaped.getField("input").get(raw);
            if (grid.length != 9 || shaped.getField("width").getInt(raw) != 3
                    || shaped.getField("height").getInt(raw) != 3) continue;
            List<List<ItemKey>> choices = new ArrayList<>(9);
            for (Object cell : grid) {
                List<ItemKey> keys = new ArrayList<>();
                if (cell != null) {
                    for (Object option : cell instanceof List<?> list ? list : List.of(cell)) {
                        if (!(option instanceof ItemStack stack) || stack.getItem() == null
                                || stack.hasTagCompound() || stack.getItem().hasContainerItem(stack)) continue;
                        ItemStack probe = stack.copy();
                        if (probe.getItemDamage() == ItemKey.WILDCARD_META) probe.setItemDamage(0);
                        ItemKey key = ItemKeyAdapter.fromStack(probe);
                        if (key != null && !key.isFluid() && !key.equals(JAR) && ordinary(probe, key)
                                && !keys.contains(key)) keys.add(key);
                    }
                    if (keys.isEmpty()) return null;
                }
                choices.add(keys);
            }
            return new Recipe(raw, (String) shaped.getField("research").get(raw),
                    shaped.getField("aspects").get(raw), choices);
        }
        return null;
    }

    static ItemKey[] plan(List<List<ItemKey>> choices, Map<ItemKey, Integer> bag, Map<ItemKey, Integer> storage) {
        var carried = new HashMap<>(bag);
        var available = new HashMap<>(storage);
        ItemKey[] result = new ItemKey[choices.size()];
        for (int i = 0; i < result.length; i++) {
            List<ItemKey> options = choices.get(i);
            if (options.isEmpty()) continue;
            ItemKey best = options.get(0);
            for (ItemKey k : options) {
                if (carried.getOrDefault(k, 0) > 0) { best = k; break; }
                if (available.getOrDefault(k, 0) > available.getOrDefault(best, 0)) best = k;
            }
            result[i] = best;
            if (carried.getOrDefault(best, 0) > 0) carried.merge(best, -1, Integer::sum);
            else if (available.getOrDefault(best, 0) > 0) available.merge(best, -1, Integer::sum);
        }
        return result;
    }

    private final Recipe recipe;
    private final GuiClickDriver clicks = new GuiClickDriver();
    private final Map<ItemKey, Integer> needed = new LinkedHashMap<>();
    private final Set<ItemKey> requested = new HashSet<>();
    private Tc4EssentiaSupply ingredient;
    private TileEntity bench;
    private BlockPos3 pos;
    private ItemKey[] grid;
    private WalkAndOpenAction open;
    private Container window;
    private ItemStack wand;
    private int wandSlot, resultSlot, placed, wait;
    private boolean taken, returned;
    private int deliveredSlot = -1, returnedSlot, syncTicks;
    private String entryId;
    private String status = "";

    Tc4EssentiaJarCraft(Recipe recipe) { this.recipe = recipe; }
    boolean waitingForOrder() { return ingredient != null && ingredient.waitingForOrder(); }
    String statusText() { return status; }

    private Status failed(String reason) {
        status = reason + (placed > 0 || wand != null ? zhEn("，请核对奥术工作台 ", ". Check Arcane Workbench ") + pos : "");
        return Status.FAILED;
    }

    private boolean findBench(Minecraft mc, BlockPos3 feet) {
        for (Object obj : mc.theWorld.loadedTileEntityList) {
            if (!(obj instanceof TileEntity tile) || tile.isInvalid() || !tile.getClass().getName().equals(BENCH)
                    || !(tile instanceof IInventory inventory)) continue;
            BlockPos3 candidate = new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
            if (pos != null && candidate.distSq(feet) >= pos.distSq(feet)) continue;
            if (!StorageAccessConfig.get().isStationPermitted(candidate, feet)) continue;
            boolean empty = true;
            for (int i = 0; i < inventory.getSizeInventory(); i++) {
                if (inventory.getStackInSlot(i) != null) { empty = false; break; }
            }
            if (empty) {
                bench = tile;
                pos = candidate;
            }
        }
        return bench != null;
    }

    private void planIngredients(Minecraft mc) {
        Map<ItemKey, Integer> bag = new HashMap<>(), storage = new HashMap<>();
        for (var cell : recipe.choices) for (var key : cell)
            bag.put(key, count(mc.thePlayer.inventory.mainInventory, key));
        for (var source : StationRegistry.get().getStorageContentsSnapshot().values())
            for (var key : bag.keySet()) storage.merge(key, Math.min(9, source.getOrDefault(key, 0)), Integer::sum);
        grid = plan(recipe.choices, bag, storage);
        for (ItemKey item : grid) if (item != null) needed.merge(item, 1, Integer::sum);
    }

    private boolean validWindow(Minecraft mc) {
        if (window == null || window != HeadlessContainerHelper.getOpenServerContainer(mc)
                || !window.getClass().getName().equals(WINDOW) || window.inventorySlots.size() < 47
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return false;
        for (int i = 0; i < 11; i++) if (window.getSlot(i).inventory != bench) return false;
        return true;
    }

    private Slot playerSlot(Minecraft mc, ItemKey key, int except) {
        for (int i = 11; i < window.inventorySlots.size(); i++) {
            Slot s = window.getSlot(i);
            if (i == except || s.inventory != mc.thePlayer.inventory) continue;
            if (key == null ? !s.getHasStack() : ordinary(s.getStack(), key)) return s;
        }
        return null;
    }

    private static boolean sameWand(ItemStack old, ItemStack now) {
        if (old == null || now == null || old.stackSize != 1 || now.stackSize != 1 || !old.isItemEqual(now)) return false;
        // 服务端扣费后，魔杖的六种基础魔力会变化，材质、焦点和其他标记仍须相同。
        ItemStack a = old.copy(), b = now.copy();
        for (String tag : List.of("aer", "terra", "ignis", "aqua", "ordo", "perditio")) {
            if (a.hasTagCompound()) a.getTagCompound().removeTag(tag);
            if (b.hasTagCompound()) b.getTagCompound().removeTag(tag);
        }
        return ItemStack.areItemStacksEqual(a, b);
    }

    Status tick(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!ThaumcraftMagicBridge.isResearchComplete(mc.thePlayer.getCommandSenderName(), recipe.research))
            return failed(zhEn("制作空源质罐需要完成研究 ", "Warded Jar requires research ") + recipe.research);
        if (bench == null) {
            if (!findBench(mc, feet)) return failed(zhEn("补空罐需要获准且空闲的奥术工作台", "Need a permitted, empty Arcane Workbench"));
            boolean charged = false;
            for (ItemStack s : mc.thePlayer.inventory.mainInventory) {
                if (recipe.acceptsWand(s, mc.thePlayer)) { charged = true; break; }
            }
            if (!charged) return failed(zhEn("补空罐需要水魔力充足的法杖", "Need a wand with enough Aqua vis for a Warded Jar"));
            planIngredients(mc);
        }
        if (!StorageAccessConfig.get().isStationPermitted(pos, feet) || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != bench || bench.isInvalid())
            return failed(zhEn("奥术工作台已变化或不再获准", "Arcane Workbench changed or access revoked"));

        ProductionQueue queue = ProductionQueue.get();
        if (entryId == null) {
            if (ingredient != null) {
                Status result = ingredient.tick(mc);
                status = ingredient.statusText();
                if (result != Status.READY) return result;
                ingredient = null;
            }
            if (Tc4EssentiaRecovery.findEmptyJarSlot(mc) >= 0) return Status.READY;
            for (var part : needed.entrySet()) {
                if (count(mc.thePlayer.inventory.mainInventory, part.getKey()) < part.getValue()) {
                    if (!requested.add(part.getKey()))
                        return failed(zhEn("刚补齐的空罐原料已移动 ", "Previously supplied material moved ") + part.getKey().displayName);
                    ingredient = new Tc4EssentiaSupply(part.getKey(), part.getValue(), false);
                    return Status.BUSY;
                }
            }
            // 原料补单交回控制后才登记奥术订单，普通生产调度器不会误认它为九宫格配方。
            entryId = Tc4EssentiaSupply.addIndependent(queue, JAR, ItemKeyAdapter.toStack(JAR, 1), 1);
            if (entryId == null) return failed(zhEn("已有空罐订单待处理", "A Warded Jar order is already pending"));
        }
        var entry = queue.findByEntryId(entryId);
        if (entry == null || entry.getCount() != 1 || !entry.target.equals(JAR))
            return failed(zhEn("空罐订单已更改或取消", "Warded Jar order changed or cancelled"));
        if (deliveredSlot >= 0) {
            // 关闭工作台后服务端会按背包窗口重新同步槽位。立即换快捷栏会让旧的空罐回包
            // 覆盖刚交换回主背包的物品，直到下次开窗都显示出一个并不存在的空罐。
            if (syncTicks-- > 0) return Status.BUSY;
            var bag = mc.thePlayer.inventory.mainInventory;
            if (HeadlessContainerHelper.isServerContainerOpen(mc) || mc.thePlayer.inventory.getItemStack() != null
                    || !ordinary(bag[deliveredSlot], JAR) || !sameWand(wand, bag[returnedSlot]))
                return failed(zhEn("关窗后未确认空罐或法杖，请核对背包", "Check jar and wand after closing the workbench"));
            queue.removeByEntryId(entryId);
            entryId = null;
            return Status.READY;
        }
        status = zhEn("正在奥术工作台补做空源质罐", "Crafting a Warded Jar at the Arcane Workbench");
        if (window == null) {
            if (open == null) open = new WalkAndOpenAction(pos, "Arcane Workbench");
            var state = open.tick(mc);
            if (state == IExecutionStep.Status.RUNNING) return Status.BUSY;
            if (state == IExecutionStep.Status.FAILED) return failed(open.getFailureReason());
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            open = null;
        }
        if (!validWindow(mc)) return failed(zhEn("奥术工作台窗口已变化", "Arcane Workbench window changed"));
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return Status.BUSY;
        }
        if (mc.thePlayer.inventory.getItemStack() != null) return failed(zhEn("请检查光标物品", "Check the cursor stack"));
        Slot out = window.getSlot(0), wandInput = window.getSlot(1);
        for (int i = 0; i < 9; i++) {
            ItemStack curr = window.getSlot(i + 2).getStack();
            ItemKey expected = !taken && i < placed ? grid[i] : null;
            if (expected == null ? curr != null : !ordinary(curr, expected) || curr.stackSize != 1)
                return failed(zhEn("工作台已有物品或材料发生变化", "Arcane Workbench is occupied or ingredients changed"));
        }
        if (wand == null) {
            if (wandInput.getHasStack() || placed == 0 && out.getHasStack())
                return failed(zhEn("奥术工作台已被占用", "Arcane Workbench already in use"));
            while (placed < 9 && grid[placed] == null) placed++;
            if (placed < 9) {
                Slot source = playerSlot(mc, grid[placed], -1);
                if (source == null) return failed(zhEn("补罐原料已变化", "Warded Jar ingredients changed"));
                clicks.enqueueMoveExact(window, source, window.getSlot(2 + placed++), 1);
                return Status.BUSY;
            }
            for (int i = 11; i < window.inventorySlots.size(); i++) {
                Slot source = window.getSlot(i);
                if (source.inventory != mc.thePlayer.inventory || !recipe.acceptsWand(source.getStack(), mc.thePlayer)) continue;
                if (playerSlot(mc, null, -1) == null) return failed(zhEn("请腾出一格放空罐", "Free one slot for a Warded Jar"));
                wand = source.getStack().copy();
                wandSlot = i;
                clicks.enqueueMoveExact(window, source, wandInput, 1);
                return Status.BUSY;
            }
            return failed(zhEn("找不到水魔力充足的法杖", "No wand with enough Aqua vis"));
        }
        if (!taken) {
            if (!ItemStack.areItemStacksEqual(wand, wandInput.getStack()) || !recipe.matches((IInventory) bench, mc))
                return failed(zhEn("奥术配方或法杖已变化", "Arcane recipe or wand changed"));
            if (!out.getHasStack() && ++wait <= 40) return Status.BUSY;
            Slot dst = playerSlot(mc, null, wandSlot);
            if (dst == null || !ordinary(out.getStack(), JAR) || out.getStack().stackSize != 1)
                return failed(zhEn("未确认空源质罐产出", "Warded Jar output not confirmed"));
            resultSlot = dst.slotNumber;
            clicks.enqueueMoveExact(window, out, dst, 1);
            taken = true;
            return Status.BUSY;
        }
        if (!ordinary(window.getSlot(resultSlot).getStack(), JAR) || out.getHasStack())
            return failed(zhEn("空罐未入背包", "Warded Jar did not arrive in inventory"));
        if (!returned) {
            if (!sameWand(wand, wandInput.getStack()) || window.getSlot(wandSlot).getHasStack())
                return failed(zhEn("法杖或原背包槽已变化", "Wand or its original inventory slot changed"));
            clicks.enqueueMoveExact(window, wandInput, window.getSlot(wandSlot), 1);
            returned = true;
            return Status.BUSY;
        }
        if (wandInput.getHasStack() || !sameWand(wand, window.getSlot(wandSlot).getStack()))
            return failed(zhEn("请核对法杖是否归还", "Check the returned wand"));
        deliveredSlot = window.getSlot(resultSlot).getSlotIndex();
        returnedSlot = window.getSlot(wandSlot).getSlotIndex();
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        window = null;
        syncTicks = MagicTaskGuards.AFTER_CONTAINER_TICKS;
        status = zhEn("核对空罐和归还的法杖", "Checking the new jar and returned wand");
        return Status.BUSY;
    }

    void pause(Minecraft mc) {
        if (ingredient != null) ingredient.pause(mc);
        if (open != null && mc != null && mc.thePlayer != null && mc.theWorld == bench.getWorldObj()) open.cancel(mc);
        open = null;
        clicks.clear();
        if (window != null && mc != null && mc.thePlayer != null && validWindow(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        window = null;
    }

    void cancel(Minecraft mc) {
        if (ingredient != null) ingredient.cancel(mc);
        if (entryId != null) {
            var queue = ProductionQueue.get();
            var row = queue.findByEntryId(entryId);
            if (row != null && row.target.equals(JAR) && row.getCount() == 1) queue.removeByEntryId(entryId);
            entryId = null;
        }
    }
}
