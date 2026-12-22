package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropSchedule.Step;
import com.gtnhrts.features.crops.CropSchedule.Work;
import com.gtnhrts.features.crops.CropsFarmBuilderPlanner.FarmLayout;
import com.gtnhrts.features.crops.CropsNhPlanner.CropPlotState;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

import java.util.*;

import static com.gtnhrts.features.crops.CropsNhRegistryBridge.*;

/**
 * 一个工作区只占本轮所需的格子。中心是双层架，亲本在同高度的四个正交邻格。
 * 用真实土壤、底块和现有植株比较布局，选好后整轮沿用同一组位置。
 */
final class CropBed {
    private static final int[][] SIDES = {{-1,0},{0,-1},{1,0},{0,1}};
    private final Map<BlockPos3,CropPlotState> plots = new HashMap<>();
    private final Map<String, Map<BlockPos3,Integer>> costs = new HashMap<>();
    private final Map<String, Integer> supplies = new HashMap<>();
    private final Map<String,CropsFarmBuilderPlanner.SoilSpec> soils = new HashMap<>();
    private final List<BlockPos3> pits;
    private final World world;
    private final Step step;
    private final CropsFarmZone zone;
    private final List<String> parents;
    private final Map<ItemKey,Integer> stock;
    private final Set<BlockPos3> water = new LinkedHashSet<>();
    private boolean expanding;
    private int bestCost = Integer.MAX_VALUE;
    private FarmLayout best;
    private String problem = "没有安全的种植位置，请检查占用和黑名单";

    CropBed(World world, Step step, Map<ItemKey,Integer> stock) {
        this.world = world;
        this.step = step;
        this.zone = step.field().zone();
        this.parents = step.parents();
        this.stock = stock;
        this.pits = CropsFarmBuilderPlanner.computeWaterPits(zone);
        for (CropPlotState plot : step.field().plots()) plots.put(plot.pos,plot);
        for (int x = zone.minX; x <= zone.maxX; x++) for (int z = zone.minZ; z <= zone.maxZ; z++) {
            Block soil = world.getBlock(x,zone.soilY(),z);
            if (soil.getMaterial() == net.minecraft.block.material.Material.water)
                water.add(new BlockPos3(x,zone.soilY(),z));
        }
    }

    String problem() { return best == null ? zone.name + " · " + problem : ""; }

    FarmLayout choose() {
        if (step.work() == Work.COLLECT || step.work() == Work.MULTIPLY) {
            for (CropPlotState p : plots.values()) {
                if (p.usablePlant() && CropsNhPlanner.cropIdMatches(p.cropId,step.target())) {
                    if (!PassiveBlacklistStore.get().isBlacklisted(p.pos)) {
                        offer(null,List.of(p.pos),p.mature ? 0 : 1);
                        if (p.mature) break;
                    }
                }
            }
            if (best != null || step.work() == Work.COLLECT) return best;
        }
        for (int x = zone.minX; x <= zone.maxX; x++) for (int z = zone.minZ; z <= zone.maxZ; z++) {
            BlockPos3 pos = new BlockPos3(x,zone.y,z);
            boolean single = step.work() == Work.MULTIPLY;
            int cost = cost(pos,step.target(),!single);
            if (cost < 0) continue;
            if (single) offer(null,List.of(pos),cost);
            else arrange(pos,new ArrayList<>(),cost);
        }
        return best;
    }

    record Choice(FarmLayout layout, int cost) {
        // 优先复用已建位置。代价相同时先排角落，避免先占中间而挡住多个可用的边角。
        private int edges() {
            var p = layout.crossCropPositions.get(0);
            var z = layout.zone;
            return (p.x == z.minX || p.x == z.maxX ? 1 : 0) + (p.z == z.minZ || p.z == z.maxZ ? 1 : 0);
        }

        static final Comparator<Choice> ORDER = Comparator.comparingInt(Choice::cost)
                .thenComparingInt(choice -> -choice.edges());
    }

    /** 每个中心只保留最合适的亲本排列，扫描一次即可选出多组互不干扰的位置。 */
    List<FarmLayout> additionalSites() {
        expanding = true;
        List<Choice> choices = new ArrayList<>();
        for (int x = zone.minX; x <= zone.maxX; x++) for (int z = zone.minZ; z <= zone.maxZ; z++) {
            BlockPos3 pos = new BlockPos3(x,zone.y,z);
            int cost = cost(pos,step.target(),true);
            if (cost < 0) continue;
            best = null;
            bestCost = Integer.MAX_VALUE;
            arrange(pos,new ArrayList<>(),cost);
            if (best != null) choices.add(new Choice(best,bestCost));
        }
        choices.sort(Choice.ORDER);
        return choices.stream().map(Choice::layout).toList();
    }

    private void arrange(BlockPos3 cross, List<BlockPos3> assigned, int cost) {
        if (cost >= bestCost) return;
        if (assigned.size() == parents.size()) {
            // 多余邻株会抢占固定配方或引入其他突变池。优先选没有杂株干扰的中心。
            for (int[] d : SIDES) {
                BlockPos3 p = cross.offset(d[0],0,d[1]);
                if (assigned.contains(p)) continue;
                CropPlotState extra = plots.get(p);
                if (extra == null && !zone.containsCropPos(p)) {
                    extra = readPlotState(p,world.getTileEntity(p.x,p.y,p.z));
                }
                String otherId = extra == null ? null : extra.cropId;
                if (extra != null && !extra.isEmpty() && !extra.weed
                        && parents.stream().noneMatch(id -> CropsNhPlanner.cropIdMatches(id,otherId))) {
                    problem = "杂交位旁有其他品种，请留出互不干扰的邻格";
                    return;
                }
            }
            offer(cross,assigned,cost);
            return;
        }
        String crop = parents.get(assigned.size());
        for (int[] d : SIDES) {
            BlockPos3 pos = cross.offset(d[0],0,d[1]);
            if (!zone.containsCropPos(pos) || assigned.contains(pos)) continue;
            int extra = cost(pos,crop,false);
            if (extra < 0) continue;
            assigned.add(pos);
            arrange(cross,assigned,cost+extra);
            assigned.remove(assigned.size()-1);
        }
    }

    private void offer(BlockPos3 cross,List<BlockPos3> assigned,int cost) {
        if (cost >= bestCost) return;
        List<BlockPos3> soil = new ArrayList<>();
        for (BlockPos3 p : assigned) soil.add(p.offset(0,-1,0));
        if (cross != null) soil.add(cross.offset(0,-1,0));
        List<BlockPos3> pits = new ArrayList<>();
        for (int i = 0; i < soil.size(); i++) {
            BlockPos3 s = soil.get(i);
            String id = i < assigned.size() ? parents.get(i) : step.target();
            if (cross == null && step.field().count(id)>0) continue;
            if (!soilFor(id).needsHoe
                    || world.getBlock(s.x,s.y,s.z) == Blocks.farmland || hydrated(s,water) || hydrated(s,pits)) continue;
            BlockPos3 pit = null;
            for (BlockPos3 candidate : this.pits) {
                if (soil.contains(candidate) || !near(s,candidate)
                        || !world.isAirBlock(candidate.x,candidate.y+1,candidate.z)
                        || PassiveBlacklistStore.get().isBlacklisted(candidate.offset(0,1,0))
                        || world.getBlock(candidate.x,candidate.y,candidate.z)==Blocks.bedrock
                        || PassiveBlacklistStore.get().isBlacklisted(candidate)
                        || world.getTileEntity(candidate.x,candidate.y,candidate.z) != null) continue;
                pit = candidate;
                break;
            }
            if (pit == null) { problem = "缺少安全水位，请先在田内供水"; return; }
            pits.add(pit);
            cost += 4;
        }
        if (cost >= bestCost) return;
        BlockPos3 first = assigned.get(0);
        best = new FarmLayout(zone,pits,soil,List.copyOf(assigned),cross == null ? List.of() : List.of(cross),
                (first.x+first.z)&1);
        bestCost = cost;
    }

    private static boolean near(BlockPos3 a, BlockPos3 b) {
        return Math.abs(a.x-b.x)<=4 && Math.abs(a.z-b.z)<=4;
    }

    private static boolean hydrated(BlockPos3 p, Collection<BlockPos3> water) {
        for (BlockPos3 w : water) if (near(p,w)) return true;
        return false;
    }

    private int cost(BlockPos3 p,String id,boolean cross) {
        return costs.computeIfAbsent((cross?"C":"P")+id, k -> new HashMap<>())
                .computeIfAbsent(p, pos -> inspect(pos,id,cross));
    }

    static String lightProblem(World world, BlockPos3 p, String id) {
        int[] range = getLightRangeForCrop(id);
        int light = world.getBlockLightValue(p.x,p.y,p.z);
        if (light >= range[0] && light <= range[1]) return "";
        return cropName(id) + " 光照 " + light + "，需要 " + range[0] + "–" + range[1] + " @" + p;
    }

    static boolean layersReady(World world, BlockPos3 p, String id, List<String> parents) {
        return isSoilBlockValidForCrop(id,world.getBlock(p.x,p.y-1,p.z),world.getBlockMetadata(p.x,p.y-1,p.z))
                && isSubSoilValidForMutation(id,parents,world.getBlock(p.x,p.y-2,p.z),
                        world.getBlockMetadata(p.x,p.y-2,p.z),world.getTileEntity(p.x,p.y-2,p.z));
    }

    private int inspect(BlockPos3 p,String id,boolean cross) {
        for (int y = 0; y >= -2; y--) if (PassiveBlacklistStore.get().isBlacklisted(p.offset(0,y,0))) return -1;
        CropPlotState plant = plots.get(p);
        if (plant == null && !world.isAirBlock(p.x,p.y,p.z)) return -1;
        Block soil = world.getBlock(p.x,p.y-1,p.z);
        if (water.contains(p.offset(0,-1,0)) || soil == Blocks.bedrock) return -1;
        String light = lightProblem(world,p,id);
        if (!light.isEmpty()) {
            problem = light;
            return -1;
        }
        if (expanding && !cross && plant != null && plant.crossCrop) return -1;
        if (step.work() == Work.MULTIPLY && plant != null && !plant.weed && !plant.isEmpty()
                && !CropsNhPlanner.cropIdMatches(id,plant.cropId)) {
            problem = "扩种需要一个空位，不覆盖已有作物";
            return -1;
        }
        int score = plant == null ? 3 : 1;
        if (plant != null && !plant.isEmpty() && !plant.weed) {
            if (CropsNhPlanner.cropIdMatches(plant.cropId,id)) score = 0;
            else if (expanding) return -1; // 为增加并行度不能铲掉已有的别种作物。
            else score = 25;
        }
        if (!isSoilBlockValidForCrop(id,soil,world.getBlockMetadata(p.x,p.y-1,p.z))) {
            if (world.getTileEntity(p.x,p.y-1,p.z) != null) return -1;
            var spec = soilFor(id);
            if (!spec.isDirtBased() && !inStock(spec.soilBlock)) {
                problem = cropName(id) + " 缺土壤 Y-1 · " + spec.soilBlock.displayName;
                return -1;
            }
            score += 6;
        }
        List<String> required = cross && step.recipe()!=null && !step.recipe().poolMutation ? parents : List.of();
        if (!isSubSoilValidForMutation(id,required,world.getBlock(p.x,p.y-2,p.z),
                world.getBlockMetadata(p.x,p.y-2,p.z), world.getTileEntity(p.x,p.y-2,p.z))) {
            List<ItemKey> choices = getRequiredSubSoilsForCropAndMutation(id,required);
            if (choices.stream().noneMatch(this::inStock)) {
                problem = cropName(id) + " 缺关键方块 Y-2 · " + (choices.isEmpty() ? "请核实 NEI 条件" : choices.get(0).displayName);
                return -1;
            }
            if (world.getTileEntity(p.x,p.y-2,p.z)!=null || world.getBlock(p.x,p.y-2,p.z)==Blocks.bedrock) return -1;
            score += 12;
        }
        return score;
    }

    private CropsFarmBuilderPlanner.SoilSpec soilFor(String id) {
        return soils.computeIfAbsent(id,k -> getBestAvailableSoilSpecForCrop(k,stock));
    }

    private boolean inStock(ItemKey key) {
        return supplies.computeIfAbsent(key.canonicalKey(),k -> stock.entrySet().stream()
                .filter(e -> e.getValue() > 0 && key.matches(e.getKey())).mapToInt(Map.Entry::getValue).sum()) > 0;
    }
}
