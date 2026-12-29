package com.rtsforeman.legacy.ui.island.motion;

/**
 * 布局坐标系下的纯数学、有限时长临界阻尼运动模型。
 * 重新设定目标（retarget）时会继承当前显示的位置与速度，而不仅仅是缓动相位。
 * 所有时间单位均为毫秒；{@link Sample} 暴露的速度单位为每秒。
 * 持有者需在渲染线程上于每个可见帧推进一次该对象。
 */
public final class PlayerIslandMotion {
    public static final double OPEN_MILLIS = 880.0;
    public static final double CLOSE_MILLIS = 650.0;
    public static final double NEIGHBOR_MILLIS = 1000.0 / 30.0;

    /** 由调用方持有的复用暂存数据。分配一次即可重复使用，采样过程零内存分配。 */
    public static final class Sample {
        public double x, y, width, height, radius;
        public double velocityX, velocityY, velocityWidth, velocityHeight, velocityRadius;
        public double surfaceCenterX, surfaceCenterY, velocityCenterX, velocityCenterY;
        public double contentAlpha, contentAlphaVelocity, contentScale, contentScaleVelocity;
        /** 面板布局坐标的仿射映射：screen = scale * panel + translate。 */
        public double contentTranslateX, contentTranslateY;
        public double contentTranslateVelocityX, contentTranslateVelocityY;
        public double targetCenterX, targetCenterY, targetWidth, targetHeight;
        /** 经裁剪至 +/- NEIGHBOR_MILLIS 及当前重定向片段边界后的实际时间偏移量。 */
        public double offsetMillis, timeMillis;
        public long segment;
    }

    /**
     * 首个可见帧消耗零时间（包括 nanoTime 恰好为零的极端情况）。
     * 不超过 80ms 的常规帧间隔按真实时间推进，不受速度倍率设置影响。
     * 更长的卡顿间隔会直接丢弃超出的时间，而不会累积追帧债务。
     */
    public static class FrameClock {
        private long previousNanos;
        private boolean initialized;

        public void reset() {
            initialized = false;
        }

        public double step(long now, double durationMillis) {
            if (!initialized) {
                previousNanos = now;
                initialized = true;
                return 0.0;
            }
            long nanos = now - previousNanos;
            if (nanos <= 0L) return 0.0;
            previousNanos = now;
            double elapsed = nanos / 1_000_000.0;
            if (elapsed <= 80.0) return elapsed;
            // 即便是最快的配置关闭时长（217ms）也能保留若干可见步进帧。
            // 微小的剩余尾段可以直接收尾；单次卡顿不会一口气吞掉整个新运动片段。
            return Math.min(NEIGHBOR_MILLIS, durationMillis * .25);
        }
    }

    private final FrameClock clock = new FrameClock();
    private final Channel x = new Channel();
    private final Channel y = new Channel();
    private final Channel width = new Channel();
    private final Channel height = new Channel();
    private final Channel radius = new Channel();
    private final Channel alpha = new Channel();
    private double panelX, panelY, panelWidth = 1.0, panelHeight = 1.0;
    private double elapsedMillis, durationMillis = 1.0, lastFrameMillis;
    private long segment;
    private boolean running;

    public PlayerIslandMotion() {
        snap(0.0, 0.0, 1.0, 1.0, .5, 0.0);
    }

    /** 内容变换基准；更新布局基准与触发运动过渡相互独立。 */
    public void setPanel(double px, double py, double pw, double ph) {
        panelX = finite(px);
        panelY = finite(py);
        panelWidth = Math.max(1.0, finite(pw));
        panelHeight = Math.max(1.0, finite(ph));
    }

    /** 立即重置生命周期，或在已展开状态下直接更新布局（速度归零）。 */
    public void snap(double px, double py, double pw, double ph, double pr, double pa) {
        pw = Math.max(1.0, finite(pw));
        ph = Math.max(1.0, finite(ph));
        x.snap(finite(px));
        y.snap(finite(py));
        width.snap(pw);
        height.snap(ph);
        radius.snap(Math.max(0.0, Math.min(finite(pr), Math.min(pw, ph) * .5)));
        alpha.snap(unit(finite(pa)));
        elapsedMillis = 0.0;
        durationMillis = 1.0;
        running = false;
        segment++;
    }

    public void resetClock() {
        clock.reset();
        lastFrameMillis = 0.0;
    }

    /**
     * 启动或反转手势过渡，同时保留全部六个通道的当前速度。
     * 尺寸调整类的重设目标使用 resetClock=false，避免连续移动的目标导致时钟冻结。
     */
    public void retarget(double px, double py, double pw, double ph, double pr, double pa,
                         double millis, boolean closing, boolean resetClock) {
        double nextDuration = Math.max(1.0, finite(millis));
        pw = Math.max(1.0, finite(pw));
        ph = Math.max(1.0, finite(ph));
        // 全新展开从静止起步，与中断关闭不同。先缓和起步阶段再进入阻尼响应，
        // 并让宽度略微领先于高度推进；使容器呈现舒展打开的质感，
        // 而不是所有边缘立刻以相同速率机械缩放。
        boolean unfolding = !closing && alpha.position == 0.0 && alpha.velocity == 0.0
                && x.velocity == 0.0 && y.velocity == 0.0
                && width.velocity == 0.0 && height.velocity == 0.0 && radius.velocity == 0.0;
        x.retarget(finite(px), nextDuration, 8.0, unfolding);
        y.retarget(finite(py), nextDuration, unfolding ? 6.8 : 8.0, unfolding);
        width.retarget(pw, nextDuration, 8.0, unfolding);
        height.retarget(ph, nextDuration, unfolding ? 6.8 : 8.0, unfolding);
        radius.retarget(Math.max(0.0, Math.min(finite(pr), Math.min(pw, ph) * .5)),
                nextDuration, unfolding ? 6.8 : 8.0, unfolding);
        // 内容在表面展开之后浮现；关闭时则提前一步从表面隐退。
        alpha.retarget(unit(finite(pa)), nextDuration, closing ? 9.0 : 5.5, unfolding);
        elapsedMillis = 0.0;
        durationMillis = nextDuration;
        running = true;
        segment++;
        if (resetClock) resetClock();
    }

    /** 判断当前几何目标是否相等，而非判断当前瞬时位置是否相等。 */
    public boolean targets(double px, double py, double pw, double ph, double pr) {
        pw = Math.max(1.0, pw);
        ph = Math.max(1.0, ph);
        pr = Math.max(0.0, Math.min(pr, Math.min(pw, ph) * .5));
        return x.target == px && y.target == py && width.target == pw
                && height.target == ph && radius.target == pr;
    }

    /** 返回与运动推进及材质交接一致的有界帧时间增量。 */
    public double tick(long now) {
        lastFrameMillis = clock.step(now, running ? durationMillis : Double.POSITIVE_INFINITY);
        if (!running || lastFrameMillis == 0.0) return lastFrameMillis;
        elapsedMillis = Math.min(durationMillis, elapsedMillis + lastFrameMillis);
        // nanoTime 为整数纳秒，而配置的过渡时长可能带有小数。
        if (durationMillis - elapsedMillis <= .000001) elapsedMillis = durationMillis;
        x.advance(elapsedMillis);
        y.advance(elapsedMillis);
        width.advance(elapsedMillis);
        height.advance(elapsedMillis);
        radius.advance(elapsedMillis);
        alpha.advance(elapsedMillis);
        constrainCurrent();
        if (elapsedMillis >= durationMillis) running = false;
        return lastFrameMillis;
    }

    public boolean isRunning() {
        return running;
    }

    public double remainingMillis() {
        return running ? Math.max(0.0, durationMillis - elapsedMillis) : 0.0;
    }

    public double lastFrameMillis() {
        return lastFrameMillis;
    }

    /**
     * 读取当前或邻近时刻的运动状态，不推进内部时钟、不改变生命周期，
     * 也不跨越重设目标边界。零偏移将精确读取当前显示状态。
     * 面板参考尺寸取自当前布局，而非对未来尺寸变化的预测。
     */
    public void sample(double offsetMillis, Sample out) {
        double offset = Double.isFinite(offsetMillis)
                ? Math.max(-NEIGHBOR_MILLIS, Math.min(NEIGHBOR_MILLIS, offsetMillis)) : 0.0;
        double time = Math.max(0.0, Math.min(durationMillis, elapsedMillis + offset));
        out.offsetMillis = time - elapsedMillis;
        out.timeMillis = time;
        out.segment = segment;
        if (out.offsetMillis == 0.0) {
            out.x = x.position;
            out.y = y.position;
            out.width = width.position;
            out.height = height.position;
            out.radius = radius.position;
            out.contentAlpha = alpha.position;
            out.velocityX = x.velocity;
            out.velocityY = y.velocity;
            out.velocityWidth = width.velocity;
            out.velocityHeight = height.velocity;
            out.velocityRadius = radius.velocity;
            out.contentAlphaVelocity = alpha.velocity;
        } else {
            x.evaluate(time);
            y.evaluate(time);
            width.evaluate(time);
            height.evaluate(time);
            radius.evaluate(time);
            alpha.evaluate(time);
            out.x = x.evaluatedPosition;
            out.y = y.evaluatedPosition;
            out.width = width.evaluatedPosition;
            out.height = height.evaluatedPosition;
            out.radius = radius.evaluatedPosition;
            out.contentAlpha = alpha.evaluatedPosition;
            out.velocityX = x.evaluatedVelocity;
            out.velocityY = y.evaluatedVelocity;
            out.velocityWidth = width.evaluatedVelocity;
            out.velocityHeight = height.evaluatedVelocity;
            out.velocityRadius = radius.evaluatedVelocity;
            out.contentAlphaVelocity = alpha.evaluatedVelocity;
        }
        constrainSample(out);
        out.surfaceCenterX = out.x + out.width * .5;
        out.surfaceCenterY = out.y + out.height * .5;
        out.velocityCenterX = out.velocityX + out.velocityWidth * .5;
        out.velocityCenterY = out.velocityY + out.velocityHeight * .5;
        out.targetCenterX = panelX + panelWidth * .5;
        out.targetCenterY = panelY + panelHeight * .5;
        out.targetWidth = panelWidth;
        out.targetHeight = panelHeight;
        double sx = out.width / panelWidth;
        double sy = out.height / panelHeight;
        out.contentScale = Math.max(sx, sy);
        out.contentScaleVelocity = sx >= sy
                ? out.velocityWidth / panelWidth : out.velocityHeight / panelHeight;
        out.contentTranslateX = out.surfaceCenterX - out.contentScale * out.targetCenterX;
        out.contentTranslateY = out.surfaceCenterY - out.contentScale * out.targetCenterY;
        out.contentTranslateVelocityX = out.velocityCenterX - out.contentScaleVelocity * out.targetCenterX;
        out.contentTranslateVelocityY = out.velocityCenterY - out.contentScaleVelocity * out.targetCenterY;
    }

    private void constrainCurrent() {
        if (width.position < 1.0) {
            width.position = 1.0;
            width.velocity = 0.0;
        }
        if (height.position < 1.0) {
            height.position = 1.0;
            height.velocity = 0.0;
        }
        double maxRadius = Math.min(width.position, height.position) * .5;
        if (radius.position < 0.0) {
            radius.position = 0.0;
            radius.velocity = 0.0;
        } else if (radius.position > maxRadius) {
            radius.position = maxRadius;
            radius.velocity = (width.position <= height.position ? width.velocity : height.velocity) * .5;
        }
        if (alpha.position < 0.0 || alpha.position > 1.0) {
            alpha.position = unit(alpha.position);
            alpha.velocity = 0.0;
        }
    }

    private static void constrainSample(Sample out) {
        if (out.width < 1.0) {
            out.width = 1.0;
            out.velocityWidth = 0.0;
        }
        if (out.height < 1.0) {
            out.height = 1.0;
            out.velocityHeight = 0.0;
        }
        double maxRadius = Math.min(out.width, out.height) * .5;
        if (out.radius < 0.0) {
            out.radius = 0.0;
            out.velocityRadius = 0.0;
        } else if (out.radius > maxRadius) {
            out.radius = maxRadius;
            out.velocityRadius = (out.width <= out.height ? out.velocityWidth : out.velocityHeight) * .5;
        }
        if (out.contentAlpha < 0.0 || out.contentAlpha > 1.0) {
            out.contentAlpha = unit(out.contentAlpha);
            out.contentAlphaVelocity = 0.0;
        }
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite motion input");
        return value;
    }

    private static double unit(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static final class Channel {
        private double position, velocity, start, startVelocity, target;
        private double seconds = .001, omega, residue, endVelocity, endAcceleration;
        private double evaluatedPosition, evaluatedVelocity;
        private boolean softStart;

        private void snap(double value) {
            position = start = target = value;
            velocity = startVelocity = 0.0;
            omega = residue = endVelocity = endAcceleration = 0.0;
            softStart = false;
        }

        private void retarget(double value, double millis, double damping, boolean softenOnset) {
            softStart = softenOnset;
            start = position;
            startVelocity = velocity;
            target = value;
            seconds = millis / 1000.0;
            omega = damping / seconds;
            double a = start - target;
            double b = startVelocity + omega * a;
            double decay = Math.exp(-omega * seconds);
            residue = (a + b * seconds) * decay;
            endVelocity = (startVelocity - omega * b * seconds) * decay;
            endAcceleration = (-omega * b - omega * startVelocity + omega * omega * b * seconds) * decay;
        }

        private void advance(double millis) {
            evaluate(millis);
            position = evaluatedPosition;
            velocity = evaluatedVelocity;
        }

        private void evaluate(double millis) {
            double time = millis / 1000.0;
            if (time <= 0.0) {
                evaluatedPosition = start;
                evaluatedVelocity = startVelocity;
                return;
            }
            if (time >= seconds) {
                evaluatedPosition = target;
                evaluatedVelocity = 0.0;
                return;
            }
            double rate = 1.0;
            if (softStart) {
                double phase = time / seconds;
                double rest = 1.0 - phase;
                // 仅放慢起步阶段而非整段动画。该时间扭曲函数单调递增，
                // 在终点处重新汇入原始时钟，且具有解析导数。
                time = seconds * (phase - .75 * phase * rest * rest * rest);
                rate = 1.0 - .75 * rest * rest * (1.0 - 4.0 * phase);
            }
            double a = start - target;
            double b = startVelocity + omega * a;
            double decay = Math.exp(-omega * time);
            evaluatedPosition = target + (a + b * time) * decay;
            evaluatedVelocity = (startVelocity - omega * b * time) * decay;
            // 仅修正末尾微小的阻尼余尾。五次 Hermite 基函数具有零初始值/斜率/加速度，
            // 以及精确匹配的终点位置/斜率/加速度。
            double tail = seconds * .35;
            double u = (time - seconds * .65) / tail;
            if (u > 0.0) {
                double u2 = u * u, u3 = u2 * u, u4 = u3 * u, u5 = u4 * u;
                double p = 10.0 * u3 - 15.0 * u4 + 6.0 * u5;
                double v = -4.0 * u3 + 7.0 * u4 - 3.0 * u5;
                double aBasis = .5 * u3 - u4 + .5 * u5;
                double dp = 30.0 * u2 - 60.0 * u3 + 30.0 * u4;
                double dv = -12.0 * u2 + 28.0 * u3 - 15.0 * u4;
                double da = 1.5 * u2 - 4.0 * u3 + 2.5 * u4;
                evaluatedPosition -= residue * p + tail * endVelocity * v + tail * tail * endAcceleration * aBasis;
                evaluatedVelocity -= residue * dp / tail + endVelocity * dv + tail * endAcceleration * da;
            }
            evaluatedVelocity *= rate;
        }
    }
}
