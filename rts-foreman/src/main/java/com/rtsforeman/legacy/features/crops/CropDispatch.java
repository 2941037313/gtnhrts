package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropSchedule.Step;
import com.rtsforeman.legacy.features.crops.CropSchedule.Work;
import com.rtsforeman.legacy.features.crops.CropsFarmBuilderPlanner.FarmLayout;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController.MutationPlanSummary;

import java.util.*;

import static com.rtsforeman.legacy.features.crops.CropsNhPlanner.cropIdMatches;
import static com.rtsforeman.legacy.features.crops.CropsNhRegistryBridge.cropName;

/** 在客户端核对本轮每个位置。预览和开工共用，不修改世界、不发包。 */
record CropDispatch(List<Job> jobs, List<String> warnings) {
    record Job(Step step, FarmLayout area, boolean extra) {
        Job(Step step, FarmLayout area) { this(step,area,false); }
    }

    static CropDispatch check(Minecraft mc, CropSurvey survey, CropRoute route, String target,
                              CropPageState.Mode mode, int amount) {
        Map<Step, Job> possible = new HashMap<>();
        Set<String> issues = new LinkedHashSet<>();
        CropSchedule.Wave wave = new CropSchedule(survey.fields(),survey.seeds(),survey::hasBag)
                .next(route,target,mode,amount,step -> {
                    boolean fromStorage = step.work() == Work.COLLECT && step.field().count(step.target()) == 0;
                    boolean have = step.work() != Work.LEVEL && step.work() != Work.CROSS && CropSeedBank.bags(mc,step.target(),null) >= step.quantity();
                    if (fromStorage || have) {
                        possible.put(step,new Job(step,null));
                        return true;
                    }
                    CropBed bed = new CropBed(mc.theWorld,step,survey.stock());
                    FarmLayout area = bed.choose();
                    if (area == null) {
                        issues.add(bed.problem());
                        return false;
                    }
                    // 同田的亲本未必能围住同一个中心。独苗离得太远时先取一袋，保留原株。
                    String parent = remoteParent(step,area.parentCropPositions,survey.seeds());
                    if (parent != null) {
                        Step collect = new Step(step.field(),Work.MULTIPLY,parent,null,1);
                        CropBed source = new CropBed(mc.theWorld,collect,survey.stock());
                        FarmLayout plant = source.choose();
                        if (plant == null) {
                            issues.add(source.problem());
                            return false;
                        }
                        possible.put(step,new Job(collect,plant));
                    } else possible.put(step,new Job(step,area));
                    return true;
                });
        List<Job> jobs = wave.jobs().stream().map(possible::get).toList();
        if (!jobs.isEmpty()) issues.clear();
        for (String note : wave.waiting()) {
            if (note.startsWith("缺亲本 ")) note = "缺亲本 " + cropName(note.substring(4));
            if (issues.isEmpty() || !note.startsWith("等待可用")) issues.add(note);
        }
        return new CropDispatch(CropSites.expand(survey.fields(),jobs,
                step -> new CropBed(mc.theWorld,step,survey.stock()).additionalSites()),List.copyOf(issues));
    }

    MutationPlanSummary describe(Minecraft mc, MutationPlanSummary plan) {
        Set<String> messages = new LinkedHashSet<>(plan.warnings);
        if (plan.reachable) messages.addAll(warnings);
        List<String> details = new ArrayList<>();
        int sticks = 0;
        Set<BlockPos3> water = new HashSet<>();
        Map<String,Integer> counts = new LinkedHashMap<>();
        boolean collect = false;
        for (Job job : jobs) {
            if (job.area == null) continue;
            collect = true;
            if (job.step.work() == Work.COLLECT || job.step.work() == Work.MULTIPLY
                    && job.step.field().count(job.step.target())>0) continue;
            var area = job.area;
            if (!area.crossCropPositions.isEmpty()) {
                counts.merge(area.zone.name + " · " + cropName(job.step.target()),1,Integer::sum);
            }
            for (BlockPos3 soil : area.farmlandSoilPositions) {
                BlockPos3 pos = soil.offset(0,1,0);
                var plant = CropsNhRegistryBridge.readPlotState(pos,mc.theWorld.getTileEntity(pos.x,pos.y,pos.z));
                if (plant == null) sticks++;
                if (area.crossCropPositions.contains(pos) && (plant == null || !plant.crossCrop)) sticks++;
            }
            water.addAll(area.waterPits);
        }
        counts.forEach((name,n) -> details.add(name + " · 可用杂交位 " + n));
        if (!counts.isEmpty()) details.add("种子不足时先扩繁，再分批启用空位");
        if (collect) {
            int held = 0;
            boolean hasSpade = false, hasLens = false;
            for (var item : mc.thePlayer.inventory.mainInventory) {
                if (CropsFarmBuilderAction.isCropStickStack(item)) held += item.stackSize;
                if (CropsNhRegistryBridge.isSpade(item)) hasSpade = true;
                if (CropsNhRegistryBridge.isPlantLens(item)) hasLens = true;
            }
            if (sticks > 0) details.add("铺满需补作物架 ×" + sticks + " · 背包 ×" + held);
            if (!water.isEmpty()) details.add("需补水 ×" + water.size() + " 处");
            if (!hasSpade) details.add("收种需要园艺铲，将尝试从仓储补充");
            if (!hasLens) details.add("会尝试从仓储取植物透镜，缺少时仍收种但可能未鉴定");
        }
        details.addAll(plan.details);
        String title = messages.isEmpty() ? plan.summaryText : messages.iterator().next();
        return new MutationPlanSummary(plan.targetCrop,plan.reachable,plan.alreadyOwned,plan.chain,plan.ownedCrops,
                plan.requiredSubSoils,plan.step0SnipePlan,title,details,List.copyOf(messages));
    }

    static String remoteParent(Step step, List<BlockPos3> seats, Map<String,Integer> seeds) {
        if (step.work() != Work.CROSS && step.work() != Work.LEVEL) return null;
        for (int i=0; i<seats.size(); i++) {
            String id = step.parents().get(i);
            if (seeds.getOrDefault(id,0) > 0 || step.field().count(id) == 0) continue;
            boolean usable = false;
            for (int j=0; j<seats.size(); j++) {
                BlockPos3 seat = seats.get(j);
                if (!cropIdMatches(id,step.parents().get(j))) continue;
                for (var p : step.field().plots()) {
                    if (seat.equals(p.pos) && p.usablePlant() && cropIdMatches(id,p.cropId)) usable = true;
                }
            }
            if (!usable) return id;
        }
        return null;
    }
}
