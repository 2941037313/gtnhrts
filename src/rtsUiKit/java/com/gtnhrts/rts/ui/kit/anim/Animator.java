package com.gtnhrts.rts.ui.kit.anim;

import com.gtnhrts.rts.ui.kit.theme.Easing;
import com.gtnhrts.rts.ui.kit.theme.MotionSpec;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;

/** Deterministic tick-driven animation store. No wall clock, threads or static mutable caches. */
public final class Animator {
    private static final class Anim {
        final double from, to; final long startTick, duration; final Easing easing; double value; boolean active;
        Anim(double from, double to, long startTick, long duration, Easing easing, double value, boolean active) {
            this.from = from; this.to = to; this.startTick = startTick; this.duration = duration; this.easing = easing; this.value = value; this.active = active;
        }
    }
    private final boolean enabled;
    private final Map<String, Anim> animations = new LinkedHashMap<>();
    private long now;
    public Animator() { this(new MotionSpec(true, 2, 4, 8)); }
    public Animator(MotionSpec motion) { this.enabled = motion == null || motion.enabled(); }
    public boolean enabled() { return enabled; }
    private static double finite(double v, double fallback) { return Double.isFinite(v) ? v : fallback; }
    private double sample(Anim a, long at) {
        if (!a.active) return a.value;
        long elapsed = at - a.startTick;
        if (elapsed <= 0L) return a.from;
        if (elapsed >= a.duration) return a.to;
        double t = (double) elapsed / (double) a.duration;
        double eased = a.easing.apply(t);
        if (!Double.isFinite(eased)) eased = 0.0d;
        double v = a.from + (a.to - a.from) * eased;
        return finite(v, a.to);
    }
    public void start(String id, double from, double to, long durationTicks, Easing easing) {
        if (id == null || id.isEmpty()) throw new IllegalArgumentException("animation id");
        double f = finite(from, 0.0d), t = finite(to, f);
        Anim old = animations.get(id);
        double starting = old == null ? f : sample(old, now);
        if (!Double.isFinite(starting)) starting = f;
        Easing e = easing == null ? Easing.LINEAR : easing;
        if (!enabled || durationTicks <= 0L) animations.put(id, new Anim(starting, t, now, Math.max(0L, durationTicks), e, t, false));
        else animations.put(id, new Anim(starting, t, now, durationTicks, e, starting, true));
    }
    public void tick(long tickNow) {
        if (tickNow > now) now = tickNow;
        for (Map.Entry<String, Anim> e : animations.entrySet()) {
            Anim a = e.getValue(); if (!a.active) continue;
            double v = sample(a, now);
            if (now - a.startTick >= a.duration) e.setValue(new Anim(a.from, a.to, a.startTick, a.duration, a.easing, v, false));
            else e.setValue(new Anim(a.from, a.to, a.startTick, a.duration, a.easing, v, true));
        }
    }
    public double value(String id) { Anim a = animations.get(id); return a == null ? Double.NaN : a.value; }
    public OptionalDouble current(String id) { Anim a = animations.get(id); return a == null ? OptionalDouble.empty() : OptionalDouble.of(a.value); }
    public boolean isActive(String id) { Anim a = animations.get(id); return a != null && a.active; }
    public boolean cancel(String id) {
        Anim a = animations.get(id); if (a == null) return false;
        double v = sample(a, now);
        animations.put(id, new Anim(a.from, a.to, a.startTick, a.duration, a.easing, v, false));
        return a.active;
    }
    public void remove(String id) { animations.remove(id); }
    public java.util.Set<String> ids() { return java.util.Collections.unmodifiableSet(animations.keySet()); }
}
