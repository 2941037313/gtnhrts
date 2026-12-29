package com.rtsforeman.selftest;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C10PacketCreativeInventoryAction;
import java.nio.file.*;
import java.util.*;

/** Creative test-save fixture. No production commands, no arbitrary item or command input. */
final class MesFixture {
    private static final String SAVE = "新的世界 (1)";
    private static final Map<Integer,ItemStack> fillers = new HashMap<>();
    private static Path request;
    private static int ticks;
    private static Object session;
    private static final Set<String> oldOrders = new HashSet<>();
    private static volatile Runnable fault;

    static void serverTick() {
        Runnable pending = fault;
        if (pending == null) return;
        fault = null;
        try { pending.run(); }
        catch (Exception e) { com.rtsforeman.RtsForeman.LOG.warn("MES fault injection failed",e); }
    }

    // Only target an idle steam compressor from a new placement in this test session.
    private static void compressor(Minecraft mc, String op) {
        var server = mc.getIntegratedServer();
        int dim = mc.thePlayer.dimension;
        var world = session;
        for (var o : com.rtsforeman.legacy.craftorder.CraftOrderStore.get().list()) {
            if (oldOrders.contains(o.id) || o.dimension != dim || !"DONE".equals(o.state)) continue;
            for (var t : o.tasks) {
                if (!"gt-mte-115".equals(t.deviceId) || !"PLACE".equals(t.kind) || t.cachedPlan == null) continue;
                var cells = new com.google.gson.JsonParser().parse(t.cachedPlan).getAsJsonObject().getAsJsonArray("slots");
                if (cells.size() != 1) continue;
                var c = cells.get(0).getAsJsonArray();
                int x=c.get(0).getAsInt(), y=c.get(1).getAsInt(), z=c.get(2).getAsInt();
                fault = () -> {
                    if (world != mc.theWorld || mc.getIntegratedServer() != server || !eligible(mc)) return;
                    var w = server.worldServerForDimension(dim);
                    var tile = w.getTileEntity(x,y,z);
                    if (!(tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                            || gt.getMetaTileID() != 115 || gt.isActive()
                            || !(gt.getMetaTileEntity() instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine m))
                        return;
                    if (m.getStackInSlot(m.getInputSlot()) != null || m.getStackInSlot(m.getOutputSlot()) != null) return;
                    if ("residual".equals(op)) {
                        m.setInventorySlotContents(m.getInputSlot(), new ItemStack(net.minecraft.init.Blocks.dirt));
                        tile.markDirty();
                    } else if ("remove-compressor".equals(op)) {
                        w.setBlockToAir(x,y,z);
                    }
                    com.rtsforeman.RtsForeman.LOG.info("[MES fixture] {} at {},{},{}",op,x,y,z);
                };
                return;
            }
        }
    }
    private static boolean eligible(Minecraft mc) {
        return mc.thePlayer != null && mc.thePlayer.capabilities.isCreativeMode &&
                mc.getIntegratedServer() != null && SAVE.equals(mc.getIntegratedServer().getFolderName())
                && mc.theWorld == session;
    }
    private static void slot(Minecraft mc,int i,ItemStack item) {
        mc.thePlayer.inventory.mainInventory[i] = item;
        mc.getNetHandler().addToSendQueue(new C10PacketCreativeInventoryAction(i<9 ? i+36 : i,item));
    }
    static int provision(Minecraft mc,String folder,String runId) {
        session = mc.theWorld;
        if (!SAVE.equals(folder) || !eligible(mc)) return -1;
        oldOrders.clear();
        for (var o : com.rtsforeman.legacy.craftorder.CraftOrderStore.get().list()) oldOrders.add(o.id);
        request = mc.mcDataDir.toPath().resolve("mes-fixture-"+runId+".txt");
        String[] keys = {"gregtech:gt.blockmachines@115","minecraft:log@0","minecraft:planks@0","minecraft:stick@0","minecraft:coal@0",
                "minecraft:cobblestone@0","minecraft:iron_ingot@0","minecraft:redstone@0","minecraft:crafting_table@0",
                "minecraft:furnace@0","minecraft:chest@0","gregtech:gt.blockmachines@112",
                "gregtech:gt.blockmachines@100","gregtech:gt.blockmachines@5122","IC2:blockScaffold@0",
                "minecraft:sand@0","minecraft:dirt@0","minecraft:wool@0","minecraft:gold_nugget@0"};
        int added=0;
        for (String key: keys) {
            ItemKey item = ItemKey.fromCanonicalKey(key);
            ItemStack stack = ItemKeyAdapter.toStack(item);
            if (stack == null) continue;
            boolean present = false;
            for (ItemStack s : mc.thePlayer.inventory.mainInventory)
                if (s != null && ItemKeyAdapter.stackMatches(s,item)) present=true;
            if (present) continue;
            int i = mc.thePlayer.inventory.getFirstEmptyStack();
            if (i < 0) break;
            stack.stackSize = Math.min(stack.getMaxStackSize(),key.contains("blockmachines") ? 4 : 32);
            slot(mc,i,stack);
            added++;
        }
        return added;
    }
    static void poll(Minecraft mc) {
        if (request == null || ++ticks % 10 != 0) return;
        if (!eligible(mc)) { request=null; fillers.clear(); return; }
        if (!Files.isRegularFile(request)) return;
        try {
            String op = new String(Files.readAllBytes(request),java.nio.charset.StandardCharsets.UTF_8).trim();
            Files.deleteIfExists(request);
            if ("remove-compressor".equals(op) || "residual".equals(op)) {
                compressor(mc,op);
            } else if ("hammer".equals(op)) {
                int i = mc.thePlayer.inventory.getFirstEmptyStack();
                if (i >= 0) {
                    var steel = gregtech.api.enums.Materials.Steel;
                    // The tool subtype also implements optional Forestry APIs absent from the compile classpath.
                    Class<?> type = Class.forName("gregtech.common.items.MetaGeneratedTool01");
                    ItemStack hammer = (ItemStack) type.getMethod("getToolWithStats", int.class, int.class,
                            gregtech.api.enums.Materials.class,gregtech.api.enums.Materials.class,long[].class)
                            .invoke(type.getField("INSTANCE").get(null),12,1,steel,steel,null);
                    if (hammer != null) slot(mc,i,hammer);
                }
            } else if ("water".equals(op)) {
                int i = mc.thePlayer.inventory.getFirstEmptyStack();
                if (i >= 0) slot(mc,i,new ItemStack(net.minecraft.init.Items.water_bucket));
            } else if ("full".equals(op)) {
                for (int i=0;i<36;i++) if (mc.thePlayer.inventory.mainInventory[i]==null) {
                    ItemStack s = new ItemStack(net.minecraft.init.Blocks.stained_glass,64,13);
                    s.setStackDisplayName("MES fixture "+i);
                    fillers.put(i,s.copy());
                    slot(mc,i,s);
                }
            } else if ("free".equals(op)) {
                for (var f : fillers.entrySet()) {
                    int i = f.getKey();
                    if (ItemStack.areItemStacksEqual(mc.thePlayer.inventory.mainInventory[i],f.getValue())) slot(mc,i,null);
                }
                fillers.clear();
            }
        } catch (Exception e) { com.rtsforeman.RtsForeman.LOG.warn("MES fixture failed",e); }
    }
}
