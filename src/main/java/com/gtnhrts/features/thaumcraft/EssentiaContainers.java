package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import static com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.EMPTY_JAR_ID;
import static com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.FILLED_JAR_ID;

/** TC4 的玻璃安瓿每次取 8 点，普通源质罐可取零头并续装同种源质。 */
final class EssentiaContainers {
    static final int JAR_CAPACITY = 64, PHIAL_CAPACITY = 8;
    static final String PHIAL_ID = "Thaumcraft:ItemEssence";
    static final ItemKey JAR = ItemKey.of(EMPTY_JAR_ID, 0, "Warded Jar");
    static final ItemKey PHIAL = ItemKey.of(PHIAL_ID, 0, "Glass Phial");

    record Vessel(int slot, boolean phial, int contents) {
        int transfer(int available) {
            if (phial) return available >= PHIAL_CAPACITY ? PHIAL_CAPACITY : 0;
            return Math.min(available, JAR_CAPACITY - contents);
        }
    }

    private EssentiaContainers() {}

    static boolean matches(ItemStack s, String id, int meta) {
        return s != null && s.stackSize > 0 && s.getItemDamage() == meta
                && id.equalsIgnoreCase(ItemKeyAdapter.getCachedRegistryId(s.getItem()));
    }

    static boolean ordinary(ItemStack stack, ItemKey type) {
        return matches(stack, type.registryId, type.meta)
                && (!stack.hasTagCompound() || stack.getTagCompound().hasNoTags());
    }

    static int emptySlot(ItemStack[] inv, ItemKey type) {
        for (int i = 0; i < inv.length; i++) if (ordinary(inv[i], type)) return i;
        return -1;
    }

    static int count(ItemStack[] inv, ItemKey type) {
        int count = 0;
        for (ItemStack stack : inv) if (ordinary(stack, type)) count += stack.stackSize;
        return count;
    }

    static int singleAspect(NBTTagCompound nbt, String tag) {
        if (nbt == null || nbt.getTagList("Aspects", 10).tagCount() != 1) return 0;
        String filter = nbt.getString("AspectFilter");
        if (!filter.isEmpty() && !tag.equalsIgnoreCase(filter)) return 0;
        return ThaumcraftMagicBridge.readFilledJarAspectsFromNbt(nbt).getOrDefault(tag, 0);
    }

    static int countUnits(ItemStack[] inv, String tag, boolean phial) {
        int sum = 0;
        for (ItemStack s : inv) {
            if (!matches(s, phial ? PHIAL_ID : FILLED_JAR_ID, phial ? 1 : 0)) continue;
            int units = singleAspect(s.getTagCompound(), tag);
            if (phial ? units == PHIAL_CAPACITY : units <= JAR_CAPACITY) sum += units * s.stackSize;
        }
        return sum;
    }

    static boolean fitsPhials(int amount, boolean forMatrix) {
        return !forMatrix && amount >= PHIAL_CAPACITY && amount % PHIAL_CAPACITY == 0;
    }

    static boolean phialBeforeRefill(int amount, boolean forMatrix, int roomInJars) {
        // 例：10 点，已有罐剩 3 格。先取 8 点再续装 2 点，不会留下必须再开一只罐的 7 点。
        return !forMatrix && amount >= PHIAL_CAPACITY && roomInJars < amount
                && roomInJars >= amount % PHIAL_CAPACITY;
    }

    static Vessel choose(ItemStack[] inv, String tag, int amount, boolean forMatrix) {
        Vessel partial = null;
        int roomInJars = 0;
        for (int i = 0; i < inv.length; i++) {
            ItemStack s = inv[i];
            // 不能使用虚空罐（metadata 3），也不能重写改名、附魔或其他模组标记的物品。
            if (!matches(s, FILLED_JAR_ID, 0) || s.stackSize != 1 || !s.hasTagCompound()) continue;
            NBTTagCompound nbt = s.getTagCompound();
            if (nbt.func_150296_c().size() > (nbt.hasKey("AspectFilter") ? 2 : 1)) continue;
            int units = singleAspect(nbt, tag);
            if (units <= 0 || units >= JAR_CAPACITY) continue;
            Vessel v = new Vessel(i, false, units);
            if (v.transfer(amount) == amount) return v;
            roomInJars += v.transfer(amount);
            if (partial == null || v.transfer(amount) > partial.transfer(amount)) partial = v;
        }
        if (phialBeforeRefill(amount, forMatrix, roomInJars)) {
            int phial = emptySlot(inv, PHIAL);
            if (phial >= 0) return new Vessel(phial, true, 0);
        }
        if (partial != null) return partial;
        int jar = emptySlot(inv, JAR);
        return jar < 0 ? null : new Vessel(jar, false, 0);
    }

    static boolean hasRoom(ItemStack[] inv, Vessel vessel, String tag) {
        if (vessel.contents > 0) return true;
        for (ItemStack stack : inv) {
            if (stack == null) return true;
            if (vessel.phial && matches(stack, PHIAL_ID, 1) && stack.stackSize < stack.getMaxStackSize()
                    && stack.hasTagCompound() && stack.getTagCompound().equals(
                        ThaumcraftMagicBridge.buildFilledJarNbtFromSuffix("#jar=" + tag + "=" + PHIAL_CAPACITY))) return true;
        }
        // TC4 在清除手中最后一个空容器之前就尝试放入成品，满包时会把成品扔到地上。
        return false;
    }
}
