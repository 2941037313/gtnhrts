package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.Engine;
import com.rtsforeman.legacy.production.recipe.InventoryCapabilities.Input;
import com.rtsforeman.legacy.production.recipe.InventoryCapabilities.Proof;
import com.rtsforeman.legacy.production.recipe.JointSearch.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Lot sizing and net requirements for one fixed proof. No recipe enumeration. */
final class MaterialRequirements {
    private final JointSearch owner;
    private final Engine e;
    private final Branch b;
    private final InventoryCapabilities capabilities;
    private final Set<ItemKey> active=new HashSet<>();

    MaterialRequirements(JointSearch owner,Engine e,Branch ledger,InventoryCapabilities capabilities) {
        this.owner=owner;
        this.e=e;
        b=ledger;
        this.capabilities=capabilities;
    }

    void plan(Proof proof,int quantity) {
        // MesPlan.frozen emits all construction work before the root craft.
        if (proof==null) {
            String reason=capabilities.endpoint(e.target)?"":capabilities.failure();
            b.children.add(missing(e.target,quantity,reason));
            return;
        }
        for (var installation:capabilities.installations()) prepare(installation);
        b.children.add(craft(proof,quantity,false));
        if (!capabilities.productionProven() && b.blocker.isEmpty())
            block(capabilities.failure());
    }

    private void check() {
        if (e.cancelled.getAsBoolean()) throw new CancellationException();
    }

    private void block(String reason) {
        if (b.blocker.isEmpty()) b.blocker=reason;
        owner.impediments.add(reason);
        String kind=reason.contains("循环")?"cycle":
                reason.contains("催化剂") || reason.contains("非消耗材料")?"catalyst":
                reason.contains("工作排") || reason.contains("工作区") || reason.contains("水源")
                        || reason.contains("站点") || reason.contains("电压")?"facility":
                reason.contains("工具") || reason.contains("耐久")?"tool":"source";
        owner.blockerKinds.put(reason,kind);
    }

    private RecipeTreeNode missing(ItemKey key,int net,String issue) {
        if (issue.isEmpty() && capabilities.endpoint(key)) {
            b.gathered.merge(key,(long)net,Math::addExact);
            return RecipeTreeNode.missingLeaf(key,net,0,false,"需采集");
        }
        if (issue.isEmpty()) issue="无合法生产来源";
        block(key.displayName+" ×"+net+" · "+issue);
        owner.missingSources.put(key.canonicalKey(),issue);
        return RecipeTreeNode.missingLeaf(key,net,0,false,issue).unverifiedRoute();
    }

    private void prepare(OrderLayout.Installation installation) {
        check();
        Route route=installation.route();
        var device=route.device();
        Layout quote=installation.layout();
        if (!quote.problem().isEmpty()) block(quote.problem());
        if (!quote.equals(owner.layout(List.copyOf(b.built.keySet()),device)))
            block("建设顺序改变了工作排，请核实配套材料");
        List<RecipeTreeNode> items=new ArrayList<>();
        items.add(material(installation.machine(),1));
        for (Input input:installation.supplies())
            items.add(material(input,quote.supplies().get(input.key())));
        b.built.put(device.id,new Build(device,route.step().machineId,route.step().minTier,quote,List.copyOf(items)));
        b.cost[1]+=1+Math.max(0,device.tier)+quote.supplies().values().stream().mapToInt(v->v).sum();
        b.cost[5]+=2;
    }

    // Sum shared input requirements from high to low levels before rounding
    // batch counts. Keep separate lots for each construction and tool operation.
    // A coproduct can change downstream net demand, so leave those subgraphs
    // to the chronological ledger instead of assuming future stock.
    private Map<Proof,Integer> lots(Proof root,int quantity) {
        Map<Proof,Integer> demand=new IdentityHashMap<>();
        List<Proof> order=new ArrayList<>();
        Set<ItemKey> extras=new HashSet<>();
        order.add(root);
        demand.put(root,quantity);
        for (int i=0;i<order.size();i++) {
            check();
            Proof p=order.get(i);
            for (var extra:p.route().step().extraOutputs) if (extra.count>0) extras.add(extra.item);
            for (Input in:p.inputs()) {
                if (in.spec().nonConsumed || in.producer()==null) continue;
                if (demand.putIfAbsent(in.producer(),0)==null) order.add(in.producer());
            }
        }
        order.sort(Comparator.comparingInt(Proof::depth).reversed());
        for (Proof p:order) {
            RecipeStep step=p.route().step();
            int total=demand.get(p);
            boolean variable=p!=root && (total<0 || extras.contains(step.primaryOutput)
                    || b.available(step.primaryOutput)>0);
            if (variable) demand.put(p,-1);
            int runs=variable?0:1+(total-1)/step.primaryOutputCount;
            for (Input in:p.inputs()) {
                if (in.spec().nonConsumed || in.producer()==null) continue;
                int prior=demand.get(in.producer());
                demand.put(in.producer(),variable || prior<0 ? -1 :
                        Math.addExact(prior,Math.multiplyExact(in.spec().count,runs)));
            }
        }
        return demand;
    }

    private RecipeTreeNode material(Input input,int count) {
        return material(input,count,null);
    }

    private RecipeTreeNode material(Input input,int count,Map<Proof,Integer> lots) {
        check();
        ItemKey key=input.key();
        int take=Math.min(count,b.available(key));
        var info=e.gatherInfo(key);
        int earlier=take==0?0:b.take(key,take,info==null?0:info.tier);
        if (take==count) {
            if (lots!=null && input.producer()!=null)
                lots.computeIfPresent(input.producer(),(p,n)->n>count?n-count:0);
            return RecipeTreeNode.allocated(key,count,earlier,false);
        }
        int net=count-take;
        Proof source=source(input);
        RecipeTreeNode node;
        if (source==null) {
            String issue=input.issue();
            if (issue.isEmpty() && !capabilities.endpoint(key)) issue="缺少独立生产来源";
            node=missing(key,net,issue);
        } else {
            if (lots==null || input.producer()==null) node=craft(source,net,false);
            else {
                Integer total=lots.remove(source);
                int lot=total==null?net:Math.max(net,total-take);
                node=craft(source,net,false,lot,lots);
            }
        }
        return node.withAllocatedInputs(count,take,earlier);
    }

    // A stock seed may have a separate production proof. Do not bootstrap
    // that same seed from its own derivatives, or install a device mid-craft.
    private Proof source(Input input) {
        Proof source=input.producer();
        if (!input.issue().isEmpty()) return null;
        if (source==null) {
            source=capabilities.producer(input.key(),input.spec().nonConsumed);
            if (source!=null && !independent(source,Collections.newSetFromMap(new IdentityHashMap<>())))
                return null;
        }
        return source;
    }

    private boolean independent(Proof p,Set<Proof> seen) {
        if (!seen.add(p)) return true;
        var device=p.route().device();
        if (device!=null && !b.built.containsKey(device.id)) return false;
        ItemKey key=p.route().step().primaryOutput;
        if (!active.add(key)) return false;
        try {
            for (Input in:p.inputs()) {
                if (active.contains(in.key()) || in.producer()!=null && !independent(in.producer(),seen))
                    return false;
            }
            return true;
        } finally { active.remove(key); }
    }

    private RecipeTreeNode craft(Proof proof,int required,boolean tool) {
        return craft(proof,required,tool,required,lots(proof,required));
    }

    private RecipeTreeNode craft(Proof proof,int required,boolean tool,int lot,Map<Proof,Integer> lots) {
        check();
        Route route=proof.route();
        RecipeStep step=route.step();
        if (!proof.condition().isEmpty()) block(step.primaryOutput.displayName+" · "+proof.condition());
        if (!active.add(step.primaryOutput)) return missing(step.primaryOutput,required,"循环依赖 · 同一物品重复起步");
        int batches=1+(lot-1)/step.primaryOutputCount;
        Route scaled=new Route(step,route.station(),route.device(),required,batches,tool?1:0,
                route.wave(),route.estimate());
        owner.currentPath="核算数量 · "+step.primaryOutput.displayName+" ×"+required;
        Map<ItemKey,Integer> previous=b.reserved;
        List<RecipeTreeNode> children=new ArrayList<>();
        List<RecipeTreeNode> reusable=step.reusableInputs(route.station(),b.stock);
        if (reusable==null) block("催化剂已被其他工序占用 · "+step.primaryOutput.displayName);
        else {
            children.addAll(reusable);
            Map<ItemKey,Integer> held=new HashMap<>();
            for (var item:reusable) if (item.fromStockCount>0) held.merge(item.item,1,Integer::sum);
            reserve(held);
        }
        Set<String> occupied=new HashSet<>();
        boolean wears=step.isCraftingRecipe() || step.isTreeFarm();
        for (Input in:proof.inputs()) {
            if (in.spec().nonConsumed) children.add(tool(in,wears?batches:1,wears,occupied));
            else children.add(material(in,Math.multiplyExact(in.spec().count,batches),lots));
        }
        b.reserved=previous;
        active.remove(step.primaryOutput);
        RecipeTreeNode result=owner.produce(b,scaled,children);
        if (result==null) return missing(step.primaryOutput,required,"设备或产量未核实");
        if (!proof.condition().isEmpty() && route.device()==null) {
            return new RecipeTreeNode(step.primaryOutput,required,0,result.craftedCount,step,
                    route.station(),batches,false,true,proof.condition(),children).unverifiedRoute();
        }
        return result;
    }

    private void reserve(Map<ItemKey,Integer> held) {
        if (held.isEmpty()) return;
        Map<ItemKey,Integer> next=new HashMap<>(b.reserved);
        held.forEach((key,n)->next.merge(key,n,Math::max));
        b.reserved=next;
    }

    private RecipeTreeNode tool(Input input,int uses,boolean wears,Set<String> occupied) {
        ItemKey key=input.key();
        IngredientSpec slot=IngredientSpec.tool(List.of(key),input.spec().label);
        ToolLedger.Need use=new ToolLedger.Need(uses);
        b.tools.take(slot,b.stock,e.policy,occupied,use,wears);
        holdTools(use);
        List<RecipeTreeNode> made=List.of();
        if (use.shortage>0 && e.policy.manufacture) {
            Proof source=source(input);
            if (source!=null) {
                ItemKey out=source.route().step().primaryOutput;
                int copies=ToolLedger.copies(use.shortage,ToolLedger.capacity(out));
                if (copies>0) {
                    var node=craft(source,copies,true);
                    made=List.of(node);
                    use.made=node.craftedCount;
                    b.tools.credit(out,use.made);
                    b.tools.take(slot,b.stock,e.policy,occupied,use,wears);
                }
            }
        }
        if (use.shortage>0) {
            if (!input.issue().isEmpty()) use.reason=input.issue();
            if (use.reason.isEmpty()) use.reason="工具可用次数不足";
            block(key.displayName+" · "+use.reason+"，缺 "+use.shortage+" 次");
        }
        for (var piece:use.pieces) {
            if (piece.spent>0) b.cost[4]+=piece.spent*(double)Math.max(1,piece.perCraft)/Math.max(1L,piece.maximum);
            b.tier=Math.max(b.tier,piece.grade);
        }
        String note=use.shortage>0?use.reason:use.made>0?"制造 "+use.made+" 件":"复用";
        return new RecipeTreeNode(key,1,0,0,null,null,0,true,use.shortage>0,note,made).toolUse(use);
    }

    private void holdTools(ToolLedger.Need use) {
        Map<ItemKey,Integer> held=new HashMap<>();
        for (var piece:use.pieces) if (!piece.planned) {
            ItemKey physical=ItemKey.fromCanonicalKey(piece.key);
            if (physical!=null) held.merge(physical,piece.ordinal,Math::max);
        }
        reserve(held);
    }
}
