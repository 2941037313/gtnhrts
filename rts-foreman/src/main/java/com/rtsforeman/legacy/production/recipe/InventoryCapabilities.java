package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.Engine;
import com.rtsforeman.legacy.production.recipe.JointSearch.Route;
import java.util.*;

/** Stock-only closure is frozen before any hypothetical supply is enabled. */
final class InventoryCapabilities {
    record Input(IngredientSpec spec,ItemKey key,Proof producer,String issue) {}
    record Proof(Route route,List<Input> inputs,Input machine,List<Input> supplies,int depth,String condition) {}

    private final RecipeGraph graph;
    private OrderLayout layout;
    private boolean proven;

    Collection<OrderLayout.Installation> installations() { return layout.installations(); }

    InventoryCapabilities(JointSearch owner,Engine e,Map<ItemKey,Integer> inventory) {
        graph=new RecipeGraph(owner,e,inventory);
    }

    Proof solve() {
        graph.build();
        var analysis=new MaterialReachability(graph);
        analysis.fromStock();
        graph.owner.stockUnlocked=graph.owner.unlocked;
        analysis.fromResources();
        layout=new OrderLayout(graph);
        Proof result=analysis.resolve(layout);
        proven=analysis.proven();
        graph.owner.materialCatalog=MaterialCatalog.collect(graph);
        return result;
    }

    boolean productionProven() { return proven; }

    String failure() {
        return graph.root.issue.isEmpty()?"未找到独立生产来源":graph.root.issue;
    }

    Proof producer(ItemKey key,boolean tool) {
        var token=graph.products.get(new RecipeGraph.Key(key,tool));
        if (token==null) return null;
        Proof selected=layout.locked(token);
        return selected!=null?selected:token.origin!=null && token.origin.rejected.isEmpty()?token.proof:null;
    }

    boolean endpoint(ItemKey key) {
        var token=graph.products.get(new RecipeGraph.Key(key,false));
        return token!=null && token.available;
    }
}
