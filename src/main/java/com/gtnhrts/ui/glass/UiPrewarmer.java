package com.gtnhrts.ui.glass;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Background CPU pre-warmer &amp; render-thread time-sliced GPU uploader for GTNH-RTS UI assets.
 *
 * <p>Eliminates first-open UI stutter across OpenGL and Angelica Vulkan ({@code SDL_GPU}):
 * <ol>
 *   <li><b>Background daemon thread (100% pure CPU / Java2D, ZERO OpenGL calls)</b>:
 *       resolves OS font families once, rasterizes all 31 {@link RtsIcons}, rasterizes common
 *       {@link LiquidGlassRenderer} 9-slice fill/stroke/3-pass Gaussian shadow patches, and
 *       pre-rasterizes high-frequency ASCII + Chinese UI glyphs (collected from {@code zh_CN.lang}
 *       and core console/builder/island UI labels) into CPU {@code BufferedImage} atlas pages.</li>
 *   <li><b>Main render thread ({@code <= 1.5ms/frame} budget during HUD frames)</b>:
 *       quietly drains pre-rasterized icons, patches, and font atlas dirty regions to the GPU
 *       via zero-churn {@code glTexSubImage2D} before the player ever opens the console or 3D Builder.</li>
 * </ol></p>
 */
public final class UiPrewarmer {

    private static final Logger LOG = LogManager.getLogger("gtnhrts");
    private static final long DEFAULT_GPU_BUDGET_NANOS = 1_500_000L; // 1.5 ms max per HUD frame

    private static final AtomicBoolean CPU_STARTED = new AtomicBoolean(false);
    private static volatile boolean cpuDone = false;
    private static volatile boolean gpuDone = false;

    // Render-thread-only GPU prewarm counters
    private static long lastGpuTickNs = 0L;
    private static int gpuFrames = 0;
    private static long gpuTotalUploadNanos = 0L;
    private static int gpuTotalUploads = 0;

    // Curated high-frequency UI vocabulary covering Console (Routes 1-10), Builder3D, Settings, NEI Skin, Dynamic Island
    private static final String CORE_UI_VOCABULARY =
            "基地总览与工作流指挥官合成库存队列蓝图库站点箱子名单产线管理农业养蜂神秘时代矿脉油田雷达匠魂定制工坊世界导航交互"
                    + "外观渲染模组运行配置灵动岛浅色深色纯客户端原生超采样图集矢量图标主题模式双侧停靠栏兼容书签栏物品栏底部搜索框"
                    + "核心指挥特色自动化任务列表暂无待产就绪待规划管理接口在线离线一键全停建造空间工作台扫描站点恢复中断断点续做可用"
                    + "立即续做并行生产中台运行项排队空闲左键点击拖入右侧加入生产树四通道实时准星幽灵投影自建开停安全拆除防种子挖矿"
                    + "待机农田求解工具采集清点缺料投射模式黑白混合直连本地设施分布子系统快捷控制可读仓储容器格雷单机多方块控制器已启用"
                    + "自定义透视格内锁定处关闭自动开关窗口点击节流间隔最低保留耐久等待超时三态已联动检测到独立运行胶囊样式经典紧凑液态"
                    + "玻璃回弹音乐轮播显示延迟时钟发送测试通知推送成功悬停收藏选择配方背包高亮选材关联存储产线设计清空重试失败旋转收集"
                    + "区域形状平面方块墙面直线圆柱圆环空心实心选区已就绪按确认放置取消隐藏遮蔽裁剪恢复全部可见单格入队同类连锁立即单拆"
                    + "拆准星扳手面北东南西上下连接准星方块被动保护箱子加名单寻路右键执行热键建筑朝向无线直拉急停返回主界面"
                    + "自然语言对话测试连通性模型预设留空密钥名称保存手动执行选中启动重扫整理存仓钉选缺失提取巡箱建索引目录尺寸明细"
                    + "全部来源等级基础进阶高阶矿产亲本链农田区脚下坐标建蜂箱育种范围策略诊断允许禁止长方体屏蔽区影子监控外包代理新建"
                    + "暂停启用杂交防草提属性研究台连线笔记预测地下流体反推单人存档配置结构群系刷怪地牢观测信息熵后台区块求解提升重置"
                    + "手动录入偏移有效越界风格光柱挖掘近战远程弹药盾牌部件槽位适用材质屏蔽默认速度攻击力柄倍率锻造台装配台估算耐久"
                    + "划定框选批量滚轮调高度底面顶面角点重划去页选择生产数量快捷芯片立即精确双向实时同步空槽位"
                    + "·…×—–→←›‹✦✓✕◆└▶☀☾°≤≥•「」【】（）()[]{}<>:：,，.。/\\|-_+*#@!！?？%0123456789";

    private static final String TITLE_UI_VOCABULARY =
            "GTNH-RTS基地总览与工作流AI指挥官自动合成库存检索生产队列蓝图库Planner站点箱子读取名单产线管理虚拟影子监控"
                    + "特色自动化CropsNH杂交林业养蜂神秘时代4矿脉油田雷达OreSim种子反推匠魂定制工坊TinkersConstruct世界导航"
                    + "投影建造安全1×1拆除外观运行灵动岛设置RtsUiApiStorageUiApiAiUiApi0123456789·()—…";

    private UiPrewarmer() {}

    /** Starts the low-priority CPU pre-warmer daemon thread at most once per client session. */
    public static void startBackgroundPrewarm() {
        if (!CPU_STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runCpuPrewarm();
            }
        }, "GTNH-RTS-UI-Prewarm");
        worker.setDaemon(true);
        worker.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
        worker.start();
    }

    /** True once both background CPU rasterization and render-thread GPU upload draining have completed. */
    public static boolean isGpuPrewarmComplete() {
        return gpuDone;
    }

    public static boolean isCpuPrewarmComplete() {
        return cpuDone;
    }

    /**
     * Render-thread only: drains pre-rasterized icons, 9-slice patches, and font atlas dirty regions to GPU
     * within {@code maxBudgetNanos} (default 1.5ms/frame) so opening any UI hits 100% warm GPU textures.
     */
    public static void tickGpuUploadBudgeted(long maxBudgetNanos) {
        if (gpuDone) return;
        if (!CPU_STARTED.get()) {
            startBackgroundPrewarm();
            return;
        }
        long start = System.nanoTime();
        // Run at most 1 GPU upload slice per frame (~8ms spacing) even if both Forge & Angelica HUD hooks fire
        if (lastGpuTickNs != 0L && (start - lastGpuTickNs) < 8_000_000L) {
            return;
        }
        lastGpuTickNs = start;
        long budget = maxBudgetNanos > 0L ? maxBudgetNanos : DEFAULT_GPU_BUDGET_NANOS;
        long deadline = start + budget;

        int uploaded = 0;
        if (RtsIcons.hasPendingGpuUploads()) {
            uploaded += RtsIcons.uploadPendingBudgeted(deadline);
        }
        if ((uploaded == 0 || System.nanoTime() < deadline) && LiquidGlassRenderer.hasPendingPatchUploads()) {
            uploaded += LiquidGlassRenderer.uploadPendingPatchesBudgeted(deadline);
        }
        if ((uploaded == 0 || System.nanoTime() < deadline) && RtsTrueTypeFont.hasPendingGpuUploads()) {
            uploaded += RtsTrueTypeFont.uploadPendingBudgeted(deadline);
        }

        if (uploaded > 0) {
            gpuFrames++;
            gpuTotalUploads += uploaded;
            gpuTotalUploadNanos += (System.nanoTime() - start);
        }

        if (cpuDone
                && !RtsIcons.hasPendingGpuUploads()
                && !LiquidGlassRenderer.hasPendingPatchUploads()
                && !RtsTrueTypeFont.hasPendingGpuUploads()) {
            gpuDone = true;
            LOG.info(String.format(Locale.ROOT,
                    "[GTNH-RTS][Perf] uiPrewarm gpuDone frames=%d uploads=%d totalUploadMs=%.2f",
                    gpuFrames, gpuTotalUploads, gpuTotalUploadNanos / 1_000_000.0));
        }
    }

    /** Pure-CPU synchronous prewarm entry point (used by daemon thread and headless JUnit tests; ZERO GL calls). */
    public static int[] runCpuPrewarmForTest() {
        return runCpuPrewarm();
    }

    /** Collects deduplicated ASCII + core UI + {@code zh_CN.lang} characters (pure CPU, headless-safe). */
    public static String collectPrewarmCharSet() {
        Set<Character> chars = new LinkedHashSet<>(1024);
        // Printable ASCII
        for (int c = 32; c <= 126; c++) {
            chars.add((char) c);
        }
        appendChars(chars, CORE_UI_VOCABULARY);
        appendChars(chars, TITLE_UI_VOCABULARY);
        // Load all UI strings from bundled zh_CN.lang so localized labels never stall on first draw
        InputStream in = UiPrewarmer.class.getResourceAsStream("/assets/gtnhrts/lang/zh_CN.lang");
        if (in != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && eq + 1 < line.length() && !line.startsWith("#")) {
                        appendChars(chars, line.substring(eq + 1));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        StringBuilder sb = new StringBuilder(chars.size());
        for (Character c : chars) {
            sb.append(c.charValue());
        }
        return sb.toString();
    }

    private static String buildTitleCharSet() {
        Set<Character> chars = new LinkedHashSet<>(256);
        for (int c = 32; c <= 126; c++) {
            chars.add((char) c);
        }
        appendChars(chars, TITLE_UI_VOCABULARY);
        StringBuilder sb = new StringBuilder(chars.size());
        for (Character c : chars) {
            sb.append(c.charValue());
        }
        return sb.toString();
    }

    private static String buildMonoCharSet() {
        StringBuilder sb = new StringBuilder(160);
        for (int c = 32; c <= 126; c++) {
            sb.append((char) c);
        }
        sb.append("·…×—–°≤≥•纯客户端就绪待规划容器台座条格块秒");
        return sb.toString();
    }

    private static void appendChars(Set<Character> dst, String src) {
        if (src == null) return;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c >= 32 && c != 127) {
                dst.add(c);
            }
        }
    }

    private static int[] runCpuPrewarm() {
        long t0 = System.nanoTime();
        int icons = 0;
        int patches = 0;
        int fonts = 0;
        int glyphs = 0;
        try {
            // 1. OS FontManager family discovery (biggest cold-start AWT cost)
            RtsTrueTypeFont.prewarmFontFamilies();

            // 2. All 31 Hi-DPI vector icons (64x64)
            icons = RtsIcons.prewarmAllCpu();

            // 3. Common 9-slice fills, hairline strokes, and 3-pass Gaussian shadows
            patches = LiquidGlassRenderer.prewarmCommonPatchesCpu();

            // 4. High-frequency CJK + ASCII glyphs on core UI font sizes
            String bodyChars = collectPrewarmCharSet();
            String titleChars = buildTitleCharSet();
            String monoChars = buildMonoCharSet();

            float[] hotRegular = { 10.5f, 11.0f, 11.5f, 12.0f, 12.5f, 13.0f };
            for (float sz : hotRegular) {
                glyphs += RtsTrueTypeFont.regular(sz).prewarmChars(bodyChars);
                fonts++;
            }
            float[] hotBold = { 11.0f, 11.5f, 12.0f, 12.5f, 13.0f, 13.5f };
            for (float sz : hotBold) {
                glyphs += RtsTrueTypeFont.bold(sz).prewarmChars(bodyChars);
                fonts++;
            }
            float[] titleBold = { 14.5f, 15.0f, 16.0f, 17.5f, 19.0f };
            for (float sz : titleBold) {
                glyphs += RtsTrueTypeFont.bold(sz).prewarmChars(titleChars);
                fonts++;
            }
            float[] hotMono = { 10.5f, 11.0f, 11.5f, 12.0f, 12.5f };
            for (float sz : hotMono) {
                glyphs += RtsTrueTypeFont.mono(sz, true).prewarmChars(monoChars);
                fonts++;
            }
            glyphs += RtsTrueTypeFont.mono(10.0f, false).prewarmChars(monoChars);
            fonts++;
        } catch (Throwable t) {
            LOG.warn("[GTNH-RTS][Perf] uiPrewarm cpu warning: {}", t.getMessage());
        } finally {
            cpuDone = true;
            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            LOG.info(String.format(Locale.ROOT,
                    "[GTNH-RTS][Perf] uiPrewarm cpuDone ms=%.2f fonts=%d glyphs=%d icons=%d patches=%d",
                    ms, fonts, glyphs, icons, patches));
        }
        return new int[] { fonts, glyphs, icons, patches };
    }
}
