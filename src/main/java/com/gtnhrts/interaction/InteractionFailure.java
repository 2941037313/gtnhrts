package com.gtnhrts.interaction;

/**
 * 交互层对外暴露的标准失败分类。
 *
 * <p>上层调度/生产账本只根据标准失败码决定“重试 / 换箱 / 重规划 / 暂停人工核对”，
 * 无需解析底层交互实现的中文或英文报错文本。
 */
public enum InteractionFailure {
    /** 找不到可达站位或寻路失败（尚未发出开窗/右键操作）。 */
    APPROACH_UNREACHABLE(false, false),
    /** 已发出右键/开窗请求，但在超时内未收到服务端容器窗口。 */
    OPEN_TIMEOUT(true, false),
    /** 交互过程中窗口被意外切换、关闭或目标方块已失效。 */
    WINDOW_CHANGED(false, true),
    /** 已发出的点击包回执超时、被拒收且重同步后无法确认真实转移结果，必须停手核对。 */
    RECEIPT_UNCERTAIN(false, true),
    /** 鼠标光标上仍有未归还物品，禁止直接关窗或开启下一交互。 */
    CURSOR_STUCK(false, true),
    /** 打开容器后发现实际可取库存少于预期（缓存过期或被外部管道/玩家取走）。 */
    STOCK_SHORT(false, false),
    /** 背包空间不足以容纳目标产物或取料清单。 */
    INVENTORY_FULL(false, false),
    /** 世界交互已完成（如浇铸/掉落物生成），但预期成品在宽限期内未进入背包。 */
    PICKUP_MISSING(false, true),
    /** 会话被上层主动取消或玩家手动接管中断。 */
    CANCELED(false, false),
    /** 非预期状态或内部异常。 */
    INTERNAL_ERROR(false, true);

    private final boolean retryable;
    private final boolean requiresManualCheck;

    InteractionFailure(boolean retryable, boolean requiresManualCheck) {
        this.retryable = retryable;
        this.requiresManualCheck = requiresManualCheck;
    }

    /** 是否属于可安全自动重试的瞬时失败（未发生不确定物品转移）。 */
    public boolean retryable() {
        return retryable;
    }

    /** 是否可能已产生服务端生效但客户端未确认的转移，上层应暂停并提示人工核对。 */
    public boolean requiresManualCheck() {
        return requiresManualCheck;
    }
}
