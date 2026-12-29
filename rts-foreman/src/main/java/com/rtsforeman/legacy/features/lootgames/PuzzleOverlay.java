package com.rtsforeman.legacy.features.lootgames;

import com.rtsforeman.legacy.features.lootgames.PuzzleController.Hints;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

/** 只绘制客户端最近一次计算出的提示，不在渲染线程重新求解。 */
public final class PuzzleOverlay {
    @SubscribeEvent
    public void render(RenderWorldLastEvent event) {
        var mc = Minecraft.getMinecraft();
        var camera = mc.renderViewEntity;
        Hints grid = PuzzleController.get().hints(mc.theWorld);
        if (grid == null || camera == null || mc.theWorld == null || mc.gameSettings.hideGUI) return;
        var o = grid.origin();
        float t = event.partialTicks;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_CURRENT_BIT | GL11.GL_TEXTURE_BIT);
        GL11.glPushMatrix();
        try {
            GL11.glTranslated(o.x - camera.lastTickPosX - (camera.posX - camera.lastTickPosX) * t,
                    o.y + 1.025 - camera.lastTickPosY - (camera.posY - camera.lastTickPosY) * t,
                    o.z - camera.lastTickPosZ - (camera.posZ - camera.lastTickPosZ) * t);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            var mesh = Tessellator.instance;
            mesh.startDrawingQuads();
            boolean digits = false;
            for (int i = 0; i < grid.cells().length; i++) {
                int value = grid.cells()[i];
                if (value == 0) continue;
                digits |= value > 0;
                int x = i % grid.size(), z = i / grid.size();
                int color = switch (value) {
                    case Hints.LIGHT -> 0xFFC13A;
                    case Hints.MINE -> 0xF1404B;
                    default -> 0x33D594;
                };
                mesh.setColorRGBA_I(color, value == Hints.LIGHT ? 170 : 100);
                mesh.addVertex(x + .07, 0, z + .07);
                mesh.addVertex(x + .07, 0, z + .93);
                mesh.addVertex(x + .93, 0, z + .93);
                mesh.addVertex(x + .93, 0, z + .07);
            }
            mesh.draw();
            if (!digits) return;
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glRotatef(90, 1, 0, 0);
            for (int i = 0; i < grid.cells().length; i++) {
                if (grid.cells()[i] <= 0) continue;
                GL11.glPushMatrix();
                try {
                    GL11.glTranslated(i % grid.size() + .72, i / grid.size() + .29, -.005);
                    GL11.glScaled(.045, .045, .045);
                    mc.fontRenderer.drawStringWithShadow(Integer.toString(grid.cells()[i]), -3, -4, 0xFFFFFFFF);
                } finally {
                    GL11.glPopMatrix();
                }
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }
}
