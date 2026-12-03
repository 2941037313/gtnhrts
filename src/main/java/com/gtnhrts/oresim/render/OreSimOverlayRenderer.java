package com.gtnhrts.oresim.render;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.oresim.GtnhOreSimulator.PredictedOilField;
import com.gtnhrts.oresim.MinedOreTracker;
import com.gtnhrts.oresim.OreSimConfig;
import com.gtnhrts.oresim.OreSimConfig.EspStyle;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.miner.BaritoneOreMiner;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

import java.util.List;

/**
 * Angelica-compatible 3D world ESP overlay for GTNH OreSim (direct Tessellator, zero display lists).
 *
 * <p>Supports {@code OUTLINES}, {@code BOXES}, and {@code VEINS} styles, vein center beacons,
 * Underground Oil/Gas field pillars, and active Baritone mining target highlight.
 */
public final class OreSimOverlayRenderer {
    private static final int MAX_BLOCK_BOXES_PER_FRAME = 2500;

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        OreSimManager mgr = OreSimManager.get();
        BaritoneOreMiner miner = mgr.getMiner();
        if (!OreSimConfig.espEnabled && !miner.isActive()) return;
        if (!mgr.hasSeed()) return;

        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase view = mc.renderViewEntity;
        if (view == null || mc.theWorld == null) return;

        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * event.partialTicks;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * event.partialTicks;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * event.partialTicks;

        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        int range = OreSimConfig.espRangeBlocks;
        double rangeSq = (double) range * range;
        int chunkRadius = Math.max(2, Math.min(8, (range + 15) >> 4));
        int pcx = ((int) Math.floor(view.posX)) >> 4;
        int pcz = ((int) Math.floor(view.posZ)) >> 4;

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
        GL11.glLineWidth(OreSimConfig.lineWidth);

        Tessellator t = Tessellator.instance;
        MinedOreTracker tracker = mgr.getTracker();
        EspStyle style = OreSimConfig.espStyle;

        // 1. Predicted Ore Blocks (OUTLINES or BOXES, or close-range ores in VEINS mode)
        if (OreSimConfig.espEnabled) {
            int drawn = 0;
            double blockLimitSq = (style == EspStyle.VEINS) ? Math.min(rangeSq, 36.0 * 36.0) : rangeSq;

            // Optional translucent box fills for BOXES mode
            if (style == EspStyle.BOXES) {
                t.startDrawing(GL11.GL_QUADS);
                float alpha = OreSimConfig.fillAlpha;
                int fillCount = 0;
                for (int cx = pcx - chunkRadius; cx <= pcx + chunkRadius && fillCount < MAX_BLOCK_BOXES_PER_FRAME; cx++) {
                    for (int cz = pcz - chunkRadius; cz <= pcz + chunkRadius && fillCount < MAX_BLOCK_BOXES_PER_FRAME; cz++) {
                        List<PredictedOre> ores = mgr.getCachedChunkOres(cx, cz);
                        for (int i = 0, n = ores.size(); i < n && fillCount < MAX_BLOCK_BOXES_PER_FRAME; i++) {
                            PredictedOre po = ores.get(i);
                            if (!shouldHighlightVein(po.veinName, activeMinerVein)) continue;
                            if (tracker.isResolved(dimId, po.packPos())) continue;
                            double dx = po.x + 0.5 - camX;
                            double dy = po.y + 0.5 - camY;
                            double dz = po.z + 0.5 - camZ;
                            if (dx * dx + dy * dy + dz * dz > blockLimitSq) continue;
                            addFilledBox(t, po.x + 0.02, po.y + 0.02, po.z + 0.02,
                                    po.x + 0.98, po.y + 0.98, po.z + 0.98, po.colorRgb, alpha);
                            fillCount++;
                        }
                    }
                }
                t.draw();
            }

            // Crisp wireframe outlines for predicted blocks
            t.startDrawing(GL11.GL_LINES);
            for (int cx = pcx - chunkRadius; cx <= pcx + chunkRadius && drawn < MAX_BLOCK_BOXES_PER_FRAME; cx++) {
                for (int cz = pcz - chunkRadius; cz <= pcz + chunkRadius && drawn < MAX_BLOCK_BOXES_PER_FRAME; cz++) {
                    List<PredictedOre> ores = mgr.getCachedChunkOres(cx, cz);
                    for (int i = 0, n = ores.size(); i < n && drawn < MAX_BLOCK_BOXES_PER_FRAME; i++) {
                        PredictedOre po = ores.get(i);
                        if (!shouldHighlightVein(po.veinName, activeMinerVein)) continue;
                        if (tracker.isResolved(dimId, po.packPos())) continue;
                        double dx = po.x + 0.5 - camX;
                        double dy = po.y + 0.5 - camY;
                        double dz = po.z + 0.5 - camZ;
                        if (dx * dx + dy * dy + dz * dz > blockLimitSq) continue;
                        addWireBox(t, po.x + 0.01, po.y + 0.01, po.z + 0.01,
                                po.x + 0.99, po.y + 0.99, po.z + 0.99, po.colorRgb, 0.85F);
                        drawn++;
                    }
                }
            }

            // 2. Vein Bounding Boxes & Center Beacons (VEINS mode or showVeinCenters)
            if (style == EspStyle.VEINS || OreSimConfig.showVeinCenters) {
                List<VeinRoll> veins = mgr.getNearbyVeinsSnapshot();
                for (int i = 0, n = veins.size(); i < n; i++) {
                    VeinRoll roll = veins.get(i);
                    if (!shouldHighlightVein(roll.vein.internalName, activeMinerVein)) continue;
                    int col = roll.vein.primaryColor;
                    if (style == EspStyle.VEINS) {
                        addWireBox(t, roll.veinWestX, roll.veinMinY - 1, roll.veinNorthZ,
                                roll.veinEastX, roll.veinMinY + 8, roll.veinSouthZ, col, 0.72F);
                    }
                    // Vertical beacon column at exact ore-chunk center (x+8, z+8)
                    double bx = roll.centerBlockX() + 0.5;
                    double bz = roll.centerBlockZ() + 0.5;
                    int yLo = Math.max(2, roll.veinMinY - 1);
                    int yHi = Math.min(240, Math.max(roll.veinMinY + 12, (int) camY + 12));
                    setColor(t, col, 0.85F);
                    t.addVertex(bx, yLo, bz);
                    t.addVertex(bx, yHi, bz);
                    addWireBox(t, bx - 0.6, roll.centerBlockY() - 0.6, bz - 0.6,
                            bx + 0.6, roll.centerBlockY() + 0.6, bz + 0.6, col, 0.95F);
                }
            }

            // 3. Underground Oil/Gas Field Pillars
            if (OreSimConfig.showFluidFields) {
                List<PredictedOilField> oils = mgr.getNearbyOilFieldsSnapshot();
                for (int i = 0, n = oils.size(); i < n; i++) {
                    PredictedOilField f = oils.get(i);
                    double ox = f.centerBlockX() + 0.5;
                    double oz = f.centerBlockZ() + 0.5;
                    addWireBox(t, ox - 1.5, 4, oz - 1.5, ox + 1.5, Math.min(180, camY + 24), oz + 1.5,
                            f.colorRgb, 0.65F);
                }
            }

            t.draw();
        }

        // 4. Active Baritone Mining Target Highlight (bright gold outline)
        BlockPos3 mineTarget = miner.getMiningTarget();
        if (mineTarget != null) {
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

    private static boolean shouldHighlightVein(String veinInternalName, String activeMinerVein) {
        if (activeMinerVein != null && activeMinerVein.equals(veinInternalName)) {
            return true;
        }
        return OreSimConfig.isVeinEspEnabled(veinInternalName);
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
        // Bottom
        t.addVertex(x0, y0, z0); t.addVertex(x1, y0, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y0, z1);
        t.addVertex(x1, y0, z1); t.addVertex(x0, y0, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y0, z0);
        // Top
        t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1);
        t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1);
        t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0);
        // Verticals
        t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1);
    }

    private static void addFilledBox(Tessellator t, double x0, double y0, double z0,
                                     double x1, double y1, double z1, int rgb, float alpha) {
        setColor(t, rgb, alpha);
        // Bottom (y0, outward normal -Y)
        t.addVertex(x0, y0, z0); t.addVertex(x0, y0, z1); t.addVertex(x1, y0, z1); t.addVertex(x1, y0, z0);
        // Top (y1)
        t.addVertex(x0, y1, z1); t.addVertex(x1, y1, z1); t.addVertex(x1, y1, z0); t.addVertex(x0, y1, z0);
        // North (z0)
        t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y0, z0);
        // South (z1)
        t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1); t.addVertex(x0, y0, z1);
        // West (x0)
        t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0); t.addVertex(x0, y0, z0);
        // East (x1)
        t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1); t.addVertex(x1, y0, z1);
    }
}
