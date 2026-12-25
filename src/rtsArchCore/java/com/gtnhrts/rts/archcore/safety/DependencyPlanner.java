package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Build order is prerequisites-first bottom-up; demolition reverses edges (attachments first,
 * base last). Unknown dependency, duplicate cell, atomic mixed phase or cycle rejects with 032.
 * Only demolition truncates to 512 and always reports the omitted cells/needs confirmation.
 */
public final class DependencyPlanner {
    private DependencyPlanner() { }
    public static DependencyOrder build(List<DependencyNode> nodes) { return plan(nodes,false,List.of()); }
    public static DependencyOrder build(List<DependencyNode> nodes,List<Set<GridPos>> atomicGroups) { return plan(nodes,false,atomicGroups); }
    public static DependencyOrder demolish(List<DependencyNode> nodes) { return plan(nodes,true,List.of()); }
    public static DependencyOrder demolish(List<DependencyNode> nodes,List<Set<GridPos>> atomicGroups) { return plan(nodes,true,atomicGroups); }
    private static DependencyOrder invalid(String detail) {
        return new DependencyOrder(List.of(),List.of(),false,false,false,List.of(),SafetyCodes.BUILD_BLOCKED,SafetyCodes.messageKey(SafetyCodes.BUILD_BLOCKED));
    }
    private static DependencyOrder plan(List<DependencyNode> input,boolean demolish,List<Set<GridPos>> atomicInput) {
        if(input==null)return invalid("nodes null");
        LinkedHashMap<GridPos,DependencyNode> nodes=new LinkedHashMap<>();
        for(DependencyNode n:input) { if(n==null)return invalid("null node"); if(nodes.put(n.cell(),n)!=null)return invalid("duplicate cell"); }
        List<Set<GridPos>> atomicGroups=new ArrayList<>();
        if(atomicInput!=null) for(Set<GridPos> raw:atomicInput) {
            if(raw==null||raw.isEmpty())return invalid("empty atomic group"); Set<GridPos> group=Set.copyOf(raw);
            int phase=-1; for(GridPos p:group) { DependencyNode n=nodes.get(p); if(n==null)return invalid("atomic member missing"); if(phase<0)phase=n.phase(); else if(phase!=n.phase())return invalid("atomic members must share a phase"); }
            atomicGroups.add(group);
        }
        LinkedHashMap<GridPos,List<GridPos>> prerequisites=new LinkedHashMap<>();
        for(DependencyNode n:nodes.values()) prerequisites.put(n.cell(),new ArrayList<>());
        for(DependencyNode n:nodes.values()) for(GridPos dep:n.dependsOn()) {
            if(!nodes.containsKey(dep)||dep.equals(n.cell()))return invalid("unknown or self dependency: "+dep);
            if(demolish) prerequisites.get(dep).add(n.cell()); else prerequisites.get(n.cell()).add(dep);
        }
        for(List<GridPos> list:prerequisites.values()) { LinkedHashSet<GridPos> unique=new LinkedHashSet<>(list); list.clear(); list.addAll(unique); }
        Map<GridPos,Integer> remaining=new LinkedHashMap<>(); LinkedHashMap<GridPos,List<GridPos>> dependents=new LinkedHashMap<>();
        for(GridPos p:nodes.keySet()) { remaining.put(p,prerequisites.get(p).size()); dependents.put(p,new ArrayList<>()); }
        for(Map.Entry<GridPos,List<GridPos>> e:prerequisites.entrySet()) for(GridPos pre:e.getValue()) dependents.get(pre).add(e.getKey());
        Comparator<GridPos> cellOrder=Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
        Comparator<GridPos> priority=(a,b)->{
            DependencyNode na=nodes.get(a),nb=nodes.get(b); int c=demolish?Integer.compare(nb.phase(),na.phase()):Integer.compare(na.phase(),nb.phase()); if(c!=0)return c;
            c=demolish?Integer.compare(b.y(),a.y()):Integer.compare(a.y(),b.y()); if(c!=0)return c; return cellOrder.compare(a,b);
        };
        PriorityQueue<GridPos> ready=new PriorityQueue<>(priority);
        for(Map.Entry<GridPos,Integer> e:remaining.entrySet()) if(e.getValue()==0)ready.add(e.getKey());
        List<DependencyNode> sorted=new ArrayList<>();
        while(!ready.isEmpty()) {
            GridPos p=ready.poll(); sorted.add(nodes.get(p));
            for(GridPos next:dependents.get(p)) { int left=remaining.merge(next,-1,Integer::sum); if(left==0)ready.add(next); }
        }
        if(sorted.size()!=nodes.size())return invalid("dependency cycle");
        boolean truncated=false, requiresConfirmation=false; List<GridPos> truncatedCells=new ArrayList<>(); String code="", key="";
        if(demolish && sorted.size()>DemolitionOrder.MAX_CHAIN_REMOVE) {
            List<GridPos> omitted=new ArrayList<>(); for(int i=DemolitionOrder.MAX_CHAIN_REMOVE;i<sorted.size();i++)omitted.add(sorted.get(i).cell());
            sorted=new ArrayList<>(sorted.subList(0,DemolitionOrder.MAX_CHAIN_REMOVE)); truncated=true; requiresConfirmation=true; truncatedCells=omitted;
            code=SafetyCodes.LIMIT_EXCEEDED; key=SafetyCodes.messageKey(code);
        }
        return new DependencyOrder(sorted,atomicGroups,true,truncated,requiresConfirmation,truncatedCells,code,key);
    }
}
