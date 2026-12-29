package com.rtsforeman.legacy.production.recipe;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.production.recipe.JointSearch.Route;
import java.util.*;
import java.util.concurrent.CancellationException;

/**
 * Demand-driven AND/OR graph for one snapshot. Vertices mean "can start production",
 * never "owns this many units". Finite stock and wear are spent only in JointSearch.
 * Open one producer per requested vertex. A resolved vertex only wakes its dependants.
 * Physical accounting can reject that witness without invalidating unrelated vertices.
 */
final class SupplyGraph {
    private record Goal(ItemKey key, boolean tool) {}
    private static final double INF=Double.POSITIVE_INFINITY;
    private static final class Vertex {
        final Goal goal;
        final List<Rule> parents=new ArrayList<>(), rules=new ArrayList<>();
        List<Route> choices;
        int cursor;
        boolean visiting;
        Rule trying;
        boolean open, dead, uncertain, closed, hasLoops;
        String detail="";
        Rule best;
        double cost=INF;
        Vertex(Goal goal) { this.goal=goal; }
        boolean exhausted() { return choices!=null && cursor==choices.size(); }
    }
    private static final class Input {
        final int units;
        final boolean tool;
        final IngredientSpec spec;
        final List<Vertex> alternatives=new ArrayList<>();
        ItemKey seed;
        String source;
        double cost=INF;
        Vertex selected, active;
        Input(IngredientSpec spec) { this.spec=spec; tool=spec.nonConsumed; units=tool?1:Math.max(1,spec.count); }
        void seed(ItemKey item,String kind,double value) {
            if (value<cost) { seed=item; source=kind; cost=value; }
        }
        boolean refresh() {
            if (seed!=null || selected!=null) return true;
            boolean live=false;
            for (Vertex v:alternatives) {
                if (v.dead) continue;
                live=true;
                if (v.cost<INF) { selected=v; cost=v.cost; return true; }
            }
            return live;
        }
        Vertex display() {
            if (selected!=null) return selected;
            for (Vertex v:alternatives) if (!v.dead) return v;
            return alternatives.isEmpty()?null:alternatives.get(0);
        }
    }
    private static final class Rule {
        final Vertex out;
        final Route route;
        final List<Input> inputs=new ArrayList<>();
        boolean dead,queued,reported;
        Input loop;
        double cost=INF;
        Rule(Vertex out,Route route) { this.out=out; this.route=route; }
    }

    private final JointSearch owner;
    private final FeasibilitySimulator.Engine e;
    private final Map<ItemKey,Integer> initial;
    private final Map<Goal,Vertex> vertices=new LinkedHashMap<>();
    private final ArrayDeque<Vertex> path=new ArrayDeque<>();
    private final Map<Goal,Route> locks=new HashMap<>();
    private final ArrayDeque<Rule> updates=new ArrayDeque<>();
    private final Vertex root;
    private long nextFrame;
    private boolean settled, dirty=true, structureChanged=true;
    private final Set<ItemKey> coproducts=new HashSet<>();
    private final int qty;
    private int solved, rejected, switched;
    private String change="";

    SupplyGraph(JointSearch owner, FeasibilitySimulator.Engine e,int qty) {
        this.owner=owner;
        this.e=e;
        this.qty=qty;
        initial=Collections.unmodifiableMap(new LinkedHashMap<>(e.stock));
        root=demand(e.target,false);
        enter(root);
    }

    private Vertex demand(ItemKey key,boolean tool) {
        return vertices.computeIfAbsent(new Goal(key,tool),Vertex::new);
    }

    private void enter(Vertex v) {
        v.visiting=true;
        path.push(v);
    }

    private Input input(Rule rule,IngredientSpec spec) {
        boolean tool=spec.nonConsumed;
        Input in=new Input(spec);
        if (tool) {
            boolean wears=rule.route.step().isCraftingRecipe() || rule.route.step().isTreeFarm();
            if (e.tools.covers(spec,initial,e.policy,1,wears)) {
                for (ItemKey k:initial.keySet()) if (spec.accepts(k) && e.policy.allowsAlternative(spec,k)
                        && e.tools.covers(spec,Map.of(k,initial.get(k)),e.policy,1,wears)) {
                    in.seed(k,"TOOL",0);
                    return in;
                }
            }
            if (!e.policy.manufacture) return in;
        } else {
            for (var entry:initial.entrySet()) {
                if (entry.getValue()>0 && spec.accepts(entry.getKey()))
                    in.seed(entry.getKey(),"STOCK",entry.getValue()>=in.units?0:0.5);
            }
            if (in.seed!=null && in.cost==0) return in;
            for (ItemKey k:spec.alternatives) if (k!=null && owner.gatherable(k))
                in.seed(k,"GATHER",1+e.gatherInfo(k).tier);
            if (in.seed!=null) return in;
        }
        List<ItemKey> keys=new ArrayList<>(new LinkedHashSet<>(spec.alternatives));
        keys.removeIf(Objects::isNull);
        keys.sort(Comparator.comparingInt(owner::hint));
        for (ItemKey k:keys) {
            if (tool && !e.policy.allowsAlternative(spec,k)) continue;
            // A direct self edge has no independent starter (stock and gathering checked above).
            if (k.equals(rule.route.step().primaryOutput)) continue;
            Vertex child=demand(k,tool);
            in.alternatives.add(child);
            child.parents.add(rule);
        }
        return in;
    }

    private void open(Vertex v) {
        structureChanged=true;
        if (v.choices==null) {
            v.open=true;
            owner.currentPath="读取来源 → "+name(v.goal.key);
            if (!v.goal.tool && owner.gatherable(v.goal.key)) {
                v.choices=List.of();
                v.cost=1+e.gatherInfo(v.goal.key).tier;
                solved++;
                notifyParents(v);
                return;
            }
            var sources=owner.sources(v.goal.key,v.goal.tool,initial);
            v.choices=sources.routes();
            for (Route candidate:v.choices) for (var extra:candidate.step().extraOutputs)
                if (extra.count>0 && extra.item!=null) coproducts.add(extra.item);
            v.uncertain=sources.incomplete();
            v.detail=sources.reason();
        }
        dirty=true;
        if (v.exhausted()) { closeIfDead(v); return; }
        Route route=v.choices.get(v.cursor++);
        if (v.cursor>1) {
            switched++;
            change=name(v.goal.key)+" · 前置未满足，改查第 "+v.cursor+" 条路线";
        }
        owner.observe(route,"已展开，前置待核实");
        Rule rule=new Rule(v,route);
        v.trying=rule;
        v.rules.add(rule);
        if (route.device()!=null) {
            rule.inputs.add(input(rule,IngredientSpec.consumed(route.device().itemKey,1)));
        }
        for (IngredientSpec spec:IngredientSpec.allocationOrder(route.step().inputs)) {
            if (spec.isProgrammedCircuit || !spec.nonConsumed && spec.count<=0) continue;
            if (spec.nonConsumed && route.step().usesReusableInputs()) continue;
            rule.inputs.add(input(rule,spec));
        }
        relax(rule);
    }

    private void notifyParents(Vertex v) {
        dirty=true;
        for (Rule r:v.parents) if (!r.queued && !r.dead && r.out.cost==INF) {
            r.queued=true;
            updates.add(r);
        }
    }
    private void closeIfDead(Vertex v) {
        if (!v.exhausted() || v.dead || v.uncertain || v.cost<INF) return;
        for (Rule r:v.rules) if (!r.dead) return;
        v.dead=true;
        if (!v.rules.isEmpty()) v.detail="所有候选均缺少独立来源";
        notifyParents(v);
    }
    private void reject(Rule r,String why) {
        if (r.dead) return;
        r.dead=true;
        owner.observe(r.route,why);
        if (!r.reported) rejected++;
        r.reported=true;
        change=name(r.out.goal.key)+" · "+why+"，"+(r.out.exhausted() && r.out.rules.stream().allMatch(x->x.dead)
                ?"该来源已排除":"改查其他来源");
        dirty=true;
        closeIfDead(r.out);
    }

    private void relax(Rule r) {
        Vertex v=r.out;
        if (r.dead || v.cost<INF) return;
        double depth=0;
        for (Input in:r.inputs) {
            if (!in.refresh()) {
                Vertex child=in.display();
                reject(r,child==null?"缺少合格输入":name(child.goal.key)+" 无独立来源");
                return;
            }
            depth=Math.max(depth,in.cost);
        }
        if (!Double.isFinite(depth)) return;
        // This value is only a dependency depth. The first witness is final here.
        double estimate=1+depth;
        r.cost=estimate;
        solved++;
        structureChanged=true;
        v.cost=estimate;
        v.best=r;
        owner.observe(r.route,"来源已通");
        notifyParents(v);
    }

    // Greatest closed dependency set over the currently usable recipes. Unopened
    // producers and real seeds are exits. An unsupported recipe is not a seed, but
    // its uncertainty must survive in the diagnostic. Never mark its product dead.
    private boolean sealed(Input input) {
        if (input.seed!=null || input.alternatives.isEmpty()) return false;
        for (Vertex v:input.alternatives) if (!v.closed) return false;
        return true;
    }

    private Input blocker(Rule rule) {
        for (Input input:rule.inputs) if (sealed(input)) return input;
        return null;
    }

    private boolean hasExit(Vertex v) {
        for (Rule r:v.rules) if (blocker(r)==null) return true;
        return false;
    }

    private void closeLoops() {
        if (!structureChanged) return;
        structureChanged=false;
        ArrayDeque<Vertex> exits=new ArrayDeque<>();
        for (Vertex v:vertices.values()) {
            v.closed=v.exhausted() && !v.rules.isEmpty() && v.cost==INF;
        }
        for (Vertex v:vertices.values()) if (v.closed && hasExit(v)) {
            v.closed=false;
            exits.add(v);
        }
        while (!exits.isEmpty()) {
            check();
            for (Rule r:exits.remove().parents) if (r.out.closed && blocker(r)==null) {
                r.out.closed=false;
                exits.add(r.out);
            }
        }
        // A single impossible input excludes that recipe, even when the product
        // also has another route. Keep the rule for checkpoints with new supplies.
        for (Vertex v:vertices.values()) for (Rule r:v.rules) {
            r.loop=blocker(r);
            if (r.loop!=null) {
                v.hasLoops=true;
                if (!r.reported) owner.observe(r.route,"循环已排除 · "+name(r.loop.alternatives.get(0).goal.key)+" 无独立起步来源");
            }
            if (r.loop==null || r.dead || r.reported) continue;
            r.reported=true;
            rejected++;
            change=name(v.goal.key)+" · "+name(r.loop.alternatives.get(0).goal.key)
                    +" 缺少独立起步来源，已排除循环路线";
            dirty=true;
        }
    }

    // Recheck a closed proof against the live branch. A stock, surplus, physical
    // tool or commissioned device may provide an exit that the initial graph lacked.
    // Only prune if EVERY producer of each missing item still has a closed input.
    private boolean stillClosed(Input first,Map<ItemKey,Integer> stock,Set<String> built,ToolLedger tools) {
        if (first==null) return false;
        Set<Vertex> checked=new HashSet<>();
        ArrayDeque<Input> work=new ArrayDeque<>();
        work.push(first);
        while (!work.isEmpty()) {
            check();
            Input input=work.pop();
            if (input.tool) {
                if (tools.covers(input.spec,stock,e.policy,1,false)) return false;
            } else {
                for (var entry:stock.entrySet())
                    if (entry.getValue()>0 && input.spec.accepts(entry.getKey())) return false;
                // Other ingredients or construction can supply a guaranteed coproduct.
                for (ItemKey extra:coproducts) if (input.spec.accepts(extra)) return false;
            }
            for (Vertex child:input.alternatives) {
                if (!checked.add(child)) continue;
                if (!child.closed) return false;
                for (Rule r:child.rules) {
                    if (r.loop==null || r.route.device()!=null && built.contains(r.route.device().id)
                            && r.loop==r.inputs.get(0)) return false;
                    work.push(r.loop);
                }
            }
        }
        return true;
    }

    boolean excludes(Route route,Map<ItemKey,Integer> stock,Set<String> built,ToolLedger tools) {
        Vertex v=lookup(route.step().primaryOutput,route.uses()>0);
        if (v==null || !v.hasLoops) return false;
        for (Rule r:v.rules) {
            if (r.loop==null || r.route.step()!=route.step() || r.route.device()!=route.device()) continue;
            if (route.device()!=null && built.contains(route.device().id) && r.loop==r.inputs.get(0)) continue;
            if (stillClosed(r.loop,stock,built,tools)) return true;
        }
        return false;
    }

    // Report a concrete failed choice once. Do not turn a branch with depleted
    // stock into a permanent ban on this item or its alternative producers.
    void backEdge(RecipeStep step,ItemKey back) {
        if (!owner.needsDraft()) return;
        for (boolean tool:new boolean[]{false,true}) {
            Vertex v=lookup(step.primaryOutput,tool);
            if (v==null) continue;
            for (Rule r:v.rules) {
                if (r.route.step()!=step || r.reported || r.dead) continue;
                r.reported=true;
                rejected++;
                owner.observe(r.route,"当前分支循环已排除 · "+name(back));
                change=name(step.primaryOutput)+" → "+name(back)+" · 已跳过当前分支的循环";
                dirty=true;
            }
        }
    }

    // Least fixed point. An unreadable or unsupported source is a possible external seed.
    // Propagate that uncertainty before classifying closed unseeded cycles.
    private void settle() {
        closeLoops();
        settled=true;
        Set<Vertex> possible=new HashSet<>();
        ArrayDeque<Vertex> q=new ArrayDeque<>();
        for (Vertex v:vertices.values()) if (!v.exhausted() || v.uncertain || v.cost<INF) {
            possible.add(v);
            q.add(v);
        }
        while (!q.isEmpty()) {
            check();
            for (Rule r:q.remove().parents) {
                if (r.dead || possible.contains(r.out)) continue;
                boolean can=true;
                for (Input in:r.inputs) if (in.seed==null && Collections.disjoint(in.alternatives,possible)) {
                    can=false; break;
                }
                if (can && possible.add(r.out)) q.add(r.out);
            }
        }
        for (Vertex v:vertices.values()) if (!possible.contains(v) && !v.dead) {
            v.dead=true;
            v.detail="闭环没有独立起步来源";
            notifyParents(v);
        }
    }

    private void check() {
        if (e.cancelled.getAsBoolean()) throw new CancellationException();
    }
    boolean ready() { return root.cost<INF; }
    boolean pending() { return !settled || !updates.isEmpty(); }

    // One stack frame owns the current recipe until a required input fails. Skip
    // a back edge before walking an unrelated machine/tool subtree. Keep its
    // subscriptions: an independent hand-made starter can still wake this recipe.
    private void step() {
        Vertex v=path.peek();
        if (v.cost<INF || v.dead || v.trying==null && v.exhausted()) {
            path.pop();
            v.visiting=false;
            return;
        }
        Rule r=v.trying;
        if (r==null) { open(v); return; }
        if (r.dead) { v.trying=null; return; }
        Vertex next=null;
        Input pending=null;
        for (Input in:r.inputs) {
            if (in.seed!=null || in.selected!=null) continue;
            Vertex candidate=null, back=null;
            for (Vertex child:in.alternatives) {
                if (child.cost<INF) { relax(r); return; }
                if (child.visiting) back=child;
                else if (!child.exhausted() && !child.dead) { candidate=child; break; }
            }
            if (candidate==null) {
                if (back!=null) backEdge(r.route.step(),back.goal.key);
                else if (!r.reported) owner.observe(r.route,"当前前置无可用来源，已退出该分支");
                v.trying=null;
                dirty=true;
                return;
            }
            if (next==null) { next=candidate; pending=in; }
        }
        if (next!=null) {
            pending.active=next;
            dirty=true;
            enter(next);
        }
        else relax(r);
    }

    void advance(long duration) {
        long start=System.nanoTime();
        do {
            check();
            if (!updates.isEmpty()) {
                Rule r=updates.remove();
                r.queued=false;
                relax(r);
            } else if (!path.isEmpty()) step();
            else if (!settled) settle();
            else break;
            publish(false);
        } while (!ready() && System.nanoTime()-start<duration);
    }

    private static String name(ItemKey k) {
        return k.displayName==null || k.displayName.isEmpty()?k.canonicalKey():k.displayName;
    }
    private Vertex lookup(ItemKey k,boolean tool) { return vertices.get(new Goal(k,tool)); }

    double rank(ItemKey k,boolean tool) {
        Vertex v=lookup(k,tool);
        if (v==null) return INF;
        return v.cost;
    }
    static boolean same(Route a,Route b) {
        return a.step()==b.step()
                && Objects.equals(a.device()==null?null:a.device().id,b.device()==null?null:b.device().id);
    }

    // Reuse the actual, successfully accounted choice before a provisional graph witness.
    // Quantities, stock, wear and equipment must always be rebound on the current ledger.
    Route locked(ItemKey key,boolean tool) {
        Route locked=locks.get(new Goal(key,tool));
        if (locked!=null) return locked;
        Vertex v=lookup(key,tool);
        return v==null || v.best==null?null:v.best.route;
    }

    void fallback(ItemKey key,boolean tool,Route previous) {
        locks.remove(new Goal(key,tool),previous);
        Vertex v=lookup(key,tool);
        if (v!=null && v.best!=null && same(v.best.route,previous)) {
            owner.observe(v.best.route,"当前分支核算未通过，已回退");
        }
        switched++;
        dirty=true;
        change=name(key)+" · 当前路线核算失败，改查其他来源";
    }

    // This negative fact is stronger than a failed branch: no registered producer in this
    // snapshot. Callers already considered current inventory, earlier output and gathering.
    boolean noRecipe(ItemKey k,boolean tool) {
        Vertex v=lookup(k,tool);
        return v!=null && v.dead && v.exhausted() && v.choices.isEmpty() && !v.uncertain;
    }

    // Recheck a negative proof against the actual checkpoint. Only follow the FIRST
    // prerequisite executed by each recipe: a later input could be a byproduct of it.
    // A repeat in this worklist closes a cycle only if ALL exits have been checked.
    boolean blocked(ItemKey key,boolean tool,Map<ItemKey,Integer> stock,Set<String> built,ToolLedger tools) {
        Vertex start=lookup(key,tool);
        if (start==null || !start.dead || !start.exhausted()) return false;
        if (start.choices.isEmpty()) return true;
        Set<Vertex> checked=new HashSet<>();
        ArrayDeque<Vertex> pending=new ArrayDeque<>();
        pending.push(start);
        while (!pending.isEmpty()) {
            Vertex v=pending.pop();
            if (!checked.add(v)) continue;
            if (!v.dead || v.uncertain || !v.exhausted()) return false;
            for (Rule r:v.rules) {
                if (r.inputs.isEmpty() || r.route.device()!=null && built.contains(r.route.device().id))
                    return false;
                Input first=r.inputs.get(0);
                if (first.seed!=null) return false;
                if (first.tool) {
                    if (tools.covers(first.spec,stock,e.policy,1,false)) return false;
                } else {
                    for (var entry:stock.entrySet())
                        if (entry.getValue()>0 && first.spec.accepts(entry.getKey())) return false;
                }
                for (Vertex next:first.alternatives) {
                    if (!next.dead) return false;
                    pending.push(next);
                }
            }
        }
        return true;
    }

    // Physical branch observations annotate the matching recipe. They cannot grant
    // inventory to a sibling, nor turn a failed reservation into a global rejection.
    void accounted(ItemKey requested,Route route) {
        if (!owner.needsDraft()) return;
        // A wildcard, a concrete tool and a pinned variant can share an output.
        // Scope reuse to the input actually requested by the parent.
        Goal goal=new Goal(requested,route.uses()>0);
        locks.put(goal,route);
        dirty=true;
        Vertex v=vertices.get(goal);
        if (v==null) return;
        // The successful fallback may have been discovered only during accounting.
        // Never attach its checked quantities to the former graph recipe.
        if (v.best==null || !same(v.best.route,route)) {
            if (v.choices!=null) for (Route option:v.choices) if (same(option,route)) {
                owner.observe(option,"已通过单支核算");
                break;
            }
            return;
        }
        owner.observe(v.best.route,"已通过单支核算");
    }

    static JsonObject node(ItemKey k,int count,String state,String note) {
        JsonObject n=new JsonObject(), item=new JsonObject();
        item.addProperty("key",k.canonicalKey());
        item.addProperty("displayName",name(k));
        item.addProperty("fluid",k.isFluid() || k.isSmelteryFluid());
        n.add("item",item);
        n.addProperty("required",count);
        n.addProperty("progress",state);
        n.addProperty("statusNote",note);
        return n;
    }

    // Only the selected input or the child actually being visited owns a
    // subtree. An untried single input may be named, but never inherits a
    // previously abandoned producer merely because its layer is reachable.
    private static Vertex previewInput(Input input) {
        if (input.selected!=null) return input.selected;
        if (input.active!=null && input.active.visiting) return input.active;
        if (input.alternatives.size()!=1) return null;
        Vertex only=input.alternatives.get(0);
        return !only.open && !only.dead && !only.closed?only:null;
    }
    private static int multiply(int a,int b) {
        return (int)Math.min(Integer.MAX_VALUE,(long)a*b);
    }
    private JsonObject draw(Vertex v,int count,Set<Vertex> shown,Set<Vertex> ancestors) {
        JsonObject n=drawVertex(v,count,shown,ancestors);
        if (n==null) return null;
        if (v.goal.tool) n.addProperty("sourceTool",true);
        if (v.choices!=null) n.addProperty("sourceKey",v.goal.key.canonicalKey());
        return n;
    }

    private JsonObject drawVertex(Vertex v,int count,Set<Vertex> shown,Set<Vertex> ancestors) {
        ItemKey key=v.goal.key;
        if (v.closed) return node(key,count,v.dead?"LOOP":"UNKNOWN",
                v.dead?"已排除无起步来源的闭环":"循环已排除 · 其他来源待核实");
        if (v.dead) return node(key,count,"DEAD",v.detail);
        if (!v.open) return node(key,count,"WAIT","等待展开来源");
        if (ancestors.contains(v)) return null;
        if (v.cost<INF && v.best==null) return node(key,count,"GATHER","可采集");
        if (!shown.add(v)) {
            JsonObject ref=node(key,count,v.best!=null?"READY":"SEARCH","同一来源见已展开分支");
            ref.addProperty("shared",true);
            return ref;
        }
        // Limit display depth only. Very long chains must not overflow JSON serialization.
        if (ancestors.size()>=64) return node(key,count,"WAIT","更深依赖仍在图中求解");
        ancestors.add(v);
        Rule rule=v.best!=null?v.best:v.trying;
        if (rule==null || rule.dead || rule.loop!=null || v.best==null && !v.visiting) {
            ancestors.remove(v);
            return node(key,count,v.exhausted()?"UNKNOWN":"SEARCH",
                    v.exhausted()?"来源待核实":"查找替代来源");
        }
        Route route=rule.route;
        RecipeStep step=route.step();
        int batches=1+(count-1)/Math.max(1,step.primaryOutputCount);
        String machine=route.device()!=null?route.device().displayName:
                step.kind==RecipeStep.Kind.CRAFTING_2X2?"背包 2×2":step.machineId;
        JsonObject n=node(step.primaryOutput,count,v.best!=null?"READY":"PARTIAL",
                machine+" · "+batches+" 批 · "+(v.best!=null?"来源已通":"等待前置"));
        n.addProperty("routeId",step.recipeId);
        JsonArray children=new JsonArray();
        int index=0;
        for (Input in:rule.inputs) {
            boolean device=index++==0 && route.device()!=null;
            int need=device || in.tool?1:multiply(batches,in.units);
            JsonObject child;
            if (in.seed!=null) {
                int have=initial.getOrDefault(in.seed,0);
                boolean shortStock="STOCK".equals(in.source) && have<need;
                boolean gather="GATHER".equals(in.source) || shortStock && owner.gatherable(in.seed);
                child=node(in.seed,need,gather?"GATHER":shortStock?"PARTIAL":"READY",
                        gather?"待采集 · 数量待核算":shortStock?"现货 "+have+" · 余量待核算":
                                in.tool?"复用工具 · 耐久待核算":"已有库存");
            } else {
                Vertex next=previewInput(in);
                if (next==null || ancestors.contains(next)) continue;
                child=draw(next,need,shown,ancestors);
                if (child==null) continue;
            }
            if (device) {
                n.addProperty("ghost",true);
                n.addProperty("machineName",machine);
                n.addProperty("machineId",step.machineId);
                n.addProperty("machineItemKey",route.device().itemKey.canonicalKey());
                n.add("machineTree",child);
            } else children.add(child);
        }
        List<RecipeTreeNode> reusable=step.reusableInputs(route.station(),initial);
        if (reusable!=null) for (RecipeTreeNode catalyst:reusable) {
            children.add(node(catalyst.item,1,"READY","催化剂 · 不消耗"));
        }
        n.add("children",children);
        ancestors.remove(v);
        return n;
    }

    void finish() {
        // There is no surviving accounting branch. A failed producer is available
        // via source diagnostics only, never as a production or placement edge.
        String state=root.dead?(root.closed?"LOOP":"DEAD"):"UNKNOWN";
        String detail=root.dead?root.detail:"本轮未找到通过整单核算的路线";
        frame(node(root.goal.key,qty,state,detail));
    }

    void frame(JsonObject tree) {
        owner.frame(tree.toString(),vertices.size(),solved,rejected,locks.size(),switched,change);
    }

    void publish(boolean force) {
        if (!force && (!dirty || System.nanoTime()<nextFrame)) return;
        nextFrame=System.nanoTime()+350_000_000L;
        closeLoops();
        dirty=false;
        snapshot();
    }

    void snapshot() {
        frame(draw(root,qty,new HashSet<>(),new HashSet<>()));
    }
}
