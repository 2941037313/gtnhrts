package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.production.execution.ProductionInventory;
import com.rtsforeman.legacy.world.StorageAccessConfig;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.NativeGuiOpenAttempt;
import com.rtsforeman.legacy.production.recipe.IngredientSpec;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.NasaTier1Layout;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** 在 GalaxySpace 实际 T1 图纸界面逐格投料并领取服务端配方输出；不修改库存或任务书。 */
public final class NasaWorkbenchAction implements IExecutionStep {
    private static final String NATIVE_GUI = "galaxyspace.core.gui.schematic.GuiSchematicTier1Rocket";
    private static final String NATIVE_CONTAINER = "galaxyspace.core.inventory.container.rocket.ContainerSchematicTier1Rocket";
    private static final String NATIVE_SLOT = "galaxyspace.core.inventory.slot.SlotSchematic";
    private static final String NATIVE_RESULT = "micdoodle8.mods.galacticraft.core.inventory.SlotRocketBenchResult";
    private static final String NATIVE_TILE = "micdoodle8.mods.galacticraft.core.tile.TileEntityNasaWorkbench";
    private static final int LIMIT = 160;
    private enum Phase { OPEN, PREPARE, PICK, PLACE_ONE, RETURN_REST, CHECK_INPUT, RESULT, VERIFY }
    private final ProductionPlan.PlannedStage stage;
    private final WalkAndOpenAction walk;
    private final NativeGuiOpenAttempt<Container> openAttempt = new NativeGuiOpenAttempt<>(this::matchesTargetGui);
    private final BlockPos3 pos;
    private final int size = NasaTier1Layout.INPUT_SLOTS;
    private Phase phase = Phase.OPEN;
    private World world;
    private TileEntity tile;
    private Container bound;
    private int window, next, sourceCount, startCount, batches, wait;
    private int[] input;
    private Slot source;
    private ItemStack sourceBefore;
    private NasaClickReceipt receipt;
    private String problem = "";

    public NasaWorkbenchAction(ProductionPlan.PlannedStage stage, BlockPos3 hint) {
        this.stage = stage;
        pos = stage.station.pos;
        walk = new WalkAndOpenAction(pos, stage.station.displayName, hint, openAttempt);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (stage.station != null && !StorageAccessConfig.get().isPublicStationPermitted(stage.station, null)) {
            problem = "工作站受保护，已停止交互 @" + stage.station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.playerController == null) return fail("world unavailable");
        if (world == null) world = mc.theWorld;
        if (world != mc.theWorld) return fail("world changed");
        TileEntity currentTile = world.getTileEntity(pos.x, pos.y, pos.z);
        if (currentTile != null && tile == null) tile = currentTile;
        if ((tile != null && (tile != currentTile || !NATIVE_TILE.equals(tile.getClass().getName()))) || (tile == null && phase != Phase.OPEN)) {
            return fail("target workbench changed");
        }
        if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return fail("player owns current window");
        if (phase == Phase.OPEN) {
            Status moving = walk.tick(mc);
            if (moving == Status.FAILED) return fail(walk.getFailureReason());
            if (moving != Status.DONE) return moving;
            Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (tile == null || !openAttempt.accepted(open) || open.windowId <= 0 || !bindSlots(open, mc)) return fail("not the targeted GalaxySpace T1 workbench");
            bound = open;
            window = open.windowId;
            phase = Phase.PREPARE;
        }
        if (HeadlessContainerHelper.getOpenServerContainer(mc) != bound || bound.windowId != window) return fail("window replaced");
        if (receipt != null) {
            int result = receipt.result();
            if (result < 0) return fail("server rejected the inventory transaction");
            if (result == 0) return ++wait > LIMIT ? fail("no server confirmation; not retrying") : Status.RUNNING;
            receipt.clear();
            receipt = null;
            wait = 0;
        }
        switch (phase) {
            case PREPARE:
                if (!clearMatrix() || slot(0).getHasStack() || held(mc) != null) return fail("occupied workbench or cursor; left untouched");
                if (stage.recipe.craftingGrid.size() != size || stage.recipe.primaryOutputCount != 1) return fail("unsupported layout");
                Map<ItemKey, Integer> need = new HashMap<>();
                for (int i = 1; i <= size; ++i) {
                    IngredientSpec spec = spec(i);
                    if (spec == null) continue;
                    if (spec.count != 1 || spec.nonConsumed || spec.alternatives.size() != 1
                            || spec.alternatives.get(0).meta == ItemKey.WILDCARD_META) return fail("inexact native recipe");
                    ItemKey key = spec.alternatives.get(0);
                    need.put(key, need.getOrDefault(key, 0) + 1);
                }
                if (need.isEmpty()) return fail("empty recipe");
                for (Map.Entry<ItemKey,Integer> entry : need.entrySet()) {
                    if (count(mc, entry.getKey()) < entry.getValue()) return fail("missing exact input: " + entry.getKey());
                }
                next = 1;
                phase = Phase.PICK;
                return Status.RUNNING;
            case PICK:
                while (next <= size && spec(next) == null) {
                    if (slot(input[next]).getHasStack()) return fail("unexpected item in unused slot");
                    next++;
                }
                if (next > size) {
                    phase = Phase.RESULT;
                    return Status.RUNNING;
                }
                if (held(mc) != null || slot(input[next]).getHasStack()) return fail("input or cursor unexpectedly occupied");
                source = findSource(mc, key(next), slot(input[next]));
                if (source == null) return fail("no valid exact input for matrix slot " + next);
                sourceBefore = source.getStack().copy();
                sourceCount = sourceBefore.stackSize;
                return click(mc, source.slotNumber, 0, 0, Phase.PLACE_ONE);
            case PLACE_ONE:
                if (source.getHasStack() || !sameStack(held(mc), sourceBefore, sourceCount)
                        || slot(input[next]).getHasStack() || !slot(input[next]).isItemValid(held(mc))) return fail("pickup mismatch");
                return click(mc, input[next], 1, 0, Phase.RETURN_REST);
            case RETURN_REST:
                if (!sameStack(slot(input[next]).getStack(), sourceBefore, 1)) return fail("input was not placed");
                if (sourceCount > 1) {
                    if (!sameStack(held(mc), sourceBefore, sourceCount - 1) || source.getHasStack()
                            || !source.isItemValid(held(mc))) return fail("cannot safely return remaining stack");
                    return click(mc, source.slotNumber, 0, 0, Phase.CHECK_INPUT);
                }
                phase = Phase.CHECK_INPUT;
                return Status.RUNNING;
            case CHECK_INPUT:
                if (held(mc) != null || !sameStack(source.getStack(), sourceBefore, sourceCount - 1)
                        || !sameStack(slot(input[next]).getStack(), sourceBefore, 1)) return fail("input transfer changed");
                next++;
                phase = Phase.PICK;
                return Status.RUNNING;
            case RESULT:
                if (held(mc) != null) return fail("cursor occupied before result");
                for (int i = 1; i <= size; i++) {
                    ItemStack present = slot(input[i]).getStack();
                    if (spec(i) == null ? present != null : !exact(present, key(i)) || present.stackSize != 1) {
                        return fail("input grid changed before result");
                    }
                }
                ItemStack output = slot(0).getStack();
                if (output == null) return ++wait > LIMIT ? fail("native recipe produced no output") : Status.RUNNING;
                if (!exact(output, stage.recipe.primaryOutput) || output.stackSize != 1 || !canStore(mc, output)) {
                    return fail("result mismatch or no inventory space");
                }
                startCount = count(mc, stage.recipe.primaryOutput);
                return click(mc, 0, 0, 1, Phase.VERIFY);
            case VERIFY:
                // 本分支只有收取产物的原版点击收到“接受”回执后才能到达，拒绝和超时不会重复点。
                if (!NasaWindowPolicy.finishedBatch(true, startCount, count(mc, stage.recipe.primaryOutput),
                        1, clearMatrix() && !slot(0).getHasStack(), held(mc) == null)) {
                    return ++wait > LIMIT ? fail("server-confirmed result did not reach inventory") : Status.RUNNING;
                }
                if (++batches >= stage.batches) {
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    return Status.DONE;
                }
                wait = 0;
                phase = Phase.PREPARE;
                return Status.RUNNING;
            default: return fail("invalid state");
        }
    }

    /** 校验当前打开的 GUI 与服务端容器是否严格对应目标坐标处的 GalaxySpace 一级火箭工作台。 */
    private boolean matchesTargetGui(String guiClass, Container c) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!NATIVE_GUI.equals(guiClass) || !NATIVE_CONTAINER.equals(c.getClass().getName())
                || world == null || mc.theWorld != world || mc.thePlayer == null
                || world.provider.dimensionId != mc.thePlayer.dimension || tile == null
                || !NATIVE_TILE.equals(tile.getClass().getName()) || world.getTileEntity(pos.x, pos.y, pos.z) != tile
                || c.inventorySlots.size() != size + 1 + 36 || !(c.inventorySlots.get(1) instanceof Slot)) return false;
        // 当前版本的一级火箭工作台将固定的方块坐标保存在原生合成矩阵的第一个槽位中。
        Slot s = (Slot)c.inventorySlots.get(1);
        return s.slotNumber == 1 && s.getSlotIndex() == 1 && NATIVE_SLOT.equals(s.getClass().getName())
                && targetCoordinates(s.getClass(), s);
    }

    /** 扫描容器槽位列表，建立从逻辑矩阵槽位（1..21）到容器物理 slotNumber 的精确映射并校验玩家背包槽位。 */
    private boolean bindSlots(Container open, Minecraft mc) {
        if (!NATIVE_CONTAINER.equals(open.getClass().getName()) || open.inventorySlots.size() != size + 1 + 36) return false;
        int[] mapping = new int[open.inventorySlots.size()];
        Arrays.fill(mapping, -1);
        Object matrix = null;
        boolean[] seenPlayer = new boolean[36];
        for (int i = 0; i < mapping.length; i++) {
            Object obj = open.inventorySlots.get(i);
            if (!(obj instanceof Slot)) return false;
            Slot s = (Slot) obj;
            if (s.slotNumber != i) return false;
            if (i == 0) {
                if (!NATIVE_RESULT.equals(s.getClass().getName()) || s.getSlotIndex() != 0) return false;
            } else if (s.inventory == mc.thePlayer.inventory) {
                int n = s.getSlotIndex();
                if (n < 0 || n >= 36 || seenPlayer[n]) return false;
                seenPlayer[n] = true;
            } else {
                Class<?> base = s.getClass();
                while (base != null && !NATIVE_SLOT.equals(base.getName())) base = base.getSuperclass();
                if (base == null || (matrix != null && s.inventory != matrix)) return false;
                if (matrix == null) {
                    if (s.inventory == null || !targetCoordinates(base, s)) return false;
                    matrix = s.inventory;
                }
                mapping[i] = s.getSlotIndex();
            }
        }
        input = NasaWindowPolicy.byMatrixIndex(mapping, size);
        return input != null;
    }

    private boolean targetCoordinates(Class<?> base, Slot s) {
        try {
            return field(base,s,"x") == pos.x && field(base,s,"y") == pos.y && field(base,s,"z") == pos.z;
        } catch (ReflectiveOperationException | RuntimeException unsupported) { return false; }
    }
    private static int field(Class<?> base, Slot s, String name) throws ReflectiveOperationException {
        Field f = base.getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(s);
    }
    /** 发起一次带服务端 {@link NasaClickReceipt} 事务确认回执的原生容器点击，并在等待回执期间推进至下一阶段。 */
    private Status click(Minecraft mc, int clickSlot, int button, int mode, Phase after) {
        if (mc.getNetHandler() == null) return fail("connection unavailable");
        receipt = NasaClickReceipt.begin(mc.getNetHandler(), window, clickSlot, button, mode);
        phase = after;
        wait = 0;
        Boolean old = HeadlessContainerHelper.setBogoCanTakeStack(true);
        try {
            mc.playerController.windowClick(window, clickSlot, button, mode, mc.thePlayer);
        } catch (RuntimeException ex) {
            return fail("native click failed: " + ex.getClass().getSimpleName());
        } finally {
            if (Boolean.FALSE.equals(old)) HeadlessContainerHelper.setBogoCanTakeStack(false);
        }
        return Status.RUNNING;
    }
    private IngredientSpec spec(int i) { return stage.recipe.craftingGrid.get(i - 1); }
    private ItemKey key(int i) { return spec(i).alternatives.get(0); }
    private Slot slot(int i) { return (Slot) bound.inventorySlots.get(i); }
    private static ItemStack held(Minecraft mc) { return mc.thePlayer.inventory.getItemStack(); }
    private boolean clearMatrix() {
        for (int i = 1; i <= size; ++i) if (slot(input[i]).getHasStack()) return false;
        return true;
    }
    private static boolean exact(ItemStack stack, ItemKey key) {
        return stack != null && key != null && stack.getItemDamage() == key.meta && key.equals(ItemKeyAdapter.fromStack(stack));
    }
    private static boolean sameStack(ItemStack st, ItemStack expected, int n) {
        return n == 0 ? st == null : st != null && st.stackSize == n && st.isItemEqual(expected)
                && ItemStack.areItemStackTagsEqual(st, expected);
    }
    private Slot findSource(Minecraft mc, ItemKey key, Slot dest) {
        for (Object o : bound.inventorySlots) {
            Slot s = (Slot) o;
            if (s.inventory == mc.thePlayer.inventory && exact(s.getStack(), key) && dest.isItemValid(s.getStack())) return s;
        }
        return null;
    }
    private static int count(Minecraft mc, ItemKey key) {
        int n = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) if (exact(st,key)) n += st.stackSize;
        return n;
    }
    private static boolean canStore(Minecraft mc, ItemStack out) {
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st == null || (st.isItemEqual(out) && ItemStack.areItemStackTagsEqual(st,out)
                    && st.stackSize + out.stackSize <= st.getMaxStackSize())) return true;
        }
        return false;
    }
    private Status fail(String why) {
        if (receipt != null) { receipt.clear(); receipt = null; }
        problem = "NASA workbench: " + why;
        return Status.FAILED;
    }
    @Override public String getFailureReason() { return problem; }
    @Override public String getStatusText() { return "NASA T1: " + phase + " (" + batches + "/" + stage.batches + ")"; }
    @Override public void cancel(Minecraft mc) {
        if (receipt != null) { receipt.clear(); receipt = null; }
        // 不擅自关闭窗口：原生容器在关窗时会把尚未合成的物品丢在地面。
        if (phase == Phase.OPEN) NavigationEngine.get().cancel();
    }
}
