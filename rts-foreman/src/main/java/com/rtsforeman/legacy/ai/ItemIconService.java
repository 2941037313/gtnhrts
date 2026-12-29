package com.rtsforeman.legacy.ai;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 外部页面用的物品图标：把 ItemStack 用 1.7.10 的 RenderItem 画到 32×32 离线帧缓冲，读出像素，编成
 * PNG data URL。结果按物品 key 缓存（LRU 2000）。
 *
 * <p>必须在 Minecraft 客户端线程上调用（AI 工具执行本来就在客户端线程）。</p>
 */
final class ItemIconService {
    static final int SIZE = 64;
    private static final int MAX_CACHE = 2000;
    private static final LinkedHashMap<String, String> CACHE = new LinkedHashMap<String, String>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CACHE;
        }
    };

    private ItemIconService() {}

    /** 取（并缓存）此物品的图标 data URL；失败返回 null。 */
    static String dataUrl(Minecraft mc, ItemStack stack) {
        if (mc == null || stack == null || stack.getItem() == null) return null;
        ItemKey key = ItemKeyAdapter.fromRecipeOrNeiStack(stack);
        if (key == null) return null;
        String k = "s64:" + key.canonicalKey();
        synchronized (CACHE) {
            String cached = CACHE.get(k);
            if (cached != null) return cached;
        }
        String url = render(mc, stack);
        if (url != null) {
            synchronized (CACHE) {
                CACHE.put(k, url);
            }
        }
        return url;
    }

    private static String render(Minecraft mc, ItemStack stack) {
        if (!OpenGlHelper.isFramebufferEnabled()) return null;
        Framebuffer fb = null;
        boolean pushed = false;
        try {
            fb = new Framebuffer(SIZE, SIZE, true);
            fb.setFramebufferFilter(GL11.GL_NEAREST);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            pushed = true;
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();

            fb.bindFramebuffer(true);
            GL11.glViewport(0, 0, SIZE, SIZE);
            GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            GL11.glOrtho(0.0D, SIZE, SIZE, 0.0D, 1000.0D, 3000.0D);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glTranslatef(0.0F, 0.0F, -2000.0F);
            // 64×64 缓冲：把 1.7.10 RenderItem 的 16 逻辑像素放大 2 倍画 → 32px 图标内容，清晰度翻倍。
            GL11.glScalef(2.0F, 2.0F, 1.0F);

            RenderItem ri = new RenderItem();
            ri.zLevel = 100.0F;
            ri.renderItemAndEffectIntoGUI(mc.fontRenderer, mc.getTextureManager(), stack, 8, 8);
            ri.zLevel = 0.0F;

            ByteBuffer buf = ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder());
            GL11.glReadPixels(0, 0, SIZE, SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            buf.rewind();
            BufferedImage img = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    int i = ((SIZE - 1 - y) * SIZE + x) * 4;
                    int r = buf.get(i) & 0xff;
                    int g = buf.get(i + 1) & 0xff;
                    int b = buf.get(i + 2) & 0xff;
                    int a = buf.get(i + 3) & 0xff;
                    img.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(bos.toByteArray());
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
            } catch (Throwable ignored) {
            }
            if (pushed) {
                try {
                    GL11.glPopAttrib();
                } catch (Throwable ignored) {
                }
            }
            try {
                if (fb != null) {
                    fb.unbindFramebuffer();
                    fb.deleteFramebuffer();
                }
            } catch (Throwable ignored) {
            }
            try {
                mc.getFramebuffer().bindFramebuffer(true);
                GL11.glViewport(0, 0, mc.displayWidth, mc.displayHeight);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
            } catch (Throwable ignored) {
            }
        }
    }
}
