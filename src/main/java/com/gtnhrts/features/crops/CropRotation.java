package com.gtnhrts.features.crops;

import com.gtnhrts.world.StationRegistry;

import com.google.gson.Gson;
import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.features.crops.CropsNhPlanner.Mode;
import com.gtnhrts.navigation.NavigationEngine;
import net.minecraft.client.Minecraft;
import java.util.*;

/** 同一目标的独立前置分给不同的田。等待生长时交出玩家，容器、拾取、建田操作不可抢占。 */
final class CropRotation {
    private static final Gson JSON = new Gson();
    private static final String KEY = "rotation";
    private final CropsFarmZoneStore store = CropsFarmZoneStore.get();
    private final String world = store.worldId();
    private final List<CropsNhAutoController> workers = new ArrayList<>();
    private final List<CropsFarmZone> zones = new ArrayList<>();
    private State state;
    private int current;
    private int slice;
    String error = "";

    static final class State {
        Map<String,String> zones = new LinkedHashMap<>();
        String goal;
        boolean statOnly, improve;
        int gr, ga, re;
        List<Job> jobs = new ArrayList<>();
    }

    static final class Job {
        String zone, target, pool;
        boolean intermediate, stat, random;
        List<String> parents;
        Job(CropsFarmZone z, String target, boolean stat, CropMutationEdge e) {
            this.zone = z.id;
            this.target = target;
            this.stat = stat;
            intermediate = e != null;
            if (e != null) {
                parents = e.parents;
                pool = e.poolName;
                random = e.poolMutation;
            }
        }
    }

    static boolean hasSave() { return CropsFarmZoneStore.get().getBreeding(KEY) != null; }
    static void discard() { CropsFarmZoneStore.get().putBreeding(KEY, null); }

    boolean begin(List<CropsFarmZone> fields, String goal, boolean stat, boolean improve, int gr, int ga, int re) {
        state = new State();
        state.goal = CropsNhRegistryBridge.resolveCanonicalCropId(goal);
        state.statOnly = stat;
        state.improve = improve;
        state.gr = gr;
        state.ga = ga;
        state.re = re;
        if (fields == null || state.goal.isEmpty()) return fail("请选择农田和目标");
        for (CropsFarmZone z : fields) {
            if (z == null || !z.isValid() || state.zones.containsKey(z.id)) return fail("农田无效或重复");
            state.zones.put(z.id, CropBreeding.bounds(z));
        }
        return validate() && planWave();
    }

    boolean resume() {
        try {
            state = JSON.fromJson(store.getBreeding(KEY), State.class);
            if (state == null || state.goal == null || state.jobs == null || state.zones == null)
                return fail("当前世界没有可恢复的育种任务");
            if (!validate()) return false;
            return state.jobs.isEmpty() ? planWave() : launch();
        } catch (RuntimeException ex) {
            cancel();
            return fail("无法恢复育种任务，请重新选择农田");
        }
    }

    private boolean validate() {
        if (state.zones.isEmpty() || world.isEmpty()) return fail("请先在当前世界登记农田");
        for (Map.Entry<String,String> e : state.zones.entrySet()) {
            CropsFarmZone z = store.getZone(e.getKey());
            if (z == null || !z.isValid() || !CropBreeding.bounds(z).equals(e.getValue()))
                return fail("农田已删除或边界变化，请重新选择");
            for (CropsFarmZone other : zones) if (CropBreeding.overlap(other,z)) return fail("所选农田存在重叠");
            zones.add(z);
        }
        return true;
    }

    private boolean planWave() {
        if (!state.statOnly && zones.size() > 1) {
            CropsNhAutoController.MutationPlanSummary p = CropsNhAutoController.get().previewMutationPlan(state.goal, zones.get(0));
            if (!p.reachable) return fail(p.summaryText);
            if (p.chain.size() > 1) {
                // 只在主田使用已种下且没有库存的亲本。其他田必须能实际取到亲本。
                Set<String> stock = CropsNhRegistryBridge.findObtainableCropIdsFromStock(
                        StationRegistry.get().collectAvailableStock(Minecraft.getMinecraft().thePlayer));
                Set<String> portable = new HashSet<>();
                for (String id : stock) portable.add(CropsNhPlanner.normalizeId(id));
                for (String id : CropsNhAutoController.get().collectPlayerInventoryCrops(Minecraft.getMinecraft()))
                    portable.add(CropsNhPlanner.normalizeId(id));
                for (CropMutationEdge e : CropBreeding.ready(p.chain, p.ownedCrops, zones.size())) {
                    if (!state.jobs.isEmpty() && !e.parents.stream().allMatch(id -> portable.contains(CropsNhPlanner.normalizeId(id)))) continue;
                    state.jobs.add(new Job(zones.get(state.jobs.size()), e.outputCrop, false, e));
                }
            }
        }
        if (state.jobs.isEmpty()) state.jobs.add(new Job(zones.get(0), state.goal, state.statOnly, null));
        return launch();
    }

    private boolean launch() {
        current = 0;
        slice = 0;
        Set<String> assigned = new HashSet<>();
        for (Job j : state.jobs) {
            if (!state.zones.containsKey(j.zone) || !assigned.add(j.zone)) return fail("育种存档中的农田已失效");
            CropsNhAutoController w = new CropsNhAutoController();
            w.assigned = j.intermediate ? new CropMutationEdge(j.target,j.parents,j.random,j.pool,Collections.emptyList(),null) : null;
            w.setImprove(!j.intermediate && state.improve);
            if (!w.startAutoFarmInZone(store.getZone(j.zone), j.stat ? Mode.STAT_LEVEL : Mode.AUTO_MUTATE,
                    j.target, j.stat ? Collections.singletonList(j.target) : j.parents, state.gr, state.ga, state.re)) {
                return fail(w.getStatusText());
            }
            workers.add(w);
        }
        save();
        return true;
    }

    private void save() {
        if (world.equals(store.worldId())) store.putBreeding(KEY, JSON.toJson(state));
    }

    private boolean fail(String msg) { error = msg; return false; }
    CropsNhAutoController worker() { return workers.get(current); }
    String label() { return "[" + worker().getActiveZone().name + " " + (current+1) + "/" + workers.size() + "] "; }

    void cancel() {
        for (CropsNhAutoController w : workers) w.stop();
        workers.clear();
    }

    boolean tick(Minecraft mc) {
        if (!world.equals(store.worldId())) return fail("世界或维度已变化，已暂停育种");
        CropsNhAutoController w = worker();
        Job job = state.jobs.get(current);
        CropsFarmZone z = store.getZone(job.zone);
        if (z == null || !CropBreeding.bounds(z).equals(state.zones.get(job.zone))) return fail("农田已删除或修改，已暂停");
        if (workers.size() > 1 && slice == 0) {
            // 只给尚未种下该亲本的其他农田预留一颗。当前田至少可先种一株，再用园艺铲补出共享亲本。
            w.reserved.clear();
            for (CropsNhAutoController other : workers) {
                if (other == w || other.assigned == null) continue;
                List<CropsNhPlanner.CropPlotState> plots = CropsNhAutoController.scanFarmPlotsInZone(mc.theWorld,other.getActiveZone());
                for (String id : new LinkedHashSet<>(other.assigned.parents)) {
                    if (!CropSeedBank.hasPlant(plots,id))
                        w.reserved.merge(CropsNhPlanner.normalizeId(id),1,Integer::sum);
                }
            }
        } else if (workers.size() == 1) w.reserved.clear();
        w.tick(mc);
        if (w.getMode() == Mode.STAT_LEVEL && !job.stat) {
            job.stat = true;
            save();
        }
        if (!w.isActive()) {
            error = w.getStatusText();
            if (!w.completed) return false;
            NavigationEngine.get().cancel();
            workers.remove(current);
            state.jobs.remove(current);
            current = 0;
            slice = 0;
            if (!job.intermediate) {
                discard();
                return false;
            }
            save();
            if (workers.isEmpty()) return planWave();
        } else if (workers.size() > 1 && (++slice >= 160 || w.yieldField) && w.canYield()) {
            NavigationEngine.get().cancel();
            current = (current + 1) % workers.size();
            slice = 0;
        }
        return true;
    }
}
