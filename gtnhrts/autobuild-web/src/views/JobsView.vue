<template>
<div class="view view-jobsview" id="tabJobs">
  <div id="jobsApp" class="jobs-app page-wrap" v-html="html"></div>
</div>
</template>

<script>
import html from './jobsInner.html?raw';
export default { name: "JobsView", data() { return { html }; } };
</script>

<style>
/* ===== 合成树工单（S2）：只作用于工单页 #tabJobs 内，复用 style.css 的 tokens / pill / 按钮样式 ===== */
#tabJobs .craftorders-card .ant-card-body { padding: 16px 20px 18px; }
#tabJobs .craftorders-card .card-head { margin-bottom: 6px; }
#tabJobs .craftorders-card .card-desc { margin: 0 0 12px; }
#tabJobs .craftorders-card .card-head h2 .count { font-weight: 650; }

#tabJobs .craftorder-list { display: flex; flex-direction: column; gap: 10px; }
#tabJobs .craftorder {
  display: flex; flex-direction: column; gap: 9px;
  padding: 13px 15px;
  background: var(--surface);
  border: 1px solid var(--border);
  border-left: 3px solid var(--border-strong);
  border-radius: 12px;
}
#tabJobs .craftorder:hover { border-color: var(--border-strong); }
#tabJobs .craftorder.is-active { border-left-color: var(--accent); }
#tabJobs .craftorder.is-blocked { border-left-color: var(--warn); }
#tabJobs .craftorder.is-done { border-left-color: var(--ok); }
#tabJobs .craftorder.is-failed { border-left-color: var(--err); }
#tabJobs .craftorder.is-cancelled { border-left-color: var(--muted-2); }

#tabJobs .co-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
#tabJobs .co-head-main { min-width: 0; display: flex; flex-direction: column; gap: 4px; }
#tabJobs .co-title-line { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; }
#tabJobs .co-title { font-size: 14px; font-weight: 650; color: var(--ink); overflow-wrap: anywhere; }
#tabJobs .co-head-side { flex: 0 0 auto; display: flex; align-items: center; gap: 6px; }
#tabJobs .co-cancel { flex: 0 0 auto; }
#tabJobs .co-target { display: flex; align-items: center; flex-wrap: wrap; gap: 4px 7px; font-size: 12px; color: var(--muted); }
#tabJobs .co-target-label { color: var(--muted); font-size: 11px; font-weight: 600; letter-spacing: .04em; }
#tabJobs .co-target-name { color: var(--ink-2); font-weight: 600; font-size: 12.5px; }
#tabJobs .co-target-count { color: var(--ink-2); font-weight: 700; font-variant-numeric: tabular-nums; }
#tabJobs .co-target-key { color: var(--muted-2); font-size: 10.5px; }

#tabJobs .co-progress { display: flex; align-items: center; gap: 8px; color: var(--muted); font-size: 11.5px; }
#tabJobs .co-progress-label { flex: 0 0 auto; color: var(--ink-2); font-size: 11px; font-weight: 600; white-space: nowrap; }
#tabJobs .co-bar { flex: 1 1 auto; height: 6px; overflow: hidden; border-radius: 999px; background: var(--surface-3); border: 1px solid var(--border); }
#tabJobs .co-bar i { display: block; height: 100%; border-radius: inherit; background: var(--accent); transition: width .25s ease; }
#tabJobs .craftorder.is-done .co-bar i { background: var(--ok); }
#tabJobs .craftorder.is-blocked .co-bar i { background: var(--warn); }
#tabJobs .craftorder.is-failed .co-bar i { background: var(--err); }
#tabJobs .craftorder.is-cancelled .co-bar i { background: var(--muted-2); }
#tabJobs .co-progress-text { flex: 0 0 auto; white-space: nowrap; font-variant-numeric: tabular-nums; }

#tabJobs .co-error {
  display: flex; align-items: flex-start; gap: 7px;
  padding: 7px 10px;
  border: 1px solid var(--err-border); border-radius: 8px;
  background: var(--err-soft); color: var(--err);
  font-size: 12px; line-height: 1.55;
  overflow-wrap: anywhere;
}
#tabJobs .co-error-badge {
  flex: 0 0 auto;
  padding: 0 6px;
  border: 1px solid var(--err-border); border-radius: 5px;
  background: #fff;
  font-size: 10.5px; font-weight: 700; line-height: 1.65;
  white-space: nowrap;
}
#tabJobs .co-error-text { min-width: 0; font-weight: 550; }

#tabJobs .co-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 12px; color: var(--muted-2); font-size: 11px; line-height: 1.5; }

#tabJobs .co-tasks { display: flex; flex-direction: column; gap: 6px; padding-top: 9px; border-top: 1px dashed var(--border); }
#tabJobs .co-tasks-head { display: flex; align-items: center; gap: 6px; }
#tabJobs .co-tasks-title { color: var(--ink-2); font-size: 11.5px; font-weight: 650; }
#tabJobs .co-tasks-count { color: var(--muted); font-size: 11px; font-variant-numeric: tabular-nums; }
#tabJobs .co-tasks-empty { color: var(--muted); font-size: 11.5px; }

#tabJobs .co-task {
  display: flex; flex-direction: column; gap: 4px;
  padding: 7px 10px;
  background: var(--surface-2);
  border: 1px solid var(--border);
  border-left: 3px solid var(--border-strong);
  border-radius: 9px;
  font-size: 12px;
}
#tabJobs .co-task.ok { border-left-color: var(--ok-border); }
#tabJobs .co-task.accent { border-left-color: var(--accent-border); }
#tabJobs .co-task.warn { border-left-color: var(--warn-border); }
#tabJobs .co-task.err { border-left-color: var(--err-border); }
#tabJobs .co-task.muted { border-left-color: var(--border); }
#tabJobs .co-task.is-current { background: var(--accent-soft); border-color: var(--accent-border); border-left-color: var(--accent); box-shadow: 0 0 0 1px var(--accent-border); }
#tabJobs .co-task-main { display: flex; align-items: center; flex-wrap: wrap; gap: 5px 7px; }
#tabJobs .co-seq { flex: 0 0 auto; font-family: var(--mono); font-size: 11.5px; font-weight: 700; color: var(--ink-2); font-variant-numeric: tabular-nums; }
#tabJobs .co-kind {
  flex: 0 0 auto;
  display: inline-flex; align-items: center;
  padding: 1px 6px;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: var(--surface-3); color: var(--muted);
  font-family: var(--mono); font-size: 10px; font-weight: 700; letter-spacing: .05em; line-height: 1.55;
}
#tabJobs .co-kind.kind-craft { color: var(--accent); background: var(--accent-soft); border-color: var(--accent-border); }
#tabJobs .co-kind.kind-place { color: var(--warn); background: var(--warn-soft); border-color: var(--warn-border); }
#tabJobs .co-task-title { font-weight: 600; color: var(--ink); overflow-wrap: anywhere; }
#tabJobs .co-task-state { flex: 0 0 auto; }
#tabJobs .co-repaired {
  flex: 0 0 auto;
  display: inline-flex; align-items: center; gap: 3px;
  padding: 1px 7px;
  border: 1px solid var(--warn-border); border-radius: 999px;
  background: var(--warn-soft); color: var(--warn);
  font-size: 10.5px; font-weight: 700; line-height: 1.55; white-space: nowrap;
}
#tabJobs .co-repaired::before { content: "✎"; font-size: 10px; }
#tabJobs .co-origin {
  flex: 0 0 auto;
  padding: 1px 6px;
  border: 1px dashed var(--accent-border); border-radius: 5px;
  background: var(--accent-soft); color: var(--accent);
  font-size: 10px; font-weight: 650; line-height: 1.55; white-space: nowrap;
}
#tabJobs .co-task-detail { color: var(--muted); font-size: 11.5px; line-height: 1.55; overflow-wrap: anywhere; }

#tabJobs .co-history { margin-top: 1px; padding-top: 8px; border-top: 1px dashed var(--border); }
#tabJobs .co-history > summary {
  display: inline-flex; align-items: center; gap: 6px;
  color: var(--ink-2); font-size: 11.5px; font-weight: 600;
  cursor: pointer; user-select: none; list-style: none;
}
#tabJobs .co-history > summary::-webkit-details-marker { display: none; }
#tabJobs .co-history > summary::before { content: "▸"; color: var(--muted); font-size: 10px; }
#tabJobs .co-history[open] > summary::before { content: "▾"; }
#tabJobs .co-history > summary:hover { color: var(--accent); }
#tabJobs .co-history-count {
  display: inline-flex; align-items: center; justify-content: center;
  min-width: 18px; padding: 0 5px;
  border: 1px solid var(--border); border-radius: 999px;
  background: var(--surface-3); color: var(--muted);
  font-size: 10.5px; font-weight: 650; line-height: 1.6; font-variant-numeric: tabular-nums;
}
#tabJobs .co-history-list { display: flex; flex-direction: column; gap: 4px; margin-top: 7px; }
#tabJobs .co-history-row {
  display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px;
  padding: 6px 9px;
  background: var(--surface-2);
  border: 1px solid var(--border); border-radius: 8px;
  font-size: 11.5px;
}
#tabJobs .co-history-seq { font-family: var(--mono); font-weight: 700; color: var(--ink-2); font-variant-numeric: tabular-nums; }
#tabJobs .co-history-title { font-weight: 600; color: var(--ink); overflow-wrap: anywhere; }
#tabJobs .co-history-at { margin-left: auto; color: var(--muted-2); font-size: 10.5px; white-space: nowrap; font-variant-numeric: tabular-nums; }
#tabJobs .co-history-detail { flex: 1 1 100%; color: var(--muted); line-height: 1.5; overflow-wrap: anywhere; }

@media (max-width: 720px) {
  #tabJobs .co-head { flex-direction: column; }
  #tabJobs .co-head-side { align-self: flex-end; }
  #tabJobs .co-progress { flex-wrap: wrap; }
  #tabJobs .co-progress-text { flex: 1 1 100%; }
  #tabJobs .co-history-at { margin-left: 0; }
}
</style>
