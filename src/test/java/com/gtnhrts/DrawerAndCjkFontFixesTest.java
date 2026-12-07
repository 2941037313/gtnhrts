package com.gtnhrts;

import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.world.StorageCacheStore;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 针对以下功能的回归测试：
 * <ul>
 *   <li>全系列储物抽屉变体（{@code 1x1}、{@code 1x2}、{@code 2x2}、半深 {@code 小型抽屉} 以及 3 槽 {@code 压缩抽屉}）
 *       在全部朝向/旋转状态下的点击坐标计算与四象限槽位解析</li>
 *   <li>{@link StorageCacheStore} 中非 ASCII 中文存档目录名的缓存键唯一性</li>
 *   <li>{@link RtsTrueTypeFont} 的本地化中日韩字体族自动遴选与内置 {@code unicode_page_XX.png} 防豆腐块兜底渲染</li>
 * </ul>
 */
class DrawerAndCjkFontFixesTest {

    @Test
    void chineseSaveNamesNeverCollideInStorageCacheStore() {
        String keyTestStart = StorageCacheStore.sanitizeWorldKeyComponent("测试开始");
        String keyNewWorld = StorageCacheStore.sanitizeWorldKeyComponent("新的世界");
        String keyOne = StorageCacheStore.sanitizeWorldKeyComponent("世界1");
        String keyTwo = StorageCacheStore.sanitizeWorldKeyComponent("世界2");

        assertNotEquals(keyTestStart, keyNewWorld,
                "Distinct Chinese world folders ('测试开始' vs '新的世界') must never collide on ____");
        assertNotEquals(keyOne, keyTwo);
        assertEquals(keyNewWorld, StorageCacheStore.sanitizeWorldKeyComponent("新的世界"),
                "Sanitized key must be deterministic across sessions");

        // 二次调用（如 cacheFile("sp_" + sanitized)）必须保持幂等，因为首次输出已是纯 ASCII
        String spKey = "sp_" + keyNewWorld;
        assertEquals(spKey, StorageCacheStore.sanitizeWorldKeyComponent(spKey),
                "Already-sanitized worldKey must remain unchanged on second sanitize pass");

        // 纯 ASCII 存档目录名保持原样不变，保证 100% 向后兼容
        assertEquals("GTNH-RTS-Video-Demo",
                StorageCacheStore.sanitizeWorldKeyComponent("GTNH-RTS-Video-Demo"));
    }

    @Test
    void allDrawerQuadrantsAndHalfDepthResolveAcrossEveryFacingAndRotation() {
        for (boolean halfDepth : new boolean[] { false, true }) {
            for (int side = 0; side <= 5; side++) {
                for (int rot = 0; rot <= 3; rot++) {
                    // 1x1 单格抽屉（0 号槽位）
                    assertResolvesStandardSlot(1, side, rot, halfDepth, 0);

                    // 1x2 & 小型 1x2 drawer (slots 0..1)
                    for (int slot = 0; slot < 2; slot++) {
                        float[] hit = assertResolvesStandardSlot(2, side, rot, halfDepth, slot);
                        assertHalfDepthPlane(side, halfDepth, hit);
                    }

                    // 2x2 & 小型 2x2 drawer (all 4 quadrants: slots 0..3)
                    for (int slot = 0; slot < 4; slot++) {
                        float[] hit = assertResolvesStandardSlot(4, side, rot, halfDepth, slot);
                        assertHalfDepthPlane(side, halfDepth, hit);
                        // 验证四象限点击点严格落在槽位内部（绝不压在 0.5 十字分隔线边界上！）
                        float u = faceLocalU(side, rot, hit[0], hit[1], hit[2]);
                        float v = faceLocalV(side, rot, hit[0], hit[1], hit[2]);
                        assertTrue(Math.abs(u - 0.5f) > 0.1f && Math.abs(v - 0.5f) > 0.1f,
                                "4-slot hit should target quadrant interior rather than center seam: u=" + u + " v=" + v);
                    }

                    // 3 槽压缩抽屉（槽位 0=上方，1=左下，2=右下）
                    for (int slot = 0; slot < 3; slot++) {
                        float[] hit = assertResolvesCompactingSlot(side, rot, halfDepth, slot);
                        assertHalfDepthPlane(side, halfDepth, hit);
                    }
                }
            }
        }
    }

    @Test
    void localizedChineseFontFamilySelectedOverLatinSegoeUi() {
        Set<String> localizedWindowsFonts = new HashSet<>(Arrays.asList(
                "Arial", "Segoe UI", "Segoe UI Symbol", "Consolas", "微软雅黑", "黑体", "宋体"
        ));
        String chosen = RtsTrueTypeFont.selectBestCjkFamily(
                localizedWindowsFonts,
                fam -> "微软雅黑".equals(fam) || "黑体".equals(fam) || "宋体".equals(fam));
        assertEquals("微软雅黑", chosen,
                "Localized '微软雅黑' must be chosen instead of Latin-only 'Segoe UI'");

        // 不在预设列表中的 Linux 自定义中文字体仍可通过第 3 层全盘扫描自动发现
        Set<String> customLinuxFonts = new HashSet<>(Arrays.asList(
                "DejaVu Sans", "Liberation Mono", "LXGW WenKai Screen"
        ));
        String linuxChosen = RtsTrueTypeFont.selectBestCjkFamily(
                customLinuxFonts,
                "LXGW WenKai Screen"::equals);
        assertEquals("LXGW WenKai Screen", linuxChosen);
    }

    @Test
    void unicodePageBitmapFallbackRendersChineseWithoutTofuWhenFontLacksCjk() {
        char[] sampleChars = { '中', '文', '退', '出', '储', '物', '抽', '屉' };
        BufferedImage canvas = new BufferedImage(256, 64, BufferedImage.TYPE_INT_ARGB);
        int x = 4;
        for (char ch : sampleChars) {
            int adv = RtsTrueTypeFont.measureUnicodeBitmapAdvancePx(24, ch);
            assertTrue(adv >= 12, "Unicode bitmap advance must be positive for '" + ch + "', got " + adv);
            boolean drawn = RtsTrueTypeFont.renderUnicodeBitmapGlyph(canvas, x, 4, 32, 24, Font.PLAIN, ch);
            assertTrue(drawn, "Built-in unicode_page_XX.png fallback must draw visible pixels for '" + ch + "'");
            x += adv + 4;
        }

        // 同时验证粗体合成以及 RtsTrueTypeFont 对完整中文 UI 标签的常规/粗体宽度测量
        BufferedImage boldCanvas = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        assertTrue(RtsTrueTypeFont.renderUnicodeBitmapGlyph(boldCanvas, 4, 4, 32, 24, Font.BOLD, '基'));

        RtsTrueTypeFont reg = RtsTrueTypeFont.regular(13.0f);
        assertTrue(reg.width("储物抽屉 (2x2) · 小型橡木抽屉") > 60.0f);
        assertTrue(RtsTrueTypeFont.countOpaqueAtlasPixelsForTest(reg, '中') > 15,
                "Glyph '中' must rasterize visible opaque pixels into the font atlas");
    }

    private static void assertHalfDepthPlane(int side, boolean halfDepth, float[] hit) {
        if (!halfDepth) return;
        switch (side) {
            case 0:
            case 1:
                assertEquals(0.5f, hit[1], 1e-4f);
                break;
            case 2:
            case 3:
                assertEquals(0.5f, hit[2], 1e-4f);
                break;
            case 4:
            case 5:
                assertEquals(0.5f, hit[0], 1e-4f);
                break;
            default:
                break;
        }
    }

    private static float[] assertResolvesStandardSlot(int drawerCount, int side, int rot,
                                                      boolean halfDepth, int targetSlot) {
        for (float[] uv : StorageDrawerBridge.HitCoordMath.candidateUvsForDrawerCount(drawerCount)) {
            float[] hit = StorageDrawerBridge.HitCoordMath.facePoint(side, uv[0], uv[1], halfDepth);
            if (simulateBlockDrawersGetSlot(drawerCount, side, rot, hit[0], hit[1], hit[2]) == targetSlot) {
                return hit;
            }
        }
        fail("Failed to resolve standard drawer slot " + targetSlot + " for count=" + drawerCount
                + " side=" + side + " rot=" + rot + " halfDepth=" + halfDepth);
        return new float[3];
    }

    private static float[] assertResolvesCompactingSlot(int side, int rot, boolean halfDepth, int targetSlot) {
        for (float[] uv : StorageDrawerBridge.HitCoordMath.candidateUvsForDrawerCount(3)) {
            float[] hit = StorageDrawerBridge.HitCoordMath.facePoint(side, uv[0], uv[1], halfDepth);
            if (simulateCompDrawersGetSlot(side, rot, hit[0], hit[1], hit[2]) == targetSlot) {
                return hit;
            }
        }
        fail("Failed to resolve compacting drawer slot " + targetSlot
                + " side=" + side + " rot=" + rot + " halfDepth=" + halfDepth);
        return new float[3];
    }

    // 镜像复刻 StorageDrawers 2.2.31-GTNH 的 BlockDrawers.getDrawerSlot(side, rot, hitX, hitY, hitZ) 槽位判定逻辑
    private static int simulateBlockDrawersGetSlot(int drawerCount, int side, int rot,
                                                   float hitX, float hitY, float hitZ) {
        if (drawerCount == 1) return 0;
        float u = faceLocalU(side, rot, hitX, hitY, hitZ);
        float v = faceLocalV(side, rot, hitX, hitY, hitZ);
        boolean top = v > 0.5f;
        if (drawerCount == 2) {
            return top ? 0 : 1;
        }
        boolean left = u < 0.5f;
        if (left) {
            return top ? 0 : 2;
        }
        return top ? 1 : 3;
    }

    // 镜像复刻 StorageDrawers 2.2.31-GTNH 的 BlockCompDrawers.getDrawerSlot(side, rot, hitX, hitY, hitZ) 槽位判定逻辑
    private static int simulateCompDrawersGetSlot(int side, int rot, float hitX, float hitY, float hitZ) {
        float u = faceLocalU(side, rot, hitX, hitY, hitZ);
        float v = faceLocalV(side, rot, hitX, hitY, hitZ);
        if (v > 0.5f) return 0;
        return u < 0.5f ? 1 : 2;
    }

    private static float faceLocalU(int side, int rot, float hitX, float hitY, float hitZ) {
        switch (side) {
            case 0:
            case 1: {
                float u = hitX;
                float v = (side == 0) ? (1.0f - hitZ) : hitZ;
                switch (rot & 3) {
                    case 1: return 1.0f - v;
                    case 2: return 1.0f - u;
                    case 3: return v;
                    default: return u;
                }
            }
            case 2: return 1.0f - hitX;
            case 3: return hitX;
            case 4: return hitZ;
            case 5: return 1.0f - hitZ;
            default: return 0.5f;
        }
    }

    private static float faceLocalV(int side, int rot, float hitX, float hitY, float hitZ) {
        if (side >= 2) return hitY;
        float u = hitX;
        float v = (side == 0) ? (1.0f - hitZ) : hitZ;
        switch (rot & 3) {
            case 1: return u;
            case 2: return 1.0f - v;
            case 3: return 1.0f - u;
            default: return v;
        }
    }
}
