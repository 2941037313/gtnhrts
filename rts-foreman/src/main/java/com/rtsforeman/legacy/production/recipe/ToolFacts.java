package com.rtsforeman.legacy.production.recipe;

import com.google.gson.Gson;
import com.rtsforeman.legacy.navigation.world.ToolSet1710;

import net.minecraft.item.ItemStack;
import java.util.*;

/** Physical tool observations. Never used as recipe identity. Negative values mean unknown. */
public final class ToolFacts {
    public String material = "", name = "";
    public int grade = -1, uses = -1, perCraft = -1, perBlock = -1, copies = 1;
    public long left = -1, max = -1, charge = -1;
    public boolean electric;

    private static Object invoke(Object tool, String name, ItemStack stack) throws ReflectiveOperationException {
        return tool.getClass().getMethod(name, ItemStack.class).invoke(tool, stack);
    }

    public static ToolFacts inspect(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        boolean gt = InGameRecipeSource.isGtMetaTool(stack.getItem());
        boolean tic = stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool");
        if (!gt && !tic && !stack.isItemStackDamageable()) return null;
        ToolFacts t = new ToolFacts();
        try {
            t.name = stack.getDisplayName();
            if (gt) {
                // GT tools implement optional mod interfaces not present on the standalone compiler path.
                Object tool = stack.getItem();
                Object mat = invoke(tool,"getPrimaryMaterial",stack);
                Object stats = invoke(tool,"getToolStats",stack);
                if (mat != null) {
                    t.material = String.valueOf(mat.getClass().getField("mName").get(mat));
                    t.grade = mat.getClass().getField("mToolQuality").getByte(mat);
                }
                if (stats == null) return t;
                Class<?> api = Class.forName("gregtech.api.interfaces.IToolStats");
                t.perCraft = (int)api.getMethod("getToolDamagePerContainerCraft").invoke(stats);
                t.perBlock = (int)api.getMethod("getToolDamagePerBlockBreak").invoke(stats);
                t.max = ((Number)invoke(tool,"getToolMaxDamage",stack)).longValue();
                t.left = Math.max(0, t.max - ((Number)invoke(tool,"getToolDamage",stack)).longValue());
                t.electric = invoke(tool,"getElectricStats",stack) != null;
                if (t.electric) t.charge = ((Number)invoke(tool,"getRealCharge",stack)).longValue();
                if (t.max <= 0 || t.perCraft <= 0) return t;
                // Same conservative per-use floor as ToolSet1710.remainingCraftUses.
                t.perCraft = Math.max(100,t.perCraft);
                t.uses = ToolSet1710.remainingCraftUses(stack);
                if (t.electric) t.uses = (int)Math.min(t.uses, t.charge / t.perCraft);
            } else if (tic) {
                var tag = stack.getTagCompound().getCompoundTag("InfiTool");
                if (tag.hasKey("HarvestLevel")) t.grade = tag.getInteger("HarvestLevel");
                if (tag.hasKey("Head")) t.material = "TiC-" + tag.getInteger("Head");
                t.max = tag.getInteger("TotalDurability");
                t.left = Math.max(0, t.max - tag.getInteger("Damage"));
                if (tag.getBoolean("Broken")) t.uses = 0;
            } else {
                int uses = ToolSet1710.remainingCraftUses(stack);
                if (uses < 0) return null; // fluid and charge gauges
                t.uses = uses;
                t.max = stack.getMaxDamage();
                t.left = Math.max(0, t.max - stack.getItemDamage());
                t.perCraft = t.perBlock = 1;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            t.uses = -1;
        }
        return t;
    }

    public static ItemKey observe(ItemKey key, ItemStack stack, int count) {
        if (key == null || stack == null || stack.getMaxStackSize() != 1) return key;
        ToolFacts t = inspect(stack);
        if (t == null) return key;
        t.copies = Math.max(1, count);
        return key.withTools(List.of(t));
    }

    public static ToolFacts first(ItemKey key) {
        return key == null || key.tools().isEmpty() ? null : key.tools().get(0);
    }

    public static boolean requiresObservation(ItemKey k) {
        return ProductionPlanner.isBestMaterialToolTarget(k) || k.registryId.contains("#tic=");
    }

    public static boolean usableForAction(ItemStack st, boolean breaking) {
        ToolFacts f = inspect(st);
        if (f == null) return true;
        if (ToolSet1710.isBrokenOrNearBreaking(st) || f.left == 0 || (f.electric && f.charge <= 0)) return false;
        int cost = breaking ? f.perBlock : f.perCraft;
        if (cost > 0 && ((f.electric && f.charge < cost) || (f.left >= 0 && f.left < cost))) return false;
        ToolPolicy p = com.rtsforeman.legacy.craftorder.CraftOrderRuntime.runningToolPolicy();
        return p == null || p.accepts(ItemKeyAdapter.fromStack(st),f);
    }

    public static boolean usableForGrid(ItemStack st) {
        ToolFacts f = inspect(st);
        if (f == null) return true;
        ToolPolicy p = com.rtsforeman.legacy.craftorder.CraftOrderRuntime.runningToolPolicy();
        if (p == null) return !ToolSet1710.isUnusableForCrafting(st);
        return f.uses > 0 && p.accepts(ItemKeyAdapter.fromStack(st),f);
    }

    public static long pickScore(ItemStack st) {
        ToolFacts f = inspect(st);
        if (f == null || f.uses <= 0) return ToolSet1710.getToolRetentionScore(st);
        ToolPolicy p = com.rtsforeman.legacy.craftorder.CraftOrderRuntime.runningToolPolicy();
        if (p == null) return ToolSet1710.getToolRetentionScore(st);
        return (p.preference(ItemKeyAdapter.fromStack(st),f) == 0 ? 1L << 44 : 0)
                + (256L - f.grade) * (1L << 32) + Integer.MAX_VALUE - f.uses;
    }

    public static String encode(ItemKey k) { return new Gson().toJson(k.tools()); }
    public static ItemKey restore(ItemKey k, String text) {
        try {
            ToolFacts[] entries = new Gson().fromJson(text, ToolFacts[].class);
            if (entries != null && entries.length > 0) return k.withTools(List.of(entries));
        } catch (RuntimeException ignored) { }
        return k;
    }

    @Override public boolean equals(Object obj) {
        if (!(obj instanceof ToolFacts o)) return false;
        return grade == o.grade && uses == o.uses && perCraft == o.perCraft && perBlock == o.perBlock
                && copies == o.copies && left == o.left && max == o.max && charge == o.charge
                && electric == o.electric && Objects.equals(material,o.material) && Objects.equals(name,o.name);
    }
    @Override public int hashCode() {
        return Objects.hash(material,name,grade,uses,perCraft,perBlock,copies,left,max,charge,electric);
    }
}
