package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.features.crops.CropPageState;
import com.rtsforeman.legacy.features.crops.CropBreeding;
import com.rtsforeman.legacy.features.crops.CropsFarmZone;
import com.rtsforeman.legacy.features.crops.CropsFarmZoneStore;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner;
import com.rtsforeman.legacy.features.crops.CropsNhRegistryBridge;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 涵盖 CropsNH 杂交突变规划、自动农田区域建造、双层土壤/底块定向杂交狙击
 * 以及三维属性育种升级（Gr/Ga/Re）的完整 UI API。
 */
public final class CropsUiApi {
    private static final CropsUiApi INSTANCE = new CropsUiApi();

    public static final class CropsStatusSnapshot {
        public final boolean available;
        public final boolean active;
        public final boolean buildingFarm;
        public final CropsNhPlanner.Mode mode;
        public final String stageLabel;
        public final String statusText;
        public final boolean alsoStatLevelAfter;
        public final CropsFarmZone activeZone;
        public final List<CropsNhPlanner.CropMutationEdge> activeChain;

        public CropsStatusSnapshot(boolean available,
                                   boolean active,
                                   boolean buildingFarm,
                                   CropsNhPlanner.Mode mode,
                                   String stageLabel,
                                   String statusText,
                                   boolean alsoStatLevelAfter,
                                   CropsFarmZone activeZone,
                                   List<CropsNhPlanner.CropMutationEdge> activeChain) {
            this.available = available;
            this.active = active;
            this.buildingFarm = buildingFarm;
            this.mode = mode;
            this.stageLabel = stageLabel != null ? stageLabel : "";
            this.statusText = statusText != null ? statusText : "";
            this.alsoStatLevelAfter = alsoStatLevelAfter;
            this.activeZone = activeZone;
            this.activeChain = activeChain != null ? activeChain : Collections.emptyList();
        }
    }

    private final Object catalogLock = new Object();
    private volatile List<CropCatalogEntry> cachedCatalog;
    private volatile String cachedCatalogLang;

    private CropsUiApi() {}

    public static CropsUiApi get() {
        return INSTANCE;
    }

    public boolean isCatalogReady() {
        return cachedCatalog != null && RtsI18n.activeLanguageCode().equals(cachedCatalogLang);
    }

    /**
     * 在调用线程上同步构建并缓存完整的 CropsNH 作物与突变目录
     * （由 {@link ClientWarmupManager} 在后台预热工作线程中调用）。
     */
    public int warmCatalogSync() {
        String lang = RtsI18n.activeLanguageCode();
        List<CropCatalogEntry> existing = cachedCatalog;
        if (existing != null && lang.equals(cachedCatalogLang)) return existing.size();
        synchronized (catalogLock) {
            if (cachedCatalog != null && lang.equals(cachedCatalogLang)) return cachedCatalog.size();
            long t0 = System.currentTimeMillis();
            List<CropsNhPlanner.CropMutationEdge> muts = getAllLiveMutations();
            Map<String, String> parentsByCrop = new HashMap<>();
            for (CropsNhPlanner.CropMutationEdge e : muts) {
                if (e.outputCrop == null || e.outputCrop.isEmpty()) continue;
                String key = e.outputCrop.toLowerCase(Locale.ROOT);
                if (!parentsByCrop.containsKey(key) && e.parents != null && !e.parents.isEmpty()) {
                    parentsByCrop.put(key, String.join(" × ", e.parents.stream().map(CropsNhRegistryBridge::cropName).toList()));
                }
            }

            java.util.Set<String> inPool = new java.util.HashSet<>();
            for (CropsNhPlanner.MutationPoolDef pool : CropsNhRegistryBridge.loadMutationPools()) {
                for (String id : pool.members) inPool.add(CropsNhPlanner.normalizeId(id));
            }
            Map<String, CropCatalogEntry> merged = new LinkedHashMap<>();
            for (CropsNhRegistryBridge.CropCatalogRecord rec : CropsNhRegistryBridge.getAllRegisteredCropRecords()) {
                String p = parentsByCrop.getOrDefault(rec.id.toLowerCase(Locale.ROOT), "");
                if (p.isEmpty() && rec.id.contains(":")) {
                    p = parentsByCrop.getOrDefault(rec.id.substring(rec.id.indexOf(':') + 1).toLowerCase(Locale.ROOT), "");
                }
                if (CropsNhRegistryBridge.machineGrowthOnly(rec.id)) p = "仅限机器生长";
                else if (!p.isEmpty()) p = "固定 · " + p;
                else if (inPool.contains(CropsNhPlanner.normalizeId(rec.id))) p = "突变池 · 同种双株也可尝试";
                merged.put(rec.id.toLowerCase(Locale.ROOT), new CropCatalogEntry(
                        rec.id, rec.displayName, rec.tier, rec.category, rec.soilHint, rec.subSoilHint, p));
            }
            String mutCat = RtsI18n.zhEn("突变品种", "Mutation Crop");
            String wetSoil = RtsI18n.zhEn("湿润耕地", "Hydrated Farmland");
            String autoSub = RtsI18n.zhEn("按配方自动解析", "Auto-resolved by recipe");
            for (CropsNhPlanner.CropMutationEdge e : muts) {
                if (e.outputCrop == null || e.outputCrop.isEmpty()) continue;
                String k = e.outputCrop.toLowerCase(Locale.ROOT);
                if (!merged.containsKey(k)) {
                    String p = e.parents != null ? String.join(" × ", e.parents) : "";
                    merged.put(k, new CropCatalogEntry(e.outputCrop, e.outputCrop, 6, mutCat, wetSoil, autoSub, p));
                }
            }
            List<CropCatalogEntry> out = new ArrayList<>(merged.values());
            out.sort(Comparator.comparingInt((CropCatalogEntry c) -> -c.tier)
                    .thenComparing(c -> c.displayName.toLowerCase(Locale.ROOT)));
            List<CropCatalogEntry> unmod = Collections.unmodifiableList(out);
            cachedCatalog = unmod;
            cachedCatalogLang = lang;
            ClientWarmupManager.logPerf("crops_catalog", System.currentTimeMillis() - t0, "crops=" + unmod.size());
            return unmod.size();
        }
    }

    public boolean isAvailable() {
        return CropsNhAutoController.isAvailable();
    }

    public CropsStatusSnapshot getStatus() {
        CropsNhAutoController c = CropsNhAutoController.get();
        return new CropsStatusSnapshot(
                CropsNhAutoController.isAvailable(),
                c.isActive(),
                c.isBuildingFarm(),
                c.getMode(),
                c.getCurrentStageLabel(),
                c.getStatusText(),
                c.isAlsoStatLevelAfter(),
                c.getActiveZone(),
                c.getActiveMutationChain());
    }

    private static final long PREVIEW_CACHE_TTL_MS = 3000L;

    private static final class CachedPreview {
        final CropsNhAutoController.MutationPlanSummary summary;
        final long computedAtMs;
        private CropsNhAutoController.MutationPlanSummary inspected;

        CropsNhAutoController.MutationPlanSummary forFields(List<CropsFarmZone> fields, CropPageState.Mode mode,
                                                            int amount, boolean legacy) {
            if (legacy) return summary;
            if (inspected == null) inspected = CropsNhAutoController.get().inspectOrder(summary,fields,mode,amount);
            return inspected;
        }

        CachedPreview(CropsNhAutoController.MutationPlanSummary summary, long computedAtMs) {
            this.summary = summary;
            this.computedAtMs = computedAtMs;
        }
    }

    private final ConcurrentHashMap<String, CachedPreview> previewCache = new ConcurrentHashMap<>();

    public void invalidatePreviewCache() {
        previewCache.clear();
    }

    /**
     * 非阻塞式 UI 突变预览：缓存有效时以 O(1) 直接返回摘要；否则在客户端线程快速采集轻量级
     * 地块与库存快照（&lt;0.2ms），并将纯只读 BFS 与底块狙击计算派发至
     * {@link ClientWarmupManager#runWorldAsync(String, Runnable)}，同时返回友好的加载占位提示（{@code "正在计算..."} / {@code "Calculating..."}）。
     */
    public CropsNhAutoController.MutationPlanSummary previewMutation(String targetCrop, String optionalZoneId) {
        CropsFarmZone z = optionalZoneId == null ? null : CropsFarmZoneStore.get().getZone(optionalZoneId.trim());
        return preview(targetCrop,z == null ? List.of() : List.of(z),CropPageState.Mode.SEED,1,true,21,31,1);
    }

    public CropsNhAutoController.MutationPlanSummary previewOrder(CropPageState selection) {
        return preview(selection.target,selection.fields(CropsFarmZoneStore.get()),selection.selectedMode(),
                selection.amount,false,selection.growth,selection.gain,selection.resistance);
    }

    private CropsNhAutoController.MutationPlanSummary preview(String targetCrop, List<CropsFarmZone> fields,
            CropPageState.Mode mode, int amount, boolean legacy, int gr, int ga, int re) {
        String normCrop = targetCrop != null ? targetCrop.trim() : "";
        if (normCrop.isEmpty()) return null;
        StringBuilder scope = new StringBuilder();
        for (var z : fields) scope.append('|').append(z.id).append('|').append(z.name).append('|').append(CropBreeding.bounds(z));
        final String key = CropsFarmZoneStore.get().worldId() + "|" + RtsI18n.activeLanguageCode()
                + "|" + normCrop.toLowerCase(Locale.ROOT) + "|" + mode + "|" + amount + "|" + legacy + "|" + gr + "/" + ga + "/" + re + scope;
        long now = System.currentTimeMillis();
        CachedPreview cached = previewCache.get(key);
        if (cached != null && (now - cached.computedAtMs) < PREVIEW_CACHE_TTL_MS) {
            return cached.forFields(fields,mode,amount,legacy);
        }
        String calcMsg = RtsI18n.zhEn("正在计算亲本和农田安排…", "Planning parents and fields…");
        final String taskKey = "crops:preview:" + key;
        if (ClientWarmupManager.isTaskRunning(taskKey)) {
            if (cached != null) return cached.forFields(fields,mode,amount,legacy);
            return new CropsNhAutoController.MutationPlanSummary(
                    normCrop, false, false, Collections.emptyList(),
                    Collections.emptySet(), Collections.emptyList(), calcMsg);
        }
        final CropsNhAutoController ctrl = CropsNhAutoController.get();
        final CropsNhAutoController.PreviewInputs inputs = legacy
                ? ctrl.capturePreviewInputsOnClientThread(normCrop,fields.isEmpty() ? null : fields.get(0))
                : ctrl.captureOrder(normCrop,fields,mode,amount,gr,ga,re);
        if (!inputs.available) return ctrl.computePreviewFromSnapshot(inputs);
        ClientWarmupManager.runWorldAsync(taskKey, new Runnable() {
            @Override
            public void run() {
                try {
                    CropsNhAutoController.MutationPlanSummary computed = ctrl.computePreviewFromSnapshot(inputs);
                    if (computed != null) {
                        if (previewCache.size() > 64) previewCache.clear();
                        previewCache.put(key, new CachedPreview(computed, System.currentTimeMillis()));
                    }
                } catch (RuntimeException ex) {
                    com.rtsforeman.legacy.GtnhRtsMod.LOG.warn("[CropsNH] Preview failed for {}",normCrop,ex);
                    previewCache.put(key,new CachedPreview(new CropsNhAutoController.MutationPlanSummary(
                            normCrop,false,false,List.of(),inputs.owned,List.of(),"无法读取作物条件，稍后重试"),System.currentTimeMillis()));
                }
            }
        });
        if (cached != null) {
            return cached.forFields(fields,mode,amount,legacy);
        }
        return new CropsNhAutoController.MutationPlanSummary(
                inputs.canonicalTarget, false, false, Collections.emptyList(),
                inputs.owned, Collections.emptyList(), calcMsg);
    }

    public UiActionResult startAutoMutation(String targetCrop) {
        if (targetCrop == null || targetCrop.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("请填写目标作物名称或 ID。", "Please enter a target crop name or ID."));
        }
        boolean ok = CropsNhAutoController.get().startAutoMutation(targetCrop.trim());
        String status = CropsNhAutoController.get().getStatusText();
        return ok ? UiActionResult.ok(status) : UiActionResult.fail("CROPS_FAILED", status);
    }

    public UiActionResult startStatLeveling(String cropId, int minGr, int minGa, int minRe) {
        if (cropId == null || cropId.trim().isEmpty()) {
            return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("请填写目标作物名称或 ID。", "Please enter a target crop name or ID."));
        }
        boolean ok = CropsNhAutoController.get().startStatLeveling(
                cropId.trim(),
                CropBreeding.clampGrowth(minGr),
                Math.max(1, Math.min(31, minGa)),
                Math.max(1, Math.min(31, minRe)));
        String status = CropsNhAutoController.get().getStatusText();
        return ok ? UiActionResult.ok(status) : UiActionResult.fail("CROPS_FAILED", status);
    }

    public UiActionResult startAutoMutationInZone(CropsFarmZone zone,
                                                  String targetCrop,
                                                  boolean alsoStatLevelAfter,
                                                  int minGr,
                                                  int minGa,
                                                  int minRe) {
        if (zone == null || !zone.isValid()) {
            return UiActionResult.fail("INVALID_ZONE", RtsI18n.zhEn("农田区域无效（至少 3x3 且 Y 在 3..250）。", "Invalid farm zone (must be at least 3x3 with Y in 3..250)."));
        }
        boolean ok = CropsNhAutoController.get().startAutoMutationInZone(
                zone, targetCrop, alsoStatLevelAfter,
                CropBreeding.clampGrowth(minGr),
                Math.max(1, Math.min(31, minGa)),
                Math.max(1, Math.min(31, minRe)));
        String status = CropsNhAutoController.get().getStatusText();
        return ok ? UiActionResult.ok(status) : UiActionResult.fail("CROPS_FAILED", status);
    }

    public UiActionResult startAutoStatLevelInZone(CropsFarmZone zone,
                                                   String cropId,
                                                   int minGr,
                                                   int minGa,
                                                   int minRe) {
        if (zone == null || !zone.isValid()) {
            return UiActionResult.fail("INVALID_ZONE", RtsI18n.zhEn("农田区域无效（至少 3x3 且 Y 在 3..250）。", "Invalid farm zone (must be at least 3x3 with Y in 3..250)."));
        }
        boolean ok = CropsNhAutoController.get().startAutoStatLevelInZone(
                zone, cropId,
                CropBreeding.clampGrowth(minGr),
                Math.max(1, Math.min(31, minGa)),
                Math.max(1, Math.min(31, minRe)));
        String status = CropsNhAutoController.get().getStatusText();
        return ok ? UiActionResult.ok(status) : UiActionResult.fail("CROPS_FAILED", status);
    }

    public UiActionResult startAutoFarmInZoneId(String zoneId,
                                                String targetCrop,
                                                boolean alsoStatLevelAfter,
                                                int minGr,
                                                int minGa,
                                                int minRe) {
        CropsFarmZone z = CropsFarmZoneStore.get().getZone(zoneId);
        if (z == null) {
            return UiActionResult.fail("ZONE_NOT_FOUND", RtsI18n.zhEn("未找到农田区域: ", "Farm zone not found: ") + zoneId);
        }
        return startAutoMutationInZone(z, targetCrop, alsoStatLevelAfter, minGr, minGa, minRe);
    }

    public void stop() {
        CropsNhAutoController.get().stop();
    }

    // -------------------------------------------------------------------------
    // 农田区域管理
    // -------------------------------------------------------------------------

    public List<CropsFarmZone> getAllZones() {
        return CropsFarmZoneStore.get().getAllZones();
    }

    public CropsFarmZone getZone(String zoneId) {
        return CropsFarmZoneStore.get().getZone(zoneId);
    }

    public CropsFarmZone findZoneContaining(BlockPos3 pos) {
        return CropsFarmZoneStore.get().findZoneContaining(pos);
    }

    public UiActionResult createAndSaveZone(String id,
                                            String name,
                                            int x1,
                                            int z1,
                                            int x2,
                                            int z2,
                                            int cropY,
                                            ItemKey optionalUnderSoilBlock) {
        String zid = (id == null || id.trim().isEmpty())
                ? ("farm_" + java.util.UUID.randomUUID())
                : id.trim();
        CropsFarmZone zone = new CropsFarmZone(zid, name, x1, z1, x2, z2, cropY, optionalUnderSoilBlock);
        if (!zone.isValid()) {
            return UiActionResult.fail("INVALID_ZONE", RtsI18n.zhEn("农田区域必须至少 3x3 且 Y 在 3..250 之间。", "Farm zone must be at least 3x3 with Y between 3 and 250."));
        }
        boolean ok = CropsFarmZoneStore.get().putZone(zone);
        if (ok) {
            CropPageState.addField(CropsFarmZoneStore.get(), zid);
            invalidatePreviewCache();
        }
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已保存农田区域: ", "Saved farm zone: ") + zone.name + " (" + zone.widthX() + "x" + zone.lengthZ() + ")")
                : UiActionResult.fail("SAVE_FAILED", RtsI18n.zhEn("保存农田区域失败。", "Failed to save farm zone."));
    }

    public boolean removeZone(String zoneId) {
        boolean removed = CropsFarmZoneStore.get().removeZone(zoneId);
        if (removed) invalidatePreviewCache();
        return removed;
    }

    public List<CropsNhPlanner.CropMutationEdge> getAllLiveMutations() {
        return CropsNhAutoController.loadLiveMutations();
    }

    /** 融合 CropRegistry 与 MutationRegistry 的统一实时作物目录条目，供可扩展 UI 选择器使用。 */
    public static final class CropCatalogEntry {
        public final String id;
        public final String displayName;
        public final int tier;
        public final String category;
        public final String soilHint;
        public final String subSoilHint;
        public final String parentsSummary;

        public CropCatalogEntry(String id, String displayName, int tier, String category,
                                String soilHint, String subSoilHint, String parentsSummary) {
            this.id = id;
            this.displayName = displayName;
            this.tier = tier;
            this.category = category;
            this.soilHint = soilHint;
            this.subSoilHint = subSoilHint;
            this.parentsSummary = parentsSummary;
        }
    }

    /**
     * 按阶级（Tier）降序返回所有已注册的实时 CropsNH 作物（含所有突变产物）。
     * 非阻塞：以 O(1) 返回预热完成的不可变目录；若尚未就绪则调度后台预热并先返回空列表，
     * 确保打开路由 7 时绝不卡顿渲染线程。
     */
    public List<CropCatalogEntry> getAllRegisteredCrops() {
        List<CropCatalogEntry> cached = cachedCatalog;
        if (cached != null && RtsI18n.activeLanguageCode().equals(cachedCatalogLang)) {
            return cached;
        }
        ClientWarmupManager.runAsync("warmup:crops:" + RtsI18n.activeLanguageCode(), this::warmCatalogSync);
        return cached != null ? cached : Collections.emptyList();
    }
}
