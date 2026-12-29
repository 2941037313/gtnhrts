package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.InventoryCapabilities.*;
import com.rtsforeman.legacy.production.recipe.JointSearch.*;
import com.rtsforeman.legacy.production.recipe.RecipeGraph.*;
import java.util.*;

/** Prefix of one order. A candidate owns only the installations and product
 * locks it appends. Rolling it back also restores the exact row quote key. */
final class OrderLayout {
    record Installation(Route route,Input machine,List<Input> supplies,Layout layout) {}
    record Mark(int devices,int products) {}
    record Context(List<String> devices,Set<String> pending) {}

    private final RecipeGraph graph;
    private final Map<String,Installation> installed=new LinkedHashMap<>();
    private final List<String> devices=new ArrayList<>();
    private final Map<Product,Proof> proofs=new IdentityHashMap<>();
    private final List<Product> products=new ArrayList<>();
    private final Set<String> pending=new LinkedHashSet<>();

    OrderLayout(RecipeGraph graph) { this.graph=graph; }
    Collection<Installation> installations() { return installed.values(); }
    Context context() { return new Context(List.copyOf(devices),Set.copyOf(pending)); }
    Mark mark() { return new Mark(devices.size(),products.size()); }
    void rollback(Mark mark) {
        while (devices.size()>mark.devices()) installed.remove(devices.remove(devices.size()-1));
        while (products.size()>mark.products()) proofs.remove(products.remove(products.size()-1));
    }

    Proof locked(Product p) { return proofs.get(p); }
    void lock(Product p,Proof proof) {
        if (proofs.putIfAbsent(p,proof)==null) products.add(p);
    }

    Installation installed(Edge edge) {
        return edge.route.device()==null?null:installed.get(edge.route.device().id);
    }

    boolean pending(Edge edge) {
        return edge.route.device()!=null && pending.contains(edge.route.device().id);
    }

    interface Inputs {
        Input machine(RecipeGraph.Slot slot);
        Input supply(ItemKey key,int count);
    }

    Installation place(Edge edge,Inputs inputs,boolean preview) {
        Route route=edge.route;
        var device=route.device();
        if (device==null) return null;
        Installation reuse=installed.get(device.id);
        if (reuse!=null) return reuse;
        if (!pending.add(device.id))
            throw new MaterialReachability.Blocked("循环依赖 · 正在建设"+device.displayName);
        try {
            Input machine=inputs.machine(edge.slots.get(edge.normal));
            Mark start=mark();
            Layout quote=graph.owner.layout(devices,device);
            List<Input> supplies=new ArrayList<>();
            String problem=quote.problem();
            // Supplies may require a different row to be commissioned first.
            // Requote against that prefix and never keep a speculative row
            // whose only consumer disappeared from the new quote.
            while (problem.isEmpty()) {
                graph.check();
                int before=devices.size();
                for (var cost:quote.supplies().entrySet()) {
                    if (supplies.stream().noneMatch(s->s.key().equals(cost.getKey())))
                        supplies.add(inputs.supply(cost.getKey(),cost.getValue()));
                    if (before!=devices.size()) break;
                }
                if (before==devices.size()) break;
                quote=graph.owner.layout(devices,device);
                problem=quote.problem();
                for (Input input:supplies) {
                    if (!Objects.equals(quote.supplies().get(input.key()),input.spec().count)) {
                        problem="工作排配套依赖自身建设";
                        break;
                    }
                }
            }
            if (!problem.isEmpty()) {
                if (!preview) throw new MaterialReachability.Blocked(problem);
                rollback(start);
                supplies.clear();
                quote=new Layout(-1,"","[]",Map.of(),problem);
            }
            Installation result=new Installation(route,machine,List.copyOf(supplies),quote);
            installed.put(device.id,result);
            devices.add(device.id);
            return result;
        } finally { pending.remove(device.id); }
    }
}
