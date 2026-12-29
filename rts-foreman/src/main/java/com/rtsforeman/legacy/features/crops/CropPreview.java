package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropPageState.Mode;
import com.rtsforeman.legacy.features.crops.CropSchedule.Work;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController.MutationPlanSummary;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropMutationEdge;
import com.rtsforeman.legacy.production.recipe.ItemKey;

import java.util.*;

import static com.rtsforeman.legacy.features.crops.CropsNhRegistryBridge.*;

/** 只读快照。预览中的下一轮只用于解释依赖，绝不会把预计产出写入种子库。 */
final class CropPreview {
    private final CropSurvey survey;
    private final String goal;
    private final Mode mode;
    private final int amount;
    private final List<String> lines = new ArrayList<>();
    private final Set<ItemKey> keys = new LinkedHashSet<>();

    CropPreview(CropSurvey survey, String goal, Mode mode, int amount) {
        this.survey = survey;
        this.goal = goal;
        this.mode = mode;
        this.amount = amount;
    }

    private String name(String id) { return cropName(id); }

    MutationPlanSummary describe() {
        CropRoute route = survey.route(goal,mode);
        var first = new CropSchedule(survey.fields(),survey.seeds(),survey::hasBag).next(route,goal,mode,amount);
        boolean have = survey.owned().stream().anyMatch(id -> CropsNhPlanner.cropIdMatches(id,goal));
        if (machineGrowthOnly(goal) && !(survey.hasBag(goal) && mode == Mode.SEED)) {
            String reason = name(goal) + " 仅能在机器中生长，无法使用农田培育";
            return new MutationPlanSummary(goal,false,have,List.of(),survey.owned(),List.of(),
                    null,reason,List.of(),List.of(reason));
        }
        boolean needsSeed = !have && (mode == Mode.BULK || mode == Mode.LEVEL);
        List<String> warnings = new ArrayList<>();
        if (needsSeed) warnings.add("缺少 " + name(goal) + " 原种，先选「获取新品种」");
        for (String id : route.missing()) {
            if (route.steps().isEmpty() && CropsNhPlanner.cropIdMatches(id,goal))
                warnings.add("暂无可用的田间路线，请补充 " + name(goal) + " 原种或同池亲本");
            else {
                List<ItemKey> alt = getAlternateSeedKeys(id);
                String hint = alt.isEmpty() || alt.get(0).displayName.equals(name(id)) ? ""
                        : "，可用 " + alt.get(0).displayName;
                warnings.add("缺亲本 · " + name(id) + hint);
            }
        }
        for (String note : first.waiting()) {
            if (!note.startsWith("缺亲本 ") && !note.startsWith("缺少原种 ")) warnings.add(note);
        }
        if (mode == Mode.IMPROVE && survey.goal() != null && !route.steps().isEmpty()) {
            var last = route.steps().get(route.steps().size()-1);
            var avg = CropInheritance.from(survey,survey.goal()).predict(last.parents);
            if (avg != null) lines.add("优先选亲本 · 属性均值 " + avg[0]+"/"+avg[1]+"/"+avg[2]+"，实际子代会波动");
        }
        if (mode == Mode.IMPROVE || mode == Mode.LEVEL) lines.add("有肥料或浇水壶时自动养护，缺少也可继续");
        rounds(route);
        Set<String> ingredients = new LinkedHashSet<>();
        for (CropMutationEdge edge : route.steps()) ingredients.addAll(edge.parents);
        if (have) ingredients.add(goal);
        for (String id : ingredients) {
            List<String> places = new ArrayList<>();
            int n = survey.seeds().getOrDefault(id,0);
            if (n > 0) places.add("背包或仓储 ×" + n);
            for (var f : survey.fields()) if (f.count(id) > 0) places.add(f.zone().name + " ×" + f.count(id) + " 株");
            if (!places.isEmpty()) lines.add(name(id) + " · " + String.join(" / ",places));
        }
        int index = 0;
        for (CropMutationEdge edge : route.steps()) {
            String kind = "固定杂交";
            if (edge.poolMutation) {
                String label = net.minecraft.util.StatCollector.translateToLocal(edge.poolName);
                if (label.equals(edge.poolName)) label = label.substring(label.lastIndexOf('.')+1);
                kind = "突变池 · " + label;
            }
            lines.add("#" + ++index + "  " + name(edge.outputCrop) + " · " + kind);
            lines.add("  " + (edge.parents.size() == 2 && edge.parents.get(0).equals(edge.parents.get(1))
                    ? name(edge.parents.get(0)) + " × 2 株" : String.join(" + ",edge.parents.stream().map(this::name).toList())));
            if (edge.poolMutation) lines.add("  随机产出，需要重复尝试");
        }
        lines.add("种植条件 · 从作物架向下数");
        for (var edge : route.steps()) {
            conditions(edge.outputCrop,edge.poolMutation ? List.of() : edge.parents);
            ingredients.remove(edge.outputCrop);
        }
        if (route.steps().isEmpty()) ingredients.add(goal);
        for (String id : ingredients) conditions(id,List.of());
        if (mode == Mode.SEED && have && !survey.hasBag(goal) && survey.planted().stream().noneMatch(id -> CropsNhPlanner.cropIdMatches(id,goal)))
            lines.add("只有替代种，先种植再收取种子袋");
        if (!survey.hasBag(goal) || mode != Mode.SEED) {
            lines.add("准备作物架和园艺铲。");
            lines.add("低抗性植株可能要多次收种，强化园艺铲的掉种数量与抗性相关。");
        }
        boolean reachable = route.missing().isEmpty() && !needsSeed && (have || !route.steps().isEmpty());
        String summary;
        if (!warnings.isEmpty()) summary = warnings.get(0);
        else if (have && route.steps().isEmpty()) summary = "已找到 " + name(goal) + " · " + mode.label;
        else summary = route.steps().size() + " 步杂交 · " + survey.fields().size() + " 块田 · " + mode.label;
        CrossSlotSnipePlan setup = null;
        if (!route.steps().isEmpty()) {
            var e = route.steps().get(0);
            setup = computeOptimalCrossSlotPlan(e.outputCrop,e.parents,e.poolMutation,e.poolName,survey.stock());
        }
        return new MutationPlanSummary(goal,reachable,have,route.steps(),survey.owned(),
                List.copyOf(keys),setup,summary,lines,warnings);
    }

    private void conditions(String id,List<String> parents) {
        var soil = getBestAvailableSoilSpecForCrop(id,survey.stock());
        String soilName = soil.needsHoe ? "耕地" : soil.isDirtBased() ? "泥土" : soil.soilBlock.displayName;
        String below = "不限";
        if (needsSubSoil(id,parents)) {
            List<ItemKey> options = getRequiredSubSoilsForCropAndMutation(id,parents);
            keys.addAll(options);
            below = options.isEmpty() ? "请核对 NEI" : options.get(0).displayName + (options.size() > 1 ? "等" : "");
        }
        int[] light = getLightRangeForCrop(id);
        lines.add(name(id) + " · Y-1 " + soilName + " · Y-2 " + below
                + (light[0] > 0 || light[1] < 15 ? " · 光照 " + light[0] + "–" + light[1] : ""));
    }

    private void rounds(CropRoute route) {
        Map<String,Integer> simulated = new LinkedHashMap<>(survey.seeds());
        for (int round = 1; round <= route.steps().size() * 4 + 2; round++) {
            boolean roundHasBag = round > 1;
            var wave = new CropSchedule(survey.fields(),simulated,id -> roundHasBag || survey.hasBag(id)).next(route,goal,mode,amount);
            if (wave.jobs().isEmpty()) break;
            boolean advanced = false;
            for (var step : wave.jobs()) {
                String job = switch (step.work()) {
                    case COLLECT -> "取种";
                    case CROSS -> step.recipe().poolMutation ? "突变" : "固定";
                    case MULTIPLY -> "扩种";
                    case LEVEL -> "提属性";
                };
                lines.add("第 " + round + " 轮 · " + step.field().zone().name + " · " + job + " "
                        + name(step.target()) + (step.quantity() > 1 ? " ×" + step.quantity() : ""));
                if (step.work() == Work.LEVEL || step.work() == Work.COLLECT) continue;
                if (simulated.getOrDefault(step.target(),0) < step.quantity()) {
                    simulated.put(step.target(),step.quantity());
                    advanced = true;
                }
                if (CropsNhPlanner.cropIdMatches(step.target(),goal) && mode != Mode.IMPROVE) return;
            }
            if (!advanced) break;
        }
    }
}
