package com.gtnhrts.compat.thaumcraft;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.fluids.FluidTank;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 神秘时代 4（Thaumcraft 4.2.3.5）坩埚炼金、注魔祭坛、源质罐与炼金炉纯客户端可选反射桥接。
 *
 * <p>零硬依赖：未安装 Thaumcraft 4 时静默不可用，不影响启动与单测。</p>
 */
public final class ThaumcraftMagicBridge {
    public static final String EMPTY_JAR_ID = "Thaumcraft:blockJar";
    public static final String FILLED_JAR_ID = "Thaumcraft:BlockJarFilledItem";
    public static final String JAR_KEY_PREFIX = "#jar=";
    public static final String WAND_ID = "Thaumcraft:WandCasting";
    public static final int CRUCIBLE_MIN_BOIL_HEAT = 151;
    public static final int CRUCIBLE_WATER_PER_CRAFT_MB = 50;

    private static final Object LOCK = new Object();
    private static volatile boolean init;
    private static volatile boolean available;

    private static Method mGetCraftingRecipes;
    private static Method mIsResearchComplete;
    private static Method mGetObjectAspects;
    private static Method mGetBonusObjectTag;
    private static Method mAspectGetTag;
    private static Method mAspectListGetAspects;
    private static Method mAspectListGetAmount;

    private static Class<?> clsCrucibleRecipe;
    private static Field fCrucibleKey;
    private static Field fCrucibleCatalyst;
    private static Field fCrucibleAspects;
    private static Method mCrucibleGetOutput;

    private static Class<?> clsInfusionRecipe;
    private static Method mInfusionGetResearch;
    private static Method mInfusionGetInput;
    private static Method mInfusionGetComponents;
    private static Method mInfusionGetOutput;
    private static Method mInfusionGetAspects;
    private static Method mInfusionGetInstability;

    private static Class<?> clsTileCrucible;
    private static Field fCrucibleHeat;
    private static Field fCrucibleTileAspects;
    private static Field fCrucibleTank;

    private static Class<?> clsTileMatrix;
    private static Field fMatrixActive;
    private static Field fMatrixCrafting;
    private static Field fMatrixSymmetry;
    private static Field fMatrixInstability;
    private static Field fMatrixRecipeEssentia;

    private static Class<?> clsTilePedestal;
    private static Class<?> clsTileJarFillable;
    private static Class<?> clsTileJarVoid;
    private static Field fJarAspect;
    private static Field fJarAspectFilter;
    private static Field fJarAmount;
    private static Field fJarMaxAmount;

    private static Class<?> clsTileAlembic;
    private static Field fAlembicAspect;
    private static Field fAlembicAmount;
    private static Field fAlembicMaxAmount;
    private static Field fAlembicAboveFurnace;

    private static Class<?> clsTileAlchemyFurnace;
    private static Method mFurnaceIsBurning;
    private static Field fFurnaceVis;

    private static Class<?> clsItemWandCasting;

    public static final class CrucibleRecipeInfo {
        public final String id;
        public final String researchKey;
        public final List<ItemKey> catalysts;
        public final ItemKey output;
        public final int outputCount;
        public final Map<String, Integer> aspects;
        public final boolean duplicationLike;

        public CrucibleRecipeInfo(String id, String researchKey, List<ItemKey> catalysts,
                                  ItemKey output, int outputCount, Map<String, Integer> aspects,
                                  boolean duplicationLike) {
            this.id = id != null ? id : "";
            this.researchKey = researchKey != null ? researchKey : "";
            this.catalysts = catalysts == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(catalysts));
            this.output = output;
            this.outputCount = Math.max(1, outputCount);
            this.aspects = aspects == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(aspects));
            this.duplicationLike = duplicationLike;
        }

        public String aspectsSummary() {
            if (aspects.isEmpty()) return "-";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Integer> e : aspects.entrySet()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(e.getKey()).append("×").append(e.getValue());
            }
            return sb.toString();
        }
    }

    public static final class InfusionRecipeInfo {
        public final String id;
        public final String researchKey;
        public final ItemKey centralInput;
        public final List<ItemKey> components;
        public final ItemKey output;
        public final String outputNbt;
        public final int outputCount;
        public final Map<String, Integer> aspects;
        public final int instability;

        public InfusionRecipeInfo(String id, String researchKey, ItemKey centralInput,
                                  List<ItemKey> components, ItemKey output, int outputCount,
                                  Map<String, Integer> aspects, int instability) {
            this(id, researchKey, centralInput, components, output, "", outputCount, aspects, instability);
        }

        public InfusionRecipeInfo(String id, String researchKey, ItemKey centralInput,
                                  List<ItemKey> components, ItemKey output, String outputNbt, int outputCount,
                                  Map<String, Integer> aspects, int instability) {
            this.id = id != null ? id : "";
            this.researchKey = researchKey != null ? researchKey : "";
            this.centralInput = centralInput;
            this.components = components == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(components));
            this.output = output;
            this.outputNbt = outputNbt != null ? outputNbt : "";
            this.outputCount = Math.max(1, outputCount);
            this.aspects = aspects == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(aspects));
            this.instability = Math.max(0, instability);
        }

        public String aspectsSummary() {
            if (aspects.isEmpty()) return "-";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Integer> e : aspects.entrySet()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(e.getKey()).append("×").append(e.getValue());
            }
            return sb.toString();
        }
    }

    public static final class CrucibleSnapshot {
        public final BlockPos3 pos;
        public final int heat;
        public final int waterMb;
        public final int tankCapacity;
        public final Map<String, Integer> aspects;

        public CrucibleSnapshot(BlockPos3 pos, int heat, int waterMb, int tankCapacity, Map<String, Integer> aspects) {
            this.pos = pos;
            this.heat = heat;
            this.waterMb = Math.max(0, waterMb);
            this.tankCapacity = Math.max(1000, tankCapacity);
            this.aspects = aspects == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(aspects));
        }

        public boolean isBoiling() {
            return heat > 150;
        }

        public int totalAspects() {
            int sum = 0;
            for (int v : aspects.values()) sum += Math.max(0, v);
            return sum;
        }
    }

    public static final class MatrixSnapshot {
        public final BlockPos3 pos;
        public final boolean active;
        public final boolean crafting;
        public final int symmetry;
        public final int instability;
        public final Map<String, Integer> remainingEssentia;

        public MatrixSnapshot(BlockPos3 pos, boolean active, boolean crafting, int symmetry,
                              int instability, Map<String, Integer> remainingEssentia) {
            this.pos = pos;
            this.active = active;
            this.crafting = crafting;
            this.symmetry = symmetry;
            this.instability = instability;
            this.remainingEssentia = remainingEssentia == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(remainingEssentia));
        }
    }

    public static final class PedestalSnapshot {
        public final BlockPos3 pos;
        public final ItemKey item;
        public final String itemNbt;

        public PedestalSnapshot(BlockPos3 pos, ItemKey item) {
            this(pos, item, "");
        }

        public PedestalSnapshot(BlockPos3 pos, ItemKey item, String itemNbt) {
            this.pos = pos;
            this.item = item;
            this.itemNbt = itemNbt != null ? itemNbt : "";
        }

        public boolean isEmpty() {
            return item == null;
        }
    }

    public static final class JarSnapshot {
        public final BlockPos3 pos;
        public final String aspectTag;
        public final int amount;
        public final int maxAmount;
        public final boolean isVoid;
        public final String filterTag;

        public JarSnapshot(BlockPos3 pos, String aspectTag, int amount, int maxAmount,
                           boolean isVoid, String filterTag) {
            this.pos = pos;
            this.aspectTag = aspectTag != null ? aspectTag : "";
            this.amount = Math.max(0, amount);
            this.maxAmount = Math.max(1, maxAmount);
            this.isVoid = isVoid;
            this.filterTag = filterTag != null ? filterTag : "";
        }
    }

    public static final class AlembicSnapshot {
        public final BlockPos3 pos;
        public final String aspectTag;
        public final int amount;
        public final int maxAmount;
        public final boolean aboveFurnace;

        public AlembicSnapshot(BlockPos3 pos, String aspectTag, int amount, int maxAmount, boolean aboveFurnace) {
            this.pos = pos;
            this.aspectTag = aspectTag != null ? aspectTag : "";
            this.amount = Math.max(0, amount);
            this.maxAmount = Math.max(1, maxAmount);
            this.aboveFurnace = aboveFurnace;
        }
    }

    public static final class AlchemyFurnaceSnapshot {
        public final BlockPos3 pos;
        public final boolean burning;
        public final int bufferedVis;

        public AlchemyFurnaceSnapshot(BlockPos3 pos, boolean burning, int bufferedVis) {
            this.pos = pos;
            this.burning = burning;
            this.bufferedVis = Math.max(0, bufferedVis);
        }
    }

    private ThaumcraftMagicBridge() {}

    private static void initReflection() {
        if (init) return;
        synchronized (LOCK) {
            if (init) return;
            try {
                Class<?> clsApi = Class.forName("thaumcraft.api.ThaumcraftApi");
                Class<?> clsHelper = Class.forName("thaumcraft.api.ThaumcraftApiHelper");
                Class<?> clsAspect = Class.forName("thaumcraft.api.aspects.Aspect");
                Class<?> clsAspectList = Class.forName("thaumcraft.api.aspects.AspectList");

                mGetCraftingRecipes = clsApi.getMethod("getCraftingRecipes");
                mIsResearchComplete = clsHelper.getMethod("isResearchComplete", String.class, String.class);
                mGetObjectAspects = clsHelper.getMethod("getObjectAspects", ItemStack.class);
                try {
                    mGetBonusObjectTag = clsHelper.getMethod("getBonusObjectTag", ItemStack.class, clsAspectList);
                } catch (Throwable ignored) {
                    mGetBonusObjectTag = null;
                }
                mAspectGetTag = clsAspect.getMethod("getTag");
                mAspectListGetAspects = clsAspectList.getMethod("getAspects");
                mAspectListGetAmount = clsAspectList.getMethod("getAmount", clsAspect);

                clsCrucibleRecipe = Class.forName("thaumcraft.api.crafting.CrucibleRecipe");
                fCrucibleKey = clsCrucibleRecipe.getField("key");
                fCrucibleCatalyst = clsCrucibleRecipe.getField("catalyst");
                fCrucibleAspects = clsCrucibleRecipe.getField("aspects");
                mCrucibleGetOutput = clsCrucibleRecipe.getMethod("getRecipeOutput");

                clsInfusionRecipe = Class.forName("thaumcraft.api.crafting.InfusionRecipe");
                mInfusionGetResearch = clsInfusionRecipe.getMethod("getResearch");
                mInfusionGetInput = clsInfusionRecipe.getMethod("getRecipeInput");
                mInfusionGetComponents = clsInfusionRecipe.getMethod("getComponents");
                mInfusionGetOutput = clsInfusionRecipe.getMethod("getRecipeOutput");
                mInfusionGetAspects = clsInfusionRecipe.getMethod("getAspects");
                mInfusionGetInstability = clsInfusionRecipe.getMethod("getInstability");

                clsTileCrucible = Class.forName("thaumcraft.common.tiles.TileCrucible");
                fCrucibleHeat = clsTileCrucible.getField("heat");
                fCrucibleTileAspects = clsTileCrucible.getField("aspects");
                fCrucibleTank = clsTileCrucible.getField("tank");

                clsTileMatrix = Class.forName("thaumcraft.common.tiles.TileInfusionMatrix");
                fMatrixActive = clsTileMatrix.getField("active");
                fMatrixCrafting = clsTileMatrix.getField("crafting");
                fMatrixSymmetry = clsTileMatrix.getField("symmetry");
                fMatrixInstability = clsTileMatrix.getField("instability");
                try {
                    fMatrixRecipeEssentia = clsTileMatrix.getDeclaredField("recipeEssentia");
                    fMatrixRecipeEssentia.setAccessible(true);
                } catch (Throwable ignored) {
                    fMatrixRecipeEssentia = null;
                }

                clsTilePedestal = Class.forName("thaumcraft.common.tiles.TilePedestal");
                clsTileJarFillable = Class.forName("thaumcraft.common.tiles.TileJarFillable");
                try {
                    clsTileJarVoid = Class.forName("thaumcraft.common.tiles.TileJarFillableVoid");
                } catch (Throwable ignored) {
                    clsTileJarVoid = null;
                }
                fJarAspect = clsTileJarFillable.getField("aspect");
                fJarAspectFilter = clsTileJarFillable.getField("aspectFilter");
                fJarAmount = clsTileJarFillable.getField("amount");
                fJarMaxAmount = clsTileJarFillable.getField("maxAmount");

                clsTileAlembic = Class.forName("thaumcraft.common.tiles.TileAlembic");
                fAlembicAspect = clsTileAlembic.getField("aspect");
                fAlembicAmount = clsTileAlembic.getField("amount");
                fAlembicMaxAmount = clsTileAlembic.getField("maxAmount");
                fAlembicAboveFurnace = clsTileAlembic.getField("aboveFurnace");

                clsTileAlchemyFurnace = Class.forName("thaumcraft.common.tiles.TileAlchemyFurnace");
                mFurnaceIsBurning = clsTileAlchemyFurnace.getMethod("isBurning");
                try {
                    fFurnaceVis = clsTileAlchemyFurnace.getField("vis");
                } catch (Throwable ignored) {
                    fFurnaceVis = null;
                }

                try {
                    clsItemWandCasting = Class.forName("thaumcraft.common.items.wands.ItemWandCasting");
                } catch (Throwable ignored) {
                    clsItemWandCasting = null;
                }

                available = true;
            } catch (Throwable ignored) {
                available = false;
            } finally {
                init = true;
            }
        }
    }

    public static boolean isAvailable() {
        initReflection();
        return available;
    }

    public static boolean isResearchComplete(String playerName, String researchKey) {
        if (researchKey == null || researchKey.isEmpty()) return true;
        initReflection();
        if (!available || playerName == null || playerName.isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(mIsResearchComplete.invoke(null, playerName, researchKey));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isWand(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        initReflection();
        if (clsItemWandCasting != null && clsItemWandCasting.isInstance(stack.getItem())) return true;
        GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(stack.getItem());
        return uid != null && WAND_ID.equalsIgnoreCase(uid.modId + ":" + uid.name);
    }

    public static boolean isEmptyJar(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(stack.getItem());
        if (uid == null) return false;
        String id = uid.modId + ":" + uid.name;
        return EMPTY_JAR_ID.equalsIgnoreCase(id) && (stack.getItemDamage() == 0 || stack.getItemDamage() == 3);
    }

    public static boolean isFilledJarItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(stack.getItem());
        return uid != null && FILLED_JAR_ID.equalsIgnoreCase(uid.modId + ":" + uid.name);
    }

    /** 读取 {@code Thaumcraft:BlockJarFilledItem} 物品上的 {@code Aspects} NBT 标签（纯 NBT，无需反射）。 */
    public static Map<String, Integer> readFilledJarItemAspects(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) return Collections.emptyMap();
        return readFilledJarAspectsFromNbt(stack.getTagCompound());
    }

    public static Map<String, Integer> readFilledJarAspectsFromNbt(NBTTagCompound tag) {
        if (tag == null || !tag.hasKey("Aspects")) return Collections.emptyMap();
        NBTTagList list = tag.getTagList("Aspects", 10);
        if (list == null || list.tagCount() == 0) return Collections.emptyMap();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound entry = list.getCompoundTagAt(i);
            String key = entry.getString("key");
            int amount = entry.getInteger("amount");
            if (key != null && !key.isEmpty() && amount > 0) {
                out.merge(key.toLowerCase(Locale.ROOT), amount, Integer::sum);
            }
        }
        return out;
    }

    /** 为带源质 NBT 的 TC4 满罐生成稳定的 {@code #jar=aspect=amt[,...]} 键后缀，避免不同源质罐在仓储缓存中被合并。 */
    public static String filledJarKeySuffix(NBTTagCompound tag) {
        Map<String, Integer> aspects = readFilledJarAspectsFromNbt(tag);
        if (aspects.isEmpty()) return "";
        List<String> keys = new ArrayList<>(aspects.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder(JAR_KEY_PREFIX);
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            int amt = aspects.getOrDefault(k, 0);
            if (amt <= 0) continue;
            if (sb.length() > JAR_KEY_PREFIX.length()) sb.append(',');
            sb.append(k).append('=').append(amt);
        }
        return sb.length() > JAR_KEY_PREFIX.length() ? sb.toString() : "";
    }

    /** 从特化满罐键（{@code Thaumcraft:BlockJarFilledItem#jar=potentia=2}）中解析源质与数量。 */
    public static Map<String, Integer> parseFilledJarKeySuffix(String registryIdOrSuffix) {
        if (registryIdOrSuffix == null || registryIdOrSuffix.isEmpty()) return Collections.emptyMap();
        int idx = registryIdOrSuffix.indexOf(JAR_KEY_PREFIX);
        if (idx < 0) return Collections.emptyMap();
        int start = idx + JAR_KEY_PREFIX.length();
        int nextHash = registryIdOrSuffix.indexOf('#', start);
        String body = nextHash > 0 ? registryIdOrSuffix.substring(start, nextHash) : registryIdOrSuffix.substring(start);
        if (body.isEmpty()) return Collections.emptyMap();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String part : body.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1) continue;
            String aspect = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            try {
                int amt = Integer.parseInt(part.substring(eq + 1).trim());
                if (!aspect.isEmpty() && amt > 0) {
                    out.merge(aspect, amt, Integer::sum);
                }
            } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    /** 由 {@code #jar=potentia=2} 键后缀还原 TC4 满罐真实 {@code Aspects} NBT，供 {@code ItemKeyAdapter.toStack} 使用。 */
    public static NBTTagCompound buildFilledJarNbtFromSuffix(String registryIdOrSuffix) {
        Map<String, Integer> aspects = parseFilledJarKeySuffix(registryIdOrSuffix);
        if (aspects.isEmpty()) return null;
        NBTTagCompound tag = new NBTTagCompound();
        NBTTagList list = new NBTTagList();
        for (Map.Entry<String, Integer> e : aspects.entrySet()) {
            NBTTagCompound entry = new NBTTagCompound();
            entry.setString("key", e.getKey());
            entry.setInteger("amount", e.getValue());
            list.appendTag(entry);
        }
        tag.setTag("Aspects", list);
        return tag;
    }

    public static String formatFilledJarAspectsShort(Map<String, Integer> aspects) {
        if (aspects == null || aspects.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : aspects.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey()).append("×").append(e.getValue());
        }
        return sb.toString();
    }

    public static Map<String, Integer> getItemAspects(ItemStack stack) {
        initReflection();
        if (!available || stack == null || stack.getItem() == null) return Collections.emptyMap();
        try {
            Object al = mGetObjectAspects.invoke(null, stack);
            if (mGetBonusObjectTag != null) {
                al = mGetBonusObjectTag.invoke(null, stack, al);
            }
            return extractAspectList(al);
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    private static Map<String, Integer> extractAspectList(Object aspectList) {
        if (aspectList == null || mAspectListGetAspects == null || mAspectListGetAmount == null) {
            return Collections.emptyMap();
        }
        try {
            Object[] aspects = (Object[]) mAspectListGetAspects.invoke(aspectList);
            if (aspects == null || aspects.length == 0) return Collections.emptyMap();
            Map<String, Integer> map = new LinkedHashMap<>();
            for (Object asp : aspects) {
                if (asp == null) continue;
                String tag = (String) mAspectGetTag.invoke(asp);
                int amt = ((Number) mAspectListGetAmount.invoke(aspectList, asp)).intValue();
                if (tag != null && !tag.isEmpty() && amt > 0) {
                    map.merge(tag.toLowerCase(Locale.ROOT), amt, Integer::sum);
                }
            }
            return map;
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
    }

    private static String aspectTag(Object aspectObj) {
        if (aspectObj == null || mAspectGetTag == null) return "";
        try {
            String t = (String) mAspectGetTag.invoke(aspectObj);
            return t != null ? t.toLowerCase(Locale.ROOT) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 读取玩家已解锁的坩埚配方（兼容 catalyst 为单个 ItemStack 或 ArrayList<ItemStack>）。 */
    @SuppressWarnings("unchecked")
    public static List<CrucibleRecipeInfo> getUnlockedCrucibleRecipes(String playerName, boolean includeLocked) {
        initReflection();
        if (!available || mGetCraftingRecipes == null) return Collections.emptyList();
        List<CrucibleRecipeInfo> out = new ArrayList<>();
        try {
            List<?> all = (List<?>) mGetCraftingRecipes.invoke(null);
            if (all == null) return Collections.emptyList();
            int idx = 0;
            for (Object rec : all) {
                if (rec == null || !clsCrucibleRecipe.isInstance(rec)) continue;
                String key = (String) fCrucibleKey.get(rec);
                if (!includeLocked && !isResearchComplete(playerName, key)) continue;
                ItemStack res = (ItemStack) mCrucibleGetOutput.invoke(rec);
                if (res == null || res.getItem() == null) continue;
                ItemKey outKey = ItemKeyAdapter.fromStack(res);
                if (outKey == null) continue;
                List<ItemKey> catalysts = extractCatalystKeys(fCrucibleCatalyst.get(rec));
                if (catalysts.isEmpty()) continue;
                Map<String, Integer> aspects = extractAspectList(fCrucibleAspects.get(rec));
                if (aspects.isEmpty()) continue;
                boolean dup = isDuplicationRecipe(key, catalysts, outKey, res.stackSize);
                String id = "tc4_crucible:" + (idx++) + ":" + (key != null ? key : "") + ":" + outKey.canonicalKey();
                out.add(new CrucibleRecipeInfo(id, key, catalysts, outKey, Math.max(1, res.stackSize), aspects, dup));
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        out.sort(Comparator.comparing((CrucibleRecipeInfo r) -> !r.duplicationLike)
                .thenComparing(r -> r.output.displayName));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<ItemKey> extractCatalystKeys(Object raw) {
        if (raw == null) return Collections.emptyList();
        List<ItemKey> keys = new ArrayList<>();
        if (raw instanceof ItemStack) {
            ItemKey k = ItemKeyAdapter.fromStack((ItemStack) raw);
            if (k != null) keys.add(k);
        } else if (raw instanceof List) {
            for (Object o : (List<?>) raw) {
                if (o instanceof ItemStack) {
                    ItemKey k = ItemKeyAdapter.fromStack((ItemStack) o);
                    if (k != null && !keys.contains(k)) keys.add(k);
                }
            }
        } else if (raw instanceof String) {
            List<ItemStack> ores = OreDictionary.getOres((String) raw);
            if (ores != null) {
                for (ItemStack st : ores) {
                    ItemKey k = ItemKeyAdapter.fromStack(st);
                    if (k != null && !keys.contains(k)) keys.add(k);
                }
            }
        }
        return keys;
    }

    /** 判定是否为倍矿/嬗变类坩埚配方（例如 TRANSIRON / GT_TRANS* 或催化剂与产物同矿辞且产出 > 1）。 */
    public static boolean isDuplicationRecipe(String researchKey, List<ItemKey> catalysts,
                                              ItemKey output, int outputCount) {
        String rk = researchKey != null ? researchKey.toUpperCase(Locale.ROOT) : "";
        if (rk.startsWith("TRANS") || rk.startsWith("GT_TRANS") || rk.contains("DUP")) return true;
        if (outputCount > 1 && catalysts != null && output != null) {
            for (ItemKey cat : catalysts) {
                if (itemsOreEquivalent(cat, output)) return true;
            }
        }
        return false;
    }

    /**
     * 判断两个物品是否等价或同矿辞（处理 GTNH 自动将 Thaumcraft:ItemNugget@0 统一转为 gregtech:gt.metaitem.01@9032 等情况）。
     */
    public static boolean itemsOreEquivalent(ItemKey a, ItemKey b) {
        if (a == null || b == null) return false;
        if (a.matches(b) || b.matches(a)) return true;
        if (!a.oreTags.isEmpty() && !b.oreTags.isEmpty()) {
            for (String tag : a.oreTags) {
                if (tag != null && !tag.isEmpty() && b.oreTags.contains(tag)) return true;
            }
        }
        return false;
    }

    public static String stackNbtSignature(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound() || stack.getTagCompound() == null) return "";
        return stack.getTagCompound().toString();
    }

    /** 读取玩家已解锁且产物为实体 ItemStack 的注魔配方。 */
    @SuppressWarnings("unchecked")
    public static List<InfusionRecipeInfo> getUnlockedInfusionRecipes(String playerName, boolean includeLocked) {
        initReflection();
        if (!available || mGetCraftingRecipes == null) return Collections.emptyList();
        List<InfusionRecipeInfo> out = new ArrayList<>();
        try {
            List<?> all = (List<?>) mGetCraftingRecipes.invoke(null);
            if (all == null) return Collections.emptyList();
            int idx = 0;
            for (Object rec : all) {
                if (rec == null || !clsInfusionRecipe.isInstance(rec)) continue;
                String research = (String) mInfusionGetResearch.invoke(rec);
                if (!includeLocked && !isResearchComplete(playerName, research)) continue;
                Object rawOut = mInfusionGetOutput.invoke(rec);
                if (!(rawOut instanceof ItemStack)) continue;
                ItemStack res = (ItemStack) rawOut;
                if (res.getItem() == null) continue;
                ItemStack center = (ItemStack) mInfusionGetInput.invoke(rec);
                if (center == null || center.getItem() == null) continue;
                ItemKey centerKey = ItemKeyAdapter.fromStack(center);
                ItemKey outKey = ItemKeyAdapter.fromStack(res);
                if (centerKey == null || outKey == null) continue;
                ItemStack[] comps = (ItemStack[]) mInfusionGetComponents.invoke(rec);
                List<ItemKey> compKeys = new ArrayList<>();
                if (comps != null) {
                    for (ItemStack c : comps) {
                        if (c == null || c.getItem() == null) continue;
                        ItemKey ck = ItemKeyAdapter.fromStack(c);
                        if (ck != null) compKeys.add(ck);
                    }
                }
                Map<String, Integer> aspects = extractAspectList(mInfusionGetAspects.invoke(rec));
                int instability = ((Number) mInfusionGetInstability.invoke(rec)).intValue();
                String id = "tc4_infusion:" + (idx++) + ":" + (research != null ? research : "") + ":" + outKey.canonicalKey();
                out.add(new InfusionRecipeInfo(id, research, centerKey, compKeys, outKey,
                        stackNbtSignature(res), Math.max(1, res.stackSize), aspects, instability));
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        out.sort(Comparator.comparingInt((InfusionRecipeInfo r) -> r.instability)
                .thenComparing(r -> r.output.displayName));
        return out;
    }

    public static CrucibleSnapshot readCrucible(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTileCrucible.isInstance(te)) return null;
        try {
            int heat = fCrucibleHeat.getShort(te);
            Map<String, Integer> aspects = extractAspectList(fCrucibleTileAspects.get(te));
            FluidTank tank = (FluidTank) fCrucibleTank.get(te);
            int water = tank != null ? tank.getFluidAmount() : 0;
            int cap = tank != null ? tank.getCapacity() : 1000;
            return new CrucibleSnapshot(pos, heat, water, cap, aspects);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static MatrixSnapshot readMatrix(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTileMatrix.isInstance(te)) return null;
        try {
            boolean active = fMatrixActive.getBoolean(te);
            boolean crafting = fMatrixCrafting.getBoolean(te);
            int symmetry = fMatrixSymmetry.getInt(te);
            int instability = fMatrixInstability.getInt(te);
            Map<String, Integer> rem = fMatrixRecipeEssentia != null
                    ? extractAspectList(fMatrixRecipeEssentia.get(te))
                    : Collections.emptyMap();
            return new MatrixSnapshot(pos, active, crafting, symmetry, instability, rem);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static PedestalSnapshot readPedestal(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTilePedestal.isInstance(te)) return null;
        ItemKey key = null;
        String nbt = "";
        if (te instanceof IInventory) {
            ItemStack st = ((IInventory) te).getStackInSlot(0);
            if (st != null && st.getItem() != null && st.stackSize > 0) {
                key = ItemKeyAdapter.fromStack(st);
                nbt = stackNbtSignature(st);
            }
        }
        return new PedestalSnapshot(pos, key, nbt);
    }

    public static JarSnapshot readJar(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTileJarFillable.isInstance(te)) return null;
        try {
            String tag = aspectTag(fJarAspect.get(te));
            String filter = aspectTag(fJarAspectFilter.get(te));
            int amt = fJarAmount.getInt(te);
            int max = fJarMaxAmount.getInt(te);
            boolean isVoid = clsTileJarVoid != null && clsTileJarVoid.isInstance(te);
            return new JarSnapshot(pos, tag, amt, max, isVoid, filter);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static AlembicSnapshot readAlembic(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTileAlembic.isInstance(te)) return null;
        try {
            String tag = aspectTag(fAlembicAspect.get(te));
            int amt = fAlembicAmount.getInt(te);
            int max = fAlembicMaxAmount.getInt(te);
            boolean above = fAlembicAboveFurnace.getBoolean(te);
            return new AlembicSnapshot(pos, tag, amt, max, above);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static AlchemyFurnaceSnapshot readAlchemyFurnace(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTileAlchemyFurnace.isInstance(te)) return null;
        try {
            boolean burning = Boolean.TRUE.equals(mFurnaceIsBurning.invoke(te));
            // TC4 的方块更新只同步 BurnTime 和 Vis。关窗后 IInventory 仍是上次打开时的快照。
            return new AlchemyFurnaceSnapshot(pos, burning, fFurnaceVis == null ? 0 : fFurnaceVis.getInt(te));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 仅遍历中心半径内已加载区块的 {@code chunkTileEntityMap}（先校验 {@code chunkExists}，绝不强制加载区块），
     * 以兼容 {@code TileAlembic} 等 {@code canUpdate() == false} 而不在 {@code loadedTileEntityList} 中的方块实体。
     */
    @SuppressWarnings("unchecked")
    private static List<TileEntity> collectLoadedChunkTiles(World world, BlockPos3 center, int radius) {
        if (world == null || center == null || world.getChunkProvider() == null) return Collections.emptyList();
        int minCx = (center.x - radius) >> 4;
        int maxCx = (center.x + radius) >> 4;
        int minCz = (center.z - radius) >> 4;
        int maxCz = (center.z + radius) >> 4;
        List<TileEntity> out = new ArrayList<>();
        Set<BlockPos3> seen = new LinkedHashSet<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || chunk.chunkTileEntityMap == null || chunk.chunkTileEntityMap.isEmpty()) continue;
                List<TileEntity> snap = new ArrayList<TileEntity>(chunk.chunkTileEntityMap.values());
                for (TileEntity te : snap) {
                    if (te == null || te.isInvalid() || te.getWorldObj() != world) continue;
                    BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (seen.add(p)) out.add(te);
                }
            }
        }
        return out;
    }

    public static List<CrucibleSnapshot> scanPermittedCrucibles(Minecraft mc, BlockPos3 feet, int radius) {
        initReflection();
        if (!available || mc == null || mc.theWorld == null || feet == null) return Collections.emptyList();
        List<CrucibleSnapshot> out = new ArrayList<>();
        int rSq = radius * radius;
        StorageAccessConfig access = StorageAccessConfig.get();
        for (TileEntity te : collectLoadedChunkTiles(mc.theWorld, feet, radius)) {
            if (!clsTileCrucible.isInstance(te)) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (distSq(pos, feet) > rSq || !access.isStationPermitted(pos, feet)) continue;
            CrucibleSnapshot snap = readCrucible(mc.theWorld, pos);
            if (snap != null) out.add(snap);
        }
        out.sort(Comparator.comparingInt(c -> distSq(c.pos, feet)));
        return out;
    }

    public static List<MatrixSnapshot> scanPermittedMatrices(Minecraft mc, BlockPos3 feet, int radius) {
        initReflection();
        if (!available || mc == null || mc.theWorld == null || feet == null) return Collections.emptyList();
        List<MatrixSnapshot> out = new ArrayList<>();
        int rSq = radius * radius;
        StorageAccessConfig access = StorageAccessConfig.get();
        for (TileEntity te : collectLoadedChunkTiles(mc.theWorld, feet, radius)) {
            if (!clsTileMatrix.isInstance(te)) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (distSq(pos, feet) > rSq || !access.isStationPermitted(pos, feet)) continue;
            MatrixSnapshot snap = readMatrix(mc.theWorld, pos);
            if (snap != null) out.add(snap);
        }
        out.sort(Comparator.comparingInt(m -> distSq(m.pos, feet)));
        return out;
    }

    /** 扫描矩阵附近 TC4 原生范围（xz±8, y-10..-1）内所有受权限允许的外围奥术基座（不含中心基座 (0,-2,0)）。 */
    public static List<PedestalSnapshot> scanInfusionPedestals(World world, BlockPos3 matrixPos, BlockPos3 playerFeet) {
        initReflection();
        if (!available || world == null || matrixPos == null) return Collections.emptyList();
        StorageAccessConfig access = StorageAccessConfig.get();
        List<PedestalSnapshot> out = new ArrayList<>();
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = -8; dz <= 8; dz++) {
                if (dx == 0 && dz == 0) continue;
                int bx = matrixPos.x + dx;
                int bz = matrixPos.z + dz;
                if (world.getChunkProvider() != null && !world.getChunkProvider().chunkExists(bx >> 4, bz >> 4)) continue;
                for (int dy = 1; dy <= 10; dy++) {
                    BlockPos3 p = new BlockPos3(bx, matrixPos.y - dy, bz);
                    TileEntity te = world.getTileEntity(p.x, p.y, p.z);
                    if (te != null && clsTilePedestal.isInstance(te)) {
                        if (playerFeet == null || access.isStationPermitted(p, playerFeet)) {
                            PedestalSnapshot snap = readPedestal(world, p);
                            if (snap != null) out.add(snap);
                        }
                        break; // TC4 getSurroundings 每列只取最高的一个基座
                    }
                }
            }
        }
        return out;
    }

    /** 扫描矩阵吸收范围（xz±12, y-10..+5）内所有受权限允许的源质罐。 */
    public static List<JarSnapshot> scanNearbyJars(World world, BlockPos3 matrixPos, BlockPos3 playerFeet) {
        initReflection();
        if (!available || world == null || matrixPos == null) return Collections.emptyList();
        StorageAccessConfig access = StorageAccessConfig.get();
        List<JarSnapshot> out = new ArrayList<>();
        for (TileEntity te : collectLoadedChunkTiles(world, matrixPos, 12)) {
            if (!clsTileJarFillable.isInstance(te)) continue;
            int dx = te.xCoord - matrixPos.x;
            int dy = te.yCoord - matrixPos.y;
            int dz = te.zCoord - matrixPos.z;
            if (Math.abs(dx) > 12 || Math.abs(dz) > 12 || dy < -10 || dy > 5) continue;
            BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (playerFeet != null && !access.isStationPermitted(p, playerFeet)) continue;
            JarSnapshot snap = readJar(world, p);
            if (snap != null) out.add(snap);
        }
        return out;
    }

    public static List<AlembicSnapshot> scanPermittedAlembics(World world, BlockPos3 center, BlockPos3 playerFeet, int radius) {
        initReflection();
        if (!available || world == null || center == null) return Collections.emptyList();
        StorageAccessConfig access = StorageAccessConfig.get();
        List<AlembicSnapshot> out = new ArrayList<>();
        int rSq = radius * radius;
        for (TileEntity te : collectLoadedChunkTiles(world, center, radius)) {
            if (!clsTileAlembic.isInstance(te)) continue;
            BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (distSq(p, center) > rSq) continue;
            if (playerFeet != null && !access.isStationPermitted(p, playerFeet)) continue;
            AlembicSnapshot snap = readAlembic(world, p);
            if (snap != null) out.add(snap);
        }
        out.sort(Comparator.comparingInt(a -> distSq(a.pos, center)));
        return out;
    }

    public static List<AlchemyFurnaceSnapshot> scanPermittedAlchemyFurnaces(World world, BlockPos3 center,
                                                                            BlockPos3 playerFeet, int radius) {
        initReflection();
        if (!available || world == null || center == null) return Collections.emptyList();
        StorageAccessConfig access = StorageAccessConfig.get();
        List<AlchemyFurnaceSnapshot> out = new ArrayList<>();
        int rSq = radius * radius;
        for (TileEntity te : collectLoadedChunkTiles(world, center, radius)) {
            if (!clsTileAlchemyFurnace.isInstance(te)) continue;
            BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (distSq(p, center) > rSq) continue;
            if (playerFeet != null && !access.isStationPermitted(p, playerFeet)) continue;
            AlchemyFurnaceSnapshot snap = readAlchemyFurnace(world, p);
            if (snap != null) out.add(snap);
        }
        out.sort(Comparator.comparingInt(f -> distSq(f.pos, center)));
        return out;
    }

    private static int distSq(BlockPos3 a, BlockPos3 b) {
        int dx = a.x - b.x;
        int dy = a.y - b.y;
        int dz = a.z - b.z;
        return dx * dx + dy * dy + dz * dz;
    }
}
