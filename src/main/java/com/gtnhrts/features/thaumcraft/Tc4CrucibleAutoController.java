package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleRecipeInfo;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleSnapshot;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 神秘时代 4（Thaumcraft 4）坩埚自动炼金与倍矿控制器（Issue #38）。
 *
 * <p>严格遵循真实 TC4 机制：
 * <ul>
 *   <li>坩埚必须满足 {@code heat > 150} 且 {@code water >= 50 mB} 才会吞噬物品并产出成品。</li>
 *   <li>每次投掷后确认坩埚要素或实体消失，再投下一件，避免乱扔和咒波溢出。</li>
 *   <li>按矿辞等价统计投料后背包净增量（兼容 GTNH 自动将 TC4 铁粒转为 GT 铁粒、以及铁粒 1→3 同物倍矿）。</li>
 *   <li>严格确认本批产出已实收进背包后，才使用法杖潜行右键清空残余要素/水并等待重新灌满再循环。</li>
 * </ul>
 * </p>
 */
public final class Tc4CrucibleAutoController {
    private static final Tc4CrucibleAutoController INSTANCE = new Tc4CrucibleAutoController();

    private static final int MAX_CRAFTS_BEFORE_CLEAN = 8;
    private static final int MAX_EXCESS_ASPECTS_BEFORE_CLEAN = 20;
    private static final int THROW_SETTLE_TIMEOUT_TICKS = 50;
    private static final int COLLECT_TIMEOUT_TICKS = 60;

    public enum Phase {
        IDLE,
        PAUSED,
        PREPARE_ITEMS,
        WALK_CRUCIBLE,
        WAIT_BOIL_AND_WATER,
        THROW_ASPECT_ITEM,
        WAIT_ASPECT_ABSORB,
        THROW_CATALYST,
        WAIT_OUTPUT_COLLECT,
        EMPTY_CRUCIBLE,
        WAIT_REFILL
    }

    /** 纯 Java 可测的坩埚投料选材、矿辞净增量核算与清锅时机策略。 */
    public static final class CruciblePlanner {
        private CruciblePlanner() {}

        public static Map<String, Integer> missingAspects(Map<String, Integer> required,
                                                          Map<String, Integer> currentInCrucible) {
            Map<String, Integer> deficit = new LinkedHashMap<>();
            if (required == null) return deficit;
            for (Map.Entry<String, Integer> e : required.entrySet()) {
                int need = e.getValue() != null ? e.getValue() : 0;
                int have = currentInCrucible != null ? currentInCrucible.getOrDefault(e.getKey(), 0) : 0;
                if (need > have) {
                    deficit.put(e.getKey(), need - have);
                }
            }
            return deficit;
        }

        /**
         * 从可用库存中挑选源质供体物品以满足缺口要素，优先高命中且最少副产物（少咒波）的普通材料，
         * 避免误消耗催化剂、法杖、源质罐或工具。
         */
        public static List<ItemKey> selectAspectFeedItems(Map<String, Integer> deficitAspects,
                                                          Map<ItemKey, Integer> availableStock,
                                                          Function<ItemKey, Map<String, Integer>> aspectLookup,
                                                          List<ItemKey> protectedItems) {
            return selectAspectFeedItems(deficitAspects, availableStock, aspectLookup, protectedItems, null);
        }

        /**
         * 从可用库存中挑选源质供体物品以满足缺口要素，优先高命中且最少副产物（少咒波）的廉价材料：
         * <ul>
         *   <li>绝不误消耗催化剂、产物、法杖、源质罐、工具、设备或贵重物。</li>
         *   <li>对倍矿/嬗变配方（如 {@code TRANSIRON} 铁粒倍矿），绝不默认烧毁正要倍增金属本身的高价值形态（如 {@code ingotIron} / {@code blockIron} / {@code plateIron} / {@code oreIron}）。</li>
         * </ul>
         */
        public static List<ItemKey> selectAspectFeedItems(Map<String, Integer> deficitAspects,
                                                          Map<ItemKey, Integer> availableStock,
                                                          Function<ItemKey, Map<String, Integer>> aspectLookup,
                                                          List<ItemKey> protectedItems,
                                                          CrucibleRecipeInfo recipeContext) {
            if (deficitAspects == null || deficitAspects.isEmpty() || availableStock == null || availableStock.isEmpty()) {
                return Collections.emptyList();
            }
            Set<String> duplicatedMetals = extractDuplicatedMetalNames(recipeContext);
            Map<String, Integer> rem = new LinkedHashMap<>(deficitAspects);
            Map<ItemKey, Integer> stockCopy = new LinkedHashMap<>(availableStock);
            List<ItemKey> throwsList = new ArrayList<>();

            int guard = 0;
            while (!rem.isEmpty() && guard++ < 64) {
                ItemKey bestItem = null;
                int bestScore = Integer.MIN_VALUE;
                Map<String, Integer> bestAspects = null;

                for (Map.Entry<ItemKey, Integer> e : stockCopy.entrySet()) {
                    ItemKey item = e.getKey();
                    int count = e.getValue() != null ? e.getValue() : 0;
                    if (item == null || count <= 0 || item.isFluid() || item.isSmelteryFluid()) continue;
                    if (isProtectedFeedItem(item, protectedItems)) continue;
                    if (!duplicatedMetals.isEmpty() && isSameMetalHighValueForm(item, duplicatedMetals)) continue;
                    Map<String, Integer> tags = aspectLookup.apply(item);
                    if (tags == null || tags.isEmpty()) continue;

                    int useful = 0;
                    int waste = 0;
                    for (Map.Entry<String, Integer> a : tags.entrySet()) {
                        int amt = a.getValue() != null ? a.getValue() : 0;
                        if (amt <= 0) continue;
                        int want = rem.getOrDefault(a.getKey(), 0);
                        int used = Math.min(want, amt);
                        useful += used;
                        waste += (amt - used);
                    }
                    if (useful <= 0) continue;
                    // 优先纯净无浪费的供体，其次命中量多且库存充裕的材料
                    int score = useful * 100 - waste * 35 + Math.min(count, 32);
                    if (score > bestScore) {
                        bestScore = score;
                        bestItem = item;
                        bestAspects = tags;
                    }
                }
                if (bestItem == null || bestAspects == null) {
                    return Collections.emptyList();
                }
                throwsList.add(bestItem);
                stockCopy.put(bestItem, stockCopy.get(bestItem) - 1);
                for (Map.Entry<String, Integer> a : bestAspects.entrySet()) {
                    String tag = a.getKey();
                    int amt = a.getValue() != null ? a.getValue() : 0;
                    int want = rem.getOrDefault(tag, 0);
                    if (want > 0) {
                        int left = want - amt;
                        if (left <= 0) rem.remove(tag);
                        else rem.put(tag, left);
                    }
                }
            }
            return rem.isEmpty() ? throwsList : Collections.emptyList();
        }

        private static final String[] HIGH_VALUE_METAL_ORE_PREFIXES = {
                "ingot", "block", "ore", "plate", "gear", "rod", "stick", "dust", "crushed", "gem", "cluster", "raw"
        };

        private static final String[] ANY_METAL_ORE_PREFIXES = {
                "nugget", "ingot", "dustTiny", "dustSmall", "dust", "crushedPurified", "crushedCentrifuged",
                "crushed", "ore", "block", "plate", "gem", "cluster"
        };

        /** 提取倍矿/嬗变配方正在倍增的金属名称（小写，如 iron / gold / copper / tin / silver / lead）。 */
        public static Set<String> extractDuplicatedMetalNames(CrucibleRecipeInfo recipe) {
            if (recipe == null || !recipe.duplicationLike) return Collections.emptySet();
            Set<String> metals = new LinkedHashSet<>();
            collectMetalFromItem(recipe.output, metals);
            for (ItemKey cat : recipe.catalysts) {
                collectMetalFromItem(cat, metals);
            }
            String rk = recipe.researchKey != null ? recipe.researchKey.toUpperCase(Locale.ROOT) : "";
            if (rk.startsWith("TRANS") && rk.length() > 5) {
                metals.add(rk.substring(5).toLowerCase(Locale.ROOT));
            } else if (rk.startsWith("GT_TRANS") && rk.length() > 8) {
                metals.add(rk.substring(8).toLowerCase(Locale.ROOT));
            }
            return metals;
        }

        private static void collectMetalFromItem(ItemKey item, Set<String> out) {
            if (item == null) return;
            for (String tag : item.oreTags) {
                if (tag == null) continue;
                for (String pre : ANY_METAL_ORE_PREFIXES) {
                    if (tag.startsWith(pre) && tag.length() > pre.length()
                            && Character.isUpperCase(tag.charAt(pre.length()))) {
                        out.add(tag.substring(pre.length()).toLowerCase(Locale.ROOT));
                        break;
                    }
                }
            }
            String reg = item.registryId != null ? item.registryId.toLowerCase(Locale.ROOT) : "";
            if (reg.equals("thaumcraft:itemnugget")) {
                switch (item.meta) {
                    case 0: out.add("iron"); break;
                    case 1: out.add("copper"); break;
                    case 2: out.add("tin"); break;
                    case 3: out.add("silver"); break;
                    case 4: out.add("lead"); break;
                    case 5: out.add("quicksilver"); break;
                    default: break;
                }
            } else if (reg.equals("minecraft:gold_nugget")) {
                out.add("gold");
            }
        }

        /** 判断候选项是否属于倍增目标金属本身的高价值形态（如倍铁粒时的铁锭/铁块/铁板/铁矿/铁粉）。 */
        public static boolean isSameMetalHighValueForm(ItemKey candidate, Set<String> duplicatedMetals) {
            if (candidate == null || duplicatedMetals == null || duplicatedMetals.isEmpty()) return false;
            for (String tag : candidate.oreTags) {
                if (tag == null) continue;
                for (String pre : HIGH_VALUE_METAL_ORE_PREFIXES) {
                    if (tag.startsWith(pre) && tag.length() > pre.length()
                            && Character.isUpperCase(tag.charAt(pre.length()))) {
                        String suffix = tag.substring(pre.length()).toLowerCase(Locale.ROOT);
                        if (duplicatedMetals.contains(suffix)) return true;
                        break;
                    }
                }
            }
            String reg = candidate.registryId != null ? candidate.registryId.toLowerCase(Locale.ROOT) : "";
            for (String m : duplicatedMetals) {
                if (reg.contains(m + "_ingot") || reg.contains("ingot_" + m) || reg.contains("ingot" + m)
                        || reg.contains(m + "_block") || reg.contains("block_" + m)
                        || reg.contains(m + "_ore") || reg.contains("ore_" + m)
                        || reg.contains(m + "_plate") || reg.contains(m + "_dust")) {
                    return true;
                }
            }
            return false;
        }

        /** 检查真实 ItemStack 是否属于严禁当作源质燃料烧毁的装备、带 NBT 物品、满罐/容器或损坏物品。 */
        public static boolean isProtectedFeedStack(ItemStack stack) {
            if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return true;
            if (stack.hasTagCompound() && stack.getTagCompound() != null && !stack.getTagCompound().hasNoTags()) {
                return true;
            }
            if (stack.isItemDamaged() || stack.isItemEnchanted() || stack.getItem().isDamageable()) {
                return true;
            }
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            return isProtectedFeedItem(key, null);
        }

        public static boolean isProtectedFeedItem(ItemKey item, List<ItemKey> protectedItems) {
            if (item == null) return true;
            // 严禁把耐久工具、装备、满容器、贵重物当作源质燃料烧掉！
            if (item.remainingCraftUses >= 0) return true;
            if (protectedItems != null) {
                for (ItemKey p : protectedItems) {
                    if (ThaumcraftMagicBridge.itemsOreEquivalent(item, p)) return true;
                }
            }
            String reg = item.registryId != null ? item.registryId.toLowerCase(Locale.ROOT) : "";
            return reg.contains("wand") || reg.contains("jar") || reg.contains("knife")
                    || reg.contains("dagger") || reg.contains("pickaxe") || reg.contains("sword")
                    || reg.contains("shovel") || reg.contains("axe") || reg.contains("hoe")
                    || reg.contains("wrench") || reg.contains("hammer") || reg.contains("metatool")
                    || reg.contains("armor") || reg.contains("helmet") || reg.contains("chestplate")
                    || reg.contains("leggings") || reg.contains("boots") || reg.contains("backpack")
                    || reg.contains("bucket") || reg.contains("chest") || reg.contains("crate")
                    || reg.contains("drawer") || reg.contains("tank") || reg.contains("drum")
                    || reg.contains("satchel") || reg.contains("pouch") || reg.contains("bag")
                    || reg.contains("diamond") || reg.contains("emerald") || reg.contains("nether_star")
                    || reg.contains("beacon") || reg.contains("bloodorb") || reg.contains("focus")
                    || reg.contains("goggles") || reg.contains("thaumometer") || reg.contains("circuit")
                    || reg.contains("machine") || reg.contains("cell")
                    || reg.contains("blockmachines") || reg.contains("cluster")
                    || reg.contains("anvil") || reg.contains("enchanting_table")
                    || reg.contains("ender_chest");
        }

        /**
         * 核算投出 1 份催化剂后的真实净增产出（结合坩埚真实扣水/扣源质校验，绝不把捡回自己丢出的催化剂算作产出！）：
         * 铁粒 1→3 净增 = (invNow - invBeforeThrow) = +2；铁锭→神秘锭净增 = +1。
         */
        public static int confirmedNetGain(int invBeforeThrow, int invNow, boolean crucibleConsumed) {
            if (!crucibleConsumed) return 0;
            return Math.max(0, invNow - invBeforeThrow);
        }

        /** 同物嬗变单次期望净增量（如铁粒 1→3 为 2，非同物配方为 outputCount）。 */
        public static int expectedNetGainPerCraft(CrucibleRecipeInfo recipe) {
            if (recipe == null) return 1;
            boolean same = false;
            for (ItemKey cat : recipe.catalysts) {
                if (ThaumcraftMagicBridge.itemsOreEquivalent(cat, recipe.output)) {
                    same = true;
                    break;
                }
            }
            return same ? Math.max(1, recipe.outputCount - 1) : Math.max(1, recipe.outputCount);
        }

        /** 仅在一个批次确认完成后、投下一批任何材料之前决定是否清空坩埚。 */
        public static boolean shouldEmptyCrucible(CrucibleSnapshot snap, int craftsSinceClean,
                                                  int remainingTargetUnits, boolean outputConfirmed) {
            return shouldEmptyCrucible(snap, craftsSinceClean, remainingTargetUnits, outputConfirmed, false);
        }

        /**
         * 坩埚清理决策（仅在批次边界生效）：
         * <ul>
         *   <li>未确认上一批产物（{@code !outputConfirmed}）或已经开始投下一批源质料（{@code batchFeedingStarted}）时，绝不清锅，避免清掉新投的原料。</li>
         *   <li>锅已完全空（{@code waterMb == 0 && totalAspects == 0}）时绝不再清，避免空锅反复清空。</li>
         *   <li>尚未完成本任务任何一次合成（{@code craftsSinceClean <= 0}）时，绝不擅自清掉玩家开局前原有源质。</li>
         *   <li>达到每轮连续合成上限（{@code craftsSinceClean >= MAX_CRAFTS_BEFORE_CLEAN}）时，即便当前 {@code totalAspects == 0} 但仍有余水，也在投下一批新料前先清锅补水！</li>
         * </ul>
         */
        public static boolean shouldEmptyCrucible(CrucibleSnapshot snap, int craftsSinceClean,
                                                  int remainingTargetUnits, boolean outputConfirmed,
                                                  boolean batchFeedingStarted) {
            if (!outputConfirmed || batchFeedingStarted || snap == null) return false;
            boolean hasWaterOrAspects = snap.waterMb > 0 || snap.totalAspects() > 0;
            if (!hasWaterOrAspects) return false;
            if (craftsSinceClean <= 0) return false;
            if (remainingTargetUnits <= 0) return snap.totalAspects() > 0;
            if (snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) return true;
            if (craftsSinceClean >= MAX_CRAFTS_BEFORE_CLEAN) return true;
            return snap.totalAspects() >= MAX_EXCESS_ASPECTS_BEFORE_CLEAN;
        }
        /**
         * 判断清空坩埚是否已完成（兼顾普通清空到 0 mB、终态空锅/清完杂源质直接收工，以及高速自动补水设备在清空后下一帧立刻灌满的情况）。
         */
        public static boolean isCrucibleCleanComplete(CrucibleSnapshot snap, int waterBeforeEmpty,
                                                      int emptyClicksSent, int remainingTargetUnits) {
            if (snap == null) return false;
            if (snap.totalAspects() > 0) return false;
            if (remainingTargetUnits <= 0) return true;
            if (snap.waterMb == 0) return true;
            return emptyClicksSent > 0 && (snap.waterMb > waterBeforeEmpty || snap.waterMb >= snap.tankCapacity);
        }
    }

    private Phase phase = Phase.IDLE;
    private Phase pausedFromPhase = Phase.IDLE;
    private CrucibleRecipeInfo activeRecipe;
    private BlockPos3 cruciblePos;
    private int targetCount = 1;
    private int producedCount;
    private int craftsSinceClean;
    private boolean outputConfirmed;
    private boolean batchFeedingStarted;
    private int aspectThrowsThisBatch;
    private int aspectMissRetries;
    private int waterBeforeEmpty;
    private static final int MAX_ASPECT_THROWS_PER_BATCH = 16;

    private final List<ItemKey> pendingAspectThrows = new ArrayList<>();
    private ItemKey currentThrowItem;
    private DirectFetchAction fetchAction;
    private boolean pathStarted;
    private int walkTicks;
    private int cooldownTicks;
    private int waitTicks;
    private int aspectsBeforeThrow;
    private int invBeforeCatalystThrow;
    private int waterBeforeCatalyst;
    private int aspectsBeforeCatalyst;
    private int catalystMissRetries;
    private int emptyRetries;
    private World startedWorld;
    private int startedDim = Integer.MIN_VALUE;
    private String statusText = "__IDLE__";
    private String lastActionError = "";

    private Tc4CrucibleAutoController() {}

    public static Tc4CrucibleAutoController get() {
        return INSTANCE;
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.PAUSED;
    }

    public boolean isPaused() {
        return phase == Phase.PAUSED;
    }

    public Phase getPhase() {
        return phase;
    }

    public CrucibleRecipeInfo getActiveRecipe() {
        return activeRecipe;
    }

    public BlockPos3 getCruciblePos() {
        return cruciblePos;
    }

    public int getTargetCount() {
        return targetCount;
    }

    public int getProducedCount() {
        return producedCount;
    }

    public String getStatusText() {
        if ("__IDLE__".equals(statusText)) return RtsI18n.zhEn("未启动", "Idle");
        if ("__STOPPED__".equals(statusText)) return RtsI18n.zhEn("已停止", "Stopped");
        return statusText;
    }

    public String getLastActionMessage() {
        if (lastActionError != null && !lastActionError.isEmpty()) return lastActionError;
        return getStatusText();
    }

    private boolean rejectAction(String reason) {
        lastActionError = reason;
        if (phase == Phase.IDLE) {
            statusText = reason;
        }
        return false;
    }

    public String diagnosticContext() {
        return "recipe=" + (activeRecipe != null ? activeRecipe.output.displayName : "none")
                + " crucible=" + cruciblePos
                + " progress=" + producedCount + "/" + targetCount
                + " phase=" + phase
                + " " + getStatusText();
    }

    public boolean start(Minecraft mc, CrucibleRecipeInfo recipe, int count, BlockPos3 preferredCrucible) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkStart(
                isActive(), TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_SELF_ALREADY_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("坩埚炼金任务正在运行，请先暂停或停止后再重新启动",
                    "Crucible task is already running; pause or stop it before restarting"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先暂停或停止",
                    "Another automation task is already running; stop or pause it first"));
        }
        if (!ThaumcraftMagicBridge.isAvailable()) {
            return rejectAction(RtsI18n.zhEn("未检测到神秘时代 4", "Thaumcraft 4 not installed"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return rejectAction(RtsI18n.zhEn("请先进入世界", "Must be in a world"));
        }
        if (recipe == null || recipe.output == null || recipe.catalysts.isEmpty()) {
            return rejectAction(RtsI18n.zhEn("请先选择有效的坩埚配方", "Select a valid Crucible recipe first"));
        }
        if (!ThaumcraftMagicBridge.isResearchComplete(mc.thePlayer.getCommandSenderName(), recipe.researchKey)) {
            return rejectAction(RtsI18n.zhEn("尚未解锁研究：", "Research not unlocked: ") + recipe.researchKey);
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        boolean prefPerm = preferredCrucible != null && StorageAccessConfig.get().isStationPermitted(preferredCrucible, feet);
        boolean prefExists = preferredCrucible != null && ThaumcraftMagicBridge.readCrucible(mc.theWorld, preferredCrucible) != null;
        List<BlockPos3> autoCandidates = Collections.emptyList();
        if (preferredCrucible == null) {
            List<CrucibleSnapshot> list = ThaumcraftMagicBridge.scanPermittedCrucibles(mc, feet, 48);
            autoCandidates = new ArrayList<>(list.size());
            for (CrucibleSnapshot c : list) autoCandidates.add(c.pos);
        }
        MagicTaskGuards.TargetResolution res = MagicTaskGuards.resolveTarget(
                preferredCrucible, prefPerm, prefExists, autoCandidates);
        if (!res.isOk()) {
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_DENIED) {
                return rejectAction(RtsI18n.zhEn("指定的坩埚超出工作区或已被禁止访问：",
                        "Selected Crucible is outside work area or denied: ") + preferredCrucible);
            }
            if (res.error == MagicTaskGuards.TargetError.PREFERRED_MISSING) {
                return rejectAction(RtsI18n.zhEn("指定的坩埚已失效、不存在或未加载：",
                        "Selected Crucible is missing or unloaded: ") + preferredCrucible);
            }
            return rejectAction(RtsI18n.zhEn("工作区与权限范围内未找到可用坩埚", "No permitted Crucible found in range"));
        }
        BlockPos3 chosen = res.target;

        clearOwnTransientStateOnly();
        this.lastActionError = "";
        this.activeRecipe = recipe;
        this.cruciblePos = chosen;
        this.targetCount = Math.max(1, Math.min(2048, count));
        this.producedCount = 0;
        this.craftsSinceClean = 0;
        this.outputConfirmed = true;
        this.batchFeedingStarted = false;
        this.aspectThrowsThisBatch = 0;
        this.aspectMissRetries = 0;
        this.pendingAspectThrows.clear();
        this.currentThrowItem = null;
        this.cooldownTicks = 0;
        this.waitTicks = 0;
        this.emptyRetries = 0;
        this.catalystMissRetries = 0;
        this.startedWorld = mc.theWorld;
        this.startedDim = mc.thePlayer.dimension;
        this.phase = Phase.WALK_CRUCIBLE;
        this.statusText = RtsI18n.zhEn("正在前往坩埚 ", "Heading to Crucible ") + chosen
                + " · " + recipe.output.displayName + " (0/" + this.targetCount + ")";
        GtnhRtsMod.LOG.info("[TC4-Crucible] Started {} x{} at {}", recipe.output.displayName, this.targetCount, chosen);
        return true;
    }

    public void pause() {
        if (!isActive()) return;
        pausedFromPhase = phase;
        phase = Phase.PAUSED;
        cancelTransientActions(Minecraft.getMinecraft());
        lastActionError = "";
        statusText = RtsI18n.zhEn("已暂停 (", "Paused (") + producedCount + "/" + targetCount + ")";
    }

    public boolean resume(Minecraft mc) {
        MagicTaskGuards.ConcurrencyDecision conc = MagicTaskGuards.checkResume(
                phase == Phase.PAUSED, TaskManager.get().isAutoControlActive());
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_NOT_PAUSED) {
            return rejectAction(RtsI18n.zhEn("当前坩埚任务未处于暂停状态", "Crucible task is not paused"));
        }
        if (conc == MagicTaskGuards.ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE) {
            return rejectAction(RtsI18n.zhEn("已有其他自动化任务正在运行，请先停止或暂停当前任务后再恢复",
                    "Another automation task is active; stop or pause it before resuming"));
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || cruciblePos == null) {
            return rejectAction(RtsI18n.zhEn("无法恢复坩埚任务（上下文无效）", "Cannot resume Crucible task"));
        }
        if (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim)) {
            return rejectAction(RtsI18n.zhEn("已切换世界或维度，无法恢复原坩埚任务",
                    "World or dimension changed; cannot resume previous Crucible task"));
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(cruciblePos, feet)) {
            return rejectAction(RtsI18n.zhEn("目标坩埚超出工作区或已被禁止访问：",
                    "Target Crucible is outside work area or denied: ") + cruciblePos);
        }
        if (ThaumcraftMagicBridge.readCrucible(mc.theWorld, cruciblePos) == null) {
            return rejectAction(RtsI18n.zhEn("目标坩埚已消失或未加载：",
                    "Target Crucible missing or unloaded: ") + cruciblePos);
        }
        cooldownTicks = 0;
        lastActionError = "";
        phase = (pausedFromPhase == Phase.IDLE || pausedFromPhase == Phase.PAUSED)
                ? Phase.WALK_CRUCIBLE : pausedFromPhase;
        statusText = RtsI18n.zhEn("已恢复 (", "Resumed (") + producedCount + "/" + targetCount + ")";
        return true;
    }

    public void stop() {
        if (phase == Phase.IDLE) return;
        boolean wasActive = isActive();
        if (MagicTaskGuards.shouldCancelSharedResourcesOnStop(wasActive)) {
            cancelTransientActions(Minecraft.getMinecraft());
        } else {
            clearOwnTransientStateOnly();
        }
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        pendingAspectThrows.clear();
        currentThrowItem = null;
        cooldownTicks = 0;
        lastActionError = "";
        statusText = "__STOPPED__";
    }

    private void abortSafe(Minecraft mc, String reason) {
        cancelTransientActions(mc);
        phase = Phase.IDLE;
        pausedFromPhase = Phase.IDLE;
        lastActionError = reason;
        statusText = reason;
        GtnhRtsMod.LOG.warn("[TC4-Crucible] Stopped: {}", reason);
    }

    private void clearOwnTransientStateOnly() {
        fetchAction = null;
        pathStarted = false;
        walkTicks = 0;
    }

    private void cancelTransientActions(Minecraft mc) {
        if (fetchAction != null) {
            try { fetchAction.cancel(mc); } catch (Throwable ignored) {}
            fetchAction = null;
        }
        NavigationEngine.get().cancel();
        pathStarted = false;
        walkTicks = 0;
    }

    public void tick(Minecraft mc) {
        if (!isActive()) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || activeRecipe == null || cruciblePos == null
                || (startedWorld != null && (mc.theWorld != startedWorld || mc.thePlayer.dimension != startedDim))) {
            stop();
            return;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isStationPermitted(cruciblePos, feet)) {
            abortSafe(mc, RtsI18n.zhEn("坩埚超出工作区或被禁止访问", "Crucible outside work area or denied"));
            return;
        }
        CrucibleSnapshot snap = ThaumcraftMagicBridge.readCrucible(mc.theWorld, cruciblePos);
        if (snap == null) {
            abortSafe(mc, RtsI18n.zhEn("目标坩埚已消失或未加载", "Target Crucible missing or unloaded"));
            return;
        }
        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }

        switch (phase) {
            case PREPARE_ITEMS:
                tickPrepareItems(mc, snap);
                break;
            case WALK_CRUCIBLE:
                tickWalkCrucible(mc, snap);
                break;
            case WAIT_BOIL_AND_WATER:
                tickWaitBoilAndWater(mc, snap);
                break;
            case THROW_ASPECT_ITEM:
                tickThrowAspectItem(mc, snap);
                break;
            case WAIT_ASPECT_ABSORB:
                tickWaitAspectAbsorb(mc, snap);
                break;
            case THROW_CATALYST:
                tickThrowCatalyst(mc, snap);
                break;
            case WAIT_OUTPUT_COLLECT:
                tickWaitOutputCollect(mc, snap);
                break;
            case EMPTY_CRUCIBLE:
                tickEmptyCrucible(mc, snap);
                break;
            case WAIT_REFILL:
                tickWaitRefill(mc, snap);
                break;
            default:
                break;
        }
    }

    private void tickPrepareItems(Minecraft mc, CrucibleSnapshot snap) {
        if (fetchAction != null) {
            IExecutionStep.Status st = fetchAction.tick(mc);
            if (st == IExecutionStep.Status.DONE) {
                fetchAction = null;
            } else if (st == IExecutionStep.Status.FAILED) {
                String why = fetchAction.getFailureReason();
                fetchAction = null;
                abortSafe(mc, RtsI18n.zhEn("取料失败：", "Fetch failed: ") + why);
                return;
            } else {
                return;
            }
        }
        // 1. 确保手头有至少 1 份催化剂
        if (findCatalystSlot(mc) < 0) {
            for (ItemKey cat : activeRecipe.catalysts) {
                DirectFetchAction fa = new DirectFetchAction(cat, 1);
                if (fa.start(mc)) {
                    fetchAction = fa;
                    statusText = RtsI18n.zhEn("正在获取催化剂：", "Fetching catalyst: ") + cat.displayName;
                    return;
                }
            }
            abortSafe(mc, RtsI18n.zhEn("背包与仓储中缺少催化剂：", "Missing catalyst: ")
                    + activeRecipe.catalysts.get(0).displayName);
            return;
        }
        // 2. 规划本轮所需的源质供体物品（与界面预览共用同一套选料规则）
        Map<String, Integer> deficit = CruciblePlanner.missingAspects(activeRecipe.aspects, snap.aspects);
        if (deficit.isEmpty()) {
            pendingAspectThrows.clear();
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        List<ItemKey> plan = planAspectFeedForRecipe(mc, activeRecipe, deficit);
        if (plan.isEmpty()) {
            abortSafe(mc, RtsI18n.zhEn("未找到可安全提供所需源质的廉价材料（已保护工具、设备与被倍增金属的高价值形态）：",
                    "No safe aspect-source items available for: ") + deficit);
            return;
        }
        for (ItemKey needItem : plan) {
            if (findSafeFeedSlot(mc, needItem) < 0) {
                DirectFetchAction fa = new DirectFetchAction(needItem, 1);
                if (fa.start(mc)) {
                    fetchAction = fa;
                    statusText = RtsI18n.zhEn("正在获取源质材料：", "Fetching aspect item: ") + needItem.displayName;
                    return;
                }
                abortSafe(mc, RtsI18n.zhEn("无法获取源质材料：", "Failed to fetch aspect item: ") + needItem.displayName);
                return;
            }
        }
        pendingAspectThrows.clear();
        pendingAspectThrows.addAll(plan);
        phase = Phase.WALK_CRUCIBLE;
    }

    private void tickWalkCrucible(Minecraft mc, CrucibleSnapshot snap) {
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (producedCount >= targetCount) {
            if (CruciblePlanner.shouldEmptyCrucible(snap, craftsSinceClean, 0, outputConfirmed, batchFeedingStarted)
                    && findWandSlot(mc) >= 0) {
                waterBeforeEmpty = snap.waterMb;
                phase = Phase.EMPTY_CRUCIBLE;
                emptyRetries = 0;
                return;
            }
            cancelTransientActions(mc);
            phase = Phase.IDLE;
            statusText = RtsI18n.zhEn("已完成 ", "Completed ") + activeRecipe.output.displayName
                    + " ×" + producedCount;
            return;
        }
        if (!ensureAdjacentToCrucible(mc)) return;

        // 仅在批次边界（未开始投下一批任何材料前）作清锅决定，绝不先投新料再清掉！
        if (CruciblePlanner.shouldEmptyCrucible(snap, craftsSinceClean, targetCount - producedCount,
                outputConfirmed, batchFeedingStarted)) {
            if (findWandSlot(mc) >= 0) {
                pendingAspectThrows.clear();
                waterBeforeEmpty = snap.waterMb;
                phase = Phase.EMPTY_CRUCIBLE;
                emptyRetries = 0;
                return;
            }
            if (snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
                phase = Phase.WAIT_REFILL;
                waitTicks = 0;
                return;
            }
        }
        if (!snap.isBoiling() || snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
            phase = Phase.WAIT_BOIL_AND_WATER;
            waitTicks = 0;
            return;
        }
        Map<String, Integer> deficit = CruciblePlanner.missingAspects(activeRecipe.aspects, snap.aspects);
        if (!deficit.isEmpty()) {
            if (pendingAspectThrows.isEmpty()) {
                phase = Phase.PREPARE_ITEMS;
                return;
            }
            phase = Phase.THROW_ASPECT_ITEM;
            return;
        }
        if (findCatalystSlot(mc) < 0) {
            phase = Phase.PREPARE_ITEMS;
            return;
        }
        phase = Phase.THROW_CATALYST;
    }

    private void tickWaitBoilAndWater(Minecraft mc, CrucibleSnapshot snap) {
        if (snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
            // 若玩家手头有水桶，尝试直接向坩埚倒水；否则等待永盛水瓮/管道自动灌满
            int waterSlot = findWaterBucketSlot(mc);
            if (waterSlot >= 0 && ensureAdjacentToCrucible(mc) && selectHotbarSlot(mc, waterSlot)) {
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, cruciblePos);
                if (hit != null) {
                    InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
                    cooldownTicks = 10;
                    statusText = RtsI18n.zhEn("正在向坩埚灌水…", "Refilling crucible water…");
                    return;
                }
            }
            statusText = RtsI18n.zhEn("等待坩埚灌满水 (", "Waiting for crucible water (")
                    + snap.waterMb + " mB)";
            cooldownTicks = 10;
            return;
        }
        if (!snap.isBoiling()) {
            waitTicks++;
            statusText = RtsI18n.zhEn("等待坩埚加热沸腾 (heat=", "Waiting for crucible to boil (heat=")
                    + snap.heat + "/151)";
            if (waitTicks > 400) {
                abortSafe(mc, RtsI18n.zhEn("坩埚长时间未沸腾（heat <= 150），请检查下方热源",
                        "Crucible failed to boil (heat <= 150); check heat source below"));
                return;
            }
            cooldownTicks = 5;
            return;
        }
        waitTicks = 0;
        phase = Phase.WALK_CRUCIBLE;
    }

    private void tickThrowAspectItem(Minecraft mc, CrucibleSnapshot snap) {
        if (!snap.isBoiling() || snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
            phase = Phase.WAIT_BOIL_AND_WATER;
            return;
        }
        Map<String, Integer> deficit = CruciblePlanner.missingAspects(activeRecipe.aspects, snap.aspects);
        if (deficit.isEmpty()) {
            pendingAspectThrows.clear();
            phase = Phase.THROW_CATALYST;
            return;
        }
        if (pendingAspectThrows.isEmpty()) {
            phase = Phase.PREPARE_ITEMS;
            return;
        }
        if (!ensureAdjacentToCrucible(mc)) return;

        ItemKey next = pendingAspectThrows.get(0);
        int slot = findSafeFeedSlot(mc, next);
        if (slot < 0) {
            pendingAspectThrows.clear();
            phase = Phase.PREPARE_ITEMS;
            return;
        }
        if (aspectThrowsThisBatch >= MAX_ASPECT_THROWS_PER_BATCH) {
            abortSafe(mc, RtsI18n.zhEn("本轮源质投料次数达到上限仍未满足配方，已安全停止防止无限投料",
                    "Exceeded per-batch aspect throw limit; stopped safely to prevent runaway throwing"));
            return;
        }
        if (!selectHotbarSlot(mc, slot)) return;
        aspectsBeforeThrow = snap.totalAspects();
        currentThrowItem = next;
        batchFeedingStarted = true;
        aspectThrowsThisBatch++;
        aimIntoCrucible(mc);
        mc.thePlayer.dropOneItem(false);
        pendingAspectThrows.remove(0);
        waitTicks = 0;
        cooldownTicks = 4;
        phase = Phase.WAIT_ASPECT_ABSORB;
        statusText = RtsI18n.zhEn("投入源质材料：", "Throwing aspect item: ") + next.displayName;
    }

    private void tickWaitAspectAbsorb(Minecraft mc, CrucibleSnapshot snap) {
        waitTicks++;
        if (snap.totalAspects() > aspectsBeforeThrow) {
            aspectMissRetries = 0;
            currentThrowItem = null;
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        if (waitTicks >= 20 && !hasDroppedItemNearCrucible(mc, currentThrowItem)) {
            currentThrowItem = null;
            if (++aspectMissRetries >= 4) {
                abortSafe(mc, RtsI18n.zhEn("源质材料多次未能被坩埚吸收（可能偏离或被拾回），已停止防无限投料",
                        "Aspect item was not absorbed by crucible repeatedly; stopped safely"));
                return;
            }
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        if (waitTicks > THROW_SETTLE_TIMEOUT_TICKS) {
            currentThrowItem = null;
            if (++aspectMissRetries >= 4) {
                abortSafe(mc, RtsI18n.zhEn("等待坩埚吸收源质多次超时，已安全停止",
                        "Timed out waiting for crucible to absorb aspect items repeatedly"));
                return;
            }
            phase = Phase.WALK_CRUCIBLE;
        }
    }

    private void tickThrowCatalyst(Minecraft mc, CrucibleSnapshot snap) {
        if (!snap.isBoiling() || snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
            phase = Phase.WAIT_BOIL_AND_WATER;
            return;
        }
        if (!CruciblePlanner.missingAspects(activeRecipe.aspects, snap.aspects).isEmpty()) {
            phase = Phase.PREPARE_ITEMS;
            return;
        }
        int catSlot = findCatalystSlot(mc);
        if (catSlot < 0) {
            phase = Phase.PREPARE_ITEMS;
            return;
        }
        if (!ensureAdjacentToCrucible(mc)) return;
        if (!selectHotbarSlot(mc, catSlot)) return;

        invBeforeCatalystThrow = countOreEquivalentInPlayerInv(mc, activeRecipe.output);
        waterBeforeCatalyst = snap.waterMb;
        aspectsBeforeCatalyst = snap.totalAspects();
        aimIntoCrucible(mc);
        mc.thePlayer.dropOneItem(false);
        outputConfirmed = false;
        waitTicks = 0;
        cooldownTicks = 4;
        phase = Phase.WAIT_OUTPUT_COLLECT;
        statusText = RtsI18n.zhEn("投入催化剂，等待产出收取…", "Threw catalyst, waiting for output…");
    }

    private void tickWaitOutputCollect(Minecraft mc, CrucibleSnapshot snap) {
        waitTicks++;
        boolean crucibleConsumed = snap.waterMb < waterBeforeCatalyst || snap.totalAspects() < aspectsBeforeCatalyst;
        int nowOut = countOreEquivalentInPlayerInv(mc, activeRecipe.output);
        int netGain = CruciblePlanner.confirmedNetGain(invBeforeCatalystThrow, nowOut, crucibleConsumed);
        int expectedNet = CruciblePlanner.expectedNetGainPerCraft(activeRecipe);
        if (netGain >= expectedNet) {
            producedCount += netGain;
            craftsSinceClean++;
            catalystMissRetries = 0;
            aspectMissRetries = 0;
            aspectThrowsThisBatch = 0;
            batchFeedingStarted = false;
            outputConfirmed = true;
            statusText = RtsI18n.zhEn("已确认净增 ", "Confirmed net gain ") + activeRecipe.output.displayName
                    + " (" + producedCount + "/" + targetCount + ")";
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        // 若未消耗锅内水/源质且催化剂实体已不在锅旁（被自己捡回），绝不计作产出，限次重试后停机
        if (!crucibleConsumed && waitTicks >= 20 && !hasAnyCatalystEntityNearCrucible(mc)) {
            if (++catalystMissRetries >= 4) {
                abortSafe(mc, RtsI18n.zhEn("催化剂未能落入坩埚（可能站位偏离或被自身拾回），已停止防空投",
                        "Catalyst did not enter crucible (picked back up or missed); stopped"));
                return;
            }
            outputConfirmed = true;
            phase = Phase.WALK_CRUCIBLE;
            cooldownTicks = 6;
            return;
        }
        if (waitTicks > COLLECT_TIMEOUT_TICKS) {
            if (netGain > 0) {
                producedCount += netGain;
                craftsSinceClean++;
                catalystMissRetries = 0;
                aspectMissRetries = 0;
                aspectThrowsThisBatch = 0;
                batchFeedingStarted = false;
                outputConfirmed = true;
                phase = Phase.WALK_CRUCIBLE;
            } else {
                abortSafe(mc, RtsI18n.zhEn("等待坩埚产出拾取超时，未确认净增入包，已保护停止",
                        "Timed out confirming crucible output pickup; stopped safely"));
            }
        }
    }

    private void tickEmptyCrucible(Minecraft mc, CrucibleSnapshot snap) {
        if (!outputConfirmed) {
            phase = Phase.WAIT_OUTPUT_COLLECT;
            return;
        }
        int remaining = Math.max(0, targetCount - producedCount);
        if (CruciblePlanner.isCrucibleCleanComplete(snap, waterBeforeEmpty, emptyRetries, remaining)) {
            craftsSinceClean = 0;
            batchFeedingStarted = false;
            aspectThrowsThisBatch = 0;
            emptyRetries = 0;
            if (remaining <= 0) {
                cancelTransientActions(mc);
                phase = Phase.IDLE;
                statusText = RtsI18n.zhEn("已完成 ", "Completed ") + activeRecipe.output.displayName
                        + " ×" + producedCount;
                return;
            }
            phase = (snap.waterMb >= ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB && snap.isBoiling())
                    ? Phase.WALK_CRUCIBLE : Phase.WAIT_REFILL;
            waitTicks = 0;
            return;
        }
        if (!ensureAdjacentToCrucible(mc)) return;
        int wandSlot = findWandSlot(mc);
        if (wandSlot < 0) {
            abortSafe(mc, RtsI18n.zhEn("清空坩埚需要法杖（Wand），背包未找到法杖",
                    "Need a Thaumcraft Wand to empty crucible"));
            return;
        }
        if (!selectHotbarSlot(mc, wandSlot)) return;
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, cruciblePos);
        if (hit == null) {
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        if (++emptyRetries > 6) {
            abortSafe(mc, RtsI18n.zhEn("清空坩埚超时", "Timed out emptying crucible"));
            return;
        }
        // TC4 坩埚清空由 ItemWandCasting.onItemRightClick 触发 TileCrucible.onWandRightClick(World, ItemStack, EntityPlayer)，
        // 必须在原子化 C0B 潜行窗口内调用 sendUseItemFacing，不能只看 rightClickBlock 返回值！
        ItemStack held = mc.thePlayer.inventory.getCurrentItem();
        if (held != null && ThaumcraftMagicBridge.isWand(held)) {
            InputOverrideHandler.sendUseItemFacingWithSneak(mc, held, hit.rotation, true);
        }
        cooldownTicks = 12;
        statusText = RtsI18n.zhEn("正在潜行用法杖清空坩埚…", "Emptying crucible with wand…");
    }

    private void tickWaitRefill(Minecraft mc, CrucibleSnapshot snap) {
        if (snap.waterMb >= ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB && snap.isBoiling()) {
            waitTicks = 0;
            phase = Phase.WALK_CRUCIBLE;
            return;
        }
        // 尝试用背包内水桶补水，否则等待自动补水设备（如永盛水瓮/流体管）
        if (snap.waterMb < ThaumcraftMagicBridge.CRUCIBLE_WATER_PER_CRAFT_MB) {
            int waterSlot = findWaterBucketSlot(mc);
            if (waterSlot >= 0 && ensureAdjacentToCrucible(mc) && selectHotbarSlot(mc, waterSlot)) {
                InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, cruciblePos);
                if (hit != null) {
                    InputOverrideHandler.rightClickBlockWithSneak(mc, mc.thePlayer.inventory.getCurrentItem(), hit, false);
                    cooldownTicks = 10;
                    return;
                }
            }
        }
        statusText = RtsI18n.zhEn("等待坩埚重新灌满并沸腾 (water=", "Waiting for refill & boil (water=")
                + snap.waterMb + "mB, heat=" + snap.heat + ")";
        cooldownTicks = 8;
    }

    private boolean ensureAdjacentToCrucible(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        double dx = (cruciblePos.x + 0.5D) - mc.thePlayer.posX;
        double dz = (cruciblePos.z + 0.5D) - mc.thePlayer.posZ;
        int dy = Math.abs(cruciblePos.y - feet.y);
        if (dx * dx + dz * dz <= 3.5D && dy <= 2
                && InputOverrideHandler.findReachableBlockHit(mc, cruciblePos) != null) {
            NavigationEngine.get().cancel();
            pathStarted = false;
            walkTicks = 0;
            return true;
        }
        walkTicks++;
        if (walkTicks > 600) {
            abortSafe(mc, RtsI18n.zhEn("无法到达坩埚附近", "Cannot reach Crucible"));
            return false;
        }
        if (!pathStarted || !NavigationEngine.get().isBusy()) {
            BlockPos3 stand = InputOverrideHandler.findBestLineOfSightStandPos(mc, cruciblePos);
            pathStarted = true;
            if (stand != null) {
                NavigationEngine.get().setGoalAndPath(Goals.block(stand));
            } else {
                NavigationEngine.get().setGoalAndPath(Goals.near(cruciblePos.x, cruciblePos.y, cruciblePos.z, 1));
            }
            statusText = RtsI18n.zhEn("正在走向坩埚 ", "Walking to Crucible ") + cruciblePos;
        }
        return false;
    }

    private void aimIntoCrucible(Minecraft mc) {
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = (cruciblePos.x + 0.5D) - eye.xCoord;
        double dy = (cruciblePos.y + 0.65D) - eye.yCoord;
        double dz = (cruciblePos.z + 0.5D) - eye.zCoord;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * 180.0D / Math.PI) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, horiz) * 180.0D / Math.PI);
        Rotation rot = new Rotation(yaw, pitch);
        mc.thePlayer.rotationYaw = rot.yaw;
        mc.thePlayer.rotationPitch = rot.pitch;
        InputOverrideHandler.syncPlayerPosAndLookPacket(mc, rot);
    }

    private boolean selectHotbarSlot(Minecraft mc, int slot) {
        if (slot < 0) return false;
        if (slot >= 9) {
            int targetHotbar = 8;
            for (int i = 8; i >= 0; i--) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    targetHotbar = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, targetHotbar, false);
            cooldownTicks = 4;
            return false;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        return true;
    }

    private int findCatalystSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] == null) continue;
            ItemKey k = ItemKeyAdapter.fromStack(inv[i]);
            if (k == null) continue;
            for (ItemKey cat : activeRecipe.catalysts) {
                if (ThaumcraftMagicBridge.itemsOreEquivalent(k, cat)) return i;
            }
        }
        return -1;
    }

    /** 统一的源质供体规划入口（界面预览与实际投料严格保持一致）。 */
    private static List<ItemKey> planAspectFeedForRecipe(Minecraft mc, CrucibleRecipeInfo recipe,
                                                         Map<String, Integer> deficit) {
        if (mc == null || mc.thePlayer == null || recipe == null || deficit == null || deficit.isEmpty()) {
            return Collections.emptyList();
        }
        List<ItemKey> protectedKeys = new ArrayList<>(recipe.catalysts);
        protectedKeys.add(recipe.output);
        List<ItemKey> fromInv = CruciblePlanner.selectAspectFeedItems(
                deficit, collectSafeFeedInventoryMap(mc), k -> lookupAspectForKey(mc, k), protectedKeys, recipe);
        if (!fromInv.isEmpty()) return fromInv;
        return CruciblePlanner.selectAspectFeedItems(
                deficit, collectSafeStorageFeedMap(mc), k -> lookupAspectForKey(mc, k), protectedKeys, recipe);
    }

    /** 启动前预览将被投入坩埚提供源质的材料，与实际执行选料完全一致。 */
    public String previewAspectFeedSummary(Minecraft mc, CrucibleRecipeInfo recipe) {
        if (mc == null || mc.thePlayer == null || recipe == null || recipe.aspects.isEmpty()) return "";
        List<ItemKey> chosen = planAspectFeedForRecipe(mc, recipe, recipe.aspects);
        if (chosen.isEmpty()) {
            return RtsI18n.zhEn("预计源质料：当前未找到安全廉价供体", "Aspect feed: no safe cheap source found");
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ItemKey k : chosen) counts.merge(k.displayName, 1, Integer::sum);
        StringBuilder sb = new StringBuilder(RtsI18n.zhEn("预计源质料：", "Aspect feed: "));
        boolean first = true;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(e.getKey()).append("×").append(e.getValue());
        }
        return sb.toString();
    }

    private static int findSafeFeedSlot(Minecraft mc, ItemKey key) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] != null && !CruciblePlanner.isProtectedFeedStack(inv[i])
                    && ItemKeyAdapter.stackMatches(inv[i], key)) {
                return i;
            }
        }
        return -1;
    }

    private static int findWandSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (ThaumcraftMagicBridge.isWand(inv[i])) return i;
        }
        return -1;
    }

    private static int findWaterBucketSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] == null) continue;
            ItemKey k = ItemKeyAdapter.fromStack(inv[i]);
            if (k != null && k.isFilledWaterBucket()) return i;
        }
        return -1;
    }

    private static int countOreEquivalentInPlayerInv(Minecraft mc, ItemKey target) {
        int sum = 0;
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (ItemStack st : inv) {
            if (st == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (ThaumcraftMagicBridge.itemsOreEquivalent(k, target)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static Map<ItemKey, Integer> collectSafeFeedInventoryMap(Minecraft mc) {
        Map<ItemKey, Integer> map = new LinkedHashMap<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (CruciblePlanner.isProtectedFeedStack(st)) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k != null) map.merge(k, st.stackSize, Integer::sum);
        }
        return map;
    }

    public static Map<ItemKey, Integer> collectSafeStorageFeedMap(Minecraft mc) {
        Map<ItemKey, Integer> raw = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<ItemKey, Integer> safe = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : raw.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (CruciblePlanner.isProtectedFeedItem(e.getKey(), null)) continue;
            ItemStack sample = ItemKeyAdapter.toStack(e.getKey(), 1);
            if (CruciblePlanner.isProtectedFeedStack(sample)) continue;
            safe.put(e.getKey(), e.getValue());
        }
        return safe;
    }

    private static Map<String, Integer> lookupAspectForKey(Minecraft mc, ItemKey key) {
        if (key == null) return Collections.emptyMap();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && !CruciblePlanner.isProtectedFeedStack(st) && ItemKeyAdapter.stackMatches(st, key)) {
                return ThaumcraftMagicBridge.getItemAspects(st);
            }
        }
        ItemStack sample = ItemKeyAdapter.toStack(key, 1);
        return sample != null ? ThaumcraftMagicBridge.getItemAspects(sample) : Collections.emptyMap();
    }

    @SuppressWarnings("unchecked")
    private boolean hasDroppedItemNearCrucible(Minecraft mc, ItemKey key) {
        if (key == null || mc.theWorld == null) return false;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                cruciblePos.x - 1.5D, cruciblePos.y - 0.5D, cruciblePos.z - 1.5D,
                cruciblePos.x + 2.5D, cruciblePos.y + 2.5D, cruciblePos.z + 2.5D);
        List<EntityItem> items = mc.theWorld.getEntitiesWithinAABB(EntityItem.class, box);
        for (EntityItem ei : items) {
            if (ei == null || ei.isDead) continue;
            ItemStack st = ei.getEntityItem();
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private boolean hasAnyCatalystEntityNearCrucible(Minecraft mc) {
        if (mc.theWorld == null || activeRecipe == null) return false;
        AxisAlignedBB box = AxisAlignedBB.getBoundingBox(
                cruciblePos.x - 1.5D, cruciblePos.y - 0.5D, cruciblePos.z - 1.5D,
                cruciblePos.x + 2.5D, cruciblePos.y + 2.5D, cruciblePos.z + 2.5D);
        List<EntityItem> items = mc.theWorld.getEntitiesWithinAABB(EntityItem.class, box);
        for (EntityItem ei : items) {
            if (ei == null || ei.isDead) continue;
            ItemKey k = ItemKeyAdapter.fromStack(ei.getEntityItem());
            if (k == null) continue;
            for (ItemKey cat : activeRecipe.catalysts) {
                if (ThaumcraftMagicBridge.itemsOreEquivalent(k, cat)) return true;
            }
        }
        return false;
    }
}
