package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.actions.BlockPlaceAction;
import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import com.rtsforeman.legacy.production.execution.actions.MineBlockAction;
import com.rtsforeman.legacy.production.execution.actions.StorageDepositAction;
import com.rtsforeman.legacy.production.execution.actions.StorageFetchAction;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 针对玩家指定 {@link CropsFarmZone}（「杂交位置我自己定」）的纯客户端生存模式自动农田建造步骤。
 *
 * <p>全程通过合法的自动寻路移动、快捷栏物品切换、仓储提取 / 缺失材料自动合成、
 * 挖掘、放置方块、倒水、由内向外防踩踏锄地、放置作物架（Crop Sticks）以及棋盘格亲本播种自主完成。</p>
 */
public final class CropsFarmBuilderAction implements IExecutionStep {
    private enum Phase {
        PREP_MATERIALS,
        RUNNING_SUB_DEPOSIT,
        RUNNING_SUB_FETCH,
        RUNNING_SUB_CRAFT,
        PICK_NEXT_STEP,
        RUNNING_SUB_STEP,
        INTERACT_WALK,
        INTERACT_ACT,
        INTERACT_VERIFY
    }

    private final CropsFarmZone zone;
    private final List<String> parentSeedCropIds;
    Map<String,Integer> reserved = Collections.emptyMap();
    BlockPos3 needsSeedBackup;

    private boolean reserveSeed(Minecraft mc, String id) {
        int count = CropSeedBank.held(mc,id);
        int others = reserved.getOrDefault(CropsNhPlanner.normalizeId(id),0);
        if (count > Math.max(others,1)) return false;
        List<CropsNhPlanner.CropPlotState> plots = CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,zone);
        if (workArea != null) plots.removeIf(p -> !workArea.parentCropPositions.contains(p.pos));
        return CropBreeding.reserveForCross(count,others,plots,id,parentSeedCropIds);
    }
    private CropsFarmBuilderPlanner.FarmLayout workArea;
    private CropBreeding.StatGoal seedGoal;
    private final Set<String> checkedParentSeed = new HashSet<>();
    private int supplyRetryTicks;

    void advanceSupplyWait() {
        if (waitingForSupply()) supplyRetryTicks--;
    }

    boolean waitingForSupply() {
        return phase == Phase.PREP_MATERIALS && supplyRetryTicks > 0;
    }

    CropsFarmBuilderAction inArea(CropsFarmBuilderPlanner.FarmLayout area, CropBreeding.StatGoal goal) {
        if (area != null && area.zone != zone) throw new IllegalArgumentException("Wrong farm");
        workArea = area;
        seedGoal = goal;
        return this;
    }

    private final String targetOutputCrop;
    private final CropsNhRegistryBridge.CrossSlotSnipePlan crossSlotSnipePlan;
    private Phase phase = Phase.PREP_MATERIALS;

    private StorageDepositAction subDeposit;
    private StorageFetchAction subFetch;
    // 取料失败后先换箱子。只对本轮建田限时避开，不更改玩家的仓库设置。
    private final Map<BlockPos3,Long> retryStorageAt = new HashMap<>();
    private ProductionJob subCraft;
    private IExecutionStep subStep;
    private CropsFarmBuilderPlanner.BuildStep activeStep;

    private final Set<String> unobtainableKeys = new HashSet<>();
    private final Map<String, Integer> stepRetries = new HashMap<>();
    private final Set<String> skippedSteps = new HashSet<>();
    private int prepAttempts;
    private int midBuildPrepRetries;
    private boolean triedDepositThisPrep;
    private int interactWaitTicks;
    private int interactWalkTicks;
    private int raytraceRetries;
    private int verifyTicks;
    private int swapWaitTicks;
    private int swapRetries;
    private boolean sentBucketFallbackUse;
    private String statusText;
    private String failureReason = "";

    public CropsFarmBuilderAction(CropsFarmZone zone, List<String> parentSeedCropIds) {
        this(zone, parentSeedCropIds, null, null);
    }

    public CropsFarmBuilderAction(CropsFarmZone zone, List<String> parentSeedCropIds, String targetOutputCrop) {
        this(zone, parentSeedCropIds, targetOutputCrop, null);
    }

    public CropsFarmBuilderAction(CropsFarmZone zone,
                                  List<String> parentSeedCropIds,
                                  String targetOutputCrop,
                                  CropsNhRegistryBridge.CrossSlotSnipePlan crossSlotSnipePlan) {
        this.zone = zone;
        this.parentSeedCropIds = parentSeedCropIds == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(parentSeedCropIds));
        this.targetOutputCrop = targetOutputCrop != null ? targetOutputCrop.trim() : "";
        this.crossSlotSnipePlan = crossSlotSnipePlan;
        this.statusText = RtsI18n.zhEn("准备自动建田...", "Preparing auto-farm build...");
    }

    public CropsFarmZone getZone() {
        return zone;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (zone == null || !zone.isValid()) {
            failureReason = "Invalid CropsFarmZone";
            return Status.FAILED;
        }

        if (activeStep != null && !safeStep(mc,activeStep)) return Status.FAILED;
        switch (phase) {
            case PREP_MATERIALS:
                return tickPrepMaterials(mc);

            case RUNNING_SUB_DEPOSIT: {
                if (subDeposit == null) {
                    phase = Phase.PREP_MATERIALS;
                    return Status.RUNNING;
                }
                statusText = RtsI18n.zhEn("建田整理背包: ", "Farm build offload: ") + subDeposit.getStatusText();
                Status st = subDeposit.tick(mc);
                if (st == Status.DONE || st == Status.FAILED) {
                    if (st == Status.FAILED) {
                        GtnhRtsMod.LOG.warn("[CropsBuilder] Sub-deposit failed: {}", subDeposit.getFailureReason());
                    }
                    subDeposit = null;
                    phase = Phase.PREP_MATERIALS;
                }
                return Status.RUNNING;
            }

            case RUNNING_SUB_FETCH: {
                if (subFetch == null) {
                    phase = Phase.PREP_MATERIALS;
                    return Status.RUNNING;
                }
                statusText = RtsI18n.zhEn("建田取料: ", "Farm build fetch: ") + subFetch.getStatusText();
                Status st = subFetch.tick(mc);
                if (st == Status.DONE || st == Status.FAILED) {
                    if (st == Status.FAILED) {
                        retryStorageAt.put(subFetch.getChestPos(),mc.theWorld.getTotalWorldTime() + 200);
                        GtnhRtsMod.LOG.warn("[CropsBuilder] Sub-fetch failed: {}", subFetch.getFailureReason());
                    }
                    subFetch = null;
                    phase = Phase.PREP_MATERIALS;
                }
                return Status.RUNNING;
            }

            case RUNNING_SUB_CRAFT: {
                if (subCraft == null) {
                    phase = Phase.PREP_MATERIALS;
                    return Status.RUNNING;
                }
                statusText = RtsI18n.zhEn("建田自动合成: ", "Farm build auto-craft: ") + subCraft.getCurrentStepText();
                subCraft.tick(mc);
                if (subCraft.getState() == ProductionJob.State.COMPLETED) {
                    subCraft = null;
                    phase = Phase.PREP_MATERIALS;
                } else if (subCraft.getState() == ProductionJob.State.FAILED
                        || subCraft.getState() == ProductionJob.State.CANCELED) {
                    GtnhRtsMod.LOG.warn("[CropsBuilder] Sub-craft failed: {}", subCraft.getFailureReason());
                    subCraft = null;
                    phase = Phase.PREP_MATERIALS;
                }
                return Status.RUNNING;
            }

            case PICK_NEXT_STEP:
                return tickPickNextStep(mc);

            case RUNNING_SUB_STEP: {
                if (subStep == null) {
                    phase = Phase.PICK_NEXT_STEP;
                    return Status.RUNNING;
                }
                statusText = RtsI18n.zhEn("建田施工: ", "Building farm: ") + subStep.getStatusText();
                Status st = subStep.tick(mc);
                if (st == Status.DONE) {
                    subStep = null;
                    activeStep = null;
                    phase = Phase.PICK_NEXT_STEP;
                } else if (st == Status.FAILED) {
                    String err = subStep.getFailureReason();
                    subStep.cancel(mc);
                    subStep = null;
                    return handleStepFailure(err);
                }
                return Status.RUNNING;
            }

            case INTERACT_WALK:
                return tickInteractWalk(mc);

            case INTERACT_ACT:
                return tickInteractAct(mc);

            case INTERACT_VERIFY:
                return tickInteractVerify(mc);
        }
        return Status.RUNNING;
    }

    private Status tickPrepMaterials(Minecraft mc) {
        if (supplyRetryTicks > 0) {
            supplyRetryTicks--;
            return Status.RUNNING;
        }
        retryStorageAt.values().removeIf(tick -> tick <= mc.theWorld.getTotalWorldTime());
        if (++prepAttempts > 12) {
            if (workArea != null) return waitForSupply("仓储取料未完成，请检查路径和空格");
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        LiveBlockInspector inspector = new LiveBlockInspector(mc.theWorld);
        int heldDirt = countInPlayerInv(mc, CropsFarmBuilderPlanner.KEY_DIRT);
        int heldWater = countInPlayerInv(mc, CropsFarmBuilderPlanner.KEY_WATER_BUCKET);
        int heldEmptyBuckets = countInPlayerInv(mc, CropsFarmBuilderPlanner.KEY_EMPTY_BUCKET);
        int activeWaterSources = 0;
        for (BlockPos3 wp : inspector.layout(zone).waterPits) {
            if (inspector.isWaterSource(wp.x, wp.y, wp.z)) activeWaterSources++;
        }
        int effectiveWater = heldWater + Math.min(heldEmptyBuckets, activeWaterSources);
        boolean hasHoe = findAnyHoeSlot(mc) >= 0;
        int heldSticks = countCropSticksInInv(mc);
        int heldUnder = zone.underSoilBlock != null ? countInPlayerInv(mc, zone.underSoilBlock) : 0;
        Map<String, Integer> heldSeeds = countHeldSeedsMap(mc);
        Map<ItemKey, Integer> stockSnapForResolve = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        CropsFarmBuilderPlanner.SoilSpec crossSoilOverride =
                crossSlotSnipePlan != null ? crossSlotSnipePlan.crossSoil : null;
        CropsFarmBuilderPlanner.UnderSoilResolver underResolver = buildLiveUnderSoilResolver(mc, stockSnapForResolve);

        Map<ItemKey, Integer> heldExtraSoils = new LinkedHashMap<>();
        CropsFarmBuilderPlanner.SoilResolver liveSoilResolver =
                cid -> CropsNhRegistryBridge.getBestAvailableSoilSpecForCrop(cid, stockSnapForResolve);
        for (String cropId : parentSeedCropIds) {
            CropsFarmBuilderPlanner.SoilSpec sp = liveSoilResolver.resolve(cropId);
            if (!sp.isDirtBased()) {
                heldExtraSoils.put(sp.soilBlock, countInPlayerInv(mc, sp.soilBlock));
            }
        }
        if (crossSoilOverride != null && !crossSoilOverride.isDirtBased()) {
            heldExtraSoils.put(crossSoilOverride.soilBlock, countInPlayerInv(mc, crossSoilOverride.soilBlock));
        } else if (!targetOutputCrop.isEmpty()) {
            CropsFarmBuilderPlanner.SoilSpec sp = liveSoilResolver.resolve(targetOutputCrop);
            if (!sp.isDirtBased()) {
                heldExtraSoils.put(sp.soilBlock, countInPlayerInv(mc, sp.soilBlock));
            }
        }

        Map<ItemKey, Integer> heldUnderBlocks = new LinkedHashMap<>();
        for (String cropId : parentSeedCropIds) {
            ItemKey uk = underResolver.resolveDesiredUnderSoil(cropId, false);
            if (uk != null) heldUnderBlocks.put(uk, countInPlayerInv(mc, uk));
        }
        ItemKey crossUk = underResolver.resolveDesiredUnderSoil(targetOutputCrop, true);
        if (crossUk != null) heldUnderBlocks.put(crossUk, countInPlayerInv(mc, crossUk));

        CropsFarmBuilderPlanner.MaterialRequirements req = CropsFarmBuilderPlanner.computeMissingMaterials(
                zone, inspector, parentSeedCropIds, targetOutputCrop, liveSoilResolver,
                crossSoilOverride, underResolver,
                heldDirt, effectiveWater, hasHoe, heldSticks, heldUnder, heldUnderBlocks, heldExtraSoils, heldSeeds);
        // 背包里已有普通种子时，材料清单没有缺口，但仓库可能有能直接继承高属性的种子袋。
        if (seedGoal != null && !checkedParentSeed.containsAll(parentSeedCropIds)) {
            var stores = new ArrayList<>(StationRegistry.get().getStorageContentsSnapshot().entrySet());
            stores.removeIf(st -> retryStorageAt.containsKey(st.getKey()));
            for (String id : parentSeedCropIds) {
                if (!checkedParentSeed.add(id)) continue;
                int held = findSeedSlotInInv(mc,id);
                if (held < 0 || countEmptySlots(mc) < 3) continue;
                var better = resolveBestAvailableSeedKey(id,stores,seedGoal);
                if (better == null || !better.registryId.contains("#seed=")) continue;
                int rank = seedGoal.score(CropsNhRegistryBridge.readSeedStatsFromStack(ItemKeyAdapter.toStack(better)));
                if (rank <= seedGoal.score(CropsNhRegistryBridge.readSeedStatsFromStack(mc.thePlayer.inventory.mainInventory[held]))) continue;
                for (var source : stores) {
                    int available = source.getValue().getOrDefault(better,0);
                    if (available <= 0) continue;
                    int count = Math.min(available,Collections.frequency(parentSeedCropIds,id));
                    subFetch = new StorageFetchAction(source.getKey(),Collections.singletonMap(better,count));
                    phase = Phase.RUNNING_SUB_FETCH;
                    return Status.RUNNING;
                }
            }
        }
        boolean wantsPickaxe = !hasPickaxeInInv(mc);
        boolean wantsSpade = !hasReinforcedSpadeInInv(mc);
        boolean wantsFertilizer = needsHighTierFertilizer() && countHighPotencyFertilizerInInv(mc) < 4;
        if (req.isEmpty() && !wantsPickaxe && !wantsSpade && !wantsFertilizer) {
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }

        // 按优先级构建需从仓储提取或自动合成的缺失实体物品清单
        StationRegistry.get().scanAroundPlayer();
        Map<BlockPos3, Map<ItemKey, Integer>> storageSnap = StationRegistry.get().getStorageContentsSnapshot();
        List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages = new ArrayList<>(storageSnap.entrySet());
        sortedStorages.removeIf(st -> retryStorageAt.containsKey(st.getKey()));
        BlockPos3 zoneCenter = zone.centerPos();
        sortedStorages.sort((a, b) -> {
            double da = WorldStation.AE2_WIRELESS_POS.equals(a.getKey()) ? 25.0D : a.getKey().distSq(zoneCenter);
            double db = WorldStation.AE2_WIRELESS_POS.equals(b.getKey()) ? 25.0D : b.getKey().distSq(zoneCenter);
            return Double.compare(da, db);
        });

        Map<ItemKey, Integer> missing = new LinkedHashMap<>();
        if (req.dirtNeeded > 0) missing.put(CropsFarmBuilderPlanner.KEY_DIRT, req.dirtNeeded);
        if (req.waterBucketsNeeded > 0) missing.put(CropsFarmBuilderPlanner.KEY_WATER_BUCKET, req.waterBucketsNeeded);
        if (req.needsHoe) {
            ItemKey existingHoe = findNearestToolInStorage(sortedStorages, "_hoe", ":hoe");
            missing.put(existingHoe != null ? existingHoe : CropsFarmBuilderPlanner.KEY_FALLBACK_HOE, 1);
        }
        // 速度加成：若玩家背包中没有可用的非原版镐/电钻（GTNH 通过 IguanaTweaks 禁用了原版镐！），
        // 则尝试从附近容器顺手拿取一把匠魂镐或格雷电钻（若有）。
        if (wantsPickaxe) {
            ItemKey existingPick = findNearestModdedPickaxe(sortedStorages);
            if (existingPick != null) missing.put(existingPick, 1);
        }
        if (wantsSpade) {
            boolean hasAnySpade = hasSpadeInInv(mc);
            ItemKey existingSpade = findNearestSpadeInStorage(sortedStorages, hasAnySpade);
            if (existingSpade != null) {
                missing.put(existingSpade, 1);
            } else if (!hasAnySpade) {
                // 当背包与仓储中既没有强化园艺铲（Reinforced Spade）也没有普通园艺铲时的自动合成回退：
                // 优先尝试自动合成强化园艺铲，若不可行再平滑回退到合成普通石质园艺铲！
                missing.put(ItemKey.of("cropsnh:reinforcedSpade", 0, "Reinforced Spade"), 1);
                missing.put(ItemKey.of("cropsnh:spade", 0, "Spade"), 1);
            }
        }
        if (wantsFertilizer) {
            ItemKey fertKey = findNearestFertilizerInStorage(sortedStorages);
            if (fertKey != null) {
                missing.put(fertKey, 16);
            }
        }
        if (req.cropSticksNeeded > 0) {
            ItemKey stickKey = resolveLiveCropStickKey();
            missing.put(stickKey, req.cropSticksNeeded);
        }
        if (req.underSoilNeeded > 0 && req.underSoilKey != null) {
            missing.put(req.underSoilKey, req.underSoilNeeded);
        }
        for (Map.Entry<ItemKey, Integer> us : req.underSoilBlocksNeeded.entrySet()) {
            if (us.getKey() != null && us.getValue() > 0) {
                missing.merge(us.getKey(), us.getValue(), Integer::sum);
            }
        }
        for (Map.Entry<ItemKey, Integer> es : req.extraSoilBlocksNeeded.entrySet()) {
            if (es.getKey() != null && es.getValue() > 0) {
                missing.merge(es.getKey(), es.getValue(), Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> se : req.parentSeedsNeeded.entrySet()) {
            ItemKey sk = resolveBestAvailableSeedKey(se.getKey(), sortedStorages, seedGoal);
            if (sk != null) missing.put(sk, se.getValue());
        }

        // 剔除已证实无法获取的物品，避免陷入死循环重试
        // 首轮不能合成的物品仍可由玩家放入仓库，重试时只检查实物，避免每轮重跑合成搜索。
        missing.entrySet().removeIf(e -> unobtainableKeys.contains(e.getKey().canonicalKey())
                && sortedStorages.stream().noneMatch(st -> countMatchingInMap(st.getValue(),e.getKey())>0));
        if (missing.isEmpty()) {
            if (workArea != null) return checkBeforeDigging(mc,req);
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }

        // 0. 若提取农田物资前玩家背包空闲格不足 4 格，则自动先将多余的非农田杂物存入仓储！
        if (!triedDepositThisPrep && countEmptySlots(mc) < 4) {
            BlockPos3 depositTarget = findBestDepositTarget(mc, sortedStorages);
            if (depositTarget != null) {
                triedDepositThisPrep = true;
                Set<ItemKey> keep = buildFarmKeepSet(mc, sortedStorages);
                subDeposit = new StorageDepositAction(depositTarget, keep, 6);
                phase = Phase.RUNNING_SUB_DEPOSIT;
                GtnhRtsMod.LOG.info("[CropsBuilder] Freeing backpack space (<4 empty slots) into @{}", depositTarget);
                return Status.RUNNING;
            }
        }

        // 1. 尝试从已知公共容器 / 抽屉 / AE2 中提取物资 —— 优先前往距离农田区域最近的容器！
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> stEntry : sortedStorages) {
            Map<ItemKey, Integer> canTake = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> need : missing.entrySet()) {
                int avail = countMatchingInMap(stEntry.getValue(), need.getKey());
                if (avail > 0) {
                    canTake.put(need.getKey(), Math.min(avail, need.getValue()));
                }
            }
            if (!canTake.isEmpty()) {
                subFetch = new StorageFetchAction(stEntry.getKey(), canTake);
                phase = Phase.RUNNING_SUB_FETCH;
                GtnhRtsMod.LOG.info("[CropsBuilder] Auto-fetching farm supplies {} from @{}", canTake, stEntry.getKey());
                return Status.RUNNING;
            }
        }

        // 物资在暂时无法到达的箱子里时，避免不断寻路或重复合成同一件物品。
        for (BlockPos3 pos : retryStorageAt.keySet()) {
            var items = storageSnap.get(pos);
            if (items == null) continue;
            for (ItemKey key : missing.keySet()) {
                if (countMatchingInMap(items,key) > 0)
                    return waitForSupply("取不到 " + key.displayName + " @" + pos + "，请检查通路或放进背包");
            }
        }

        // 2. 尝试自动合成第一个可合成的缺失物品（如作物架、石锄、水桶）
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        List<WorldStation> stations = StationRegistry.get().getStations();
        for (Map.Entry<ItemKey, Integer> need : missing.entrySet()) {
            ProductionPlan plan = ProductionPlanner.plan(
                    need.getKey(), need.getValue(), true, stock, stations, InGameRecipeSource.get());
            if (plan != null && plan.success && !plan.stages.isEmpty()) {
                subCraft = new ProductionJob(plan);
                phase = Phase.RUNNING_SUB_CRAFT;
                GtnhRtsMod.LOG.info("[CropsBuilder] Auto-crafting missing farm supply {} x{}",
                        need.getKey().displayName, need.getValue());
                return Status.RUNNING;
            }
            unobtainableKeys.add(need.getKey().canonicalKey());
        }

        // 回填所需的材料备齐后才开挖，避免缺料时留下坑洞。
        return checkBeforeDigging(mc,req);
    }

    private Status waitForSupply(String reason) {
        statusText = "等待补料 · " + reason;
        supplyRetryTicks = 80;
        prepAttempts = 0;
        return Status.RUNNING;
    }

    /** 先把本轮改土和回填的材料备齐。缺第二份同种亲本时允许由田间扩种补齐。 */
    private Status checkBeforeDigging(Minecraft mc, CropsFarmBuilderPlanner.MaterialRequirements req) {
        if (workArea != null) {
            if (!req.underSoilBlocksNeeded.isEmpty()) {
                var block = req.underSoilBlocksNeeded.entrySet().iterator().next();
                return waitForSupply("Y-2 " + block.getKey().displayName + " ×" + block.getValue());
            }
            if (req.underSoilNeeded > 0) return waitForSupply("Y-2 " + req.underSoilKey.displayName + " ×" + req.underSoilNeeded);
            if (!req.extraSoilBlocksNeeded.isEmpty()) {
                var block = req.extraSoilBlocksNeeded.entrySet().iterator().next();
                return waitForSupply("Y-1 " + block.getKey().displayName + " ×" + block.getValue());
            }
            if (req.dirtNeeded > 0) return waitForSupply("泥土 ×" + req.dirtNeeded);
            if (req.needsHoe) return waitForSupply("锄头");
            if (req.waterBucketsNeeded > 0) return waitForSupply("水桶 ×" + req.waterBucketsNeeded);
            if (req.cropSticksNeeded > 0) return waitForSupply("作物架 ×" + req.cropSticksNeeded);
            if (!hasSpadeInInv(mc)) return waitForSupply("园艺铲");
        }
        phase = Phase.PICK_NEXT_STEP;
        return Status.RUNNING;
    }

    private Status tickPickNextStep(Minecraft mc) {
        LiveBlockInspector inspector = new LiveBlockInspector(mc.theWorld);
        Map<ItemKey, Integer> stockSnap = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        CropsFarmBuilderPlanner.SoilSpec crossSoilOverride =
                crossSlotSnipePlan != null ? crossSlotSnipePlan.crossSoil : null;
        CropsFarmBuilderPlanner.UnderSoilResolver underResolver = buildLiveUnderSoilResolver(mc, stockSnap);
        List<CropsFarmBuilderPlanner.BuildStep> steps = CropsFarmBuilderPlanner.planBuildSteps(
                zone, inspector, parentSeedCropIds, targetOutputCrop,
                cid -> CropsNhRegistryBridge.getBestAvailableSoilSpecForCrop(cid, stockSnap),
                crossSoilOverride, underResolver);

        CropsFarmBuilderPlanner.BuildStep next = null;
        for (CropsFarmBuilderPlanner.BuildStep cand : steps) {
            String key = stepId(cand);
            if (skippedSteps.contains(key)) continue;
            // 若对应亲本种子已耗尽（剩余 0 个），则跳过该格播种（仍完成其余所有步骤并干净移交控制权！）
            if (cand.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED
                    && (findSeedSlotInInv(mc, cand.seedCropHint) < 0
                        || reserveSeed(mc,cand.seedCropHint))) {
                skippedSteps.add(key);
                continue;
            }
            next = cand;
            break;
        }

        if (next == null) {
            NavigationEngine.get().cancel();
            statusText = RtsI18n.zhEn("建田完成: ", "Farm build complete: ") + zone.name;
            GtnhRtsMod.LOG.info("[CropsBuilder] Completed auto-farm construction in zone {}", zone);
            return Status.DONE;
        }

        needsSeedBackup = null;
        if (!safeStep(mc,next)) {
            if (needsSeedBackup != null) return Status.RUNNING;
            return Status.FAILED;
        }
        activeStep = next;
        statusText = RtsI18n.zhEn("建田: ", "Farm build: ") + next;
        switch (next.type) {
            case CLEAR_OBSTRUCTION:
            case DIG_UNDER_SOIL:
            case DIG_WATER_PIT:
            case DIG_NON_DIRT_SOIL: {
                // 绝不跳进已挖开的土壤坑/水坑/底块深坑去捡泥土掉落物（防止掉进 2 格深坑卡死！）
                subStep = new MineBlockAction(next.pos, false);
                phase = Phase.RUNNING_SUB_STEP;
                return Status.RUNNING;
            }
            case CAP_WATER_PIT: {
                // 零漫水改造：优先用空桶舀走水源（回收至水桶供阶段 4 复用！）；
                // 若手头没有空桶，则用泥土封堵水源格，确保阶段 2/3 开挖底块时绝不发生漫水淹田！
                if (findItemKeySlot(mc, CropsFarmBuilderPlanner.KEY_EMPTY_BUCKET) >= 0) {
                    interactWalkTicks = 0;
                    raytraceRetries = 0;
                    swapWaitTicks = 0;
                    swapRetries = 0;
                    sentBucketFallbackUse = false;
                    BlockPos3 vantage = findAntiTrampleVantage(mc, next);
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (canInteractFrom(mc, feet, next)) {
                        NavigationEngine.get().cancel();
                        phase = Phase.INTERACT_ACT;
                    } else if (vantage != null) {
                        NavigationEngine.get().setGoalAndPath(Goals.block(vantage), false, false);
                        phase = Phase.INTERACT_WALK;
                    } else {
                        NavigationEngine.get().setGoalAndPath(Goals.near(next.pos.x, zone.y, next.pos.z, 2), false, false);
                        phase = Phase.INTERACT_WALK;
                    }
                    return Status.RUNNING;
                }
                ItemKey placeKey = CropsFarmBuilderPlanner.KEY_DIRT;
                ItemStack proto = ItemKeyAdapter.toStack(placeKey);
                if (countInPlayerInv(mc, placeKey) <= 0) {
                    if (midBuildPrepRetries < 2) {
                        midBuildPrepRetries++;
                        prepAttempts = 0;
                        triedDepositThisPrep = false;
                        activeStep = null;
                        phase = Phase.PREP_MATERIALS;
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.zhEn("缺少封水用泥土: ", "Missing dirt to cap water pit: ") + placeKey.displayName;
                    return Status.FAILED;
                }
                GhostProjection gp = new GhostProjection(next.pos, placeKey, proto, ForgeDirection.UNKNOWN, "CropsFarm");
                subStep = new BlockPlaceAction(gp);
                phase = Phase.RUNNING_SUB_STEP;
                return Status.RUNNING;
            }
            case PLACE_WATER_FLOOR:
            case PLACE_DIRT:
            case PLACE_UNDER_SOIL: {
                ItemKey placeKey = next.blockOrItem != null ? next.blockOrItem : CropsFarmBuilderPlanner.KEY_DIRT;
                ItemStack proto = ItemKeyAdapter.toStack(placeKey);
                if (countInPlayerInv(mc, placeKey) <= 0) {
                    if (midBuildPrepRetries < 2) {
                        midBuildPrepRetries++;
                        prepAttempts = 0;
                        triedDepositThisPrep = false;
                        activeStep = null;
                        phase = Phase.PREP_MATERIALS;
                        GtnhRtsMod.LOG.info("[CropsBuilder] Mid-build supply low ({}), re-entering PREP_MATERIALS (retry {}/2)",
                                placeKey.displayName, midBuildPrepRetries);
                        return Status.RUNNING;
                    }
                    failureReason = RtsI18n.zhEn("缺少建田方块: ", "Missing farm block: ") + placeKey.displayName;
                    return Status.FAILED;
                }
                GhostProjection gp = new GhostProjection(next.pos, placeKey, proto, ForgeDirection.UNKNOWN, "CropsFarm");
                subStep = new BlockPlaceAction(gp);
                phase = Phase.RUNNING_SUB_STEP;
                return Status.RUNNING;
            }
            case POUR_WATER:
            case HOE_SOIL:
            case PLACE_CROP_STICKS:
            case PLANT_PARENT_SEED: {
                interactWalkTicks = 0;
                raytraceRetries = 0;
                swapWaitTicks = 0;
                swapRetries = 0;
                sentBucketFallbackUse = false;
                BlockPos3 vantage = findAntiTrampleVantage(mc, next);
                BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (canInteractFrom(mc, feet, next)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.INTERACT_ACT;
                } else if (vantage != null) {
                    NavigationEngine.get().setGoalAndPath(Goals.block(vantage), false, false);
                    phase = Phase.INTERACT_WALK;
                } else {
                    NavigationEngine.get().setGoalAndPath(Goals.near(next.pos.x, zone.y, next.pos.z, 2), false, false);
                    phase = Phase.INTERACT_WALK;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private Status tickInteractWalk(Minecraft mc) {
        if (activeStep == null) {
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (canInteractFrom(mc, feet, activeStep)) {
            NavigationEngine.get().cancel();
            phase = Phase.INTERACT_ACT;
            return Status.RUNNING;
        }
        NavigationEngine.State st = NavigationEngine.get().getState();
        // 当紧邻 POUR_WATER / CAP_WATER_PIT 目标格时，潜行微步走到坑沿安全边缘，使向下射线越过坑口边沿！
        if ((activeStep.type == CropsFarmBuilderPlanner.StepType.POUR_WATER
                || activeStep.type == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT)
                && Math.abs(feet.x - activeStep.pos.x) + Math.abs(feet.z - activeStep.pos.z) == 1
                && feet.y == zone.y
                && (st == NavigationEngine.State.ARRIVED || st == NavigationEngine.State.IDLE)
                && interactWalkTicks < 40) {
            interactWalkTicks++;
            double dx = (activeStep.pos.x + 0.5D) - mc.thePlayer.posX;
            double dz = (activeStep.pos.z + 0.5D) - mc.thePlayer.posZ;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            InputOverrideHandler in = NavigationEngine.get().input();
            in.clearAllKeys();
            in.setLookTarget(new Rotation(yaw, 60.0F), false);
            in.setInput(InputOverrideHandler.Input.SNEAK, true);
            in.setInput(InputOverrideHandler.Input.MOVE_FORWARD, true);
            return Status.RUNNING;
        }
        if (++interactWalkTicks > 160 || st == NavigationEngine.State.ARRIVED || st == NavigationEngine.State.FAILED
                || st == NavigationEngine.State.IDLE) {
            NavigationEngine.get().cancel();
            if (canInteractFrom(mc, feet, activeStep) || isWithinReachDist(mc, activeStep.pos)) {
                phase = Phase.INTERACT_ACT;
                return Status.RUNNING;
            }
            return handleStepFailure("Cannot reach " + activeStep);
        }
        return Status.RUNNING;
    }

    private boolean safeStep(Minecraft mc, CropsFarmBuilderPlanner.BuildStep step) {
        BlockPos3 p = step.pos;
        if ((workArea != null && !workArea.farmlandSoilPositions.contains(new BlockPos3(p.x,zone.soilY(),p.z))
                && !workArea.waterPits.contains(new BlockPos3(p.x,zone.soilY(),p.z)))
                || !CropBreeding.inBounds(zone,p) || PassiveBlacklistStore.get().isBlacklisted(p)
                || new LiveBlockInspector(mc.theWorld).isProtectedContainer(p.x,p.y,p.z)) {
            failureReason = "建田位置越界或受保护 " + p;
            return false;
        }
        if (p.y <= zone.y && step.type != CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED
                && step.type != CropsFarmBuilderPlanner.StepType.PLACE_CROP_STICKS) {
            BlockPos3 cp = new BlockPos3(p.x,zone.y,p.z);
            if (PassiveBlacklistStore.get().isBlacklisted(cp)) {
                failureReason = "不能改动受保护作物的下层 " + cp;
                return false;
            }
            TileEntity te = mc.theWorld.getTileEntity(cp.x,cp.y,cp.z);
            if (CropsNhAutoController.isCropStickTile(te) && CropsNhAutoController.tileHasPlantedCrop(te)) {
                CropsNhPlanner.CropPlotState plant = CropsNhRegistryBridge.readPlotState(cp,te);
                if (plant == null || CropSeedBank.lastPlant(mc,CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,zone),plant)) {
                    if (plant != null && activeStep == null) needsSeedBackup = cp;
                    failureReason = "改造前请先留种 " + cp + (plant == null ? "" : " " + plant.cropId);
                    return false;
                }
            }
        }
        return true;
    }

    private Status tickInteractAct(Minecraft mc) {
        if (activeStep == null) {
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (swapWaitTicks > 0) {
            swapWaitTicks--;
            return Status.RUNNING;
        }

        // 路上可能被其他玩家抢先种下、拔掉或叠成双层，重新排步，不在已占用的架上点种子。
        if (activeStep.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED) {
            BlockPos3 p = activeStep.pos;
            var plot = CropsNhRegistryBridge.readPlotState(p,mc.theWorld.getTileEntity(p.x,p.y,p.z));
            if (plot == null || !plot.isEmpty() || plot.weed || plot.crossCrop) {
                if (plot != null && plot.isEmpty() && (plot.weed || plot.crossCrop)) skippedSteps.add(stepId(activeStep));
                activeStep = null;
                phase = Phase.PICK_NEXT_STEP;
                return Status.RUNNING;
            }
            if (mc.thePlayer.isSneaking()) {
                statusText = "等待松开潜行后播种";
                return Status.RUNNING;
            }
        }
        if (workArea != null && activeStep.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED) {
            String id = activeStep.seedCropHint;
            BlockPos3 pos = activeStep.pos;
            String light = CropBed.lightProblem(mc.theWorld,pos,id);
            if (!light.isEmpty() || !CropBed.layersReady(mc.theWorld,pos,id,List.of())) {
                activeStep = null;
                phase = Phase.PREP_MATERIALS;
                statusText = light.isEmpty() ? "播种前土壤或关键方块已变化，重新核对 " + pos : light;
                supplyRetryTicks = 40;
                prepAttempts = 0;
                return Status.RUNNING;
            }
        }

        int slot = findToolOrItemSlotForStep(mc, activeStep);
        if (slot < 0) {
            if (activeStep.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED) {
                skippedSteps.add(stepId(activeStep));
                activeStep = null;
                phase = Phase.PICK_NEXT_STEP;
                return Status.RUNNING;
            }
            failureReason = RtsI18n.zhEn("建田缺少物品/工具执行 ", "Missing item/tool for farm step ") + activeStep;
            return Status.FAILED;
        }
        if (slot >= 9) {
            if (++swapRetries > 6) {
                return handleStepFailure("Hotbar swap failed for " + activeStep);
            }
            int hotbarTarget = (activeStep.type == CropsFarmBuilderPlanner.StepType.PLACE_CROP_STICKS) ? 7 : 8;
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hotbarTarget, swapRetries >= 2);
            swapWaitTicks = 3;
            return Status.RUNNING;
        }

        swapRetries = 0;
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        ItemStack held = mc.thePlayer.inventory.getCurrentItem();
        if (held == null) {
            swapWaitTicks = 2;
            return Status.RUNNING;
        }

        BlockPos3 clickPos;
        int side = 1; // 顶面（UP）
        double hx, hy, hz;
        switch (activeStep.type) {
            case CAP_WATER_PIT:
                clickPos = activeStep.pos;
                hx = clickPos.x + 0.5D;
                hy = clickPos.y + 0.80D;
                hz = clickPos.z + 0.5D;
                break;
            case POUR_WATER:
                // 点击已挖开水坑正下方实心底板方块的顶面！
                clickPos = new BlockPos3(activeStep.pos.x, activeStep.pos.y - 1, activeStep.pos.z);
                hx = clickPos.x + 0.5D;
                hy = clickPos.y + 1.0D;
                hz = clickPos.z + 0.5D;
                break;
            case HOE_SOIL:
                clickPos = activeStep.pos;
                hx = clickPos.x + 0.5D;
                hy = clickPos.y + 1.0D;
                hz = clickPos.z + 0.5D;
                break;
            case PLACE_CROP_STICKS:
                // 右键点击 cropY 正下方耕地/土壤方块的顶面
                clickPos = new BlockPos3(activeStep.pos.x, activeStep.pos.y - 1, activeStep.pos.z);
                hx = clickPos.x + 0.5D;
                hy = clickPos.y + 0.94D;
                hz = clickPos.z + 0.5D;
                break;
            case PLANT_PARENT_SEED:
                // 直接右键点击位于 (x, cropY, z) 的作物架 TileEntity
                clickPos = activeStep.pos;
                hx = clickPos.x + 0.5D;
                hy = clickPos.y + 0.35D;
                hz = clickPos.z + 0.5D;
                break;
            default:
                phase = Phase.PICK_NEXT_STEP;
                return Status.RUNNING;
        }

        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        if (activeStep.type == CropsFarmBuilderPlanner.StepType.POUR_WATER) {
            // 依次检测水坑四壁内侧面与坑底顶面：只要命中面法线相邻格（hit + sideNormal）恰好等于 activeStep.pos，
            // 即可将水源精准倒在 1x1 水坑内部，零风险避免漫水淹没 y=zone.y 作物层！
            BlockPos3 wp = activeStep.pos;
            double[][] candidates = {
                    {wp.x + 1.25D, wp.y + 0.50D, wp.z + 0.50D}, // 东侧内壁（EAST）
                    {wp.x - 0.25D, wp.y + 0.50D, wp.z + 0.50D}, // 西侧内壁（WEST）
                    {wp.x + 0.50D, wp.y + 0.50D, wp.z + 1.25D}, // 南侧内壁（SOUTH）
                    {wp.x + 0.50D, wp.y + 0.50D, wp.z - 0.25D}, // 北侧内壁（NORTH）
                    {wp.x + 0.50D, wp.y - 0.10D, wp.z + 0.50D}  // 水坑底板顶面
            };
            net.minecraft.util.MovingObjectPosition validMop = null;
            for (double[] cand : candidates) {
                net.minecraft.util.MovingObjectPosition mop = mc.theWorld.rayTraceBlocks(
                        Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord),
                        Vec3.createVectorHelper(cand[0], cand[1], cand[2]), false);
                if (mop != null && mop.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK) {
                    ForgeDirection fd = ForgeDirection.getOrientation(mop.sideHit);
                    int placeX = mop.blockX + fd.offsetX;
                    int placeY = mop.blockY + fd.offsetY;
                    int placeZ = mop.blockZ + fd.offsetZ;
                    if (placeX == wp.x && placeY == wp.y && placeZ == wp.z) {
                        validMop = mop;
                        break;
                    }
                }
            }
            if (validMop == null) {
                if (++raytraceRetries <= 2) {
                    BlockPos3 vantage = findAntiTrampleVantage(mc, activeStep);
                    if (vantage != null) {
                        NavigationEngine.get().setGoalAndPath(Goals.block(vantage), false, false);
                        interactWalkTicks = 0;
                        phase = Phase.INTERACT_WALK;
                        return Status.RUNNING;
                    }
                }
                return handleStepFailure("No unobstructed inner wall or floor raytrace into water pit @" + wp);
            }
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                    validMop.hitVec.xCoord, validMop.hitVec.yCoord, validMop.hitVec.zCoord);
            NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
            InputOverrideHandler.sendUseItemFacing(mc, held, rot);
            sentBucketFallbackUse = true;
            mc.thePlayer.swingItem();
            verifyTicks = 0;
            interactWaitTicks = 0;
            phase = Phase.INTERACT_VERIFY;
            return Status.RUNNING;
        }

        if (activeStep.type == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT) {
            // 手持空桶直接瞄准水源表面（useLiquids=true），干净地将水舀起！
            BlockPos3 wp = activeStep.pos;
            net.minecraft.util.MovingObjectPosition mop = mc.theWorld.rayTraceBlocks(
                    Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord),
                    Vec3.createVectorHelper(wp.x + 0.5D, wp.y + 0.80D, wp.z + 0.5D), true);
            if (mop == null || mop.typeOfHit != net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK
                    || mop.blockX != wp.x || mop.blockY != wp.y || mop.blockZ != wp.z) {
                if (++raytraceRetries <= 2) {
                    BlockPos3 vantage = findAntiTrampleVantage(mc, activeStep);
                    if (vantage != null) {
                        NavigationEngine.get().setGoalAndPath(Goals.block(vantage), false, false);
                        interactWalkTicks = 0;
                        phase = Phase.INTERACT_WALK;
                        return Status.RUNNING;
                    }
                }
                return handleStepFailure("No unobstructed liquid raytrace to water pit @" + wp);
            }
            Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                    mop.hitVec.xCoord, mop.hitVec.yCoord, mop.hitVec.zCoord);
            NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
            InputOverrideHandler.sendUseItemFacing(mc, held, rot);
            mc.thePlayer.swingItem();
            verifyTicks = 0;
            interactWaitTicks = 0;
            phase = Phase.INTERACT_VERIFY;
            return Status.RUNNING;
        }

        Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord, hx, hy, hz);
        NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }

        Vec3 hitVec = Vec3.createVectorHelper(hx, hy, hz);
        mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, held,
                clickPos.x, clickPos.y, clickPos.z, side, hitVec);
        mc.thePlayer.swingItem();

        verifyTicks = 0;
        interactWaitTicks = 0;
        phase = Phase.INTERACT_VERIFY;
        return Status.RUNNING;
    }

    private Status tickInteractVerify(Minecraft mc) {
        if (activeStep == null) {
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        LiveBlockInspector inspector = new LiveBlockInspector(mc.theWorld);
        if (isStepSatisfied(inspector, activeStep)) {
            GtnhRtsMod.LOG.info("[CropsBuilder] Completed step {}", activeStep);
            activeStep = null;
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        int wait = activeStep.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED ? 40 : 10;
        if (++verifyTicks >= wait) {
            return handleStepFailure("Verification failed for " + activeStep);
        }
        return Status.RUNNING;
    }

    private boolean isStepSatisfied(LiveBlockInspector insp, CropsFarmBuilderPlanner.BuildStep step) {
        BlockPos3 p = step.pos;
        switch (step.type) {
            case CAP_WATER_PIT:
                return !insp.isWaterSource(p.x, p.y, p.z);
            case POUR_WATER:
                return insp.isWaterSource(p.x, p.y, p.z);
            case HOE_SOIL:
                return insp.isFarmland(p.x, p.y, p.z);
            case PLACE_CROP_STICKS:
                return insp.isCropStick(p.x, p.y, p.z);
            case PLANT_PARENT_SEED:
                var plot = CropsNhRegistryBridge.readPlotState(p,insp.world.getTileEntity(p.x,p.y,p.z));
                return plot != null && !plot.weed && CropsNhPlanner.cropIdMatches(plot.cropId,step.seedCropHint);
            default:
                return true;
        }
    }

    private Status handleStepFailure(String err) {
        if (activeStep == null) {
            phase = Phase.PICK_NEXT_STEP;
            return Status.RUNNING;
        }
        String id = stepId(activeStep);
        int tries = stepRetries.getOrDefault(id, 0) + 1;
        stepRetries.put(id, tries);
        GtnhRtsMod.LOG.warn("[CropsBuilder] Step {} failed attempt {}/3: {}", activeStep, tries, err);
        if (tries >= 3) {
            if (activeStep.type == CropsFarmBuilderPlanner.StepType.PLANT_PARENT_SEED) {
                skippedSteps.add(id);
                activeStep = null;
                phase = Phase.PICK_NEXT_STEP;
                return Status.RUNNING;
            }
            failureReason = RtsI18n.zhEn("建田步骤失败 (", "Farm build step failed (") + activeStep + "): " + err;
            return Status.FAILED;
        }
        activeStep = null;
        phase = Phase.PICK_NEXT_STEP;
        return Status.RUNNING;
    }

    /** 在原版触及距离内挑选最近的安全实心站位格（优先选择耕地外围的非耕地边框方块！）。 */
    private BlockPos3 findAntiTrampleVantage(Minecraft mc, CropsFarmBuilderPlanner.BuildStep step) {
        World w = mc.theWorld;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        BlockPos3 target = step.pos;

        // POUR_WATER / CAP_WATER_PIT 几何约束：玩家视线必须位于水坑正交四邻格上（水平距离 d = 1.0 < 1.31），
        // 这样向下射线才能越过 1 格深坑沿，直接命中坑底或水面！
        if (step.type == CropsFarmBuilderPlanner.StepType.POUR_WATER
                || step.type == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT) {
            int[][] cardinals = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            BlockPos3 bestCard = null;
            double bestDist = Double.MAX_VALUE;
            for (int[] d : cardinals) {
                int x = target.x + d[0];
                int z = target.z + d[1];
                int y = zone.y;
                Block below = w.getBlock(x, y - 1, z);
                if (below == null || !below.getMaterial().blocksMovement() || below.getMaterial() == Material.water) {
                    continue;
                }
                Block atFeet = w.getBlock(x, y, z);
                Block atHead = w.getBlock(x, y + 1, z);
                if (atFeet != null && atFeet.getMaterial().blocksMovement()) continue;
                if (atHead != null && atHead.getMaterial().blocksMovement()) continue;
                double dist = feet.distSq(new BlockPos3(x, y, z));
                if (dist < bestDist) {
                    bestDist = dist;
                    bestCard = new BlockPos3(x, y, z);
                }
            }
            if (bestCard != null) return bestCard;
        }

        BlockPos3 best = null;
        double bestScore = Double.MAX_VALUE;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                int x = target.x + dx;
                int z = target.z + dz;
                int y = zone.y;
                if ((step.type == CropsFarmBuilderPlanner.StepType.POUR_WATER
                        || step.type == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT)
                        && x == target.x && z == target.z) {
                    continue; // 倒水或舀水时绝不站进水坑内部或正上方！
                }
                double reachSq = (x + 0.5D - (target.x + 0.5D)) * (x + 0.5D - (target.x + 0.5D))
                        + (z + 0.5D - (target.z + 0.5D)) * (z + 0.5D - (target.z + 0.5D));
                if (reachSq > 12.25D) continue; // 严格限制在 3.5 格水平交互半径以内
                Block below = w.getBlock(x, y - 1, z);
                if (below == null || !below.getMaterial().blocksMovement() || below.getMaterial() == Material.water) {
                    continue;
                }
                Block atFeet = w.getBlock(x, y, z);
                Block atHead = w.getBlock(x, y + 1, z);
                if (atFeet != null && atFeet.getMaterial().blocksMovement()) continue;
                if (atHead != null && atHead.getMaterial().blocksMovement()) continue;

                // 强烈优先站在已耕土壤外侧的实心非耕地方块上！
                double penalty = (below == Blocks.farmland) ? 30.0D : 0.0D;
                if (zone.containsXZ(x, z)) penalty += 5.0D;
                double distFromPlayer = feet.distSq(new BlockPos3(x, y, z));
                double score = penalty + distFromPlayer;
                if (score < bestScore) {
                    bestScore = score;
                    best = new BlockPos3(x, y, z);
                }
            }
        }
        return best;
    }

    private boolean canInteractFrom(Minecraft mc, BlockPos3 feet, CropsFarmBuilderPlanner.BuildStep step) {
        if (step.type == CropsFarmBuilderPlanner.StepType.POUR_WATER
                || step.type == CropsFarmBuilderPlanner.StepType.CAP_WATER_PIT) {
            if (feet.x == step.pos.x && feet.z == step.pos.z) return false;
            int manhattan = Math.abs(feet.x - step.pos.x) + Math.abs(feet.z - step.pos.z);
            if (manhattan != 1 || feet.y != zone.y) return false;
            double hdx = mc.thePlayer.posX - (step.pos.x + 0.5D);
            double hdz = mc.thePlayer.posZ - (step.pos.z + 0.5D);
            return (hdx * hdx + hdz * hdz) <= 1.18D * 1.18D;
        }
        return isWithinReachDist(mc, step.pos);
    }

    private static boolean isWithinReachDist(Minecraft mc, BlockPos3 pos) {
        double distSq = mc.thePlayer.getDistanceSq(pos.x + 0.5D, pos.y + 0.5D, pos.z + 0.5D);
        return distSq <= 17.5D;
    }

    private int findToolOrItemSlotForStep(Minecraft mc, CropsFarmBuilderPlanner.BuildStep step) {
        switch (step.type) {
            case CAP_WATER_PIT:
                return findItemKeySlot(mc, CropsFarmBuilderPlanner.KEY_EMPTY_BUCKET);
            case POUR_WATER:
                return findItemKeySlot(mc, CropsFarmBuilderPlanner.KEY_WATER_BUCKET);
            case HOE_SOIL:
                return findAnyHoeSlot(mc);
            case PLACE_CROP_STICKS:
                return findCropStickSlot(mc);
            case PLANT_PARENT_SEED:
                return findSeedSlotInInv(mc, step.seedCropHint);
            default:
                return -1;
        }
    }

    private static int findItemKeySlot(Minecraft mc, ItemKey key) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            ItemStack st = inv[i];
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) return i;
        }
        return -1;
    }

    private static int findAnyHoeSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        int fallback = -1;
        for (int i = 0; i < inv.length; i++) {
            ItemStack st = inv[i];
            if (!isHoeStack(st)) continue;
            if (st.getItem().isDamageable() && st.getMaxDamage() <= 1) continue;
            String reg = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem())).toLowerCase(Locale.ROOT);
            if (!reg.contains("wooden")) return i; // 优先选用铁锄/钻石锄/GT 锄，其次才用木锄
            if (fallback < 0) fallback = i;
        }
        return fallback;
    }

    public static boolean isHoeStack(ItemStack st) {
        if (st == null || st.getItem() == null || st.stackSize <= 0) return false;
        if (st.getItem() instanceof ItemHoe) return true;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem())).toLowerCase(Locale.ROOT);
        String unloc = String.valueOf(st.getItem().getUnlocalizedName(st)).toLowerCase(Locale.ROOT);
        String disp = String.valueOf(st.getDisplayName()).toLowerCase(Locale.ROOT);
        if (reg.contains("hoe") || unloc.contains(".hoe") || unloc.endsWith("hoe")) return true;
        // GT5u MetaGenerated_Tool01 Hoe (damage 36 / display contains 锄 or Hoe)
        return (reg.contains("metatool") && (disp.contains("hoe") || disp.contains("锄")));
    }

    private static int findCropStickSlot(Minecraft mc) {
        ItemStack[] inv = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (isCropStickStack(inv[i])) return i;
        }
        return -1;
    }

    public static boolean isCropStickStack(ItemStack st) {
        if (st == null || st.getItem() == null || st.stackSize <= 0) return false;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem())).toLowerCase(Locale.ROOT);
        return reg.equals("cropsnh:cropsticks");
    }

    private static int countCropSticksInInv(Minecraft mc) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (isCropStickStack(st)) sum += st.stackSize;
        }
        return sum;
    }

    private static int countInPlayerInv(Minecraft mc, ItemKey key) {
        if (key == null) return 0;
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private Map<String, Integer> countHeldSeedsMap(Minecraft mc) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String cropId : parentSeedCropIds) {
            if (cropId == null || cropId.trim().isEmpty()) continue;
            String k = cropId.trim().toLowerCase(Locale.ROOT);
            if (out.containsKey(k)) continue;
            int total = 0;
            for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                if (isSeedForCrop(st, k)) total += st.stackSize;
            }
            out.put(k, total);
        }
        return out;
    }

    private int findSeedSlotInInv(Minecraft mc, String cropId) {
        return CropSeedBank.bestSlot(mc.thePlayer.inventory.mainInventory, cropId, seedGoal);
    }

    public static boolean isSeedForCrop(ItemStack st, String cropIdLower) {
        if (st == null || st.getItem() == null || st.stackSize <= 0 || cropIdLower == null || cropIdLower.isEmpty()) {
            return false;
        }
        String identified = CropsNhRegistryBridge.identifySeedCropId(st);
        if (identified != null) return CropsNhPlanner.cropIdMatches(identified, cropIdLower);
        if (CropsNhRegistryBridge.isSeedBag(st)) return false;
        String stripped = cropIdLower.contains(":")
                ? cropIdLower.substring(cropIdLower.lastIndexOf(':') + 1)
                : cropIdLower;
        ItemKey vanilla = resolveVanillaSeedKey(stripped);
        return vanilla != null && ItemKeyAdapter.stackMatches(st, vanilla);
    }

    /** 基于实时 CropsNH 替代种子表为 {@code cropId} 挑选最佳种子 ItemKey（优先选择仓储中实际存在的物品键）。 */
    public static ItemKey resolveBestAvailableSeedKey(String cropId,
                                                      List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages) {
        return resolveBestAvailableSeedKey(cropId, sortedStorages, null);
    }

    static ItemKey resolveBestAvailableSeedKey(String cropId,
            List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages, CropBreeding.StatGoal goal) {
        return resolveBestAvailableSeedKey(cropId, sortedStorages, goal, false);
    }

    static ItemKey resolveBestAvailableSeedKey(String cropId,
            List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages, CropBreeding.StatGoal goal, boolean bagsOnly) {
        List<ItemKey> candidates = new ArrayList<>();
        if (!bagsOnly && CropsNhRegistryBridge.isAvailable()) {
            candidates.addAll(CropsNhRegistryBridge.getAlternateSeedKeys(cropId));
        }
        ItemKey fallback = resolveVanillaSeedKey(cropId);
        if (!bagsOnly && fallback != null) candidates.add(fallback);

        // 提属性时按分数选种，同分优先近处。普通任务沿用最近有货的仓储。
        if (sortedStorages != null) {
            ItemKey best = null;
            ItemKey alternative = null;
            int score = Integer.MIN_VALUE;
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> st : sortedStorages) {
                Map<ItemKey, Integer> map = st.getValue();
                if (map == null) continue;
                for (Map.Entry<ItemKey,Integer> e : map.entrySet()) {
                    if (e.getValue() <= 0 || !e.getKey().registryId.contains("#seed=")) continue;
                    var bag = com.rtsforeman.legacy.production.recipe.CropSeedKey.fromKey(e.getKey());
                    if (bag == null || !CropsNhPlanner.cropIdMatches(bag.getString("crop"), cropId)) continue;
                    int[] v = CropsNhRegistryBridge.readSeedStats(bag);
                    int rank = CropSeedBank.rank(goal == null ? CropBreeding.score(v) : goal.score(v),
                            true, bag.getBoolean("scan"), false);
                    if (rank > score) { best = e.getKey(); score = rank; }
                }
                if (best == null && alternative == null) {
                    for (ItemKey cand : candidates) {
                        if (countMatchingInMap(map, cand) > 0) { alternative = cand; break; }
                    }
                }
                if (goal == null && (best != null || alternative != null)) break;
            }
            if (best != null) return best;
            if (alternative != null) return alternative;
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    public static ItemKey resolveVanillaSeedKey(String cropId) {
        if (cropId == null) return null;
        String s = cropId.toLowerCase(Locale.ROOT);
        if (s.contains(":")) s = s.substring(s.lastIndexOf(':') + 1);
        switch (s) {
            case "wheat":
                return ItemKey.of("minecraft:wheat_seeds", 0, "Wheat Seeds");
            case "carrot":
            case "carrots":
                return ItemKey.of("minecraft:carrot", 0, "Carrot");
            case "potato":
            case "potatoes":
                return ItemKey.of("minecraft:potato", 0, "Potato");
            case "sugarcane":
            case "reed":
            case "reeds":
                return ItemKey.of("minecraft:reeds", 0, "Sugar Canes");
            case "pumpkin":
                return ItemKey.of("minecraft:pumpkin_seeds", 0, "Pumpkin Seeds");
            case "melon":
                return ItemKey.of("minecraft:melon_seeds", 0, "Melon Seeds");
            case "netherwart":
            case "nether_wart":
                return ItemKey.of("minecraft:nether_wart", 0, "Nether Wart");
            case "dandelion":
                return ItemKey.of("minecraft:yellow_flower", 0, "Dandelion");
            case "poppy":
            case "rose":
                return ItemKey.of("minecraft:red_flower", 0, "Poppy");
            default:
                return null;
        }
    }

    static ItemKey resolveLiveCropStickKey() {
        Item direct = GameData.getItemRegistry().getObject("cropsnh:cropSticks");
        if (direct != null) return ItemKeyAdapter.fromStack(new ItemStack(direct, 1, 0));
        for (Object k : GameData.getItemRegistry().getKeys()) {
            String s = String.valueOf(k);
            if (s.toLowerCase(Locale.ROOT).contains("cropsnh") && s.toLowerCase(Locale.ROOT).contains("stick")) {
                Item it = GameData.getItemRegistry().getObject(s);
                if (it != null) return ItemKeyAdapter.fromStack(new ItemStack(it, 1, 0));
            }
        }
        return CropsFarmBuilderPlanner.KEY_CROP_STICKS;
    }

    private static boolean hasPickaxeInInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (!isPickaxeOrDrillStack(st)) continue;
            float dig = st.getItem().getDigSpeed(st, Blocks.cobblestone, 0);
            if (dig > 1.5F) return true;
        }
        return false;
    }

    public static boolean isPickaxeOrDrillStack(ItemStack st) {
        if (st == null || st.getItem() == null || st.stackSize <= 0) return false;
        if (st.getItem().isDamageable() && st.getMaxDamage() <= 1) return false;
        if (st.hasTagCompound() && st.getTagCompound().hasKey("InfiTool")
                && st.getTagCompound().getCompoundTag("InfiTool").getBoolean("Broken")) return false;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem())).toLowerCase(Locale.ROOT);
        if (reg.startsWith("minecraft:")) return false;
        if (st.getItem() instanceof net.minecraft.item.ItemPickaxe) return true;
        if (reg.contains("pickaxe") || reg.contains("drill") || reg.contains("vajra")) return true;
        if (reg.contains("metatool")) {
            int dmg = st.getItemDamage();
            String disp = String.valueOf(st.getDisplayName()).toLowerCase(Locale.ROOT);
            if (dmg == 100 || dmg == 102 || dmg == 104 || dmg == 106
                    || disp.contains("pickaxe") || disp.contains("drill") || disp.contains("镐") || disp.contains("钻")) {
                return true;
            }
        }
        return false;
    }

    private static ItemKey findNearestModdedPickaxe(List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages) {
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : sortedStorages) {
            Map<ItemKey, Integer> contents = entry.getValue();
            if (contents == null) continue;
            for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
                if (e.getValue() <= 0 || e.getKey() == null) continue;
                String reg = e.getKey().registryId.toLowerCase(Locale.ROOT);
                if (reg.startsWith("minecraft:")) continue; // 跳过 GTNH 中被 IguanaTweaks 禁用的原版镐
                String disp = e.getKey().displayName != null ? e.getKey().displayName.toLowerCase(Locale.ROOT) : "";
                if (reg.contains("pickaxe") || reg.contains("drill") || reg.contains("vajra")) {
                    return e.getKey();
                }
                if (reg.contains("metatool")
                        && (e.getKey().meta == 100 || e.getKey().meta == 102 || e.getKey().meta == 104 || e.getKey().meta == 106
                        || disp.contains("pickaxe") || disp.contains("drill") || disp.contains("镐") || disp.contains("钻"))) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    private static boolean hasSpadeInInv(Minecraft mc) {
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (CropsNhRegistryBridge.isSpade(st)) return true;
        }
        return false;
    }

    private static boolean hasReinforcedSpadeInInv(Minecraft mc) {
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (CropsNhRegistryBridge.isReinforcedSpade(st)) return true;
        }
        return false;
    }

    private static ItemKey findNearestSpadeInStorage(List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages,
                                                     boolean reinforcedOnly) {
        ItemKey fallbackStoneSpade = null;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : sortedStorages) {
            Map<ItemKey, Integer> contents = entry.getValue();
            if (contents == null) continue;
            for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
                if (e.getValue() <= 0 || e.getKey() == null) continue;
                String reg = e.getKey().registryId.toLowerCase(Locale.ROOT);
                if (reg.equals("cropsnh:reinforcedspade")) return e.getKey();
                if (!reinforcedOnly && fallbackStoneSpade == null && reg.equals("cropsnh:spade")) {
                    fallbackStoneSpade = e.getKey();
                }
            }
        }
        return fallbackStoneSpade;
    }

    /**
     * 实时双层架构中的 {@code y - 2} 底块（sub-soil）解析器：
     * <ul>
     *   <li>通过 CropsNH 真实的 {@code SubSoilRequirement.canGrow} 校验世界中 {@code (x, y - 2, z)} 处的现有方块，
     *       从而绝不无谓挖掉玩家预先放好的合格矿石/方块；</li>
     *   <li>逐格独立处理亲本作物自身的 {@code y - 2} 生长底块需求与杂交位突变/突变池狙击所需的 {@code y - 2} 底块需求！</li>
     * </ul>
     */
    private CropsFarmBuilderPlanner.UnderSoilResolver buildLiveUnderSoilResolver(
            Minecraft mc, Map<ItemKey, Integer> availableStock) {
        return new CropsFarmBuilderPlanner.UnderSoilResolver() {
            @Override
            public boolean isExistingUnderSoilSatisfied(int x, int underY, int z, String cropId, boolean isCrossSlot) {
                Block blk = mc.theWorld.getBlock(x, underY, z);
                int meta = mc.theWorld.getBlockMetadata(x, underY, z);
                TileEntity te = mc.theWorld.getTileEntity(x, underY, z);
                List<String> recipe = isCrossSlot ? parentSeedCropIds : Collections.emptyList();
                if (zone.underSoilBlock != null && !CropsNhRegistryBridge.needsSubSoil(cropId, recipe)) {
                    return new LiveBlockInspector(mc.theWorld).matchesBlockKey(x,underY,z,zone.underSoilBlock);
                }
                if (isCrossSlot) {
                    if (targetOutputCrop.isEmpty()) return true;
                    return CropsNhRegistryBridge.isSubSoilValidForMutation(
                            targetOutputCrop, parentSeedCropIds, blk, meta, te);
                }
                if (cropId == null || cropId.isEmpty()) return true;
                return CropsNhRegistryBridge.isSubSoilValidForCrop(cropId, blk, meta, te);
            }

            @Override
            public ItemKey resolveDesiredUnderSoil(String cropId, boolean isCrossSlot) {
                if (zone.underSoilBlock != null && CropsNhRegistryBridge.acceptsSubSoil(cropId,
                        isCrossSlot ? parentSeedCropIds : Collections.emptyList(), zone.underSoilBlock)) return zone.underSoilBlock;
                if (isCrossSlot) {
                    if (crossSlotSnipePlan != null && crossSlotSnipePlan.crossRequiresSubSoil
                            && crossSlotSnipePlan.crossSubSoil != null) {
                        return crossSlotSnipePlan.crossSubSoil;
                    }
                    if (!targetOutputCrop.isEmpty()) {
                        List<ItemKey> cands = CropsNhRegistryBridge.getRequiredSubSoilsForCropAndMutation(
                                targetOutputCrop, parentSeedCropIds);
                        return pickFirstAvailableKey(cands, availableStock);
                    }
                    return null;
                }
                if (cropId == null || cropId.isEmpty()) return null;
                List<ItemKey> cands = CropsNhRegistryBridge.getRequiredSubSoilsForCrop(cropId);
                return pickFirstAvailableKey(cands, availableStock);
            }
        };
    }

    private static ItemKey pickFirstAvailableKey(List<ItemKey> candidates, Map<ItemKey, Integer> stock) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (stock != null) {
            ItemKey best = null;
            int bestCount = 0;
            for (ItemKey k : candidates) {
                int cnt = countMatchingInMap(stock, k);
                if (cnt >= 4 && cnt > bestCount) {
                    bestCount = cnt;
                    best = k;
                }
            }
            if (best != null) return best;
            for (ItemKey k : candidates) {
                if (countMatchingInMap(stock, k) > 0) return k;
            }
        }
        return candidates.get(0);
    }

    private boolean needsHighTierFertilizer() {
        if (!targetOutputCrop.isEmpty() && CropsNhRegistryBridge.getCropTier(targetOutputCrop) >= 4) return true;
        for (String p : parentSeedCropIds) {
            if (CropsNhRegistryBridge.getCropTier(p) >= 4) return true;
        }
        return false;
    }

    private static int countHighPotencyFertilizerInInv(Minecraft mc) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (CropsNhRegistryBridge.getFertilizerMaxStorage(st) >= 60) sum += st.stackSize;
        }
        return sum;
    }

    private static ItemKey findNearestFertilizerInStorage(List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages) {
        ItemKey best = null;
        int bestPotency = 0;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : sortedStorages) {
            Map<ItemKey, Integer> contents = entry.getValue();
            if (contents == null) continue;
            for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
                if (e.getValue() <= 0 || e.getKey() == null) continue;
                ItemStack proto = ItemKeyAdapter.toStack(e.getKey());
                int pot = CropsNhRegistryBridge.getFertilizerPotency(proto);
                if (pot > bestPotency) {
                    bestPotency = pot;
                    best = e.getKey();
                    if (pot >= 100) return best; // cropsnh:fertilizer（最高肥效 100！）
                }
            }
        }
        return best;
    }

    private static ItemKey findNearestToolInStorage(List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages,
                                                    String suffix, String contains) {
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : sortedStorages) {
            Map<ItemKey, Integer> contents = entry.getValue();
            if (contents == null) continue;
            for (Map.Entry<ItemKey, Integer> e : contents.entrySet()) {
                if (e.getValue() <= 0 || e.getKey() == null) continue;
                String reg = e.getKey().registryId.toLowerCase(Locale.ROOT);
                if (reg.endsWith(suffix) || reg.contains(contains)) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    private static int countMatchingInMap(Map<ItemKey, Integer> map, ItemKey target) {
        if (map == null || target == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target)) sum += Math.max(0, e.getValue());
        }
        return sum;
    }

    private static String stepId(CropsFarmBuilderPlanner.BuildStep step) {
        return step.type.name() + "@" + step.pos.x + "," + step.pos.y + "," + step.pos.z;
    }

    @Override
    public String getStatusText() {
        return statusText;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (subDeposit != null) subDeposit.cancel(mc);
        if (subFetch != null) subFetch.cancel(mc);
        if (subCraft != null) subCraft.cancel(mc);
        if (subStep != null) subStep.cancel(mc);
        NavigationEngine.get().cancel();
    }

    private static int countEmptySlots(Minecraft mc) {
        int empty = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) empty++;
        }
        return empty;
    }

    private static BlockPos3 findBestDepositTarget(Minecraft mc,
                                                   List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages) {
        // 若随身携带 AE2 无线终端则优先使用（零跑路瞬间存入！）
        if (UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)) {
            return WorldStation.AE2_WIRELESS_POS;
        }
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : sortedStorages) {
            BlockPos3 pos = e.getKey();
            if (WorldStation.AE2_WIRELESS_POS.equals(pos)) continue;
            if (ProductionLineStore.get().isBlockedFromPublicDeposit(pos)) continue;
            return pos;
        }
        return null;
    }

    private Set<ItemKey> buildFarmKeepSet(Minecraft mc,
                                          List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> sortedStorages) {
        Set<ItemKey> keep = new HashSet<>();
        keep.add(CropsFarmBuilderPlanner.KEY_DIRT);
        keep.add(CropsFarmBuilderPlanner.KEY_EMPTY_BUCKET);
        keep.add(CropsFarmBuilderPlanner.KEY_WATER_BUCKET);
        keep.add(resolveLiveCropStickKey());
        if (zone.underSoilBlock != null) keep.add(zone.underSoilBlock);
        if (crossSlotSnipePlan != null) {
            if (crossSlotSnipePlan.crossSoil != null && crossSlotSnipePlan.crossSoil.soilBlock != null) {
                keep.add(crossSlotSnipePlan.crossSoil.soilBlock);
            }
            if (crossSlotSnipePlan.crossSubSoil != null) {
                keep.add(crossSlotSnipePlan.crossSubSoil);
            }
        }
        for (String p : parentSeedCropIds) {
            CropsFarmBuilderPlanner.SoilSpec sp = CropsNhRegistryBridge.getSoilSpecForCrop(p);
            if (sp != null && sp.soilBlock != null) keep.add(sp.soilBlock);
            for (ItemKey sub : CropsNhRegistryBridge.getRequiredSubSoilsForCrop(p)) {
                keep.add(sub);
            }
            ItemKey sk = resolveBestAvailableSeedKey(p, sortedStorages, seedGoal);
            if (sk != null) keep.add(sk);
        }
        // 同时保护背包中当前携带的所有锄头、园艺铲以及匹配的种子袋不被误存
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.getItem() == null) continue;
            if (isHoeStack(st) || isPickaxeOrDrillStack(st) || isCropStickStack(st) || CropsNhRegistryBridge.isSpade(st)
                    || CropsNhRegistryBridge.isPlantLens(st)
                    || CropCare.can(st) || CropsNhRegistryBridge.isFertilizer(st) || CropsNhRegistryBridge.isPlantCure(st)
                    || CropsNhRegistryBridge.identifySeedCropId(st) != null) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null) keep.add(k);
            }
        }
        return keep;
    }

    /** 面向 {@link CropsFarmBuilderPlanner.BlockInspector} 的 Minecraft 1.7.10 实时客户端世界适配器。 */
    private final class LiveBlockInspector implements CropsFarmBuilderPlanner.BlockInspector {
        @Override
        public CropsFarmBuilderPlanner.FarmLayout layout(CropsFarmZone zone) {
            return workArea != null ? workArea : CropsFarmBuilderPlanner.computeLayout(zone);
        }

        @Override
        public boolean keepSoil(BlockPos3 p, String id) {
            return id != null && !id.isEmpty() && CropsNhRegistryBridge.isSoilBlockValidForCrop(id,
                    world.getBlock(p.x,p.y,p.z), world.getBlockMetadata(p.x,p.y,p.z));
        }

        private final World world;

        LiveBlockInspector(World world) {
            this.world = world;
        }

        @Override
        public boolean isAirOrReplaceable(int x, int y, int z) {
            Block b = world.getBlock(x, y, z);
            if (b == null || b == Blocks.air || b.isAir(world, x, y, z)) return true;
            if (b.getMaterial() == Material.water) {
                // 流动水（meta > 0）可安全用泥土替换填平；水源方块（meta == 0）予以保留。
                return world.getBlockMetadata(x, y, z) > 0;
            }
            return b.getMaterial().isReplaceable();
        }

        @Override
        public boolean isProtectedContainer(int x, int y, int z) {
            Block b = world.getBlock(x, y, z);
            if (b == null) return false;
            if (b == Blocks.chest || b == Blocks.trapped_chest || b == Blocks.ender_chest || b == Blocks.bedrock) {
                return true;
            }
            TileEntity te = world.getTileEntity(x, y, z);
            return te != null && !CropsNhAutoController.isCropStickTile(te);
        }

        @Override
        public boolean isSolid(int x, int y, int z) {
            Block b = world.getBlock(x, y, z);
            return b != null && b != Blocks.air && b.getMaterial().blocksMovement();
        }

        @Override
        public boolean isWaterSource(int x, int y, int z) {
            Block b = world.getBlock(x, y, z);
            return b != null && b.getMaterial() == Material.water && world.getBlockMetadata(x, y, z) == 0;
        }

        @Override
        public boolean isDirtOrGrass(int x, int y, int z) {
            Block b = world.getBlock(x, y, z);
            return b == Blocks.dirt || b == Blocks.grass;
        }

        @Override
        public boolean isFarmland(int x, int y, int z) {
            return world.getBlock(x, y, z) == Blocks.farmland;
        }

        @Override
        public boolean isCropStick(int x, int y, int z) {
            TileEntity te = world.getTileEntity(x, y, z);
            return CropsNhAutoController.isCropStickTile(te);
        }

        @Override
        public boolean hasPlantedCrop(int x, int y, int z) {
            TileEntity te = world.getTileEntity(x, y, z);
            return CropsNhAutoController.tileHasPlantedCrop(te);
        }

        @Override
        public boolean matchesBlockKey(int x, int y, int z, ItemKey expectedBlock) {
            if (expectedBlock == null) return true;
            Block b = world.getBlock(x, y, z);
            if (b == null || b == Blocks.air) return false;
            String reg = GameData.getBlockRegistry().getNameForObject(b);
            int meta = world.getBlockMetadata(x, y, z);
            return expectedBlock.registryId.equals(reg) && (expectedBlock.meta < 0 || expectedBlock.meta == meta);
        }
    }
}
