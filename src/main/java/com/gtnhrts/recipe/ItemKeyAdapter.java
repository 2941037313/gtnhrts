package com.gtnhrts.recipe;

import com.gtnhrts.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import gregtech.api.util.GTUtility;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Converts between MC 1.7.10 {@link ItemStack}s / {@link FluidStack}s and pure {@link ItemKey}s.
 */
public final class ItemKeyAdapter {
    private static volatile boolean ae2fcReflectInit;
    private static java.lang.reflect.Method mAe2fcGetFluidStack;

    private static final ConcurrentHashMap<Item, String> ITEM_REGISTRY_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Item, Set<String>> ORE_TAGS_META0_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<OreCacheKey, Set<String>> ORE_TAGS_CACHE = new ConcurrentHashMap<>();
    private static volatile ItemKey cachedUniversalFluidCellKey;

    private static final class OreCacheKey {
        final Item item;
        final int meta;
        final int hash;

        OreCacheKey(Item item, int meta) {
            this.item = item;
            this.meta = meta;
            this.hash = 31 * System.identityHashCode(item) + meta;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof OreCacheKey)) return false;
            OreCacheKey that = (OreCacheKey) o;
            return this.meta == that.meta && this.item == that.item;
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    /**
     * Pure-Java headless-safe matching helpers for solid items, fluids, wildcard metadata,
     * fluid containers, and OreDictionary recipe outputs (zero Minecraft dependencies).
     */
    public static final class MatchLogic {
        private MatchLogic() {}

        public static String extractFluidNameFromKey(ItemKey key) {
            if (key == null || key.registryId == null) return null;
            if (key.isFluid()) return normalizeFluidName(key.getFluidName());
            if (key.isSmelteryFluid()) return normalizeFluidName(key.getSmelteryFluidName());
            int idx = key.registryId.indexOf("#fluid=");
            if (idx >= 0) {
                return normalizeFluidName(key.registryId.substring(idx + "#fluid=".length()));
            }
            return null;
        }

        public static String normalizeFluidName(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            int len = raw.length();
            boolean alreadyClean = !raw.startsWith(ItemKey.FLUID_PREFIX)
                    && !raw.startsWith(ItemKey.SMELTERY_FLUID_PREFIX)
                    && raw.charAt(0) > ' '
                    && raw.charAt(len - 1) > ' ';
            if (alreadyClean) {
                for (int i = 0; i < len; i++) {
                    char c = raw.charAt(i);
                    if (c >= 'A' && c <= 'Z') {
                        alreadyClean = false;
                        break;
                    }
                }
                if (alreadyClean) return raw;
            }
            String s = raw.trim().toLowerCase(Locale.ROOT);
            if (s.startsWith(ItemKey.FLUID_PREFIX)) s = s.substring(ItemKey.FLUID_PREFIX.length());
            if (s.startsWith(ItemKey.SMELTERY_FLUID_PREFIX)) s = s.substring(ItemKey.SMELTERY_FLUID_PREFIX.length());
            return s.isEmpty() ? null : s;
        }

        public static int normalizeMeta(int rawMeta, boolean isDamageableNoSubtypes) {
            if (rawMeta < 0 || rawMeta == ItemKey.WILDCARD_META || isDamageableNoSubtypes) {
                return ItemKey.WILDCARD_META;
            }
            return rawMeta;
        }

        public static boolean metasMatch(int candMeta, int targetMeta) {
            int cm = candMeta < 0 ? ItemKey.WILDCARD_META : candMeta;
            int tm = targetMeta < 0 ? ItemKey.WILDCARD_META : targetMeta;
            return cm == ItemKey.WILDCARD_META || tm == ItemKey.WILDCARD_META || cm == tm;
        }

        /**
         * Zero-allocation check whether {@code targetReg} has {@code baseReg} as its exact item registry ID
         * (either identical, or followed immediately by a {@code '#'} NBT/fluid discriminator suffix).
         */
        public static boolean hasMatchingBaseRegistry(String baseReg, String targetReg) {
            if (baseReg == null || targetReg == null) return false;
            int baseLen = baseReg.length();
            int targetLen = targetReg.length();
            if (targetLen == baseLen) {
                return baseReg.equals(targetReg);
            }
            if (targetLen > baseLen && targetReg.charAt(baseLen) == '#') {
                return targetReg.regionMatches(0, baseReg, 0, baseLen);
            }
            return false;
        }

        /**
         * Zero-allocation solid/container fast-path matcher equivalent to {@code matchesKey(actual, target)}
         * without constructing an {@link ItemKey}, formatting localized display names, or querying OreDictionary.
         */
        public static boolean matchesSolidFast(String baseReg,
                                               int normalizedMeta,
                                               String rawFluidSuffix,
                                               String ticSignature,
                                               ItemKey target) {
            if (baseReg == null || target == null || target.isFluid() || target.isSmelteryFluid()) {
                return false;
            }
            if (!hasMatchingBaseRegistry(baseReg, target.registryId)) {
                return false;
            }
            int effMeta = (ticSignature != null && !ticSignature.isEmpty()) ? 0 : normalizedMeta;
            if (!metasMatch(effMeta, target.meta)) {
                return false;
            }
            int baseLen = baseReg.length();
            String targetReg = target.registryId;
            if ((ticSignature == null || ticSignature.isEmpty()) && (rawFluidSuffix == null || rawFluidSuffix.isEmpty())) {
                return targetReg.length() == baseLen;
            }
            if (ticSignature == null || ticSignature.isEmpty()) {
                int flLen = rawFluidSuffix.length();
                if (targetReg.length() != baseLen + 7 + flLen) return false;
                if (!targetReg.regionMatches(baseLen, "#fluid=", 0, 7)) return false;
                boolean asciiOnly = true;
                for (int i = 0; i < flLen; i++) {
                    if (rawFluidSuffix.charAt(i) > 127) {
                        asciiOnly = false;
                        break;
                    }
                }
                if (asciiOnly) {
                    return targetReg.regionMatches(true, baseLen + 7, rawFluidSuffix, 0, flLen);
                }
                return targetReg.substring(baseLen + 7).equals(rawFluidSuffix.toLowerCase(Locale.ROOT));
            }
            String fullReg = baseReg + ticSignature;
            if (rawFluidSuffix != null && !rawFluidSuffix.isEmpty()) {
                fullReg = fullReg + "#fluid=" + rawFluidSuffix.toLowerCase(Locale.ROOT);
            }
            return fullReg.equals(targetReg);
        }

        public static boolean matchesKey(ItemKey candidate, ItemKey target) {
            if (candidate == null || target == null) return false;
            if (target.isFluid() || target.isSmelteryFluid()) {
                String wantFluid = extractFluidNameFromKey(target);
                String candFluid = extractFluidNameFromKey(candidate);
                return wantFluid != null && wantFluid.equals(candFluid);
            }
            if (candidate.matches(target)) return true;
            if (candidate.registryId.equals(target.registryId)) {
                return metasMatch(candidate.meta, target.meta);
            }
            return false;
        }

        /**
         * Recipe-output match used by NEI {@code [S]} resolution: accepts exact/wildcard key matches,
         * fluid equivalence (fluid cells, GT {@code ItemFluidDisplay}, {@code ae2fc:fluid_drop}, {@code GTRecipe.mFluidOutputs}),
         * and specific shared OreDictionary material tags (e.g. unified GT vs vanilla/mod ingots/dusts/blocks).
         */
        public static boolean matchesRecipeOutput(ItemKey output, ItemKey target) {
            if (matchesKey(output, target)) return true;
            if (output == null || target == null) return false;
            if (output.isFluid() || target.isFluid() || output.isSmelteryFluid() || target.isSmelteryFluid()) {
                return false;
            }
            if (output.oreTags.isEmpty() || target.oreTags.isEmpty()) return false;
            for (String tag : output.oreTags) {
                if (isSpecificMaterialOreTag(tag) && target.oreTags.contains(tag)) {
                    return true;
                }
            }
            return false;
        }

        public static boolean isSpecificMaterialOreTag(String tag) {
            if (tag == null || tag.length() < 4) return false;
            if (tag.startsWith("craftingTool") || tag.startsWith("any") || tag.startsWith("dye")) return false;
            if ("item".equals(tag) || "block".equals(tag) || "ore".equals(tag)) return false;
            return true;
        }
    }

    private ItemKeyAdapter() {}

    /** Thread-safe O(1) cached lookup of {@code GameData.getItemRegistry().getNameForObject(item)}. */
    public static String getCachedRegistryId(Item item) {
        if (item == null) return "";
        String cached = ITEM_REGISTRY_CACHE.get(item);
        if (cached != null) return cached;
        String regName = null;
        try {
            regName = GameData.getItemRegistry().getNameForObject(item);
        } catch (Throwable ignored) {}
        if (regName != null && !regName.isEmpty()) {
            ITEM_REGISTRY_CACHE.putIfAbsent(item, regName);
            return regName;
        }
        return "item:" + Item.getIdFromItem(item);
    }

    private static Set<String> getCachedOreTags(Item item, int normalizedMeta, ItemStack stack) {
        int probeMeta = normalizedMeta == ItemKey.WILDCARD_META ? 0 : normalizedMeta;
        if (probeMeta == 0) {
            Set<String> cached0 = ORE_TAGS_META0_CACHE.get(item);
            if (cached0 != null) return cached0;
            Set<String> resolved0 = resolveOreTagsUncached(item, 0, normalizedMeta == ItemKey.WILDCARD_META ? null : stack);
            ORE_TAGS_META0_CACHE.putIfAbsent(item, resolved0);
            return resolved0;
        }
        OreCacheKey key = new OreCacheKey(item, probeMeta);
        Set<String> cached = ORE_TAGS_CACHE.get(key);
        if (cached != null) return cached;
        Set<String> resolved = resolveOreTagsUncached(item, probeMeta, stack);
        ORE_TAGS_CACHE.putIfAbsent(key, resolved);
        return resolved;
    }

    private static Set<String> resolveOreTagsUncached(Item item, int probeMeta, ItemStack existingStack) {
        try {
            ItemStack probeStack = existingStack != null ? existingStack : new ItemStack(item, 1, probeMeta);
            int[] ids = OreDictionary.getOreIDs(probeStack);
            if (ids != null && ids.length > 0) {
                Set<String> tags = new LinkedHashSet<>(ids.length * 2);
                for (int id : ids) {
                    tags.add(OreDictionary.getOreName(id));
                }
                return Collections.unmodifiableSet(tags);
            }
        } catch (Throwable ignored) {}
        return Collections.emptySet();
    }

    public static ItemKey fromFluid(FluidStack fs) {
        if (fs == null || fs.getFluid() == null) return null;
        return fromFluid(fs.getFluid());
    }

    public static ItemKey fromFluid(Fluid fluid) {
        if (fluid == null || fluid.getName() == null) return null;
        String disp;
        try {
            disp = fluid.getLocalizedName(new FluidStack(fluid, 1));
            if (disp == null || disp.isEmpty()) disp = fluid.getName();
        } catch (Throwable t) {
            disp = fluid.getName();
        }
        return ItemKey.fluid(fluid.getName(), disp);
    }

    public static ItemKey fromSmelteryFluid(FluidStack fs) {
        if (fs == null || fs.getFluid() == null) return null;
        return fromSmelteryFluid(fs.getFluid());
    }

    public static ItemKey fromSmelteryFluid(Fluid fluid) {
        if (fluid == null || fluid.getName() == null) return null;
        String disp;
        try {
            disp = fluid.getLocalizedName(new FluidStack(fluid, 1));
            if (disp == null || disp.isEmpty()) disp = fluid.getName();
        } catch (Throwable t) {
            disp = fluid.getName();
        }
        return ItemKey.smelteryFluid(fluid.getName(),
                disp + com.gtnhrts.client.RtsI18n.tr("gtnhrts.smeltery_fluid_suffix", " [Smeltery]"));
    }

    public static FluidStack toFluidStack(ItemKey key, int amount) {
        if (key == null || amount <= 0) return null;
        String fname = key.isFluid() ? key.getFluidName()
                : (key.isSmelteryFluid() ? key.getSmelteryFluidName() : null);
        if (fname == null) return null;
        Fluid f = FluidRegistry.getFluid(fname);
        return f != null ? new FluidStack(f, amount) : null;
    }

    /**
     * Extracts the contained FluidStack (per single item in the stack) from any Forge/IC2/GT fluid container,
     * or null if empty or not a fluid container.
     */
    public static FluidStack getContainedFluid(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        if (item instanceof IFluidContainerItem) {
            try {
                FluidStack fs = ((IFluidContainerItem) item).getFluid(stack);
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    return fs;
                }
                return null;
            } catch (Throwable ignored) {}
        }
        FluidStack regFs = FluidContainerRegistry.getFluidForFilledItem(stack);
        if (regFs != null && regFs.getFluid() != null && regFs.amount > 0) {
            return regFs;
        }
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                FluidStack gtFs = GTUtility.getFluidForFilledItem(stack, true);
                if (gtFs != null && gtFs.getFluid() != null && gtFs.amount > 0) {
                    return gtFs;
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
        return null;
    }

    /**
     * Extracts the represented {@link FluidStack} from virtual fluid display stacks used in GTNH NEI &amp; AE2FC:
     * GregTech {@code ItemFluidDisplay} and AE2FluidCraft {@code ae2fc:fluid_drop}.
     * Note: display stacks may legitimately carry {@code amount == 0} (e.g. {@code GTUtility.getFluidDisplayStack(fs, false)}).
     */
    public static FluidStack getDisplayFluid(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                FluidStack gtDisp = GTUtility.getFluidFromDisplayStack(stack);
                if (gtDisp != null && gtDisp.getFluid() != null) {
                    return gtDisp;
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
        Item item = stack.getItem();
        String regName = getCachedRegistryId(item);
        if ("ae2fc:fluid_drop".equals(regName) || item.getClass().getName().endsWith("ItemFluidDrop")) {
            if (stack.hasTagCompound() && stack.getTagCompound().hasKey("Fluid", 8)) {
                String fname = stack.getTagCompound().getString("Fluid");
                if (fname != null && !fname.isEmpty()) {
                    Fluid f = FluidRegistry.getFluid(fname);
                    if (f != null) {
                        return new FluidStack(f, Math.max(1, stack.stackSize));
                    }
                }
            }
            if (!ae2fcReflectInit) {
                ae2fcReflectInit = true;
                try {
                    Class<?> dropCls = Class.forName("com.glodblock.github.common.item.ItemFluidDrop");
                    mAe2fcGetFluidStack = dropCls.getMethod("getFluidStack", ItemStack.class);
                } catch (Throwable ignored) {}
            }
            if (mAe2fcGetFluidStack != null) {
                try {
                    Object res = mAe2fcGetFluidStack.invoke(null, stack);
                    if (res instanceof FluidStack && ((FluidStack) res).getFluid() != null) {
                        return (FluidStack) res;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /**
     * Returns the contained physical fluid (if {@code amount > 0}) OR the virtual display fluid
     * (GT {@code ItemFluidDisplay} / {@code ae2fc:fluid_drop}).
     */
    public static FluidStack getFluidOrDisplayFluid(ItemStack stack) {
        FluidStack contained = getContainedFluid(stack);
        if (contained != null && contained.getFluid() != null && contained.amount > 0) {
            return contained;
        }
        return getDisplayFluid(stack);
    }

    /**
     * Converts an NEI/recipe {@link ItemStack} into a canonical {@link ItemKey}, mapping virtual fluid display stacks
     * (GT {@code ItemFluidDisplay} &amp; {@code ae2fc:fluid_drop}) directly to {@code fluid:<name>}.
     */
    public static ItemKey fromRecipeOrNeiStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        FluidStack disp = getDisplayFluid(stack);
        if (disp != null && disp.getFluid() != null) {
            return fromFluid(disp);
        }
        return fromStack(stack);
    }

    /**
     * True if {@code stack} is an EMPTY fluid container capable of accepting fluid (e.g., IC2 Universal Fluid Cell,
     * GT Empty Cell, GT Large Fluid Cell, or Vanilla Bucket).
     * Note: GT5u {@code MetaBaseItem} implements {@link IFluidContainerItem} for ALL meta-items (ingots, plates, dusts)
     * with {@code getCapacity(stack) == 0}, so we MUST require {@code getCapacity(stack) > 0}!
     */
    public static boolean isEmptyFluidContainer(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        Item item = stack.getItem();
        if (item instanceof IFluidContainerItem) {
            try {
                IFluidContainerItem fc = (IFluidContainerItem) item;
                if (fc.getCapacity(stack) > 0) {
                    FluidStack fs = fc.getFluid(stack);
                    return fs == null || fs.amount <= 0;
                }
            } catch (Throwable ignored) {}
        }
        return FluidContainerRegistry.isEmptyContainer(stack);
    }

    /**
     * True if {@code stack} supports arbitrary partial-mB fluid storage (e.g., IC2 Universal Fluid Cell, GT Large Fluid Cell).
     */
    public static boolean isPartialFluidContainer(ItemStack stack) {
        if (stack == null || !(stack.getItem() instanceof IFluidContainerItem)) return false;
        try {
            return ((IFluidContainerItem) stack.getItem()).getCapacity(stack) > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int getContainerCapacity(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return 0;
        if (stack.getItem() instanceof IFluidContainerItem) {
            try {
                return ((IFluidContainerItem) stack.getItem()).getCapacity(stack);
            } catch (Throwable ignored) {}
        }
        return FluidContainerRegistry.BUCKET_VOLUME;
    }

    /**
     * Returns the canonical {@link ItemKey} for an empty IC2 Universal Fluid Cell (preferred because it holds arbitrary partial mB).
     */
    public static ItemKey getUniversalFluidCellKey() {
        ItemKey cached = cachedUniversalFluidCellKey;
        if (cached != null) return cached;
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                ItemStack ufc = gregtech.api.enums.ItemList.Cell_Universal_Fluid.get(1);
                if (ufc != null && ufc.getItem() != null) {
                    ItemKey resolved = fromStack(ufc);
                    if (resolved != null) {
                        cachedUniversalFluidCellKey = resolved;
                        return resolved;
                    }
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
        Item ufc = GameData.getItemRegistry().getObject("IC2:itemFluidCell");
        if (ufc != null) {
            ItemKey resolved = fromStack(new ItemStack(ufc, 1, 0));
            if (resolved != null) {
                cachedUniversalFluidCellKey = resolved;
                return resolved;
            }
        }
        Item gtCell = GameData.getItemRegistry().getObject("gregtech:gt.metaitem.01");
        if (gtCell != null) {
            ItemKey resolved = fromStack(new ItemStack(gtCell, 1, 32405));
            if (resolved != null) {
                cachedUniversalFluidCellKey = resolved;
                return resolved;
            }
        }
        return ItemKey.of("IC2:itemFluidCell", 0,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.item.ufc", "Universal Fluid Cell"));
    }

    public static ItemKey fromStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        String regName = getCachedRegistryId(item);
        int meta = stack.getItemDamage();
        // Bug #114: Forge OreDictionary.WILDCARD_VALUE (32767), negative wildcard meta, and damageable tools match by wildcard meta
        meta = MatchLogic.normalizeMeta(meta, item.isDamageable() && !item.getHasSubtypes());
        // Distinguish Tinkers' Construct tools by their InfiTool material parts (#tic=head,handle[,acc][,extra])!
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
            net.minecraft.nbt.NBTTagCompound infi = stack.getTagCompound().getCompoundTag("InfiTool");
            if (infi.hasKey("Head") && infi.hasKey("Handle")) {
                StringBuilder sig = new StringBuilder("#tic=")
                        .append(infi.getInteger("Head")).append(',')
                        .append(infi.getInteger("Handle"));
                if (infi.hasKey("Accessory")) {
                    sig.append(',').append(infi.getInteger("Accessory"));
                }
                if (infi.hasKey("Extra")) {
                    sig.append(',').append(infi.getInteger("Extra"));
                }
                regName = regName + sig;
                meta = 0;
            }
        }
        boolean hasFluidSuffix = false;
        // Distinguish filled IFluidContainerItem (e.g., IC2 Universal Fluid Cell with NBT fluid) from empty cells!
        if (item instanceof IFluidContainerItem) {
            try {
                FluidStack contained = ((IFluidContainerItem) item).getFluid(stack);
                if (contained != null && contained.getFluid() != null && contained.amount > 0) {
                    regName = regName + "#fluid=" + contained.getFluid().getName().toLowerCase(Locale.ROOT);
                    hasFluidSuffix = true;
                }
            } catch (Throwable ignored) {}
        }
        String displayName;
        try {
            displayName = stack.getDisplayName();
        } catch (Throwable t) {
            displayName = regName;
        }
        Set<String> oreTags = hasFluidSuffix
                ? Collections.emptySet()
                : getCachedOreTags(item, meta, stack);
        return new ItemKey(regName, meta, displayName, oreTags, true);
    }

    /**
     * Zero-allocation hot-path comparison between an in-world/inventory {@link ItemStack} and a target {@link ItemKey}.
     * Avoids {@code stack.getDisplayName()}, {@code OreDictionary.getOreIDs()}, and {@link ItemKey} allocation!
     */
    public static boolean stackMatches(ItemStack stack, ItemKey key) {
        if (stack == null || key == null) return false;
        Item item = stack.getItem();
        if (item == null) return false;
        if (key.isFluid() || key.isSmelteryFluid()) {
            String wantFluid = MatchLogic.extractFluidNameFromKey(key);
            if (wantFluid == null) return false;
            FluidStack fs = getFluidOrDisplayFluid(stack);
            return fs != null && fs.getFluid() != null
                    && fs.getFluid().getName() != null
                    && fs.getFluid().getName().equalsIgnoreCase(wantFluid);
        }
        String baseReg = getCachedRegistryId(item);
        if (!MatchLogic.hasMatchingBaseRegistry(baseReg, key.registryId)) {
            return false;
        }
        String ticSig = null;
        if (stack.hasTagCompound()) {
            net.minecraft.nbt.NBTTagCompound tag = stack.getTagCompound();
            if (tag != null && tag.hasKey("InfiTool")) {
                net.minecraft.nbt.NBTTagCompound infi = tag.getCompoundTag("InfiTool");
                if (infi != null && infi.hasKey("Head") && infi.hasKey("Handle")) {
                    StringBuilder sig = new StringBuilder("#tic=")
                            .append(infi.getInteger("Head")).append(',')
                            .append(infi.getInteger("Handle"));
                    if (infi.hasKey("Accessory")) {
                        sig.append(',').append(infi.getInteger("Accessory"));
                    }
                    if (infi.hasKey("Extra")) {
                        sig.append(',').append(infi.getInteger("Extra"));
                    }
                    ticSig = sig.toString();
                }
            }
        }
        int normMeta = ticSig != null
                ? 0
                : MatchLogic.normalizeMeta(stack.getItemDamage(), item.isDamageable() && !item.getHasSubtypes());
        if (!MatchLogic.metasMatch(normMeta, key.meta)) {
            return false;
        }
        String rawFluidName = null;
        if (item instanceof IFluidContainerItem) {
            try {
                FluidStack contained = ((IFluidContainerItem) item).getFluid(stack);
                if (contained != null && contained.getFluid() != null && contained.amount > 0) {
                    rawFluidName = contained.getFluid().getName();
                }
            } catch (Throwable ignored) {}
        }
        return MatchLogic.matchesSolidFast(baseReg, normMeta, rawFluidName, ticSig, key);
    }

    /**
     * Checks whether an NEI recipe output {@link ItemStack} produces {@code target}, tolerating
     * fluid containers, {@code ae2fc:fluid_drop}, GT {@code ItemFluidDisplay}, wildcard meta ({@code 32767}),
     * unrelated display NBT, GT unification, and specific OreDictionary material equivalence.
     */
    public static boolean stackMatchesRecipeOutput(ItemStack stack, ItemKey target) {
        if (stack == null || stack.getItem() == null || target == null) return false;
        if (stackMatches(stack, target)) return true;
        ItemKey outKey = fromRecipeOrNeiStack(stack);
        if (MatchLogic.matchesRecipeOutput(outKey, target)) return true;
        if (GtMachineInspector.isGregTechLoaded() && !target.isFluid() && !target.isSmelteryFluid()) {
            try {
                ItemStack unified = gregtech.api.util.GTOreDictUnificator.get(false, stack);
                if (unified != null && unified != stack) {
                    if (stackMatches(unified, target)) return true;
                    ItemKey uniKey = fromStack(unified);
                    if (MatchLogic.matchesRecipeOutput(uniKey, target)) return true;
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
        return false;
    }

    /**
     * Best-effort reconstruction of an ItemStack from an {@link ItemKey} with an explicit stack size.
     */
    public static ItemStack toStack(ItemKey key, int count) {
        ItemStack stack = toStack(key);
        if (stack != null && count > 0) {
            stack.stackSize = Math.min(count, Math.max(1, stack.getMaxStackSize()));
        }
        return stack;
    }

    /**
     * Best-effort reconstruction of an ItemStack from an {@link ItemKey} for GUI icon & NEI lookup rendering.
     */
    public static ItemStack toStack(ItemKey key) {
        if (key == null || key.registryId == null) return null;
        try {
            if (key.isFluid() || key.isSmelteryFluid()) {
                FluidStack fs = toFluidStack(key, 1000);
                if (fs != null && GtMachineInspector.isGregTechLoaded()) {
                    try {
                        ItemStack display = GTUtility.getFluidDisplayStack(fs, false);
                        if (display != null) return display;
                    } catch (LinkageError | RuntimeException ignored) {}
                }
                return null;
            }
            if (key.registryId.contains("#tic=")) {
                ItemStack tic = com.gtnhrts.tinkers.TinkersRecipeBridge.buildToolStackFromKey(key);
                if (tic != null) return tic;
            }
            String reg = key.registryId;
            String fluidSuffix = null;
            int hashIdx = reg.indexOf('#');
            if (hashIdx > 0) {
                int flIdx = reg.indexOf("#fluid=", hashIdx);
                if (flIdx >= 0) {
                    int nextHash = reg.indexOf('#', flIdx + 7);
                    fluidSuffix = nextHash > 0 ? reg.substring(flIdx + 7, nextHash) : reg.substring(flIdx + 7);
                }
                reg = reg.substring(0, hashIdx);
            }
            Item item = GameData.getItemRegistry().getObject(reg);
            if (item == null && reg.startsWith("item:")) {
                int id = Integer.parseInt(reg.substring(5));
                item = Item.getItemById(id);
            }
            if (item == null) return null;
            int meta = key.meta == ItemKey.WILDCARD_META ? 0 : key.meta;
            ItemStack out = new ItemStack(item, 1, meta);
            if (fluidSuffix != null && !fluidSuffix.isEmpty() && item instanceof IFluidContainerItem) {
                try {
                    IFluidContainerItem fc = (IFluidContainerItem) item;
                    int cap = Math.max(1000, fc.getCapacity(out));
                    Fluid fl = FluidRegistry.getFluid(fluidSuffix);
                    if (fl != null) {
                        fc.fill(out, new FluidStack(fl, cap), true);
                    }
                } catch (Throwable ignored) {}
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Resolves a user query like "minecraft:piston", "ingotBronze", "bronze plate", or "gregtech:gt.metaitem.01:17300"
     * to a concrete {@link ItemKey}.
     */
    public static ItemKey resolveQuery(String query) {
        if (query == null) return null;
        String q = query.trim();
        if (q.isEmpty()) return null;

        // 1. Direct registryId[:meta]
        String regPart = q;
        int explicitMeta = 0;
        boolean hasMeta = false;
        int lastColon = q.lastIndexOf(':');
        if (lastColon > 0 && q.indexOf(':') != lastColon) {
            try {
                explicitMeta = Integer.parseInt(q.substring(lastColon + 1));
                regPart = q.substring(0, lastColon);
                hasMeta = true;
            } catch (NumberFormatException ignored) {}
        }
        Item direct = GameData.getItemRegistry().getObject(regPart);
        if (direct != null) {
            ItemStack sample = new ItemStack(direct, 1, explicitMeta);
            return fromStack(sample);
        }

        // 2. Exact OreDictionary name (e.g. "plateBronze", "ingotCopper", "circuitBasic")
        if (OreDictionary.doesOreNameExist(q)) {
            List<ItemStack> ores = OreDictionary.getOres(q);
            if (ores != null && !ores.isEmpty()) {
                return fromStack(ores.get(0));
            }
        }

        // 3. Fuzzy match against OreDictionary names and registered item display names
        String lower = q.toLowerCase(Locale.ROOT);
        for (String oreName : OreDictionary.getOreNames()) {
            if (oreName.toLowerCase(Locale.ROOT).equals(lower)) {
                List<ItemStack> ores = OreDictionary.getOres(oreName);
                if (ores != null && !ores.isEmpty()) {
                    return fromStack(ores.get(0));
                }
            }
        }

        ItemKey fuzzyMatch = null;
        for (Object obj : GameData.getItemRegistry()) {
            if (!(obj instanceof Item)) continue;
            Item item = (Item) obj;
            List<ItemStack> subItems = new ArrayList<>();
            try {
                if (item.getHasSubtypes()) {
                    item.getSubItems(item, null, subItems);
                } else {
                    subItems.add(new ItemStack(item, 1, hasMeta ? explicitMeta : 0));
                }
            } catch (Throwable ignored) {
                subItems.add(new ItemStack(item, 1, 0));
            }
            for (ItemStack s : subItems) {
                if (s == null || s.getItem() == null) continue;
                try {
                    String name = s.getDisplayName();
                    if (name == null) continue;
                    String nameLower = name.toLowerCase(Locale.ROOT);
                    if (nameLower.equals(lower)) {
                        return fromStack(s);
                    }
                    if (fuzzyMatch == null && nameLower.contains(lower)) {
                        fuzzyMatch = fromStack(s);
                    }
                } catch (Throwable ignored) {}
            }
        }
        return fuzzyMatch;
    }
}
