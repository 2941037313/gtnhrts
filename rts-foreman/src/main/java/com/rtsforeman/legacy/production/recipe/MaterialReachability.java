package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.InventoryCapabilities.*;
import com.rtsforeman.legacy.production.recipe.RecipeGraph.*;
import java.util.*;

/** Only verified production and allowed POM sources may fire a normal slot.
 * Partial trees are built separately and never become production facts. */
final class MaterialReachability {
    private final RecipeGraph graph;
    private final JointSearch owner;
    private long serial;
    private record Proposal(Product product,Edge edge,Supply supply,int setup,int depth,long serial) {}
    // Empty machine slots never get a discount for having no known cost.
    // Only data frozen before a queue is drained may affect its comparator.
    private static int readiness(Edge edge) {
        if (edge==null) return 0;
        if (!edge.condition.isEmpty()) return 5;
        if (edge.route.device()==null) return 0;
        Input machine=edge.slots.get(edge.normal).selected;
        if (machine==null) return 4;
        if (machine.producer()==null) return 1;
        return edge.slots.get(edge.normal).choices.stream().anyMatch(p->p.external)?3:2;
    }

    private static PriorityQueue<Proposal> queue() {
        return new PriorityQueue<>(Comparator
                .comparingInt((Proposal r)->r.edge!=null && r.edge.diagnostic?readiness(r.edge):0)
                .thenComparing(Proposal::supply)
                .thenComparingInt(r->r.edge==null?1:0)
                .thenComparingInt(r->r.edge==null || r.edge.route.device()==null?0:1)
                .thenComparingInt(r->r.edge==null || r.edge.route.device()==null?0:r.edge.route.device().tier)
                .thenComparingInt(Proposal::setup).thenComparingInt(Proposal::depth)
                .thenComparingInt(r->r.edge==null?0:r.edge.route.wave())
                .thenComparingDouble(r->r.edge==null?0:r.edge.route.estimate())
                .thenComparingLong(Proposal::serial));
    }
    private final PriorityQueue<Proposal> ready=queue();

    MaterialReachability(RecipeGraph graph) {
        this.graph=graph;
        owner=graph.owner;
    }

    void fromStock() {
        owner.currentPath="核对现货和设备起步条件";
        for (Product p:graph.products.values()) {
            graph.check();
            for (Edge edge:p.recipes) if (edge.remaining==0) offer(edge);
        }
        drain();
    }

    void fromResources() {
        owner.currentPath="按可采维度和来源等级展开 POM";
        for (Product p:graph.products.values()) {
            if (!p.available || p==graph.root || p.reachable) continue;
            ready.add(new Proposal(p,null,Supply.of(p.preferred),0,0,serial++));
        }
        drain();
    }

    private void offer(Edge edge) {
        if (edge.product.reachable || !edge.condition.isEmpty()) return;
        int setup=edge.setup+(edge.route.device()==null?0:1);
        ready.add(new Proposal(edge.product,edge,edge.supply,setup,edge.depth+1,serial++));
    }

    private Proof freeze(Edge edge,List<Input> all,int depth) {
        boolean build=edge.route.device()!=null;
        return new Proof(edge.route,List.copyOf(all.subList(0,edge.normal)),
                build?all.get(edge.normal):null,
                build?List.copyOf(all.subList(edge.normal+1,all.size())):List.of(),
                depth,edge.condition);
    }

    private void drain() {
        while (!ready.isEmpty()) {
            graph.check();
            owner.queued=ready.size();
            Proposal next=ready.remove();
            Product p=next.product;
            if (p.reachable) continue;
            Edge edge=next.edge;
            if (edge!=null) {
                p.origin=edge;
                p.proof=freeze(edge,edge.slots.stream().map(s->s.selected).toList(),next.depth);
                p.external=edge.external;
                owner.observe(edge.route,(p.external?"需外部物料":"现有库存可达")+" · 第 "+next.depth+" 层");
                owner.wave=Math.max(owner.wave,next.depth);
                owner.unlocked++;
            } else p.external=true;
            p.reachable=true;
            p.level=next.depth;
            p.supply=next.supply;
            ItemKey actual=p.proof==null?p.item():p.proof.route().step().primaryOutput;
            for (Slot slot:p.users) {
                Edge parent=slot.edge;
                if (slot.selected!=null || !slot.spec.accepts(actual)) continue;
                if (actual.equals(parent.route.step().primaryOutput)) continue;
                slot.origin=p;
                slot.selected=new Input(slot.spec,actual,p.proof,"");
                parent.supply=parent.supply.worst(next.supply);
                parent.setup=Math.max(parent.setup,next.setup);
                parent.depth=Math.max(parent.depth,next.depth);
                parent.external|=p.external;
                if (--parent.remaining==0) offer(parent);
            }
        }
        owner.queued=0;
    }

    // Relax only commissioning requirements. A device may be missing for
    // display purposes, but all recipe materials still need real origins.
    // These counters and bindings are disjoint from the production graph.
    private static final class Pending {
        int missing,depth,setup;
        Supply supply=Supply.STOCK;
    }
    private final Map<Product,Edge> supported=new IdentityHashMap<>();
    private final Map<Slot,Product> bindings=new IdentityHashMap<>();

    private void findSupportedInputs() {
        Map<Edge,Pending> pending=new IdentityHashMap<>();
        PriorityQueue<Proposal> work=queue();
        for (Product p:graph.products.values()) {
            graph.check();
            if (p.reachable) continue;
            for (Edge edge:p.recipes) {
                Pending state=new Pending();
                state.supply=edge.supply;
                state.depth=edge.depth;
                state.setup=edge.setup;
                for (int i=0;i<edge.normal;i++) if (edge.slots.get(i).selected==null) state.missing++;
                if (state.missing==0) enqueue(work,edge,state);
                else pending.put(edge,state);
            }
        }
        while (!work.isEmpty()) {
            graph.check();
            Proposal next=work.remove();
            Product p=next.product;
            if (supported.putIfAbsent(p,next.edge)!=null) continue;
            ItemKey output=next.edge.route.step().primaryOutput;
            for (Slot slot:p.users) {
                Edge parent=slot.edge;
                Pending state=pending.get(parent);
                if (state==null || slot.selected!=null || output.equals(parent.route.step().primaryOutput)
                        || !slot.spec.accepts(output) || slot.index>=parent.normal
                        || bindings.putIfAbsent(slot,p)!=null) continue;
                state.supply=state.supply.worst(next.supply);
                state.depth=Math.max(state.depth,next.depth);
                state.setup=Math.max(state.setup,next.setup);
                if (--state.missing==0) enqueue(work,parent,state);
            }
        }
    }

    private void enqueue(Queue<Proposal> work,Edge edge,Pending state) {
        edge.diagnostic=true;
        int conditions=edge.condition.isEmpty()?0:1;
        for (int i=edge.normal;i<edge.slots.size();i++)
            if (edge.slots.get(i).selected==null) conditions++;
        work.add(new Proposal(edge.product,edge,state.supply,state.setup+conditions,
                state.depth+1,serial++));
    }

    private String problem(Product p) {
        if (!p.sources.isEmpty() && !p.available) return "可采维度未开放";
        String catalyst=owner.catalystHint(p.item());
        if (!catalyst.isEmpty() && p.recipes.stream().allMatch(edge->
                edge.route.step().kind==RecipeStep.Kind.CHISEL)) return "无独立生产来源 · "+catalyst;
        if (!p.issue.isEmpty()) return p.issue;
        if (p.component>=0 && !p.recipes.isEmpty() && p.recipes.stream().allMatch(edge->
                edge.slots.stream().anyMatch(slot->slot.selected==null && !slot.choices.isEmpty()
                        && slot.choices.stream().allMatch(c->c.component==p.component))))
            return "循环依赖 · 无独立起步来源";
        return catalyst.isEmpty()?"缺少可用生产来源":"缺少可用生产来源 · "+catalyst;
    }

    // Optimistic material + machine closure. It intentionally ignores row
    // supplies: a later member of a row may not need its own boiler. An edge
    // outside this closure cannot work even with free row infrastructure.
    private void markStarters() {
        Map<Edge,Integer> left=new IdentityHashMap<>();
        Set<Slot> readySlots=Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Product> reached=Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Product> queue=new ArrayDeque<>();
        for (Product p:graph.products.values()) {
            graph.check();
            for (Edge edge:p.recipes) {
                if (edge.route.device()==null && !edge.condition.isEmpty()) continue;
                int missing=0;
                int end=edge.normal+(edge.route.device()==null?0:1);
                for (int i=0;i<end;i++) if (edge.slots.get(i).selected==null) missing++;
                if (missing>0) left.put(edge,missing);
                else {
                    edge.startable=true;
                    if (reached.add(p)) queue.add(p);
                }
            }
        }
        while (!queue.isEmpty()) {
            graph.check();
            Product p=queue.remove();
            for (Slot slot:p.users) {
                Edge e=slot.edge;
                if (!left.containsKey(e) || slot.selected!=null || slot.index>e.normal
                        || e.product==p || !readySlots.add(slot)) continue;
                if (left.merge(e,-1,Integer::sum)==0) {
                    e.startable=true;
                    if (reached.add(e.product)) queue.add(e.product);
                }
            }
        }
    }

    static final class Blocked extends RuntimeException {
        final Set<ItemKey> conflicts;
        Blocked(String message) { this(message,Set.of()); }
        Blocked(String message,Set<ItemKey> conflicts) {
            super(message,null,false,false);
            this.conflicts=Set.copyOf(conflicts);
        }
    }

    // Only the actual conflicting ancestors constrain a failure. For instance
    // B -> A under A must not rule out B when A is no longer on the path.
    private record State(Product product,OrderLayout.Context layout) {}
    private final Map<State,List<Blocked>> failures=new HashMap<>();
    private record Attempt(Edge edge,OrderLayout.Context layout) {}
    private final Map<Attempt,List<Blocked>> rejected=new HashMap<>();

    private Blocked applicable(List<Blocked> reasons) {
        if (reasons!=null) for (Blocked prior:reasons) {
            if (active.containsAll(prior.conflicts)) return prior;
        }
        return null;
    }
    private final Map<Product,Edge> successful=new IdentityHashMap<>();
    // A sibling can keep a complete subproof across rollback if no new
    // installation belonged to that subproof and its prefix still matches.
    private final Map<State,Proof> reusable=new HashMap<>();

    private boolean independent(Proof proof,Set<Proof> seen) {
        if (!seen.add(proof)) return true;
        if (active.contains(proof.route().step().primaryOutput)) return false;
        for (Input input:proof.inputs())
            if (input.producer()!=null && !independent(input.producer(),seen)) return false;
        return true;
    }
    private final Set<ItemKey> active=new LinkedHashSet<>();
    private OrderLayout layout;
    private boolean proven;
    boolean proven() { return proven; }

    private static String reason(String label,Blocked child) {
        String text=label+" → "+child.getMessage();
        return text.length()<=160?text:text.substring(0,68)+" … "+text.substring(text.length()-83);
    }

    private static Blocked blocked(String label,Blocked first,Set<ItemKey> conflicts) {
        return new Blocked(first==null?label:reason(label,first),conflicts);
    }

    private List<Edge> candidates(Product p) {
        Edge preferred=p.origin!=null?p.origin:supported.get(p);
        Edge prior=successful.get(p);
        List<Edge> choices=new ArrayList<>();
        for (Edge edge:p.recipes) if (edge.startable) choices.add(edge);
        // A previous success is a hint after a rollback, never an installation.
        // Reuse is limited to routes which passed all original device checks.
        choices.sort(Comparator.comparingInt((Edge e)->e==prior?0:e==preferred?1:2)
                .thenComparingInt(MaterialReachability::readiness)
                .thenComparing(e->e.supply)
                .thenComparingInt(e->e.route.device()==null?0:e.route.device().tier)
                .thenComparingInt(e->e.depth));
        if (preferred!=null && preferred.route.device()!=null) {
            for (int i=0;i<choices.size();i++) {
                Edge e=choices.get(i);
                if (e.route.step()==preferred.route.step() && layout.installed(e)!=null) {
                    choices.remove(i);
                    choices.add(0,e);
                    break;
                }
            }
        }
        return choices;
    }

    private Input input(Slot slot) {
        if (slot.selected!=null && slot.selected.producer()==null) return slot.selected;
        Product first=slot.origin!=null?slot.origin:bindings.get(slot);
        LinkedHashSet<Product> options=new LinkedHashSet<>();
        if (first!=null) options.add(first);
        options.addAll(slot.choices);
        Blocked failure=null;
        Set<ItemKey> conflicts=new HashSet<>();
        for (Product p:options) {
            graph.check();
            OrderLayout.Mark mark=layout.mark();
            try {
                Proof proof=solve(p);
                ItemKey key=proof==null?p.item():proof.route().step().primaryOutput;
                if (!slot.spec.accepts(key)) {
                    layout.rollback(mark);
                    continue;
                }
                return new Input(slot.spec,key,proof,"");
            } catch (Blocked ex) {
                layout.rollback(mark);
                if (failure==null) failure=ex;
                conflicts.addAll(ex.conflicts);
            }
        }
        throw blocked(slot.spec.label,failure,conflicts);
    }

    private final OrderLayout.Inputs strict=new OrderLayout.Inputs() {
        public Input machine(Slot slot) { return input(slot); }
        public Input supply(ItemKey key,int count) {
            IngredientSpec spec=IngredientSpec.consumed(key,count);
            if (graph.stock.getOrDefault(key,0)>0 && !key.equals(graph.e.target))
                return new Input(spec,key,null,"");
            Product p=graph.products.get(new Key(key,false));
            if (p==null) throw new Blocked("工作排配套未收录 · "+key.displayName);
            try { return new Input(spec,key,solve(p),""); }
            catch (Blocked ex) { throw new Blocked(reason("工作排 · "+key.displayName,ex),ex.conflicts); }
        }
    };

    private Proof assemble(Edge edge,List<Input> inputs,OrderLayout.Installation build) {
        int depth=1;
        for (Input input:inputs) if (input.producer()!=null)
            depth=Math.max(depth,input.producer().depth()+1);
        return new Proof(edge.route,List.copyOf(inputs),build==null?null:build.machine(),
                build==null?List.of():build.supplies(),depth,
                build==null?edge.condition:build.layout().problem());
    }

    private Proof attempt(Edge edge) {
        ItemKey output=edge.route.step().primaryOutput;
        if (!active.add(output)) throw new Blocked("循环依赖 · "+output.displayName,Set.of(output));
        try {
            if (layout.pending(edge))
                throw new Blocked("循环依赖 · 正在建设"+edge.route.device().displayName);
            List<Input> inputs=new ArrayList<>(edge.normal);
            for (int i=0;i<edge.normal;i++) inputs.add(input(edge.slots.get(i)));
            return assemble(edge,inputs,layout.place(edge,strict,false));
        } finally { active.remove(output); }
    }

    private Proof solve(Product p) {
        graph.check();
        if (p.reachable && p.proof==null) return null; // allowed POM
        if (active.contains(p.item()))
            throw new Blocked("循环依赖 · "+p.item().displayName,Set.of(p.item()));
        Proof locked=layout.locked(p);
        if (locked!=null && independent(locked,Collections.newSetFromMap(new IdentityHashMap<>()))) {
            owner.cacheHits++;
            return locked;
        }
        State state=new State(p,layout.context());
        Proof memo=reusable.get(state);
        if (memo!=null && independent(memo,Collections.newSetFromMap(new IdentityHashMap<>()))) {
            owner.cacheHits++;
            layout.lock(p,memo);
            return memo;
        }
        Blocked known=applicable(failures.get(state));
        if (known!=null) { owner.cacheHits++; throw known; }
        Blocked first=null;
        Set<ItemKey> conflicts=new HashSet<>();
        for (Edge edge:candidates(p)) {
            graph.check();
            Attempt key=new Attempt(edge,state.layout());
            Blocked prior=applicable(rejected.get(key));
            if (prior!=null) {
                owner.cacheHits++;
                if (first==null) first=prior;
                conflicts.addAll(prior.conflicts);
                continue;
            }
            OrderLayout.Mark mark=layout.mark();
            try {
                Proof result=attempt(edge);
                if (layout.mark().devices()==mark.devices()) reusable.put(state,result);
                layout.lock(p,result);
                successful.put(p,edge);
                return result;
            } catch (Blocked ex) {
                layout.rollback(mark);
                if (first==null) first=ex;
                conflicts.addAll(ex.conflicts);
                Set<ItemKey> path=new HashSet<>(ex.conflicts);
                path.retainAll(active);
                rejected.computeIfAbsent(key,k->new ArrayList<>()).add(new Blocked(ex.getMessage(),path));
                owner.reject(edge,ex.getMessage());
            }
        }
        if (p.available && p!=graph.root) return null;
        conflicts.retainAll(active);
        Blocked failure=first==null?new Blocked(problem(p)):new Blocked(first.getMessage(),conflicts);
        failures.computeIfAbsent(state,k->new ArrayList<>()).add(failure);
        throw failure;
    }

    // Reconstruct a single explanatory tree only after all real routes fail.
    // Never splice a rejected child back into the success cache. For example,
    // a dust whose only origin was grinding its parent ingot is a cut, not a
    // reason to alternate between small dust and normal dust.
    private Edge displayEdge(Product p) {
        Edge prior=successful.get(p);
        if (prior!=null && !active.contains(prior.route.step().primaryOutput) && !layout.pending(prior))
            return prior;
        if (p.origin!=null) return p.origin;
        Edge preferred=supported.get(p);
        if (preferred!=null) {
            // The relaxed pass can reach powder by grinding an ingot which
            // is still being made. Cut that chain at the first dependency.
            if (layout.pending(preferred)) return null;
            for (int i=0;i<preferred.normal;i++) {
                Slot slot=preferred.slots.get(i);
                Product child=bindings.get(slot);
                if (child!=null && active.contains(child.item())) return null;
            }
            return preferred;
        }
        if (!p.sources.isEmpty() && !p.available && p!=graph.root) return null;
        Edge best=null;
        int missing=Integer.MAX_VALUE;
        for (Edge edge:p.recipes) {
            if (edge.route.step().kind==RecipeStep.Kind.CHISEL || layout.pending(edge)) continue;
            int gaps=0;
            boolean closed=false;
            for (int i=0;i<edge.normal;i++) {
                Slot slot=edge.slots.get(i);
                if (slot.selected!=null || bindings.containsKey(slot)) continue;
                gaps++;
                if (!slot.choices.isEmpty() && slot.choices.stream().allMatch(c->c.component==p.component))
                    closed=true;
            }
            if (closed || p!=graph.root && gaps>0 && gaps==edge.normal) continue;
            if (gaps<missing || gaps==missing && best!=null && readiness(edge)<readiness(best)) {
                best=edge;
                missing=gaps;
            }
        }
        return best;
    }

    private Input previewInput(Slot slot) {
        if (slot.selected!=null && slot.selected.producer()==null) return slot.selected;
        Product p=slot.origin!=null?slot.origin:bindings.get(slot);
        if (p==null) {
            for (Product c:slot.choices) {
                if (p==null) p=c;
                if (c.component!=slot.edge.product.component && !c.recipes.isEmpty()) { p=c; break; }
            }
        }
        if (p==null) {
            ItemKey key=slot.spec.alternatives.stream().filter(Objects::nonNull).findFirst()
                    .orElseThrow(()->new Blocked("配方存在空输入槽"));
            return new Input(slot.spec,key,null,"无符合策略的输入");
        }
        if (slot.origin==null) for (Product c:slot.choices) {
            if (successful.containsKey(c) && !active.contains(c.item())
                    && slot.spec.accepts(successful.get(c).route.step().primaryOutput)) {
                p=c;
                break;
            }
        }
        return previewProduct(slot.spec,p);
    }

    private Input previewProduct(IngredientSpec spec,Product p) {
        OrderLayout.Mark mark=layout.mark();
        try {
            Proof plan=display(p);
            ItemKey key=plan==null?p.item():plan.route().step().primaryOutput;
            if (spec.accepts(key)) return new Input(spec,key,plan,"");
            layout.rollback(mark);
            return new Input(spec,p.item(),null,"没有匹配的输入");
        } catch (Blocked ex) {
            return new Input(spec,p.item(),null,ex.getMessage());
        }
    }

    private final OrderLayout.Inputs preview=new OrderLayout.Inputs() {
        public Input machine(Slot slot) { return previewInput(slot); }
        public Input supply(ItemKey key,int count) {
            IngredientSpec spec=IngredientSpec.consumed(key,count);
            if (graph.stock.getOrDefault(key,0)>0 && !key.equals(graph.e.target))
                return new Input(spec,key,null,"");
            Product p=graph.products.get(new Key(key,false));
            if (p==null) return new Input(spec,key,null,"工作排配套缺少独立生产来源");
            // Failed row supplies cannot commission machines to pay for
            // themselves. Show the frontier and its cause, without those rows.
            if (!p.reachable) {
                Blocked failure=applicable(failures.get(new State(p,layout.context())));
                String reason=failure==null?problem(p):failure.getMessage();
                return new Input(spec,key,null,"工作排配套 · "+reason);
            }
            return previewProduct(spec,p);
        }
    };

    private final Set<Proof> verified=Collections.newSetFromMap(new IdentityHashMap<>());

    private boolean verified(Input in) {
        return in.issue().isEmpty() && (in.producer()==null || verified.contains(in.producer()));
    }

    private Proof display(Product p) {
        graph.check();
        if (p.reachable && p.proof==null) return null;
        Proof cached=layout.locked(p);
        if (cached!=null && independent(cached,Collections.newSetFromMap(new IdentityHashMap<>()))) return cached;
        Edge edge=displayEdge(p);
        if (edge==null) throw new Blocked(problem(p));
        ItemKey output=edge.route.step().primaryOutput;
        if (!active.add(output)) throw new Blocked("循环依赖 · "+output.displayName);
        OrderLayout.Mark mark=layout.mark();
        try {
            OrderLayout.Installation build=layout.place(edge,preview,true);
            List<Input> inputs=new ArrayList<>();
            for (int i=0;i<edge.normal;i++) inputs.add(previewInput(edge.slots.get(i)));
            edge.preview=true;
            Proof result=assemble(edge,inputs,build);
            // Only cache the fully verified part of a diagnostic tree.
            if (p.reachable && edge==p.origin && result.condition().isEmpty()
                    && (build==null || verified(build.machine()) && build.supplies().stream().allMatch(this::verified))
                    && inputs.stream().allMatch(this::verified)) {
                verified.add(result);
                layout.lock(p,result);
            }
            return result;
        } catch (Blocked ex) {
            layout.rollback(mark);
            throw ex;
        } finally { active.remove(output); }
    }

    Proof resolve(OrderLayout order) {
        layout=order;
        owner.currentPath="核对配方与工作排起步条件";
        findSupportedInputs();
        markStarters();
        if (!graph.root.reachable) graph.components();
        Proof result;
        OrderLayout.Mark initial=layout.mark();
        try {
            result=solve(graph.root);
            proven=true;
        } catch (Blocked failure) {
            layout.rollback(initial);
            if (graph.root.reachable) graph.components();
            owner.currentPath="整理生产阻塞";
            try { result=display(graph.root); }
            catch (Blocked ex) { result=null; }
            graph.root.issue=failure.getMessage();
        }
        for (Product p:graph.products.values()) for (Edge edge:p.recipes) {
            graph.check();
            Proof selected=layout.locked(p);
            if (selected!=null && selected.route()==edge.route) {
                owner.observe(edge.route,"本单选用 · 前置已满足");
                continue;
            }
            if (!edge.rejected.isEmpty()) {
                owner.observe(edge.route,(edge.preview?"诊断展示 · ":"")+"已回退 · "+edge.rejected);
                continue;
            }
            if (p.origin==edge && !edge.preview) continue;
            String reason=edge.condition;
            if (reason.isEmpty()) for (Slot slot:edge.slots) {
                if (slot.selected!=null) continue;
                Product input=slot.choices.isEmpty()?null:slot.choices.get(0);
                reason=slot.spec.label+" · "+(input==null?"无符合策略的输入":
                        input.recipes.isEmpty()?problem(input):"前置未满足");
                break;
            }
            if (reason.isEmpty()) reason=edge.external?"候选 · 需外部物料":"候选 · 库存可达";
            owner.observe(edge.route,(edge.preview?"诊断展示 · ":"")+reason);
        }
        return result;
    }
}
