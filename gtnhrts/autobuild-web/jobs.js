/* v1 第一阶段：工单 / 任务中心 —— Vue 3（本地 vendor，无构建；页面第一个用框架的 tab）
 *
 * 数据来自 window.__rts.tool('autobuild_jobs_status', {})（只读聚合 RTS 域 + runtime 遥测）。
 * 模板在 index.html 的 #jobsApp（in-DOM template）；这里只管状态与取数。
 * 新页面都按这个方式写：Vue 响应式 + computed 派生视图，不再手写 DOM 拼接。
 */
(() => {
  'use strict';
  const TERMINAL = new Set(['DONE', 'FAILED', 'CANCELLED', 'STOPPED']);
  const CURRENT_STATES = ['ACTIVE', 'PAUSED', 'DEGRADED', 'BROKEN'];
  const HISTORY_STATES = ['DONE', 'FAILED', 'CANCELLED', 'STOPPED'];

  if (typeof Vue === 'undefined') {
    const box = document.getElementById('jobsApp');
    if (box) {
      box.removeAttribute('v-cloak');
      box.textContent = 'Vue 没加载到（vendor/vue.global.prod.js 缺失）';
    }
    return;
  }

  const app = Vue.createApp({
    data() {
      return {
        snap: null,
        err: '',
        loading: false,
        view: 'current',        // 'current' = 当前工单（非终态） | 'history' = 历史工单（终态归档）
        stateFilter: '',
        templateFilter: '',
        searchQuery: '',
        sortMode: 'recent',     // 'recent' 最近更新在前 | 'oldest' 最早更新在前
        expanded: {},           // 历史工单表格当前展开的任务 id
        // 合成树工单（S2）：下单时缓存的编号任务列表。工具缺失时整块隐藏，不影响原工单页。
        craftOrders: [],
        mesPlans: {},
        mesSource: '',
        mesState: 'open',
        mesTypes: {'':'全部工单', CRAFT:'合成', BUILD:'建设', WORKFLOW:'工作流'},
        mesStates: {'':'全部状态', open:'未结束', ARCHIVED:'旧版归档', QUEUED:'等待执行', CHECKING:'预检中', RUNNING:'执行中',
          BLOCKED:'阻塞', PAUSED:'暂停', FAILED:'失败', DONE:'已完成', CANCELLED:'已取消'},
        craftOrdersSeen: false, // 本页收到过 autobuild_craftorder_status 的成功响应（空列表也显示区块）
        craftOrdersErr: '',
        craftOrderMissing: false, // 后端还没有这个工具（未知工具）→ 静默隐藏
        craftOrderLoading: false,
        craftOrderLastTry: 0,
        craftOrderBusy: {},     // 正在调用 cancel 的工单 id → true
        craftOrdersAt: 0,       // 最近一次成功采样时间（ms）
      };
    },
    computed: {
      runtime() { return (this.snap && this.snap.runtime) || null; },
      gate() { return (this.snap && this.snap.workflowGate) || null; },
      gateLabel() {
        const g = this.gate;
        if (!g) return '工单门控 …';
        const label = g.modeLabel || ({ auto: '自动', on: '开', off: '关' }[g.mode] || g.mode);
        return '工单执行：' + label;
      },
      gateTone() {
        const g = this.gate;
        if (!g) return 'muted';
        if (g.mode === 'off') return 'err';
        if (g.mode === 'on') return 'ok';
        return g.allowed ? 'ok' : 'warn';
      },
      gateText() {
        const g = this.gate;
        if (!g) return '还没有收到门控状态（autobuild_jobs_status.workflowGate）';
        let s = '';
        if (g.mode === 'auto') {
          const got = Number(g.idleForMs || 0) / 1000;
          const req = Number(g.requiredIdleMs || 0) / 1000;
          s += g.allowed
            ? '已空闲 ' + got.toFixed(1) + ' 秒，可执行（门槛 ' + req.toFixed(0) + ' 秒）'
            : '等待空闲 ' + Math.max(0, req - got).toFixed(1) + ' 秒（已空闲 ' + got.toFixed(1) + ' / ' + req.toFixed(0) + ' 秒）';
          if (Number(g.interruptLevel || 0) > 0) s += ' · 已被 WASD/空格 打断 ' + g.interruptLevel + ' 次';
        } else if (g.mode === 'on') {
          s += '工单优先：不等用户空闲，按既有调度执行';
        } else if (g.mode === 'off') {
          s += '所有工单暂停执行（永不执行工单）';
        } else {
          s += String(g.reason || '');
        }
        if (Number(g.inFlight || 0) > 0) s += ' · 在途 ' + g.inFlight;
        return s;
      },
      sourceErrors() { return (this.snap && this.snap.sourceErrors) || []; },
      allOrders() { return (this.snap && this.snap.orders) || []; },
      currentOrdersAll() { return this.allOrders.filter((o) => !TERMINAL.has(o.state)); },
      historyOrdersAll() { return this.allOrders.filter((o) => TERMINAL.has(o.state)); },
      currentCount() { return this.currentOrdersAll.length; },
      historyCount() { return this.historyOrdersAll.length; },
      stateOptions() {
        const states = this.view === 'current' ? CURRENT_STATES : HISTORY_STATES;
        return [{ value: '', label: '全部状态' }].concat(states.map((s) => ({ value: s, label: s })));
      },
      templateOptions() {
        const seen = {};
        for (const o of this.allOrders) if (o.template) seen[o.template] = 1;
        return [{ value: '', label: '全部类型' }].concat(Object.keys(seen).sort().map((t) => ({ value: t, label: t })));
      },
      stateCountMap() {
        const s = (this.snap && this.snap.summary) || {};
        if (s.ordersByState) return s.ordersByState;
        const m = {};
        for (const o of this.allOrders) m[o.state] = (m[o.state] || 0) + 1;
        return m;
      },
      stateChips() {
        const by = this.stateCountMap;
        const states = this.view === 'current' ? CURRENT_STATES : HISTORY_STATES;
        return states.map((s) => ({ state: s, count: by[s] || 0 }))
          .filter((x) => x.count > 0 || x.state === this.stateFilter);
      },
      currentOrders() {
        return this.currentOrdersAll.filter((o) => {
          if (this.stateFilter && o.state !== this.stateFilter) return false;
          if (this.templateFilter && o.template !== this.templateFilter) return false;
          return true;
        });
      },
      historyOrders() {
        const q = this.searchQuery.trim().toLowerCase();
        const list = this.historyOrdersAll.filter((o) => {
          if (this.stateFilter && o.state !== this.stateFilter) return false;
          if (this.templateFilter && o.template !== this.templateFilter) return false;
          if (!q) return true;
          return [o.title, o.goal, o.id, o.source, o.template].filter(Boolean).join(' ').toLowerCase().indexOf(q) >= 0;
        });
        const ts = (o) => Number(o.updatedAt || o.createdAt || 0);
        list.sort((a, b) => (this.sortMode === 'oldest' ? ts(a) - ts(b) : ts(b) - ts(a)));
        return list;
      },
      kpi() {
        const by = this.stateCountMap;
        const n = (...ss) => ss.reduce((a, s) => a + (by[s] || 0), 0);
        return [
          { key: 'active', label: '进行中', value: n('ACTIVE'), hint: 'ACTIVE', tone: 'accent' },
          { key: 'blocked', label: '阻塞 / 降级', value: n('PAUSED', 'DEGRADED', 'BROKEN'), hint: 'PAUSED · DEGRADED · BROKEN', tone: 'warn' },
          { key: 'done', label: '已完成', value: n('DONE'), hint: 'DONE', tone: 'ok' },
          { key: 'failed', label: '失败', value: n('FAILED'), hint: 'FAILED', tone: 'err' },
          { key: 'cancelled', label: '已取消', value: n('CANCELLED', 'STOPPED'), hint: 'CANCELLED · STOPPED', tone: 'muted' },
        ];
      },
      summaryLine() {
        const s = (this.snap && this.snap.summary) || {};
        return '工单 ' + (s.orders || 0) + ' · 任务 ' + (s.tasks || 0);
      },
      sampledLine() {
        return this.snap && this.snap.sampledAt
          ? ('采样 ' + new Date(this.snap.sampledAt).toLocaleTimeString())
          : '';
      },
      runtimeHeadline() {
        const rt = this.runtime;
        if (!rt || rt.error) return '';
        if (rt.taskReport && rt.taskReport.state) {
          return rt.taskReport.state + (rt.taskReport.task ? ' · ' + rt.taskReport.task : '');
        }
        if (rt.activeJob) return '合成 ' + rt.activeJob.state;
        return '';
      },
      reportLine() {
        const r = (this.runtime && this.runtime.taskReport) || {};
        return [r.state, r.task, r.step].filter(Boolean).join(' · ');
      },
      jobLine() {
        const j = (this.runtime && this.runtime.activeJob) || {};
        return [j.state, j.target, j.targetCount != null ? '× ' + j.targetCount : '']
          .filter((x) => x != null && x !== '')
          .join(' · ');
      },
      stageLine() {
        const j = (this.runtime && this.runtime.activeJob) || {};
        let s = (j.completedStages || 0) + '/' + (j.stageCount || 0);
        if (j.stageIndex != null) s += '（当前 #' + j.stageIndex + '）';
        return s;
      },
      projectionLine() {
        const p = this.runtime && this.runtime.activeProjection;
        if (!p) return '';
        return [p.label, '@ ' + this.posText(p.pos), p.status, p.detail].filter(Boolean).join(' · ');
      },
      demolitionLine() {
        const d = this.runtime && this.runtime.activeDemolition;
        if (!d) return '';
        return [d.label, '@ ' + this.posText(d.pos), d.status, d.detail].filter(Boolean).join(' · ');
      },
      maintenanceLine() {
        const m = this.runtime && this.runtime.activeMaintenance;
        if (!m) return '';
        return [m.mode, m.watchId, m.statusText, m.failureReason].filter(Boolean).join(' · ');
      },
      mesVisible() {
        return this.craftOrders.filter(o => (!this.mesSource || this.mesSource === o.source) &&
          (!this.mesState || this.mesState === o.phase || (this.mesState === 'open' && !o.archived && !['DONE','CANCELLED'].includes(o.state))));
      },
      showCraftOrders() {
        // 工具不存在 → 不显示；工具存在（收到过成功响应 / 有数据 / 有非「未知工具」错误）才显示。
        return !this.craftOrderMissing
          && (this.craftOrdersSeen || this.craftOrders.length > 0 || !!this.craftOrdersErr);
      },
      craftOrdersSampledLine() {
        return this.craftOrdersAt ? '采样 ' + new Date(this.craftOrdersAt).toLocaleTimeString() : '';
      },
    },
    methods: {
      tone(state) {
        if (state === 'DONE' || state === 'ACTIVE') return 'ok';
        if (state === 'RUNNING') return 'accent';
        if (state === 'PAUSED' || state === 'DEGRADED' || state === 'BLOCKED'
          || state === 'QUEUED' || state === 'PLANNING') return 'warn';
        if (state === 'FAILED' || state === 'BROKEN' || state === 'CANCELLED' || state === 'STOPPED') return 'err';
        return '';
      },
      posText(p) {
        return p && p.x != null ? (p.x + ', ' + p.y + ', ' + p.z) : '?';
      },
      setView(v) {
        if (this.view === v) return;
        this.view = v;
        this.stateFilter = '';
        this.templateFilter = '';
        this.searchQuery = '';
      },
      toggleState(s) {
        this.stateFilter = this.stateFilter === s ? '' : s;
      },
      toggleExpand(id) {
        this.expanded[id] = !this.expanded[id];
      },
      fmtTime(ts) {
        if (ts == null) return '—';
        const d = new Date(Number(ts));
        if (isNaN(d.getTime())) return '—';
        const p = (n) => (n < 10 ? '0' : '') + n;
        return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
      },
      pct(t) {
        const total = Number(t && t.progressTotal) || 0;
        if (total <= 0) return 0;
        return Math.max(0, Math.min(100, Math.round((100 * (Number(t.progressDone) || 0)) / total)));
      },
      async refresh() {
        if (this.loading) return;
        const rts = window.__rts;
        if (!rts || !rts.tool) return;
        this.loading = true;
        try {
          this.snap = await rts.tool('autobuild_jobs_status', {});
          this.err = '';
        } catch (e) {
          this.err = String(e.message || e);
        } finally {
          this.loading = false;
        }
      },

      // ---------------------------------------------------------------- 合成树工单（S2）
      refreshAll() {
        this.refresh();
        this.refreshCraftOrders(true);
      },
      craftOrderTone(state) {
        const s = String(state || '').toUpperCase();
        if (s === 'DONE') return 'ok';
        if (s === 'ACTIVE' || s === 'RUNNING') return 'accent';
        if (s === 'BLOCKED' || s === 'PAUSED') return 'warn';
        if (s === 'FAILED') return 'err';
        if (s === 'PENDING' || s === 'SKIPPED' || s === 'CANCELLED' || s === 'STOPPED') return 'muted';
        return '';
      },
      craftOrderTasks(o) {
        // 注意：保持后端给的数组顺序（= 执行顺序）。插入的修复任务会用更大的编号插在前面，
        // 所以编号不保证递增，绝不能按 seq 重排。
        return o && Array.isArray(o.tasks) ? o.tasks : [];
      },
      craftOrderPointer(o) {
        if (!o) return -1;
        const raw = o.pointer != null ? o.pointer : o.pointerTaskId;
        const n = Number(raw);
        return Number.isFinite(n) ? n : -1;
      },
      craftOrderPct(o) {
        if (!o) return 0;
        const tasks = this.craftOrderTasks(o);
        const total = tasks.length;
        const state = String(o.state || '').toUpperCase();
        if (!total) return state === 'DONE' ? 100 : 0;
        if (state === 'DONE') return 100;
        // 进度条按「已完成任务数 / 任务总数」；指针（seq）只用于文字里的「当前 #N」，
        // 因为同号修复 / 插入任务后编号可能跳号，不能直接拿 seq 当完成比例。
        const done = tasks.filter((t) => String((t && t.state) || '').toUpperCase() === 'DONE').length;
        return Math.round((100 * Math.min(done, total)) / total);
      },
      craftOrderProgressLabel(o) {
        if (!o) return '';
        const tasks = this.craftOrderTasks(o);
        const total = tasks.length;
        const done = tasks.filter((t) => String((t && t.state) || '').toUpperCase() === 'DONE').length;
        const state = String(o.state || '').toUpperCase();
        const ptr = this.craftOrderPointer(o);
        if (state === 'DONE') return '全部完成 / 共 ' + total + ' 条任务';
        if (state === 'CANCELLED') return '已取消 · 完成 ' + done + ' / ' + total;
        if (state === 'PAUSED') return '已暂停' + (ptr > 0 ? '于 #' + ptr : '') + ' / 共 ' + total + ' 条任务' + (done ? '（已完成 ' + done + '）' : '');
        if (ptr > 0) {
          const prefix = state === 'BLOCKED' ? '阻塞于 #' : (state === 'FAILED' ? '失败于 #' : '当前 #');
          return prefix + ptr + ' / 共 ' + total + ' 条任务' + (done ? '（已完成 ' + done + '）' : '');
        }
        return '等待开始 / 共 ' + total + ' 条任务' + (done ? '（已完成 ' + done + '）' : '');
      },
      craftOrderFallbackTitle(o) {
        const name = (o && (o.targetName || o.targetItemKey)) || '目标';
        const n = o && o.targetCount != null ? ' ×' + o.targetCount : '';
        return '合成 ' + name + n;
      },
      craftOrderTaskTitle(t) {
        if (!t) return '';
        if (t.title) return t.title;
        const kind = String(t.kind || '').toUpperCase();
        if (kind === 'PLACE') return '放置 ' + (t.machineName || t.machineId || '机器');
        const name = t.itemName || t.itemKey || '物品';
        return (kind === 'CRAFT' ? '合成 ' : '') + name + (t.count != null ? ' ×' + t.count : '');
      },
      craftOrderCancelable(o) {
        return o.id && !o.archived && !['DONE','CANCELLED'].includes(o.state);
      },
      craftOrderPausable(o) {
        return o.id && ['ACTIVE','QUEUED','RUNNING'].includes(o.state);
      },
      craftOrderResumable(o) {
        const s = String((o && o.state) || '').toUpperCase();
        return !!(o && o.id) && s === 'PAUSED';
      },
      craftOrderDeletable(o) {
        const s = String((o && o.state) || '').toUpperCase();
        return !!(o && o.id) && (o.archived || ['DONE','CANCELLED'].includes(s));
      },
      isCurrentCraftTask(o, t) {
        const s = String((o && o.state) || '').toUpperCase();
        return !!t && !o.archived && ['ACTIVE','RUNNING','BLOCKED','PAUSED','FAILED'].includes(s) && Number(t.seq) === this.craftOrderPointer(o);
      },
      shortId(id) {
        const s = String(id == null ? '' : id);
        return s.length > 10 ? s.slice(0, 8) + '…' : s;
      },
      fmtWhen(v) {
        // createdAt / updatedAt / history.at 可能是 ISO 字符串或 long ms。
        if (v == null || v === '') return '—';
        const d = (typeof v === 'number' || /^\d+$/.test(String(v))) ? new Date(Number(v)) : new Date(String(v));
        if (isNaN(d.getTime())) return String(v);
        const p = (n) => (n < 10 ? '0' : '') + n;
        return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' '
          + p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
      },
      isMissingCraftOrderTool(e) {
        const msg = String((e && e.message) || e || '');
        return /未知工具|unknown tool|no such tool|not registered|未注册/i.test(msg);
      },
      notify(msg, isErr) {
        const rts = window.__rts;
        if (rts && typeof rts.toast === 'function') rts.toast(msg, !!isErr);
      },
      async refreshCraftOrders(force) {
        if (this.craftOrderLoading) return;
        const now = Date.now();
        // 工具缺失时降到 ~10s 重试一次（lead 热载 / 重部署后能自动出现），工单页其余请求不受影响。
        if (!force && this.craftOrderMissing && now - this.craftOrderLastTry < 10000) return;
        const rts = window.__rts;
        if (!rts || typeof rts.tool !== 'function') {
          this.craftOrderMissing = true;
          return;
        }
        this.craftOrderLastTry = now;
        this.craftOrderLoading = true;
        try {
          const r = await rts.tool('autobuild_craftorder_status', {mes:true});
          if (r && r.ok === false) throw new Error(r.error || 'autobuild_craftorder_status 失败');
          const ordinary = Array.isArray(r.orders) ? r.orders : [];
          const workflow = (r.workflow || []).map(o => ({
            ...o, pointer: o.tasks.findIndex(t => !['DONE','SKIPPED'].includes(t.state)) + 1,
            tasks: o.tasks.map((t,i) => ({...t,seq:i+1})),
          }));
          this.craftOrders = [...ordinary, ...workflow];
          this.craftOrdersSeen = true;
          this.craftOrderMissing = false;
          this.craftOrdersErr = '';
          this.craftOrdersAt = Date.now();
        } catch (e) {
          if (this.isMissingCraftOrderTool(e)) {
            // 后端尚未注册该工具：静默隐藏整个区块（不打扰原工单页）。
            this.craftOrders = [];
            this.craftOrdersSeen = false;
            this.craftOrderMissing = true;
            this.craftOrdersErr = '';
          } else if (!this.craftOrderMissing) {
            // 其它错误（网络 / 后端异常）：保留旧数据，显示一条错误说明。
            this.craftOrdersErr = String((e && e.message) || e);
          }
        } finally {
          this.craftOrderLoading = false;
        }
      },
      async togglePlan(o,t) {
        const key = o.id + ':' + t.seq + ':' + t.planRevision;
        if (this.mesPlans[key]) { delete this.mesPlans[key]; return; }
        try {
          const result = await window.__rts.tool('autobuild_craftorder_status',{id:o.id,seq:t.seq});
          if (!result.plan || t.planRevision !== result.revision) throw new Error('方案已变化，请刷新工单');
          const lines = [];
          function visit(node,depth) {
            lines.push({depth, name:node.item?.displayName || node.item?.name || node.item?.key || '物品',
              qty:node.required,stock:node.stock,crafted:node.crafted,machine:node.machineName});
            for (const child of node.children || []) visit(child,depth+1);
          }
          visit(result.plan,0);
          this.mesPlans[key] = lines;
        } catch (e) { this.notify(e.message,true); }
      },
      layoutDescription(t) {
        try {
          const layout = JSON.parse(t.layoutPlan);
          const costs = Object.entries(layout.costs || {}).map(([key,count]) => key + ' ×' + count);
          return costs.join('、') + (layout.slots?.length ? ' · 槽位 ' + layout.slots.map(p => p.join(',')).join(' / ') : '');
        } catch { return ''; }
      },
      async orderAction(o,action) {
        if (this.craftOrderBusy[o.id]) return;
        const label = {delete:'删除',cancel:'取消',retry:'重试',pause:'暂停',resume:'继续'}[action];
        this.craftOrderBusy[o.id] = true;
        try {
          if (['cancel','delete'].includes(action)) {
            const detail = action === 'delete' ? '仅删除历史记录，无法撤销。' : '立即停止自动操作，保留当前现场。';
            if (!await window.__rtsConfirm(label+'工单',o.title+' · '+detail,{okText:label})) return;
          }
          if (o.source === 'WORKFLOW') {
            await window.__rts.tool('autobuild_mes_workflow',{runId:o.id,action});
          } else {
            await window.__rts.tool('autobuild_craftorder_'+action,{id:o.id});
          }
          this.notify('已提交' + label + '请求 · ' + o.title,false);
          await this.refreshCraftOrders(true);
        } catch(e) {
          this.notify(label+'失败 · '+(e.message || e),true);
        } finally {
          delete this.craftOrderBusy[o.id];
        }
      },
    },
    mounted() {
      setInterval(() => {
        const tab = document.getElementById('tabJobs');
        if (tab && tab.offsetParent !== null) this.refresh();
      }, 2500);
      // 合成树工单：工单页可见时每 ~2 秒轮询（工具缺失时内部降频重试，区块保持隐藏）。
      setInterval(() => {
        const tab = document.getElementById('tabJobs');
        if (tab && tab.offsetParent !== null) this.refreshCraftOrders();
      }, 2000);
    },
  });

  if (window.Antd) app.use(window.Antd);
  const vm = app.mount('#jobsApp');
  window.GtnhJobs = {
    onShow() { vm.refresh(); vm.refreshCraftOrders(true); },
    refresh() { return vm.refresh(); },
    refreshCraftOrders(force) { return vm.refreshCraftOrders(force); },
  };
})();
