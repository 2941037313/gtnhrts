package com.rtsforeman.legacy.building.power;

import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.metatileentity.MetaTileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Method;

/**
 * S4 蒸汽：从 GT5U 自身的流体面元数据读取「哪一侧能进/出蒸汽」。
 *
 * <p>已用 GT5-Unofficial 5.09.54.265 字节码核实：{@code MetaTileEntity.isLiquidInput/isLiquidOutput(side)}
 * 默认恒 true；青铜蒸汽单方块 {@code MTEBasicMachineBronze.isLiquidInput(side)} 复写为
 * {@code side != mMainFacing}（装饰性正面不接受流体输入），{@code isLiquidOutput} 恒 true。
 * 读不到 / 全是 false（未知）时保守返回 {@link PowerDirs#ALL}，由执行后验证再收敛，不把猜测写死。</p>
 *
 * <p>位约定与 {@link SteamDemand#acceptSides} / {@link SteamSourceCandidate#outputMask} 一致：
 * 方向 = 从方块格指向相邻管道格（{@code 1 << PowerDirs 方向编号}）。</p>
 */
public final class SteamPortProbe {
    private SteamPortProbe() {}

    /** 可接蒸汽输入的（受汽）面 bitmask；未知时 6 面全可。 */
    public static int liquidInputMask(IMetaTileEntity mte) {
        return faceMask(mte, false);
    }

    /** 可输出蒸汽的面 bitmask；未知时 6 面全可。 */
    public static int liquidOutputMask(IMetaTileEntity mte) {
        return faceMask(mte, true);
    }

    private static int faceMask(IMetaTileEntity mte, boolean output) {
        if (mte == null) return PowerDirs.ALL;
        try {
            boolean[] faces = new boolean[PowerDirs.COUNT];
            if (mte instanceof MetaTileEntity) {
                MetaTileEntity base = (MetaTileEntity) mte;
                for (int d = 0; d < PowerDirs.COUNT; d++) {
                    ForgeDirection side = ForgeDirection.getOrientation(d);
                    faces[d] = output ? base.isLiquidOutput(side) : base.isLiquidInput(side);
                }
            } else {
                Method m = mte.getClass().getMethod(output ? "isLiquidOutput" : "isLiquidInput", ForgeDirection.class);
                for (int d = 0; d < PowerDirs.COUNT; d++) {
                    faces[d] = Boolean.TRUE.equals(m.invoke(mte, ForgeDirection.getOrientation(d)));
                }
            }
            return PowerPortProbe.maskOf(faces);
        } catch (Throwable ignored) {
            return PowerDirs.ALL;
        }
    }
}
