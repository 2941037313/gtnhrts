package com.rtsforeman.legacy.features.crops;

import com.google.gson.Gson;
import com.rtsforeman.legacy.features.crops.CropPageState.Mode;
import com.rtsforeman.legacy.features.crops.CropSchedule.Step;
import com.rtsforeman.legacy.features.crops.CropSchedule.Work;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropPlotState;

import static com.rtsforeman.legacy.features.crops.CropsNhPlanner.normalizeId;
import net.minecraft.client.Minecraft;

import java.util.*;

/** 保存玩家的目标和授权范围。每轮用实际种子和植株重新排田，等待生长时才交出玩家。 */
final class CropRotation {
    private static final Gson JSON = new Gson();
    private static final String KEY = "rotation";
    private static final int RETRY_TICKS = 100;
    private final CropsFarmZoneStore store = CropsFarmZoneStore.get();
    private final String world = store.worldId();
    private final List<Job> jobs = new ArrayList<>();
    private final List<CropsFarmZone> zones = new ArrayList<>();
    private State state;
    private int current, slice, retry;
    private final CropFooting footing = new CropFooting();
    private boolean leaving;
    private final CropCleanup cleanup = new CropCleanup();
    private final CropLens lens = new CropLens();
    private BlockPos3 lastFeet;
    private int lastMoved;
    String error = "";

    static final class State {
        Map<String,String> zones = new LinkedHashMap<>();
        String goal;
        List<String> parents = List.of();
        Mode mode;
        boolean inherited;
        boolean statOnly, improve; // 读取旧版本存档
        int gr, ga, re, amount = 1;
    }

    private static final class Job {
        final CropDispatch.Job site;
        final Step step;
        final CropsNhAutoController worker;
        int lastVisit, priority, retryAt;
        boolean loaded, built, ready;

        Job(CropDispatch.Job site, CropLens lens) {
            worker = new CropsNhAutoController(lens);
            this.site = site;
            step = site.step();
        }
    }

    private final List<CropDispatch.Job> pending = new ArrayList<>();
    private final Map<BlockPos3,CropPlotState> live = new HashMap<>();
    private int ticks, nextSupplyCheck, nextInspection;
    private List<String> progress = List.of();

    List<String> progress() { return progress; }

    private void startJob(Minecraft mc, CropDispatch.Job site, CropSurvey survey) {
        Job job = new Job(site,lens);
        job.lastVisit = ticks;
        job.worker.beginStep(mc,site.step(),site.area(),survey.stock(),survey.goal(),state.mode == Mode.IMPROVE);
        jobs.add(job);
    }

    private void inspect(Minecraft mc) {
        live.clear();
        for (var job : jobs) {
            var z = job.step.field().zone();
            job.loaded = mc.theWorld.checkChunksExist(z.minX,z.y-2,z.minZ,z.maxX,z.y+1,z.maxZ);
            job.built = job.ready = false;
            job.priority = 0;
            if (!job.loaded || job.site.area() == null) continue;
            var area = job.site.area();
            for (var p : area.farmlandSoilPositions) {
                BlockPos3 pos = p.up();
                var plant = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
                if (plant != null) live.put(pos,plant);
            }
            job.priority = CropSites.priority(job.site,live);
            if (area.crossCropPositions.isEmpty()) continue;
            var plant = live.get(area.crossCropPositions.get(0));
            job.built = plant != null && (plant.crossCrop || !plant.isEmpty()) && !plant.weed;
            job.ready = plant != null && plant.mature && !plant.weed
                    && CropsNhPlanner.cropIdMatches(plant.cropId,job.step.target());
        }
        nextInspection = ticks + 10;
    }

    /** 预留按未种下的具体座位计算，不能借用同一块田另一组的活株。 */
    private void assignSeeds(Minecraft mc, CropSurvey survey) {
        Map<BlockPos3,CropPlotState> plots = new HashMap<>();
        Set<String> loaded = new HashSet<>();
        for (var field : survey.fields()) if (field.loaded()) {
            loaded.add(field.zone().id);
            for (var plot : field.plots()) plots.put(plot.pos,plot);
        }
        var allocation = CropSites.allocate(jobs.stream().map(job -> job.site).toList(),pending,
                survey.seeds(),loaded,plots);
        for (var site : allocation.start()) startJob(mc,site,survey);
        if (!allocation.start().isEmpty()) {
            Set<CropDispatch.Job> activated = Collections.newSetFromMap(new IdentityHashMap<>());
            activated.addAll(allocation.start());
            pending.removeIf(activated::contains);
        }
        for (Job job : jobs) {
            var own = CropSites.missing(job.site,plots);
            var worker = job.worker;
            worker.reserved.clear();
            worker.propagate.clear();
            for (String id : job.step.parents()) {
                String key = normalizeId(id);
                int count = allocation.booked().getOrDefault(key,0) - own.getOrDefault(key,0);
                if (count > 0) worker.reserved.put(key,count);
                if (allocation.multiply().contains(key)) worker.propagate.add(key);
            }
        }
        nextSupplyCheck = ticks + 40;
        nextInspection = ticks;
    }

    // 先照顾杂草、成熟子代和需要补架的位置。等待时间也计入优先级，避免远田一直排不上。
    private int chooseNext() {
        int next = current, best = Integer.MIN_VALUE;
        for (int offset = 1; offset <= jobs.size(); offset++) {
            int i = (current + offset) % jobs.size();
            Job job = jobs.get(i);
            if (!job.loaded || ticks < job.retryAt || job.worker.waitingForSupply()) continue;
            int score = job.priority * 20 + ticks - job.lastVisit;
            if (score > best) {
                best = score;
                next = i;
            }
        }
        return next;
    }

    private void report() {
        List<String> rows = new ArrayList<>();
        for (var z : zones) {
            int active = 0, built = 0, mature = 0, waiting = 0;
            boolean available = false;
            Set<String> tasks = new LinkedHashSet<>();
            for (var job : jobs) {
                if (!job.step.field().zone().id.equals(z.id)) continue;
                tasks.add(job.worker.getCurrentStageLabel());
                available |= job.loaded;
                if (job.site.area() == null || job.site.area().crossCropPositions.isEmpty()) continue;
                active++;
                if (job.built) built++;
                if (job.ready) mature++;
            }
            for (var site : pending) if (site.step().field().zone().id.equals(z.id)) waiting++;
            if (tasks.isEmpty() && waiting == 0) continue;
            rows.add(z.name + " · " + (tasks.isEmpty() ? "等待扩种" : String.join(" / ",tasks)));
            if (active + waiting > 0) rows.add("已启用 " + active + "/" + (active + waiting) + " · 已布架 " + built
                    + " · 成熟 " + mature + (waiting > 0 ? " · 待扩种 " + waiting : "")
                    + (!available && active > 0 ? " · 区块未加载" : ""));
        }
        progress = List.copyOf(rows);
    }

    static boolean hasSave() { return CropsFarmZoneStore.get().getBreeding(KEY) != null; }
    static void discard() { CropsFarmZoneStore.get().putBreeding(KEY, null); }

    boolean begin(List<CropsFarmZone> fields, String goal, Mode mode, int amount,
                  int gr, int ga, int re, List<String> parents) {
        state = new State();
        state.goal = CropsNhRegistryBridge.resolveCanonicalCropId(goal);
        state.mode = mode;
        if (parents != null && mode == Mode.SEED) {
            state.parents = parents.stream().filter(Objects::nonNull).filter(p -> !p.isBlank())
                    .map(CropsNhRegistryBridge::resolveCanonicalCropId).toList();
        }
        state.amount = Math.max(1,Math.min(64,amount));
        state.gr = gr;
        state.ga = ga;
        state.re = re;
        if (fields == null || state.goal.isEmpty()) return fail("请选择农田和目标");
        for (CropsFarmZone z : fields) {
            if (z == null || !z.isValid() || state.zones.containsKey(z.id)) return fail("农田无效或重复");
            state.zones.put(z.id, CropBreeding.bounds(z));
        }
        return start();
    }

    boolean resume() {
        try {
            state = JSON.fromJson(store.getBreeding(KEY), State.class);
            if (state == null || state.goal == null || state.goal.isEmpty() || state.zones == null)
                return fail("当前世界没有可恢复的育种任务");
            if (state.mode == null) state.mode = state.statOnly ? Mode.LEVEL : state.improve ? Mode.IMPROVE : Mode.SEED;
            // 旧任务里的 jobs 可能已失效。以当前农田为准，绝不把上次预期的产出计入库存。
            return start();
        } catch (RuntimeException ex) {
            cancel();
            return fail("无法恢复育种任务，请重新选择农田");
        }
    }

    private boolean start() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || !CropsNhAutoController.isAvailable())
            return fail("当前世界不可用或未加载 CropsNH");
        if (!CropFooting.alive(mc)) return fail("请先复活再开始育种");
        if (state.zones.isEmpty() || world.isEmpty()) return fail("请先在当前世界登记农田");
        if (CropsNhRegistryBridge.getAllRegisteredCropRecords().stream().noneMatch(
                c -> CropsNhPlanner.cropIdMatches(c.id,state.goal))) return fail("未找到已注册作物 " + state.goal);
        for (Map.Entry<String,String> e : state.zones.entrySet()) {
            CropsFarmZone z = store.getZone(e.getKey());
            if (z == null || !z.isValid() || !CropBreeding.bounds(z).equals(e.getValue()))
                return fail("农田已删除或边界变化，请重新选择");
            for (CropsFarmZone other : zones) if (CropBreeding.overlap(other,z)) return fail("所选农田存在重叠");
            zones.add(z);
        }
        if (!planWave(mc)) return false;
        NavigationEngine.get().cancel();
        // 农田外要能上下仓库台阶。寻路和按键共用同一份田界，不在工作线程读取世界。
        var selected = List.copyOf(zones);
        NavigationEngine.get().setWalkArea((x,y,z) -> {
            for (var field : selected) if (field.containsXZ(x,z) && Math.abs(y-field.y) <= 1) return true;
            return false;
        });
        store.putBreeding(KEY, JSON.toJson(state));
        return true;
    }

    private boolean planWave(Minecraft mc) {
        var goal = new CropBreeding.StatGoal(state.gr,state.ga,state.re);
        CropSurvey survey = CropSurvey.capture(mc,zones,goal);
        if (CropsNhRegistryBridge.machineGrowthOnly(state.goal)
                && (state.mode != Mode.SEED || !survey.hasBag(state.goal)))
            return fail(CropsNhRegistryBridge.cropName(state.goal) + " 仅能在机器中生长");
        CropRoute route;
        if (state.parents != null && !state.parents.isEmpty()) {
            var recipe = CropRoute.explicitRecipe(state.goal,state.parents,
                    CropsNhRegistryBridge.loadDeterministicMutations(),CropsNhRegistryBridge.loadMutationPools());
            if (recipe == null) return fail("指定亲本与目标的田间配方不匹配");
            Set<String> missing = new LinkedHashSet<>(state.parents);
            missing.removeAll(survey.owned());
            route = new CropRoute(List.of(recipe),missing);
        } else route = state.inherited ? survey.normalRoute(state.goal,state.mode) : survey.route(state.goal,state.mode);
        CropDispatch dispatch = CropDispatch.check(mc,survey,route,state.goal,state.mode,state.amount);
        if (dispatch.jobs().isEmpty() && state.mode == Mode.IMPROVE && !route.steps().isEmpty()) {
            // 土壤、关键方块或亲本分布不允许走高属性路线时，保留原先能开工的方案。
            var fallback = survey.normalRoute(state.goal,state.mode);
            if (!fallback.equals(route)) dispatch = CropDispatch.check(mc,survey,fallback,state.goal,state.mode,state.amount);
        }
        pending.clear();
        for (var site : dispatch.jobs()) {
            if (site.extra()) pending.add(site);
            else startJob(mc,site,survey);
        }
        assignSeeds(mc,survey);
        inspect(mc);
        report();
        if (jobs.isEmpty()) {
            retry = RETRY_TICKS;
            error = "等待补齐 · " + String.join(" / ",dispatch.warnings());
        }
        current = slice = 0;
        return true;
    }

    private boolean fail(String msg) { error = msg; return false; }
    CropsNhAutoController worker() { return jobs.isEmpty() ? null : jobs.get(current).worker; }
    boolean improve() { return state.mode == Mode.IMPROVE; }
    String status() {
        if (leaving) return footing.status();
        if (cleanup.busy()) return cleanup.status;
        if (jobs.isEmpty()) return error;
        return "[" + worker().getActiveZone().name + " " + (current+1) + "/" + jobs.size() + "] " + worker().getStatusText();
    }

    void cancel() {
        cleanup.cancel(Minecraft.getMinecraft());
        NavigationEngine.get().input().setCarefulWalk(false);
        NavigationEngine.get().setWalkArea(null);
        for (Job job : jobs) job.worker.stop();
        jobs.clear();
        pending.clear();
    }

    boolean tick(Minecraft mc) {
        if (!world.equals(store.worldId())) return fail("世界或维度已变化，已暂停育种");
        if (!CropFooting.alive(mc)) return fail("角色已死亡，育种已暂停，复活后可恢复");
        footing.inspect(mc,zones);
        leaving = footing.leave(mc, jobs.isEmpty() || worker().canYield());
        if (leaving) {
            footing.protect();
            return true;
        }
        boolean active = advance(mc);
        if (active) footing.protect();
        return active;
    }

    private boolean advance(Minecraft mc) {
        for (var entry : state.zones.entrySet()) {
            CropsFarmZone z = store.getZone(entry.getKey());
            if (z == null || !entry.getValue().equals(CropBreeding.bounds(z))) return fail("农田已删除或修改，已暂停");
        }
        if (cleanup.busy() || jobs.isEmpty() || worker().canYield()) {
            switch (cleanup.tick(mc,zones)) {
                case WORKING -> { return true; }
                case PAUSE -> { return fail(cleanup.status); }
                case REPLAN -> {
                    for (Job old : jobs) old.worker.stop();
                    jobs.clear();
                    NavigationEngine.get().cancel();
                    return planWave(mc);
                }
                case CLEAR -> {}
            }
        }
        if (jobs.isEmpty()) return --retry > 0 || planWave(mc);
        ticks++;
        for (var other : jobs) if (other != jobs.get(current)) other.worker.advanceSupplyWait();
        // 原本满员的田也可能丢失一株亲本；重新分配后，邻田才会代为扩种。
        if (ticks >= nextSupplyCheck && worker().canYield() && (jobs.size() > 1 || !pending.isEmpty()
                || jobs.stream().anyMatch(job -> !job.worker.propagate.isEmpty() || !job.worker.reserved.isEmpty()))) {
            assignSeeds(mc,CropSurvey.capture(mc,zones,new CropBreeding.StatGoal(state.gr,state.ga,state.re)));
        }
        if (ticks >= nextInspection) {
            inspect(mc);
            report();
        }
        Job job = jobs.get(current);
        CropsNhAutoController w = job.worker;
        w.tick(mc);
        if (!w.isActive()) {
            error = w.getStatusText();
            NavigationEngine.get().cancel();
            jobs.remove(current);
            current = slice = 0;
            nextInspection = nextSupplyCheck = ticks;
            if (!w.completed) {
                if (jobs.isEmpty()) return false;
                if (jobs.stream().noneMatch(other -> sameTask(job.step,other.step)))
                    pending.removeIf(site -> sameTask(job.step,site.step()));
                return true;
            }
            // 同配方的多个位置共用收种目标，达标后不再派人去建尚未使用的副本。
            pending.removeIf(site -> sameTask(job.step,site.step()));
            jobs.removeIf(other -> {
                if (!sameTask(job.step,other.step)) return false;
                other.worker.stop();
                return true;
            });
            if (state.mode == Mode.IMPROVE && job.step.work() == Work.CROSS
                    && CropsNhPlanner.cropIdMatches(job.step.target(),state.goal)) {
                state.inherited = true;
                store.putBreeding(KEY,JSON.toJson(state));
            }
            if (CropsNhPlanner.cropIdMatches(job.step.target(),state.goal)
                    && (job.step.work() == Work.LEVEL || state.mode == Mode.SEED || state.mode == Mode.BULK)) {
                discard();
                return false;
            }
            if (jobs.isEmpty()) return planWave(mc);
        } else if (jobs.size() > 1 && w.canYield()) {
            // 远田还在接近时不要到时就折返。卡住、抵达或超时后仍可交给下一块田。
            slice++;
            if (!w.yieldField && NavigationEngine.get().isBusy()) {
                BlockPos3 feet = com.rtsforeman.legacy.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                if (slice == 1 || !feet.equals(lastFeet)) {
                    lastMoved = ticks;
                    lastFeet = feet;
                }
                if (ticks - lastMoved < 60 && slice < 600) return true;
            } else lastFeet = null;
            if (w.yieldField || slice >= 100 || (slice >= 8 && ticks % 10 == 0 && job.priority < 3
                    && jobs.stream().anyMatch(o -> o.priority >= 3 && o.retryAt <= ticks))) {
                job.lastVisit = ticks;
                if (w.yieldField) job.retryAt = ticks + 20;
                int next = chooseNext();
                if (next != current) NavigationEngine.get().cancel();
                current = next;
                slice = 0;
            }
        }
        return true;
    }

    private static boolean sameTask(Step a, Step b) {
        return a.work() == b.work() && CropsNhPlanner.cropIdMatches(a.target(),b.target());
    }
}
