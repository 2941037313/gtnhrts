package com.rtsforeman.legacy.craftorder;

/**
 * 合成树工单历史条目（docs/2026-12-24-craftorder-contract.md §2）：
 * {@code {seq, kind, title, state, detail, at}}。已写入的 history 不再修改。
 */
public class CraftOrderHistory {
    public int seq;
    public String kind;
    public String title;
    public String state;
    public String detail;
    public String at;

    public CraftOrderHistory() {}

    public CraftOrderHistory(int seq, String kind, String title, String state, String detail, String at) {
        this.seq = seq;
        this.kind = kind == null ? "" : kind;
        this.title = title == null ? "" : title;
        this.state = state == null ? "" : state;
        this.detail = detail == null ? "" : detail;
        this.at = at == null ? "" : at;
    }
}
