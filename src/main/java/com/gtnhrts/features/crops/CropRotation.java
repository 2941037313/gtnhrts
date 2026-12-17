package com.gtnhrts.features.crops;

import com.google.gson.Gson;
import com.gtnhrts.features.crops.CropPageState.Mode;
import com.gtnhrts.features.crops.CropSchedule.Step;
import com.gtnhrts.features.crops.CropSchedule.Work;
import com.gtnhrts.navigation.NavigationEngine;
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
    String error = "";

    static final class State {
        Map<String,String> zones = new LinkedHashMap<>();
        String goal;
        List<String> parents = List.of();
        Mode mode;
        boolean statOnly, improve; // 读取旧版本存档
        int gr, ga, re, amount = 1;
    }

    private record Job(Step step, CropsNhAutoController worker) {}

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
        store.putBreeding(KEY, JSON.toJson(state));
        return true;
    }

    private boolean planWave(Minecraft mc) {
        CropSurvey survey = CropSurvey.capture(mc,zones);
        if (CropsNhRegistryBridge.machineGrowthOnly(state.goal)
                && (state.mode != Mode.SEED || !survey.seeds().containsKey(state.goal)))
            return fail(CropsNhRegistryBridge.cropName(state.goal) + " 仅能在机器中生长");
        CropRoute route;
        if (state.parents != null && !state.parents.isEmpty()) {
            var recipe = CropRoute.explicitRecipe(state.goal,state.parents,
                    CropsNhRegistryBridge.loadDeterministicMutations(),CropsNhRegistryBridge.loadMutationPools());
            if (recipe == null) return fail("指定亲本与目标的田间配方不匹配");
            Set<String> missing = new LinkedHashSet<>(state.parents);
            missing.removeAll(survey.owned());
            route = new CropRoute(List.of(recipe),missing);
        } else route = survey.route(state.goal,state.mode);
        CropDispatch dispatch = CropDispatch.check(mc,survey,route,state.goal,state.mode,state.amount);
        for (var work : dispatch.jobs()) {
            CropsNhAutoController worker = new CropsNhAutoController();
            worker.beginStep(mc,work.step(),work.area(),survey.stock(),state.gr,state.ga,state.re);
            jobs.add(new Job(work.step(),worker));
        }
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
        if (jobs.isEmpty()) return error;
        return "[" + worker().getActiveZone().name + " " + (current+1) + "/" + jobs.size() + "] " + worker().getStatusText();
    }

    void cancel() {
        NavigationEngine.get().input().setCarefulWalk(false);
        for (Job job : jobs) job.worker.stop();
        jobs.clear();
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
        if (jobs.isEmpty() && --retry > 0) return true;
        for (var entry : state.zones.entrySet()) {
            CropsFarmZone z = store.getZone(entry.getKey());
            if (z == null || !entry.getValue().equals(CropBreeding.bounds(z))) return fail("农田已删除或修改，已暂停");
        }
        if (jobs.isEmpty()) return planWave(mc);
        Job job = jobs.get(current);
        CropsNhAutoController w = job.worker;
        if (slice == 0) {
            w.reserved.clear();
            for (Job other : jobs) {
                if (other == job) continue;
                var plots = CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,other.worker.getActiveZone());
                for (String id : new LinkedHashSet<>(other.step.parents())) {
                    if (!CropSeedBank.hasPlant(plots,id))
                        w.reserved.merge(CropsNhPlanner.normalizeId(id),1,Integer::sum);
                }
            }
        }
        w.tick(mc);
        if (!w.isActive()) {
            error = w.getStatusText();
            NavigationEngine.get().cancel();
            jobs.remove(current);
            current = slice = 0;
            if (!w.completed) return !jobs.isEmpty();
            if (CropsNhPlanner.cropIdMatches(job.step.target(),state.goal)
                    && (job.step.work() == Work.LEVEL || state.mode == Mode.SEED || state.mode == Mode.BULK)) {
                discard();
                return false;
            }
            if (jobs.isEmpty()) return planWave(mc);
        } else if (jobs.size() > 1 && (++slice >= 160 || w.yieldField) && w.canYield()) {
            NavigationEngine.get().cancel();
            current = (current + 1) % jobs.size();
            slice = 0;
        }
        return true;
    }
}
