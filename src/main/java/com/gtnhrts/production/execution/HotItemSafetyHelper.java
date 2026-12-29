package com.gtnhrts.production.execution;

import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.world.HazardPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.client.RtsI18n;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * GTNH 2.9.0 防烫伤 / 高温热锭与深冷防冻伤保护工具类。
 *
 * <p>识别格雷科技高温热锭（{@code ingotHot*}、{@code gt.metaitem.01} meta 12000..12999）并检查玩家是否具备
 * 隔热防护（全套防化服 Hazmat / 量子套 Quantum、抗火药水效果，或 GT5u {@code GTUtility.isWearingFullHeatHazmat}）。
 * 当玩家缺乏防护时，{@link ProductionJob} 会协调零滞留的热锭直传流程（直接送入真空冷冻机或安全缓冲容器），
 * 并拒绝预取热锭或让热锭滞留在玩家背包中。</p>
 */
public final class HotItemSafetyHelper {
    private static boolean gtHazmatReflectInit;
    private static Method mIsWearingFullHeatHazmat;
    private static Method mIsWearingFullFrostHazmat;
    private static Method mElectricHazmat;
    private static Method mFullHazmatPiece;
    private static Method mGetHeatDamageFromItem;
    private static Method mProtectsAgainstHazardFully;
    private static Object enumHazardHeat;
    private static Object enumHazardFrost;
    private static Method mBaublesGetBaubles;

    /** GT 的热锭伤害带 fire 标记。龙之进化按当前穿戴装备的总抗火值取消该伤害，无尽散件也可生效。 */
    static final class ArmorFireResistance {
        private static final ArmorFireResistance DE = resolve();
        private final Method summary;
        private final java.lang.reflect.Field resistance;

        ArmorFireResistance(Class<?> type) throws ReflectiveOperationException {
            summary = type.getMethod("get", EntityPlayer.class);
            resistance = type.getField("fireResistance");
        }

        private static ArmorFireResistance resolve() {
            try {
                return new ArmorFireResistance(Class.forName(
                        "com.brandon3055.draconicevolution.common.items.armor.ArmorSummary", false,
                        HotItemSafetyHelper.class.getClassLoader()));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        boolean protects(EntityPlayer player) {
            try {
                Object equipped = summary.invoke(null, player);
                return equipped != null && resistance.getFloat(equipped) >= 1f;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
                return false;
            }
        }
    }

    /**
     * 可无头测试的纯 Java 高温隔热与深冷防冻伤保护策略。
     * <ul>
     *   <li>当反射调用成功时严格采信 {@code HazardProtection.isWearingFullHeatHazmat == false}
     *       （在返回 {@code Boolean.FALSE} 时绝不回退到护甲名称字符串启发式判断）；</li>
     *   <li>从回退隔热护甲启发式规则中排除 IC2 纳米套（{@code "nano"}）；</li>
     *   <li>绝不允许 {@code Potion.fireResistance} 或 {@code isImmuneToFire()} 屏蔽深冷流体/物品
     *       （{@code <= 220K}，如 {@code liquid_nitrogen}、{@code liquid_oxygen}、{@code liquid_helium}、
     *       {@code cryotheum}）的冻伤危险防护检查。</li>
     * </ul>
     */
    public static final class ProtectionPolicy {
        private ProtectionPolicy() {}

        public static boolean isCryogenicTemperature(int temperatureKelvin) {
            return temperatureKelvin <= 220;
        }

        public static boolean isCryogenicFluidName(String fluidName) {
            if (fluidName == null || fluidName.isEmpty()) return false;
            String fl = fluidName.trim().toLowerCase(Locale.ROOT);
            return fl.contains("liquid_nitrogen")
                    || fl.contains("liquid_oxygen")
                    || fl.contains("liquid_helium")
                    || fl.contains("liquid_air")
                    || fl.contains("liquid_hydrogen")
                    || fl.contains("liquid_argon")
                    || fl.contains("cryotheum");
        }

        public static boolean isArmorPieceFallbackHeatProtective(String armorClassName, String armorUnlocName) {
            String cls = armorClassName != null ? armorClassName.toLowerCase(Locale.ROOT) : "";
            String unloc = armorUnlocName != null ? armorUnlocName.toLowerCase(Locale.ROOT) : "";
            // IC2 纳米套（"nano"）在 GTNH 中无法抵御工业高炉（EBF）产出的高温热锭烫伤！
            return cls.contains("hazmat") || cls.contains("quantum") || cls.contains("gravichest")
                    || unloc.contains("hazmat") || unloc.contains("quantum")
                    || unloc.contains("scuba") || unloc.contains("rubberboots");
        }

        public static boolean isProtectedAgainstHazard(boolean creativeMode,
                                                       boolean isCryogenic,
                                                       boolean immuneToFire,
                                                       boolean hasFireResistance,
                                                       Boolean hazmatReflectResult,
                                                       int fallbackProtectedArmorPieces) {
            return isProtectedAgainstHazard(creativeMode, isCryogenic, immuneToFire, hasFireResistance,
                    hazmatReflectResult, false, fallbackProtectedArmorPieces);
        }

        public static boolean isProtectedAgainstHazard(boolean creativeMode,
                                                       boolean isCryogenic,
                                                       boolean immuneToFire,
                                                       boolean hasFireResistance,
                                                       Boolean hazmatReflectResult,
                                                       boolean hasBaubleGloveProtection,
                                                       int fallbackProtectedArmorPieces) {
            if (creativeMode) return true;
            if (isCryogenic) {
                // 抗火药水 / 火焰免疫绝不能抵御深冷（<= 220K）冻伤！
                if (hazmatReflectResult != null) {
                    return hazmatReflectResult;
                }
                return fallbackProtectedArmorPieces >= 4;
            }
            if (immuneToFire || hasFireResistance) {
                return true;
            }
            if (hazmatReflectResult != null) {
                // 严格采信 HazardProtection.isWearingFullHeatHazmat == false，绝不回退到护甲字符串启发式判断！
                return hazmatReflectResult || hasBaubleGloveProtection;
            }
            return hasBaubleGloveProtection || fallbackProtectedArmorPieces >= 4;
        }

        /**
         * FIX-020：精确对齐 GTNH 2.9.0 真实背包烫伤/冻伤规则（{@code GTProxy} {@code GTUtility.getHeatDamageFromItem}
         * + {@code GTNewHorizonsCoreMod} {@code HazardousItems.xml}）：
         * <ul>
         *   <li>当 {@code gtHeatDamageReflectResult != null} 时：若 {@code != 0.0f}（如工业高炉热坎塔尔/热钛/热钨钢锭、
         *       等离子单元、深冷材料）直接判定为危险源；若 {@code == 0.0f}，则说明 GT5u 明确不对其施加背包烫伤，
         *       此时仅当命中 {@code HazardousItems.xml} 的显式岩浆容器（如 {@code clayBucketLava}、{@code lava_bucket}、
         *       装有 {@code lava} 的流体容器）或深冷流体（{@code <= 220K}）时才判为危险源，
         *       彻底杜绝将 {@code TConstruct:buckets@25}（黏性凝胶桶，{@code glue} ~473K）、杂酚油桶等无害温热桶误判为烫手物品！</li>
         *   <li>无反射环境（无头单测）下按 {@code ingotHot*}/{@code cellPlasma*}/12000..12999/显式危险流体规则判定。</li>
         * </ul>
         */
        public static boolean isGtnhHazardousXmlBurnItem(String registryId, int meta, String containedFluidName) {
            String reg = registryId != null ? registryId.trim().toLowerCase(Locale.ROOT) : "";
            return "iguanatweakstconstruct:claybucketlava".equals(reg)
                    || "dreamcraft:glowingmarshmallow".equals(reg)
                    || ("magicbees:capsule.magic".equals(reg) && meta == 2);
        }

        /**
         * 判断给定注册名是否属于 GTNH 2.9.0 中不会触发 GT5u 背包热伤的常规桶类容器（FIX-020）：
         * 涵盖匠魂流体桶（如 {@code TConstruct:buckets@25} 黏性凝胶桶）、原版水/奶/熔岩桶（熔岩在含流体名校验处单独拦截）、
         * Forge 通用满桶及非岩浆类的烧制粘土桶（排除 {@code clayBucketLava}）。
         */
        public static boolean isSafeNonScaldingBucketRegistry(String registryId) {
            if (registryId == null || registryId.isEmpty()) return false;
            String reg = registryId.trim().toLowerCase(Locale.ROOT);
            int hash = reg.indexOf('#');
            String baseReg = hash >= 0 ? reg.substring(0, hash) : reg;
            if ("tconstruct:buckets".equals(baseReg)
                    || "minecraft:lava_bucket".equals(baseReg)
                    || "minecraft:water_bucket".equals(baseReg)
                    || "minecraft:milk_bucket".equals(baseReg)
                    || "forge:bucketfilled".equals(baseReg)) {
                return true;
            }
            return baseReg.startsWith("iguanatweakstconstruct:claybucket")
                    && !"iguanatweakstconstruct:claybucketlava".equals(baseReg);
        }

        /**
         * [FIX-031a]：识别常温元素/化工气体（如 {@code fluorine}、{@code oxygen}、{@code nitrogen}、{@code hydrogen}）：
         * Forge {@code Fluid.getTemperature()} 对这些气体存储的是其沸点（53K..90K），但在 GTNH 2.9.0 中常温气体单元
         * （{@code GTUtility.getHeatDamageFromItem == 0.0f}）完全无冻伤效果，唯有显式深冷液态流体（{@code liquid_*} / {@code cryotheum}）才属于深冷源！
         */
        public static boolean isNonCryogenicRoomTempGasName(String fluidName) {
            if (fluidName == null || fluidName.isEmpty()) return false;
            String fl = fluidName.trim().toLowerCase(Locale.ROOT);
            if (isCryogenicFluidName(fl)) return false;
            return fl.equals("fluorine") || fl.equals("oxygen") || fl.equals("nitrogen")
                    || fl.equals("hydrogen") || fl.equals("helium") || fl.equals("argon")
                    || fl.equals("neon") || fl.equals("krypton") || fl.equals("xenon")
                    || fl.equals("radon") || fl.equals("chlorine") || fl.equals("methane")
                    || fl.equals("air") || fl.equals("carbonmonoxide") || fl.equals("carbondioxide")
                    || fl.equals("deuterium") || fl.equals("tritium") || fl.equals("ammonia");
        }

        /**
         * 无头回退模式下的流体危险性判定（FIX-020 / FIX-031a）：
         * 显式豁免胶水、杂酚油、水、牛奶、生物质等无害温热液体以及常温元素/化工气体；
         * 仅将熔融金属（{@code molten.*}）、等离子体、岩浆、蒸汽、过热流体、烈焰炽焱、深冷流体或 {@code >= 1300K} 的超高温流体判为危险源。
         */
        public static boolean isHazardousFluidDescriptor(String fluidName, int temperatureKelvin) {
            if (fluidName == null || fluidName.isEmpty()) return false;
            String fl = fluidName.trim().toLowerCase(Locale.ROOT);
            if (fl.equals("glue") || fl.equals("liquidglue") || fl.equals("creosote")
                    || fl.equals("oil") || fl.equals("water") || fl.equals("milk")
                    || fl.equals("honey") || fl.equals("biomass") || fl.equals("bioethanol")
                    || fl.equals("seedoil") || fl.equals("fishoil") || fl.equals("for.honey")
                    || fl.equals("blood") || fl.equals("slime.blue")
                    || isNonCryogenicRoomTempGasName(fl)) {
                return false;
            }
            if (fl.startsWith("molten.") || fl.contains("plasma") || fl.equals("lava") || fl.equals("steam")
                    || fl.contains("superheated") || fl.equals("pyrotheum")
                    || isCryogenicFluidName(fl)) {
                return true;
            }
            if (temperatureKelvin > 0 && isCryogenicTemperature(temperatureKelvin)) {
                return true;
            }
            // 仅将岩浆级超高温（>= 1300K）无名前缀流体视为潜在烫伤源，绝不用 373K（100℃沸水/温胶水）误拦常规化工流体！
            return temperatureKelvin >= 1300;
        }

        /**
         * 统一判定实时物品栈在 GTNH 2.9.0 中是否构成真实背包烫伤或深冷冻伤威胁（FIX-020 / FIX-031a）：
         * 优先放行非岩浆安全桶类，并在存在 {@code GTUtility.getHeatDamageFromItem} 反射结果时严格以其非零热伤值、
         * {@code HazardousItems.xml} 显式灼烧表及真实深冷流体（排除常温气体）为准；无反射环境（单测）时回退至矿辞、Meta 区间与流体描述符启发式规则。
         */
        public static boolean isLiveStackScaldOrFrostHazard(Float gtHeatDamageReflectResult,
                                                            String registryId,
                                                            int meta,
                                                            String containedFluidName,
                                                            int containedFluidTempKelvin,
                                                            boolean hasHotOreTag,
                                                            String unlocalizedName,
                                                            String displayName) {
            if (isCryogenicFluidName(containedFluidName)
                    || containedFluidTempKelvin > 0 && isCryogenicTemperature(containedFluidTempKelvin)
                    && !isNonCryogenicRoomTempGasName(containedFluidName)) return true;
            if (isSafeNonScaldingBucketRegistry(registryId)
                    && !"lava".equalsIgnoreCase(containedFluidName != null ? containedFluidName.trim() : "")) {
                return false;
            }
            if (gtHeatDamageReflectResult != null) {
                if (gtHeatDamageReflectResult.floatValue() != 0.0f) {
                    return true;
                }
                if (isGtnhHazardousXmlBurnItem(registryId, meta, containedFluidName)) {
                    return true;
                }
                return false;
            }
            if (hasHotOreTag) return true;
            String reg = registryId != null ? registryId.toLowerCase(Locale.ROOT) : "";
            if (reg.contains("gt.metaitem.01") && meta >= 12000 && meta < 13000) return true;
            if (reg.contains("ingothot") || reg.contains("hot_ingot") || reg.contains("hotingot")) return true;
            if (isGtnhHazardousXmlBurnItem(reg, meta, containedFluidName)) return true;
            if (containedFluidName != null && !containedFluidName.isEmpty()
                    && isHazardousFluidDescriptor(containedFluidName, containedFluidTempKelvin)) {
                return true;
            }
            if (unlocalizedName != null) {
                String lu = unlocalizedName.toLowerCase(Locale.ROOT);
                if (lu.contains("ingothot") || lu.contains("hot_ingot") || lu.contains("hotingot")) {
                    return true;
                }
            }
            return isHotDisplayName(displayName);
        }
    }

    /**
     * FIX-020：可无头测试的纯 Java 防烫伤调度决策器，杜绝 {@code StorageFetch <-> [AntiScald]} 乒乓死循环，
     * 同时确保 HV / EV / IV 工业高炉产出的热坎塔尔 / 热钛 / 热钨钢锭零滞留直传真空冷冻机！
     */
    public static final class AntiScaldDispatchPolicy {
        /** 检测到背包内存在无防护烫伤/冻伤危险物品时的处置动作枚举。 */
        public enum Action {
            /** 立即补充装填入正在运行且尚缺该输入的机器工序。 */
            TOP_UP_RUNNING_STAGE,
            /** 立即启动已就绪的下游消费工序（如将热锭送入真空冷冻机）。 */
            LAUNCH_READY_CONSUMER,
            /** 血量安全且该物品正被当前分批取料工序占用时，暂留在背包继续取齐剩余输入，防止取存乒乓死循环。 */
            HOLD_FOR_ACTIVE_STAGE_FETCH,
            /** 血量安全且属于无用危险副产物流体单元时，直接送往附近流体垃圾桶排空回收空单元。 */
            RECYCLE_AT_FLUID_TRASH,
            /** 无可直传去向或血量危急（{@code <= 6.0F}）时，紧急卸入附近安全箱子。 */
            OFFLOAD_TO_SAFE_CHEST
        }

        private AntiScaldDispatchPolicy() {}

        /** 向后兼容的防烫伤调度决策重载（默认不可通过流体垃圾桶排空回收）。 */
        public static Action decideAction(boolean hasRunningTopUpTarget,
                                          boolean hasReadyConsumerStage,
                                          boolean consumerIsMultiblock,
                                          boolean allConsumerInputsInInv,
                                          boolean reservedByActiveStepStage,
                                          boolean emergencyCriticalHealth) {
            return decideAction(hasRunningTopUpTarget, hasReadyConsumerStage, consumerIsMultiblock,
                    allConsumerInputsInInv, reservedByActiveStepStage, false, emergencyCriticalHealth);
        }

        /**
         * 按优先级裁决无防护危险物品的处置去向：运行中补料 -> 就绪下游直传 -> 分批取料暂留 -> 流体垃圾桶排空 -> 安全箱紧急卸载。
         */
        public static Action decideAction(boolean hasRunningTopUpTarget,
                                          boolean hasReadyConsumerStage,
                                          boolean consumerIsMultiblock,
                                          boolean allConsumerInputsInInv,
                                          boolean reservedByActiveStepStage,
                                          boolean canRecycleUnneededFluidAtTrash,
                                          boolean emergencyCriticalHealth) {
            if (hasRunningTopUpTarget) {
                return Action.TOP_UP_RUNNING_STAGE;
            }
            if (hasReadyConsumerStage && (consumerIsMultiblock || allConsumerInputsInInv)) {
                return Action.LAUNCH_READY_CONSUMER;
            }
            if (!emergencyCriticalHealth && (hasReadyConsumerStage || reservedByActiveStepStage)) {
                return Action.HOLD_FOR_ACTIVE_STAGE_FETCH;
            }
            if (!emergencyCriticalHealth && canRecycleUnneededFluidAtTrash) {
                return Action.RECYCLE_AT_FLUID_TRASH;
            }
            return Action.OFFLOAD_TO_SAFE_CHEST;
        }
    }

    private HotItemSafetyHelper() {}

    /** 判断在 GTNH 中无防护携带 {@code stack} 时是否会造成高温烫伤或深冷冻伤伤害。 */
    public static boolean isHotItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase(Locale.ROOT);
        int meta = stack.getItemDamage();
        // FIX-020：非岩浆安全桶类（如匠魂黏性凝胶桶、杂酚油粘土桶等）在 GTNH 中无背包热伤，直接快速放行
        if (ProtectionPolicy.isSafeNonScaldingBucketRegistry(reg)) {
            return isCryogenicStack(stack);
        }
        // 0. 精确调用 GTNH 2.9.0 的 GTUtility.getHeatDamageFromItem(stack)（正数为高温烫伤，负数为深冷冻伤，0 为无 GT 背包热伤！）
        initGtHazmatReflect();
        Float gtDmg = null;
        if (mGetHeatDamageFromItem != null) {
            try {
                Object dmg = mGetHeatDamageFromItem.invoke(null, stack);
                if (dmg instanceof Number) {
                    gtDmg = Float.valueOf(((Number) dmg).floatValue());
                }
            } catch (Throwable ignored) {}
        }
        String containedFluidName = null;
        int containedFluidTemp = 0;
        try {
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs != null && fs.amount > 0 && fs.getFluid() != null) {
                containedFluidName = fs.getFluid().getName();
                containedFluidTemp = fs.getFluid().getTemperature(fs);
            }
        } catch (Throwable ignored) {}

        // 若成功获取 GT5u 原生热伤反射值，直接交由精确规则裁决；否则走矿辞与注册名无头回退路径
        if (gtDmg != null) {
            return ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                    gtDmg, reg, meta, containedFluidName, containedFluidTemp, false, null, null);
        }

        boolean hasHotOreTag = false;
        try {
            int[] oreIds = OreDictionary.getOreIDs(stack);
            for (int id : oreIds) {
                String ore = OreDictionary.getOreName(id);
                if (ore != null && (ore.startsWith("ingotHot") || isThermalCellTag(ore))) {
                    hasHotOreTag = true;
                    break;
                }
            }
        } catch (Throwable ignored) {}

        return ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                null, reg, meta, containedFluidName, containedFluidTemp,
                hasHotOreTag, stack.getItem().getUnlocalizedName(stack), stack.getDisplayName());
    }

    /** 判断 {@code key} 是否代表热锭、熔融/高温流体、高温流体单元或深冷冻伤危险物品。 */
    public static boolean isHotKey(ItemKey key) {
        if (key == null || key.isSmelteryFluid()) return false;
        if (key.isFluid()) {
            return isHotFluidName(key.getFluidName());
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        // FIX-020：豁免无背包热伤的常规流体桶，同时显式拦截 HazardousItems.xml 中的岩浆粘土桶等灼烧物
        if (ProtectionPolicy.isSafeNonScaldingBucketRegistry(reg)) {
            return isCryogenicKey(key);
        }
        if (ProtectionPolicy.isGtnhHazardousXmlBurnItem(reg, key.meta, extractContainedFluidName(key))) {
            return true;
        }
        if (isCryogenicKey(key)) {
            return true;
        }
        for (String tag : key.oreTags) {
            if (tag != null && (tag.startsWith("ingotHot") || isThermalCellTag(tag))) {
                return true;
            }
        }
        // GT5u MetaGenerated_Item_01 中 12000..12999 对应 OrePrefixes.ingotHot 高温热锭区间
        if (reg.contains("gt.metaitem.01") && key.meta >= 12000 && key.meta < 13000) {
            return true;
        }
        if (reg.contains("ingothot") || reg.contains("hot_ingot") || reg.contains("hotingot")) {
            return true;
        }
        if (reg.contains("#fluid=")) {
            int idx = reg.indexOf("#fluid=");
            return isHotFluidName(reg.substring(idx + 7));
        }
        return isHotDisplayName(key.displayName);
    }

    /** 判断 {@code key} 是否特指深冷（{@code <= 220K}）冻伤危险源而非高温危险源。 */
    public static boolean isCryogenicKey(ItemKey key) {
        if (key == null || key.isSmelteryFluid()) return false;
        if (key.isFluid()) {
            return isCryogenicFluidName(key.getFluidName());
        }
        String contained = extractContainedFluidName(key);
        if (contained != null) {
            return isCryogenicFluidName(contained);
        }
        for (String tag : key.oreTags) {
            if (tag != null) {
                String lt = tag.toLowerCase(Locale.ROOT);
                if (lt.contains("liquidnitrogen") || lt.contains("liquidoxygen")
                        || lt.contains("liquidhelium") || lt.contains("liquidair")
                        || lt.contains("liquidargon") || lt.contains("liquidhydrogen")
                        || lt.contains("cryotheum")) {
                    return true;
                }
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        if (ProtectionPolicy.isCryogenicFluidName(reg)) {
            return true;
        }
        return false;
    }

    /** 判断 {@code stack} 是否特指深冷（{@code <= 220K}）冻伤危险物品或容器。 */
    public static boolean isCryogenicStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        initGtHazmatReflect();
        if (mGetHeatDamageFromItem != null) {
            try {
                Object dmg = mGetHeatDamageFromItem.invoke(null, stack);
                if (dmg instanceof Number && ((Number) dmg).floatValue() < 0.0f) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs != null && fs.amount > 0 && fs.getFluid() != null) {
                String fname = fs.getFluid().getName();
                int temp = fs.getFluid().getTemperature(fs);
                // FIX-031a：剔除沸点 <= 220K 但常温装在单元内无冻伤的气体（如氟气、氧气、氮气、氢气）
                if (ProtectionPolicy.isCryogenicFluidName(fname)
                        || (!ProtectionPolicy.isNonCryogenicRoomTempGasName(fname)
                                && temp > 0
                                && ProtectionPolicy.isCryogenicTemperature(temp))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 判断给定的流体注册名是否属于深冷流体（{@code <= 220K}）。 */
    public static boolean isCryogenicFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        if (ProtectionPolicy.isCryogenicFluidName(fluidName)) return true;
        String fl = fluidName.trim().toLowerCase(Locale.ROOT);
        // FIX-031a：常温气体虽在 FluidRegistry 中记录了低温沸点，但不属于深冷冻伤流体
        if (ProtectionPolicy.isNonCryogenicRoomTempGasName(fl)) return false;
        try {
            net.minecraftforge.fluids.Fluid f = net.minecraftforge.fluids.FluidRegistry.getFluid(fl);
            if (f != null && ProtectionPolicy.isCryogenicTemperature(f.getTemperature())) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 判断给定的流体注册名是否属于高温熔融/蒸汽/岩浆或深冷冻伤（<= 220K）流体（排除温热胶水/杂酚油等无害流体）。 */
    public static boolean isHotFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        String fl = fluidName.trim().toLowerCase(Locale.ROOT);
        int temp = 0;
        try {
            net.minecraftforge.fluids.Fluid f = net.minecraftforge.fluids.FluidRegistry.getFluid(fl);
            if (f != null) {
                temp = f.getTemperature();
            }
        } catch (Throwable ignored) {}
        return ProtectionPolicy.isHazardousFluidDescriptor(fl, temp);
    }

    private static boolean isThermalCellTag(String tag) {
        return tag.startsWith("cellMolten") || tag.startsWith("cellPlasma");
    }

    /** GT 固定装量单元可能只带矿辞，没有动态容器的 #fluid 标记。 */
    public static boolean isFluidOrCell(ItemKey key) {
        if (key == null) return false;
        if (key.isFluid() || extractContainedFluidName(key) != null) return true;
        for (String tag : key.oreTags) if (tag != null && isThermalCellTag(tag)) return true;
        return false;
    }

    /** 只拦截实际会伤害当前玩家的装液容器。普通热锭仍按直送冷冻机的规则调度。 */
    public static boolean unsafeCarrier(EntityPlayer player, ItemStack stack) {
        return stack != null && !isPlayerProtectedAgainst(player, stack)
                && (ItemKeyAdapter.getContainedFluid(stack) != null || isFluidOrCell(ItemKeyAdapter.fromStack(stack)));
    }

    public static String carrierWarning(ItemStack stack) {
        return isCryogenicStack(stack)
                ? RtsI18n.zhEnf("%s 会冻伤，请换安全容器或穿好防寒装备", "%s can cause frost damage. Use a safe container or frost protection", stack.getDisplayName())
                : RtsI18n.zhEnf("%s 会烫伤，请换安全容器或穿好隔热装备", "%s can cause heat damage. Use a safe container or heat protection", stack.getDisplayName());
    }

    private static boolean isHotDisplayName(String disp) {
        if (disp == null || disp.isEmpty()) return false;
        String ld = disp.toLowerCase(Locale.ROOT);
        if ((ld.startsWith("hot ") || ld.contains(" hot ")) && ld.contains("ingot")) {
            return true;
        }
        return (disp.startsWith("热") || disp.contains("炽热")) && disp.contains("锭");
    }

    /**
     * 区分危险源类型的玩家防护检查：将深冷（{@code <= 220K}）物品/流体路由至防冻保护检查
     * （确保 {@code Potion.fireResistance} / {@code isImmuneToFire()} 绝不会误判为免疫冻伤！），
     * 并将高温危险源路由至 {@link #isPlayerHeatProtected(EntityPlayer)}。
     */
    public static boolean isPlayerProtectedAgainst(EntityPlayer player, ItemKey key) {
        if (player == null) return false;
        if (key == null || !isHotKey(key)) return true;
        if (isCryogenicKey(key)) {
            return isPlayerFrostProtected(player);
        }
        return isPlayerHeatProtected(player);
    }

    /** 检查精确 {@link ItemStack} 危险类型（深冷 vs 高温）的重载方法。 */
    public static boolean isPlayerProtectedAgainst(EntityPlayer player, ItemStack stack) {
        if (player == null) return false;
        if (stack == null || !isHotItem(stack)) return true;
        if (isCryogenicStack(stack)) {
            return isPlayerFrostProtected(player);
        }
        return isPlayerHeatProtected(player);
    }

    /** 判断 {@code player} 当前是否免疫 GTNH 深冷冻伤伤害。 */
    public static boolean isPlayerFrostProtected(EntityPlayer player) {
        if (player == null) return false;
        boolean creative = player.capabilities != null && player.capabilities.isCreativeMode;
        if (creative) return true;

        initGtHazmatReflect();
        Boolean frostHazmat = null;
        if (mIsWearingFullFrostHazmat != null) {
            try {
                Object res = mIsWearingFullFrostHazmat.invoke(null, player);
                if (res instanceof Boolean) {
                    frostHazmat = (Boolean) res;
                }
            } catch (Throwable ignored) {}
        }
        if (frostHazmat != null) {
            return ProtectionPolicy.isProtectedAgainstHazard(false, true, false, false, frostHazmat, 0);
        }
        int protectedPieces = countFallbackProtectiveArmorPieces(player, enumHazardFrost);
        return ProtectionPolicy.isProtectedAgainstHazard(false, true, false, false, null, protectedPieces);
    }

    /** 判断 {@code player} 当前是否免疫 GTNH 热锭高温烫伤伤害。 */
    public static boolean isPlayerHeatProtected(EntityPlayer player) {
        return protection(player, false).heat();
    }

    public static HazardPolicy navigationProtection(EntityPlayer player) {
        return protection(player, true);
    }

    private static HazardPolicy protection(EntityPlayer player, boolean navigation) {
        if (player == null) return HazardPolicy.UNPROTECTED;
        initGtHazmatReflect();
        boolean electric = navigation && Boolean.TRUE.equals(wearing(player, mElectricHazmat));
        Boolean heat = wearing(player, mIsWearingFullHeatHazmat);
        int pieces = !Boolean.TRUE.equals(heat) || navigation && !electric ? fullHazmatPieces(player) : 0;
        boolean fire = !Boolean.TRUE.equals(heat) && pieces < 4 && fireProtection(player, heat);
        return HazardPolicy.equipped(fire, Boolean.TRUE.equals(heat), electric, pieces);
    }

    private static Boolean wearing(EntityPlayer player, Method method) {
        if (method == null) return null;
        try {
            return (Boolean) method.invoke(null, player);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private static boolean fireProtection(EntityPlayer player, Boolean heatHazmat) {
        if (player == null) return false;
        boolean creative = player.capabilities != null && player.capabilities.isCreativeMode;
        if (creative) return true;
        boolean fireImmune = player.isImmuneToFire();
        boolean fireRes = false;
        try {
            fireRes = player.isPotionActive(Potion.fireResistance);
        } catch (Throwable ignored) {}
        if (fireImmune || fireRes || ArmorFireResistance.DE != null && ArmorFireResistance.DE.protects(player)) {
            return true;
        }

        if (BackpackStorageBridge.hasFireAbility(player) || isWearingHeatProofGlovesInBaubles(player)) return true;
        return heatHazmat == null && countFallbackProtectiveArmorPieces(player, enumHazardHeat) >= 4;
    }

    private static int fullHazmatPieces(EntityPlayer player) {
        if (mFullHazmatPiece == null || player.inventory == null) return 0;
        int pieces = 0;
        try {
            for (ItemStack armor : player.inventory.armorInventory) {
                if (armor == null || !Boolean.TRUE.equals(mFullHazmatPiece.invoke(null, armor))) return 0;
                pieces++;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return 0;
        }
        return pieces;
    }

    private static int countFallbackProtectiveArmorPieces(EntityPlayer player, Object enumHazard) {
        if (player == null || player.inventory == null || player.inventory.armorInventory == null) {
            return 0;
        }
        int protectedPieces = 0;
        for (ItemStack armor : player.inventory.armorInventory) {
            if (armor == null || armor.getItem() == null) continue;
            if (isSingleItemFullHazardProtection(player, armor, enumHazard)) {
                return 4;
            }
            String cls = armor.getItem().getClass().getName();
            String unloc = armor.getUnlocalizedName();
            if (ProtectionPolicy.isArmorPieceFallbackHeatProtective(cls, unloc)) {
                protectedPieces++;
            }
        }
        return protectedPieces;
    }

    private static boolean isWearingHeatProofGlovesInBaubles(EntityPlayer player) {
        if (player == null) return false;
        // 1. Baubles / Baubles Expanded 饰品栏槽位（GTNH 2.9.0 隔热手套 / 绝缘手套 / 戒指）
        if (mBaublesGetBaubles != null) {
            try {
                Object invObj = mBaublesGetBaubles.invoke(null, player);
                if (invObj instanceof net.minecraft.inventory.IInventory) {
                    net.minecraft.inventory.IInventory inv = (net.minecraft.inventory.IInventory) invObj;
                    for (int i = 0; i < inv.getSizeInventory(); i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st == null || st.getItem() == null) continue;
                        if (HazardPolicy.bauble(ItemKeyAdapter.getCachedRegistryId(st.getItem()), st.getItem().getClass().getName())
                                || isSingleItemFullHazardProtection(player, st, enumHazardHeat) || isHeatGloveItem(st)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        // 2. 匠魂（Tinkers' Construct）手套饰品槽（TPlayerStats.armor 槽位 1）
        try {
            Class<?> clsStats = Class.forName("tconstruct.armor.player.TPlayerStats");
            Method mGet = clsStats.getMethod("get", EntityPlayer.class);
            Object stats = mGet.invoke(null, player);
            if (stats != null) {
                java.lang.reflect.Field fArmor = clsStats.getField("armor");
                Object armorInv = fArmor.get(stats);
                if (armorInv instanceof net.minecraft.inventory.IInventory) {
                    net.minecraft.inventory.IInventory inv = (net.minecraft.inventory.IInventory) armorInv;
                    for (int i = 0; i < inv.getSizeInventory(); i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st != null && (isSingleItemFullHazardProtection(player, st, enumHazardHeat) || isHeatGloveItem(st))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isSingleItemFullHazardProtection(EntityPlayer player, ItemStack stack, Object enumHazard) {
        if (stack == null || stack.getItem() == null || enumHazard == null) return false;
        if (mProtectsAgainstHazardFully != null) {
            try {
                Object res = mProtectsAgainstHazardFully.invoke(null, player, stack, enumHazard);
                if (Boolean.TRUE.equals(res)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean isHeatGloveItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase(Locale.ROOT);
        String unloc = stack.getItem().getUnlocalizedName(stack);
        String lu = unloc != null ? unloc.toLowerCase(Locale.ROOT) : "";
        String disp = stack.getDisplayName() != null ? stack.getDisplayName().toLowerCase(Locale.ROOT) : "";
        boolean isGlove = reg.contains("glove") || lu.contains("glove") || disp.contains("glove") || disp.contains("手套");
        if (!isGlove) return false;
        // GTNH 绝缘 / 石棉 / 防化 / 隔热 / 热力 / 橡胶 / 皮革内衬手套
        return reg.contains("heat") || reg.contains("hazmat") || reg.contains("asbestos") || reg.contains("insulat")
                || reg.contains("thermal") || reg.contains("fire") || reg.contains("gtnh") || reg.contains("dreamcraft")
                || lu.contains("heat") || lu.contains("hazmat") || lu.contains("asbestos") || lu.contains("insulat")
                || lu.contains("thermal") || lu.contains("fire")
                || disp.contains("heat") || disp.contains("insulat") || disp.contains("asbestos") || disp.contains("hazmat")
                || disp.contains("防烫") || disp.contains("隔热") || disp.contains("石棉") || disp.contains("耐热") || disp.contains("绝缘");
    }

    /** 返回当前滞留在玩家主背包中的第一个高温危险 ItemKey，若无则返回 null。 */
    public static ItemKey findHotItemInInventory(Minecraft mc) {
        java.util.List<ItemKey> all = findAllHotItemsInInventory(mc);
        return all.isEmpty() ? null : all.get(0);
    }

    // Keep detached NBT (including nested tags), not just a hash or the live stack reference.
    private static final HazardScan<ItemStack> bagScan = new HazardScan<>(ItemStack::copy,
            (old, live) -> old.getItem() == live.getItem() && old.stackSize == live.stackSize
                    && old.getItemDamage() == live.getItemDamage() && ItemStack.areItemStackTagsEqual(old, live),
            stack -> stack.stackSize > 0 && isHotItem(stack));

    static long scannedInventoryRevision() { return bagScan.revision(); }

    /** 扫描时保留槽号。同一种热锭可能同时出现在受保护的快捷栏和可移动的主背包格。 */
    static Map<Integer, ItemKey> unprotectedHotSlots(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return Map.of();
        var inventory = mc.thePlayer.inventory.mainInventory;
        bagScan.scan(inventory);
        Map<Integer, ItemKey> slots = null;
        for (int i = 0, end = ProductionInventory.limit(inventory); i < end; i++) {
            if (!bagScan.hazardous(i)) continue;
            // Armor, Baubles, gloves and potion effects can change even within the same tick.
            var key = unprotectedHotKey(mc.thePlayer, inventory[i]);
            if (key == null) continue;
            if (slots == null) slots = new java.util.LinkedHashMap<>();
            slots.put(i, key);
        }
        return slots == null ? Map.of() : slots;
    }

    static Map<Integer, ItemKey> unprotectedHotSlots(ItemStack[] inventory,
                                                      Function<ItemStack, ItemKey> classify) {
        Map<Integer, ItemKey> slots = new java.util.LinkedHashMap<>();
        for (int i = 0, end = ProductionInventory.limit(inventory); i < end; i++) {
            if (inventory[i] == null || inventory[i].stackSize <= 0) continue;
            ItemKey key = classify.apply(inventory[i]);
            if (key != null) slots.put(i, key);
        }
        return slots;
    }

    /** 扫描和开箱时使用相同的防护判断。isPlayerProtectedAgainst 对无温度伤害的物品也返回 true。 */
    public static ItemKey unprotectedHotKey(EntityPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.stackSize <= 0 || isPlayerProtectedAgainst(player, stack)) return null;
        return ItemKeyAdapter.fromStack(stack);
    }

    public static java.util.List<ItemKey> findAllUnprotectedHotItemsInInventory(Minecraft mc) {
        return new java.util.ArrayList<>(new java.util.LinkedHashSet<>(unprotectedHotSlots(mc).values()));
    }

    /** 返回当前滞留在玩家主背包中的所有不同高温危险 ItemKey 集合。 */
    public static java.util.List<ItemKey> findAllHotItemsInInventory(Minecraft mc) {
        java.util.List<ItemKey> out = new java.util.ArrayList<>();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return out;
        java.util.Set<ItemKey> seen = new java.util.LinkedHashSet<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && isHotItem(st)) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null && seen.add(k)) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    /** 判断给定的规划工序是否为真空冷冻机（Vacuum Freezer）冷却步骤。 */
    public static boolean isVacuumFreezerStage(ProductionPlan.PlannedStage stage) {
        if (stage == null || stage.recipe == null || stage.recipe.machineId == null) return false;
        String mid = stage.recipe.machineId.toLowerCase(Locale.ROOT);
        return mid.contains("vacuumfreezer") || mid.contains("vacuum_freezer");
    }

    /**
     * 从装有流体的单元/桶 {@link ItemKey} 中提取小写流体名
     * （例如 {@code "IC2:itemFluidCell#fluid=molten.tin"} -&gt; {@code "molten.tin"}），不含流体则返回 {@code null}。
     */
    public static String extractContainedFluidName(ItemKey key) {
        if (key == null || key.registryId == null) return null;
        int idx = key.registryId.indexOf("#fluid=");
        if (idx < 0) return null;
        String fn = key.registryId.substring(idx + 7).trim();
        return fn.isEmpty() ? null : fn.toLowerCase(Locale.ROOT);
    }

    /**
     * Bug #94：检查随身携带的高温物品或高温流体单元（如 {@code IC2:itemFluidCell#fluid=molten.tin}）
     * 是否直接满足当前规划工序的输入需求（无论是固体 {@code ingotHot*} 还是流体 {@code fluid:molten.tin}），
     * 防止向组装机 / 流体固化机运送熔融金属时陷入“取出->紧急卸货”的死循环！
     */
    public static boolean hotItemMatchesInput(ItemKey carriedHot, ItemKey stageInput) {
        if (carriedHot == null || stageInput == null) return false;
        if (stageInput.matches(carriedHot) || carriedHot.matches(stageInput)) {
            return true;
        }
        if (stageInput.isFluid()) {
            String carriedFluid = extractContainedFluidName(carriedHot);
            String reqFluid = stageInput.getFluidName();
            return carriedFluid != null && reqFluid != null && carriedFluid.equalsIgnoreCase(reqFluid);
        }
        if (carriedHot.isFluid()) {
            String reqFluid = extractContainedFluidName(stageInput);
            String carriedFluid = carriedHot.getFluidName();
            return carriedFluid != null && reqFluid != null && carriedFluid.equalsIgnoreCase(reqFluid);
        }
        return false;
    }

    /** 判断 {@code stage} 的任意输入是否包含高温危险物品。 */
    public static boolean stageConsumesHotItem(ProductionPlan.PlannedStage stage) {
        if (stage == null) return false;
        for (ItemKey k : stage.consumedInputs.keySet()) {
            if (isHotKey(k)) return true;
        }
        return false;
    }

    /** 判断 {@code stage} 的主产物是否为高温危险物品。 */
    public static boolean stageProducesHotItem(ProductionPlan.PlannedStage stage) {
        return stage != null && stage.recipe != null && isHotKey(stage.recipe.primaryOutput);
    }

    /**
     * Batch Fix #44（零滞留防烫伤）：当玩家缺乏隔热保护，且待取物料清单中同时混有普通物品
     * （如量子之眼、空通用流体单元、工具）与高温物品/熔融流体单元时，
     * 严格推迟所有高温物品的提取，直到全部非高温输入均已拿齐进背包为止！
     * 当两类物品并存时仅返回非高温条目；若玩家有防护或清单全为同类物品则返回原映射表。
     */
    public static java.util.Map<ItemKey, Integer> filterDeferredHotDeficits(
            java.util.Map<ItemKey, Integer> mandatoryDeficits, boolean playerHeatProtected) {
        if (playerHeatProtected || mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
            return mandatoryDeficits;
        }
        java.util.Map<ItemKey, Integer> nonHot = new java.util.LinkedHashMap<>();
        boolean hasHot = false;
        for (java.util.Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (isHotKey(e.getKey())) {
                hasHot = true;
            } else {
                nonHot.put(e.getKey(), e.getValue());
            }
        }
        return (hasHot && !nonHot.isEmpty()) ? nonHot : mandatoryDeficits;
    }

    /** 按物品逐项区分深冷与高温防护状态的重载方法。 */
    public static java.util.Map<ItemKey, Integer> filterDeferredHotDeficits(
            java.util.Map<ItemKey, Integer> mandatoryDeficits, EntityPlayer player) {
        if (mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
            return mandatoryDeficits;
        }
        java.util.Map<ItemKey, Integer> safeNow = new java.util.LinkedHashMap<>();
        boolean hasUnprotectedHazard = false;
        for (java.util.Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (isHotKey(k) && !isPlayerProtectedAgainst(player, k)) {
                hasUnprotectedHazard = true;
            } else {
                safeNow.put(k, e.getValue());
            }
        }
        return (hasUnprotectedHazard && !safeNow.isEmpty()) ? safeNow : mandatoryDeficits;
    }

    /** 判断 {@code map} 中是否包含任何高温物品或高温/深冷流体键。 */
    public static boolean containsAnyHotKey(java.util.Map<ItemKey, Integer> map) {
        if (map == null || map.isEmpty()) return false;
        for (java.util.Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && isHotKey(e.getKey())) {
                return true;
            }
        }
        return false;
    }

    private static void initGtHazmatReflect() {
        if (gtHazmatReflectInit) return;
        gtHazmatReflectInit = true;
        // GTNH 2.9.0 已将完整环境危害防护逻辑迁移至 gregtech.api.hazards.HazardProtection！
        try {
            Class<?> clsHp = Class.forName("gregtech.api.hazards.HazardProtection");
            for (Method m : clsHp.getMethods()) {
                if ("isWearingFullHeatHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullHeatHazmat = m;
                } else if ("isWearingFullFrostHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullFrostHazmat = m;
                } else if (("isWearingFullElectroHazmat".equals(m.getName())
                        || "isWearingFullElectricHazmat".equals(m.getName())) && m.getParameterCount() == 1) {
                    mElectricHazmat = m;
                } else if ("providesFullHazmatProtection".equals(m.getName()) && m.getParameterCount() == 1) {
                    mFullHazmatPiece = m;
                } else if ("protectsAgainstHazardFully".equals(m.getName()) && m.getParameterTypes().length == 3) {
                    mProtectsAgainstHazardFully = m;
                }
            }
            Class<?> clsHaz = Class.forName("gregtech.api.hazards.Hazard");
            Object[] consts = clsHaz.getEnumConstants();
            if (consts != null) {
                for (Object c : consts) {
                    String name = String.valueOf(c);
                    if ("HEAT".equals(name)) {
                        enumHazardHeat = c;
                    } else if ("FROST".equals(name)) {
                        enumHazardFrost = c;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> clsUtil = Class.forName("gregtech.api.util.GTUtility");
            for (Method m : clsUtil.getMethods()) {
                if (mIsWearingFullHeatHazmat == null
                        && "isWearingFullHeatHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullHeatHazmat = m;
                } else if (mIsWearingFullFrostHazmat == null
                        && "isWearingFullFrostHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullFrostHazmat = m;
                } else if ("getHeatDamageFromItem".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mGetHeatDamageFromItem = m;
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> clsBaubles = Class.forName("baubles.api.BaublesApi");
            mBaublesGetBaubles = clsBaubles.getMethod("getBaubles", EntityPlayer.class);
        } catch (Throwable ignored) {}
    }
}
