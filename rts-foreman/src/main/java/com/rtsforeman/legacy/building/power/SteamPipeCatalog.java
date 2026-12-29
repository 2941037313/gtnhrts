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
 * S4 蒸汽：GT 流体管道规格表（不可变）+ 可选库存快照。纯 Java；真实 OreDict 读取在
 * {@link #fromOreDictionary()} 里用反射完成，GT/OreDict 不可用时返回空表而不抛异常。
 *
 * <p>选管顺序（对所需的 L/t 与蒸汽温度）：{@code channels==1 && gasProof && heatResistance>=温度
 * && throughputLt>=需求} → 吞吐量最小（刚好够用） → 有库存(或库存未知)优先 → id 字典序。
 * 共享干线时 {@link SteamPlanner}/{@link PowerPlanner} 会按叠加后的 L/t 复选更大的管子。</p>
 */
public final class SteamPipeCatalog {
    private static final SteamPipeCatalog EMPTY = new SteamPipeCatalog(Collections.<SteamPipeSpec>emptyList(),
            Collections.<String, Integer>emptyMap());

    private final List<SteamPipeSpec> specs;
    private final Map<String, Integer> stock;

    private SteamPipeCatalog(List<SteamPipeSpec> specs, Map<String, Integer> stock) {
        this.specs = Collections.unmodifiableList(new ArrayList<>(specs));
        Map<String, Integer> copy = new LinkedHashMap<>();
        if (stock != null) {
            for (Map.Entry<String, Integer> e : stock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) copy.put(e.getKey(), e.getValue());
            }
        }
        this.stock = Collections.unmodifiableMap(copy);
    }

    public static SteamPipeCatalog empty() {
        return EMPTY;
    }

    public static SteamPipeCatalog of(List<SteamPipeSpec> specs) {
        return of(specs, null);
    }

    public static SteamPipeCatalog of(List<SteamPipeSpec> specs, Map<String, Integer> stock) {
        List<SteamPipeSpec> clean = new ArrayList<>();
        if (specs != null) for (SteamPipeSpec s : specs) if (s != null) clean.add(s);
        if (clean.isEmpty()) return EMPTY;
        return new SteamPipeCatalog(clean, stock);
    }

    /** 带库存的新表（原表不变）。库存值 &lt;0 或缺失 = 未知。 */
    public SteamPipeCatalog withStock(Map<String, Integer> newStock) {
        return new SteamPipeCatalog(this.specs, newStock);
    }

    public List<SteamPipeSpec> specs() {
        return specs;
    }

    /** 原始库存映射（未修改副本由调用方自行防御）。 */
    public Map<String, Integer> stock() {
        return stock;
    }

    /** 库存数量；未知（没有该 id 或值 &lt;0）返回 -1。 */
    public int stockOf(String id) {
        Integer n = stock.get(id);
        return n == null ? -1 : (n < 0 ? -1 : n);
    }

    private boolean outOfStock(SteamPipeSpec s) {
        return stockOf(s.id) == 0;
    }

    /**
     * 所有可用于该温度蒸汽且吞吐 ≥ requiredLt 的单通道规格，按偏好排序（吞吐最小 → 有库存优先 → id）。
     * 只返回副本列表，不改内部表。
     */
    public List<SteamPipeSpec> selectable(long requiredLt, int steamTemperature) {
        List<SteamPipeSpec> out = new ArrayList<>();
        for (SteamPipeSpec s : specs) {
            if (s != null && s.adequateFor(requiredLt, steamTemperature)) out.add(s);
        }
        Collections.sort(out, new Comparator<SteamPipeSpec>() {
            @Override
            public int compare(SteamPipeSpec a, SteamPipeSpec b) {
                int c = Integer.compare(a.throughputLt, b.throughputLt);
                if (c != 0) return c;
                c = Boolean.compare(outOfStock(a), outOfStock(b));
                if (c != 0) return c;
                return a.id.compareTo(b.id);
            }
        });
        return out;
    }

    public SteamPipeSpec select(long requiredLt, int steamTemperature) {
        List<SteamPipeSpec> list = selectable(requiredLt, steamTemperature);
        return list.isEmpty() ? null : list.get(0);
    }

    public boolean isEmpty() {
        return specs.isEmpty();
    }

    /**
     * 真实实现：从 OreDictionary 的 {@code pipe*} 物品（pipeTiny/Small/Medium/Large/Huge/Quadruple/Nonuple…）
     * 读取对应 GT {@code MTEFluidPipe} 的 {@code mCapacity/mPipeAmount/mHeatResistance/mGasProof/mMaterial}。
     * 全部反射 + catch Throwable：无 GT/无 OreDict/类名或字段变动时返回空表，不在无头 JUnit 里强制加载 MC 类。
     */
    public static SteamPipeCatalog fromOreDictionary() {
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

            Class<?> pipeClass = Class.forName("gregtech.api.metatileentity.implementations.MTEFluidPipe");
            Field fCapacity = pipeClass.getField("mCapacity");
            Field fPipeAmount = pipeClass.getField("mPipeAmount");
            Field fHeat = pipeClass.getField("mHeatResistance");
            Field fGas = pipeClass.getField("mGasProof");
            Field fMaterial = pipeClass.getField("mMaterial");

            List<SteamPipeSpec> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String name : names) {
                if (name == null || !name.startsWith("pipe")) continue;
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
                        if (mte == null || !pipeClass.isInstance(mte)) continue;
                        int capacity = fCapacity.getInt(mte);
                        int amount = fPipeAmount.getInt(mte);
                        int heat = fHeat.getInt(mte);
                        boolean gas = fGas.getBoolean(mte);
                        String material = materialName(fMaterial.get(mte));
                        String id = name + (ores.size() > 1 ? "#" + dmg : "");
                        if (!seen.add(id)) continue;
                        out.add(new SteamPipeSpec(id, material, sizeOf(name),
                                SteamMath.pipeThroughputLt(capacity, amount), heat, amount, gas,
                                "oredict:" + name));
                    } catch (Throwable ignored) {
                        // 单个物品读不了就跳过，不影响其它管道
                    }
                }
            }
            return SteamPipeCatalog.of(out);
        } catch (Throwable t) {
            return EMPTY;
        }
    }

    private static String materialName(Object material) {
        if (material == null) return "";
        try {
            Object name = material.getClass().getField("mName").get(material);
            return name == null ? "" : String.valueOf(name);
        } catch (Throwable ignored) {
            return String.valueOf(material);
        }
    }

    private static String sizeOf(String oreName) {
        if (oreName.startsWith("pipeTiny")) return "tiny";
        if (oreName.startsWith("pipeSmall")) return "small";
        if (oreName.startsWith("pipeMedium")) return "medium";
        if (oreName.startsWith("pipeLarge")) return "large";
        if (oreName.startsWith("pipeHuge")) return "huge";
        if (oreName.startsWith("pipeQuadruple")) return "quadruple";
        if (oreName.startsWith("pipeNonuple")) return "nonuple";
        return "";
    }
}
