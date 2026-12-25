package com.gtnhrts.navigation.render;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.pathing.PathResult;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.world.BlockPos3;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

/** 在世界中绘制执行器的剩余路线和目标工作站。 */
public final class PathRenderer {
    private PathResult renderedPath;
    private GuideRibbon ribbon;

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase view = mc.renderViewEntity;
        EntityLivingBase player = mc.thePlayer;
        if (view == null || player == null || mc.theWorld == null) {
            renderedPath = null;
            ribbon = null;
            return;
        }

        NavigationEngine engine = NavigationEngine.get();
        PathResult path = RtsConfig.renderPath ? engine.getCurrentPath() : null;
        if (path != renderedPath) {
            renderedPath = path;
            ribbon = path != null && path.length() >= 2 ? new GuideRibbon(path) : null;
        }
        int step = engine.getCurrentPathIndex();
        boolean drawRoute = ribbon != null && step < path.length() - 1;
        TaskManager tasks = TaskManager.get();
        BlockPos3 target = RtsConfig.renderPath ? tasks.getHighlightedTarget() : tasks.inspectionHighlight(false);
        if (!drawRoute && target == null) return;

        double partial = event.partialTicks;
        double camX = view.lastTickPosX + (view.posX - view.lastTickPosX) * partial;
        double camY = view.lastTickPosY + (view.posY - view.lastTickPosY) * partial;
        double camZ = view.lastTickPosZ + (view.posZ - view.lastTickPosZ) * partial;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT
                | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        GL11.glPushMatrix();
        try {
            GL11.glTranslated(-camX, -camY, -camZ);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);

            Tessellator t = Tessellator.instance;
            if (drawRoute) {
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                // RTS 俯视时相机可以离开玩家，路线仍从实际走路的玩家脚边开始。
                double px = player.lastTickPosX + (player.posX - player.lastTickPosX) * partial;
                double py = player.boundingBox.minY + (player.lastTickPosY - player.posY) * (1 - partial);
                double pz = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * partial;
                ribbon.draw(t, step, px, py, pz, player.ticksExisted + partial);
            }
            if (target != null) {
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glLineWidth(2.5F);
                t.startDrawing(GL11.GL_LINES);
                addBoxOutlineVertices(t, target.x, target.y, target.z, 1.0F, 0.82F, 0.15F, 0.95F);
                BlockPos3 other = tasks.inspectionHighlight(true);
                if (other != null) addBoxOutlineVertices(t, other.x, other.y, other.z, 1.0F, 0.82F, 0.15F, 0.95F);
                t.draw();
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    private static void addBoxOutlineVertices(Tessellator t, int x, int y, int z, float r, float g, float b, float a) {
        double x0 = x - 0.01, y0 = y - 0.01, z0 = z - 0.01;
        double x1 = x + 1.01, y1 = y + 1.01, z1 = z + 1.01;
        t.setColorRGBA_F(r, g, b, a);
        // 底部矩形环
        t.addVertex(x0, y0, z0); t.addVertex(x1, y0, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y0, z1);
        t.addVertex(x1, y0, z1); t.addVertex(x0, y0, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y0, z0);
        // 顶部矩形环
        t.addVertex(x0, y1, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y1, z0); t.addVertex(x1, y1, z1);
        t.addVertex(x1, y1, z1); t.addVertex(x0, y1, z1);
        t.addVertex(x0, y1, z1); t.addVertex(x0, y1, z0);
        // 四条垂直立柱边
        t.addVertex(x0, y0, z0); t.addVertex(x0, y1, z0);
        t.addVertex(x1, y0, z0); t.addVertex(x1, y1, z0);
        t.addVertex(x1, y0, z1); t.addVertex(x1, y1, z1);
        t.addVertex(x0, y0, z1); t.addVertex(x0, y1, z1);
    }
}
