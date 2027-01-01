package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;

import java.util.List;

/** 一台设备的一次只读观测。未同步字段用 null，物料清单只列已知项，永远不作收货凭据。 */
public record MachineReading(Source source, long observedMs, Work work, Power power, Structure structure,
                             List<Content> inputs, List<Content> outputs, List<Content> expected) {
    public enum Source { WAILA, LOCAL, MTEGUI }

    public record Work(Boolean active, Boolean allowed, Integer progress, Integer total,
                       Boolean stuttering, Boolean ventBlocked, Boolean outputBlocked) {
        public boolean interrupted() {
            return Boolean.FALSE.equals(allowed) || Boolean.TRUE.equals(stuttering)
                    || Boolean.TRUE.equals(ventBlocked) || Boolean.TRUE.equals(outputBlocked);
        }

        private boolean hasProgress() {
            return progress != null && total != null && progress >= 0 && progress < total;
        }

        boolean advancing() {
            return Boolean.TRUE.equals(active) && Boolean.TRUE.equals(allowed) && !interrupted() && hasProgress();
        }
    }

    public record Power(Long stored, Long capacity, Long usage) {}
    public record Structure(Boolean incomplete, Boolean maintenance, Integer maxParallel, Float efficiency) {}

    /** 物品按件、流体按 L。各仓室分列，未知容量为 null。 */
    public record Content(ItemKey key, int amount, Integer capacity) {
        public Content {
            if (key == null || amount <= 0 || capacity != null && capacity < amount)
                throw new IllegalArgumentException("Invalid machine contents");
        }
    }

    public MachineReading {
        inputs = List.copyOf(inputs);
        outputs = List.copyOf(outputs);
        expected = List.copyOf(expected);
    }

    // 这两个界限限制可以用于排程的样本间隔和外推范围。不能给同一份缓存反复续期。
    public static final long VALID_MS = 1500;

    public boolean recent(long now) {
        return observedMs > 0 && now >= observedMs && now - observedMs <= VALID_MS;
    }

    public boolean interrupted() {
        return work.interrupted() || Boolean.TRUE.equals(structure.incomplete);
    }

    /** 两次连续推进只能说明当前配方周期的速度。换批、停顿或换来源均需重新采样。 */
    public record Sample(MachineReading current, MachineReading previous, boolean conflict) {
        /** 两个快照间进度确实增加时，即使灯慢一拍，也先等下一次读数再判断停转。 */
        public boolean progressing(long now) {
            return previous != null && current.recent(now) && previous.recent(current.observedMs)
                    && current.observedMs > previous.observedMs && current.source == previous.source
                    && !current.interrupted() && !previous.interrupted()
                    && current.work.hasProgress() && previous.work.hasProgress()
                    && current.work.total.equals(previous.work.total)
                    && current.work.progress > previous.work.progress;
        }

        /** 进度增长能补上慢一拍的运行灯。连续停机读数才覆盖仍亮的灯。 */
        public boolean processing(long now, boolean lamp) {
            if (conflict || !current.recent(now)) return lamp;
            if (progressing(now)) return true;
            if (Boolean.TRUE.equals(current.structure.incomplete) || Boolean.FALSE.equals(current.work.allowed))
                return false;
            if (current.work.active == null) return lamp;
            if (current.work.active || !lamp) return current.work.active;
            return previous == null || !previous.recent(current.observedMs) || previous.source != current.source
                    || previous.observedMs >= current.observedMs || !Boolean.FALSE.equals(previous.work.active);
        }

        public long remainingTicks(long now) {
            if (conflict || !progressing(now) || !current.work.advancing() || !previous.work.advancing()
                    || current.expected.isEmpty()
                    || !current.expected.equals(previous.expected)) return -1;
            long elapsed = current.observedMs - previous.observedMs;
            int delta = current.work.progress - previous.work.progress;
            if (elapsed < 50) return -1;
            long remainingMs = (long) (current.work.total - current.work.progress) * elapsed / delta;
            // 到期后只能复核。不能凭外推把工序置为完成。
            return Math.max(0, remainingMs - (now - current.observedMs) + 49) / 50;
        }

        /** 只把已确认属于本工序、且数量正好覆盖未收部分的当前一炉，用作整批交付估时。 */
        public long deliveryTicks(ItemKey product, int outstanding, long since, long now) {
            long ticks = remainingTicks(now);
            if (ticks < 0 || outstanding <= 0 || previous.observedMs < since || product == null) return -1;
            long produced = 0;
            for (var entry : current.expected) if (product.equals(entry.key)) produced += entry.amount;
            return produced == outstanding ? ticks : -1;
        }

        public boolean unreliable() {
            return conflict || current.interrupted() || stalled() || Boolean.FALSE.equals(current.work.active);
        }

        public boolean stalled() {
            return previous != null && previous.recent(current.observedMs)
                    && current.observedMs - previous.observedMs >= 150 && current.work.advancing()
                    && current.work.progress.equals(previous.work.progress)
                    && current.work.total.equals(previous.work.total) && current.expected.equals(previous.expected);
        }
    }
}
