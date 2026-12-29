package com.rtsforeman.legacy.production.recipe;

import java.util.*;

/** One ledger per simulation/order. A physical copy is identified by key + observation + ordinal. */
public final class ToolLedger {
    public static final class Use {
        public String key, name, material;
        public int grade, before, spent, after, ordinal, perCraft;
        public long durability, maximum, charge;
        public boolean planned, reusable;
    }
    public static final class Need {
        public final int requested;
        public int shortage, made;
        public final List<Use> pieces = new ArrayList<>();
        public String reason = "";
        public Need(int requested) { this.requested = shortage = requested; }
    }
    private static final class Piece {
        final ItemKey key;
        final ToolFacts facts;
        final int ordinal;
        final boolean planned;
        int uses;
        Piece(ItemKey key, ToolFacts facts, int ordinal, boolean planned, int uses) {
            this.key=key; this.facts=facts; this.ordinal=ordinal; this.planned=planned; this.uses=uses;
        }
    }

    private final ArrayList<Piece> pieces = new ArrayList<>();
    private final ArrayList<Runnable> undo = new ArrayList<>();
    int pieceCount() { return pieces.size(); }
    public int mark() { return undo.size(); }
    public void rollback(int mark) {
        while (undo.size() > mark) undo.remove(undo.size()-1).run();
    }
    public ToolLedger copy() {
        ToolLedger dst = new ToolLedger();
        for (Piece p : pieces) dst.pieces.add(new Piece(p.key,p.facts,p.ordinal,p.planned,p.uses));
        return dst;
    }
    // Immutable dominance key. ItemKey alone deliberately does not include material or remaining wear.
    List<Object> stateKey() {
        List<Object> key = new ArrayList<>();
        for (Piece p : pieces) key.add(Arrays.asList(p.key,p.facts,p.ordinal,p.planned,p.uses));
        return key;
    }
    public ToolLedger() {}
    public ToolLedger(Map<ItemKey,Integer> stock) {
        for (var e : stock.entrySet()) {
            ItemKey key = e.getKey();
            int index = 0;
            for (ToolFacts f : key.tools()) {
                for (int i=0;i<f.copies && index<Math.min(4096,e.getValue());i++)
                    pieces.add(new Piece(key,f,++index,false,f.uses));
            }
        }
    }

    // A tool with no known wear is reusable only for a proven non-wearing item.
    public static int capacity(ItemKey key) {
        ToolFacts f = ToolFacts.first(key);
        return f != null ? f.uses : ToolFacts.requiresObservation(key) ? -1 : Integer.MAX_VALUE;
    }
    /** 现成工具头可以装配。没有头时先尝试直接合成，避免首把锤子依赖锤头加工。 */
    static int assemblyRank(RecipeStep step, int batches, Map<ItemKey,Integer> stock,
                            Map<ItemKey,Integer> reserved) {
        boolean head = false;
        for (IngredientSpec spec : step.inputs) {
            if (spec.nonConsumed || spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
            if (!spec.alternatives.stream().allMatch(k -> k != null && k.oreTags.stream()
                    .anyMatch(tag -> tag != null && tag.startsWith("toolHead")))) continue;
            head = true;
            long needed = (long) batches * spec.count;
            for (var entry : stock.entrySet()) {
                if (spec.accepts(entry.getKey()))
                    needed -= Math.max(0, entry.getValue() - reserved.getOrDefault(entry.getKey(), 0));
            }
            if (needed > 0) return 2;
        }
        return head ? 0 : 1;
    }

    static int gradeRank(ItemKey key) {
        ToolFacts facts = ToolFacts.first(key);
        return facts == null || facts.grade < 0 ? Integer.MAX_VALUE : facts.grade;
    }

    /** 优先现有材料能起步的配方，优先无需其他工具的低门槛材质。等级约束由调用者先过滤。 */
    static int starterRank(RecipeStep step, boolean stocked, Map<ItemKey, Integer> stock) {
        boolean needsTool = false;
        for (IngredientSpec input : step.inputs) {
            if (!input.nonConsumed || input.isProgrammedCircuit) continue;
            if (input.accepts(step.primaryOutput)) return 100;
            needsTool = true;
        }
        ToolFacts facts = ToolFacts.first(step.primaryOutput);
        boolean flint = facts != null && "Flint".equalsIgnoreCase(facts.material);
        int grade = facts == null || facts.grade < 0 ? 8 : Math.min(8, facts.grade);
        // 只用于排序，实际可用性仍须按注册配方展开。原矿与锭同材质时，优先检查其正向加工链。
        boolean hasBase = false;
        if (!stocked && facts != null && facts.material != null && !facts.material.isEmpty()) {
            String raw = "rawOre" + facts.material;
            String ore = "ore" + facts.material;
            String dust = "dust" + facts.material;
            String ingot = "ingot" + facts.material;
            for (var entry : stock.entrySet()) {
                if (entry.getValue() <= 0) continue;
                ItemKey k = entry.getKey();
                if (k.hasOreTag(raw) || k.hasOreTag(ore) || k.hasOreTag(dust) || k.hasOreTag(ingot)
                        || flint && "minecraft:flint".equals(k.registryId)) {
                    hasBase = true;
                    break;
                }
            }
        }
        return (stocked ? 0 : hasBase ? 32 : 64) + (needsTool ? 16 : 0) + (flint ? 0 : 1 + grade);
    }

    public static int copies(int needed, int capacity) {
        return capacity <= 0 ? 0 : 1 + (needed - 1) / capacity;
    }
    public void credit(ItemKey k, int count) {
        int size = pieces.size();
        undo.add(() -> pieces.subList(size,pieces.size()).clear());
        for (int i=0; i<count; i++) pieces.add(new Piece(k,ToolFacts.first(k),size+i+1,true,capacity(k)));
    }

    /** 排序和实际扣耐久使用相同的逐件规则，试算后立即恢复。 */
    boolean covers(IngredientSpec spec, Map<ItemKey,Integer> stock, ToolPolicy policy, int uses, boolean wearing) {
        int before = mark();
        try {
            Need need = new Need(uses);
            take(spec, stock, policy, new HashSet<>(), need, wearing);
            return need.shortage == 0;
        } finally {
            rollback(before);
        }
    }

    public void take(IngredientSpec spec, Map<ItemKey,Integer> stock, ToolPolicy policy,
                     Set<String> occupied, Need need, boolean wearing) {
        List<Piece> choices = new ArrayList<>();
        for (Piece p : pieces) {
            if (!spec.accepts(p.key) || (!p.planned && stock.getOrDefault(p.key,0) < p.ordinal)) continue;
            if (!policy.allowsAlternative(spec,p.key) || !policy.accepts(p.key,p.facts)) { need.reason="等级或材质不符合要求"; continue; }
            if ((wearing || (p.facts != null && p.facts.electric)) && p.uses <= 0) { need.reason=p.uses < 0 ? "工具耐久待核实" : "安全次数不足"; continue; }
            choices.add(p);
        }
        for (var e : stock.entrySet()) {
            ItemKey k = e.getKey();
            if (!spec.accepts(k) || !k.tools().isEmpty() || e.getValue() <= 0 || !policy.allowsAlternative(spec,k)) continue;
            if (ToolFacts.requiresObservation(k) || k.remainingCraftUses >= 0) {
                need.reason="缺少逐件耐久，请刷新库存"; continue;
            }
            for (int i=0;i<Math.min(64,e.getValue());i++)
                choices.add(new Piece(k,null,i+1,false,Integer.MAX_VALUE));
        }
        choices.sort(Comparator.comparing((Piece p) -> p.planned)
                .thenComparingInt(p -> policy.preference(p.key,p.facts))
                .thenComparingInt(p -> p.facts == null ? 0 : p.facts.grade)
                .thenComparingInt(p -> p.uses).thenComparing(p -> p.key.canonicalKey()));
        for (Piece p : choices) {
            if (need.shortage <= 0) break;
            String id = p.key.canonicalKey()+"/"+p.planned+"/"+p.ordinal;
            if (!occupied.add(id)) continue;
            ToolFacts f = p.facts;
            Use u = new Use();
            u.key=p.key.canonicalKey(); u.name=f==null ? p.key.displayName : f.name;
            u.material=f==null ? "" : f.material; u.grade=f==null ? -1 : f.grade;
            u.durability=f==null ? -1 : f.left; u.maximum=f==null ? -1 : f.max;
            u.charge=f==null ? -1 : f.charge; u.perCraft=f==null ? -1 : f.perCraft;
            u.planned=p.planned; u.ordinal=p.ordinal;
            if (f != null && f.uses >= 0 && p.uses >= 0 && f.perCraft > 0) {
                long used = (long)(f.uses-p.uses)*f.perCraft;
                if (u.durability >= 0) u.durability = Math.max(0,u.durability-used);
                if (u.charge >= 0) u.charge = Math.max(0,u.charge-used);
            }
            u.reusable=!wearing || p.uses==Integer.MAX_VALUE;
            u.before=u.reusable ? -1 : p.uses;
            u.spent=u.reusable ? 0 : Math.min(need.shortage,p.uses);
            if (!u.reusable) {
                int before=p.uses;
                undo.add(() -> p.uses=before);
                p.uses-=u.spent;
            }
            u.after=u.reusable ? -1 : p.uses;
            need.shortage=u.reusable ? 0 : need.shortage-u.spent;
            need.pieces.add(u);
        }
        if (need.shortage == 0) need.reason="";
    }
}
