package com.gtnhrts.baritone.render;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.execution.TaskManager;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

import java.util.List;

/**
 * Angelica-compatible world overlay renderer (no display lists; direct Tessellator GL_LINES).
 * Draws active Baritone path and highlighted target station box.
 */
public final class PathRenderer {
    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (!RtsConfig.renderPath) return;
        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase view = mc.renderViewEntity;
        if (view == null || mc.theWorld == null) return;

        PathResult path = BaritoneEngine.get().getCurrentPath();
        BlockPos3 highlightTarget = TaskManager.get().getHighlightedTarget();
        if (path == null && highlightTarget == null) return;

        boolean hasPathLines = false;
        List<BlockPos3> pts = null;
        int startIdx = 0;
        if (path != null && path.length() >= 2) {
            pts = path.positions;
            startIdx = Math.max(0, BaritoneEngine.get().getCurrentPathIndex());
            hasPathLines = startIdx < pts.size() - 1;
        }
        if (!hasPathLines && highlightTarget == null) return;

        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * event.partialTicks;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * event.partialTicks;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * event.partialTicks;

        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glPushMatrix();
        GL11.glTranslated(-camX, -camY, -camZ);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glLineWidth(2.5F);

        Tessellator t = Tessellator.instance;
        t.startDrawing(GL11.GL_LINES);

        if (hasPathLines) {
            t.setColorRGBA_F(0.20F, 0.90F, 1.00F, 0.85F);
            for (int i = startIdx; i < pts.size() - 1; i++) {
                BlockPos3 a = pts.get(i);
                BlockPos3 b = pts.get(i + 1);
                t.addVertex(a.x + 0.5, a.y + 0.15, a.z + 0.5);
                t.addVertex(b.x + 0.5, b.y + 0.15, b.z + 0.5);
            }
        }

        if (highlightTarget != null) {
            addBoxOutlineVertices(t, highlightTarget.x, highlightTarget.y, highlightTarget.z, 1.0F, 0.82F, 0.15F, 0.95F);
        }

        t.draw();

        GL11.glDepthMask(true);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    private static void addBoxOutlineVertices(Tessellator t, int x, int y, int z, float r, float g, float b, float a) {
        double x0 = x - 0.01, y0 = y - 0.01, z0 = z - 0.01;
        double x1 = x + 1.01, y1 = y + 1.01, z1 = z + 1.01;
        t.setColorRGBA_F(r, g, b, a);
        // Bottom loop
        t.addVertex(x0, y0, z0); t.addVertex(x1, y0, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y0, z1);
        t.addVertex(x1, y0, z1); t.addVertex(x0, y0, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y0, z0);
        // Top loop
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
}
