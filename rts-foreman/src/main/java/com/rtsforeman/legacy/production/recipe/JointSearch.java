package com.rtsforeman.legacy.production.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildDeviceCatalog;
import com.rtsforeman.legacy.world.WorldStation;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * MES worker. Inventory capabilities select the production DAG, then a separate
 * material ledger accounts for the requested quantity without changing routes.
 */
public final class JointSearch {
    public record Layout(int area, String identity, String slots, Map<ItemKey,Integer> supplies, String problem) {}
    public interface Layouts {
        Layout quote(List<String> devices);
    }
    public record Build(BuildDevice device, String machine, int tier, Layout layout,
                        List<RecipeTreeNode> items) {}
    public record Material(String key, String name, String unit, long required, long stock, long earlier,
                           long gather, long surplus, String dimensions) {}
    public record Solution(SimulationResult result, double cost, List<Double> parts, List<Build> builds,
                           List<Material> materials, String blocker, long visited) {}

    private interface Work {}
    private record Need(ItemKey key, int qty, int uses) implements Work {}
    private record Slot(IngredientSpec spec, int qty, boolean mix) implements Work {
        Slot(IngredientSpec spec,int qty) { this(spec,qty,true); }
    }
    private record Split(Slot slot,int left) implements Work {}
    private record Group(int mark,int qty) implements Work {}
    private record Combine(ItemKey key,int qty, int stock, int earlier) implements Work {}
    record Route(RecipeStep step, WorldStation station, BuildDevice device, int required,
                         int batches, int uses, int wave, double estimate) implements Work {}
    private record Begin(Route route) implements Work {}
    private record Finish(Route route, int mark, Map<ItemKey,Integer> reserved) implements Work {}
    private record Tool(IngredientSpec spec, int uses, boolean wears, int mark) implements Work {}
    private record Credit(Tool tool, ToolLedger.Need partial, int start) implements Work {}
    private record Prepare(Route route, int mark) implements Work {}
    private record Install(Route route, int mark, Layout layout) implements Work {}
    // Concrete output of an unfinished route. The commissioning step may need a hand-made
    // starter of that very output, but the machine being commissioned is never available.
    private record ActiveGoal(ItemKey key, BuildDevice commissioning) {}
    // Cache selectable recipes, never a mutable ledger or the outcome in another parent.
    private record Problem(Need need, Map<ItemKey,Integer> stock, Map<ItemKey,Integer> reserved,
                           List<Object> tools, List<String> built, Set<String> pending,
                           List<ActiveGoal> path) {}
    private record Allocated(ItemKey key,int required,int stock,int earlier,int crafted,
                             boolean leaf,boolean recipe,List<String> occupied) {}
    private record Continuation(Problem problem,List<Work> work,Map<ItemKey,Integer> surplus,
                                List<Allocated> children, int tier,String blocker,boolean needsGather) {}
    static final class Branch {
        final ArrayDeque<Work> work = new ArrayDeque<>();
        final Map<ItemKey,Integer> stock = new LinkedHashMap<>(), surplus = new LinkedHashMap<>();
        Map<ItemKey,Integer> reserved = Map.of();
        ToolLedger tools;
        final Map<String,Build> built = new LinkedHashMap<>();
        final Set<String> pending = new LinkedHashSet<>();
        final List<ActiveGoal> path = new ArrayList<>();
        final List<RecipeTreeNode> children = new ArrayList<>();
        final Map<ItemKey,Long> used = new LinkedHashMap<>(), gathered = new LinkedHashMap<>(),
                reused = new LinkedHashMap<>();
        final double[] cost = new double[6];
        int tier;
        String blocker = "";
        Branch(Engine e) {
            stock.putAll(e.stock);
            tools = e.tools.copy();
        }
        Branch(Branch b) {
            work.addAll(b.work);
            stock.putAll(b.stock);
            surplus.putAll(b.surplus);
            reserved=b.reserved;
            tools=b.tools.copy();
            built.putAll(b.built);
            pending.addAll(b.pending);
            path.addAll(b.path);
            children.addAll(b.children);
            used.putAll(b.used);
            gathered.putAll(b.gathered);
            reused.putAll(b.reused);
            System.arraycopy(b.cost,0,cost,0,cost.length);
            tier=b.tier;
            blocker=b.blocker;
        }
        Problem problem(Need n) {
            return new Problem(n,Map.copyOf(stock),reserved,tools.stateKey(),List.copyOf(built.keySet()),
                    Set.copyOf(pending),List.copyOf(path));
        }
        Continuation state(Problem problem) {
            // Do not compare rendered RecipeTreeNode identities. Keep the quantities and
            // per-slot physical tools consumed by Combine, Credit, Group and later Tool work.
            List<Allocated> prior=new ArrayList<>(children.size());
            for (var n:children) {
                List<String> occupied=List.of();
                if (n.tool!=null) {
                    occupied=new ArrayList<>();
                    for (var p:n.tool.pieces) occupied.add(p.key+"/"+p.planned+"/"+p.ordinal);
                }
                prior.add(new Allocated(n.item,n.requiredCount,n.fromStockCount,n.fromEarlierStages,
                        n.craftedCount,n.children.isEmpty(),n.recipe!=null,occupied));
            }
            return new Continuation(problem,List.copyOf(work),Map.copyOf(surplus),prior,tier,
                    blocker,!gathered.isEmpty());
        }
        int available(ItemKey k) {
            return Math.max(0,stock.getOrDefault(k,0)-reserved.getOrDefault(k,0));
        }
        void add(ItemKey k, int n) {
            if (n<=0) return;
            stock.merge(k,n,Math::addExact);
            surplus.merge(k,n,Math::addExact);
        }
        int take(ItemKey k, int n, int scarcity) {
            if (n<=0 || n>available(k)) throw new IllegalStateException("库存分配无效");
            int prior=Math.min(n,surplus.getOrDefault(k,0));
            if (prior>0) {
                surplus.merge(k,-prior,Integer::sum);
                reused.merge(k,(long)prior,Long::sum);
            }
            if (n>prior) {
                used.merge(k,(long)n-prior,Long::sum);
                cost[0]+=units(k,n-prior)*(1.0+scarcity);
            }
            stock.merge(k,-n,Integer::sum);
            return prior;
        }
        List<RecipeTreeNode> pop(int mark) {
            var tail=children.subList(mark,children.size());
            List<RecipeTreeNode> result=List.copyOf(tail);
            tail.clear();
            return result;
        }
    }

    // One lazy successor at a time, even for a dictionary with thousands of alternatives.
    private record Fork(Branch base, List<Work> choices, int at) {}
    private final ArrayDeque<Fork> local=new ArrayDeque<>();
    private final Map<Continuation,Boolean> seen=new LinkedHashMap<>();
    private final Map<Problem,List<Work>> routesByNeed=new LinkedHashMap<>();
    // The immutable progress snapshot is separate from all orderable solution revisions.
    public record Draft(long version,String tree,int demanded,int solved,int rejected,
                        int locked,int switches,String change) {}
    public volatile Draft draft;
    public volatile boolean propagating;
    private SupplyGraph graph;
    private final Set<ItemKey> unreadable=new HashSet<>();
    // The UI reads only published lists and volatile observations, never a mutable
    // graph or a branch ledger. Summaries are formatted on demand, a page at a time.
    public static final class SourceNote {
        public final RecipeStep step;
        public final String device;
        public volatile String observation;
        SourceNote(RecipeStep step,String device,String observation) {
            this.step=step;
            this.device=device;
            this.observation=observation;
        }
    }
    private final Map<String,List<SourceNote>> reports=new ConcurrentHashMap<>();
    private final Map<Route,SourceNote> notesByRoute=new IdentityHashMap<>();
    private final Map<ItemKey,List<SourceNote>> omitted=new HashMap<>();

    private static String reportKey(String key,boolean tool) { return (tool?"tool/":"item/")+key; }
    public List<SourceNote> report(String key,boolean tool) {
        return reports==null?List.of():reports.getOrDefault(reportKey(key,tool),List.of());
    }
    String catalystHint(ItemKey product) {
        for (var note:report(product.canonicalKey(),false)) {
            if (!note.observation.contains("非消耗材料") && !note.observation.contains("催化剂")) continue;
            for (var spec:note.step.inputs) {
                if (!spec.nonConsumed || spec.isProgrammedCircuit) continue;
                if (e.initialStock.entrySet().stream().anyMatch(k->k.getValue()>0 && spec.accepts(k.getKey()))) continue;
                return "备选配方缺少催化剂 · "+spec.label;
            }
        }
        return "";
    }

    void reject(RecipeGraph.Edge edge,String reason) {
        backtracks++;
        edge.rejected=reason;
        observe(edge.route,"已回退 · "+reason);
    }

    void observe(Route route,String observation) {
        SourceNote note=notesByRoute.get(route);
        if (note!=null) note.observation=observation;
    }
    private static String excluded(List<SourceNote> notes,RecipeStep step,String why) {
        if (notes!=null) notes.add(new SourceNote(step,"",why));
        return why;
    }
    record Sources(List<Route> routes,boolean incomplete,String reason) {}
    private boolean incomplete;
    private String unavailable;
    boolean needsDraft() { return best==null; }
    void frame(String tree,int count,int solved,int rejected,int locked,int switches,String change) {
        Draft prior=draft;
        long version=prior==null?1:prior.version+(prior.tree.equals(tree)?0:1);
        draft=new Draft(version,tree,count,solved,rejected,locked,switches,change);
    }
    int hint(ItemKey key) {
        int r=reach.rank(key);
        return r>=Routes.UNKNOWN?12:r>=Routes.GATHER?Math.min(8,1+r-Routes.GATHER):Math.min(6,r);
    }
    Sources sources(ItemKey key,boolean tool,Map<ItemKey,Integer> stock) {
        Branch base=new Branch(e);
        base.stock.clear();
        base.stock.putAll(stock);
        List<Route> routes=new ArrayList<>();
        incomplete=false;
        unavailable="";
        recipes(base,new Need(key,1,tool?1:0),null,routes);
        return new Sources(routes,incomplete || unreadable.contains(key),unavailable);
    }
    public volatile String currentPath="";
    public volatile long cacheHits;
    private long lastSample;
    public volatile long exploredBatches;
    private final Map<String,List<BuildDevice>> devices = new HashMap<>();
    private final Map<List<String>,Layout> layouts = new HashMap<>();
    private final Engine e;
    private final Layouts planner;
    private final int[] weights;
    private final int covered;
    private final int needed;
    private Routes reach;
    private static boolean steam(WorldStation station) {
        return station!=null && (station.isBronzeSteam() || station.isHighPressureSteam());
    }

    private static boolean steamRecipe(RecipeStep step) {
        return step.kind==RecipeStep.Kind.GT_MACHINE && step.minTier<=1 && step.eut<=32;
    }

    private static boolean supportsTier(WorldStation machine,RecipeStep step,int cap) {
        if (steam(machine)) return steamRecipe(step);
        return step.minTier<=cap && (machine==null || !electric(machine) || machine.tier<=cap);
    }

    private static boolean electric(WorldStation station) {
        return (station.type==StationType.GT_SINGLEBLOCK || station.type==StationType.GT_MULTIBLOCK)
                && !steam(station);
    }
    private final Map<String,Optional<WorldStation>> prototypes=new HashMap<>();
    private final Map<ItemKey,Optional<ItemKey>> forcedInputs=new HashMap<>();
    private final Set<ItemKey> queried=new HashSet<>();
    public volatile long productsRead, recipesRead, peak, disabled, filtered, duplicate;
    private final Map<String,Map<RecipeStep,RecipeStep>> narrowed=new HashMap<>();
    private final Map<ItemKey,List<RecipeStep>> catalog=new HashMap<>();
    private final Consumer<Solution> publish;
    private final Set<String> limitations = new LinkedHashSet<>();
    private Solution best, diagnostic;
    public volatile long visited, cuts, queued, backtracks;
    public volatile boolean paused;
    public volatile String reason = "";
    private int shortest = Integer.MAX_VALUE;

    public JointSearch(ItemKey target, int count, Map<ItemKey,Integer> stock, List<WorldStation> stations,
                       Options options, boolean auto, BooleanSupplier cancelled, Layouts planner, int[] weights,
                       Consumer<Solution> publish) {
        // Filter before station ranking so a higher-tier electric machine cannot
        // hide a compatible steam station. Steam alone never unlocks LV electricity.
        if (stations==null) stations=List.of();
        if (auto) options.maxVoltageTier=Math.min(options.maxVoltageTier,stations.stream()
                .filter(Objects::nonNull).filter(JointSearch::electric).mapToInt(s->s.tier).max().orElse(0));
        stations=stations.stream().filter(Objects::nonNull)
                .filter(s->!electric(s) || s.tier<=options.maxVoltageTier).toList();
        this.planner=planner;
        this.weights=weights.clone();
        this.publish=publish;
        e=new Engine(target,count,stock,stations,InGameRecipeSource.get(),options,cancelled);
        covered=options.craftGoal ? 0 : e.takeRootStock(target,count);
        needed=count-covered;
        // The MES worker uses exact inventory witnesses. The optimistic legacy
        // closure also seeds gatherable items and preview stations, so never use
        // it to authorize an input or an installation here.
        reach=new Routes(null,null);
    }

    private static double units(ItemKey k, int count) {
        return k.isFluid() || k.isSmelteryFluid() ? count/144.0 : count;
    }
    private double score(Branch b) {
        double score=0;
        for (int i=0;i<6;i++) score+=weights[i]*b.cost[i];
        return score;
    }
    private void fail(Branch b,String why) {
        if (b.path.size()>=shortest) return;
        shortest=b.path.size();
        StringJoiner chain=new StringJoiner(" → ");
        for (ActiveGoal a:b.path) chain.add(a.key.displayName);
        chain.add(why);
        reason=chain.toString();
    }
    // Each demand owns just the choice points opened below its boundary. Once
    // satisfied, those points are dormant. Only a conflicting allocation can reopen one.
    private record Seal(int floor,Work demand) implements Work {}
    private record Retry(Need need,Route previous) implements Work {}
    private record Held(Set<ItemKey> spent,boolean built) {}
    private final Map<Fork,Held> held=new IdentityHashMap<>();

    private void save(Fork fork) {
        local.push(fork);
        queued++;
        peak=Math.max(queued,peak);
    }
    private void seal(Branch b,Seal seal) {
        int count=local.size()-seal.floor;
        if (count<=0) return;
        for (Fork f:local) {
            if (count--<=0) break;
            if (held.containsKey(f)) continue;
            Set<ItemKey> spent=new HashSet<>();
            for (ItemKey k:f.base.stock.keySet()) if (f.base.available(k)>b.available(k)) spent.add(k);
            for (int i=f.base.children.size();i<b.children.size();i++) {
                var use=b.children.get(i).tool;
                if (use!=null) for (var piece:use.pieces) {
                    ItemKey k=ItemKey.fromCanonicalKey(piece.key);
                    if (k!=null) spent.add(k);
                }
            }
            held.put(f,new Held(spent,b.built.size()>f.base.built.size()));
            queued--;
        }
    }
    private void choose(Branch b,List<Work> options) {
        if (options.isEmpty()) throw new IllegalArgumentException("空候选");
        if (options.size()>1) save(new Fork(new Branch(b),options,1));
        b.work.push(options.get(0));
    }

    private boolean conflicts(Held lock,Branch failed) {
        if (lock.built && !failed.blocker.isEmpty()) return true;
        if (lock.spent.isEmpty()) return false;
        for (Work pending:failed.work) if (pending instanceof Seal s) {
            for (ItemKey key:lock.spent) {
                if (s.demand instanceof Need n && key.matches(n.key)
                        || s.demand instanceof Slot slot && slot.spec.accepts(key)
                        || s.demand instanceof Tool tool && tool.spec.accepts(key)) return true;
            }
        }
        return false;
    }

    private Branch next(Branch failed) {
        // From here on the old checkpoint owns no visible edges, even if stopped
        // while scanning dormant alternatives.
        liveBranch=null;
        while (!local.isEmpty()) {
            if (e.cancelled.getAsBoolean()) throw new CancellationException();
            Fork fork=local.pop();
            Held lock=held.remove(fork);
            if (lock==null) queued--;
            else if (!conflicts(lock,failed)) continue;
            int next=fork.at+1;
            if (next<fork.choices.size()) save(new Fork(fork.base,fork.choices,next));
            Branch b=new Branch(fork.base);
            b.work.push(fork.choices.get(fork.at));
            return b;
        }
        return null;
    }

    private static String name(ItemKey item) {
        return item.displayName==null || item.displayName.isEmpty()?item.canonicalKey():item.displayName;
    }

    // The worker owns the mutable branch. Publish just an immutable breadcrumb to the UI.
    private void sample(Branch b) {
        long now=System.nanoTime();
        if (now-lastSample<100_000_000L && lastSample!=0) return;
        lastSample=now;
        StringJoiner line=new StringJoiner(" → ");
        for (ActiveGoal a:b.path) {
            line.add(name(a.key));
            if (a.commissioning!=null && b.pending.contains(a.commissioning.id))
                line.add("建造 "+a.commissioning.displayName);
        }
        Work w=b.work.peek();
        if (w instanceof Need n) line.add(n.uses>0?"制造工具 "+name(n.key)+" · "+n.uses+" 次":name(n.key)+" ×"+n.qty);
        else if (w instanceof Slot s) line.add(s.spec.label+" ×"+s.qty);
        else if (w instanceof Take t) line.add(name(t.first));
        else if (w instanceof Tool t) line.add("工具 "+t.spec.label);
        else if (w instanceof Route r) line.add(name(r.step.primaryOutput));
        else if (w instanceof Gather g) line.add("采集 "+name(g.item));
        else if (w instanceof Split s) line.add("拆批 "+s.slot.spec.label);
        else if (w instanceof Prepare) line.add("核算工作排");
        else if (w instanceof Install) line.add("放置设备");
        currentPath=line.toString();
    }

    public volatile int unlocked, stockUnlocked, wave, stockKinds;
    public volatile MaterialCatalog materialCatalog;
    public final Set<String> impediments=new LinkedHashSet<>();
    public final Map<String,String> missingSources=new LinkedHashMap<>();
    public final Map<String,String> blockerKinds=new LinkedHashMap<>();
    public volatile String outcome="SIMULATING";
    private boolean inventoryMode;

    public Solution run() {
        inventoryMode=true;
        propagating=true;
        Branch ledger=new Branch(e);
        stockKinds=(int)e.initialStock.values().stream().filter(n->n>0).count();
        if (needed==0) {
            ledger.children.add(RecipeTreeNode.fromStock(e.target,covered,false));
        } else {
            InventoryCapabilities capabilities=new InventoryCapabilities(this,e,ledger.stock);
            InventoryCapabilities.Proof proof=capabilities.solve();
            propagating=false;
            outcome="PLANNING";
            currentPath="规划数量 · "+name(e.target);
            new MaterialRequirements(this,e,ledger,capabilities).plan(proof,needed);
        }
        propagating=false;
        if (e.cancelled.getAsBoolean()) throw new CancellationException();
        complete(ledger);
        if (best==null && diagnostic==null) throw new IllegalStateException("物料计划未闭合");
        return best!=null?best:diagnostic;
    }

    // Kept for rollback only. MES never retries a failed inventory proof via DFS.
    private Solution legacyRun() {
        e.machineTrees.initializeRoutes(e);
        reach=e.routes();
        Branch initial=new Branch(e);
        if (needed==0) {
            initial.children.add(RecipeTreeNode.fromStock(e.target,covered,false));
            complete(initial);
            return best;
        }
        initial.work.push(new Need(e.target,needed,0));
        graph=new SupplyGraph(this,e,needed);
        propagating=true;
        // No root enumeration while the graph is deriving a starter. A missing proof in
        // the optimistic model is not a verdict: the ledger can also use earlier coproducts.
        while (graph.pending() && !graph.ready()) {
            graph.advance(100_000_000L);
            checkMemory();
        }
        graph.publish(true);
        propagating=false;
        explore(initial);
        if (best==null) graph.finish();
        return best!=null ? best : diagnostic;
    }

    private void checkMemory() {
        Runtime rt=Runtime.getRuntime();
        if (rt.maxMemory()-rt.totalMemory()+rt.freeMemory()>=rt.maxMemory()/10) return;
        seen.clear();
        routesByNeed.clear();
        paused=true;
        while (!e.cancelled.getAsBoolean()
                && rt.maxMemory()-rt.totalMemory()+rt.freeMemory()<rt.maxMemory()/10)
            LockSupport.parkNanos(250_000_000L);
        paused=false;
    }

    // The worker samples one checkpoint. The stack contains the unclosed
    // recipes, their marks partition the completed children owned by each one.
    // Fork.base restores both collections together. Never splice in cached graph
    // proofs, which may describe a different parent, machine or inventory.
    private static final class LiveTree {
        private final Branch branch;
        private final Set<String> machines=new HashSet<>();
        LiveTree(Branch branch) { this.branch=branch; }

        private static void device(JsonObject n,String key,String label,String machineId,JsonObject source) {
            n.addProperty("ghost",true);
            n.addProperty("machineItemKey",key);
            n.addProperty("machineName",label);
            n.addProperty("machineId",machineId);
            if (source!=null) n.add("machineTree",source);
        }

        private JsonObject completed(RecipeTreeNode item,int depth) {
            if (depth>=64) return SupplyGraph.node(item.item,item.requiredCount,"WAIT","更深步骤未展示");
            String state=item.missing?"GATHER":item.recipe!=null?"CHECKED":"READY";
            String note=item.missing?"待采集":item.statusNote;
            JsonObject n=SupplyGraph.node(item.item,item.requiredCount,state,note);
            if (item.recipe!=null) n.addProperty("routeId",item.recipe.recipeId);
            if (item.tool!=null) n.addProperty("sourceTool",true);
            if (item.isGhost()) {
                JsonObject source=item.machineTree!=null && machines.add(item.ghostItemKey)
                        ?completed(item.machineTree,depth+1):null;
                device(n,item.ghostItemKey,item.ghostMachineName,item.ghostMachineId,source);
            }
            if (!item.children.isEmpty()) {
                JsonArray kids=new JsonArray();
                for (RecipeTreeNode child:item.children) {
                    JsonObject c=completed(child,depth+1);
                    if (item.tool!=null) c.addProperty("sourceTool",true);
                    kids.add(c);
                }
                n.add("children",kids);
            }
            return n;
        }

        private static void append(JsonObject parent,JsonObject child) {
            if (child==null) return;
            if (!parent.has("children")) parent.add("children",new JsonArray());
            parent.getAsJsonArray("children").add(child);
        }

        private JsonObject current(Route r) {
            String label=r.device!=null?r.device.displayName:r.station!=null?r.station.displayName:
                    r.step.kind==RecipeStep.Kind.CRAFTING_2X2?"背包 2×2":r.step.machineId;
            JsonObject n=SupplyGraph.node(r.step.primaryOutput,r.required,"PARTIAL",label+" · "+r.batches+" 批 · 核算前置");
            n.addProperty("routeId",r.step.recipeId);
            if (r.uses>0) n.addProperty("sourceTool",true);
            return n;
        }

        private JsonObject installed(Route r) {
            JsonObject n=current(r);
            if (r.device==null) return n;
            Build build=branch.built.get(r.device.id);
            if (build==null || build.items.isEmpty()) return n;
            String key=r.device.itemKey.canonicalKey();
            JsonObject source=null;
            if (machines.add(key)) {
                source=completed(build.items.get(0),1);
                for (int i=1;i<build.items.size();i++) append(source,completed(build.items.get(i),2));
            }
            device(n,key,r.device.displayName,r.step.machineId,source);
            return n;
        }

        JsonObject root(ItemKey target,int qty) {
            int end=branch.children.size();
            Work head=branch.work.peek();
            Need need=head instanceof Need n?n:head instanceof Retry retry?retry.need:null;
            JsonObject open=null;
            if (need!=null) {
                open=SupplyGraph.node(need.key,need.qty,"SEARCH","查找可用来源");
                if (need.uses>0) open.addProperty("sourceTool",true);
            } else if (head instanceof Begin start) open=installed(start.route);
            // A Begin below Prepare/Install belongs to that very same route.
            // A pending Route has not passed branch-local checks yet.
            int depth=0;
            for (Work work:branch.work) {
                int mark;
                if (work instanceof Finish f) mark=f.mark;
                else if (work instanceof Prepare p) mark=p.mark;
                else if (work instanceof Install i) mark=i.mark;
                else continue;
                if (mark<0 || mark>end || ++depth>64)
                    return SupplyGraph.node(target,qty,"SEARCH","核算深层依赖");
                JsonObject parent;
                if (work instanceof Finish f) {
                    parent=installed(f.route);
                    for (int i=mark;i<end;i++) append(parent,completed(branch.children.get(i),1));
                    append(parent,open);
                } else {
                    Route route=work instanceof Prepare p?p.route:((Install)work).route;
                    parent=current(route);
                    ItemKey key=route.device.itemKey;
                    JsonObject source=open;
                    if (mark<end) {
                        source=completed(branch.children.get(mark),1);
                        for (int i=mark+1;i<end;i++) append(source,completed(branch.children.get(i),2));
                        append(source,open);
                    }
                    if (source==null) source=SupplyGraph.node(key,1,"WAIT","待核算设备来源");
                    device(parent,key.canonicalKey(),route.device.displayName,route.step.machineId,source);
                }
                end=mark;
                open=parent;
            }
            if (open!=null && end==0 && (depth>0 || head instanceof Begin || need!=null && target.equals(need.key)))
                return open;
            if (end==1 && open==null && branch.path.isEmpty())
                return completed(branch.children.get(0),0);
            return SupplyGraph.node(target,qty,"SEARCH","选择当前路线");
        }
    }

    private void publishBranch() {
        if (liveBranch==null || !liveBranch.blocker.isEmpty()
                || liveBranch.path.size()>64) {
            graph.frame(SupplyGraph.node(e.target,needed,"SEARCH","查找可用路线"));
            return;
        }
        graph.frame(new LiveTree(liveBranch).root(e.target,needed));
    }

    // Stop can arrive between two throttled frames. Freeze the actual checkpoint
    // before the session publishes its terminal state and releases the ledger.
    public void freezeDraft() {
        if (graph==null || best!=null) return;
        if (propagating) graph.snapshot();
        else publishBranch();
    }

    private Branch liveBranch;
    private long nextDraft;

    private void explore(Branch b) {
        while (b!=null) {
            liveBranch=b;
            if (e.cancelled.getAsBoolean()) throw new CancellationException();
            if ((visited & 255)==0 && System.nanoTime()>=nextDraft) {
                publishBranch();
                nextDraft=System.nanoTime()+350_000_000L;
            }
            if ((visited & 31)==0 || b.work.peek() instanceof Need) sample(b);
            if ((visited++ & 255)==0) {
                LockSupport.parkNanos(1_500_000L);
                checkMemory();
            }
            if (b.work.isEmpty()) {
                complete(b);
                if (best!=null) return;
                b=next(b);
                continue;
            }
            try {
                Work work=b.work.pop();
                if (work instanceof Seal s) { seal(b,s); continue; }
                if (work instanceof Need || work instanceof Slot || work instanceof Tool)
                    b.work.push(new Seal(local.size(),work));
                if (work instanceof Need n) {
                    Problem problem=b.problem(n);
                    Continuation state=b.state(problem);
                    if (seen.containsKey(state)) { cacheHits++; cuts++; b=next(b); continue; }
                    remember(seen,state,true,8192);
                    if (!recipes(b,n,problem,null)) b=next(b);
                } else if (!advance(b,work)) b=next(b);
            } catch (ArithmeticException overflow) {
                limitations.add("数量超过游戏可表示范围");
                b=next(b);
            }
        }
    }

    private static <K,V> void remember(Map<K,V> cache,K key,V value,int capacity) {
        if (cache.size()>=capacity) cache.remove(cache.keySet().iterator().next());
        cache.put(key,value);
    }

    private boolean advance(Branch b, Work job) {
        if (job instanceof Retry retry) {
            graph.fallback(retry.need.key,retry.need.uses>0,retry.previous);
            return candidatesFor(b,retry.need,b.problem(retry.need),null,null,retry.previous);
        }
        if (job instanceof Slot s) return slot(b,s);
        if (job instanceof Split s) {
            exploredBatches++;
            // A later candidate read may have exposed a longer forced loop.
            boolean independent=false;
            for (ItemKey k:s.slot.spec.alternatives) {
                if (k!=null && !active(b,k,null) && !forcedLoop(b,k)) { independent=true; break; }
            }
            if (!independent) { cuts++; return false; }
            int unit=Math.max(1,s.slot.spec.count);
            if (unit<s.slot.qty-s.left) save(new Fork(new Branch(b),List.of(new Split(s.slot,s.left+unit)),0));
            b.work.push(new Group(b.children.size(),s.slot.qty));
            b.work.push(new Slot(s.slot.spec,s.slot.qty-s.left));
            b.work.push(new Slot(s.slot.spec,s.left,false));
        } else if (job instanceof Group g) {
            List<RecipeTreeNode> sources=b.pop(g.mark);
            if (sources.size()!=2) throw new IllegalStateException("分批来源数量错误");
            int produced=Math.addExact(sources.get(0).craftedCount,sources.get(1).craftedCount);
            b.children.add(new RecipeTreeNode(sources.get(0).item,g.qty,0,produced,null,null,
                    0,false,false,"分批取得",sources));
        } else if (job instanceof Combine c) {
            RecipeTreeNode n=b.children.remove(b.children.size()-1);
            if (c.key.equals(n.item) && (n.recipe!=null || n.children.isEmpty()))
                b.children.add(n.withAllocatedInputs(c.qty,c.stock+n.fromStockCount+n.fromEarlierStages,c.earlier+n.fromEarlierStages));
            else b.children.add(new RecipeTreeNode(c.key,c.qty,0,n.craftedCount,null,null,0,false,false,
                    "分批取得",List.of(RecipeTreeNode.allocated(c.key,c.stock,c.earlier,false),n)));
        } else if (job instanceof Route r) {
            // A previously queued fork may predate the proof that a dependency is closed.
            if (graph.excludes(r,b.stock,b.built.keySet(),b.tools)) {
                cuts++;
                fail(b,name(r.step.primaryOutput)+" · 已排除无独立起步来源的循环");
                return false;
            }
            boolean fresh=r.device!=null && !b.built.containsKey(r.device.id);
            if (fresh && b.available(r.device.itemKey)==0 && !gatherable(r.device.itemKey)
                    && graph.blocked(r.device.itemKey,false,b.stock,b.built.keySet(),b.tools)) {
                cuts++;
                fail(b,r.device.displayName+" · 缺少独立建设来源");
                return false;
            }
            b.path.add(new ActiveGoal(r.step.primaryOutput,fresh?r.device:null));
            // A resumed checkpoint may now have more catalog information. Walk mandatory
            // conversions before opening a machine, allocating tools or expanding siblings.
            for (IngredientSpec spec:r.step.inputs) {
                if (spec.isProgrammedCircuit || spec.nonConsumed || spec.count<=0
                        || spec.alternatives.size()!=1) continue;
                ItemKey k=spec.alternatives.get(0);
                if (k!=null && forcedLoop(b,k)) {
                    graph.backEdge(r.step,k);
                    return cycle(b,k,"必需输入回到未完成的目标");
                }
            }
            b.work.push(new Begin(r));
            if (fresh) {
                if (!b.pending.add(r.device.id)) { fail(b,"建设循环 "+r.device.displayName); return false; }
                b.work.push(new Prepare(r,b.children.size()));
                b.work.push(new Slot(IngredientSpec.consumed(r.device.itemKey,1),1));
            }
        } else if (job instanceof Prepare p) return prepare(b,p);
        else if (job instanceof Install i) return install(b,i);
        else if (job instanceof Begin start) return begin(b,start.route);
        else if (job instanceof Finish f) return finish(b,f);
        else if (job instanceof Tool t) return tool(b,t,null);
        else if (job instanceof Credit c) return tool(b,c.tool,c);
        else if (job instanceof Take t) return allocate(b,t);
        else if (job instanceof Gather g) {
            ItemKey k=g.item;
            GatherInfo info=e.gatherInfo(k);
            b.gathered.merge(k,(long)g.qty,Long::sum);
            b.cost[0]+=units(k,g.qty)*(2.0+info.tier);
            b.children.add(RecipeTreeNode.missingLeaf(k,g.qty,0,false,e.gatherReason(k,g.qty,info)));
        } else throw new IllegalStateException("未知搜索动作");
        return true;
    }
    private record Gather(ItemKey item,int qty) implements Work {}
    private record Take(Slot slot,ItemKey first,boolean skipStock) implements Work {}

    /** An unfinished output has no stock value. Splits, unrelated byproducts, tools and
     * installed machines cannot discharge it. A commissioning route can obtain its own
     * starter elsewhere, with that exact device excluded by pending until installation.
     * Wildcard requests are checked again against the concrete output of each recipe. */
    private boolean active(Branch b,ItemKey key,ItemKey selecting) {
        if (key.equals(selecting)) return true;
        for (int i=b.path.size()-1;i>=0;i--) {
            ActiveGoal goal=b.path.get(i);
            if (!key.equals(goal.key)) continue;
            if (goal.commissioning==null || !b.pending.contains(goal.commissioning.id)) return true;
        }
        return false;
    }

    private boolean pendingMachine(Branch b,String machine) {
        for (ActiveGoal goal:b.path) {
            BuildDevice d=goal.commissioning;
            if (d!=null && b.pending.contains(d.id) && d.stationType.equalsIgnoreCase(machine)) return true;
        }
        return false;
    }

    boolean gatherable(ItemKey key) {
        if (inventoryMode) return false;
        GatherInfo info=e.gatherInfo(key);
        return info!=null && info.accessible && !e.policy.pins.containsKey(key.canonicalKey());
    }

    private boolean cycle(Branch b,ItemKey key,String detail) {
        cuts++;
        boolean locked=e.policy.pins.containsKey(key.canonicalKey());
        fail(b,(locked?"锁定配方循环 ":"循环 ")+key.displayName+" → "+detail);
        return false;
    }

    /** Return a mandatory back edge only when every possible input for a slot is on
     * the path and independently available units cannot cover that slot. */
    private ItemKey circularInput(Branch b,RecipeStep step,int batches) {
        ItemKey out=step.primaryOutput;
        Map<List<ItemKey>,Long> required=null;
        for (IngredientSpec spec:step.inputs) {
            if (spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
            if (spec.nonConsumed && step.usesReusableInputs()) continue;
            if (!spec.nonConsumed && spec.count<=0) continue;
            ItemKey blocked=null;
            for (ItemKey k:spec.alternatives) {
                if (k==null || spec.nonConsumed && !e.policy.allowsAlternative(spec,k)) continue;
                if (!active(b,k,out) || !spec.nonConsumed && gatherable(k)) {
                    blocked=null;
                    break;
                }
                blocked=k;
            }
            if (blocked==null) continue;
            if (spec.nonConsumed) {
                boolean wears=step.isCraftingRecipe() || step.isTreeFarm();
                if (!b.tools.covers(spec,b.stock,e.policy,wears?batches:1,wears)) return blocked;
            } else {
                if (required==null) required=new HashMap<>();
                long left=required.merge(spec.alternatives,(long)spec.count*batches,Long::sum);
                for (ItemKey k:b.stock.keySet()) {
                    if (spec.accepts(k)) left-=b.available(k);
                    if (left<=0) break;
                }
                if (left>0) return blocked;
            }
        }
        return null;
    }

    private boolean slot(Branch b,Slot s) {
        List<ItemKey> alts=new ArrayList<>(new LinkedHashSet<>(s.spec.alternatives));
        alts.removeIf(Objects::isNull);
        if (alts.isEmpty()) { fail(b,"空输入 "+s.spec.label); return false; }
        List<ItemKey> existing=new ArrayList<>();
        long available=0;
        for (ItemKey k:b.stock.keySet()) if (b.available(k)>0 && s.spec.accepts(k)) {
            existing.add(k);
            available+=b.available(k);
        }
        existing.sort(Comparator.comparingInt((ItemKey k)->-b.available(k)));
        alts.sort(Comparator.comparingDouble((ItemKey k)->gatherable(k)?0:graph.rank(k,false))
                .thenComparingInt(reach::rank));
        List<Work> choices=new ArrayList<>();
        for (ItemKey k:existing) choices.add(new Take(s,k,false));
        boolean produce=false, gather=false;
        for (ItemKey k:alts) {
            if (graph.noRecipe(k,false) && !gatherable(k)) { cuts++; continue; }
            if (!active(b,k,null)) {
                if ((alts.size()==1 || catalog.containsKey(k)) && forcedLoop(b,k)) {
                    cuts++;
                    continue;
                }
                choices.add(new Take(s,k,true));
                produce=true;
            } else if (gatherable(k)) {
                choices.add(new Gather(k,s.qty));
                gather=true;
            } else cuts++;
        }
        if (!produce && !gather && available<s.qty) {
            if (alts.stream().allMatch(k->graph.noRecipe(k,false))) {
                fail(b,s.spec.label+" · 无可用配方且现货不足");
                return false;
            }
            return cycle(b,alts.get(0),"现货和前序余料不足");
        }
        // Only split whole parent batches. Never resurrect an excluded manufacturing route.
        int unit=Math.max(1,s.spec.count);
        if (produce && s.mix && s.qty>unit && s.qty%unit==0) choices.add(new Split(s,unit));
        choose(b,choices);
        return true;
    }

    private boolean allocate(Branch b,Take t) {
        Slot s=t.slot;
        if (t.skipStock) {
            b.work.push(new Need(t.first,s.qty,0));
            return true;
        }
        int available=b.available(t.first);
        int take=Math.min(s.qty,available);
        if (s.spec.count>1 && take<s.qty && s.spec.alternatives.size()>1) {
            take-=take%s.spec.count;
            if (take==0) return false;
        }
        GatherInfo info=e.gatherInfo(t.first);
        int earlier=b.take(t.first,take,info==null?0:info.tier);
        if (take==s.qty) {
            b.children.add(RecipeTreeNode.allocated(t.first,take,earlier,false));
        }
        else {
            b.work.push(new Combine(t.first,s.qty,take,earlier));
            b.work.push(new Slot(s.spec,s.qty-take,s.mix));
        }
        return true;
    }

    private List<RecipeStep> candidates(ItemKey item) {
        try {
            List<RecipeStep> indexed=e.source.findRecipesProducing(item);
            if (indexed==null) { unreadable.add(item); limitations.add("部分配方未能读取"); return List.of(); }
            // Keep carving groups out of MES, including pins and diagnostics.
            // The shared index remains available for manual carving.
            List<RecipeStep> all=indexed.stream()
                    .filter(step->step==null || step.kind!=RecipeStep.Kind.CHISEL).toList();
            filtered+=indexed.size()-all.size();
            List<RecipeStep> enabled=e.source.disabledRecipes().enabled(all);
            disabled+=all.size()-enabled.size();
            List<RecipeStep> productive=RecipeDirection.productionRecipes(enabled);
            filtered+=enabled.size()-productive.size();
            List<SourceNote> removed=new ArrayList<>();
            if (enabled.size()<all.size()) for (RecipeStep step:all)
                if (step!=null && e.source.disabledRecipes().contains(step)) excluded(removed,step,"配方已禁用");
            if (productive.size()<enabled.size()) for (RecipeStep step:enabled)
                if (step!=null && RecipeDirection.productionRecipes(List.of(step)).isEmpty())
                    excluded(removed,step,"非生产方向或回收配方");
            List<RecipeStep> result=new ArrayList<>();
            Set<RecipeStep> unique=Collections.newSetFromMap(new IdentityHashMap<>());
            for (var step:productive) {
                if (step==null || step.primaryOutput==null ||
                        !ProductionPlanner.matchesTargetOrToolFamily(step.primaryOutput,item)) {
                    if (step!=null) excluded(removed,step,"产物或工具类型不匹配");
                    filtered++;
                    continue;
                }
                if (!unique.add(step)) { duplicate++; continue; }
                result.add(step);
            }
            if (!removed.isEmpty()) omitted.put(item,removed);
            return result;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            unreadable.add(item);
            limitations.add("部分配方未能读取");
            return List.of();
        }
    }

    private List<RecipeStep> readCandidates(ItemKey item) {
        List<RecipeStep> result=catalog.computeIfAbsent(item,this::candidates);
        if (queried.add(item)) {
            recipesRead+=result.size();
            productsRead++;
        }
        return result;
    }

    // Cache only a structural implication. Whether it closes a loop depends on this
    // branch's stock, active goals and gathering policy and must never be cached globally.
    private Optional<ItemKey> forcedInput(ItemKey item) {
        ItemKey forced=null;
        String pin=e.policy.pins.get(item.canonicalKey());
        for (RecipeStep raw:readCandidates(item)) {
            if (e.cancelled.getAsBoolean()) throw new CancellationException();
            if (pin!=null && !PinnedRecipeSpec.matchesPinned(raw,pin)) continue;
            if (raw.outputChance<10000) continue;
            RecipeStep step=pin==null?raw:PinnedRecipeSpec.narrowStepToPinnedInputs(raw,pin);
            ItemKey next=null;
            for (IngredientSpec spec:step.inputs) {
                if (spec.isProgrammedCircuit || !spec.nonConsumed && spec.count==0) continue;
                if (spec.nonConsumed || spec.alternatives.size()!=1) return Optional.empty();
                ItemKey key=spec.alternatives.get(0);
                if (key==null || key.meta==ItemKey.WILDCARD_META || next!=null && !next.equals(key))
                    return Optional.empty();
                next=key;
            }
            if (next==null || forced!=null && !forced.equals(next)) return Optional.empty();
            forced=next;
        }
        return Optional.ofNullable(forced);
    }

    /** Check forced conversions iteratively before scheduling any partition of a batch. */
    private boolean forcedLoop(Branch b,ItemKey key) {
        if (key.meta==ItemKey.WILDCARD_META) return false;
        Set<ItemKey> chain=null;
        while (key!=null) {
            if (e.cancelled.getAsBoolean()) throw new CancellationException();
            if (b.available(key)>0 || gatherable(key)) return false;
            boolean loop=active(b,key,null) || chain!=null && chain.contains(key);
            ItemKey next=loop?null:forcedInputs.computeIfAbsent(key,this::forcedInput).orElse(null);
            if (!loop && next==null) return false;
            for (ItemKey stock:b.stock.keySet())
                if (stock.matches(key) && b.available(stock)>0) return false;
            if (loop) return true;
            if (chain==null) chain=new HashSet<>();
            chain.add(key);
            key=next;
        }
        return false;
    }

    private boolean recipes(Branch b,Need n,Problem problem,List<Route> index) {
        if (index==null) {
            if (n.uses==0 && gatherable(n.key)) {
                b.work.push(new Gather(n.key,n.qty));
                return true;
            }
            if (graph.blocked(n.key,n.uses>0,b.stock,b.built.keySet(),b.tools)) {
                cuts++;
                fail(b,name(n.key)+" · 当前条件下没有独立起步来源");
                return false;
            }
            Route locked=graph.locked(n.key,n.uses>0);
            if (locked!=null) {
                cacheHits++;
                return candidatesFor(b,n,problem,null,locked,null);
            }
            List<Work> cached=routesByNeed.get(problem);
            if (cached!=null) {
                cacheHits++;
                if (cached.isEmpty()) return false;
                choose(b,cached);
                return true;
            }
        }
        return candidatesFor(b,n,problem,index,null,null);
    }

    private boolean candidatesFor(Branch b,Need n,Problem problem,List<Route> index,
                                  Route locked,Route tried) {
        ItemKey item=n.key;
        List<Work> choices=new ArrayList<>();
        String pin=e.policy.pins.get(item.canonicalKey());
        boolean gather=n.uses==0 && gatherable(item);
        if (active(b,item,null)) {
            if (!gather) return cycle(b,item,"尚未完成的需求");
            b.work.push(new Gather(item,n.qty));
            return true;
        }
        boolean tool=n.uses>0 || ProductionPlanner.isBestMaterialToolTarget(item);
        e.stock.clear();
        e.stock.putAll(b.stock);
        List<Route> options=new ArrayList<>();
        String last="没有合法来源";
        String blockedBy=null;
        // A locked recipe still has to fit this quantity, inventory, tool policy,
        // commissioning path and station. Do not even enumerate its siblings yet.
        List<RecipeStep> candidates=locked==null?readCandidates(item):List.of(locked.step);
        List<SourceNote> notes=index==null?null:new ArrayList<>(omitted.getOrDefault(item,List.of()));
        for (RecipeStep raw:candidates) {
            if (e.cancelled.getAsBoolean()) throw new CancellationException();
            if (locked==null && pin!=null && !PinnedRecipeSpec.matchesPinned(raw,pin)) {
                excluded(notes,raw,"不符合指定配方");
                continue;
            }
            RecipeStep step=locked!=null || pin==null ? raw : narrowed.computeIfAbsent(pin,k->new IdentityHashMap<>())
                    .computeIfAbsent(raw,r->PinnedRecipeSpec.narrowStepToPinnedInputs(r,pin));
            int cap=e.options.maxVoltageTier;
            if (step.minTier>cap && !steamRecipe(step)) {
                last=excluded(notes,step,"配方需要 T"+step.minTier+"，电压上限 T"+cap);
                continue;
            }
            if (step.primaryOutputCount<=0) { last=excluded(notes,step,"无有效产量"); continue; }
            if (step.outputChance<10000) { last=excluded(notes,step,"不能保证产出"); continue; }
            ItemKey out=step.primaryOutput;
            if (active(b,out,null)) {
                excluded(notes,step,"循环依赖 "+out.displayName);
                blockedBy=out.displayName;
                cuts++;
                continue;
            }
            if (tool && !e.policy.accepts(out,ToolFacts.first(out))) { last=excluded(notes,step,"工具等级或材质不符"); continue; }
            if (n.uses>0 && ToolLedger.capacity(out)<=0) { last=excluded(notes,step,"工具耐久不可用"); continue; }
            int qty=n.uses>0 ? ToolLedger.copies(n.uses,ToolLedger.capacity(out)) : n.qty;
            int batches=1+(qty-1)/Math.max(1,step.primaryOutputCount);
            ItemKey loop=inventoryMode?null:circularInput(b,step,batches);
            if (loop!=null) {
                // A preceding byproduct could supply a seed missing from the initial state.
                if (index!=null) incomplete=true;
                else graph.backEdge(step,loop);
                excluded(notes,step,"循环依赖 "+loop.displayName);
                blockedBy=loop.displayName;
                cuts++;
                continue;
            }
            StationCheck station=e.stationCheck(step);
            ArrayList<BuildDevice> machines=new ArrayList<>();
            Set<String> limits=notes==null?null:new LinkedHashSet<>();
            if (inventoryMode && !station.ok && step.kind==RecipeStep.Kind.WATER_FILL
                    && station.reason==Rejection.Reason.STATION_MISSING) {
                // Preserve the empty container and missing supply in diagnostics.
                // RecipeGraph gates this edge until the diagnostic-only pass.
                machines.add(null);
            } else if (station.ok) {
                if (!supportsTier(station.station,step,cap)) {
                    last=excluded(notes,step,"所选站点不满足配方等级或电压上限");
                    continue;
                }
                machines.add(null);
            }
            else {
                last=station.detail;
                if (station.reason==Rejection.Reason.TOOL_UNVERIFIED) incomplete=true;
                if (!e.options.allowGhostStations || station.reason!=Rejection.Reason.STATION_MISSING
                        && station.reason!=Rejection.Reason.STATION_TIER_TOO_LOW) {
                    excluded(notes,step,station.detail);
                    continue;
                }
                if (step.requiredHeat>0 || step.requiresCleanroom) {
                    incomplete=true;
                    last=excluded(notes,step,"待建站点环境条件未核实");
                    limitations.add(last); continue;
                }
                String machine=step.machineId;
                for (Build build:b.built.values()) {
                    if (!build.machine.equals(machine) || build.device.tier<step.minTier) continue;
                    // A commissioned steel steam machine is catalogued as T2. Do
                    // not let it mask an MV electric upgrade for a later recipe.
                    if (step.kind==RecipeStep.Kind.GT_MACHINE) {
                        WorldStation spec=prototypes.getOrDefault(build.device.id,Optional.empty()).orElse(null);
                        if (spec==null || !supportsTier(spec,step,cap)) continue;
                    }
                    machines.add(build.device);
                    break;
                }
                if (machines.isEmpty()) {
                    if (pendingMachine(b,machine)) {
                        blockedBy="在建设备 "+machine;
                        cuts++;
                        continue;
                    }
                    boolean pending=false;
                    for (BuildDevice d:devices.computeIfAbsent(machine+"/"+step.minTier,
                            k->BuildDeviceCatalog.get().forMachineCandidates(machine,step.minTier))) {
                        if (d.itemKey==null || !d.enabled) continue;
                        if (b.pending.contains(d.id)) { pending=true; cuts++; continue; }
                        if (d.multiblock) {
                            incomplete=true;
                            limitations.add("多方块能力须现场核实");
                            if (limits!=null) limits.add("多方块能力须现场核实");
                            continue;
                        }
                        if (active(b,d.itemKey,out) && b.available(d.itemKey)==0 && !gatherable(d.itemKey)) {
                            if (index!=null) incomplete=true;
                            blockedBy=d.displayName;
                            if (limits!=null) limits.add("建造设备依赖自身 · "+d.displayName);
                            cuts++;
                            continue;
                        }
                        machines.add(d);
                    }
                    if (machines.isEmpty() && pending) blockedBy="在建设备 "+machine;
                }
            }
            if (machines.isEmpty()) {
                if (notes!=null) excluded(notes,step,limits.isEmpty()?last+"，无可补建设备":String.join("，",limits));
                continue;
            }
            long shortage=inventoryMode?0:RecipeDirection.inputShortage(step,batches,b.stock,b.reserved);
            int wave=0, unknown=0;
            for (IngredientSpec spec:step.inputs) {
                if (spec.isProgrammedCircuit) continue;
                if (spec.nonConsumed && (step.usesReusableInputs()
                        || b.tools.covers(spec,b.stock,e.policy,batches,step.isCraftingRecipe()))) continue;
                int min=Routes.UNKNOWN;
                for (ItemKey k:spec.alternatives) {
                    if (k==null) continue;
                    if (b.available(k)>0) { min=0; break; }
                    if (!active(b,k,out) || gatherable(k)) min=Math.min(min,reach.rank(k));
                }
                wave=Math.max(wave,min);
                if (min>=Routes.UNKNOWN) unknown++;
            }
            int assembly=tool ? (inventoryMode?ToolLedger.starterRank(step,unknown==0,b.stock)
                    :ToolLedger.assemblyRank(step,batches,b.stock,b.reserved)) : 0;
            int metal=RecipeDirection.ingotRank(step,inventoryMode?unknown==0:shortage==0);
            double estimate=weights[0]*step.consumedInputsPerOutput()+weights[3]*Math.max(1,step.durationTicks)/20.0
                    +weights[2]*step.minTier+weights[5]+Math.log1p(shortage);
            int startOptions=options.size();
            for (BuildDevice d:machines) {
                if (d!=null && step.kind==RecipeStep.Kind.GT_MACHINE) {
                    WorldStation proto=prototypes.computeIfAbsent(d.id,
                            id->Optional.ofNullable(BuildDeviceCatalog.prototype(d))).orElse(null);
                    if (proto==null) {
                        incomplete=true;
                        limitations.add("缺少部分机器的物理规格");
                        if (limits!=null) limits.add("缺少机器物理规格");
                        continue;
                    }
                    if (!supportsTier(proto,step,cap)) {
                        last=steam(proto)?"蒸汽机最高支持 32 EU/t":"电力设备超出 T"+cap+" 上限";
                        if (limits!=null) limits.add(last);
                        continue;
                    }
                    boolean circuit=proto.supportsCircuit(step.requiredCircuit);
                    if (!circuit || !StageMetrics.machineSlots(step).fits(proto,step)) {
                        last=!circuit?"不支持电路 #"+step.requiredCircuit:"输入或输出槽位不足";
                        if (limits!=null) limits.add(last);
                        continue;
                    }
                }
                if (step.usesReusableInputs() && step.reusableInputs(station.station,b.stock)==null) {
                    incomplete=true;
                    last="缺机内或库存催化剂";
                    if (limits!=null) limits.add(last);
                    continue;
                }
                boolean fresh=d!=null && !b.built.containsKey(d.id);
                double setup=fresh ? weights[1]*(1+Math.max(0,d.tier)) : 0;
                int order=wave+assembly*30+metal*4+unknown*6;
                if (fresh) {
                    int start=reach.rank(d.itemKey);
                    if (start>=Routes.UNKNOWN) order+=15;
                    else if (start>=Routes.GATHER) order+=4;
                }
                if (fresh && step.kind!=RecipeStep.Kind.CRAFTING_3X3 && step.kind!=RecipeStep.Kind.SMELTING)
                    order+=10;
                Route option=new Route(step,station.station,d,qty,batches,n.uses,order,estimate+setup);
                options.add(option);
                if (notes!=null) {
                    String device=d!=null?d.displayName:station.station!=null?station.station.displayName:"";
                    SourceNote note=new SourceNote(step,device,"通过初筛，未展开");
                    notes.add(note);
                    notesByRoute.put(option,note);
                }
            }
            if (notes!=null) {
                if (options.size()==startOptions) excluded(notes,step,limits.isEmpty()?last:String.join("，",limits));
                else if (!limits.isEmpty()) excluded(notes,step,"其他设备 · "+String.join("，",limits));
            }
        }
        if (notes!=null) reports.put(reportKey(item.canonicalKey(),n.uses>0),List.copyOf(notes));
        String preferred=e.policy.preferred.get(item.canonicalKey());
        options.sort(Comparator.comparingInt((Route r)->r.wave>=Routes.UNKNOWN ? 2:r.wave>=Routes.GATHER ? 1:0)
                .thenComparingInt(r->tool ? e.policy.preference(r.step.primaryOutput,ToolFacts.first(r.step.primaryOutput)):0)
                .thenComparingInt(r->tool ? ToolLedger.gradeRank(r.step.primaryOutput):0)
                .thenComparingInt(r->preferred!=null && PinnedRecipeSpec.matchesPinned(r.step,preferred)?0:1)
                .thenComparingInt(Route::wave).thenComparingDouble(Route::estimate));
        if (index!=null) {
            index.addAll(options);
            unavailable=pin!=null?"锁定配方不可用":blockedBy!=null?"循环依赖 "+blockedBy:last;
            return !options.isEmpty();
        }
        // Filter before branching, so a closed material chain cannot cause a detour
        // through every recipe for a workbench or furnace that would have served it.
        int before=options.size();
        options.removeIf(r->graph.excludes(r,b.stock,b.built.keySet(),b.tools));
        if (options.size()<before) {
            cuts+=before-options.size();
            if (options.isEmpty()) last="已排除无独立起步来源的循环";
        }
        if (locked!=null) {
            Route selected=null;
            for (Route option:options) if (SupplyGraph.same(locked,option)) { selected=option; break; }
            if (selected!=null) {
                save(new Fork(new Branch(b),List.of(new Retry(n,locked)),0));
                b.work.push(selected);
                return true;
            }
            graph.fallback(item,n.uses>0,locked);
            return candidatesFor(b,n,problem,null,null,locked);
        }
        if (tried!=null) options.removeIf(option->SupplyGraph.same(tried,option));
        if (gather) choices.add(new Gather(item,n.qty));
        choices.addAll(options);
        // Cache within the same inventory, tool, commissioning and ancestry context.
        if (tried==null && choices.size()<=256) remember(routesByNeed,problem,List.copyOf(choices),2048);
        if (choices.isEmpty()) {
            if (blockedBy!=null) return cycle(b,item,blockedBy);
            fail(b,item.displayName+" · "+(pin!=null ? "锁定配方不可用":last));
            return false;
        }
        choose(b,choices);
        return true;
    }

    Layout startingLayout(BuildDevice device) {
        return layout(List.of(),device);
    }

    Layout layout(List<String> prior,BuildDevice device) {
        var ids=new ArrayList<>(prior);
        ids.add(device.id);
        return layouts.computeIfAbsent(List.copyOf(ids),planner::quote);
    }

    private Layout layout(Branch b,BuildDevice device) {
        return layout(List.copyOf(b.built.keySet()),device);
    }

    private boolean prepare(Branch b,Prepare p) {
        Layout quote=layout(b,p.route.device);
        if (!quote.problem.isEmpty()) {
            if (b.blocker.isEmpty()) b.blocker=quote.problem;
            limitations.add("工作排待核实");
        }
        b.work.push(new Install(p.route,p.mark,quote));
        for (var cost:quote.supplies.entrySet())
            b.work.push(new Slot(IngredientSpec.consumed(cost.getKey(),cost.getValue()),cost.getValue()));
        return true;
    }

    private boolean install(Branch b,Install i) {
        Route r=i.route;
        BuildDevice d=r.device;
        if (!layout(b,d).equals(i.layout)) {
            limitations.add("配套建设改变排布局");
            fail(b,"建设顺序改变了工作排"); return false;
        }
        List<RecipeTreeNode> items=b.pop(i.mark);
        b.built.put(d.id,new Build(d,r.step.machineId,r.step.minTier,i.layout,items));
        b.pending.remove(d.id);
        b.cost[1]+=1+Math.max(0,d.tier)+i.layout.supplies.values().stream().mapToInt(v->v).sum();
        b.cost[5]+=2;
        return true;
    }

    private boolean begin(Branch b,Route r) {
        RecipeStep step=r.step;
        // Construction may have consumed the inventory that made this route possible.
        ItemKey loop=circularInput(b,step,r.batches);
        if (loop!=null) {
            graph.backEdge(step,loop);
            return cycle(b,step.primaryOutput,loop.displayName);
        }
        List<RecipeTreeNode> reusable=step.reusableInputs(r.station,b.stock);
        if (reusable==null) { fail(b,"缺机内或库存催化剂"); return false; }
        int mark=b.children.size();
        b.work.push(new Finish(r,mark,b.reserved));
        Map<ItemKey,Integer> hold=new HashMap<>();
        for (RecipeTreeNode item:reusable) if (item.fromStockCount>0) hold.merge(item.item,1,Integer::sum);
        b.reserved.forEach((k,v)->hold.merge(k,v,Math::max));
        b.reserved=Map.copyOf(hold);
        b.children.addAll(reusable);
        List<IngredientSpec> inputs=IngredientSpec.allocationOrder(step.inputs);
        for (int j=inputs.size()-1;j>=0;j--) {
            IngredientSpec s=inputs.get(j);
            if (s.isProgrammedCircuit) continue;
            if (s.nonConsumed) {
                if (!step.usesReusableInputs()) {
                    boolean wears=step.isCraftingRecipe() || step.isTreeFarm();
                    b.work.push(new Tool(s,wears?r.batches:1,wears,mark));
                }
            } else if (s.count>0) b.work.push(new Slot(s,Math.multiplyExact(s.count,r.batches)));
        }
        return true;
    }

    private boolean tool(Branch b,Tool t,Credit credit) {
        Set<String> occupied=new HashSet<>();
        for (int i=t.mark;i<b.children.size();i++) {
            var other=b.children.get(i).tool;
            if (other!=null) for (var piece:other.pieces)
                occupied.add(piece.key+"/"+piece.planned+"/"+piece.ordinal);
        }
        ToolLedger.Need use=new ToolLedger.Need(t.uses);
        List<RecipeTreeNode> made=List.of();
        if (credit!=null) {
            made=b.pop(credit.start);
            var node=made.get(0);
            if (!t.spec.accepts(node.item)) return false;
            use.shortage=credit.partial.shortage;
            use.pieces.addAll(credit.partial.pieces);
            use.made=node.craftedCount;
            b.tools.credit(node.item,use.made);
            for (var piece:use.pieces) occupied.add(piece.key+"/"+piece.planned+"/"+piece.ordinal);
        }
        b.tools.take(t.spec,b.stock,e.policy,occupied,use,t.wears);
        if (use.shortage>0) {
            if (!e.policy.manufacture || credit!=null) { fail(b,"工具不足 "+t.spec.label); return false; }
            List<Work> options=new ArrayList<>();
            for (ItemKey k:new LinkedHashSet<>(t.spec.alternatives)) {
                if (k==null || !e.policy.allowsAlternative(t.spec,k)) continue;
                if (active(b,k,null) || graph.noRecipe(k,true)) { cuts++; continue; }
                options.add(new Need(k,1,use.shortage));
            }
            options.sort(Comparator.comparingDouble((Work o)->graph.rank(((Need)o).key,true))
                    .thenComparingInt(o->reach.rank(((Need)o).key)));
            if (options.isEmpty()) { fail(b,"无独立工具来源 "+t.spec.label); return false; }
            b.work.push(new Credit(t,use,b.children.size()));
            choose(b,options);
            return true;
        }
        ItemKey key=made.isEmpty()?null:made.get(0).item;
        Map<ItemKey,Integer> hold=new HashMap<>(b.reserved);
        for (var piece:use.pieces) {
            if (!piece.planned) {
                ItemKey physical=ItemKey.fromCanonicalKey(piece.key);
                if (physical!=null) hold.merge(physical,piece.ordinal,Math::max);
            }
            if (key==null) {
                for (ItemKey k:t.spec.alternatives) if (k.canonicalKey().equals(piece.key)) { key=k; break; }
            }
            if (piece.spent>0) b.cost[4]+=piece.spent*(double)Math.max(1,piece.perCraft)/Math.max(1L,piece.maximum);
            b.tier=Math.max(b.tier,piece.grade);
        }
        b.reserved=Map.copyOf(hold);
        if (key==null) key=t.spec.alternatives.get(0);
        b.children.add(new RecipeTreeNode(key,1,0,0,null,null,0,true,false,
                use.made>0?"制造 "+use.made+" 件":"复用",made).toolUse(use));
        return true;
    }
    private boolean finish(Branch b,Finish f) {
        Route r=f.route;
        RecipeStep step=r.step;
        b.reserved=f.reserved;
        List<RecipeTreeNode> kids=b.pop(f.mark);
        b.path.remove(b.path.size()-1);
        RecipeTreeNode node=produce(b,r,kids);
        if (node==null) return false;
        b.children.add(node);
        if (b.blocker.isEmpty() && b.work.peek() instanceof Seal seal && seal.demand instanceof Need request)
            graph.accounted(request.key,r);
        return true;
    }

    RecipeTreeNode produce(Branch b,Route r,List<RecipeTreeNode> kids) {
        RecipeStep step=r.step;
        int output=Math.multiplyExact(r.batches,step.primaryOutputCount);
        if (output<r.required) return null;
        if (r.uses==0) b.add(step.primaryOutput,output-r.required);
        for (var extra:step.extraOutputs) if (extra.item!=null && extra.count>0)
            b.add(extra.item,Math.multiplyExact(r.batches,extra.count));
        WorldStation machineSpec=r.device==null?r.station:prototypes.getOrDefault(r.device.id,Optional.empty()).orElse(null);
        if (!steam(machineSpec)) b.tier=Math.max(b.tier,Math.max(step.minTier,r.device==null?0:r.device.tier));
        b.cost[2]=b.tier;
        b.cost[3]+=Math.max(1,step.durationTicks)*(double)r.batches/20;
        b.cost[5]+=1+kids.size();
        RecipeTreeNode node;
        if (r.device==null) {
            node=new RecipeTreeNode(step.primaryOutput,r.required,0,output,step,r.station,r.batches,false,false,
                    RecipeTreeNode.productionNote(step,r.station,r.batches,false),kids);
        } else {
            BuildDevice d=r.device;
            Build build=b.built.get(d.id);
            if (build==null) return null;
            RecipeTreeNode machine=build.items.get(0);
            if (build.items.size()>1) {
                var all=new ArrayList<>(machine.children);
                all.addAll(build.items.subList(1,build.items.size()));
                machine=machine.withChildren(all);
            }
            node=new RecipeTreeNode(step.primaryOutput,r.required,0,output,step,r.batches,false,false,
                    "待建 · "+d.displayName,kids,step.machineId,d.displayName,step.minTier,d.id,
                    d.itemKey.canonicalKey(),d.itemKey).withMachineTree(machine);
        }
        return node;
    }

    private void complete(Branch b) {
        if (b.children.size()!=1 || !b.pending.isEmpty() || !b.path.isEmpty() || !b.reserved.isEmpty()) return;
        RecipeTreeNode root=b.children.get(0);
        if (root.requiredCount!=needed && needed!=0) return;
        double cost=score(b);
        boolean blocked=!b.blocker.isEmpty();
        if (best!=null || blocked && diagnostic!=null) return;
        List<Gap> gaps=new ArrayList<>();
        List<Material> materials=new ArrayList<>();
        Set<ItemKey> keys=new LinkedHashSet<>(b.used.keySet());
        keys.addAll(b.gathered.keySet());
        keys.addAll(b.reused.keySet());
        keys.addAll(b.surplus.keySet());
        for (ItemKey k:keys) {
            long gathered=b.gathered.getOrDefault(k,0L), used=b.used.getOrDefault(k,0L), earlier=b.reused.getOrDefault(k,0L);
            if (used>e.initialStock.getOrDefault(k,0)) throw new IllegalStateException("重复扣料 "+k.displayName);
            GatherInfo info=e.gatherInfo(k);
            if (gathered>0) {
                int count=Math.toIntExact(gathered);
                gaps.add(inventoryMode?e.makeGap(Gap.Kind.MISSING,k,count,"缺少 "+name(k)+" ×"+count)
                        :e.makeGap(Gap.Kind.GATHER,k,count,e.gatherReason(k,count,info)));
            }
            materials.add(new Material(k.canonicalKey(),k.displayName,k.isFluid()||k.isSmelteryFluid()?"mB":"件",
                    used+earlier+gathered,used,earlier,gathered,b.surplus.getOrDefault(k,0),
                    info==null?"":info.dimLabel()));
        }
        materials.sort(Comparator.comparingLong(Material::gather).reversed().thenComparing(Material::key));
        List<GhostMachine> ghosts=new ArrayList<>();
        for (Build build:b.built.values()) {
            BuildDevice d=build.device;
            ghosts.add(new GhostMachine(build.machine,d.displayName,build.tier,d.id,d.itemKey.canonicalKey(),1));
        }
        if (blocked) gaps.add(e.makeGap(Gap.Kind.STATION,e.target,needed,b.blocker));
        int visits=(int)Math.min(Integer.MAX_VALUE,visited);
        Stats stats=new Stats(visits,(System.nanoTime()-e.startNanos)/1_000_000L,false,Truncation.NONE,false,
                visits,0,false,inventoryMode?0:b.gathered.size(),0,0,0);
        String summary=blocked ? b.blocker : "完整方案 · 待建 "+ghosts.size()+" 台 · 需采集 "+b.gathered.size()+" 种";
        boolean shortage=inventoryMode && !b.gathered.isEmpty();
        if (inventoryMode) {
            outcome=blocked?(missingSources.isEmpty()?"BLOCKED":"UNRESOLVED"):shortage?"SHORTAGE":"READY";
            summary=blocked?("条件待核实 · "+impediments.size()+" 项阻塞 · 待采集 "+b.gathered.size()+" 种"):shortage?"材料不齐 · 待采集 "+b.gathered.size()+" 种":
                    needed==0?"库存已满足":"可执行 · 待建 "+ghosts.size()+" 台";
        }
        boolean partial=blocked || shortage;
        SimulationResult result=new SimulationResult(blocked?Status.UNKNOWN:shortage?Status.INFEASIBLE:Status.FEASIBLE,e.target,
                e.targetCount,covered,needed,partial?null:root,partial?root:null,gaps,List.of(),ghosts,stats,summary,
                e.options.craftGoal,e.policy);
        List<Double> parts=new ArrayList<>();
        for (int i=0;i<6;i++) parts.add(b.cost[i]*weights[i]);
        Solution solution=new Solution(result,cost,List.copyOf(parts),List.copyOf(b.built.values()),
                List.copyOf(materials),b.blocker,visited);
        if (partial) { diagnostic=solution; reason=summary; publish.accept(solution); return; }
        best=solution;
        publish.accept(solution);
    }

    /** Rebind a frozen step only after its preceding PLACE steps. Replay uses registered recipes and live stock. */
    public static SimulationResult executionStep(RecipeTreeNode node,int need,Map<ItemKey,Integer> stock,
            List<WorldStation> stations,com.rtsforeman.legacy.world.BlockPos3 origin,ToolPolicy policy) {
        if (node==null || node.recipe==null || node.requiredCount-node.fromStockCount-node.fromEarlierStages!=need)
            return null;
        Options options=new Options();
        options.policy=policy;
        options.origin=origin;
        Engine runtime=new Engine(node.item,need,stock,stations,InGameRecipeSource.get(),options,()->false);
        RecipeTreeNode actual=rebind(node,runtime);
        if (actual==null) return null;
        Stats stats=new Stats(0,0,false,Truncation.NONE,false,0,0,false,0,0,0,0);
        return new SimulationResult(Status.FEASIBLE,node.item,need,0,need,actual,null,List.of(),List.of(),
                List.of(),stats,"已复核所选工序",true,policy);
    }

    private static RecipeTreeNode rebind(RecipeTreeNode n,Engine runtime) {
        if (n.missing || n.hasUnverifiedBranch) return null;
        List<RecipeTreeNode> children=new ArrayList<>();
        for (RecipeTreeNode child:n.children) {
            RecipeTreeNode actual=rebind(child,runtime);
            if (actual==null) return null;
            children.add(actual);
        }
        if (n.recipe==null) return n.withChildren(children);
        StationCheck station=runtime.stationCheck(n.recipe);
        if (!station.ok) return null;
        int allocated=n.fromStockCount+n.fromEarlierStages;
        return new RecipeTreeNode(n.item,n.requiredCount,0,n.craftedCount,n.recipe,station.station,
                n.batches,n.catalyst,false,RecipeTreeNode.productionNote(n.recipe,station.station,n.batches,false),
                children).withAllocatedInputs(n.requiredCount,allocated,n.fromEarlierStages).toolUse(n.tool);
    }

    public void release() {
        currentPath="";
        liveBranch=null;
        graph=null;
        if (held!=null) held.clear();
        if (unreadable!=null) unreadable.clear();
        if (routesByNeed!=null) routesByNeed.clear();
        local.clear();
        seen.clear();
        layouts.clear();
        queried.clear();
        devices.clear();
        prototypes.clear();
        notesByRoute.clear();
        omitted.clear();
        catalog.clear();
        if (narrowed!=null) narrowed.clear();
        forcedInputs.clear();
        queued=0;
    }

    public String coverage() {
        return String.join("，",limitations);
    }
}
