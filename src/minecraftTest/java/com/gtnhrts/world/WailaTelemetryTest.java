package com.gtnhrts.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.ai.AiToolSchema;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WailaTelemetryTest {
    @Test void upcomingPickupPrioritizesOnePhysicalPortAndASilentPortDoesNotBlockOtherWork() {
        var queue = new WorkshopQueue();
        var other = new BlockPos3(1, 2, 3);
        var bus = new BlockPos3(1, 2, 4);
        var controller = new BlockPos3(1, 2, 5);
        queue.offer(other, false, 1000);
        for (int i = 0; i < 4; i++) queue.beforePickup(bus, false, 1000);
        assertEquals(bus, queue.poll(1000));
        queue.timeout(bus, 2500);
        queue.beforePickup(bus, false, 2500);
        queue.offer(controller, true, 2500);
        assertEquals(controller, queue.poll(2500));
        assertEquals(other, queue.poll(2750));
        assertTrue(queue.empty());
        queue.offer(bus, false, 8000);
        assertEquals(bus, queue.poll(8000));
    }

    @Test void taskReadsRotateWithoutStarvingMachineOrReplayingAnExpiredPort() {
        var queue = new WorkshopQueue();
        var furnace = new BlockPos3(1, 2, 3);
        var bus = new BlockPos3(1, 2, 4);
        var hatch = new BlockPos3(1, 2, 5);
        queue.offer(bus, false, 1000);
        queue.offer(furnace, true, 1000);
        queue.offer(furnace, true, 1100);
        assertEquals(furnace, queue.poll(1100));
        queue.offer(furnace, true, 1150);
        queue.focus(hatch, 1150);
        assertEquals(hatch, queue.poll(1350));
        assertEquals(furnace, queue.poll(1600));
        assertEquals(bus, queue.poll(1850));
        queue.offer(bus, false, 2000);
        assertEquals(null, queue.poll(4001));
        var packet = new NBTTagCompound();
        packet.setInteger("WailaX", 1);
        packet.setInteger("WailaY", 2);
        packet.setInteger("WailaZ", 4);
        assertTrue(WailaTelemetry.matches(packet, bus));
        org.junit.jupiter.api.Assertions.assertFalse(WailaTelemetry.matches(packet, hatch));
    }

    @Test void numericStacksAndRecipeOutputsNeverTurnIntoFalseEmptyInventory() throws Exception {
        var root = new NBTTagCompound();
        var stack = new NBTTagCompound();
        stack.setShort("id", (short) 121);
        stack.setInteger("Count", 192);
        root.setTag("outputItemStack0", stack);
        root.setInteger("outputItemCount0", 640);
        Method parse = WailaTelemetry.class.getDeclaredMethod("parseItems", NBTTagCompound.class);
        parse.setAccessible(true);
        Method known = WailaTelemetry.class.getDeclaredMethod("inventoryKnown", NBTTagCompound.class, List.class);
        known.setAccessible(true);
        var item = new net.minecraftforge.fluids.ItemFluidContainer(0, 1000);
        try (var ids = org.mockito.Mockito.mockStatic(net.minecraft.item.Item.class);
             var keys = org.mockito.Mockito.mockStatic(com.gtnhrts.production.recipe.ItemKeyAdapter.class)) {
            ids.when(() -> net.minecraft.item.Item.getItemById(121)).thenReturn(item);
            keys.when(() -> com.gtnhrts.production.recipe.ItemKeyAdapter.getCachedRegistryId(item)).thenReturn("test:cell");
            var parsed = (List<?>) parse.invoke(null, root);
            assertEquals("recipe_output", access(parsed.get(0), "role"));
            assertEquals(640, access(parsed.get(0), "count"));
            assertEquals(false, known.invoke(null, root, parsed));
            assertTrue(GtObservation.inventory(root).isEmpty());
            var list = new NBTTagList();
            list.appendTag(stack);
            root.setTag("Items", list);
            parsed = (List<?>) parse.invoke(null, root);
            assertEquals("test:cell", access(parsed.get(0), "id"));
            assertEquals(192, access(parsed.get(0), "count"));
            assertEquals(true, known.invoke(null, root, parsed));
            list.appendTag(new NBTTagCompound());
            assertEquals(false, known.invoke(null, root, parse.invoke(null, root)));
        }
    }

    @Test
    void parsesChestItemsIndexedMachineItemsAndFluid() throws Exception {
        NBTTagCompound root = new NBTTagCompound();
        NBTTagList items = new NBTTagList();
        NBTTagCompound iron = new NBTTagCompound();
        iron.setString("id", "minecraft:iron_ingot");
        iron.setByte("Count", (byte) 32);
        iron.setShort("Damage", (short) 0);
        iron.setByte("Slot", (byte) 4);
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("custom", "abc");
        iron.setTag("tag", nbt);
        items.appendTag(iron);
        NBTTagCompound circuit = new NBTTagCompound();
        circuit.setString("id", "gregtech:gt.metaitem.01");
        circuit.setInteger("Count", 300);
        circuit.setShort("Damage", (short) 2500);
        items.appendTag(circuit);
        root.setTag("Items", items);

        NBTTagCompound machineInput = new NBTTagCompound();
        machineInput.setString("id", "gregtech:gt.metaitem.02");
        machineInput.setInteger("Count", 7);
        root.setTag("inputItems0", machineInput);

        NBTTagCompound fluid = new NBTTagCompound();
        fluid.setString("Fluid", "water");
        fluid.setInteger("Amount", 1000);
        root.setTag("inputFluid", fluid);

        Method parseItems = WailaTelemetry.class.getDeclaredMethod("parseItems", NBTTagCompound.class);
        parseItems.setAccessible(true);
        List<?> parsedItems = (List<?>) parseItems.invoke(null, root);
        assertEquals(3, parsedItems.size());
        assertEquals("minecraft:iron_ingot", access(parsedItems.get(0), "id"));
        assertEquals(32, access(parsedItems.get(0), "count"));
        assertEquals(4, access(parsedItems.get(0), "slot"));
        assertEquals("inventory", access(parsedItems.get(0), "role"));
        assertTrue(String.valueOf(access(parsedItems.get(0), "nbt")).contains("custom"));
        assertEquals("gregtech:gt.metaitem.01", access(parsedItems.get(1), "id"));
        assertEquals(300, access(parsedItems.get(1), "count"));
        assertEquals(1, access(parsedItems.get(1), "slot"));
        assertEquals("input", access(parsedItems.get(2), "role"));
        assertEquals(7, access(parsedItems.get(2), "count"));

        Method parseFluids = WailaTelemetry.class.getDeclaredMethod("parseFluids", NBTTagCompound.class);
        parseFluids.setAccessible(true);
        List<?> parsedFluids = (List<?>) parseFluids.invoke(null, root);
        assertEquals(1, parsedFluids.size());
        assertEquals("water", access(parsedFluids.get(0), "fluid"));
        assertEquals(1000, access(parsedFluids.get(0), "amount"));
        assertEquals("inputFluid", access(parsedFluids.get(0), "role"));
    }

    @Test
    void parsesCropStickStatsProgressAndRequirements() throws Exception {
        NBTTagCompound root = new NBTTagCompound();
        root.setInteger("progress", 500);
        root.setFloat("wp", 0.5f);
        root.setBoolean("sick", false);
        root.setInteger("water", 100);
        root.setInteger("fert", 100);
        root.setInteger("weedex", 100);
        root.setBoolean("crossCrop", false);
        NBTTagCompound crop = new NBTTagCompound();
        crop.setString("crop", "cropsnh:crop_nether_wart");
        crop.setByte("gr", (byte) 31);
        crop.setByte("ga", (byte) 30);
        crop.setByte("re", (byte) 29);
        crop.setByte("scan", (byte) 1);
        root.setTag("crop", crop);
        NBTTagList failed = new NBTTagList();
        NBTTagCompound requirement = new NBTTagCompound();
        requirement.setString("k", "cropsnh_tooltip.plantLens.requirement.light");
        failed.appendTag(requirement);
        root.setTag("wf", failed);

        Class<?> infoClass = Class.forName("com.gtnhrts.world.WailaTelemetry$TargetInfo");
        Method parseCrop = WailaTelemetry.class.getDeclaredMethod("parseCrop", NBTTagCompound.class, infoClass);
        parseCrop.setAccessible(true);
        Object parsed = parseCrop.invoke(null, root, null);
        assertNotNull(parsed);
        assertEquals("cropsnh:crop_nether_wart", access(parsed, "cropId"));
        assertEquals(31, access(parsed, "growth"));
        assertEquals(30, access(parsed, "gain"));
        assertEquals(29, access(parsed, "resistance"));
        assertEquals(true, access(parsed, "analyzed"));
        assertEquals(500, access(parsed, "progress"));
        assertEquals(0.5f, access(parsed, "growthPercent"));
        assertEquals(100, access(parsed, "water"));
        assertEquals(1, ((List<?>) access(parsed, "failedRequirements")).size());
    }

    @Test
    void parsesInventoryFallbackAndFlattensGenericWailaFields() throws Exception {
        NBTTagCompound root = new NBTTagCompound();
        NBTTagList inventory = new NBTTagList();
        NBTTagCompound stack = new NBTTagCompound();
        stack.setString("id", "minecraft:ender_pearl");
        stack.setByte("Count", (byte) 16);
        stack.setByte("Slot", (byte) 2);
        inventory.appendTag(stack);
        root.setTag("Inventory", inventory);
        NBTTagCompound custom = new NBTTagCompound();
        custom.setInteger("energyStored", 1234);
        custom.setString("mode", "active");
        custom.setFloat("efficiency", 0.75f);
        root.setTag("customProvider", custom);

        Method parseItems = WailaTelemetry.class.getDeclaredMethod("parseItems", NBTTagCompound.class);
        parseItems.setAccessible(true);
        List<?> parsed = (List<?>) parseItems.invoke(null, root);
        assertEquals(1, parsed.size());
        assertEquals("minecraft:ender_pearl", access(parsed.get(0), "id"));
        assertEquals(16, access(parsed.get(0), "count"));

        Method fieldsJson = WailaTelemetry.class.getDeclaredMethod("fieldsJson", NBTTagCompound.class);
        fieldsJson.setAccessible(true);
        JsonObject fields = (JsonObject) fieldsJson.invoke(null, root);
        assertEquals(1234, fields.get("customProvider.energyStored").getAsInt());
        assertEquals("active", fields.get("customProvider.mode").getAsString());
        assertEquals(0.75f, fields.get("customProvider.efficiency").getAsFloat());
    }

    @Test
    void exposesWailaTelemetryTool() {
        boolean found = false;
        for (var tool : AiToolSchema.buildOpenAiToolsJson()) {
            JsonObject function = tool.getAsJsonObject().getAsJsonObject("function");
            if ("waila_telemetry".equals(function.get("name").getAsString())) {
                found = true;
                assertNotNull(function.getAsJsonObject("parameters").getAsJsonObject("properties").get("action"));
            }
        }
        assertTrue(found);
    }

    private static Object access(Object record, String accessor) throws Exception {
        Method method = record.getClass().getDeclaredMethod(accessor);
        method.setAccessible(true);
        return method.invoke(record);
    }
}
