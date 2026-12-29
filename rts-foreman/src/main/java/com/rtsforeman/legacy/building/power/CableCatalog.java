package com.rtsforeman.legacy.building.power;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 线缆规格表（不可变）+ 可选库存快照。纯 Java：选线/排序全部在这里；真实 OreDict 读取在
 * {@link #fromOreDictionary()} 里用反射完成，GT/OreDict 不可用时返回空表而不抛异常。
 *
 * <p>选线顺序（对每条 route 的额定电压、该段安培）：绝缘且电压/安培都够 → 电压档最小 → 线损最小
 * → 安培余量最小 → 有库存(或库存未知)优先 → id 字典序。</p>
 */
public final class CableCatalog {
    private static final CableCatalog EMPTY = new CableCatalog(Collections.<CableSpec>emptyList(),
            Collections.<String, Integer>emptyMap());

    private final List<CableSpec> specs;
    private final Map<String, Integer> stock;

    private CableCatalog(List<CableSpec> specs, Map<String, Integer> stock) {
        this.specs = Collections.unmodifiableList(new ArrayList<>(specs));
        Map<String, Integer> copy = new LinkedHashMap<>();
        if (stock != null) {
            for (Map.Entry<String, Integer> e : stock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) copy.put(e.getKey(), e.getValue());
            }
        }
        this.stock = Collections.unmodifiableMap(copy);
    }

    public static CableCatalog empty() {
        return EMPTY;
    }

    public static CableCatalog of(List<CableSpec> specs) {
        if (specs == null || specs.isEmpty()) return EMPTY;
        List<CableSpec> clean = new ArrayList<>();
        for (CableSpec s : specs) if (s != null) clean.add(s);
        if (clean.isEmpty()) return EMPTY;
        return new CableCatalog(clean, null);
    }

    public static CableCatalog of(List<CableSpec> specs, Map<String, Integer> stock) {
        List<CableSpec> clean = new ArrayList<>();
        if (specs != null) for (CableSpec s : specs) if (s != null) clean.add(s);
        if (clean.isEmpty()) return EMPTY;
        return new CableCatalog(clean, stock);
    }

    /** 带库存的新表（原表不变）。库存值 <0 或缺失 = 未知。 */
    public CableCatalog withStock(Map<String, Integer> newStock) {
        return new CableCatalog(this.specs, newStock);
    }

    public List<CableSpec> specs() {
        return specs;
    }

    /** 按 id 查规格；没有返回 null（验证/执行层按 id 复核实际线缆用）。 */
    public CableSpec specById(String id) {
        if (id == null) return null;
        for (CableSpec s : specs) if (s != null && id.equals(s.id)) return s;
        return null;
    }

    /** 库存数量；未知（没有该 id 或值 <0）返回 -1。 */
    public int stockOf(String id) {
        Integer n = stock.get(id);
        return n == null ? -1 : (n < 0 ? -1 : n);
    }

    private boolean outOfStock(CableSpec s) {
        int n = stockOf(s.id);
        return n == 0;
    }

    /**
     * 所有满足要求（绝缘、电压≥、安培≥）的规格，按偏好排序。只返回副本列表，不动内部表。
     */
    public List<CableSpec> selectable(int requiredVoltage, int requiredAmps) {
        List<CableSpec> out = new ArrayList<>();
        for (CableSpec s : specs) {
            if (s != null && s.adequateFor(requiredVoltage, requiredAmps)) out.add(s);
        }
        Collections.sort(out, new Comparator<CableSpec>() {
            @Override
            public int compare(CableSpec a, CableSpec b) {
                int c = Integer.compare(a.voltage, b.voltage);
                if (c != 0) return c;
                c = Integer.compare(a.lossPerMeter, b.lossPerMeter);
                if (c != 0) return c;
                c = Integer.compare(a.maxAmps, b.maxAmps);
                if (c != 0) return c;
                // 有库存/库存未知 优先于 缺货
                c = Boolean.compare(outOfStock(a), outOfStock(b));
                if (c != 0) return c;
                return a.id.compareTo(b.id);
            }
        });
        return out;
    }

    /** 偏好序第一个满足规格；没有则 null（规划器随后报 NO_CABLE_SPEC）。 */
    public CableSpec select(int requiredVoltage, int requiredAmps) {
        List<CableSpec> list = selectable(requiredVoltage, requiredAmps);
        return list.isEmpty() ? null : list.get(0);
    }

    public boolean isEmpty() {
        return specs.isEmpty();
    }

    /**
     * 真实实现：从 OreDictionary 的 {@code cableGt*}/{@code wireGt*} 物品读取 GT {@code MTECable}
     * 的电压/安培/线损/绝缘字段。全部反射 + catch Throwable：无 GT/无 OreDict/类名变动时返回空表，
     * 绝不抛出，也不在纯 JUnit 环境里强制加载 MC 类。
     */
    public static CableCatalog fromOreDictionary() {
        try {
            Class<?> oreClass = Class.forName("net.minecraftforge.oredict.OreDictionary");
            Method getOreNames = oreClass.getMethod("getOreNames");
            Method getOres = oreClass.getMethod("getOres", String.class);
            Object namesObj = getOreNames.invoke(null);
            if (!(namesObj instanceof String[])) return EMPTY;
            String[] names = (String[]) namesObj;

            Class<?> gtClass = Class.forName("gregtech.api.GregTechAPI");
            Object mtesObj = gtClass.getField("METATILEENTITIES").get(null);
            if (!(mtesObj instanceof Object[])) return EMPTY;
            Object[] mtes = (Object[]) mtesObj;

            Class<?> cableClass = Class.forName("gregtech.api.metatileentity.implementations.MTECable");
            Field fVoltage = cableClass.getField("mVoltage");
            Field fAmps = cableClass.getField("mAmperage");
            Field fLoss = cableClass.getField("mCableLossPerMeter");
            Field fInsulated = cableClass.getField("mInsulated");

            List<CableSpec> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String name : names) {
                if (name == null) continue;
                if (!name.startsWith("cableGt") && !name.startsWith("wireGt")) continue;
                Object oresObj;
                try {
                    oresObj = getOres.invoke(null, name);
                } catch (Throwable t) {
                    continue;
                }
                if (!(oresObj instanceof List)) continue;
                List<?> ores = (List<?>) oresObj;
                for (Object stack : ores) {
                    if (stack == null) continue;
                    try {
                        Object dmgObj = stack.getClass().getMethod("getItemDamage").invoke(stack);
                        int dmg = ((Number) dmgObj).intValue();
                        if (dmg < 0 || dmg >= mtes.length) continue;
                        Object mte = mtes[dmg];
                        if (mte == null || !cableClass.isInstance(mte)) continue;
                        long v = fVoltage.getLong(mte);
                        long a = fAmps.getLong(mte);
                        long l = fLoss.getLong(mte);
                        boolean ins = fInsulated.getBoolean(mte);
                        String id = name + (ores.size() > 1 ? "#" + dmg : "");
                        if (!seen.add(id)) continue;
                        out.add(new CableSpec(id,
                                (int) Math.min(Integer.MAX_VALUE, Math.max(0L, v)),
                                (int) Math.min(Integer.MAX_VALUE, Math.max(1L, a)),
                                (int) Math.min(Integer.MAX_VALUE, Math.max(0L, l)),
                                ins, "oredict:" + name));
                    } catch (Throwable ignored) {
                        // 单个物品读不了就跳过，不影响其它线缆
                    }
                }
            }
            return CableCatalog.of(out);
        } catch (Throwable t) {
            return EMPTY;
        }
    }
}
