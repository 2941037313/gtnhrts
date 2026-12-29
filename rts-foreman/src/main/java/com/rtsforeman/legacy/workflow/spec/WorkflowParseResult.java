package com.rtsforeman.legacy.workflow.spec;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作流图 spec 的解析结果：解析出的模型 + 带 path 的错误列表。
 *
 * <p>错误格式固定为 {@code "<path>: <message>"}，例如
 * {@code "nodes[0].field: 未知字段 x.y"}、{@code "edges[3]: 重复边 "c_water" → "t_ash""}。
 * path 用点号 / 方括号指向 JSON 位置，方便图编辑器把错误高亮到节点 / 字段。</p>
 *
 * <p>{@link #spec} 尽量给出部分模型（编辑器回显用）；只有输入根本不是 JSON 对象 / JSON 文本
 * 解析失败时才是 null。{@link #ok()} 只有在 spec 非空且没有任何错误时才为 true。</p>
 */
public final class WorkflowParseResult {
    /** 解析出的模型（尽量给出部分；输入不是对象 / 文本无法解析时为 null）。 */
    public WorkflowSpec spec;
    /** 所有校验错误，每条 {@code "path: message"}；无错误时为空列表。 */
    public final List<String> errors = new ArrayList<>();

    public WorkflowParseResult() {
    }

    /** 是否完全通过校验：spec 非空且 errors 为空。 */
    public boolean ok() {
        return spec != null && errors.isEmpty();
    }

    /** 所有错误拼成多行文本（工具 / 日志回显用）；没有错误时返回空串。 */
    public String errorText() {
        return String.join("\n", errors);
    }

    /** 第一条错误（没有错误时返回空串）。 */
    public String firstError() {
        return errors.isEmpty() ? "" : errors.get(0);
    }

    @Override
    public String toString() {
        return "WorkflowParseResult{ok=" + ok() + ", spec=" + (spec == null ? "null" : spec.id)
                + ", errors=" + errors + "}";
    }
}
