package com.rtsforeman.legacy.craftorder;

import com.google.gson.*;
import com.rtsforeman.legacy.ai.MesRows;
import com.rtsforeman.legacy.building.construction.*;
import com.rtsforeman.legacy.external.RtsCraftTreeAdapter;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.recipe.*;
import com.rtsforeman.legacy.world.*;
import net.minecraft.client.Minecraft;
import java.util.*;

/** A private simulation inventory and row allocation per submission. Never persisted as reservations. */
final class MesPlan {
    private final MesRows rows = new MesRows();
    private final Set<String> visiting = new LinkedHashSet<>();
    private final Set<String> planned = new HashSet<>();
    private final Map<ItemKey,Integer> stock;
    private final List<WorldStation> stations;
    private final BlockPos3 feet;
    private final boolean allowMachines;
    private int nodes;
    final List<CraftOrderTask> steps = new ArrayList<>();

    private final ToolPolicy policy;
    private final ToolLedger tools;

    MesPlan(boolean allow, ToolPolicy policy) {
        this.policy = policy;
        allowMachines = allow;
        Minecraft mc = Minecraft.getMinecraft();
        feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        stock = new LinkedHashMap<>(StationRegistry.get().collectAvailableStock(mc.thePlayer));
        tools = new ToolLedger(stock);
        stations = new ArrayList<>(StationRegistry.get().getPlanningStations(mc.theWorld, feet));
    }

    static String identity(StorageAccessConfig.WorkArea a) {
        var r = a.region();
        return r.minX + "," + r.minY + "," + r.minZ + "/" + r.maxX + "," + r.maxY + "," + r.maxZ;
    }

    private void add(CraftOrderTask t) {
        t.seq = steps.size() + 1;
        t.state = CraftOrderTask.STATE_PENDING;
        t.createdAt = CraftOrder.nowIso();
        t.origin = CraftOrderTask.ORIGIN_INITIAL;
        steps.add(t);
    }

    void produce(ItemKey key, String name, int count, boolean topUp) {
        int amount = topUp ? count - stock.getOrDefault(key,0) : count;
        if (amount <= 0) throw new IllegalArgumentException("目标库存已经满足");
        craft(key, name, amount, count, true);
    }

    // Copy the selected witness into the step templates. Re-quote physical slots, never re-search.
    void frozen(JointSearch.Solution solution,int goal) {
        var result=solution.result();
        if (result.hasUnverifiedTools()) throw new IllegalArgumentException("工具或催化剂待核实");
        if (!result.hasGhosts()) {
            var plan=FeasibilitySimulator.replayWitness(result,stock,stations,InGameRecipeSource.get(),
                    ItemKeyAdapter.getUniversalFluidCellKey(),feet,()->false);
            if (plan==null || !plan.success) throw new IllegalArgumentException("执行复算未通过，请重新仿真");
            String fuel=com.rtsforeman.legacy.api.ui.SimulationUiApi.checkFurnaceFuel(plan,stock);
            if (fuel!=null) throw new IllegalArgumentException(fuel);
        }
        List<String> ids=new ArrayList<>();
        for (var build:solution.builds()) {
            BuildDevice d=build.device();
            ids.add(d.id);
            var quote=com.rtsforeman.legacy.api.ui.SearchSession.layout(ids);
            if (!allowMachines || !quote.problem().isEmpty() || !quote.equals(build.layout()))
                throw new IllegalArgumentException("工作区、配套或建设槽位已改变，请重新仿真");
            for (var item:build.items()) if (item.craftedCount>0) frozenCraft(item,item.requiredCount,false);
            JsonObject args=new JsonObject();
            args.addProperty("deviceId",d.id);
            args.addProperty("count",1);
            args.addProperty("areaIndex",quote.area());
            Map<String,Integer> costs=new LinkedHashMap<>();
            costs.put(d.itemKey.canonicalKey(),1);
            quote.supplies().forEach((k,v)->costs.merge(k.canonicalKey(),v,Integer::sum));
            place(d,build.machine(),build.tier(),false,1,quote.area(),quote.identity(),args,costs,quote.slots());
        }
        frozenCraft(result.witness,goal,true);
    }

    private void frozenCraft(RecipeTreeNode n,int goal,boolean root) {
        CraftOrderTask t=new CraftOrderTask();
        t.kind=CraftOrderTask.KIND_CRAFT;
        t.root=root;
        t.itemKey=n.item.canonicalKey();
        t.itemName=n.item.displayName;
        t.count=goal;
        t.title="合成 "+t.itemName+" ×"+goal;
        t.expectedOutput=n.craftedCount;
        t.frozenStep=n;
        t.cachedPlan=RtsCraftTreeAdapter.stepTreeJson(n).toString();
        t.planRevision=1;
        add(t);
    }

    private void craft(ItemKey key, String name, int amount, int goal, boolean root) {
        if (amount <= 0 || goal <= 0 || visiting.size() >= 32 || !visiting.add(key.canonicalKey()))
            throw new IllegalArgumentException("建设依赖循环或数量无效 " + name);
        var result = CraftOrderRuntime.simulateForPreflight(key, amount, stock, stations, feet,policy,tools);
        if (result != null && result.hasUnverifiedTools())
            throw new IllegalArgumentException("无法核实 " + name + " 的工具或催化剂，请检查配方所需工具");
        if (result == null || result.status != FeasibilitySimulator.Status.FEASIBLE
                || result.witness == null || result.hasGatherGaps())
            throw new IllegalArgumentException("无法制造 " + name + " ×" + amount + " " +
                    (result == null ? "仿真无结果" : result.summary));
        if (!result.hasGhosts()) {
            var plan = FeasibilitySimulator.replayWitness(result,stock,stations,InGameRecipeSource.get(),
                    ItemKeyAdapter.getUniversalFluidCellKey(),feet,() -> false);
            if (plan == null || !plan.success) throw new IllegalArgumentException("执行复算未通过 " + name);
            String fuel = com.rtsforeman.legacy.api.ui.SimulationUiApi.checkFurnaceFuel(plan,stock);
            if (fuel != null) throw new IllegalArgumentException(fuel);
        }
        account(result.witness);
        dependencies(result.witness);
        CraftOrderTask t = new CraftOrderTask();
        t.kind = CraftOrderTask.KIND_CRAFT;
        t.root = root;
        t.itemKey = key.canonicalKey();
        t.itemName = name;
        t.count = goal;
        t.title = "合成 " + name + " ×" + goal;
        t.expectedOutput = result.witness.craftedCount;
        t.cachedPlan = RtsCraftTreeAdapter.treeNodeJson(result.witness,"0",new int[1],8000).toString();
        t.planRevision = 1;
        add(t);
        visiting.remove(key.canonicalKey());
    }

    // Reserve ingredients of the selected route only. Machine subtrees are priced separately once.
    private void account(RecipeTreeNode n) {
        if (++nodes > 8000 || n.missing || n.hasUnverifiedBranch)
            throw new IllegalArgumentException("材料缺失、分支未核实或超出联合仿真预算");
        if (n.fromStockCount > 0 && !n.catalyst) {
            int left = stock.getOrDefault(n.item,0) - n.fromStockCount;
            if (left < 0) throw new IllegalArgumentException("合计库存不足 " + n.item.displayName);
            stock.put(n.item,left);
        }
        for (RecipeTreeNode c : n.children) account(c);
    }

    void dependencies(RecipeTreeNode n) {
        for (RecipeTreeNode c : n.children) dependencies(c);
        if (!n.isGhost()) return;
        if (!allowMachines) throw new IllegalArgumentException("未允许补机器 " + n.ghostMachineName);
        BuildDevice d = BuildDeviceCatalog.get().byId(n.ghostDeviceId);
        if (d == null) d = BuildDeviceCatalog.get().forMachine(n.ghostMachineId,n.ghostMinTier);
        if (d == null || !d.enabled) throw new IllegalArgumentException("无可用建设设备 " + n.ghostMachineName);
        if (planned.contains(d.id)) return;
        if (!visiting.add("device/" + d.id)) throw new IllegalArgumentException("机器循环依赖 " + d.displayName);
        JsonObject args = new JsonObject();
        args.addProperty("deviceId", d.id);
        args.addProperty("count",1);
        build(args, n.ghostMachineId, n.ghostMinTier, false);
        visiting.remove("device/" + d.id);
        planned.add(d.id);
    }

    void build(JsonObject args, String machineId, int tier, boolean explicit) {
        BuildDevice d = BuildDeviceCatalog.get().byId(args.get("deviceId").getAsString());
        int count = args.has("count") ? args.get("count").getAsInt() : 1;
        if (d == null || !d.enabled || d.itemKey == null || count < 1 || count > BuildOrderManager.MAX_BATCH_COUNT
                || (d.multiblock && count != 1)) throw new IllegalArgumentException("设备、数量或设备物品无效");
        StorageAccessConfig cfg = StorageAccessConfig.get();
        cfg.ensureLoadedCurrent();
        List<StorageAccessConfig.WorkArea> areas = cfg.getWorkAreas();
        int index = args.has("areaIndex") ? args.get("areaIndex").getAsInt() : -1;
        if (index < 0) {
            for (int i=0; i<areas.size(); i++) {
                if (BuildOrderManager.isMachineArea(areas.get(i))) { index=i; break; }
            }
        }
        if (index < 0 || index >= areas.size() || !BuildOrderManager.isMachineArea(areas.get(index)))
            throw new IllegalArgumentException("缺少可建设的工作区");
        args.addProperty("areaIndex",index);
        args.addProperty("count",count);
        Map<String,Integer> costs = new LinkedHashMap<>();
        costs.put(d.itemKey.canonicalKey(),count);
        boolean row = RowLayoutPolicies.forDevice(d) != null;
        if (row) rows.plan(args).forEach((k,v) -> costs.merge(k,v,Integer::sum));
        String layout = row ? rows.layout() : "[]";
        for (var cost : costs.entrySet()) {
            ItemKey item = ItemKey.fromCanonicalKey(cost.getKey());
            if (item == null) throw new IllegalArgumentException("无效建设物品 " + cost.getKey());
            int have = stock.getOrDefault(item,0);
            stock.put(item, Math.max(0,have-cost.getValue()));
            if (have < cost.getValue()) {
                ItemKey local = RtsCraftTreeAdapter.localizeItem(item);
                craft(item, local == null ? cost.getKey() : local.displayName,
                        cost.getValue()-have,cost.getValue(),false);
            }
        }
        place(d,machineId,tier,explicit,count,index,identity(areas.get(index)),args,costs,layout);
    }

    private void place(BuildDevice d,String machineId,int tier,boolean explicit,int count,int index,
                       String area,JsonObject args,Map<String,Integer> costs,String layout) {
        CraftOrderTask t = new CraftOrderTask();
        t.kind = CraftOrderTask.KIND_PLACE;
        t.explicitBuild = explicit;
        t.deviceId = d.id;
        t.itemKey = d.itemKey.canonicalKey();
        t.itemName = t.machineName = d.displayName;
        t.machineId = machineId;
        t.minTier = tier;
        t.title = "建设 " + d.displayName + " ×" + count;
        t.count = count;
        t.areaIndex = index;
        t.areaIdentity = area;
        t.buildOptions = args.toString();
        JsonObject plan = new JsonObject();
        plan.add("costs",new Gson().toJsonTree(costs));
        plan.add("slots",new JsonParser().parse(layout));
        t.cachedPlan = plan.toString();
        t.planRevision = 1;
        add(t);
    }
}
