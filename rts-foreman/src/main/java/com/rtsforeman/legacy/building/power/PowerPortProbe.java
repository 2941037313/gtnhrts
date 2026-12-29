package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.GtMachineInspector;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.metatileentity.MetaTileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Method;

/**
 * S4 P1：从 GT5U 自身的能量面元数据读取“哪一侧能输出/输入 EU”。
 *
 * <p>已用 GT5-Unofficial 5.09.54.265 的字节码核实：
 * <ul>
 *   <li>{@code MetaTileEntity.isOutputFacing(side)} / {@code isInputFacing(side)} 是每台机器自己的规则；</li>
 *   <li>普通发电机 {@code MTEBasicGenerator.isOutputFacing} 恒 true（6 面都输出）；</li>
 *   <li>电池缓冲 {@code MTEBasicBatteryBuffer} / 动力仓 {@code MTEHatchDynamo} 仅 {@code getFrontFacing()} 一面输出；</li>
 *   <li>{@code MTETransformer} 输出面 = 非输入面；能源仓 {@code MTEHatchEnergy} 仅正面输入；</li>
 *   <li>{@code MTEBasicMachine} 输入面 = 除 {@code mMainFacing} 以外的面。</li>
 * </ul>
 * 读不到 / 全是 false（未知）时保守返回 {@link PowerDirs#ALL}，由执行后的通电验证再收敛，不把猜测写死。</p>
 *
 * <p>位约定与 {@link SourceCandidate#outputMask} / {@link PowerDemand#acceptSides} 一致：
 * 方向 = 从方块格指向相邻线缆格（{@code 1 << PowerDirs 方向编号}）。</p>
 */
public final class PowerPortProbe {
    private PowerPortProbe() {}

    /** 候选输出面 bitmask；未知/无 GT 元数据时返回 6 面全可。 */
    public static int outputMask(IMetaTileEntity mte) {
        return faceMask(mte, "isOutputFacing", true);
    }

    /** 候选输入（受电）面 bitmask；未知/无 GT 元数据时返回 6 面全可。 */
    public static int inputMask(IMetaTileEntity mte) {
        return faceMask(mte, "isInputFacing", false);
    }

    /** 纯 Java：6 个面是否可用的布尔数组 → bitmask；一个都没有（未知）时回退为 {@link PowerDirs#ALL}。 */
    public static int maskOf(boolean[] faces) {
        if (faces == null) return PowerDirs.ALL;
        int mask = 0;
        for (int d = 0; d < Math.min(PowerDirs.COUNT, faces.length); d++) {
            if (faces[d]) mask |= 1 << d;
        }
        return mask == 0 ? PowerDirs.ALL : mask;
    }

    private static int faceMask(IMetaTileEntity mte, String method, boolean output) {
        if (mte == null) return PowerDirs.ALL;
        try {
            boolean[] faces = new boolean[PowerDirs.COUNT];
            if (mte instanceof MetaTileEntity) {
                MetaTileEntity base = (MetaTileEntity) mte;
                for (int d = 0; d < PowerDirs.COUNT; d++) {
                    ForgeDirection side = ForgeDirection.getOrientation(d);
                    faces[d] = output ? base.isOutputFacing(side) : base.isInputFacing(side);
                }
            } else {
                Method m = GtMachineInspector.ReflectionCache.findMethod(mte.getClass(), method, ForgeDirection.class);
                if (m == null) return PowerDirs.ALL;
                for (int d = 0; d < PowerDirs.COUNT; d++) {
                    faces[d] = Boolean.TRUE.equals(m.invoke(mte, ForgeDirection.getOrientation(d)));
                }
            }
            return maskOf(faces);
        } catch (Throwable ignored) {
            return PowerDirs.ALL;
        }
    }
}
