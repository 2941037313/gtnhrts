package com.gtnhrts.production.execution;

/**
 * 一次物品或流体转移，两侧按计划方向计正数。取物是背包增加、来源减少，投料相反。
 * 由调用方先核实物品、窗口、容器和光标。数量相符不能代替点击回执或证明归属。
 */
public record TransferBalance(int requested, long player, long port) {
    /** -1 表示读数尚未对上。零表示两边没动，是否可以重试还取决于是否已完成同步。 */
    public int paired() {
        return player >= 0 && player <= requested && player == port ? (int) player : -1;
    }

    /** 机器可能已开工或补货。只有本次已核实的转移量能解释差额，不能用请求量当作实收。 */
    public int withProcessing(int witnessed, int batch) {
        int amount = paired();
        if (amount >= 0) return amount;
        return witnessed > 0 && witnessed <= requested && player == witnessed && batch > 0
                && port < player && (player - port) % batch == 0 ? witnessed : -1;
    }

    /** 同一件物品还可能由玩家手动补足。已满足的需求和应记到本次来源的数量分开。 */
    public static int remaining(int need, int available) {
        return Math.max(0, need - Math.max(0, available));
    }

    /** 窗口回执与工序计数可能描述同一次入包。只扣一次，并且容量、遥测或计时都不算实收。 */
    public static long unrecorded(long gain, long journaled, long counted) {
        return Math.max(0L, gain - Math.max(0L, Math.max(journaled, counted)));
    }

    /** 仅对已经投入、产量确定的配方使用。新产物证明投料，不能同时算作入包。 */
    public int processed(int witnessed, int perInput, int perOutput, int produced) {
        if (player <= 0 || player > requested || player != requested && player != witnessed
                || produced <= 0 || perInput <= 0 || perOutput <= 0) return 0;
        long used = player - port;
        return used > 0 && used % perInput == 0 && used / perInput * perOutput == produced ? (int) player : 0;
    }

    /** 保留同一笔操作的连续读数。中间有变化就从新读数重新观察。 */
    public static final class Observation {
        private TransferBalance last;
        private int samples;

        public int observe(TransferBalance current) {
            samples = current.equals(last) ? samples + 1 : 1;
            last = current;
            return samples;
        }

        public void reset() {
            last = null;
            samples = 0;
        }
    }
}
