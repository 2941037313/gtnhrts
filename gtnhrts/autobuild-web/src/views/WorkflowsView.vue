<template>
  <div class="view view-workflowsview" id="tabWorkflows">
    <!-- 图编排器（路由 /workflows/:id；新建用 /workflows/new） -->
    <WorkflowGraphEditor v-if="isEditing" />

    <!-- 外层：工作流表格 -->
    <div v-else class="mes-page wf-page">
      <div class="mes-head wf-head">
        <div>
          <h1>工作流</h1>
        </div>
        <div class="wf-head-actions">
          <span class="card-meta wf-sampled">{{ sampledText }}</span>
          <button type="button" class="ghost" :disabled="loading" @click="refreshList(true)">刷新</button>
          <button type="button" class="primary" @click="createWorkflow">＋ 新建工作流</button>
        </div>
      </div>

      <div class="wf-stats" v-if="rows.length">
        <span class="wf-stat">工作流 <b>{{ rows.length }}</b></span>
        <span class="wf-stat ok">启用 <b>{{ enabledCount }}</b></span>
        <span class="wf-stat accent">监控中 <b>{{ totalMatched }}</b></span>
        <span class="wf-stat warn">运行中 <b>{{ totalRuns }}</b></span>
        <span class="wf-stat err" v-if="errorCount">有最近错误 <b>{{ errorCount }}</b></span>
      </div>

      <div class="preview error-note wf-list-err" v-if="listErr">
        <span>工作流列表加载失败：{{ listErr }}</span>
        <button type="button" class="ghost sm" @click="refreshList(true)">重试</button>
      </div>

      <a-card class="mes-card wf-card" :bordered="false">
        <div class="card-head wf-card-head">
          <h2>工作流定义 <span class="count">{{ rows.length }}</span></h2>
        </div>

        <a-table
          class="wf-table"
          :columns="columns"
          :data-source="rows"
          :loading="loading && !rows.length"
          :pagination="false"
          row-key="id"
          :row-class-name="rowClassName"
          :custom-row="customRow"
          v-model:expanded-row-keys="expandedKeys"
          :scroll="{ x: 1020 }"
          @expand="onExpand"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'name'">
              <div class="wf-name-cell">
                <button type="button" class="wf-name-link" :title="'编辑 ' + (record.name || record.id)" @click.stop="goEdit(record)">
                  {{ record.name || '（未命名工作流）' }}
                </button>
                <div class="wf-name-sub">
                  <span class="mono">{{ record.id }}</span>
                  <span v-if="record.updatedAt"> · 更新 {{ fmtWhen(record.updatedAt) }}</span>
                </div>
              </div>
            </template>

            <template v-else-if="column.key === 'input'">
              <span class="wf-inp-text" :title="record.inputSummary || ''">{{ record.inputSummary || '未配置入参' }}</span>
            </template>

            <template v-else-if="column.key === 'counts'">
              <span class="wf-counts">
                <span><b>{{ record.conditionCount }}</b> 条件</span>
                <span class="wf-count-sep">·</span>
                <span><b>{{ record.taskCount }}</b> 任务</span>
              </span>
            </template>

            <template v-else-if="column.key === 'interval'">
              <span class="wf-interval">
                <b>{{ record.intervalTicks }}</b> tick
                <span class="wf-interval-sec" v-if="record.intervalTicks > 0">{{ intervalSeconds(record.intervalTicks) }}</span>
              </span>
            </template>

            <template v-else-if="column.key === 'enabled'">
              <span class="pill sm" :class="record.enabled ? 'ok' : 'muted'">{{ record.enabled ? '启用' : '停用' }}</span>
            </template>

            <template v-else-if="column.key === 'runtime'">
              <span class="wf-runtime">
                <span class="wf-rt-item" :class="{ 'is-zero': !record.matchedCount }">监控 <b>{{ record.matchedCount }}</b></span>
                <span class="wf-rt-sep">·</span>
                <span class="wf-rt-item" :class="record.activeRuns > 0 ? 'is-run' : 'is-zero'">运行中 <b>{{ record.activeRuns }}</b></span>
              </span>
            </template>

            <template v-else-if="column.key === 'lastError'">
              <span v-if="record.lastError" class="wf-last-error" :title="record.lastError">{{ record.lastError }}</span>
              <span v-else class="muted">—</span>
            </template>

            <template v-else-if="column.key === 'actions'">
              <div class="wf-actions">
                <button type="button" class="ghost sm" :title="'编辑 ' + (record.name || record.id)" @click.stop="goEdit(record)">编辑</button>
                <button
                  type="button"
                  class="ghost sm"
                  :disabled="!!busyIds[record.id]"
                  :title="record.enabled ? '停用后停止监控与自动开单' : '启用后开始监控匹配机器'"
                  @click.stop="toggleEnabled(record)"
                >{{ record.enabled ? '停用' : '启用' }}</button>
                <button
                  type="button"
                  class="danger sm"
                  :disabled="!!busyIds[record.id]"
                  :title="'删除工作流 ' + (record.name || record.id)"
                  @click.stop="deleteRow(record)"
                >删除</button>
              </div>
            </template>
          </template>

          <template #expandedRowRender="{ record }">
            <div class="wf-detail">
              <div class="wf-detail-grid">
                <!-- watcher 列表 -->
                <div class="wf-detail-block">
                  <div class="wf-detail-title">
                    <span>监控实例</span>
                    <span class="count">{{ watcherList(record.id).length }}</span>
                    <span class="wf-detail-at" v-if="inst(record.id) && inst(record.id).at">采样 {{ fmtClock(inst(record.id).at) }}</span>
                    <button type="button" class="ghost sm wf-detail-refresh" :disabled="!!(inst(record.id) && inst(record.id).loading)" @click="loadInstances(record.id)">
                      {{ inst(record.id) && inst(record.id).loading ? '刷新中…' : '刷新实例' }}
                    </button>
                  </div>
                  <div class="preview error-note wf-detail-err" v-if="inst(record.id) && inst(record.id).error">
                    实例加载失败：{{ inst(record.id).error }}
                  </div>
                  <div class="wf-watchers" v-if="watcherList(record.id).length">
                    <div
                      class="wf-watcher"
                      v-for="(w, wi) in watcherList(record.id)"
                      :key="(w.targetName || 'target') + '|' + w.dim + '|' + w.x + '|' + w.y + '|' + w.z + '|' + wi"
                    >
                      <div class="wf-watcher-main">
                        <span class="pill sm" :class="watcherTone(w.state)">{{ w.state || '?' }}</span>
                        <b class="wf-watcher-name">{{ w.targetName || '未命名目标' }}</b>
                        <span class="wf-coord mono">dim {{ w.dim }} · ({{ w.x }}, {{ w.y }}, {{ w.z }})</span>
                      </div>
                      <div class="wf-watcher-sub">
                        <span v-if="w.activeRunId">在制工单 <span class="mono" :title="w.activeRunId">#{{ shortId(w.activeRunId) }}</span></span>
                        <span v-if="w.lastCheckAt">最近检查 {{ fmtClock(w.lastCheckAt) }}</span>
                        <span class="wf-watcher-err" v-if="w.lastError">最近错误：{{ w.lastError }}</span>
                      </div>
                    </div>
                  </div>
                  <div class="wf-detail-empty" v-else-if="!inst(record.id) || (!inst(record.id).loading && !inst(record.id).error)">
                    无匹配机器
                  </div>
                  <div class="wf-detail-empty" v-else-if="inst(record.id) && inst(record.id).loading">正在加载监控实例…</div>
                </div>

                <!-- 最近工单 -->
                <div class="wf-detail-block">
                  <div class="wf-detail-title">
                    <span>最近工单</span>
                    <span class="count">{{ runList(record.id).length }}</span>
                    <button type="button" class="ghost sm wf-detail-refresh" @click="goJobs">去工单页 →</button>
                  </div>
                  <div class="wf-runs" v-if="runList(record.id).length">
                    <div class="wf-run" v-for="run in runList(record.id).slice(0, 5)" :key="run.id">
                      <div class="wf-run-top">
                        <span class="pill sm" :class="runnerTone(run.state)">{{ run.state || '?' }}</span>
                        <b class="wf-run-title">{{ run.title || run.id }}</b>
                        <button v-if="runCancelable(run)" type="button" class="ghost sm wf-run-cancel"
                                style="margin-left:auto"
                                :disabled="!!runBusy[run.id]" :title="'取消工单 ' + (run.title || run.id)"
                                @click.stop="cancelWorkflowRun(record, run)">{{ runBusy[run.id] ? '取消中…' : '取消' }}</button>
                      </div>
                      <div class="wf-run-meta">
                        <span v-if="run.tasks && run.tasks.length">任务 {{ runDone(run) }} / {{ run.tasks.length }}</span>
                        <span v-if="run.updatedAt">更新 {{ fmtWhen(run.updatedAt) }}</span>
                        <span class="mono" v-if="run.id" :title="run.id">#{{ shortId(run.id) }}</span>
                      </div>
                      <div class="wf-run-tasks" v-if="run.tasks && run.tasks.length">
                        <span class="wf-run-task" v-for="(t, ti) in run.tasks" :key="ti">
                          <i class="wf-run-task-state" :class="runnerTone(t.state)">{{ t.state || '?' }}</i>
                          {{ t.title || taskTitle(t.kind) }}
                        </span>
                      </div>
                      <div class="wf-run-err" v-if="run.lastError">最近错误：{{ run.lastError }}</div>
                    </div>
                    <div class="wf-more" v-if="runList(record.id).length > 5">共 {{ runList(record.id).length }} 条</div>
                  </div>
                  <div class="wf-detail-empty" v-else-if="!inst(record.id) || (!inst(record.id).loading && !inst(record.id).error)">
                    暂无工单
                  </div>
                  <div class="wf-detail-empty" v-else-if="inst(record.id) && inst(record.id).loading">正在加载最近工单…</div>
                  <div class="wf-detail-err" v-if="inst(record.id) && inst(record.id).error">
                    <button type="button" class="ghost sm" @click="loadInstances(record.id)">重新加载实例</button>
                  </div>
                </div>
              </div>
            </div>
          </template>

          <template #emptyText>
            <div class="wf-empty">
              <div class="wf-empty-ico" aria-hidden="true">⑂</div>
              <div class="wf-empty-title">{{ listErr ? '工作流没有加载出来' : '还没有工作流' }}</div>
              <button type="button" class="primary" @click="createWorkflow">＋ 新建工作流</button>
            </div>
          </template>
        </a-table>
      </a-card>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import WorkflowGraphEditor from '../components/WorkflowGraphEditor.vue';

const route = useRoute();
const router = useRouter();
const isEditing = computed(() => route.name === 'workflow-edit');

const rows = ref([]);
const listErr = ref('');
const loading = ref(false);
const sampledAt = ref(0);
const expandedKeys = ref([]);
const instances = reactive({});
const busyIds = reactive({});
const runBusy = reactive({});
let pollTimer = null;

const columns = [
  { key: 'name', title: '名称', dataIndex: 'name', width: 178 },
  { key: 'input', title: '入参摘要', dataIndex: 'inputSummary', width: 150 },
  { key: 'counts', title: '条件数 · 任务数', width: 106 },
  { key: 'interval', title: '间隔', width: 72 },
  { key: 'enabled', title: '启用', width: 58 },
  { key: 'runtime', title: '监控中 · 运行中', width: 108 },
  { key: 'lastError', title: '最近错误', width: 126 },
  { key: 'actions', title: '操作', width: 174 },
];

const enabledCount = computed(() => rows.value.filter((r) => r.enabled).length);
const totalMatched = computed(() => rows.value.reduce((a, r) => a + (Number(r.matchedCount) || 0), 0));
const totalRuns = computed(() => rows.value.reduce((a, r) => a + (Number(r.activeRuns) || 0), 0));
const errorCount = computed(() => rows.value.filter((r) => !!r.lastError).length);
const sampledText = computed(() => (sampledAt.value ? '采样 ' + fmtClock(sampledAt.value) : ''));

function rts() {
  const r = typeof window !== 'undefined' ? window.__rts : null;
  return r && typeof r.tool === 'function' ? r : null;
}
function notify(msg, isErr) {
  const r = typeof window !== 'undefined' ? window.__rts : null;
  try {
    if (r && typeof r.toast === 'function') r.toast(msg, !!isErr);
  } catch (e) { /* ignore */ }
}
function errText(e) {
  return String((e && e.message) || e || '未知错误');
}
// main.js 是先 mount 再 await import('../app.js')，所以深链进入 /workflows 时
// window.__rts 可能还没挂上；等桥就绪（最多 6 秒）而不是立刻报错。
function waitForRts(timeoutMs) {
  return new Promise((resolve) => {
    if (rts()) { resolve(rts()); return; }
    const start = Date.now();
    const timer = setInterval(() => {
      if (rts()) { clearInterval(timer); resolve(rts()); return; }
      if (Date.now() - start >= timeoutMs) { clearInterval(timer); resolve(null); }
    }, 100);
  });
}
async function callTool(name, args) {
  let r = rts();
  if (!r) r = await waitForRts(6000);
  if (!r) throw new Error('RTS 桥未就绪（window.__rts.tool 不可用）');
  return await r.tool(name, args);
}
async function askConfirm(title, message, opts) {
  if (typeof window !== 'undefined' && typeof window.__rtsConfirm === 'function') {
    try { return await window.__rtsConfirm(title, message, opts); } catch (e) { /* fallthrough */ }
  }
  try { return typeof window !== 'undefined' ? window.confirm(message) : false; } catch (e) { return false; }
}

function normalizeRow(w) {
  const o = w && typeof w === 'object' ? w : {};
  return {
    ...o,
    id: String(o.id == null ? '' : o.id),
    name: o.name != null ? String(o.name) : '',
    enabled: !!o.enabled,
    inputSummary: o.inputSummary != null ? String(o.inputSummary) : '',
    intervalTicks: Number(o.intervalTicks) || 0,
    conditionCount: Number(o.conditionCount) || 0,
    taskCount: Number(o.taskCount) || 0,
    matchedCount: Number(o.matchedCount) || 0,
    activeRuns: Number(o.activeRuns) || 0,
    lastError: o.lastError != null ? String(o.lastError) : '',
    updatedAt: o.updatedAt != null ? o.updatedAt : null,
  };
}

async function refreshList(force) {
  if (loading.value) return;
  loading.value = true;
  try {
    const r = await callTool('autobuild_workflow_list', {});
    if (r && r.ok === false) throw new Error(r.error || '工作流列表加载失败');
    const list = r && Array.isArray(r.workflows) ? r.workflows : [];
    rows.value = list.map(normalizeRow);
    listErr.value = '';
    sampledAt.value = Date.now();
    // 展开中的行：实例同步刷新；已被删掉的行收起
    const ids = new Set(rows.value.map((x) => x.id));
    const kept = expandedKeys.value.filter((id) => ids.has(id));
    if (kept.length !== expandedKeys.value.length) expandedKeys.value = kept;
    for (const id of kept) refreshInstances(id, true);
  } catch (e) {
    listErr.value = errText(e);
  } finally {
    loading.value = false;
  }
}

function inst(id) {
  return instances[id] || null;
}
function watcherList(id) {
  const x = instances[id];
  return x && Array.isArray(x.watchers) ? x.watchers : [];
}
function runList(id) {
  const x = instances[id];
  return x && Array.isArray(x.runs) ? x.runs : [];
}

async function refreshInstances(id, silent) {
  if (!id) return;
  const cur = instances[id];
  if (cur && cur.loading) return;
  instances[id] = { ...(cur || { watchers: [], runs: [] }), loading: true, error: '' };
  try {
    const r = await callTool('autobuild_workflow_instances', { id });
    if (r && r.ok === false) throw new Error(r.error || '实例加载失败');
    instances[id] = {
      loading: false,
      error: '',
      at: Date.now(),
      watchers: Array.isArray(r && r.watchers) ? r.watchers : [],
      runs: Array.isArray(r && r.runs) ? r.runs : [],
    };
  } catch (e) {
    const prev = instances[id] || {};
    instances[id] = {
      ...prev,
      loading: false,
      error: errText(e),
      at: Date.now(),
      watchers: Array.isArray(prev.watchers) ? prev.watchers : [],
      runs: Array.isArray(prev.runs) ? prev.runs : [],
    };
  }
}
function loadInstances(id) {
  return refreshInstances(id, false);
}

function onExpand(expanded, record) {
  if (expanded && record && record.id) loadInstances(record.id);
}

function rowClassName(record) {
  return 'wf-row' + (record && record.lastError ? ' has-error' : '');
}
function customRow(record) {
  return {
    onClick: (event) => {
      const t = event && event.target;
      if (t && typeof t.closest === 'function' && t.closest('button, a, input, textarea, select, .ant-table-row-expand-icon, .ant-table-row-expand-icon-cell, .ant-table-row-expand-icon-spaced')) return;
      goEdit(record);
    },
  };
}

function goEdit(record) {
  if (!record || !record.id) return;
  router.push({ name: 'workflow-edit', params: { id: record.id } });
}
function createWorkflow() {
  router.push({ name: 'workflow-edit', params: { id: 'new' } });
}
function goJobs() {
  router.push('/jobs');
}

async function toggleEnabled(record) {
  if (!record || !record.id || busyIds[record.id]) return;
  const target = !record.enabled;
  busyIds[record.id] = true;
  try {
    const r = await callTool('autobuild_workflow_enable', { id: record.id, enabled: target });
    if (r && r.ok === false) throw new Error(r.error || '切换启用状态失败');
    notify((target ? '已启用工作流：' : '已停用工作流：') + (record.name || record.id), false);
    await refreshList(true);
  } catch (e) {
    notify('切换启用状态失败：' + errText(e), true);
  } finally {
    delete busyIds[record.id];
  }
}

async function deleteRow(record) {
  if (!record || !record.id || busyIds[record.id]) return;
  const name = record.name || record.id;
  const yes = await askConfirm(
    '删除工作流',
    '确定删除工作流「' + name + '」？\n\n它的 watcher 会停止；已生成的工单不会被删除。此操作不可恢复。',
    { okText: '删除' }
  );
  if (!yes) return;
  busyIds[record.id] = true;
  try {
    const r = await callTool('autobuild_workflow_delete', { id: record.id });
    if (r && r.ok === false) throw new Error(r.error || '删除工作流失败');
    notify('已删除工作流：' + name, false);
    expandedKeys.value = expandedKeys.value.filter((id) => id !== record.id);
    delete instances[record.id];
    await refreshList(true);
  } catch (e) {
    notify('删除工作流失败：' + errText(e), true);
  } finally {
    delete busyIds[record.id];
  }
}

function runCancelable(run) {
  const s = String((run && run.state) || '').toUpperCase();
  return !!run && !!run.id && s !== 'DONE' && s !== 'CANCELLED' && s !== 'FAILED' && s !== 'SKIPPED';
}
async function cancelWorkflowRun(record, run) {
  if (!runCancelable(run) || runBusy[run.id]) return;
  runBusy[run.id] = true;
  try {
    const r = await callTool('autobuild_workflow_cancel', { runId: run.id });
    if (r && r.ok === false) throw new Error(r.error || '取消工单失败');
    notify('已取消工单：' + (run.title || run.id), false);
    if (record && record.id) await refreshInstances(record.id, true);
    await refreshList(true);
  } catch (e) {
    notify('取消工单失败：' + errText(e), true);
  } finally {
    delete runBusy[run.id];
  }
}

/* ---------------------------------------------------------------- 展示辅助 */
function fmtClock(v) {
  const d = v instanceof Date ? v : new Date(Number(v));
  if (isNaN(d.getTime())) return '';
  const p = (n) => (n < 10 ? '0' : '') + n;
  return p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
}
function fmtWhen(v) {
  if (v == null || v === '') return '—';
  const d = (typeof v === 'number' || /^\d+$/.test(String(v))) ? new Date(Number(v)) : new Date(String(v));
  if (isNaN(d.getTime())) return String(v);
  const p = (n) => (n < 10 ? '0' : '') + n;
  return (d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
}
function intervalSeconds(ticks) {
  const n = Number(ticks) || 0;
  if (n <= 0) return '';
  const s = n / 20;
  return '≈ ' + (Number.isInteger(s) ? String(s) : s.toFixed(1)) + ' 秒';
}
function shortId(id) {
  const s = String(id == null ? '' : id);
  return s.length > 14 ? s.slice(0, 6) + '…' + s.slice(-4) : s;
}
function runnerTone(state) {
  const s = String(state || '').toUpperCase();
  if (s === 'DONE') return 'ok';
  if (s === 'ACTIVE' || s === 'RUNNING') return 'accent';
  if (s === 'QUEUED' || s === 'PENDING' || s === 'BLOCKED' || s === 'PAUSED' || s === 'WAITING') return 'warn';
  if (s === 'FAILED' || s === 'BROKEN' || s === 'ERROR') return 'err';
  return 'muted';
}
function watcherTone(state) {
  const s = String(state || '').toUpperCase();
  if (s === 'ACTIVE' || s === 'READY' || s === 'OK' || s === 'RUNNING' || s === 'WATCHING') return 'ok';
  if (s === 'ERROR' || s === 'INVALID' || s === 'FAILED' || s === 'BROKEN') return 'err';
  if (s === 'SLEEPING' || s === 'WAITING' || s === 'MISSING' || s === 'NOT_LOADED' || s === 'PAUSED' || s === 'SUSPENDED') return 'warn';
  return 'muted';
}
function runDone(run) {
  const tasks = run && Array.isArray(run.tasks) ? run.tasks : [];
  return tasks.filter((t) => String((t && t.state) || '').toUpperCase() === 'DONE').length;
}
function taskTitle(kind) {
  const map = { FILL_WATER: '补水', CLEAR_ASH: '清灰', REFUEL: '补煤' };
  return map[kind] || kind || '任务';
}

watch(
  () => route.name,
  (name) => {
    if (name === 'workflows') refreshList(true);
  }
);

onMounted(() => {
  if (route.name === 'workflows') refreshList();
  pollTimer = setInterval(() => {
    if (route.name === 'workflows') refreshList();
  }, 2500);
});
onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer);
  pollTimer = null;
});
</script>
