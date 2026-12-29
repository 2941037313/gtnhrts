package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.Engine;
import com.rtsforeman.legacy.production.recipe.JointSearch.Route;
import com.rtsforeman.legacy.production.recipe.InventoryCapabilities.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/** One graph per immutable MES snapshot. An edge requires all its slots.
 * Choices within a slot are alternatives, never additive requirements. */
final class RecipeGraph {
    record Key(ItemKey item,boolean tool) {}

    // The maximum source burden is monotone along a production path. A
    // dimension tier and a crop level are different scales, never added.
    record Supply(int family,int level) implements Comparable<Supply> {
        static final Supply STOCK=new Supply(0,0);

        static Supply of(GatherableResources.Entry source) {
            if (source.source==GatherableResources.Source.CROP) {
                Integer level=GatherCropSource.minimumLevel(source);
                return level==null?new Supply(4,0):new Supply(3,level);
            }
            if (source.tier!=null) return new Supply(1,Math.max(0,source.tier));
            // Unrestricted world materials are natural sources without a
            // numeric tier. Missing ore/dimension data is not evidence of T0.
            if (source.dimensions.isEmpty() && source.source!=GatherableResources.Source.ORE_VEIN
                    && source.source!=GatherableResources.Source.SMALL_ORE) return new Supply(1,-1);
            return new Supply(2,0);
        }

        public int compareTo(Supply other) {
            int byFamily=Integer.compare(family,other.family);
            return byFamily!=0?byFamily:Integer.compare(level,other.level);
        }
        Supply worst(Supply other) { return compareTo(other)>=0?this:other; }
    }
    static final class Product {
        final Key key;
        final List<Edge> recipes=new ArrayList<>();
        final List<Slot> users=new ArrayList<>();
        final List<GatherableResources.Entry> sources=new ArrayList<>();
        int component=-1;
        boolean reachable,external,available;
        Supply supply;
        GatherableResources.Entry preferred;
        int level;
        String issue="";
        Proof proof;
        Edge origin;
        Product(Key key) { this.key=key; }
        ItemKey item() { return key.item; }
    }
    static final class Slot {
        final Edge edge;
        final IngredientSpec spec;
        final List<Product> choices=new ArrayList<>();
        final int index;
        Input selected;
        Product origin;
        Slot(Edge edge,IngredientSpec spec) { this.edge=edge; this.spec=spec; index=edge.slots.size(); }
    }
    static final class Edge {
        final Product product;
        final Route route;
        final List<Slot> slots=new ArrayList<>();
        int normal,remaining,depth,setup;
        Supply supply=Supply.STOCK;
        boolean external,diagnostic,preview,startable;
        String rejected="";
        Product water;
        String condition="";
        Edge(Product product,Route route) { this.product=product; this.route=route; }
    }

    final Map<Key,Product> products=new LinkedHashMap<>();
    private final Map<String,List<GatherableResources.Entry>> entries=new HashMap<>();
    private final ArrayDeque<Product> queue=new ArrayDeque<>();
    final Engine e;
    final JointSearch owner;
    final Map<ItemKey,Integer> stock=new LinkedHashMap<>();
    final Product root;

    RecipeGraph(JointSearch owner,Engine e,Map<ItemKey,Integer> inventory) {
        this.e=e;
        this.owner=owner;
        inventory.forEach((k,n)->{ if (n>0) stock.put(k,n); });
        if (e.options.gatherProvider!=null) for (var entry:e.options.gatherProvider.enabledEntries()) {
            ItemKey key=entry.key();
            if (key!=null && entry.enabled) entries.computeIfAbsent(key.registryId,k->new ArrayList<>()).add(entry);
        }
        root=product(e.target,false);
    }

    private Product product(ItemKey item,boolean tool) {
        return products.computeIfAbsent(new Key(item,tool),key->{
            Product p=new Product(key);
            if (!tool && item.meta!=ItemKey.WILDCARD_META && !e.policy.pins.containsKey(item.canonicalKey())) {
                for (var entry:entries.getOrDefault(item.registryId,List.of()))
                    if (item.matches(entry.key())) p.sources.add(entry);
                p.preferred=p.sources.stream().filter(this::allowed)
                        .min(Comparator.comparing(Supply::of)).orElse(null);
                p.available=p.preferred!=null;
            }
            // Availability is a fallback, not a terminal. Each (item,tool)
            // is indexed once even if processing leads back to the same POM.
            queue.add(p);
            return p;
        });
    }

    boolean allowed(GatherableResources.Entry entry) {
        if (entry.dimensions.isEmpty()) return true;
        for (String dim:entry.dimensions)
            if (e.accessibleDimsNormalized.contains(GatherableResources.normalizeDimension(dim))) return true;
        return false;
    }

    void check() {
        if (e.cancelled.getAsBoolean()) throw new CancellationException();
    }

    void build() {
        while (!queue.isEmpty()) {
            check();
            owner.queued=queue.size();
            owner.peak=Math.max(owner.peak,owner.queued);
            Product p=queue.remove();
            owner.currentPath="建立物料依赖 · "+p.item().displayName;
            var options=owner.sources(p.item(),p.key.tool,stock);
            if (options.routes().isEmpty()) p.issue=options.reason();
            for (Route route:options.routes()) {
                check();
                owner.visited++;
                Edge edge=new Edge(p,route);
                p.recipes.add(edge);
                RecipeStep step=route.step();
                if (step.kind==RecipeStep.Kind.WATER_FILL) {
                    // Water belongs to the supply station, not an additional
                    // physical recipe slot. Keep the POM usage separate.
                    edge.water=product(ItemKey.fluid("water","水"),false);
                    if (route.station()==null) edge.condition="未绑定集水器或水源";
                }
                for (IngredientSpec spec:IngredientSpec.allocationOrder(step.inputs)) {
                    if (spec.isProgrammedCircuit || (spec.nonConsumed?step.usesReusableInputs():spec.count<=0)) continue;
                    slot(edge,spec);
                }
                edge.normal=edge.slots.size();
                if (route.device()!=null) {
                    slot(edge,IngredientSpec.consumed(route.device().itemKey,1));
                    // This is the cost of independently starting a row. Only
                    // OrderLayout can commit a slot or charge row supplies.
                    var layout=owner.startingLayout(route.device());
                    edge.condition=layout.problem();
                    layout.supplies().forEach((item,n)->slot(edge,IngredientSpec.consumed(item,n)));
                }
            }
        }
        owner.queued=0;
    }

    private void slot(Edge edge,IngredientSpec spec) {
        Slot slot=new Slot(edge,spec);
        edge.slots.add(slot);
        RecipeStep step=edge.route.step();
        boolean tool=spec.nonConsumed;
        for (var entry:stock.entrySet()) {
            ItemKey k=entry.getKey();
            if (!spec.accepts(k) || k.equals(step.primaryOutput) || !tool && k.equals(e.target)) continue;
            if (tool && !e.tools.covers(spec,Map.of(k,entry.getValue()),e.policy,1,
                    step.isCraftingRecipe() || step.isTreeFarm())) continue;
            slot.selected=new Input(spec,k,null,"");
            break;
        }
        if (!tool || e.policy.manufacture) {
            for (ItemKey k:new LinkedHashSet<>(spec.alternatives)) {
                if (k==null || tool && !e.policy.allowsAlternative(spec,k)) continue;
                if (!tool && k.meta==ItemKey.WILDCARD_META) {
                    for (var entry:entries.getOrDefault(k.registryId,List.of())) {
                        ItemKey exact=entry.key();
                        if (exact.meta!=ItemKey.WILDCARD_META && spec.accepts(exact)) link(slot,exact);
                    }
                }
                link(slot,k);
            }
        }
        if (slot.selected==null) edge.remaining++;
    }

    private void link(Slot slot,ItemKey k) {
        Product child=product(k,slot.spec.nonConsumed);
        slot.choices.add(child);
        child.users.add(slot);
    }

    // Iterative Kosaraju. SCCs describe potential cycles only. A component
    // with an independent starter remains usable by forward propagation.
    void components() {
        Map<Product,List<Product>> children=new HashMap<>();
        for (Product p:products.values()) {
            if (p.reachable) continue;
            List<Product> unresolved=new ArrayList<>();
            for (Edge edge:p.recipes) for (Slot slot:edge.slots)
                if (slot.selected==null) unresolved.addAll(slot.choices);
            children.put(p,unresolved);
        }
        Set<Product> seen=new HashSet<>();
        List<Product> order=new ArrayList<>();
        ArrayDeque<Product> stack=new ArrayDeque<>();
        Map<Product,Integer> cursor=new HashMap<>();
        for (Product start:products.values()) {
            if (start.reachable || !seen.add(start)) continue;
            stack.push(start);
            while (!stack.isEmpty()) {
                check();
                Product p=stack.peek();
                int i=cursor.getOrDefault(p,0);
                if (i==children.get(p).size()) { order.add(stack.pop()); continue; }
                cursor.put(p,i+1);
                Product next=children.get(p).get(i);
                if (!next.reachable && seen.add(next)) stack.push(next);
            }
        }
        int component=0;
        for (int i=order.size()-1;i>=0;i--) {
            Product start=order.get(i);
            if (start.component>=0) continue;
            stack.push(start);
            start.component=component;
            while (!stack.isEmpty()) {
                check();
                for (Slot slot:stack.pop().users) {
                    if (slot.selected!=null) continue;
                    Product parent=slot.edge.product;
                    if (parent.reachable || parent.component>=0) continue;
                    parent.component=component;
                    stack.push(parent);
                }
            }
            component++;
        }
    }
}
