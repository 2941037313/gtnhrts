/* GTNH-RTS 自动建造 · 外部页面逻辑（无依赖；全部通过 /api/tools/call 调游戏内操作桥） */
(() => {
  'use strict';

  const $ = (id) => document.getElementById(id);

  const state = {
    status: null,
    selectedArea: null,
    devices: [],
    devicesMatched: 0,
    devicesTotal: 0,
    deviceLimit: 80,
    flattenPreview: null,
    flattenError: '',
    roofPreview: null,
    roofError: '',
    busy: false,
    workflowMode: 'auto',
    orderFilter: 'all',   // 建设订单筛选：all / running / failed / done
  };

  let toastTimer = null;
  let searchTimer = null;
  let lastStatusJson = '';

  function toast(msg, isErr) {
    const t = $('toast');
    t.textContent = msg;
    t.className = 'toast show' + (isErr ? ' err' : '');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { t.className = 'toast'; }, 4500);
  }

  async function tool(name, args) {
    const resp = await fetch('/api/tools/call', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, arguments: args || {} }),
    });
    const text = await resp.text();
    let json;
    try {
      json = JSON.parse(text);
    } catch (e) {
      throw new Error('非 JSON 响应 (' + resp.status + '): ' + text.slice(0, 160));
    }
    if (!json.ok) throw new Error(json.error || ('工具失败: ' + name));
    return json;
  }

  // ------------------------------------------------------------------ helpers

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }

  function areaByIdx(idx) {
    const areas = (state.status && state.status.areas) || [];
    for (const a of areas) if (a.index === idx) return a;
    return null;
  }

  function currentArea() {
    return areaByIdx(state.selectedArea);
  }

  function numberOrNull(v) {
    const s = String(v == null ? '' : v).trim();
    if (s === '') return null;
    const n = Number(s);
    return Number.isFinite(n) ? Math.trunc(n) : null;
  }

  function stateTone(s) {
    if (s === 'DONE') return 'ok';
    if (s === 'FAILED') return 'err';
    if (s === 'CANCELLED') return 'warn';
    if (s === 'QUEUED') return 'muted';
    return 'accent';
  }

  // ------------------------------------------------------------------ render

  function renderConn() {
    const conn = $('conn');
    const s = state.status;
    if (!s) {
      conn.textContent = '未连接';
      conn.className = 'pill err';
      return;
    }
    if (!s.inWorld) {
      conn.textContent = '已连上，但玩家不在世界中';
      conn.className = 'pill warn';
      return;
    }
    conn.textContent = '已连接 · 世界中';
    conn.className = 'pill ok';
  }

  function kv(parent, label, value, cls) {
    const row = el('div', 'kv-row');
    row.appendChild(el('span', 'kv-k', label));
    row.appendChild(el('span', 'kv-v' + (cls ? ' ' + cls : ''), value));
    parent.appendChild(row);
  }

  function renderTelemetry() {
    const box = $('telemetry');
    box.textContent = '';
    const s = state.status;
    if (!s) { box.appendChild(el('div', 'muted', '等待连接…')); return; }
    // 一条紧凑的状态 chip：标签 + 值一起成一个小胶囊（原来是 8 个大统计格子）。
    const chip = (label, value, cls) => {
      const it = el('span', 'st-chip');
      it.appendChild(el('span', 'st-k', label));
      it.appendChild(el('span', 'st-v' + (cls ? ' ' + cls : ''), value));
      box.appendChild(it);
    };
    if (s.player) chip('玩家', `${s.player.x}, ${s.player.y}, ${s.player.z}`, 'mono');
    if (s.dim != null) chip('维度', 'dim ' + s.dim, 'mono');
    if (s.worldKey) chip('世界', s.worldKey, 'mono');
    chip('自动建造', s.autoBuild ? '开启' : '关闭', s.autoBuild ? 'ok' : 'err');
    chip('自动拆除', s.autoDemolish ? '开启' : '关闭', s.autoDemolish ? 'ok' : 'err');
    chip('执行器', s.busy ? '有订单在执行' : '空闲', s.busy ? 'accent' : 'muted');
    chip('订单', String((s.orders || []).length) + ' / ' + s.maxOrders);
    chip('设备', String(s.deviceCount) + ' 台');
    chip('工作区', String((s.areas || []).length));
    chip('玩家模式', s.playerCreative ? '创造' : '非创造', s.playerCreative ? 'accent' : 'muted');
  }

  // S7：创造免材料建造开关（页面配置；只在创造模式真正生效）
  function renderCreative() {
    const box = $('creativeRow');
    if (!box) return;
    box.textContent = '';
    const s = state.status;
    if (!s) return;
    const configured = !!s.creativeFreeBuild;
    const active = !!s.creativeBuildActive;
    const creative = !!s.playerCreative;
    const wrap = el('label', 'csw' + (creative ? '' : ' disabled'));
    const cb = document.createElement('input');
    cb.type = 'checkbox';
    cb.checked = configured;
    cb.disabled = !creative;
    cb.title = creative ? '' : '仅创造模式可开启（当前不是创造模式）';
    cb.onchange = async () => {
      try {
        const r = await tool('autobuild_creative_set', { enabled: cb.checked });
        toast(cb.checked ? (r.creativeBuildActive ? '创造免材料建造：已开启（生效中）' : '已开启设置，但当前非创造模式，不生效') : '创造免材料建造：已关闭');
      } catch (e) {
        toast('设置创造开关失败: ' + (e.message || e), true);
      }
      await refresh();
    };
    wrap.appendChild(cb);
    wrap.appendChild(el('span', null, '创造免材料建造（建造不消耗材料）'));
    box.appendChild(wrap);
    const pillTone = active ? 'ok' : (configured ? 'warn' : 'muted');
    const pillText = active ? '生效中（创造模式）'
      : creative ? (configured ? '未生效' : '关闭')
      : (configured ? '已配置开启 · 当前不是创造模式（不生效）' : '仅创造模式可用（当前非创造）');
    box.appendChild(el('span', 'pill ' + pillTone, pillText));
    if (!creative) box.appendChild(el('span', 'hint', '开关只在创造模式可开启/生效'));
  }

  // 全局工单执行开关（所有工单）：自动 / 开 / 关（autobuild_workflow_settings；状态读 autobuild_status.workflowGate）
  const WORKFLOW_MODE_TEXT = {
    auto: '自动（所有工单）：连续 5 秒没有操作才执行；执行中按 WASD / 空格 会打断，空闲门槛升为 15 秒 → 1 分钟（转动视角不算操作）',
    on: '开（所有工单）：不等用户空闲，工单按既有调度执行',
    off: '关（所有工单）：所有工单暂停执行'
  };
  const WORKFLOW_MODE_LABEL = { auto: '自动', on: '开', off: '关' };

  function renderWorkflowGate() {
    const gate = state.status && state.status.workflowGate;
    const sw = $('workflowModeSwitch');
    if (!sw) return;
    const mode = (gate && gate.mode) || state.workflowMode || 'auto';
    sw.querySelectorAll('[data-workflow-mode]').forEach((btn) => {
      const active = btn.dataset.workflowMode === mode;
      btn.classList.toggle('active', active);
      btn.setAttribute('aria-checked', active ? 'true' : 'false');
    });
    const hint = $('workflowGateHint');
    if (!hint) return;
    let text = WORKFLOW_MODE_TEXT[mode] || WORKFLOW_MODE_TEXT.auto;
    if (gate && mode === 'auto') {
      const got = Number(gate.idleForMs || 0);
      const req = Number(gate.requiredIdleMs || 0);
      text += gate.allowed
        ? ` · 现在可执行（已空闲 ${(got / 1000).toFixed(1)} 秒）`
        : ` · 已空闲 ${(got / 1000).toFixed(1)} / ${(req / 1000).toFixed(0)} 秒`;
      if (gate.inFlight > 0) text += ` · 在途 ${gate.inFlight}`;
    }
    hint.textContent = text;
  }

  function renderAreas() {
    const sel = $('areaSelect');
    const areas = (state.status && state.status.areas) || [];
    sel.textContent = '';
    for (const a of areas) {
      const o = el('option', null, `#${a.index} ${a.label} · ${a.scope}` + (a.enabled ? '' : ' · 已停用'));
      o.value = String(a.index);
      sel.appendChild(o);
    }
    if (state.selectedArea == null || !areas.some((a) => a.index === state.selectedArea)) {
      const pref = areas.find((a) => a.machineOk) || areas[0] || null;
      state.selectedArea = pref ? pref.index : null;
    }
    if (state.selectedArea != null) sel.value = String(state.selectedArea);

    const a = currentArea();
    const badge = $('areaBadge');
    const info = $('areaInfo');
    if (!a) {
      badge.textContent = '没有工作区';
      badge.className = 'pill warn';
      info.textContent = '请先在游戏里到「工作区」页创建并启用一个 MACHINES/BOTH 工作区。';
      return;
    }
    if (a.machineOk) { badge.textContent = '可建设'; badge.className = 'pill ok'; }
    else { badge.textContent = a.enabled ? '不是机器区' : '已停用'; badge.className = 'pill err'; }
    info.textContent = `范围 (${a.minX},${a.minY},${a.minZ}) → (${a.maxX},${a.maxY},${a.maxZ}) · `
      + `${a.width}×${a.height}×${a.depth} · ${a.scope}${a.enabled ? '' : ' · 已停用'}`;
  }

  function renderFlattenPreview() {
    const box = $('flattenPreview');
    box.textContent = '';
    if (state.flattenError) { box.appendChild(el('div', 'err-text', state.flattenError)); return; }
    const p = state.flattenPreview;
    if (!p) return;
    const line = el('div', 'preview-line');
    line.appendChild(el('span', null, `y0=${p.y0}${p.autoY ? '（众数）' : '（指定）'}`));
    line.appendChild(el('span', null, `挖 ${p.cut}`));
    line.appendChild(el('span', null, `填 ${p.fill}`));
    line.appendChild(el('span', null, `跳过 ${p.skip}`));
    line.appendChild(el('span', null, `有效列 ${p.validColumns}/${p.totalColumns}`));
    box.appendChild(line);
    const fi = p.fillItem || {};
    const fl = el('div', p.fillEnough ? 'preview-line ok-text' : 'preview-line err-text');
    fl.appendChild(el('span', null, `填材：${fi.displayName || fi.registryId || '自动'} · 可用 ${p.fillAvailable} / 需 ${p.fill}`));
    box.appendChild(fl);
    if (p.heightRange) box.appendChild(el('div', 'muted', '地表 ' + p.heightRange));
    if (p.skipSummary) box.appendChild(el('div', 'muted', '跳过列：' + p.skipSummary));
    for (const w of p.warnings || []) box.appendChild(el('div', 'warn-text', '⚠ ' + w));
  }

  function renderRoofPreview() {
    const box = $('roofPreview');
    box.textContent = '';
    if (state.roofError) { box.appendChild(el('div', 'err-text', state.roofError)); return; }
    const p = state.roofPreview;
    if (!p) return;
    const line = el('div', 'preview-line');
    line.appendChild(el('span', null, `roofY=${p.roofY}`));
    line.appendChild(el('span', null, `需铺 ${p.needed}`));
    line.appendChild(el('span', null, `可用 ${p.available}`));
    line.appendChild(el('span', null, `跳过 ${p.skipped}`));
    line.appendChild(el('span', null, `受阻 ${p.blocked}`));
    box.appendChild(line);
    const it = p.item || {};
    const enough = p.materialEnough && p.valid;
    const fl = el('div', 'preview-line ' + (enough ? 'ok-text' : 'err-text'));
    fl.appendChild(el('span', null, `材料：${it.displayName || it.registryId || '自动'} · ${p.materialEnough ? '够' : '不够'}`
      + (p.valid ? '' : ' · 计划无效')));
    box.appendChild(fl);
    for (const w of p.warnings || []) box.appendChild(el('div', 'warn-text', '⚠ ' + w));
  }

  const ORDER_FILTER = {
    all: () => true,
    running: (o) => !o.terminal,
    failed: (o) => o.state === 'FAILED' || o.state === 'CANCELLED',
    done: (o) => o.state === 'DONE',
  };

  async function controlBuild(o, action) {
    // Work orders own their executor. Cancelling or restarting just the child would strand the queue.
    if (o.kind === 'BUILD') {
      const status = await tool('autobuild_craftorder_status', {});
      const owner = (status.orders || []).find(order =>
        [...(order.tasks || []), ...(order.temporary || [])].some(t => t.kind === 'PLACE' && t.refId === o.id));
      if (owner) {
        toast('该建设步骤属于「' + owner.title + '」，请在工单中心操作');
        window.location.hash = '#/jobs';
        return;
      }
    }
    await tool('autobuild_' + action, { orderId: o.id });
    toast((action === 'cancel' ? '已取消 ' : '已重新排队 ') + o.id.slice(0, 8));
  }

  function renderOrders() {
    const box = $('orders');
    // 列表每 2 秒整体重绘一次；保留滚动位置，避免用户浏览时被拉回顶部。
    const keepScroll = box.scrollTop;
    box.textContent = '';
    const allOrders = (state.status && state.status.orders) || [];
    const filterKey = ORDER_FILTER[state.orderFilter] ? state.orderFilter : 'all';
    const orders = allOrders.filter(ORDER_FILTER[filterKey]);
    $('orderCountLabel').textContent = filterKey === 'all'
      ? allOrders.length + ' 条'
      : orders.length + ' / ' + allOrders.length + ' 条';
    document.querySelectorAll('#orderFilters [data-order-filter]').forEach((b) => {
      const on = b.dataset.orderFilter === filterKey;
      b.classList.toggle('active', on);
      b.setAttribute('aria-selected', on ? 'true' : 'false');
    });
    if (!allOrders.length) { box.appendChild(el('div', 'empty-state', '还没有建设订单')); return; }
    if (!orders.length) { box.appendChild(el('div', 'empty-state', '没有符合筛选的订单')); return; }
    for (const o of orders.slice().reverse()) {
      const card = el('div', 'order' + (o.terminal ? ' terminal' : ''));
      const head = el('div', 'o-head');
      const title = el('div', 'o-title');
      title.appendChild(el('span', 'o-kind', o.kind || 'ORDER'));
      title.appendChild(el('span', 'o-name', `${o.deviceName || o.deviceId || o.kind} ×${o.count}`));
      head.appendChild(title);
      head.appendChild(el('span', 'chip ' + stateTone(o.state), o.stateText || o.state));
      card.appendChild(head);

      const detailText = o.state === 'FAILED' && o.lastError ? o.lastError : (o.detail || '');
      if (detailText) {
        const detail = el('div', 'o-detail', detailText);
        detail.title = detailText;
        if (o.state === 'FAILED') detail.classList.add('err-text');
        card.appendChild(detail);
      }

      const meta = [];
      if (o.areaLabel) meta.push(o.areaLabel);
      if (o.kind === 'BUILD' && o.count > 1) meta.push(`已建 ${o.sitesBuilt}/${o.count}`);
      if (o.kind === 'BUILD') meta.push('排列 ' + o.layout);
      if (o.kind === 'ROOF') meta.push('roofY=' + o.roofY + ' · 材料 ' + (o.roofItem || '自动'));
      if (o.resolvedY != null) meta.push('y0=' + o.resolvedY);
      if (o.targetY != null) meta.push('目标y=' + o.targetY);
      if (o.progressTotal > 0) meta.push(`进度 ${o.progressDone}/${o.progressTotal}`);
      if (o.stationPos) meta.push(`站点 ${o.stationPos.x},${o.stationPos.y},${o.stationPos.z}`);
      if (o.attempts > 0) meta.push('重试 ' + o.attempts + '/5');
      meta.push(o.id.slice(0, 8));
      card.appendChild(el('div', 'o-meta', meta.join(' · ')));

      if (o.progressTotal > 0) {
        const bar = el('div', 'bar');
        const fill = el('div', 'bar-fill');
        fill.style.width = Math.max(0, Math.min(100, (100 * o.progressDone) / o.progressTotal)) + '%';
        bar.appendChild(fill);
        card.appendChild(bar);
      }

      if (!o.terminal || (o.state === 'FAILED' || o.state === 'CANCELLED') && o.attempts < 5) {
        const actions = el('div', 'o-actions');
        if (!o.terminal) {
          const b = el('button', 'danger sm', '取消');
          b.onclick = () => act(() => controlBuild(o, 'cancel'));
          actions.appendChild(b);
        }
        if ((o.state === 'FAILED' || o.state === 'CANCELLED') && o.attempts < 5) {
          const b = el('button', 'ghost sm', '重试');
          b.onclick = () => act(() => controlBuild(o, 'retry'));
          actions.appendChild(b);
        }
        if (actions.children.length) card.appendChild(actions);
      }
      box.appendChild(card);
    }
    box.scrollTop = keepScroll;
  }

  function renderDevices() {
    const box = $('deviceList');
    const keepScroll = box.scrollTop;
    const icons = window.GtnhIcons;
    if (icons) icons.release(box);
    box.textContent = '';
    $('deviceCountLabel').textContent = `已显示 ${state.devices.length} 台 · 匹配 ${state.devicesMatched} · 目录 ${state.devicesTotal}`;
    if (!state.devices.length) {
      box.appendChild(el('div', 'empty-state', '没有匹配的设备。设备目录在进游戏后由 GT 元机器注册表动态读出。'));
    }
    for (const d of state.devices) {
      const row = el('div', 'device');
      const main = el('div', 'd-main');
      // 物品图标：itemRegistryId + itemMeta → canonical itemKey；IntersectionObserver 可见才请求。
      if (icons) {
        const iconKey = icons.keyOf(d.itemRegistryId, d.itemMeta);
        if (iconKey) main.appendChild(icons.make(iconKey, d.name || d.id, 'device-ico'));
      }
      main.appendChild(el('span', 'd-name', d.name || d.id));
      main.appendChild(el('span', 'tier', 'T' + (d.tier || 0)));
      if (d.stationType) main.appendChild(el('span', 'd-station', d.stationType));
      row.appendChild(main);
      if (d.hint) row.appendChild(el('div', 'd-hint', d.hint));
      const rowCapable = !!d.rowPolicyId;
      // 按钮文案不按策略改：统一「建设」；有没有「布局策略」用卡片右上角的小角标提示。
      const btn = el('button', 'primary sm', '建设');
      btn.title = rowCapable
        ? '按当前工作区/数量下单（此设备有布局策略：按排式设定 / 工作排 / 槽位复用 / 供能设备 / 管线）'
        : '按当前工作区/数量/排列下单';
      btn.onclick = () => submitDevice(d.id);
      const side = el('div', 'd-side');
      if (rowCapable) {
        const badge = el('span', 'layout-badge', '布局策略');
        badge.title = '此设备有排式布局策略（' + d.rowPolicyId + '）：点「建设」按我的排式设定下单——工作排 / 槽位复用 / 供能设备 / 管线';
        side.appendChild(badge);
      }
      side.appendChild(btn);
      row.appendChild(side);
      box.appendChild(row);
    }
    box.scrollTop = keepScroll;
    if (icons) icons.observe(box);
    $('btnMoreDevices').style.display = state.devices.length < state.devicesMatched ? '' : 'none';
  }

  function renderAll() {
    renderConn();
    renderTelemetry();
    renderCreative();
    renderWorkflowGate();
    renderAreas();
    renderFlattenPreview();
    renderRoofPreview();
    renderOrders();
    renderDevices();
  }

  // S7：顶部 tab（自动建造 / 合成树 / 样板·收藏）
  function setTab(name) {
    state.tab = name;
    document.querySelectorAll('#tabs .tab').forEach((b) => b.classList.toggle('active', b.dataset.tab === name));
    const map = { build: 'tabBuild', tree: 'tabTree', patterns: 'tabPatterns', jobs: 'tabJobs', map: 'tabMap' };
    Object.keys(map).forEach((k) => {
      const p = $(map[k]);
      if (p) p.classList.toggle('active', k === name);
    });
    if (name === 'tree' && window.GtnhTree && window.GtnhTree.onShow) window.GtnhTree.onShow();
    if (name === 'patterns' && window.GtnhTree && window.GtnhTree.onShowPatterns) window.GtnhTree.onShowPatterns();
    if (name === 'jobs' && window.GtnhJobs && window.GtnhJobs.onShow) window.GtnhJobs.onShow();
    if (name === 'map' && window.GtnhMap && window.GtnhMap.onShow) window.GtnhMap.onShow();
    try { window.dispatchEvent(new CustomEvent('gtnh-tab', { detail: name })); } catch (e) { /* ignore */ }
  }
  window.__setTab = setTab;

  // ------------------------------------------------------------------ actions

  async function withBusy(fn) {
    if (state.busy) { toast('上一个操作还没完成…', true); return; }
    state.busy = true;
    try { await fn(); }
    catch (e) { toast(String(e.message || e), true); }
    finally { state.busy = false; }
  }

  async function refresh() {
    try {
      const next = await tool('autobuild_status', {});
      // 轮询结果没变就不重绘：避免每 2 秒重建列表导致点击落空、焦点/滚动丢失。
      const json = JSON.stringify(next);
      if (json === lastStatusJson) return;
      lastStatusJson = json;
      state.status = next;
      renderAll();
    } catch (e) {
      lastStatusJson = '';
      state.status = null;
      renderConn();
      renderTelemetry();
    }
  }

  function act(fn, okMsg) {
    return withBusy(async () => {
      await fn();
      if (okMsg) toast(okMsg);
      await refresh();
    });
  }

  async function loadDevices(reset) {
    const q = $('deviceSearch').value.trim();
    try {
      const args = { query: q, limit: state.deviceLimit, offset: reset ? 0 : state.devices.length };
      const r = await tool('autobuild_devices', args);
      state.devices = reset ? r.devices : state.devices.concat(r.devices);
      state.devicesMatched = r.matched;
      state.devicesTotal = r.total;
      renderDevices();
    } catch (e) {
      toast('加载设备失败: ' + (e.message || e), true);
    }
  }

  let ordering = false;
  window.mesSubmit = async function (args) {
    if (ordering) return null;
    ordering = true;
    try {
      const preview = await tool('autobuild_mes_order', { ...args, preview: true });
      if (!preview.submissionId || !preview.order) throw new Error('预览无效，请检查游戏版本');
      const o = preview.order;
      const details = (o.tasks || []).map(t => {
        let note = '';
        if (t.kind === 'CRAFT' && t.expectedOutput) note = '（预计产出 ' + t.expectedOutput + '）';
        if (t.layoutPlan) {
          const layout = JSON.parse(t.layoutPlan);
          note = '\n    ' + Object.entries(layout.costs || {}).map(([k,v]) => k + ' ×' + v).join('、');
        }
        return t.seq + '. ' + t.title + note;
      });
      const question = [o.title + (args.revision ? ' · 方案 v' + args.revision : ''), args.allowMachines ? '允许补建前置机器' : '不补建前置机器',
        '', ...details, '', '下单后目标固定，执行前会复核现场。'].join('\n');
      if (!await window.__rtsConfirm('确认工单', question, {okText:'确认下单'})) return null;
      const result = await tool('autobuild_mes_order', { ...args, preview:false, submissionId:preview.submissionId });
      toast('已下单 · ' + result.order.title + '，可在工单中心查看进度');
      return result;
    } finally { ordering = false; }
  };

  function submitDevice(deviceId) {
    const area = currentArea();
    if (!area) { toast('先选一个工作区', true); return; }
    if (!area.machineOk) { toast('该区不是启用的 MACHINES/BOTH 工作区，站点不会登记', true); return; }
    const dev = state.devices.find((x) => x.id === deviceId) || null;
    const rowCapable = !!(dev && dev.rowPolicyId);
    const count = numberOrNull($('deviceCount').value) || 1;
    const args = {
      areaIndex: area.index,
      deviceId,
      count: Math.max(1, Math.min(64, count)),
      layout: $('layoutSelect').value,
    };
    const facingEl = $('facingSelect');
    if (facingEl && facingEl.value) args.facing = facingEl.value;
    const y0 = numberOrNull($('y0Input').value);
    if (y0 != null) args.targetY = y0;
    const fill = $('fillSelect').value;
    if (fill) args.fillItem = fill;
    act(async () => {
      if (rowCapable) delete args.layout;
      await window.mesSubmit({ ...args, source:'BUILD', allowMachines:$('mesBuildMachines').checked });
    });
  }

  function previewFlatten() {
    const area = currentArea();
    if (!area) { toast('先选一个工作区', true); return; }
    const args = { areaIndex: area.index };
    const y0 = numberOrNull($('y0Input').value);
    if (y0 != null) args.targetY = y0;
    const fill = $('fillSelect').value;
    if (fill) args.fillItem = fill;
    withBusy(async () => {
      try {
        state.flattenPreview = await tool('autobuild_preview_flatten', args);
        state.flattenError = '';
      } catch (e) {
        state.flattenPreview = null;
        state.flattenError = String(e.message || e);
      }
      renderFlattenPreview();
    });
  }

  function submitFlatten() {
    const area = currentArea();
    if (!area) { toast('先选一个工作区', true); return; }
    const args = { areaIndex: area.index };
    const y0 = numberOrNull($('y0Input').value);
    if (y0 != null) args.targetY = y0;
    const fill = $('fillSelect').value;
    if (fill) args.fillItem = fill;
    act(async () => {
      await tool('autobuild_submit_flatten', args);
      toast('已提交整平订单');
    });
  }

  function previewRoof() {
    const area = currentArea();
    if (!area) { toast('先选一个工作区', true); return; }
    const roofY = numberOrNull($('roofYInput').value);
    if (roofY == null) { toast('先填顶棚高度 roofY', true); return; }
    const args = { areaIndex: area.index, roofY };
    const item = $('roofItemSelect').value;
    if (item) args.roofItem = item;
    withBusy(async () => {
      try {
        state.roofPreview = await tool('autobuild_preview_roof', args);
        state.roofError = '';
      } catch (e) {
        state.roofPreview = null;
        state.roofError = String(e.message || e);
      }
      renderRoofPreview();
    });
  }

  function submitRoof() {
    const area = currentArea();
    if (!area) { toast('先选一个工作区', true); return; }
    const roofY = numberOrNull($('roofYInput').value);
    if (roofY == null) { toast('先填顶棚高度 roofY', true); return; }
    const args = { areaIndex: area.index, roofY };
    const item = $('roofItemSelect').value;
    if (item) args.roofItem = item;
    act(async () => {
      await tool('autobuild_submit_roof', args);
      toast('已提交顶棚订单');
    });
  }

  // ------------------------------------------------------------------ init

  // 场地类订单：整平 / 顶棚 两个页签（同一张卡，省掉上下两张）
  function setSiteTab(name) {
    const tab = name === 'roof' ? 'roof' : 'flatten';
    const fp = $('sitePaneFlatten'), rp = $('sitePaneRoof');
    if (fp) fp.hidden = tab !== 'flatten';
    if (rp) rp.hidden = tab !== 'roof';
    document.querySelectorAll('[data-site-tab]').forEach((b) => {
      const on = b.dataset.siteTab === tab;
      b.classList.toggle('active', on);
      b.setAttribute('aria-selected', on ? 'true' : 'false');
    });
  }

  function bind() {
    $('btnRefresh').onclick = () => refresh();
    $('areaSelect').onchange = (e) => {
      state.selectedArea = Number(e.target.value);
      state.flattenPreview = null;
      state.roofPreview = null;
      state.flattenError = '';
      state.roofError = '';
      renderAreas();
      renderFlattenPreview();
      renderRoofPreview();
    };
    $('btnPreviewFlatten').onclick = previewFlatten;
    $('btnSubmitFlatten').onclick = submitFlatten;
    $('btnPreviewRoof').onclick = previewRoof;
    $('btnSubmitRoof').onclick = submitRoof;
    $('deviceSearch').oninput = () => {
      clearTimeout(searchTimer);
      searchTimer = setTimeout(() => loadDevices(true), 250);
    };
    $('btnMoreDevices').onclick = () => loadDevices(false);
    document.querySelectorAll('#tabs .tab').forEach((b) => {
      b.onclick = () => setTab(b.dataset.tab);
    });
    document.querySelectorAll('#workflowModeSwitch [data-workflow-mode]').forEach((btn) => {
      btn.onclick = async () => {
        const mode = btn.dataset.workflowMode;
        try {
          const r = await tool('autobuild_workflow_settings', { mode });
          state.workflowMode = r.mode || mode;
          toast('工单开关：' + (WORKFLOW_MODE_LABEL[state.workflowMode] || state.workflowMode));
          lastStatusJson = '';
          await refresh();
        } catch (e) {
          toast('切换工单开关失败: ' + (e && e.message ? e.message : e), true);
        }
      };
    });
    document.querySelectorAll('[data-site-tab]').forEach((b) => {
      b.onclick = () => setSiteTab(b.dataset.siteTab);
    });
    document.querySelectorAll('#orderFilters [data-order-filter]').forEach((b) => {
      b.onclick = () => { state.orderFilter = b.dataset.orderFilter; renderOrders(); };
    });
  }

  // S7：暴露给 tree.js（同一页面的另一个 IIFE）的最小桥。
  window.__rts = { tool, toast, el };

  async function boot() {
    bind();
    await refresh();
    await loadDevices(true);
    if (location.hash === '#tree') setTab('tree');
    else if (location.hash === '#patterns') setTab('patterns');
    else if (location.hash === '#jobs') setTab('jobs');
    else if (location.hash === '#map') setTab('map');
    // 「放置路径规划」下拉：读配置同步，切换即调 autobuild_placement_settings 持久化
    const placementSel = $('placementMode');
    if (placementSel) {
      try {
        const ps = await tool('autobuild_placement_settings', {});
        placementSel.value = ps.reachPlacement ? 'reach' : 'plan';
      } catch (e) {
        // 配置还没就绪：保持默认选项
      }
      placementSel.onchange = async () => {
        const reach = placementSel.value === 'reach';
        try {
          await tool('autobuild_placement_settings', { reachPlacement: reach });
          toast(reach ? '放置路径规划：可达最近' : '放置路径规划：旧行为（欧氏/规划顺序）');
        } catch (e) {
          toast('切换失败: ' + (e && e.message ? e.message : e), true);
        }
      };
    }
    setInterval(refresh, 2000);
  }
  window.__bootLegacy = boot;
  if (document.readyState === 'loading') window.addEventListener('DOMContentLoaded', boot); else boot();

  // 应用内确认框（不用浏览器原生 confirm）：window.__rtsConfirm(标题, 正文, {okText, cancelText}) → Promise<boolean>
  window.__rtsConfirm = function (title, message, opts) {
    return new Promise((resolve) => {
      const old = document.querySelector('.rts-confirm');
      if (old) old.remove();
      const wrap = el('div', 'modal-wrap rts-confirm');
      wrap.style.zIndex = '200';
      const box = el('div', 'modal rts-confirm-box');
      const head = el('div', 'modal-head');
      head.appendChild(el('div', 'modal-title', title || '确认'));
      const body = el('div', 'modal-body');
      const p = el('div', 'sub', message || '');
      p.style.whiteSpace = 'pre-wrap';
      p.style.color = 'var(--ink-2)';
      body.appendChild(p);
      const foot = el('div', 'modal-foot');
      foot.style.justifyContent = 'flex-end';
      const cancel = el('button', 'ghost', (opts && opts.cancelText) || '取消');
      const ok = el('button', 'primary', (opts && opts.okText) || '确定');
      cancel.type = 'button';
      ok.type = 'button';
      cancel.onclick = () => done(false);
      ok.onclick = () => done(true);
      foot.appendChild(cancel);
      foot.appendChild(ok);
      box.appendChild(head);
      box.appendChild(body);
      box.appendChild(foot);
      wrap.appendChild(box);
      function onKey(e) {
        if (e.key === 'Escape') { e.preventDefault(); done(false); }
        else if (e.key === 'Enter') { e.preventDefault(); done(true); }
      }
      function done(v) {
        document.removeEventListener('keydown', onKey, true);
        wrap.remove();
        resolve(v);
      }
      wrap.addEventListener('mousedown', (e) => { if (e.target === wrap) done(false); });
      document.addEventListener('keydown', onKey, true);
      document.body.appendChild(wrap);
      setTimeout(() => { try { ok.focus(); } catch (e) { /* ignore */ } }, 0);
    });
  };
})();
