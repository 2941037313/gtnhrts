package com.rtsforeman.legacy.api.ui;

import com.google.gson.*;
import com.rtsforeman.legacy.ai.MesRows;
import com.rtsforeman.legacy.building.construction.*;
import com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager;
import com.rtsforeman.legacy.external.RtsCraftTreeAdapter;
import com.rtsforeman.legacy.production.recipe.*;
import com.rtsforeman.legacy.world.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;

/** One reader cursor per MES tree. No storage, order or station mutations on the worker. */
public final class SearchSession {
    private final int[] weights={30,25,20,10,10,5};
    private final Map<Integer,JointSearch.Solution> versions=new LinkedHashMap<>();
    public final long serial;
    private final int generation;
    private final String entry;
    private final boolean allow,voltageAuto,hasArea;
    private final long started;
    private final long configRevision;
    private volatile long indexRevision;
    private volatile boolean stop;
    private volatile String end="";
    private volatile long finished;
    private volatile JointSearch search;
    private volatile long firstMs;
    private volatile int latest;
    private volatile int acknowledged;
    private volatile String issue="";
    private volatile String scope="";
    private final Map<ItemKey,Integer> stock;
    private final String stations;
    private final ItemKey target;
    private final int count;

    SearchSession(SimulationUiApi.Snapshot snapshot,JsonObject args,List<WorldStation> worldStations) {
        generation=snapshot.generation;
        voltageAuto=snapshot.voltageAuto;
        hasArea=StorageAccessConfig.get().getWorkAreas().stream()
                .anyMatch(a->a.enabled() && BuildOrderManager.isMachineArea(a));
        serial=snapshot.serial;
        started=snapshot.startedAtMs;
        target=snapshot.target;
        count=snapshot.count;
        stock=snapshot.stockAtSolve;
        stations=fingerprint(worldStations);
        configRevision=StorageAccessConfig.get().getRevision();
        entry=args.has("entryId")?args.get("entryId").getAsString():"";
        allow=!args.has("allowMachines") || args.get("allowMachines").getAsBoolean();
        if (args.has("weights")) {
            JsonArray array=args.getAsJsonArray("weights");
            if (array.size()!=weights.length) throw new IllegalArgumentException("成本项数量错误");
            int sum=0;
            for (int i=0;i<weights.length;i++) {
                weights[i]=array.get(i).getAsInt();
                if (weights[i]<0 || weights[i]>100) throw new IllegalArgumentException("权重范围为 0 到 100");
                sum+=weights[i];
            }
            if (sum==0) throw new IllegalArgumentException("请至少保留一个成本项");
        }
    }

    private static String fingerprint(List<WorldStation> stations) {
        List<String> positions=new ArrayList<>();
        for (WorldStation s:stations) {
            var entries=new TreeMap<String,Integer>();
            s.installedInputs().forEach((k,v)->entries.put(k.canonicalKey(),v));
            positions.add(s.pos+"/"+s.machineId+"/"+s.isUnderpowered()+"/"+entries);
        }
        Collections.sort(positions);
        return InGameRecipeSource.stationCapabilitySignature(stations)+positions;
    }

    private boolean stale() {
        return generation!=ClientWarmupManager.currentSessionGeneration()
                || indexRevision!=InGameRecipeSource.get().getIndexRevision()
                || configRevision!=StorageAccessConfig.get().getRevision();
    }

    public synchronized void stop() { stop=true; }

    JointSearch.Solution run(List<WorldStation> worldStations,FeasibilitySimulator.Options options,
                             BooleanSupplier cancelled) {
        try {
            InGameRecipeSource.get().ensureCompleteIndex();
            indexRevision=InGameRecipeSource.get().getIndexRevision();
            BooleanSupplier interrupted=()->stop || cancelled.getAsBoolean() || stale();
            options.allowGhostStations=allow;
            search=new JointSearch(target,count,stock,worldStations,options,voltageAuto,interrupted,
                    ids->requestLayout(ids,interrupted),weights,sol->{
                        if (interrupted.getAsBoolean()) throw new CancellationException();
                        synchronized (this) {
                            if (stop) throw new CancellationException();
                            if (latest==0) firstMs=System.currentTimeMillis()-started;
                            versions.put(++latest,sol);
                        }
                    });
            JointSearch.Solution result=search.run();
            scope=search.coverage();
            if (result!=null && !result.blocker().isEmpty()) issue=result.blocker();
            if (result==null) issue=search.reason;
            end=result==null?search.reason:result.result().summary;
            return result;
        } catch (CancellationException ex) {
            if (stop && search!=null) {
                try { search.freezeDraft(); }
                catch (RuntimeException | StackOverflowError unavailable) {
                    search.draft=null;
                    issue="停止时无法保留当前草图";
                }
            }
            end=stop?"已停止":stale()?"快照已失效":"已取消";
        } catch (RuntimeException | StackOverflowError ex) {
            issue=ex.getClass().getSimpleName()+" "+String.valueOf(ex.getMessage());
            end="求解中断";
            com.rtsforeman.legacy.GtnhRtsMod.LOG.warn("MES joint search interrupted",ex);
        } finally {
            if (search!=null) {
                scope=search.coverage();
                search.release();
            }
            finished=System.currentTimeMillis();
        }
        synchronized (this) { return versions.get(latest); }
    }

    /** Run the existing detached MesRows dry layout on the client thread. Cache by ordered prefix. */
    private JointSearch.Layout requestLayout(List<String> ids, BooleanSupplier cancel) {
        if (!hasArea) return new JointSearch.Layout(-1,"","[]",Map.of(),"没有可建设的工作区");
        CompletableFuture<JointSearch.Layout> future=new CompletableFuture<>();
        Minecraft.getMinecraft().func_152344_a((Runnable)()->{
            if (cancel.getAsBoolean()) { future.cancel(false); return; }
            try { future.complete(layout(ids)); }
            catch (Throwable error) { future.completeExceptionally(error); }
        });
        while (!cancel.getAsBoolean()) {
            try { return future.get(100,TimeUnit.MILLISECONDS); }
            catch (TimeoutException wait) { /* allow superseding the running search */ }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new CancellationException(); }
            catch (ExecutionException ex) { throw new IllegalStateException(ex.getCause()); }
        }
        throw new CancellationException();
    }

    public static JointSearch.Layout layout(List<String> ids) {
        List<StorageAccessConfig.WorkArea> areas=StorageAccessConfig.get().getWorkAreas();
        String problem="没有可建设的工作区";
        for (int i=0;i<areas.size();i++) {
            var area=areas.get(i);
            if (!area.enabled() || !BuildOrderManager.isMachineArea(area)) continue;
            try {
                MesRows rows=new MesRows();
                Map<ItemKey,Integer> costs=new LinkedHashMap<>();
                String slots="[]";
                for (String id:ids) {
                    BuildDevice d=BuildDeviceCatalog.get().byId(id);
                    if (d==null || !d.enabled) throw new IllegalArgumentException("设备已禁用");
                    costs.clear();
                    slots="[]";
                    if (RowLayoutPolicies.forDevice(d)==null) continue;
                    JsonObject args=new JsonObject();
                    args.addProperty("deviceId",id);
                    args.addProperty("count",1);
                    args.addProperty("areaIndex",i);
                    rows.plan(args).forEach((k,v)->{
                        ItemKey raw=ItemKey.fromCanonicalKey(k);
                        ItemKey local=RtsCraftTreeAdapter.localizeItem(raw);
                        costs.put(local==null?raw:local,v);
                    });
                    slots=rows.layout();
                }
                var r=area.region();
                String key=r.minX+","+r.minY+","+r.minZ+"/"+r.maxX+","+r.maxY+","+r.maxZ;
                return new JointSearch.Layout(i,key,slots,Collections.unmodifiableMap(costs),"");
            } catch (RuntimeException ex) { problem="工作排待核实 · "+ex.getMessage(); }
        }
        return new JointSearch.Layout(-1,"","[]",Map.of(),problem);
    }

    private static boolean orderable(JointSearch.Solution sol) {
        if (sol==null || !sol.blocker().isEmpty()) return false;
        var result=sol.result();
        return result.feasible() && result.witness!=null && !result.witness.hasUnverifiedBranch
                && result.gaps.isEmpty() && !result.hasUnverifiedTools() && result.needed>0;
    }

    public JointSearch.Solution freeze(JsonObject args,String entryId) {
        if (args.get("serial").getAsLong()!=serial || !entry.equals(entryId) || stale()
                || allow!=args.get("allowMachines").getAsBoolean())
            throw new IllegalArgumentException("仿真环境或参数已变化，请重新仿真");
        JointSearch.Solution sol;
        synchronized (this) { sol=versions.get(args.get("revision").getAsInt()); }
        if (!orderable(sol))
            throw new IllegalArgumentException("版本无效、材料不齐、条件待核实或库存已满足");
        Minecraft mc=Minecraft.getMinecraft();
        var registry=StationRegistry.get();
        var feet=com.rtsforeman.legacy.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!ItemKey.sameObservedStock(stock,registry.collectAvailableStock(mc.thePlayer))
                || !stations.equals(fingerprint(
                        registry.getPlanningStations(mc.theWorld,feet))))
            throw new IllegalArgumentException("库存、耐久或工作站已变化，请重新仿真");
        if (args.has("preview") && args.get("preview").getAsBoolean()) {
            synchronized (this) { pinned=args.get("revision").getAsInt(); }
        }
        return sol;
    }
    // Pin a paged draft while the worker continues improving its graph. This cursor
    // cannot acknowledge, reserve or replace a full order revision.
    private JointSearch.Draft sending;

    private String draftPage(JsonObject out,JointSearch.Draft d,int page) {
        String tree=d.tree();
        int start=Math.multiplyExact(page,PAGE);
        if (start<0 || start>=tree.length()) throw new IllegalArgumentException("草图页码无效");
        int last=Math.min(tree.length(),start+PAGE);
        if (start>0 && Character.isLowSurrogate(tree.charAt(start))) start--;
        if (last<tree.length() && Character.isLowSurrogate(tree.charAt(last))) last--;
        out.addProperty("draftVersion",d.version());
        out.addProperty("draftPart",tree.substring(start,last));
        out.addProperty("draftMore",last<tree.length());
        return out.toString();
    }

    private int cachedRevision=-1;
    private String treeText;
    private static final int PAGE=90000;

    // Independent cursor: inspecting a node cannot advance the draft or order revision.
    private String sourcePage(JsonObject args) {
        if (!args.has("serial")) throw new IllegalArgumentException("需要仿真轮次");
        String key=args.get("sourceKey").getAsString();
        boolean tool=args.has("sourceTool") && args.get("sourceTool").getAsBoolean();
        List<JointSearch.SourceNote> rows=search==null?List.of():search.report(key,tool);
        int offset=args.has("sourceOffset")?args.get("sourceOffset").getAsInt():0;
        if (offset<0 || offset>rows.size()) throw new IllegalArgumentException("候选页码无效");
        JsonObject out=new JsonObject();
        out.addProperty("ok",true);
        out.addProperty("serial",serial);
        out.addProperty("total",rows.size());
        JsonArray page=new JsonArray();
        for (int i=offset;i<rows.size() && i-offset<24;i++) {
            JointSearch.SourceNote note=rows.get(i);
            RecipeStep step=note.step;
            JsonObject row=new JsonObject();
            row.addProperty("id",step.recipeId);
            row.addProperty("machine",step.machineId==null?"":
                    com.rtsforeman.legacy.client.RtsI18n.machineName(step.machineId));
            row.addProperty("device",note.device);
            row.addProperty("inputs",PinnedRecipeSpec.buildSummaryHint(step));
            row.addProperty("tier",step.minTier);
            row.addProperty("eut",step.eut);
            row.addProperty("reason",note.observation);
            page.add(row);
        }
        out.add("sources",page);
        return out.toString();
    }

    public synchronized String read(JsonObject args) {
        if (args.has("serial") && args.get("serial").getAsLong()!=serial)
            throw new IllegalArgumentException("仿真已被替换");
        if (args.has("sourceKey")) return sourcePage(args);
        if (args.has("materialOffset")) {
            if (!args.has("serial") || search==null || search.materialCatalog==null ||
                    !args.has("revision") || !versions.containsKey(args.get("revision").getAsInt()))
                throw new IllegalArgumentException("物料清单已失效，请重新仿真");
            JsonObject page=search.materialCatalog.page(args.get("materialOffset").getAsInt(),
                    args.has("materialIndex")?args.get("materialIndex").getAsInt():-1,
                    args.has("materialGroup")?args.get("materialGroup").getAsInt():0,
                    args.has("materialQuery")?args.get("materialQuery").getAsString():"");
            page.addProperty("ok",true);
            page.addProperty("serial",serial);
            page.addProperty("revision",args.get("revision").getAsInt());
            return page.toString();
        }
        if (args.has("stop") && args.get("stop").getAsBoolean()) stop();
        if (args.has("signalOnly")) return "{\"ok\":true}";
        int after=args.has("after") ? args.get("after").getAsInt():latest;
        if (after<0 || after>latest) throw new IllegalArgumentException("版本游标失效");
        int rev=args.has("revision") ? args.get("revision").getAsInt():Math.min(latest,after+1);
        boolean done=!end.isEmpty() && rev>=latest;
        JsonObject out=new JsonObject();
        out.addProperty("ok",true);
        out.addProperty("joint",true);
        out.addProperty("serial",serial);
        if (args.has("draftPage")) {
            if (sending==null || sending.version()!=args.get("draftVersion").getAsLong())
                throw new IllegalArgumentException("草图已更新，请重新读取");
            return draftPage(out,sending,args.get("draftPage").getAsInt());
        }
        out.addProperty("revision",rev);
        out.addProperty("latest",latest);
        out.addProperty("state",done?"READY":"RUNNING");
        out.addProperty("elapsedMs",(finished==0?System.currentTimeMillis():finished)-started);
        out.addProperty("phase",done?end:search==null?"建立配方索引"
                :search.propagating?"模拟 · 分析库存与可采物料":"规划 · 核算材料、工具与设备");
        if (search!=null) {
            out.addProperty("outcome",search.outcome);
            out.addProperty("stockKinds",search.stockKinds);
            out.addProperty("unlocked",search.unlocked);
            out.addProperty("stockUnlocked",search.stockUnlocked);
            out.addProperty("candidateCount",search.materialCatalog==null?0:search.materialCatalog.size());
            out.addProperty("wave",search.wave);
        }
        JointSearch.Draft d=search==null?null:search.draft;
        if (d!=null) {
            out.addProperty("demanded",d.demanded());
            out.addProperty("solved",d.solved());
            out.addProperty("rejected",d.rejected());
            out.addProperty("locked",d.locked());
            out.addProperty("switches",d.switches());
            out.addProperty("routeChange",d.change());
        }
        out.addProperty("currentPath",done || search==null || search.currentPath==null?"":search.currentPath);
        out.addProperty("shortestFailure",search==null?"":search.reason);
        out.addProperty("cacheHits",search==null?0:search.cacheHits);
        out.addProperty("splitAttempts",search==null?0:search.exploredBatches);
        out.addProperty("nodes",search==null?0:search.visited);
        out.addProperty("cuts",search==null?0:search.cuts);
        out.addProperty("backtracks",search==null?0:search.backtracks);
        out.addProperty("queued",search==null?0:search.queued);
        out.addProperty("coverage",scope);
        out.addProperty("recipes",search==null?0:search.recipesRead);
        out.addProperty("products",search==null?0:search.productsRead);
        out.addProperty("peakQueued",search==null?0:search.peak);
        out.addProperty("firstMs",firstMs);
        out.addProperty("disabled",search==null?0:search.disabled);
        out.addProperty("filtered",search==null?0:search.filtered);
        out.addProperty("duplicate",search==null?0:search.duplicate);
        if (!hasArea && allow && latest==0)
            out.addProperty("notice","没有可建设的工作区，待建设备仅作诊断");
        out.addProperty("issue",issue);
        if (args.has("after") && after>acknowledged) {
            acknowledged=after;
            versions.keySet().removeIf(k->k<after && k!=pinned);
        }

        JointSearch.Solution sol=rev==0?null:versions.get(rev);
        if (rev>0 && sol==null) throw new IllegalArgumentException("仿真版本已释放");
        if (sol==null) {
            out.addProperty("status",done && search!=null && "UNREACHABLE".equals(search.outcome)?"INFEASIBLE":"UNKNOWN");
            out.addProperty("summary",done?issue:"");
            out.addProperty("canPreview",false);
            if (done && d==null) out.addProperty("clearDraft",true);
            if (d!=null && args.has("draftAfter") && args.get("draftAfter").getAsLong()!=d.version()) {
                sending=d;
                return draftPage(out,d,0);
            }
            return out.toString();
        }
        var result=sol.result();
        out.addProperty("mode",result.craftGoal?"PRODUCE":"TOP_UP");
        out.addProperty("needed",result.needed);
        out.addProperty("stockCovered",result.stockCovered);
        out.addProperty("cost",sol.cost());
        out.addProperty("status",result.status.name());
        out.addProperty("summary",result.summary);
        out.addProperty("gaps",result.gaps.size());
        out.addProperty("ghostCount",result.ghostCount());
        out.addProperty("canPreview",orderable(sol) && !stale());
        boolean full=args.has("revision") || after!=rev || !args.has("after");
        if (!full) return out.toString();
        int page=args.has("page") ? args.get("page").getAsInt():0;
        if (cachedRevision!=rev) {
            JsonObject data=new JsonObject();
            Gson gson=new Gson();
            data.add("parts",gson.toJsonTree(sol.parts()));
            data.add("materials",gson.toJsonTree(sol.materials()));
            data.add("blockers",gson.toJsonTree(search.impediments==null?List.of():search.impediments));
            data.add("missingSources",gson.toJsonTree(search.missingSources));
            data.add("blockerKinds",gson.toJsonTree(search.blockerKinds));
            data.add("ghostMachines",RtsCraftTreeAdapter.ghostMachinesJson(result.ghostMachines));
            data.add(result.feasible()?"witness":"partialTree",RtsCraftTreeAdapter.treeNodeJson(
                    result.tree(),"0",new int[1],Integer.MAX_VALUE));
            treeText=data.toString();
            cachedRevision=rev;
        }
        int start=Math.multiplyExact(page,PAGE);
        if (start<0 || start>=treeText.length()) throw new IllegalArgumentException("页码无效");
        int last=Math.min(treeText.length(),start+PAGE);
        if (start>0 && Character.isLowSurrogate(treeText.charAt(start))) start--;
        if (last<treeText.length() && Character.isLowSurrogate(treeText.charAt(last))) last--;
        out.addProperty("part",treeText.substring(start,last));
        out.addProperty("more",last<treeText.length());
        return out.toString();
    }
    private int pinned=-1;
}
