package com.gtnhrts.production.recipe;

import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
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
 * 在 MC 1.7.10 的 {@link ItemStack} / {@link FluidStack} 与纯领域对象 {@link ItemKey} 之间双向转换的适配器。
 */
public final class ItemKeyAdapter {
    private static volatile boolean ae2fcReflectInit;
    private static java.lang.reflect.Method mAe2fcGetFluidStack;

    private static final ConcurrentHashMap<Item, String> ITEM_REGISTRY_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Item, Set<String>> ORE_TAGS_META0_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ItemMetaKey, Set<String>> ORE_TAGS_CACHE = new ConcurrentHashMap<>();
    /** 缓存离散固定容量流体容器（如 GT 30xxx 化学单元、IC2 水/岩浆单元、各类水桶/胶囊）所含流体规格，避免规划搜索期间重复构建探测物品栈（FIX-037）。 */
    private static final ConcurrentHashMap<ItemKey, ContainedFluidInfo> DISCRETE_CONTAINER_FLUID_CACHE = new ConcurrentHashMap<>();
    private static final ContainedFluidInfo NO_CONTAINED_FLUID_SENTINEL = new ContainedFluidInfo("", 0);
    private static volatile ItemKey cachedUniversalFluidCellKey;

    /**
     * 离散固定容量实体流体容器的单件内部流体描述（零 Minecraft 类依赖，FIX-037）。
     */
    public static final class ContainedFluidInfo {
        /** 归一化小写流体注册名（不含 {@code fluid:} 前缀）。 */
        public final String fluidName;
        /** 单件满容器所含固定流体毫桶数（例如标准单元与桶均为 {@code 1000}）。 */
        public final int amountMb;

        public ContainedFluidInfo(String fluidName, int amountMb) {
            this.fluidName = fluidName;
            this.amountMb = amountMb;
        }
    }

    static final class ItemMetaKey {
        final Item item;
        final int meta;
        final int hash;

        ItemMetaKey(Item item, int meta) {
            this.item = item;
            this.meta = meta;
            this.hash = 31 * System.identityHashCode(item) + meta;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ItemMetaKey)) return false;
            ItemMetaKey that = (ItemMetaKey) o;
            return this.meta == that.meta && this.item == that.item;
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    /**
     * 面向固体物品、流体、通配符损伤值、流体容器以及 OreDict 配方产物的纯 Java 无头安全匹配辅助类（零 Minecraft 类依赖）。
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
         * 零内存分配检查：判断 {@code targetReg} 的基础物品注册名是否精确等于 {@code baseReg}
         * （完全相等，或紧跟 {@code '#'} NBT/流体区分后缀）。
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
         * 零内存分配的固体/容器快速路径匹配器，语义等价于 {@code matchesKey(actual, target)}，
         * 但无需构造 {@link ItemKey}、格式化本地化显示名或查询 OreDictionary。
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
            // 完整注册名（含 #tic= 工具签名或 #fluid= 流体后缀）精确相等时直接匹配
            if (fullReg.equals(targetReg)) {
                return true;
            }
            // FIX-012：带 #tic= 签名的真实匠魂工具 ItemStack（且不含 #fluid= 流体后缀）可满足不含 '#' 的裸 ToolCore 通配/零损模式（如 TConstruct:chisel@32767）
            return (rawFluidSuffix == null || rawFluidSuffix.isEmpty())
                    && targetReg.length() == baseLen
                    && (target.meta == ItemKey.WILDCARD_META || target.meta == 0);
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
         * 供 NEI {@code [S]} 配方解析使用的产物匹配方法：支持精确/通配键匹配、
         * 流体等价匹配（流体单元、GT {@code ItemFluidDisplay}、{@code ae2fc:fluid_drop}、{@code GTRecipe.mFluidOutputs}），
         * 以及特定共享 OreDict 材料标签匹配（如 GT 统一产物与原版/模组锭/粉/块之间的等价）。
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
            // ingotAnyIron、dustAnyIron 等标签包括多种材料，只能表达输入接受范围。
            if (tag.startsWith("craftingTool") || tag.startsWith("any") || tag.contains("Any") || tag.startsWith("dye")
                    || tag.startsWith("listAll") || tag.startsWith("crop") || tag.startsWith("seed")
                    || tag.startsWith("food") || tag.startsWith("flower") || tag.startsWith("tree")
                    || tag.startsWith("bee")) {
                return false;
            }
            if ("item".equals(tag) || "block".equals(tag) || "ore".equals(tag)
                    || "logWood".equals(tag) || "plankWood".equals(tag) || "slabWood".equals(tag)
                    || "stairWood".equals(tag) || "stickWood".equals(tag) || "chestWood".equals(tag)
                    || "stone".equals(tag) || "cobblestone".equals(tag) || "sand".equals(tag)
                    || "gravel".equals(tag) || "dirt".equals(tag) || "grass".equals(tag)
                    || "glass".equals(tag) || "blockGlass".equals(tag) || "paneGlass".equals(tag)
                    || "record".equals(tag)) {
                return false;
            }
            return true;
        }
    }

    private ItemKeyAdapter() {}

    /** 针对 {@code GameData.getItemRegistry().getNameForObject(item)} 的线程安全 O(1) 缓存查找。 */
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
        ItemMetaKey key = new ItemMetaKey(item, probeMeta);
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
     * 从任意 Forge/IC2/GT 流体容器中提取单个容器所含的 FluidStack；
     * 若容器为空或并非流体容器则返回 null。
     */
    public static FluidStack getContainedFluid(ItemStack stack) {
        return readContainedFluid(stack, ItemKeyAdapter::registeredFluid);
    }

    /** gt_cellfl 的流体键不含容器种类和装量。用原配方的物品输出格识别实物。 */
    public static ItemStack primaryCell(RecipeStep recipe) {
        if (!recipe.primaryFluidInCells() || !(recipe.productSource() instanceof gregtech.api.util.GTRecipe gt)
                || gt.mOutputs == null || recipe.primaryOutputSlotIndex >= gt.mOutputs.length) return null;
        return gt.mOutputs[recipe.primaryOutputSlotIndex];
    }

    static FluidStack readContainedFluid(ItemStack stack, java.util.function.Function<ItemStack, FluidStack> registered) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        if (item instanceof IFluidContainerItem) {
            try {
                FluidStack fs = ((IFluidContainerItem) item).getFluid(fluidProbe(stack));
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    return fs;
                }
                // 固定单元的液体由注册表和物品编号决定。真正带储槽的空单元才可以直接返回空。
                if (((IFluidContainerItem) item).getCapacity(stack) > 0) return null;
            } catch (Throwable ignored) {}
        }
        return registered.apply(stack);
    }

    // IC2 的 getFluid 和显示名会给空单元写入 {}。客户端若单方面改了 NBT，
    // 下次点击在本地是并堆，在服务端却是交换，剩下的一组会留在服务端光标上。
    static ItemStack fluidProbe(ItemStack stack) {
        return !stack.hasTagCompound() && isPartialFluidContainer(stack) ? stack.copy() : stack;
    }

    private static FluidStack registeredFluid(ItemStack stack) {
        try {
            FluidStack regFs = FluidContainerRegistry.getFluidForFilledItem(stack);
            if (regFs != null && regFs.getFluid() != null && regFs.amount > 0) {
                return regFs;
            }
        } catch (LinkageError | RuntimeException ignored) {}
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
     * 无头安全辅助方法：解析实体流体容器 {@link ItemKey} 单件所盛装的流体毫桶数（无头 JUnit 环境下未初始化 MC ItemRegistry 时安全回退至 {@code fallbackMb}）。
     */
    public static int getContainedFluidAmountSafe(ItemKey key, int fallbackMb) {
        // 虚拟流体键或冶炼炉熔融流体键并非实体容器物品，直接返回兜底毫桶数
        if (key == null || key.isFluid() || key.isSmelteryFluid()) {
            return fallbackMb;
        }
        try {
            ItemStack probe = toStack(key);
            if (probe != null) {
                FluidStack fs = getContainedFluid(probe);
                if (fs != null && fs.amount > 0) {
                    return fs.amount;
                }
            }
        } catch (Throwable ignored) {
            // 无头单元测试环境下未初始化 Minecraft 物品注册表或流体容器表，安全回退至默认毫桶数
        }
        return fallbackMb;
    }

    /**
     * 判断给定 {@link ItemKey} 是否属于可变容量通用流体载体（如 IC2 通用流体单元 {@code IC2:itemFluidCell}、
     * GT 大型金属流体单元 {@code 32405..32420} 或容量烧瓶），而非可作为固体配料直接入机的固定容量离散流体单元/桶（FIX-037）。
     */
    public static boolean isVariableCapacityFluidCarrierKey(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid() || key.registryId == null) {
            return false;
        }
        String reg = key.registryId;
        if (MatchLogic.hasMatchingBaseRegistry("IC2:itemFluidCell", reg)) {
            return true;
        }
        if (isGtLargeFluidCellKey(key)) return true;
        return FluidCarrierChoice.flask(reg);
    }

    /**
     * 判断给定物品注册名是否属于星系（Galacticraft / GalaxySpace）专用火箭/设备液体罐组件（如 {@code GalacticraftCore:item.oilCanisterPartial}，FIX-049）：
     * 此类空罐仅在配方显式指定为固体输入时使用，严禁被普通单/多方块机器当作通用空流体单元（UFC）拿去抽取机器流体槽！
     */
    public static boolean isDedicatedModCanisterRegistryId(String registryId) {
        if (registryId == null || registryId.isEmpty()) return false;
        int hash = registryId.indexOf('#');
        String base = hash > 0 ? registryId.substring(0, hash) : registryId;
        String lower = base.toLowerCase(Locale.ROOT);
        return (lower.startsWith("galacticraft") || lower.startsWith("galaxyspace:"))
                && lower.contains("canister");
    }

    /** 判断真实 {@link ItemStack} 是否属于星系（Galacticraft / GalaxySpace）专用液体罐组件（FIX-049）。 */
    public static boolean isDedicatedModCanisterStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        return isDedicatedModCanisterRegistryId(getCachedRegistryId(stack.getItem()));
    }

    /**
     * [FIX-052 / BUG-052]：无头安全判定给定物品注册名、子类型与容器容量是否属于专用合成流体容器组件或大容量便携储罐
     * （如 GT5u 大型钢/铝/不锈钢/钛/钨钢/铬/铱/锇/中子素流体单元 {@code gregtech:gt.metaitem.01@32405..32420}、
     * GT 容量烧瓶 {@code gregtech:gt.Volumetric_Flask*}、星系液体罐，以及一切单件容量 {@code > 1000 mB} 的便携鼓/储罐）：
     * <ul>
     *   <li>专用零件始终保留。GT 大型单元和便携储罐另走受限的机器供液路径，不计为空通用单元。</li>
     * </ul>
     */
    public static boolean isDedicatedFluidComponentKey(String registryId, int meta, int capacityMb) {
        if (registryId == null || registryId.isEmpty()) return false;
        if (isDedicatedModCanisterRegistryId(registryId)) {
            return true;
        }
        int hash = registryId.indexOf('#');
        String base = hash > 0 ? registryId.substring(0, hash) : registryId;
        if (isGtLargeFluidCell(base, meta)) {
            return true;
        }
        if (FluidCarrierChoice.flask(base)) {
            return true;
        }
        return capacityMb > 1000;
    }

    static boolean isGtLargeFluidCellKey(ItemKey key) {
        return key.meta >= 32405 && key.meta <= 32420
                && MatchLogic.hasMatchingBaseRegistry("gregtech:gt.metaitem.01", key.registryId);
    }

    public static boolean isGtLargeFluidCell(ItemStack stack) {
        return stack != null && stack.getItem() instanceof IFluidContainerItem
                && isGtLargeFluidCell(getCachedRegistryId(stack.getItem()), stack.getItemDamage())
                && getContainerCapacity(stack) > 1000;
    }

    public static boolean isGtLargeFluidCell(String id, int meta) {
        return "gregtech:gt.metaitem.01".equalsIgnoreCase(id) && meta >= 32405 && meta <= 32420;
    }

    /** 只放行可双向装卸的储罐和大型单元。其他模组用单件副本验证装卸，不碰真实背包。 */
    public static boolean isBulkFluidCarrier(ItemStack stack) {
        if (stack == null
                || !(stack.getItem() instanceof IFluidContainerItem)) return false;
        String id = getCachedRegistryId(stack.getItem());
        if (getContainerCapacity(stack) <= 1000 && !FluidCarrierChoice.flask(id)) return false;
        int meta = stack.getItemDamage();
        if (isGtLargeFluidCell(id, meta)) return true;
        if (id == null || isDedicatedModCanisterRegistryId(id)) return false;
        try {
            if (stack.getItem() instanceof gregtech.common.blocks.ItemMachines) {
                var machine = gregtech.common.blocks.ItemMachines.getMetaTileEntity(stack);
                return machine != null && com.gtnhrts.compat.GtStorageTank.supports(machine.getClass());
            }
            IFluidContainerItem container = (IFluidContainerItem) stack.getItem();
            ItemStack sample = stack.copy();
            sample.stackSize = 1;
            FluidStack held = container.getFluid(sample);
            FluidStack probe = held == null || held.amount <= 0
                    ? net.minecraftforge.fluids.FluidRegistry.getFluidStack("water", getContainerCapacity(sample))
                    : container.drain(sample, held.amount, true);
            if (probe == null || probe.amount <= 0 || (held != null && held.amount > 0 && !held.isFluidEqual(probe))) return false;
            int filled = container.fill(sample, probe.copy(), true);
            if (filled <= 0) return false;
            FluidStack drained = container.drain(sample, filled, true);
            return drained != null && drained.isFluidEqual(probe) && drained.amount == filled;
        } catch (LinkageError | RuntimeException ignored) {}
        return false;
    }

    /** 只还原用于显示或模拟的副本，不能改变玩家给容量瓶设定的刻度。 */
    public static ItemStack flaskSample(ItemKey empty, int capacity) {
        if (capacity <= 0 || !FluidCarrierChoice.flask(empty.registryId)) return null;
        var sample = toStack(empty);
        if (sample == null || !(sample.getItem() instanceof gregtech.common.items.ItemVolumetricFlask flask))
            return null;
        sample = sample.copy();
        flask.setCapacity(sample, capacity);
        return getContainerCapacity(sample) == capacity ? sample : null;
    }

    /** 仓库同键大罐的实测装量只用于模拟。普通 toStack 会按物品上限装满。 */
    public static void visitRefillableTanks(ItemKey key, int count, java.util.function.ObjIntConsumer<ItemStack> visit) {
        if (key == null || key.bulkContents().isEmpty()
                || key.bulkContents().stream().mapToLong(ItemKey.CarriedCell::count).sum() > count) return;
        String name = MatchLogic.extractFluidNameFromKey(key);
        int suffix = key.registryId.indexOf("#fluid=");
        if (name == null || suffix < 1) return;
        var empty = ItemKey.of(key.registryId.substring(0, suffix), key.meta);
        for (var cell : key.bulkContents()) {
            if (cell.amount() >= cell.capacity()) continue;
            var stack = FluidCarrierChoice.flask(empty.registryId) ? flaskSample(empty, cell.capacity()) : toStack(empty);
            if (!isBulkFluidCarrier(stack) || getContainerCapacity(stack) != cell.capacity()) continue;
            try {
                var sample = toFluidStack(ItemKey.fluid(name), cell.amount());
                if (sample == null || ((IFluidContainerItem) stack.getItem()).fill(stack, sample, true) != cell.amount()) continue;
                var held = getContainedFluid(stack);
                if (held == null || !sample.isFluidEqual(held) || held.amount != cell.amount()) continue;
            } catch (RuntimeException | LinkageError unsupported) {
                continue;
            }
            visit.accept(stack, cell.count());
        }
    }

    public static boolean canSupplyMachineFluid(ItemStack stack) {
        return (!isDedicatedFluidComponentStack(stack) || isBulkFluidCarrier(stack))
                && FluidCarrierChoice.enabled(stack);
    }

    /** 比较实际装量，精确匹配优先。大批量先用一件够量的储罐，避免逐组取单元。 */
    public static long fluidSupplyScore(ItemStack stack, int needMb) {
        FluidStack fs = getContainedFluid(stack);
        if (fs == null || fs.amount <= 0 || !canSupplyMachineFluid(stack)) return -1;
        int amount = fs.amount;
        long fit = amount == needMb ? 20_000_000_000L
                : amount < 1000 && amount < needMb && needMb <= 1000 ? 17_000_000_000L + amount
                : amount < needMb ? 9_000_000_000L + amount : 4_000_000_000L - amount;
        return FluidCarrierChoice.ranked(stack, fit);
    }

    /** 判断真实 {@link ItemStack} 是否属于严禁充当通用 1000mB 流体单元（UFC）/铁桶使用的专用合成流体容器或大容量储罐（FIX-052）。 */
    public static boolean isDedicatedFluidComponentStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        Item item = stack.getItem();
        String reg = getCachedRegistryId(item);
        int cap = (item instanceof IFluidContainerItem) ? getContainerCapacity(stack) : 1000;
        return isDedicatedFluidComponentKey(reg, stack.getItemDamage(), cap);
    }

    /**
     * 无头安全解析离散固定容量固体流体容器（排除可变毫桶 UFC/大型流体单元）所盛装的流体名称与单件容量（FIX-037）：
     * 实机环境下优先通过一次 {@link #toStack(ItemKey)} + {@link #getContainedFluid(ItemStack)} 解析并写入线程安全缓存（自动覆盖全模组桶/胶囊/单元）；
     * 无头 JUnit 环境下零异常回退至 {@code #fluid=} 标签及标准 IC2/原版/匠魂容器映射表。
     */
    public static ContainedFluidInfo resolveDiscreteContainedFluidSafe(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()
                || key.meta == ItemKey.WILDCARD_META || key.registryId == null
                || isVariableCapacityFluidCarrierKey(key)) {
            return null;
        }
        ContainedFluidInfo cached = DISCRETE_CONTAINER_FLUID_CACHE.get(key);
        if (cached != null) {
            return cached == NO_CONTAINED_FLUID_SENTINEL ? null : cached;
        }
        String tagFluid = MatchLogic.extractFluidNameFromKey(key);
        if (tagFluid != null && !tagFluid.isEmpty()) {
            int unitMb = 1000;
            boolean liveRegistryAvailable = false;
            try {
                ItemStack probe = toStack(key);
                if (probe != null && probe.getItem() != null) {
                    liveRegistryAvailable = true;
                    if (isPartialFluidContainer(probe) && getContainerCapacity(probe) > 1000) {
                        DISCRETE_CONTAINER_FLUID_CACHE.putIfAbsent(key, NO_CONTAINED_FLUID_SENTINEL);
                        return null;
                    }
                    FluidStack fs = getContainedFluid(probe);
                    if (fs != null && fs.amount > 0) {
                        unitMb = fs.amount;
                    }
                }
            } catch (Throwable ignored) {
                // 无头单测环境未加载 MC 物品注册表，沿用标准 1000 mB 离散单元容量
            }
            ContainedFluidInfo info = new ContainedFluidInfo(tagFluid, Math.max(1, unitMb));
            if (liveRegistryAvailable) {
                DISCRETE_CONTAINER_FLUID_CACHE.putIfAbsent(key, info);
            }
            return info;
        }
        try {
            ItemStack probe = toStack(key);
            if (probe != null && probe.getItem() != null) {
                if (isPartialFluidContainer(probe) && getContainerCapacity(probe) > 1000) {
                    DISCRETE_CONTAINER_FLUID_CACHE.putIfAbsent(key, NO_CONTAINED_FLUID_SENTINEL);
                    return null;
                }
                FluidStack fs = getContainedFluid(probe);
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    String norm = MatchLogic.normalizeFluidName(fs.getFluid().getName());
                    if (norm != null && !norm.isEmpty()) {
                        ContainedFluidInfo info = new ContainedFluidInfo(norm, fs.amount);
                        DISCRETE_CONTAINER_FLUID_CACHE.putIfAbsent(key, info);
                        return info;
                    }
                }
                DISCRETE_CONTAINER_FLUID_CACHE.putIfAbsent(key, NO_CONTAINED_FLUID_SENTINEL);
                return null;
            }
        } catch (Throwable ignored) {
            // 无头单测环境安全回退至下方纯 Java 常见离散流体容器表
        }
        return resolveHeadlessDiscreteFluidFallback(key);
    }

    /** 纯 Java 无头兜底映射：识别不含 {@code #fluid=} 后缀的常见离散满流体容器（IC2 水/岩浆单元、原版桶、匠魂陶桶、铁路防腐木油桶）。 */
    private static ContainedFluidInfo resolveHeadlessDiscreteFluidFallback(ItemKey key) {
        String regLower = key.registryId.toLowerCase(Locale.ROOT);
        if ("ic2:itemcellempty".equals(regLower)) {
            if (key.meta == 1) return new ContainedFluidInfo("water", 1000);
            if (key.meta == 2) return new ContainedFluidInfo("lava", 1000);
            return null;
        }
        if ("minecraft:water_bucket".equals(regLower)
                || "iguanatweakstconstruct:claybucketwater".equals(regLower)) {
            return new ContainedFluidInfo("water", 1000);
        }
        if ("minecraft:lava_bucket".equals(regLower)
                || "iguanatweakstconstruct:claybucketlava".equals(regLower)) {
            return new ContainedFluidInfo("lava", 1000);
        }
        if ("minecraft:milk_bucket".equals(regLower)
                || "iguanatweakstconstruct:claybucketmilk".equals(regLower)) {
            return new ContainedFluidInfo("milk", 1000);
        }
        if ("iguanatweakstconstruct:claybucketcreosote".equals(regLower)
                || "railcraft:fluid.creosote.bucket".equals(regLower)) {
            return new ContainedFluidInfo("creosote", 1000);
        }
        return null;
    }

    /**
     * 从 GTNH NEI 与 AE2FC 使用的虚拟流体展示物品（GregTech {@code ItemFluidDisplay} 与 AE2FluidCraft {@code ae2fc:fluid_drop}）
     * 中提取其所代表的 {@link FluidStack}。
     * 注意：展示物品的流体量可能合法地为 {@code amount == 0}（例如 {@code GTUtility.getFluidDisplayStack(fs, false)}）。
     */
    public static FluidStack getDisplayFluid(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        String regName = getCachedRegistryId(item);
        // NEI 的流体图标也实现了容器接口。数量可以为零，流体身份仍然有效。
        if (ItemKey.NEI_FLUID_DISPLAY_ID.equals(regName) && item instanceof IFluidContainerItem) {
            return ((IFluidContainerItem) item).getFluid(stack);
        }
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                FluidStack gtDisp = GTUtility.getFluidFromDisplayStack(stack);
                if (gtDisp != null && gtDisp.getFluid() != null) {
                    return gtDisp;
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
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
     * 返回容器内实际盛装的物理流体（当 {@code amount > 0} 时）或虚拟展示物品所代表的流体
     * （GT {@code ItemFluidDisplay} / {@code ae2fc:fluid_drop}）。
     */
    public static FluidStack getFluidOrDisplayFluid(ItemStack stack) {
        FluidStack contained = getContainedFluid(stack);
        if (contained != null && contained.getFluid() != null && contained.amount > 0) {
            return contained;
        }
        return getDisplayFluid(stack);
    }

    /**
     * 将 NEI/配方中的 {@link ItemStack} 转换为规范化 {@link ItemKey}，
     * 并将虚拟流体展示物品（GT {@code ItemFluidDisplay} &amp; {@code ae2fc:fluid_drop}）直接映射为 {@code fluid:<name>}。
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
     * 若 {@code stack} 是能够盛装流体的空流体容器（例如 IC2 通用流体单元、GT 空单元、GT 大型流体单元或原版铁桶），则返回 true。
     * 注意：GT5U 的 {@code MetaBaseItem} 对所有元物品（锭、板、粉）均实现了 {@link IFluidContainerItem} 且
     * {@code getCapacity(stack) == 0}，因此必须额外要求 {@code getCapacity(stack) > 0}！
     */
    public static boolean isEmptyFluidContainer(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        Item item = stack.getItem();
        if (item instanceof IFluidContainerItem) {
            try {
                IFluidContainerItem fc = (IFluidContainerItem) item;
                if (fc.getCapacity(stack) > 0) {
                    FluidStack fs = fc.getFluid(stack.hasTagCompound() ? stack : stack.copy());
                    return fs == null || fs.amount <= 0;
                }
            } catch (Throwable ignored) {}
        }
        try {
            return FluidContainerRegistry.isEmptyContainer(stack);
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    /**
     * 若 {@code stack} 支持任意非整桶毫桶（partial-mB）流体存储（例如 IC2 通用流体单元、GT 大型流体单元），则返回 true。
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
     * 返回空 IC2 通用流体单元的规范化 {@link ItemKey}（优先选用，因其支持盛装任意零碎 mB 流体）。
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
        return ItemKey.of("IC2:itemFluidCell", 0,
                com.gtnhrts.client.RtsI18n.tr("gtnhrts.item.ufc", "Universal Fluid Cell"));
    }

    /**
     * 判断 {@code stack} 是否为空的 IC2 通用流体单元（{@code IC2:itemFluidCell}），
     * 兼容 IC2 读取流体后自动附着空 NBT（{@code {}}）的场景。
     */
    public static boolean isEmptyUniversalFluidCell(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return false;
        if (!"IC2:itemFluidCell".equalsIgnoreCase(getCachedRegistryId(stack.getItem()))) return false;
        return isEmptyFluidContainer(stack);
    }

    // CropsNH 共用同一物品 ID。把品种与三维一起放进库存键，避免不同种子袋合并。
    private static String cropSuffix(ItemStack stack, String registry) {
        if (!stack.hasTagCompound() || !registry.regionMatches(true, 0, "cropsnh:", 0, 8)) return "";
        return CropSeedKey.suffix(stack.getTagCompound());
    }

    // TC4 满源质罐共用 Thaumcraft:BlockJarFilledItem@0，按真实 Aspects NBT 区分不同源质与数量，避免仓储缓存合并。
    private static String filledJarSuffix(ItemStack stack, String registry) {
        if (!stack.hasTagCompound()
                || !com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.FILLED_JAR_ID.equalsIgnoreCase(registry)) {
            return "";
        }
        return com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.filledJarKeySuffix(stack.getTagCompound());
    }

    public static void prepareRecipeIdentities() {
        try {
            if (GtMachineInspector.isGregTechLoaded()) ExactRecipeTags.initialize();
        } catch (RuntimeException | LinkageError unavailable) {
            // A mod may still be registering recipes. The recipe reader registers individual variants too.
        }
        try {
            com.gtnhrts.compat.botania.BotaniaBridge.prepareRecipeIdentities();
        } catch (RuntimeException | LinkageError unavailable) {
            // Botania is optional and can register flower variants after the first scan.
        }
    }

    /** Only for known mod recipe stacks. Never register tags from a player's inventory or saved keys. */
    public static boolean registerExactRecipeStacks(ItemStack... stacks) {
        return ExactRecipeTags.register(stacks);
    }

    public static ItemKey fromStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        String regName = getCachedRegistryId(item);
        String exact = ExactRecipeTags.suffix(stack);
        if (!exact.isEmpty()) {
            String display;
            try { display = stack.getDisplayName(); }
            catch (RuntimeException | LinkageError ex) { display = regName; }
            return ItemKey.of(regName + exact, stack.getItemDamage(), display);
        }
        regName += cropSuffix(stack, regName);
        String jarSuffix = filledJarSuffix(stack, regName);
        if (!jarSuffix.isEmpty()) {
            regName += jarSuffix;
        }
        int meta = stack.getItemDamage();
        // Bug #114：Forge OreDictionary.WILDCARD_VALUE (32767)、负数通配 meta 以及可损耗工具统一按通配 meta 匹配
        boolean damageOnly = item.isDamageable() && !item.getHasSubtypes();
        meta = MatchLogic.normalizeMeta(meta, damageOnly);
        // 按 InfiTool 部件材质（#tic=head,handle[,acc][,extra]）精确区分不同的匠魂工具！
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
        // 将装有流体的 IFluidContainerItem（例如带流体 NBT 的 IC2 通用流体单元）与空单元严格区分开！
        if (item instanceof IFluidContainerItem) {
            try {
                stack = fluidProbe(stack);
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
        if (!jarSuffix.isEmpty()) {
            String jarDesc = com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.formatFilledJarAspectsShort(
                    com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.parseFilledJarKeySuffix(jarSuffix));
            if (!jarDesc.isEmpty()) {
                displayName = displayName + " (" + jarDesc + ")";
            }
        }
        Set<String> oreTags = (hasFluidSuffix || !jarSuffix.isEmpty())
                ? Collections.emptySet()
                : getCachedOreTags(item, meta, stack);
        return new ItemKey(regName, meta, displayName, oreTags, damageOnly);
    }

    /**
     * 针对世界中/背包内真实 {@link ItemStack} 与目标 {@link ItemKey} 的零内存分配热路径比对方法。
     * 完全避开 {@code stack.getDisplayName()}、{@code OreDictionary.getOreIDs()} 调用以及 {@link ItemKey} 对象分配！
     */
    public static boolean stackMatches(ItemStack stack, ItemKey key) {
        if (stack == null || key == null) return false;
        Item item = stack.getItem();
        if (item == null) return false;
        if (key.isFluid() || key.isSmelteryFluid()) {
            if (key.isSmelteryFluid() ? isDedicatedFluidComponentStack(stack) : !canSupplyMachineFluid(stack)) return false;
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
        String exact = ExactRecipeTags.suffix(stack);
        if (!exact.isEmpty() || key.registryId.contains(ExactRecipeTags.PREFIX)) {
            return !exact.isEmpty() && key.registryId.equals(baseReg + exact) && stack.getItemDamage() == key.meta;
        }
        if (key.registryId.contains("#seed=")) {
            return key.registryId.equals(baseReg + cropSuffix(stack, baseReg))
                    && MatchLogic.metasMatch(stack.getItemDamage(), key.meta);
        }
        if (key.registryId.contains(com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.JAR_KEY_PREFIX)
                || com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.FILLED_JAR_ID.equalsIgnoreCase(baseReg)) {
            String actualJarSuffix = filledJarSuffix(stack, baseReg);
            if (key.registryId.contains(com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.JAR_KEY_PREFIX)) {
                return key.registryId.equals(baseReg + actualJarSuffix)
                        && MatchLogic.metasMatch(stack.getItemDamage(), key.meta);
            }
            if (!actualJarSuffix.isEmpty()) {
                return false;
            }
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
                FluidStack contained = ((IFluidContainerItem) item).getFluid(fluidProbe(stack));
                if (contained != null && contained.getFluid() != null && contained.amount > 0) {
                    rawFluidName = contained.getFluid().getName();
                }
            } catch (Throwable ignored) {}
        }
        return MatchLogic.matchesSolidFast(baseReg, normMeta, rawFluidName, ticSig, key);
    }

    /**
     * 检查 NEI 配方输出 {@link ItemStack} 是否能产出 {@code target}，兼容流体容器、
     * {@code ae2fc:fluid_drop}、GT {@code ItemFluidDisplay}、通配损伤值（{@code 32767}）、
     * 无关展示类 NBT、GT 矿辞统一以及特定 OreDict 材料等价。
     */
    public static boolean stackMatchesRecipeOutput(ItemStack stack, ItemKey target) {
        if (stack == null || stack.getItem() == null || target == null) return false;
        if (stackMatches(stack, target)) return true;
        if (target.registryId.contains(ExactRecipeTags.PREFIX) || !ExactRecipeTags.suffix(stack).isEmpty()) return false;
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
     * 根据 {@link ItemKey} 与指定堆叠数量尽力还原构造对应的 ItemStack。
     */
    public static ItemStack toStack(ItemKey key, int count) {
        ItemStack stack = toStack(key);
        if (stack != null && count > 0) {
            stack.stackSize = Math.min(count, Math.max(1, stack.getMaxStackSize()));
        }
        return stack;
    }

    /**
     * 根据 {@link ItemKey} 尽力还原构造对应的 ItemStack，供 GUI 图标渲染与 NEI 查询使用。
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
                ItemStack tic = TinkersRecipeBridge.buildToolStackFromKey(key);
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
            if (hashIdx > 0 && key.registryId.startsWith(ExactRecipeTags.PREFIX, hashIdx)) {
                return ExactRecipeTags.restore(out, key.registryId.substring(hashIdx)) ? out : null;
            }
            if (hashIdx > 0 && key.registryId.startsWith("#seed=", hashIdx) && reg.regionMatches(true, 0, "cropsnh:", 0, 8)) {
                net.minecraft.nbt.NBTTagCompound tag = CropSeedKey.decode(key.registryId.substring(hashIdx));
                if (tag == null) return null;
                out.setTagCompound(tag);
            }
            if (hashIdx > 0 && key.registryId.startsWith(com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.JAR_KEY_PREFIX, hashIdx)
                    && com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.FILLED_JAR_ID.equalsIgnoreCase(reg)) {
                net.minecraft.nbt.NBTTagCompound tag = com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge
                        .buildFilledJarNbtFromSuffix(key.registryId.substring(hashIdx));
                if (tag == null) return null;
                out.setTagCompound(tag);
            }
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
     * 将形如 "minecraft:piston"、"ingotBronze"、"bronze plate" 或 "gregtech:gt.metaitem.01:17300" 的用户查询字符串
     * 解析为具体的 {@link ItemKey}。
     */
    public static ItemKey resolveQuery(String query) {
        if (query == null) return null;
        String q = query.trim();
        if (q.isEmpty()) return null;

        // 1. 直接匹配 registryId[:meta] 注册名格式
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

        // 2. 精确匹配 OreDict 矿辞名称（例如 "plateBronze"、"ingotCopper"、"circuitBasic"）
        if (OreDictionary.doesOreNameExist(q)) {
            List<ItemStack> ores = OreDictionary.getOres(q);
            if (ores != null && !ores.isEmpty()) {
                return fromStack(ores.get(0));
            }
        }

        // 3. 针对 OreDict 名称与已注册物品显示名进行模糊匹配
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
