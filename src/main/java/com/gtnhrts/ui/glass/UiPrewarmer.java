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
 * GTNH-RTS UI 资源的后台 CPU 预热器与渲染线程分时切片 GPU 上传器。
 *
 * <p>彻底消除在 OpenGL 与 Angelica Vulkan（{@code SDL_GPU}）下首次打开 UI 时的卡顿：
 * <ol>
 *   <li><b>后台守护线程（100% 纯 CPU / Java2D，零 OpenGL 调用）</b>：
 *       一次性解析操作系统字体族，光栅化全部 31 个 {@link RtsIcons}，光栅化常用的
 *       {@link LiquidGlassRenderer} 九宫格填充/描边/三趟高斯阴影贴图块，并将高频 ASCII + 中文 UI 字形
 *       （收集自 {@code zh_CN.lang} 以及控制台/建造器/灵动岛核心界面文本）预光栅化至 CPU {@code BufferedImage} 图集页。</li>
 *   <li><b>主渲染线程（HUD 帧期间每帧 {@code <= 1.5ms} 时间预算）</b>：
 *       在玩家首次打开控制台或 3D 建造器之前，通过零分配抖动的 {@code glTexSubImage2D}
 *       静默将预光栅化的图标、贴图块与字体图集脏区域分批上传至 GPU。</li>
 * </ol></p>
 */
public final class UiPrewarmer {

    private static final Logger LOG = LogManager.getLogger("gtnhrts");
    private static final long DEFAULT_GPU_BUDGET_NANOS = 1_500_000L; // 每个 HUD 帧最多耗时 1.5 ms

    private static final AtomicBoolean CPU_STARTED = new AtomicBoolean(false);
    private static volatile boolean cpuDone = false;
    private static volatile boolean gpuDone = false;

    // 仅限渲染线程访问的 GPU 预热计数器
    private static long lastGpuTickNs = 0L;
    private static int gpuFrames = 0;
    private static long gpuTotalUploadNanos = 0L;
    private static int gpuTotalUploads = 0;

    // 覆盖控制台（路由 1-10）、Builder3D、设置面板、NEI 皮肤及灵动岛的精选高频 UI 词表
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
            "总览库存合成工作区工具全部物品流体样板搜索名称拼音模组我的配方机器状态仓储产线队列当前任务设备设置"
                    + "特色自动化CropsNH杂交林业养蜂神秘时代4矿脉油田雷达OreSim种子反推匠魂定制工坊TinkersConstruct世界导航"
                    + "投影建造安全1×1拆除浅深色界面任务提示自动化常用配方合成预览查看用料开始还缺加入进料口出料口0123456789·()—…";

    private UiPrewarmer() {}

    /** 每个客户端会话最多启动一次低优先级的后台 CPU 预热守护线程。 */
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

    /** 当后台 CPU 光栅化与渲染线程 GPU 分批上传均已完成时返回 true。 */
    public static boolean isGpuPrewarmComplete() {
        return gpuDone;
    }

    public static boolean isCpuPrewarmComplete() {
        return cpuDone;
    }

    /**
     * 仅限渲染线程：在 {@code maxBudgetNanos}（默认 1.5ms/帧）预算内将预光栅化的图标、九宫格贴图块
     * 与字体图集脏区域上传至 GPU，确保打开任意 UI 时 100% 命中已预热的 GPU 纹理。
     */
    public static void tickGpuUploadBudgeted(long maxBudgetNanos) {
        if (gpuDone) return;
        if (!CPU_STARTED.get()) {
            startBackgroundPrewarm();
            return;
        }
        long start = System.nanoTime();
        // 即便 Forge 与 Angelica 的 HUD 钩子同时触发，每帧（约 8ms 间隔）也最多执行一次 GPU 上传切片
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

    /** 纯 CPU 同步预热入口（供后台守护线程与无头 JUnit 测试调用；零 GL 调用）。 */
    public static int[] runCpuPrewarmForTest() {
        return runCpuPrewarm();
    }

    /** 收集去重后的可打印 ASCII + 核心 UI + {@code zh_CN.lang} 字符集（纯 CPU，支持无头环境）。 */
    public static String collectPrewarmCharSet() {
        Set<Character> chars = new LinkedHashSet<>(1024);
        // 可打印 ASCII 字符
        for (int c = 32; c <= 126; c++) {
            chars.add((char) c);
        }
        appendChars(chars, CORE_UI_VOCABULARY);
        appendChars(chars, TITLE_UI_VOCABULARY);
        // 加载内置 zh_CN.lang 中的全部本地化字符串，确保中文标签首次绘制绝不卡顿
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
            // 1. 操作系统 FontManager 字体族扫描发现（冷启动时开销最大的 AWT 操作）
            RtsTrueTypeFont.prewarmFontFamilies();

            // 2. 全部 31 个 Hi-DPI 矢量图标（64x64）
            icons = RtsIcons.prewarmAllCpu();

            // 3. 常用九宫格填充、细线描边与三趟高斯阴影贴图块
            patches = LiquidGlassRenderer.prewarmCommonPatchesCpu();

            // 4. 核心 UI 字号下的高频 CJK + ASCII 字形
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
            CozyGlyphs.prewarm();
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
