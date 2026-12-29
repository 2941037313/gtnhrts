package com.rtsforeman.legacy.production.recipe;

import com.google.gson.*;
import com.rtsforeman.legacy.production.recipe.RecipeGraph.*;
import java.util.*;

/** Detached, paged POM view. Usage links retain the recipe and slot identity
 * but do not keep the graph or mutable world references alive. */
public final class MaterialCatalog {
    private record Source(String kind,Integer tier,Integer cropLevel,List<String> dimensions,
                          boolean accessible,boolean preferred) {}
    private record Use(int group,String product,String recipe,String machine,int slot,int choices,int amount,
                       boolean conditional) {}
    private static final class Row {
        final String key,name,unit;
        final int stock;
        final List<Source> sources=new ArrayList<>();
        final Set<Use> links=new LinkedHashSet<>();
        List<Use> uses;
        boolean accessible;
        Supply rank;

        Row(RecipeGraph graph,Product p) {
            ItemKey item=p.item();
            key=item.canonicalKey();
            name=p.sources.stream().map(e->e.name).filter(n->n!=null && !n.isBlank()).findFirst()
                    .orElse(item.displayName);
            unit=item.isFluid() || item.isSmelteryFluid()?"mB":"件";
            stock=graph.e.initialStock.getOrDefault(item,0);
            for (var entry:p.sources) {
                boolean open=graph.allowed(entry);
                sources.add(new Source(entry.source.id,entry.tier,GatherCropSource.minimumLevel(entry),
                        entry.dimensions,open,entry==p.preferred));
                accessible|=open;
                if (entry==p.preferred) rank=Supply.of(entry);
            }
        }
    }
    private final List<Row> rows;
    private MaterialCatalog(Collection<Row> entries) {
        rows=new ArrayList<>(entries);
        for (Row row:rows) {
            row.uses=List.copyOf(row.links);
            row.links.clear();
        }
        rows.sort(Comparator.comparing((Row r)->!r.accessible)
                .thenComparing(r->r.rank,Comparator.nullsLast(Supply::compareTo)).thenComparing(r->r.key));
    }

    static MaterialCatalog collect(RecipeGraph graph) {
        Map<String,Row> entries=new LinkedHashMap<>();
        int group=0;
        Set<Product> seen=new HashSet<>();
        ArrayDeque<Product> queue=new ArrayDeque<>();
        queue.add(graph.root);
        while (!queue.isEmpty()) {
            graph.check();
            Product p=queue.remove();
            if (!seen.add(p)) continue;
            if (!p.sources.isEmpty()) entries.computeIfAbsent(p.item().canonicalKey(),k->new Row(graph,p));
            for (Edge edge:p.recipes) {
                if (edge.remaining!=0 && !edge.preview && !edge.diagnostic) continue;
                RecipeStep step=edge.route.step();
                String machine=edge.route.device()==null?step.machineId:edge.route.device().displayName;
                if (edge.water!=null && !edge.water.sources.isEmpty()) {
                    Row water=entries.computeIfAbsent(edge.water.item().canonicalKey(),k->new Row(graph,edge.water));
                    water.links.add(new Use(++group,p.item().displayName,step.recipeId,machine,0,1,1000,
                            !edge.condition.isEmpty()));
                }
                for (int i=0;i<edge.slots.size();i++) {
                    Slot slot=edge.slots.get(i);
                    int slotId=++group;
                    for (Product child:slot.choices) {
                        if (child==p || child==graph.root) continue;
                        if (!child.sources.isEmpty() && child.item().meta!=ItemKey.WILDCARD_META) {
                            Row row=entries.computeIfAbsent(child.item().canonicalKey(),k->new Row(graph,child));
                            row.links.add(new Use(slotId,p.item().displayName,step.recipeId,machine,i+1,
                                    slot.choices.size(),slot.spec.count,edge.diagnostic || !edge.condition.isEmpty()));
                        }
                        if (!seen.contains(child) && !child.recipes.isEmpty()) queue.add(child);
                    }
                }
            }
        }
        return new MaterialCatalog(entries.values());
    }

    public int size() { return rows.size(); }

    public JsonObject page(int offset,int rowIndex,int group,String query) {
        JsonObject out=new JsonObject();
        Gson gson=new Gson();
        if (offset<0 || rowIndex< -1 || rowIndex>=rows.size()) throw new IllegalArgumentException("候选物料页码无效");
        if (rowIndex>=0) {
            var uses=rows.get(rowIndex).uses;
            if (offset>uses.size()) throw new IllegalArgumentException("用途页码无效");
            out.addProperty("total",uses.size());
            out.add("rows",gson.toJsonTree(uses.subList(offset,Math.min(offset+16,uses.size()))));
            return out;
        }
        String term=query.trim().toLowerCase(Locale.ROOT);
        JsonArray page=new JsonArray();
        int total=0;
        for (int i=0;i<rows.size();i++) {
            Row row=rows.get(i);
            if (group>0 && row.uses.stream().noneMatch(u->u.group==group)) continue;
            if (!term.isEmpty() && !(row.key+" "+row.name).toLowerCase(Locale.ROOT).contains(term)) continue;
            if (total++<offset || page.size()>=16) continue;
            JsonObject o=new JsonObject();
            o.addProperty("index",i);
            o.addProperty("key",row.key);
            o.addProperty("name",row.name);
            o.addProperty("stock",row.stock);
            o.addProperty("unit",row.unit);
            o.addProperty("accessible",row.accessible);
            o.addProperty("uses",row.uses.size());
            o.add("sources",gson.toJsonTree(row.sources));
            page.add(o);
        }
        out.addProperty("total",total);
        out.add("rows",page);
        return out;
    }
}
