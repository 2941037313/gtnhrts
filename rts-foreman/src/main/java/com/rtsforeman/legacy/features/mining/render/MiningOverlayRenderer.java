package com.rtsforeman.legacy.features.mining.render;

import com.rtsforeman.legacy.features.mining.GtnhOreSimulator.PredictedOilField;
import com.rtsforeman.legacy.features.mining.MinedOreTracker;
import com.rtsforeman.legacy.features.mining.MiningConfig.EspStyle;
import com.rtsforeman.legacy.features.mining.MiningConfig;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.features.mining.automation.OreMiningController;
import com.rtsforeman.legacy.features.mining.math.GtnhOreSimMath.PredictedOre;
import com.rtsforeman.legacy.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.rtsforeman.legacy.world.BlockPos3;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.culling.Frustrum;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

import java.util.List;

/**
 * 兼容 Angelica 渲染器的 GTNH OreSim 3D 世界透视（ESP）叠加渲染器（直接调用 Tessellator，零显示列表）。
 *
 * <p>支持 {@code OUTLINES}（线框）、{@code BOXES}（半透明方块）与 {@code VEINS}（矿脉包围盒）三种样式，
 * 以及矿脉中心光柱、地下油气田柱状指示器和当前自动挖矿目标高亮框。
 */
public final class MiningOverlayRenderer {
    private static final int MINING_RADIUS = 4;
    private static final int MAX_BLOCK_BOXES_PER_FRAME = 2500;

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        MiningManager mgr = MiningManager.get();
        OreMiningController miner = mgr.getMiner();
        var radar = mgr.radar();
        boolean markers = radar.destination() != null || !radar.pins().isEmpty();
        boolean showOres = mgr.hasSeed() && (MiningConfig.espEnabled || miner.isActive());
        if (!showOres && !markers) return;

        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase view = mc.renderViewEntity;
        if (view == null || mc.theWorld == null) return;

        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * event.partialTicks;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * event.partialTicks;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * event.partialTicks;

        Frustrum frustum = new Frustrum();
        frustum.setPosition(camX, camY, camZ);

        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        int range = MiningConfig.espRangeBlocks;
        double rangeSq = (double) range * range;
        int chunkRadius = Math.max(2, Math.min(8, (range + 15) >> 4));
        int pcx = ((int) Math.floor(view.posX)) >> 4;
        int pcz = ((int) Math.floor(view.posZ)) >> 4;

        BlockPos3 focus = miner.getOverlayFocus();
        if (focus != null) {
            pcx = focus.x >> 4;
            pcz = focus.z >> 4;
            chunkRadius = 1;
        }
        String activeMinerVein = (miner.isActive() && miner.getActiveVein() != null)
                ? miner.getActiveVein().vein.internalName : null;

        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glPushMatrix();
        GL11.glTranslated(-camX, -camY, -camZ);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glLineWidth(MiningConfig.lineWidth);

        Tessellator t = Tessellator.instance;
        MinedOreTracker tracker = mgr.getTracker();
        EspStyle style = MiningConfig.espStyle;

        // 1. 预测矿石方块（仅 OUTLINES 和 BOXES 模式）
        // 从玩家所在区块 (pcx, pcz) 由近及远按同心环 r = 0 .. chunkRadius 遍历区块并配合视锥剔除（Frustrum culling），
        // 确保镜头正前方的可见矿石绝不会被镜头背后的 -X 区块挤占配额！
        if (markers) {
            t.startDrawing(GL11.GL_LINES);
            for (var pin : radar.pins()) {
                drawPin(t, pin, radar.markerY(pin), pin.sampled() ? 0x44DAAB : 0xFFB948);
            }
            if (radar.destination() != null) drawPin(t, radar.destination(), radar.markerY(radar.destination()), 0x45AAFF);
            t.draw();
        }

        if (showOres && MiningConfig.espEnabled) {

            // BOXES 模式下可选的半透明方块面填充
            if (style == EspStyle.BOXES) {
                t.startDrawing(GL11.GL_QUADS);
                float alpha = MiningConfig.fillAlpha;
                int fillCount = 0;
                for (int r = 0; r <= chunkRadius && fillCount < MAX_BLOCK_BOXES_PER_FRAME; r++) {
                    for (int dxRing = -r; dxRing <= r && fillCount < MAX_BLOCK_BOXES_PER_FRAME; dxRing++) {
                        for (int dzRing = -r; dzRing <= r && fillCount < MAX_BLOCK_BOXES_PER_FRAME; dzRing++) {
                            if (Math.max(Math.abs(dxRing), Math.abs(dzRing)) != r) continue;
                            int cx = pcx + dxRing;
                            int cz = pcz + dzRing;
                            List<PredictedOre> ores = mgr.getCachedChunkOres(cx, cz);
                            if (ores.isEmpty()) continue;
                            double cMinX = (cx << 4);
                            double cMinZ = (cz << 4);
                            if (!frustum.isBoxInFrustum(cMinX, 0.0D, cMinZ, cMinX + 18.0D, 256.0D, cMinZ + 18.0D)) {
                                continue;
                            }
                            for (int i = 0, n = ores.size(); i < n && fillCount < MAX_BLOCK_BOXES_PER_FRAME; i++) {
                                PredictedOre po = ores.get(i);
                                if (!shouldDrawOre(po, focus, activeMinerVein)) continue;
                                if (tracker.isResolved(dimId, po.packPos())) continue;
                                double dx = po.x + 0.5 - camX;
                                double dy = po.y + 0.5 - camY;
                                double dz = po.z + 0.5 - camZ;
                                if (dx * dx + dy * dy + dz * dz > rangeSq) continue;
                                if (!frustum.isBoxInFrustum(po.x, po.y, po.z, po.x + 1.0D, po.y + 1.0D, po.z + 1.0D)) {
                                    continue;
                                }
                                addFilledBox(t, po.x + 0.02, po.y + 0.02, po.z + 0.02,
                                        po.x + 0.98, po.y + 0.98, po.z + 0.98, po.colorRgb, alpha);
                                fillCount++;
                            }
                        }
                    }
                }
                t.draw();
            }

            // 预测矿石方块的清晰线框轮廓
            int drawn = 0;
            t.startDrawing(GL11.GL_LINES);
            for (int r = 0; style != EspStyle.VEINS && r <= chunkRadius && drawn < MAX_BLOCK_BOXES_PER_FRAME; r++) {
                for (int dxRing = -r; dxRing <= r && drawn < MAX_BLOCK_BOXES_PER_FRAME; dxRing++) {
                    for (int dzRing = -r; dzRing <= r && drawn < MAX_BLOCK_BOXES_PER_FRAME; dzRing++) {
                        if (Math.max(Math.abs(dxRing), Math.abs(dzRing)) != r) continue;
                        int cx = pcx + dxRing;
                        int cz = pcz + dzRing;
                        List<PredictedOre> ores = mgr.getCachedChunkOres(cx, cz);
                        if (ores.isEmpty()) continue;
                        double cMinX = (cx << 4);
                        double cMinZ = (cz << 4);
                        if (!frustum.isBoxInFrustum(cMinX, 0.0D, cMinZ, cMinX + 18.0D, 256.0D, cMinZ + 18.0D)) {
                            continue;
                        }
                        for (int i = 0, n = ores.size(); i < n && drawn < MAX_BLOCK_BOXES_PER_FRAME; i++) {
                            PredictedOre po = ores.get(i);
                            if (!shouldDrawOre(po, focus, activeMinerVein)) continue;
                            if (tracker.isResolved(dimId, po.packPos())) continue;
                            double dx = po.x + 0.5 - camX;
                            double dy = po.y + 0.5 - camY;
                            double dz = po.z + 0.5 - camZ;
                            if (dx * dx + dy * dy + dz * dz > rangeSq) continue;
                            if (!frustum.isBoxInFrustum(po.x, po.y, po.z, po.x + 1.0D, po.y + 1.0D, po.z + 1.0D)) {
                                continue;
                            }
                            addWireBox(t, po.x + 0.01, po.y + 0.01, po.z + 0.01,
                                    po.x + 0.99, po.y + 0.99, po.z + 0.99, po.colorRgb, 0.52F);
                            drawn++;
                        }
                    }
                }
            }

            // 2. 矿脉整体包围盒与中心信标光柱（VEINS 模式或开启 showVeinCenters 时）
            if (style == EspStyle.VEINS || (!miner.isActive() && MiningConfig.showVeinCenters)) {
                List<VeinRoll> veins = mgr.getNearbyVeinsSnapshot();
                for (int i = 0, n = veins.size(); i < n; i++) {
                    VeinRoll roll = veins.get(i);
                    if (miner.isActive() ? !roll.vein.internalName.equals(activeMinerVein)
                            : !MiningConfig.isVeinEspEnabled(roll.vein.internalName)) continue;
                    int col = roll.vein.primaryColor;
                    if (style == EspStyle.VEINS
                            && frustum.isBoxInFrustum(roll.veinWestX, roll.veinMinY - 1, roll.veinNorthZ,
                                    roll.veinEastX, roll.veinMinY + 8, roll.veinSouthZ)) {
                        addWireBox(t, roll.veinWestX, roll.veinMinY - 1, roll.veinNorthZ,
                                roll.veinEastX, roll.veinMinY + 8, roll.veinSouthZ, col, 0.58F);
                    }
                    if (!MiningConfig.showVeinCenters) continue;
                    // 位于矿脉区块精确中心 (x+8, z+8) 的垂直信标光柱
                    double bx = roll.centerBlockX() + 0.5;
                    double bz = roll.centerBlockZ() + 0.5;
                    int yLo = Math.max(2, roll.veinMinY - 1);
                    int yHi = Math.min(240, Math.max(roll.veinMinY + 12, (int) camY + 12));
                    if (frustum.isBoxInFrustum(bx - 0.6D, yLo, bz - 0.6D, bx + 0.6D, yHi, bz + 0.6D)) {
                        setColor(t, col, 0.85F);
                        t.addVertex(bx, yLo, bz);
                        t.addVertex(bx, yHi, bz);
                        addWireBox(t, bx - 0.6, roll.centerBlockY() - 0.6, bz - 0.6,
                                bx + 0.6, roll.centerBlockY() + 0.6, bz + 0.6, col, 0.95F);
                    }
                }
            }

            // 3. 地下石油/天然气储层峰值柱状标示
            if (!miner.isActive() && MiningConfig.showFluidFields) {
                List<PredictedOilField> oils = mgr.getNearbyOilFieldsSnapshot();
                double pillarMaxY = Math.min(180.0D, camY + 24.0D);
                for (int i = 0, n = oils.size(); i < n; i++) {
                    PredictedOilField f = oils.get(i);
                    double ox = f.centerBlockX() + 0.5;
                    double oz = f.centerBlockZ() + 0.5;
                    if (frustum.isBoxInFrustum(ox - 1.5D, 4.0D, oz - 1.5D, ox + 1.5D, pillarMaxY, oz + 1.5D)) {
                        addWireBox(t, ox - 1.5, 4, oz - 1.5, ox + 1.5, pillarMaxY, oz + 1.5,
                                f.colorRgb, 0.65F);
                    }
                }
            }

            t.draw();
        }

        // 4. 当前活跃自动挖矿目标高亮框（亮金色描边）
        BlockPos3 mineTarget = miner.getMiningTarget();
        if (mineTarget == null && miner.getState() == OreMiningController.State.PATHING_TO_ORE) mineTarget = focus;
        if (mineTarget != null
                && frustum.isBoxInFrustum(mineTarget.x - 0.02D, mineTarget.y - 0.02D, mineTarget.z - 0.02D,
                        mineTarget.x + 1.02D, mineTarget.y + 1.02D, mineTarget.z + 1.02D)) {
            GL11.glLineWidth(3.5F);
            t.startDrawing(GL11.GL_LINES);
            addWireBox(t, mineTarget.x - 0.02, mineTarget.y - 0.02, mineTarget.z - 0.02,
                    mineTarget.x + 1.02, mineTarget.y + 1.02, mineTarget.z + 1.02, 0xFFD840, 1.0F);
            t.draw();
        }

        GL11.glDepthMask(true);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    private static void drawPin(Tessellator t, com.rtsforeman.legacy.features.mining.ExplorationIndex.Point point, int y, int color) {
        double x = point.x() + 0.5, z = point.z() + 0.5;
        if (y >= 0) {
            addWireBox(t, x - 0.55, y - 0.05, z - 0.55, x + 0.55, y + 1.05, z + 0.55, color, 1f);
            return;
        }
        // 未知高度只标水平位置。
        addWireBox(t, x - 0.5, 2, z - 0.5, x + 0.5, 254, z + 0.5, color, 0.8f);
    }

    private static boolean shouldDrawOre(PredictedOre ore, BlockPos3 focus, String activeMinerVein) {
        if (focus == null) return MiningConfig.isVeinEspEnabled(ore.veinName);
        int dx = ore.x - focus.x, dy = ore.y - focus.y, dz = ore.z - focus.z;
        return activeMinerVein != null && activeMinerVein.equals(ore.veinName) && dx * dx + dy * dy + dz * dz <= MINING_RADIUS * MINING_RADIUS;
    }

    private static void setColor(Tessellator t, int rgb, float alpha) {
        float r = ((rgb >> 16) & 0xFF) / 255.0F;
        float g = ((rgb >> 8) & 0xFF) / 255.0F;
        float b = (rgb & 0xFF) / 255.0F;
        t.setColorRGBA_F(r, g, b, alpha);
    }

    private static void addWireBox(Tessellator t, double x0, double y0, double z0,
                                   double x1, double y1, double z1, int rgb, float alpha) {
        setColor(t, rgb, alpha);
        // 底面框
        t.addVertex(x0, y0, z0); t.addVertex(x1, y0, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y0, z1);
        t.addVertex(x1, y0, z1); t.addVertex(x0, y0, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y0, z0);
        // Top
        t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1);
        t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1);
        t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0);
        // 四条垂直棱线
        t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1);
    }

    private static void addFilledBox(Tessellator t, double x0, double y0, double z0,
                                     double x1, double y1, double z1, int rgb, float alpha) {
        setColor(t, rgb, alpha);
        // 底面（y0，外法线 -Y）
        t.addVertex(x0, y0, z0); t.addVertex(x0, y0, z1); t.addVertex(x1, y0, z1); t.addVertex(x1, y0, z0);
        // Top (y1)
        t.addVertex(x0, y1, z1); t.addVertex(x1, y1, z1); t.addVertex(x1, y1, z0); t.addVertex(x0, y1, z0);
        // 北面（z0）
        t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y0, z0);
        // 南面（z1）
        t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1); t.addVertex(x0, y0, z1);
        // 西面（x0）
        t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0); t.addVertex(x0, y0, z0);
        // 东面（x1）
        t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1); t.addVertex(x1, y0, z1);
    }
}
