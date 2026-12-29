package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropMutationEdge;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner.CropPlotState;

import java.util.*;

import static com.rtsforeman.legacy.features.crops.CropsNhPlanner.normalizeId;

/** 一轮只分配已具备前置的步骤。后续轮次是预览，实际派发必须重新核对实物。 */
final class CropSchedule {
    enum Work { CROSS, MULTIPLY, COLLECT, LEVEL }
    record Field(CropsFarmZone zone, List<CropPlotState> plots, boolean loaded) {
        Field {
            plots = List.copyOf(plots);
        }
        int count(String crop) {
            int n = 0;
            for (CropPlotState p : plots)
                if (p.usablePlant() && CropsNhPlanner.cropIdMatches(crop, p.cropId)) n++;
            return n;
        }
    }

    record Step(Field field, Work work, String target, CropMutationEdge recipe, int quantity) {
        List<String> parents() {
            if (work == Work.LEVEL) return List.of(target,target);
            return recipe == null ? List.of(target) : recipe.parents;
        }
    }

    record Wave(List<Step> jobs, List<String> waiting) {
        Wave {
            jobs = List.copyOf(jobs);
            waiting = List.copyOf(waiting);
        }
    }

    /** 只统计可以搬动的实物。地里的植株必须在原田使用或先取种。 */
    private final List<Field> fields;
    private final Map<String,Integer> portable;
    private final List<String> notes = new ArrayList<>();

    private final java.util.function.Predicate<String> hasBag;

    CropSchedule(List<Field> fields, Map<String,Integer> portable) {
        this(fields, portable, id -> true);
    }

    CropSchedule(List<Field> fields, Map<String,Integer> portable, java.util.function.Predicate<String> hasBag) {
        this.hasBag = hasBag;
        this.fields = fields.stream().filter(Field::loaded).toList();
        this.portable = new LinkedHashMap<>();
        portable.forEach((k,v) -> this.portable.merge(normalizeId(k), v, Math::max));
        for (Field f : fields) if (!f.loaded) notes.add(f.zone.name + " · 等待区块加载");
    }

    private int stock(String id) {
        return portable.getOrDefault(normalizeId(id),0);
    }

    private Field growing(String id) {
        for (Field f : fields) if (f.count(id) > 0) return f;
        return null;
    }

    private boolean known(String id) {
        return stock(id) > 0 || growing(id) != null;
    }

    Wave next(CropRoute route, String goal, CropPageState.Mode mode, int amount) {
        return next(route,goal,mode,amount,step -> true);
    }

    /** check 由客户端提供，逐个试排，优先复用已种下的亲本。失败的布局不预扣种子。 */
    Wave next(CropRoute route, String goal, CropPageState.Mode mode, int amount,
              java.util.function.Predicate<Step> check) {
        if (fields.isEmpty()) {
            if (notes.isEmpty()) notes.add("请先框选农田");
            return new Wave(List.of(),notes);
        }
        boolean inherit = mode == CropPageState.Mode.IMPROVE && route.inherit();
        if (known(goal) && !inherit) {
            Work kind = switch (mode) {
                // 只有原版替代种时，先种出一株再用铲子收取真正的种子袋。
                case SEED -> growing(goal) != null || hasBag.test(goal) ? Work.COLLECT : Work.MULTIPLY;
                case LEVEL, IMPROVE -> Work.LEVEL;
                case BULK -> Work.MULTIPLY;
            };
            return single(goal,kind,mode == CropPageState.Mode.BULK ? amount : 1,check);
        }
        if (mode == CropPageState.Mode.BULK || mode == CropPageState.Mode.LEVEL) {
            notes.add("缺少原种 " + goal + "，可先获取新品种");
            return new Wave(List.of(),notes);
        }
        for (String key : route.missing()) notes.add("缺亲本 " + key);
        List<Step> jobs = new ArrayList<>();
        Set<String> occupied = new HashSet<>();
        Map<String,Integer> booked = new LinkedHashMap<>();
        for (CropMutationEdge edge : route.steps()) {
            if (jobs.size() == fields.size()) break;
            boolean finalCross = inherit && CropsNhPlanner.cropIdMatches(edge.outputCrop,goal);
            if ((!finalCross && known(edge.outputCrop)) || !edge.parents.stream().allMatch(this::known)) continue;
            int demand = 0;
            for (CropMutationEdge child : route.steps()) {
                if (child.parents.stream().anyMatch(p -> CropsNhPlanner.cropIdMatches(p,edge.outputCrop))) demand++;
            }
            Set<String> parents = new LinkedHashSet<>(edge.parents);
            List<Field> choices = new ArrayList<>(fields);
            choices.removeIf(f -> occupied.contains(f.zone.id));
            choices.sort(Comparator.comparingLong(f -> parents.stream().filter(id -> f.count(id)==0).count()));
            String shortage = null;
            Step selected = null;
            for (Field f : choices) {
                String lacking = null;
                for (String parent : parents) {
                    if (f.count(parent) > 0) continue;
                    if (stock(parent) <= booked.getOrDefault(normalizeId(parent),0)) {
                        lacking = parent;
                        break;
                    }
                }
                if (lacking != null) {
                    if (shortage == null) shortage = lacking;
                    continue;
                }
                Step step = new Step(f,Work.CROSS,edge.outputCrop,edge,Math.max(1,Math.min(fields.size(),demand)));
                if (check.test(step)) { selected = step; break; }
            }
            if (selected == null) {
                if (shortage != null) {
                    // 已有种子总量不足才需要专门扩种，换田受阻不能反复催生已有的种子。
                    int count = 1 + booked.getOrDefault(normalizeId(shortage),0);
                    Wave supply = single(shortage,Work.MULTIPLY,count,check);
                    if (!supply.jobs().isEmpty()) return supply;
                }
                continue;
            }
            for (String id : parents) {
                if (selected.field.count(id)==0) booked.merge(normalizeId(id),1,Integer::sum);
            }
            occupied.add(selected.field.zone.id);
            jobs.add(selected);
        }
        if (jobs.isEmpty() && notes.isEmpty()) notes.add("等待可用亲本或合适的农田");
        return new Wave(jobs,notes);
    }

    private Wave single(String crop, Work kind, int amount, java.util.function.Predicate<Step> check) {
        List<Field> choices = new ArrayList<>(fields);
        choices.sort(Comparator.comparingInt(f -> -f.count(crop)));
        for (Field field : choices) {
            if (field.count(crop) == 0 && stock(crop) == 0) continue;
            Step step = new Step(field,kind,crop,null,amount);
            if (check.test(step)) return new Wave(List.of(step),notes);
        }
        return new Wave(List.of(),notes);
    }
}
