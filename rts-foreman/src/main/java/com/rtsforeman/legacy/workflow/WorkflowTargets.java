package com.rtsforeman.legacy.workflow;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作流目标能力注册表。规则配置里的 targetKind 通过这里找到适配器；
 * 补料运行时只跟这个接口打交道，不直接认某个具体机器类。
 */
public final class WorkflowTargets {
    private WorkflowTargets() {}

    /** 一种“可被工作流绑定为目标”的方块能力。 */
    public interface Adapter {
        String kind();
        CoalBoilerAccess.Inspection inspect(World world, int x, int y, int z);
        CoalBoilerAccess.Inspection inspectTile(TileEntity te);
    }

    private static final Map<String, Adapter> ADAPTERS;

    static {
        Map<String, Adapter> m = new LinkedHashMap<>();
        register(m, new Adapter() {
            @Override public String kind() { return CoalBoilerAccess.KIND; }
            @Override public CoalBoilerAccess.Inspection inspect(World w, int x, int y, int z) {
                return CoalBoilerAccess.inspect(w, x, y, z);
            }
            @Override public CoalBoilerAccess.Inspection inspectTile(TileEntity te) {
                return CoalBoilerAccess.inspectTile(te);
            }
        });
        ADAPTERS = Collections.unmodifiableMap(m);
    }

    private static void register(Map<String, Adapter> m, Adapter a) {
        if (a != null && a.kind() != null && !a.kind().isEmpty() && !m.containsKey(a.kind())) m.put(a.kind(), a);
    }

    /** 按规则配置的 targetKind 取适配器；未注册返回 null。 */
    public static Adapter forKind(String kind) {
        return kind == null ? null : ADAPTERS.get(kind);
    }

    /** 给一个已加载的 tile 找出它的目标 kind（用于“注册”事件 / 场景回填）。 */
    public static String kindOf(TileEntity te) {
        for (Adapter a : ADAPTERS.values()) {
            try {
                if (a.inspectTile(te).ready()) return a.kind();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
}
