package com.rtsforeman.legacy.compat.tinkers;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy;
import com.rtsforeman.legacy.compat.tinkers.TinkersRecipeBridge.ToolSpec;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ToolReplacement;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 在客户端线程用匠魂工作站的原生换件逻辑预演。只交给规划器纯数据，不改玩家的物品。 */
public final class TinkersUpgrade {
    private static final String[] SLOTS = {"Head", "Handle", "Accessory", "Extra"};

    private TinkersUpgrade() {}

    public record Choice(int slot, ItemStack tool) {
        public boolean stillPresent(InventoryPlayer inventory) {
            return inventory != null && slot >= 0 && slot < inventory.mainInventory.length
                    && ItemStack.areItemStacksEqual(tool, inventory.mainInventory[slot]);
        }

        public int[] materials() {
            return readMaterials(tool);
        }
    }

    public record Preview(ItemStack result, List<ToolReplacement> steps, String error) {
        private static Preview failed(ItemStack original, String message) {
            return new Preview(original, List.of(), message);
        }
    }

    /** 手持工具排在最前。背包里有多把同类工具且没有手持时，由玩家明确选一把。 */
    public static List<Choice> choices(InventoryPlayer inventory, ToolSpec tool) {
        if (inventory == null || tool == null) return List.of();
        List<Choice> items = new ArrayList<>();
        for (int slot = 0; slot < inventory.mainInventory.length; slot++) {
            ItemStack stack = inventory.mainInventory[slot];
            if (stack == null || stack.getItem() != tool.toolItem || stack.stackSize != 1) continue;
            Choice choice = new Choice(slot, stack.copy());
            if (slot == inventory.currentItem) items.add(0, choice);
            else items.add(choice);
        }
        return items;
    }

    /**
     * 发单及恢复时只保留选中工具对应的那一步。原件移走或状态改变就暂停，
     * 防止先消耗原料做零件，最后才发现工作站不能换件。stock 是本次规划的独立副本。
     */
    public static int remaining(InventoryPlayer inventory, Map<ItemKey, Integer> stock,
                                ItemKey target, Map<String, String> pins, boolean resume) {
        List<ToolReplacement> route = ToolReplacement.route(target, pins);
        if (route.isEmpty()) return -1;
        Set<String> found = new HashSet<>();
        String selected = "";
        for (int i = 0; i < inventory.mainInventory.length; i++) {
            ItemStack item = inventory.mainInventory[i];
            if (item != null && item.hasTagCompound() && item.getTagCompound().hasKey("InfiTool")) {
                String id = fingerprint(item);
                if (i == route.get(0).inventorySlot()) selected = id;
                found.add(id);
            }
        }
        int next = ToolReplacement.nextStep(route, selected, found, resume);
        if (next < 0) return -1;
        if (next == route.size()) return 0;
        for (int i = 0; i < route.size(); i++) {
            if (i != next) stock.remove(route.get(i).original());
        }
        return 1;
    }

    private static int[] readMaterials(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) return null;
        NBTTagCompound data = stack.getTagCompound().getCompoundTag("InfiTool");
        if (!data.hasKey("Head") || !data.hasKey("Handle")) return null;
        int[] materials = new int[SLOTS.length];
        for (int i = 0; i < materials.length; i++) materials[i] = data.getInteger(SLOTS[i]);
        return materials;
    }

    /** 材料相同的工具可能有不同的名字、强化和经验。只记摘要，避免把玩家物品 NBT 写入配方记录。 */
    public static String fingerprint(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) return "";
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                out.writeUTF(ItemKeyAdapter.fromStack(stack).canonicalKey());
                writeTag(out, stack.getTagCompound());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException invalid) {
            return "";
        }
    }

    // 进出工作站时 NBT 键的遍历顺序可能改变。复合标签按键排序，列表保留原顺序。
    private static void writeTag(DataOutputStream out, NBTBase tag) throws IOException {
        out.writeByte(tag.getId());
        if (tag instanceof NBTTagCompound compound) {
            var keys = new TreeSet<>(compound.func_150296_c());
            out.writeInt(keys.size());
            for (String key : keys) {
                out.writeUTF(key);
                writeTag(out, compound.getTag(key));
            }
        } else if (tag instanceof NBTTagList list) {
            var copy = (NBTTagList) list.copy();
            out.writeInt(copy.tagCount());
            for (int i = copy.tagCount() - 1; i >= 0; i--) writeTag(out, copy.removeTag(i));
        } else {
            NBTTagCompound value = new NBTTagCompound();
            value.setTag("v", tag);
            CompressedStreamTools.write(value, out);
        }
    }

    public static Preview preview(ToolSpec tool, Choice choice, int[] wanted) {
        ItemStack original = choice.tool();
        int[] current = choice.materials();
        if (current == null || tool.toolItem != original.getItem()) {
            return Preview.failed(original, RtsI18n.zhEn("无法读取旧工具的部件。", "Cannot read the original tool parts."));
        }
        NBTTagCompound data = original.getTagCompound().getCompoundTag("InfiTool");
        if (data.getInteger("Damage") > 0 || data.getBoolean("Broken")) {
            return Preview.failed(original, RtsI18n.zhEn("请先修好旧工具再升级。", "Repair the tool before upgrading."));
        }
        Item[] parts = {tool.headItem, tool.handleItem, tool.accessoryItem, tool.extraItem};
        List<ToolReplacement> steps = new ArrayList<>();
        ItemStack working = original.copy();
        try {
            Class<?> cls = Class.forName("tconstruct.library.crafting.ModifyBuilder");
            Object builder = cls.getField("instance").get(null);
            Method modify = cls.getMethod("modifyItem", ItemStack.class, ItemStack[].class);
            for (int index = 0; index < parts.length; index++) {
                if (parts[index] == null || current[index] == wanted[index]) continue;
                current[index] = wanted[index];
                ItemStack next = replace(builder, modify, working, parts[index], wanted[index],
                        current, steps, choice.slot());
                if (next == null) {
                    String label = TinkersRecipeBridge.getSlotLabel(tool, index);
                    return Preview.failed(original, RtsI18n.zhEn("工作站不允许替换此部件 · ", "Cannot replace this part · ") + label);
                }
                working = next;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Preview.failed(original, RtsI18n.zhEn("当前环境无法预演匠魂换件。", "Tool replacement preview unavailable."));
        }
        if (steps.isEmpty()) {
            return Preview.failed(original, RtsI18n.zhEn("部件相同，请先选择要更换的材质。", "Choose a different part material first."));
        }
        return new Preview(working, List.copyOf(steps), "");
    }

    private static ItemStack replace(Object builder, Method modify, ItemStack tool, Item item, int material,
                                     int[] wanted, List<ToolReplacement> steps, int inventorySlot)
            throws ReflectiveOperationException {
        List<ItemStack> inputs = TinkersRecipeBridge.isArrowShaftPart(item)
                ? TinkersRecipeBridge.resolveArrowShaftInputStacks(TinkersRecipeBridge.resolveEffectiveArrowShaftId(material))
                : List.of(new ItemStack(item, 1, material));
        for (ItemStack part : inputs) {
            ItemKey partKey = ItemKeyAdapter.fromStack(part);
            if (partKey == null || SlotMaterialPolicy.isUnregisteredPlaceholderRegistryId(partKey.registryId)) continue;
            // 同一种零件可能装在不同位置。大锤的两块大板分别使用工作站第 2、3 格。
            for (int i = 0; i < 3; i++) {
                ItemStack[] slots = new ItemStack[Math.max(2, i + 1)];
                slots[i] = part.copy();
                ItemStack output = (ItemStack) modify.invoke(builder, tool.copy(), slots);
                if (output == null || output.getItem() != tool.getItem() || !Arrays.equals(wanted, readMaterials(output))) continue;
                String before = fingerprint(tool);
                String after = fingerprint(output);
                if (before.isEmpty() || after.isEmpty()) return null;
                steps.add(new ToolReplacement(ItemKeyAdapter.fromStack(tool), partKey, ItemKeyAdapter.fromStack(output),
                        before, after, i + 2, inventorySlot));
                return output;
            }
        }
        return null;
    }
}
