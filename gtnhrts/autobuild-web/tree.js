import { downloadTreeSvg } from './tree-svg.js';

/* GTNH-RTS S7：外部合成树（页面自己的一份树/交互内核；只把规划与配方候选当『合成器』调用）。
   全部数据来自 /api/tools/call → 游戏内 autobuild_tree_* / autobuild_pattern_* 工具。 */
(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const R = window.__rts || {};
  const tool = R.tool || (async () => { throw new Error('page bridge missing'); });
  const toast = R.toast || ((m, e) => { if (e) console.error(m); else console.log(m); });
  const el = R.el || ((tag, cls, text) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  });

  const S = {
    loaded: false, busy: false,
    entries: [], entry: null, plan: null, preview: {}, revision: null,
    collapsed: new Set(), missingOnly: false, flat: [],
    dialog: null, choicesTimer: null,
    draft: null,
    patterns: null,
    pollBusy: false,
    viewMode: 'graph',   // 'graph' = 多叉节点树（默认） | 'list' = 缩进列表
    simPoll: null, viewLimit:1600, previewSerial:null,
    simToken: 0,        // 每次发起/取消仿真递增；旧轮询的回包按 token + entryId 丢弃
    simEntryId: null,   // 本次仿真对应的队列条目
    machine: null,      // 机器状态弹窗状态
    zoom: 1,
    lastGraphW: 0, lastGraphH: 0,
    graphStage: null,
    simResult: null,   // 最近一次仿真状态（READY 等）
    simTree: null,     // 仿真见证树/残缺树（没有可执行 plan 时直接显示在画布）
  };

  // ---------------------------------------------------------------- utils
  function chip(text, tone) { return el('span', 'chip ' + (tone || 'muted') + ' tree-chip', text); }

  // ------------------------------------------------ node helpers (ghost / machine / place)
  function nodeMachineName(n) {
    if (!n) return '';
    return n.machineName || (n.place && n.place.machineName) || (n.recipe && n.recipe.machineName)
      || (n.station && n.station.displayName) || '';
  }
  function nodeMachineId(n) {
    if (!n) return '';
    return n.machineId || (n.place && n.place.machineId) || (n.recipe && n.recipe.machineId)
      || (n.station && n.station.machineId) || '';
  }
  function nodeMachineTier(n) {
    if (!n) return null;
    if (n.minTier != null) return n.minTier;
    if (n.place && n.place.minTier != null) return n.place.minTier;
    if (n.recipe && n.recipe.minTier != null) return n.recipe.minTier;
    if (n.station && n.station.tier != null) return n.station.tier;
    return null;
  }
  function nodeMachineIcon(n) {
    if (!n || n._place) return '';
    return n.machineIcon || (n.place && n.place.itemKey) || n.machineItemKey || '';
  }
  /** 节点的机器图标是否可点开「机器状态」：有图标，且有站点/配方/ghost/放置信息之一。 */
  function nodeHasMachineInfo(n) {
    if (!n || !nodeMachineIcon(n)) return false;
    return !!(n.ghost || n.station || n.recipe || n.machineName || n.place);
  }

  /** ghost 的「放置机器」虚拟节点（来自 node.place）；与真实树节点同构，页面用同一个节点组件渲染。 */
  function makePlaceNode(owner) {
    const p = (owner && owner.place) || {};
    const machineName = p.machineName || nodeMachineName(owner);
    const title = p.title || ('放置 ' + (machineName || '机器'));
    return {
      _place: true,
      item: { key: p.itemKey || owner.machineItemKey || '', displayName: title, fluid: false },
      required: 1,
      stock: 0, earlier: 0, crafted: 0, batches: 0,
      missing: false, catalyst: false, unverified: false,
      shortage: '', stationMissing: false, statusNote: '',
      station: null, recipe: null, ghost: false,
      machineName: machineName || '',
      machineId: p.machineId || nodeMachineId(owner),
      minTier: p.minTier != null ? p.minTier : nodeMachineTier(owner),
      machineIcon: '',
      place: p,
      deviceId: p.deviceId || '',
      itemKey: p.itemKey || owner.machineItemKey || '',
      children: [],
    };
  }

  // 设备物品是放置动作的输入，保留它本身的配方、加工设备与原料。
  function machineSource(owner, mt = owner.machineTree) {
    const key = owner.machineItemKey || (owner.place && owner.place.itemKey) || '';
    const name = nodeMachineName(owner) || '机器';
    if (!mt) {
      return {
        item: { key, displayName: name }, required: 1, missing: true, unverified: true,
        statusNote: key ? '制造路线未展开，请重新仿真' : '缺少设备物品映射', children: [],
      };
    }
    // 只改展示标题，不污染原始物品名或配方选择器里的 itemKey。
    return { ...mt, _sourceLabel: (mt.recipe || mt.routeId ? '制造 ' : '') + name };
  }

  function nodeTitle(n) {
    return n._sourceLabel || (n.item && n.item.displayName) || '?';
  }

  // Resolve references from this snapshot only. The first placement in page
  // order can be a reference to a full build nested under another machine.
  function machineSources(root) {
    const sources = new Map(), stack = [root];
    while (stack.length) {
      const n = stack.pop();
      if (!n) continue;
      for (const c of n.children || []) stack.push(c);
      const mt = n.machineTree;
      if (!mt) continue;
      stack.push(mt);
      const key = n.machineItemKey || n.place?.itemKey || n.place?.deviceId;
      if (!key || mt.shared || mt.statusNote === '设备制造依赖循环') continue;
      const old = sources.get(key);
      if (!old || (!(old.recipe || old.routeId) && (mt.recipe || mt.routeId))) sources.set(key,mt);
    }
    return sources;
  }

  function branchKey(n) {
    return JSON.stringify([n.item?.key, n.routeId || n.recipe?.recipeId, nodeMachineId(n),
      n.machineItemKey || n.place?.itemKey, !!n._place, !!n._reuse, !!(n.tool || n.sourceTool)]);
  }

  // 页面路径由图形和列表共用。普通原料仍用数字路径，放置 /p 的来源在 /p/g。
  function buildViewTree(root, maxView = 1600) {
    let count = 0, limited = false;
    const placed = new Set(), sources = machineSources(root);
    const pending = [];
    function wrap(n, path, synthetic) {
      if (!n) return null;
      if (count >= maxView) { limited=true; return null; }
      count++;
      const v = { node: n, path, synthetic: synthetic || null, children: [] };
      if (n.ghost) {
        const place = makePlaceNode(n);
        const branch = { node: place, path: path + '/p', synthetic: 'place', children: [] };
        v.children.push(branch);
        pending.push({ owner: n, branch });
      }
      const kids = Array.isArray(n.children) ? n.children : [];
      for (let i = 0; i < kids.length; i++) {
        if (!kids[i]) continue;
        // 机器子树的所有后代也标成 synthetic（它们的 UI path 带 /g，不能拿去当原配方树 path 用）。
        const cv = wrap(kids[i], path + '/' + i, synthetic || null);
        if (cv) v.children.push(cv);
      }
      return v;
    }
    // 先挂主配方的设备，避免深层零件抢走主分支的制造树。
    const view = wrap(root, '0', null);
    for (let i = 0; i < pending.length; i++) {
      const { owner, branch } = pending[i];
      const place = branch.node;
      const key = place.itemKey || place.deviceId;
      const cycle = owner.machineTree?.statusNote === '设备制造依赖循环';
      if (key && placed.has(key) && !cycle) {
        place._reuse = true;
        place.item.displayName = '复用 ' + place.machineName;
        continue;
      }
      const source = machineSource(owner, cycle ? owner.machineTree : sources.get(key));
      if (key && !cycle) placed.add(key);
      const child = wrap(source, branch.path + '/g', 'machine');
      if (child) branch.children.push(child);
    }
    if (maxView===S.viewLimit) S.moreNodes=limited;
    return view;
  }

  function viewHasMissing(v) {
    if (!v) return false;
    if (v.node?.progress && !['READY','CHECKED'].includes(v.node.progress)) return true;
    if (v.node && (v.node.missing || v.node.truncated || v.node.unverified)) return true;
    for (const c of (v.children || [])) if (viewHasMissing(c)) return true;
    return false;
  }

  /** 视图树扁平化（仅展开可视分支）；返回项带 node/path/expandable/collapsed/synthetic。 */
  function flattenTree(root, collapsed, missingOnly, limit = 1600) {
    const out = [];
    const viewRoot = buildViewTree(root,limit);
    (function walk(v, depth) {
      if (!v) return;
      const kids = v.children || [];
      const visible = [];
      for (const c of kids) {
        if (!c) continue;
        if (missingOnly && !viewHasMissing(c)) continue;
        visible.push(c);
      }
      const expandable = visible.length > 0;
      const col = expandable && collapsed.has(v.path);
      out.push({ node: v.node, depth, path: v.path, expandable, collapsed: col, synthetic: v.synthetic || null });
      if (!expandable || col) return;
      for (const c of visible) walk(c, depth + 1);
    })(viewRoot, 0);
    return out;
  }

  function simulationWarnings(sim, tree) {
    const warnings = [];
    if (sim.status === 'UNKNOWN') {
      const limit = {
        NODES: '达到节点上限 ' + sim.nodes,
        TIME: '达到时间上限',
        DEPTH: '达到递归深度上限',
        CANDIDATES: '达到候选配方上限',
        ALTERNATIVES: '达到替代材料上限',
        CANCELLED: '已取消',
      }[sim.truncation];
      warnings.push(limit ? '仿真未判定 · ' + limit : '仿真未判定');
    }
    const tools = allTools(tree);
    if ((sim.status === 'UNKNOWN' && sim.toolTruncated) ||
        tools.some(toolPending)) warnings.push('工具制造搜索预算耗尽');
    if (tools.some(n => n.tool.shortage && !toolPending(n))) warnings.push('工具或耐久不足');
    else if (sim.unverifiedTools) warnings.push('工具待核实');

    // 主配方可行时，设备制造仍可能只展开了一部分。按设备去重，独立汇报各类缺口。
    const issues = new Set(), seen = new Set();
    function visit(n, device) {
      if (!n) return;
      if (n.stationMissing && n.recipe?.kind === 'CRAFTING_3X3') issues.add('缺少 3×3 工作台');
      if (device) {
        if (n.unverified || n.truncated || toolPending(n)) issues.add('设备制造未核实');
        if (n.missing && !n.recipe && !n.tool && !n.unverified && !n.truncated) {
          if (n.statusNote === '设备制造依赖循环') issues.add('设备制造依赖循环');
          else if (n.shortage === 'gather') issues.add('建设材料需采集');
          else issues.add('设备制造有缺口');
        }
      }
      if (n.ghost) {
        const key = n.machineItemKey || n.path;
        if (!seen.has(key)) {
          seen.add(key);
          if (n.machineTree) visit(n.machineTree, true);
          else issues.add('设备制造未核实');
        }
      }
      for (const child of n.children || []) visit(child, device);
    }
    visit(tree, false);
    return warnings.concat([...issues]);
  }

  function toolPending(n) {
    return n.tool?.shortage > 0 && (n.unverified || n.tool.reason?.includes('预算耗尽'));
  }

  /** 收集 witness/plan 里所有 ghost 步骤（按 机器ID+Tier 去重；含 machineTree 内的嵌套 ghost）。 */
  function collectGhostMachines(root) {
    const seen = Object.create(null);
    const out = [];
    (function walk(n) {
      if (!n) return;
      if (n.ghost) {
        const mid = nodeMachineId(n) || nodeMachineName(n) || '?';
        const t = nodeMachineTier(n);
        const key = mid + '|' + (t == null ? '' : t);
        if (!seen[key]) {
          seen[key] = true;
          out.push({
            machineId: nodeMachineId(n),
            machineName: nodeMachineName(n),
            minTier: t,
            deviceId: (n.place && n.place.deviceId) || '',
            itemKey: (n.place && n.place.itemKey) || n.machineItemKey || '',
            count: 1,
          });
        }
      }
      const kids = n.children || [];
      for (let i = 0; i < kids.length; i++) walk(kids[i]);
      if (n.machineTree) walk(n.machineTree);
    })(root);
    return out;
  }

  /** 待建机器清单：优先用仿真状态里的 ghostMachines，其次从树里数 ghost 节点（去重）。 */
  function ghostListFor(sim, tree) {
    if (sim && Array.isArray(sim.ghostMachines) && sim.ghostMachines.length) return sim.ghostMachines;
    const fromTree = collectGhostMachines(tree);
    if (fromTree.length) return fromTree;
    if (sim && typeof sim.ghostCount === 'number' && sim.ghostCount > 0) {
      const n = Math.min(99, sim.ghostCount);
      const arr = [];
      for (let i = 0; i < n; i++) arr.push({ machineName: '', machineId: '', minTier: null });
      return arr;
    }
    return [];
  }

  function ghostLabel(g) {
    if (!g) return '待建机器';
    const name = g.machineName || g.machineId || '待建机器';
    return name + (g.minTier != null ? ' T' + g.minTier : '');
  }

  const progressChips = {
    WAIT: ['未求解','muted'], SEARCH: ['求解中','searching'],
    PARTIAL: ['部分完成','warn'], READY: ['来源已通','ok'],
    CHECKED: ['单支已核算','ok'], GATHER: ['待采集','gather'], DEAD: ['无可用来源','err'],
    LOOP: ['循环已排除','muted'], UNKNOWN: ['待核实','warn'],
  };

  // A cancelled or interrupted solve can leave its last live draft unchanged.
  function endedDraft(n) {
    return S.simResult?.state !== 'RUNNING' && ['SEARCH','WAIT','PARTIAL'].includes(n.progress);
  }

  function chipInfo(fn) {
    const n = fn.node;
    if (endedDraft(n)) return progressChips.UNKNOWN;
    if (n.progress) return progressChips[n.progress] || progressChips.WAIT;
    const kids = n.children || [];
    let anyChildMissing = false;
    for (const c of kids) if (c && c.missing) { anyChildMissing = true; break; }
    const stationMiss = !!n.stationMissing;
    const leaf = n.missing && (!anyChildMissing || stationMiss);
    const upstream = n.missing && !leaf;
    if (n.tool) {
      const t = n.tool;
      if (toolPending(n)) return ['工具待核实', 'warn'];
      if (t.shortage && t.reason?.includes('依赖循环')) return ['依赖循环', 'err'];
      if (t.shortage) return ['缺 ' + t.shortage + ' 次', 'err'];
      if (t.made) return ['制造 ×' + t.made, 'accent'];
      return [t.pieces.every(p => p.reusable) ? '复用' : '工具 · ' + t.requested + ' 次', 'ok'];
    }
    if (n._reuse) return ['复用', 'muted'];
    if (n._place) return ['放置', 'accent'];
    if (n.statusNote === '分批取得') return ['分批取得','accent'];
    if (n.truncated) return ['未展开完', 'warn'];
    if (n.stationMissing && n.recipe && n.recipe.kind === 'CRAFTING_3X3') return ['缺工作台', 'err'];
    if (n.statusNote === '设备制造依赖循环') return ['依赖循环', 'err'];
    if (n.ghost) return ['待建机器', 'warn'];
    if (n.unverified && n.statusNote?.includes('循环')) return ['循环已截断','err'];
    if (n.unverified && n.statusNote?.includes('催化剂')) return ['缺催化剂','err'];
    if (n.unverified && n.statusNote?.includes('水源')) return ['缺水源','err'];
    if (n.unverified && n.statusNote?.includes('维度')) return ['维度受限','warn'];
    if (n.unverified && !n.recipe && !n.catalyst && n.statusNote?.includes('来源')) return ['无可用来源','err'];
    if (n.unverified) return [n.catalyst ? '工具待核实' : '待核实', 'warn'];
    if (S.simResult?.joint && n.missing && !n.recipe && !n.catalyst && !kids.length) {
      const net = Math.max(0, n.required - (n.stock || 0) - (n.earlier || 0));
      return ['待采集 ' + net + (n.item?.fluid ? ' mB' : ' 件'), 'warn'];
    }
    if (n.shortage === 'gather') {
      const amt = Math.max(1, (n.required || 0) - (n.stock || 0) - (n.earlier || 0));
      return ['待采集 ' + amt + (n.item && n.item.fluid ? ' mB' : ''), 'warn'];
    }
    if (!n.recipe && n.missing && n.statusNote?.includes('配方需要 T')) return ['电压不足', 'err'];
    if (n.shortage === 'untraced') return ['来源未找到', 'warn'];
    if (leaf) return [stationMiss ? '缺机器' : '缺原料', 'err'];
    if (upstream) return ['缺前置', 'warn'];
    if (fn.collapsed) return ['已折叠 (' + kids.length + ')', 'muted'];
    if (n.crafted > 0) return ['合成 ×' + n.crafted, 'accent'];
    if (!n.missing && n.earlier > 0 && !n.recipe) return [(n.catalyst ? '复用' : '余料 ×' + n.earlier), 'accent'];
    if (n.catalyst) return [n.statusNote === '机内已装' ? '机内已装' : n.stock ? '库存复用' : '复用', 'accent'];
    if (n.stock > 0) return ['库存 ×' + n.stock, 'ok'];
    if (n.recipe) return ['配方', 'accent'];
    return ['', 'muted'];
  }

  function statusLine(fn) {
    const n = fn.node;
    if (endedDraft(n)) return n.statusNote?.includes('循环已排除') ? n.statusNote : '本轮结束，前置未完全核实';
    if (n.progress) return n.statusNote || '';
    if (n.tool) {
      const t = n.tool;
      const grades = [...new Set(t.pieces.map(u =>
        [materialName(u.material), u.grade >= 0 ? u.grade + '级' : ''].filter(Boolean).join(' ')).filter(Boolean))];
      const parts = [grades.join(' / ')];
      if (t.reason) parts.push(t.reason);
      else if (t.pieces.every(u => u.reusable)) parts.push('无损');
      else {
        const left = t.pieces.reduce((s,u) => s + Math.max(0,u.after),0);
        parts.push('用 ' + t.requested + ' 次', '余 ' + left + ' 次');
      }
      return parts.filter(Boolean).join(' · ');
    }
    if (n._reuse) return '共用本单设备';
    if (n.statusNote==='分批取得') return '各批次的来源见下方';
    if (n._place) return '放入工作区';
    if (n.truncated) return '部分依赖未展开';
    if (n.unverified && !n.recipe) return n.statusNote || '待核实';
    if (n.ghost) {
      const bits = ['待建'];
      const mn = nodeMachineName(n);
      if (mn) bits.push(mn);
      const t = nodeMachineTier(n);
      if (t != null) bits.push('T' + t);
      if (n.statusNote) bits.push(n.statusNote);
      return bits.join(' · ');
    }
    const bits = [];
    if (n.missing && n.recipe == null && n.shortage !== 'gather' && n.shortage !== 'untraced') bits.push('缺料');
    const station = n.station && n.station.displayName ? n.station.displayName : '';
    if (station) bits.push(station);
    let text = n.statusNote || '';
    if (station && text && text !== station && text.indexOf(station) < 0) text = station + ' · ' + text;
    else if (station && !text) text = station;
    if (bits.length) return bits.concat([text]).filter(Boolean).join(' · ');
    return text || (n.recipe ? '' : '已有库存');
  }

  // ---------------------------------------------------------------- status / polling
  async function refreshTree(force) {
    if (S.busy) return;
    S.busy = true;
    try {
      const args = {};
      if (S.entryId) args.entryId = S.entryId;
      if (!force && S.revision) args.knownRevision = S.revision;
      const r = await tool('autobuild_tree_status', args);
      if (!r.ok) { $('treeStatus').textContent = '失败: ' + (r.message || r.error || ''); return; }
      if (r.unchanged) {
        S.preview = r.preview || S.preview;
        renderStatus();
      } else {
        applyStatus(r);
      }
    } catch (e) {
      $('treeStatus').textContent = '读取失败: ' + (e.message || e);
    } finally {
      S.busy = false;
    }
  }

  function applyStatus(r) {
    setWorld(r.worldKey || '');
    const prevEntryId = S.entryId, previous = S.entry;
    S.entries = r.entries || [];
    S.revision = r.revision || null;
    S.preview = r.preview || {};
    S.entry = r.entry || null;
    S.plan = r.plan || null;
    S.entryId = S.entry ? S.entry.entryId : null;
    S.indexReady = !!r.recipeIndexReady;
    if (prevEntryId !== S.entryId || previous?.entryId === S.entryId &&
        (previous?.count !== S.entry?.count || previous?.item?.key !== S.entry?.item?.key)) {
      S.collapsed = new Set();
      // 换了条目：旧条目的仿真轮询/结果全部作废（旧回包按 token + entryId 丢弃）。
      resetSimulation();
      closeMachineModal();
    }
    S.loaded = true;
    renderAll();
  }

  async function tick() {
    const tab = $('tabTree');
    if (!tab || tab.offsetParent === null) return;
    if (S.pollBusy) return;
    S.pollBusy = true;
    try { await refreshTree(false); } finally { S.pollBusy = false; }
  }

  // ---------------------------------------------------------------- render
  function renderAll() {
    renderEntrySelect();
    renderStatus();
    renderPlanInfo();
    applyViewMode();
    renderZoomLabel();
    renderTree();
  }

  function applyViewMode() {
    const gv = $('treeView'), lv = $('treeListView');
    const gb = $('btnTreeViewGraph'), lb = $('btnTreeViewList');
    if (gv) gv.style.display = S.viewMode === 'graph' ? '' : 'none';
    if (lv) lv.style.display = S.viewMode === 'list' ? '' : 'none';
    if (gb) gb.classList.toggle('on', S.viewMode === 'graph');
    if (lb) lb.classList.toggle('on', S.viewMode === 'list');
    const zoom = $('treeZoom');
    if (zoom) zoom.style.display = S.viewMode === 'graph' ? '' : 'none';
  }

  // 缩放 / 适应都交给 Vue Flow（@vue-flow/core 的 viewport）；label 由 viewportChange 事件更新。
  function renderZoomLabel() { /* Vue Flow 的 viewport-change 会写 #treeZoomLabel */ }
  function zoomIn() { const f = window.__treeFlow; if (f && f.zoomIn) { try { f.zoomIn(); } catch (e) { /* ignore */ } } }
  function zoomOut() { const f = window.__treeFlow; if (f && f.zoomOut) { try { f.zoomOut(); } catch (e) { /* ignore */ } } }
  function zoomFit() { const f = window.__treeFlow; if (f && f.fitView) { try { f.fitView(); } catch (e) { /* ignore */ } } }

  function renderEntrySelect() {
    syncPolicy();
    // 页面已没有「合成队列」下拉；这里只更新工具条状态与顶部目标 chips。
    const manualBtn = $('btnTreeManual');
    if (manualBtn) {
      manualBtn.textContent = S.entry && S.entry.manualTree ? '手动树：开' : '手动树：关';
      manualBtn.classList.toggle('on', !!(S.entry && S.entry.manualTree));
    }
    const missBtn = $('btnTreeMissing');
    if (missBtn) { missBtn.textContent = S.missingOnly ? '显示全部分支' : '只看缺口'; missBtn.classList.toggle('on', S.missingOnly); }
    const expBtn = $('btnTreeExpand');
    if (expBtn) { expBtn.textContent = S.collapsed.size === 0 ? '收起次级' : '全部展开'; expBtn.classList.toggle('on', S.collapsed.size > 0); }
    renderTargetHeader();
  }

  function renderTargetHeader() {
    const host = $('treeTargetChips');
    if (!host) return;
    if (window.GtnhIcons) window.GtnhIcons.release(host);
    host.textContent = '';
    if (!S.entry) {
      host.appendChild(el('span', 'tree-target-empty', '未选择物品'));
      return;
    }
    const it = S.entry.item;
    if (it && it.key && window.GtnhIcons) {
      host.appendChild(window.GtnhIcons.make(it.key, it.displayName || '', 'target-ico'));
    }
    host.appendChild(el('span', 'tree-target-name', (S.entry.displayName || (it && it.displayName) || '?') + ' ×' + S.entry.count));
    if (it && it.key) host.appendChild(el('span', 'tree-target-id', it.key));
    const sim = S.simResult;
    const ghosts = sim?.joint ? [] : ghostListFor(sim, S.simTree);
    if (sim?.mode === 'TOP_UP') {
      host.appendChild(el('span', 'chip muted', '库存抵扣 ' + sim.stockCovered + ' · 需生产 ' + sim.needed));
    }
    if (sim?.joint) {
      const msg = sim.revision ? 'v'+sim.revision+' · '+(sim.needed ? sim.summary : '库存已满足') :
        S.simTree?.progress ? (sim.state==='RUNNING'?'求解草图 · ':'诊断树 · ')+sim.phase : S.simTree ? '诊断 · '+sim.summary : sim.phase || '准备仿真';
      host.appendChild(el('span','chip '+(sim.canPreview?'ok':'warn'),msg));
    } else if (sim && sim.state === 'READY' && (S.simTree || ghosts.length || sim.status === 'UNKNOWN')) {
      const warnings = simulationWarnings(sim, S.simTree);
      if (warnings.length) {
        for (const msg of warnings) host.appendChild(el('span', 'chip warn', msg));
      } else if (sim.status === 'FEASIBLE') {
        if (ghosts.length) host.appendChild(el('span', 'chip warn', '主配方可行 · 待建机器 ' + ghosts.length));
        else host.appendChild(el('span', 'chip ok', '仿真可行' + (sim.gaps > 0 ? ' · 需采集' : '')));
      } else host.appendChild(el('span', 'chip err', '仿真 ' + (sim.status || '不可行')));
    } else if (sim && sim.state === 'RUNNING') {
      host.appendChild(el('span', 'chip warn tree-spinner', '仿真求解中…'));
    } else if (S.plan) host.appendChild(el('span', 'chip ' + (S.plan.success ? 'ok' : 'err'), S.plan.success ? '可制作' : '不可制作'));
    else host.appendChild(el('span', 'chip muted', '待规划'));
    if (S.entry.running) host.appendChild(el('span', 'chip accent', '执行中'));
    if (S.entry.manualTree) host.appendChild(el('span', 'chip warn', '手选'));
    if (window.GtnhIcons) window.GtnhIcons.observe(host);
  }

  function renderStatus() {
    renderProgress(S.simResult);
    const box = $('treeStatus');
    if (!box) return;
    box.textContent = '';
    const s = S.entry, p = S.preview || {};
    if (!s) { box.appendChild(el('span', 'chip muted', '未选物品 · 在右侧搜索并点一个物品')); return; }
    if (S.simResult?.joint) {
      const sim = S.simResult;
      box.appendChild(el('span','chip '+(sim.canPreview?'ok':'warn'),sim.canPreview?'可预览工单':
        sim.outcome==='SHORTAGE'?'材料不齐':sim.outcome==='UNRESOLVED'?'来源待核实':sim.outcome==='BLOCKED'?'条件待核实':
        sim.outcome==='UNREACHABLE'?'当前库存不可达':sim.revision ? (sim.needed?'待重新仿真':'库存已满足') :
        sim.state==='RUNNING'?'正在求解':sim.phase || '未完成'));
      return;
    }
    if (p.pending) box.appendChild(el('span', 'chip warn tree-spinner', '规划中…'));
    if (p.showingPrevious) box.appendChild(el('span', 'chip warn', '显示上次快照'));
    if (S.simTree) {
      const feasible = S.simResult?.status === 'FEASIBLE';
      box.appendChild(el('span', 'chip ' + (feasible ? 'ok' : 'warn'), feasible ? '仿真见证树' : '仿真残缺树'));
      const gn = ghostListFor(S.simResult, S.simTree).length;
      if (gn > 0) box.appendChild(el('span', 'chip warn', '待建机器 ' + gn));
    } else if (S.simResult && S.simResult.state === 'RUNNING') {
      box.appendChild(el('span', 'chip warn tree-spinner', '仿真求解中…'));
    }
    else if (S.plan) box.appendChild(el('span', 'chip muted', S.plan.source === 'snapshot' ? '预览快照' : (S.plan.source === 'lastPlan' ? '上次计划' : (S.plan.source || '计划'))));
    if (!S.indexReady) box.appendChild(el('span', 'chip warn', '配方索引准备中'));
    if (!box.childNodes.length) box.appendChild(el('span', 'chip muted', '就绪'));
  }

  function renderPlanInfo() {
    const box = $('treePlanInfo');
    if (!box) return;
    box.textContent = '';
    if (S.simResult?.joint) {
      const sim = S.simResult;
      for (const g of sim.ghostMachines || []) box.appendChild(el('span','chip warn','待建 '+ghostLabel(g)));
      return;
    }
    if (S.simTree) {
      const sim = S.simResult || {};
      if (sim.summary) {
        const sm = el('span', 'tree-summary', sim.summary);
        sm.title = sim.summary;
        box.appendChild(sm);
      }
      for (const g of (sim.gapList || [])) {
        const text = '缺口 ' + (g.itemName || g.itemKey || '?') + ' ×' + g.missingCount + (g.detail ? ' · ' + g.detail : '');
        const ch = el('span', 'chip ' + (sim.status === 'FEASIBLE' ? 'warn' : 'err'), text);
        ch.title = text;
        box.appendChild(ch);
      }
      const ghosts = ghostListFor(sim, S.simTree);
      for (const g of ghosts) {
        const text = '待建 ' + ghostLabel(g) + (g.count > 1 ? ' · ' + g.count + ' 步共用' : '');
        const ch = el('span', 'chip warn', text);
        ch.title = text + (g.itemKey ? ' · 机器物品 ' + g.itemKey : '') + (g.deviceId ? ' · 设备 ' + g.deviceId : '');
        box.appendChild(ch);
      }
      if (ghosts.length) {
        const ch = el('span', 'chip warn', '下单时核算补建费用');
        ch.title = '允许补机器时，先核对工作区、槽位和材料，再确认工单';
        box.appendChild(ch);
      }
      box.appendChild(el('span', 'chip muted', '仿真见证树'));
      return;
    }
    const p = S.plan;
    if (!p) return;
    if (p.summary) {
      const sm = el('span', 'tree-summary', p.summary);
      sm.title = p.summary;
      box.appendChild(sm);
    }
    if (p.missing && p.missing.length) {
      for (const m of p.missing) {
        const text = '缺口 ' + (m.item ? m.item.displayName : '?') + ' ×' + m.missingCount + (m.reason ? ' · ' + m.reason : '');
        const ch = el('span', 'chip err', text);
        ch.title = text;
        box.appendChild(ch);
      }
    }
    for (const t of [p.routeMaterialShortfalls, p.routeStationShortfalls, p.routeDiagnosticNote]) {
      if (!t) continue;
      const ch = el('span', 'chip warn', t);
      ch.title = t;
      box.appendChild(ch);
    }
    if (p.truncated) box.appendChild(el('span', 'chip warn', '树过大 · 已截断'));
  }

  function clearFlowGraph() {
    const flow = window.__treeFlow;
    if (flow && flow.setGraph) { try { flow.setGraph([], [], { fit: false }); } catch (e) { /* ignore */ } }
  }

  function renderTree() {
    const listHost = $('treeListView');
    const empty = $('treeEmpty');
    const root = S.simTree || (!S.simResult?.joint && S.plan && S.plan.root);
    S.treeRoot = root || null;
    const legend=$('treeDraftLegend');
    if (legend) {
      legend.hidden=!root?.progress;
      legend.classList.toggle('ended', S.simResult?.state!=='RUNNING');
      $('treePlanLegend').hidden=!!root?.progress;
    }
    $('btnTreeMore').hidden = true;
    if (!root) {
      S.flat = [];
      clearFlowGraph();
      if (empty) {
        empty.hidden = false;
        const t = $('treeEmptyTitle'), sb = $('treeEmptySub');
        if (S.simResult?.joint) {
          if (t) t.textContent = S.simResult.connection ? '正在重新连接' : S.simResult.phase || '正在准备仿真';
          if (sb) {
            const sim=S.simResult;
            const path=sim.state==='RUNNING' ? sim.currentPath : '';
            sb.textContent=path ? '当前依赖 · '+compactPath(path) :
              sim.connection || sim.issue || sim.notice || sim.summary ||
              (sim.state==='RUNNING' ? '分析完成后将显示合成树和物料清单' : '本轮没有取得完整方案');
            sb.title=path || sb.textContent;
          }
        } else {
        if (t) t.textContent = S.entry ? '暂无配方树' : '选一个物品开始';
        if (sb) sb.textContent = S.entry
          ? '在右侧点选物品即可自动仿真出树；也可用上方「自动规划」或「仿真求解」重算'
          : '在右侧搜索并点一个物品，左侧就会自动仿真并显示它的配方树';
        }
      }
      if (listHost) {
        window.GtnhIcons?.release(listHost);
        listHost.textContent = '';
      }
      if (S.machine && S.simResult?.joint) closeMachineModal();
      return;
    }
    if (empty) empty.hidden = true;
    S.flat = flattenTree(root, S.collapsed, S.missingOnly,S.viewLimit);
    if (S.machine && S.simResult?.joint) {
      const current=S.flat.find(f=>f.path===S.machine.path)?.node;
      if (!current || branchKey(current)!==branchKey(S.machine.node)) closeMachineModal();
    }
    $('btnTreeMore').hidden = !S.moreNodes;
    if (listHost && (!root.progress || S.viewMode==='list')) {
      const scroll=listHost.scrollTop;
      renderTreeList(listHost);
      if (root.progress) listHost.scrollTop=scroll;
    } else if (listHost?.childElementCount) {
      window.GtnhIcons?.release(listHost);
      listHost.replaceChildren();
    }
    renderTreeGraph();
  }

  function renderTreeList(view) {
    if (window.GtnhIcons) window.GtnhIcons.release(view);
    view.textContent = '';
    for (const fn of S.flat) {
      const n = fn.node;
      const row = el('div', 'tree-row' + (n.missing ? ' missing' : '') + (n.ghost ? ' ghost' : '') + (n._place ? ' place' : ''));
      row.tabIndex = -1;
      row.style.paddingLeft = (6 + fn.depth * 16) + 'px';
      const arrow = el('span', 'tree-arrow', fn.expandable ? (fn.collapsed ? '▸' : '▾') : '·');
      if (fn.expandable) {
        arrow.title = fn.collapsed ? '展开' : '折叠';
        arrow.onclick = (ev) => {
          ev.stopPropagation();
          if (S.collapsed.has(fn.path)) S.collapsed.delete(fn.path); else S.collapsed.add(fn.path);
          renderTree();
        };
      }
      row.appendChild(arrow);
      row.appendChild(el('span', 'tree-item', '▪'));
      if (window.GtnhIcons && n.item && n.item.key) {
        row.appendChild(window.GtnhIcons.make(n.item.key, n.item.displayName || '', 'tree-ico'));
      }
      row.appendChild(el('span', 'tree-name', nodeTitle(n) + (n._place ? '' : ' ×' + n.required)));
      if (n._place && !n._reuse) {
        const action = el('button', 'tree-machine-ico placement-action');
        action.type = 'button';
        action.title = '查看放置步骤';
        action.setAttribute('aria-label', action.title);
        action.onclick = (ev) => { ev.stopPropagation(); openMachine(fn.path); };
        row.appendChild(action);
      } else if (!n._place && nodeHasMachineInfo(n) && window.GtnhIcons) {
        const mi = window.GtnhIcons.make(nodeMachineIcon(n), '', 'tree-machine-ico');
        mi.title = '查看机器状态：' + (nodeMachineName(n) || '机器') + (n.ghost ? '（待建）' : '');
        mi.onclick = (ev) => { ev.stopPropagation(); openMachine(fn.path); };
        row.appendChild(mi);
      }
      const ci = chipInfo(fn);
      row.appendChild(chip(ci[0], ci[1]));
      row.appendChild(el('span', 'tree-sub', statusLine(fn) + (n.recipe && n.batches > 1 ? ' · ×' + n.batches + ' 批' : '')));
      row.title = n.tool ? '点击查看工具分配与耐久' : n._place ? '点击查看放置 / 机器状态' : (n.ghost ? '待建机器：点击查看配方 / 机器状态' : '点击查看/选择配方');
      if (n.progress) row.title=statusLine(fn)+' · 点击查看候选来源';
      row.onclick = () => openPath(fn.path);
      view.appendChild(row);
    }
    if (S.missingOnly && S.flat.length === 1 && S.treeRoot && !S.treeRoot.missing && !S.treeRoot.progress) {
      view.appendChild(el('div', 'empty-state', '当前没有缺口'));
    }
    if (window.GtnhIcons) window.GtnhIcons.observe(view);
  }

  function toggleCollapse(path) {
    if (S.collapsed.has(path)) S.collapsed.delete(path); else S.collapsed.add(path);
    renderTree();
  }

  function openPath(path) {
    const fn = S.flat.find((x) => x.path === path);
    // 「放置」虚拟节点没有配方：点它 = 看放置/待建机器信息。
    if (fn?.node.progress) return showSources(fn.node);
    if (fn?.node.tool) return showTools(fn.node);
    if (fn && fn.node && fn.node._place) { openMachine(path); return; }
    openDialog(path);
  }

  /**
   * 多叉节点树 → Vue Flow（@vue-flow/core）的 nodes/edges。
   * 布局沿用原来手写的 walk（按 path 前缀还原父子，叶子均分宽度、父居中）；
   * 平移 / 滚轮缩放 / 适应 / 控件由 Vue Flow 提供（不再自己算总宽高和 scale）。
   */
  function renderTreeGraph() {
    const flow = window.__treeFlow;
    const flat = S.flat || [];
    if (!flat.length) { clearFlowGraph(); return; }
    if (!flow || !flow.setGraph) return;
    const kidsByParent = new Map();
    for (const fn of flat) {
      if (fn.path === '0') continue;
      const p = fn.path.substring(0, fn.path.lastIndexOf('/'));
      if (!kidsByParent.has(p)) kidsByParent.set(p, []);
      kidsByParent.get(p).push(fn);
    }
    const NW = 224, NH = 58, HG = 18, VG = 58, PAD = 24;
    let cursor = 0, maxDepth = 0;
    const recs = [];
    function walk(fn, depth) {
      if (depth > maxDepth) maxDepth = depth;
      const kids = kidsByParent.get(fn.path) || [];
      let x;
      if (!kids.length) { x = cursor; cursor += NW + HG; }
      else {
        const xs = kids.map((k) => walk(k, depth + 1).x);
        x = (Math.min.apply(null, xs) + Math.max.apply(null, xs)) / 2;
      }
      const rec = { fn, depth, x, y: PAD + depth * (NH + VG) };
      recs.push(rec);
      return rec;
    }
    const anchor=walk(flat[0], 0);
    const offset=S.simTree?.progress ? anchor.x : 0;

    const nodes = recs.map((r) => {
      const fn = r.fn, n = fn.node, ci = chipInfo(fn);
      const nm = nodeTitle(n);
      const mn = nodeMachineName(n);
      const mt = nodeMachineTier(n);
      let tooltip = nm + ' ×' + n.required + ' · ' + (ci[0] || '') + ' · 点击查看/选择配方';
      if (n.ghost) tooltip = nm + ' ×' + n.required + ' · 待建机器：' + (mn || '?') + (mt != null ? ' T' + mt : '') + ' · 点击查看配方；点机器图标看机器状态';
      if (n.tool) tooltip = nm + ' · ' + statusLine(fn) + ' · 点击查看工具分配与耐久';
      if (n._place) tooltip = (n.item ? n.item.displayName : '放置机器') + ' · 点击查看放置 / 机器状态';
      return {
        id: fn.path,
        type: 'tree',
        position: { x: PAD + r.x - offset, y: r.y },
        data: {
          path: fn.path,
          branchKey: branchKey(n),
          label: nm,
          qty: n.required,
          chip: ci[0] || '',
          tone: ci[1] || 'muted',
          sub: statusLine(fn),
          missing: !!n.missing,
          collapsed: !!fn.collapsed,
          expandable: !!fn.expandable,
          ghost: !!n.ghost,
          place: !!n._place,
          placementAction: !!n._place && !n._reuse,
          iconKey: (n.item && n.item.key) || '',
          fallback: nm ? nm.slice(0, 1) : '?',
          machineIcon: nodeHasMachineInfo(n) ? nodeMachineIcon(n) : '',
          machineFallback: (mn || '机').slice(0, 1),
          machineHint: '查看机器状态：' + (mn || '机器') + (mt != null ? ' · T' + mt : '') + (n.ghost ? '（待建）' : ''),
          tooltip: n.progress ? nm+' · '+ci[0]+' · '+statusLine(fn)+' · 点击查看候选来源' : tooltip,
        },
        sourcePosition: 'bottom',
        targetPosition: 'top',
        draggable: false,
        selectable: false,
        connectable: false,
        style: { width: NW + 'px' },
      };
    });
    const edges = [];
    for (const r of recs) {
      if (r.fn.path === '0') continue;
      const p = r.fn.path.substring(0, r.fn.path.lastIndexOf('/'));
      const missing = !!r.fn.node.missing;
      const ghost = !!r.fn.node.ghost;
      const place = !!r.fn.node._place;
      const edgeStyle = { strokeWidth: 1.8 };
      if (ghost) { edgeStyle.stroke = '#d97706'; edgeStyle.strokeDasharray = '5 4'; }
      else if (place) { edgeStyle.stroke = '#94a3b8'; edgeStyle.strokeDasharray = '4 4'; }
      else edgeStyle.stroke = missing ? '#e0796f' : '#a9b4c4';
      edges.push({
        id: 'e:' + r.fn.path,
        source: p,
        target: r.fn.path,
        type: 'default',
        animated: false,
        style: edgeStyle,
      });
    }
    // 新树（换条目 / 规划↔仿真切换）自动 fit；折叠展开不重置视角。
    const token = (S.entryId || '') + '|' + (S.simTree?.progress ? 'draft'+S.simResult.serial : S.simTree ? 'sim' : 'plan');
    const fit = S.flowToken !== token || (S.simTree?.progress && !S.draftExpanded && flat.length>1);
    if (S.simTree?.progress && flat.length>1) S.draftExpanded=true;
    S.flowToken = token;
    try { flow.setGraph(nodes, edges, { fit, incremental:!!S.simTree?.progress && !fit }); } catch (e) { /* ignore */ }
  }
  // ---------------------------------------------------------------- entry actions
  async function selectEntry(entryId) {
    if (!entryId) return;
    try {
      const r = await tool('autobuild_tree_select', { entryId });
      if (!r.ok) { toast(r.message || r.error || '选择失败', true); return; }
      S.entryId = entryId;
      S.revision = null;
      S.collapsed = new Set();
      resetSimulation();
      closeMachineModal();
      await refreshTree(true);
    } catch (e) { toast(String(e.message || e), true); }
  }

  async function act(fn, okMsg) {
    try {
      const r = await fn();
      if (r && r.ok === false) { toast(r.message || r.error || '失败', true); return null; }
      if (okMsg) toast(okMsg);
      return r;
    } catch (e) { toast(String(e.message || e), true); return null; }
  }

  // ---------------------------------------------------------------- recipe dialog
  function closeDialog() {
    clearTimeout(S.choicesTimer);
    S.dialog = null;
    const m = $('treeModal');
    if (m) m.style.display = 'none';
  }

  function openDialog(path) {
    const fn = S.flat.find((x) => x.path === path);
    const node = fn ? fn.node : (S.plan && S.plan.root);
    if (!node || !node.item) return;
    const entry = S.entry || {};
    S.dialog = {
      // machineTree / 放置 等合成出来的虚拟节点，path 不在原配方树里 → 不带 path，让后端按 item 找；
      // 找不到时配方弹窗会显示 NODE_NOT_FOUND，不影响树的显示与机器弹窗。
      path: (fn && fn.synthetic) ? null : path,
      itemKey: (node.item && node.item.key) || '',
      node,
      mode: (entry.manualTree || !node.recipe) ? 'all' : 'feasible',
      processKind: null, processMap: null,
      save: 'favorite', choices: null, loading: false,
    };
    $('treeModal').style.display = 'flex';
    renderDialog();
    // 默认保存模式：该物品已有样板 → 样板，否则收藏（与游戏内配方菜单一致）
    tool('autobuild_patterns_list', {}).then((pl) => {
      if (!S.dialog) return;
      const has = (pl.patterns || []).some((x) => x.itemKey === node.item.key);
      S.dialog.save = has ? 'pattern' : 'favorite';
      renderDialog();
    }).catch(() => {});
    fetchChoices();
  }

  async function fetchChoices() {
    const d = S.dialog;
    if (!d) return;
    clearTimeout(S.choicesTimer);
    d.loading = true;
    renderDialogBody();
    try {
      const args = { entryId: S.entryId, mode: d.mode };
      if (d.path) args.path = d.path;
      else if (d.itemKey) args.item = d.itemKey;
      if (d.processKind) args.processKind = d.processKind;
      if (d.processMap) args.processMap = d.processMap;
      const r = await tool('autobuild_tree_recipe_choices', args);
      if (S.dialog !== d) return;
      d.loading = false;
      d.choices = r;
      renderDialog();
      if (d.mode === 'feasible' && r.ok && r.finished === false) S.choicesTimer = setTimeout(fetchChoices, 500);
    } catch (e) {
      if (S.dialog === d) { d.loading = false; d.choices = { ok: false, error: String(e.message || e) }; renderDialog(); }
    }
  }

  function renderDialog() {
    const d = S.dialog;
    if (!d) return;
    $('modalTitle').textContent = '配方 · ' + (d.node.item ? d.node.item.displayName : '?');
    const sub = $('modalSub');
    sub.textContent = '';
    if (S.simTree && S.simResult?.joint) {
      sub.append(button('本轮候选来源', () => { closeDialog(); showSources(d.node); }));
    }
    sub.appendChild(el('span', null, '保存模式: '));
    for (const [key, label] of [['favorite', '♥ 收藏'], ['pattern', '❏ 样板'], ['order', '仅本单']]) {
      const b = el('button', 'sm modebtn ' + (d.save === key ? 'on' : ''), label);
      b.style.marginLeft = '4px';
      b.onclick = () => { d.save = key; renderDialog(); };
      sub.appendChild(b);
    }
    sub.appendChild(el('span', 'muted', '  点选配方按此模式保存'));
    renderDialogBody();
  }

  function renderDialogBody() {
    const d = S.dialog;
    const body = $('modalBody');
    if (!d || !body) return;
    body.textContent = '';
    const tabs = el('div', 'modebar');
    for (const [key, label] of [['feasible', '可制作'], ['all', '全部配方']]) {
      const b = el('button', 'sm ' + (d.mode === key ? 'on' : ''), label);
      b.onclick = () => {
        if (d.mode === key) return;
        d.mode = key; d.processKind = null; d.processMap = null; d.choices = null;
        fetchChoices();
      };
      tabs.appendChild(b);
    }
    const act = (label, fn, cls) => { const b = el('button', 'sm ' + (cls || 'ghost'), label); b.onclick = fn; tabs.appendChild(b); };
    act('撤销本单选择', () => doPick(null, 'order'));
    act('禁用当前配方', () => doDisable());
    body.appendChild(tabs);

    if (d.loading && (!d.choices)) { body.appendChild(el('div', 'muted', '正在核对库存和工作站…')); return; }
    const r = d.choices;
    if (!r) return;
    if (r.ok === false) { body.appendChild(el('div', 'err-text', (r.error || 'ERROR') + ': ' + (r.message || ''))); return; }
    if (r.indexed === false) { body.appendChild(el('div', 'warn-text', '配方索引准备中，稍后再试…')); }
    if (d.mode === 'all' && r.processes && r.processes.length) {
      const sel = document.createElement('select');
      const all = el('option', null, '全部工序 (' + r.processes.reduce((a, p) => a + (p.count || 0), 0) + ')');
      all.value = '';
      sel.appendChild(all);
      for (const p of r.processes) {
        const o = el('option', null, p.name + ' · ' + p.count + (p.current ? ' · 当前' : ''));
        o.value = p.key;
        if (d.processKind === p.kind && d.processMap === p.map) o.selected = true;
        sel.appendChild(o);
      }
      sel.onchange = () => {
        if (!sel.value) { d.processKind = null; d.processMap = null; }
        else { const p = r.processes.find((x) => x.key === sel.value); if (p) { d.processKind = p.kind; d.processMap = p.map; } }
        fetchChoices();
      };
      body.appendChild(sel);
    }
    if (d.mode === 'feasible') {
      if (r.finished === false) body.appendChild(el('div', 'muted', '正在计算可制作配方…（' + (r.choices || []).length + '）'));
      if (r.failed) body.appendChild(el('div', 'warn-text', '可制作筛选失败，可看「全部配方」。'));
    }
    const choices = r.choices || [];
    if (!choices.length && r.finished !== false) body.appendChild(el('div', 'muted', d.mode === 'all' ? '没有已启用的配方' : '当前库存/工作站下没有可制作的配方（可看「全部配方」）'));
    for (const c of choices) {
      const row = el('div', 'choice-row' + (c.matched ? ' matched' : ''));
      row.appendChild(el('span', 'choice-machine', c.machineName || c.machineId || '?'));
      row.appendChild(el('span', 'choice-detail', c.detail || ''));
      if (c.matched) row.appendChild(el('span', 'chip ok', '当前'));
      row.appendChild(el('span', 'choice-hint', c.summary || ''));
      if (c.batches && c.batches > 1) row.appendChild(el('span', 'chip accent', '×' + c.batches + ' 批'));
      row.title = '点击选用「' + (c.machineName || '') + '」这条配方（保存模式见上方）';
      row.onclick = () => doPick(c.pin, d.save);
      body.appendChild(row);
    }
  }

  async function doPick(pin, save) {
    const d = S.dialog;
    if (!d) return;
    const r = await act(() => tool('autobuild_tree_pick_recipe', {
      entryId: S.entryId, item: d.node.item.key, pin, save,
      contextToken: d.choices && d.choices.contextToken ? d.choices.contextToken : undefined,
    }));
    if (!r) return;
    toast(save === 'order' ? (pin ? '已选用配方（仅本单）' : '已撤销本单选择') : (save === 'pattern' ? '已保存样板并选用' : '已收藏并选用'));
    closeDialog();
    resetSimulation();
    S.revision = null;
    await refreshTree(true);
    if (S.entryId) await simulateCurrent();
  }

  async function doDisable() {
    const d = S.dialog;
    if (!d) return;
    if (!d.path) { toast('这个步骤不在原配方树里（来自待建机器子树），不能在这里禁用配方', true); return; }
    const r = await act(() => tool('autobuild_tree_recipe_disable', { entryId: S.entryId, path: d.path }));
    if (!r) return;
    toast('已禁用该配方（可在「样板 · 收藏」里恢复）');
    closeDialog();
    S.revision = null;
    await refreshTree(true);
  }

  // ---------------------------------------------------------------- pattern dialog
  function closePatternDialog() {
    S.draft = null;
    const m = $('patternModal');
    if (m) m.style.display = 'none';
  }

  async function openPatternDialog() {
    if (!S.entryId) { toast('先选一个队列条目', true); return; }
    let r;
    try { r = await tool('autobuild_tree_pattern_draft', { entryId: S.entryId }); } catch (e) { toast(String(e.message || e), true); return; }
    if (!r.ok) { toast(r.message || r.error || '没有可保存的工序', true); return; }
    const targets = {};
    for (const row of r.rows || []) targets[row.itemKey] = row.initialTarget || 'skip';
    S.draft = { entryId: r.entryId, contextToken: r.contextToken, rows: r.rows || [], autoCount: r.autoCount || 0, targets, showAuto: false };
    $('patternModal').style.display = 'flex';
    renderPatternDialog();
  }

  function renderPatternDialog() {
    const d = S.draft;
    if (!d) return;
    const body = $('patternModalBody');
    body.textContent = '';
    $('patternModalSub').textContent = '成品默认→样板；已收藏/本单手选→收藏；未改的自动规划子配方默认不选（' + d.autoCount + ' 项）';
    const primary = d.rows.filter((r) => !r.autoPlanned);
    const auto = d.rows.filter((r) => r.autoPlanned);
    const renderRow = (r) => {
      const row = el('div', 'pattern-row' + (r.autoPlanned ? ' auto' : ''));
      const name = el('div', 'pr-name', (r.item ? r.item.displayName : r.itemKey) + (r.root ? '  ·（成品）' : ''));
      const sub = el('div', 'sub', r.originBadge + ' · ' + (r.machineLabel || ''));
      name.appendChild(sub);
      row.appendChild(name);
      const cur = d.targets[r.itemKey] || 'skip';
      const fav = el('button', 'sm ' + (cur === 'favorite' ? 'on fav' : ''), '♥ 收藏');
      fav.onclick = () => { d.targets[r.itemKey] = (cur === 'favorite') ? 'skip' : 'favorite'; renderPatternDialog(); };
      const pat = el('button', 'sm ' + (cur === 'pattern' ? 'on pat' : ''), '❏ 样板');
      pat.onclick = () => { d.targets[r.itemKey] = (cur === 'pattern') ? 'skip' : 'pattern'; renderPatternDialog(); };
      row.appendChild(fav);
      row.appendChild(pat);
      return row;
    };
    for (const r of primary) body.appendChild(renderRow(r));
    if (auto.length) {
      const toggle = el('button', 'ghost sm', (d.showAuto ? '▾ ' : '▸ ') + '未修改的自动规划子配方（' + auto.length + ' 项，默认不锁定）');
      toggle.onclick = () => { d.showAuto = !d.showAuto; renderPatternDialog(); };
      body.appendChild(toggle);
      if (d.showAuto) for (const r of auto) body.appendChild(renderRow(r));
    }
    let patCount = 0, favCount = 0;
    for (const r of d.rows) {
      if (r.autoPlanned && !d.showAuto) continue;
      const t = d.targets[r.itemKey];
      if (t === 'pattern') patCount++;
      else if (t === 'favorite') favCount++;
    }
    $('btnPatternSave').textContent = '确认保存（' + patCount + ' 样板 · ' + favCount + ' 收藏）';
  }

  async function confirmPatternSave() {
    const d = S.draft;
    if (!d) return;
    const rows = [];
    for (const r of d.rows) {
      if (r.autoPlanned && !d.showAuto) continue;
      const t = d.targets[r.itemKey];
      if (t === 'pattern' || t === 'favorite') rows.push({ itemKey: r.itemKey, pin: r.pin, target: t });
    }
    if (!rows.length) { toast('未选择需要保存的条目', true); return; }
    let r;
    try { r = await tool('autobuild_tree_pattern_save', { entryId: S.entryId, rows, contextToken: d.contextToken }); }
    catch (e) { toast(String(e.message || e), true); return; }
    if (!r.ok) { toast(r.message || r.error || '保存失败', true); return; }
    toast('已保存 ' + (r.patterns || 0) + ' 个样板 · ' + (r.favorites || 0) + ' 个收藏');
    closePatternDialog();
    S.revision = null;
    await refreshTree(true);
    loadPatterns();
  }

  // ---------------------------------------------------------------- patterns tab
  async function loadPatterns() {
    try {
      const r = await tool('autobuild_patterns_list', {});
      if (!r.ok) return;
      S.patterns = r;
      renderPatterns();
    } catch (e) { /* ignore */ }
  }

  function renderPatterns() {
    const p = S.patterns || { patterns: [], favorites: [], disabled: [] };
    const fill = (listId, countId, rows, kind) => {
      const box = $(listId);
      if (!box) return;
      box.textContent = '';
      $(countId).textContent = String((rows || []).length);
      for (const row of (rows || [])) {
        const div = el('div', 'list-row');
        div.appendChild(el('span', 'pat-badge', kind === 'pattern' ? '样' : kind === 'favorite' ? '藏' : '禁'));
        const main = el('div', 'lr-main');
        main.appendChild(el('div', null, (row.displayName || row.itemKey)));
        main.appendChild(el('div', 'sub', (row.summary || '') + (row.pin ? ' · ' + row.pin : '')));
        div.appendChild(main);
        const del = el('button', 'sm ghost', kind === 'disabled' ? '恢复' : '删除');
        del.onclick = async () => {
          try {
            if (kind === 'disabled') await tool('autobuild_tree_recipe_restore', { signature: row.signature });
            else await tool('autobuild_pattern_delete', { itemKey: row.itemKey, kind });
            await loadPatterns();
            S.revision = null;
          } catch (e) { toast(String(e.message || e), true); }
        };
        div.appendChild(del);
        box.appendChild(div);
      }
      if (!(rows || []).length) {
        box.appendChild(el('div', 'empty-state',
          kind === 'pattern' ? '还没有保存的样板' : kind === 'favorite' ? '还没有收藏的配方' : '没有被禁用的配方'));
      }
    };
    fill('patternList', 'patternCountLabel', p.patterns, 'pattern');
    fill('favoriteList', 'favoriteCountLabel', p.favorites, 'favorite');
    fill('disabledList', 'disabledCountLabel', p.disabled, 'disabled');
  }

  // ---------------------------------------------------------------- 右侧物品 → 左树；自动规划 / 仿真求解
  /** 清掉当前仿真状态和轮询；simToken 递增 → 还在路上的旧轮询回包一律作废。 */
  function resetSimulation() {
    if (S.simResult?.serial && S.simResult.state==='RUNNING') signalStop(S.simResult.serial).catch(()=>{});
    if (S.simPoll) { clearTimeout(S.simPoll); S.simPoll = null; }
    S.simToken = (S.simToken || 0) + 1;
    S.draftExpanded=false;
    S.viewLimit=1600;
    S.simEntryId = null;
    S.simResult = null;
    S.simTree = null;
  }

  async function pickItem(item) {
    if (!item || !item.key) return;
    const countInput = $('treePickCount');
    const count = Math.max(1, Math.min(1000000, Number(countInput && countInput.value) || 1));
    const found = (S.entries || []).find((e) => e.item && e.item.key === item.key && Number(e.count) === count);
    try {
      let entryId = null;
      if (found) {
        await selectEntry(found.entryId);
        entryId = found.entryId;
      } else {
        const r = await act(() => tool('autobuild_tree_queue_add', { itemKey: item.key, count: count, manual: false }));
        if (!r) return;
        S.entryId = r.entryId;
        S.revision = null;
        S.collapsed = new Set();
        resetSimulation();
        closeMachineModal();
        await refreshTree(true);
        entryId = r.entryId;
      }
      // 点右侧物品 = 直接对这个条目发起仿真并渲染见证树（不用再点「仿真求解」）；
      // 顶部「仿真求解」按钮仍走同一个 runSimulation，只是作为手动重算入口。
      // 旧条目的仿真：后端 request 会取消；页面靠 resetSimulation 的 token + entryId 丢弃旧回包。
      if (entryId && S.entryId === entryId) await runSimulation(entryId, { auto: true });
    } catch (e) { toast(String(e.message || e), true); }
  }

  const costLabels = ['原始资源','设备建设','技术阶段','生产时间','工具损耗','操作'];
  const presets = { 均衡:[30,25,20,10,10,5], 节约:[50,20,10,5,10,5], 发展:[25,10,10,30,10,15] };
  let weights = presets.均衡.slice();
  function showWeights() {
    const body = modal('成本权重','每项填 0 到 100，用于候选排序和成本展示。首条解锁路线确定后不再比价。');
    const row = el('div','mes-cost-presets');
    body.append(row);
    const inputs = costLabels.map((label,i) => {
      const x = textInput(String(weights[i]));
      x.type = 'number'; x.min = '0'; x.max = '100'; x.step = '1';
      return field(body,label,x);
    });
    for (const [name,values] of Object.entries(presets))
      row.append(button(name,() => inputs.forEach((x,i) => { x.value = values[i]; })));
    body.append(button('应用权重',() => {
      const values = inputs.map(x => x.valueAsNumber);
      if (values.some(v => !Number.isInteger(v) || v < 0 || v > 100) || !values.some(Boolean))
        throw Error('请填写 0 到 100 的整数，至少一项大于零');
      weights = values;
      $('mesTreeDialog').close();
      if (S.entryId) simulateCurrent();
    },true));
  }

  const scoreText = n => Number(n || 0).toLocaleString('zh-CN',{maximumFractionDigits:3});
  function showMaterials() {
    const sim = S.simResult, root=S.simTree;
    if (!sim?.materials) return;
    const gaps=sim.materials.filter(m=>m.gather>0 && !sim.missingSources?.[m.key]);
    const blockers=sim.blockers || [];
    const machines=ghostListFor(sim,root);
    function issues() {
      const kinds={cycle:'循环依赖',facility:'设施条件不足',catalyst:'催化剂限制',tool:'工具与耐久',source:'生产来源待核实'};
      for (const [kind,label] of Object.entries(kinds)) {
        const affected=blockers.filter(reason=>(sim.blockerKinds?.[reason] || 'source')===kind);
        if (!affected.length) continue;
        panel.append(el('strong','',label+' · '+affected.length));
        for (const reason of affected) panel.append(el('div','mes-tool-error',reason));
      }
      if (!blockers.length) panel.append(el('p','muted','当前路线没有生产阻塞。'));
    }
    const body=modal('物料分析 · '+(sim.targetName || nodeTitle(root))+' ×'+(sim.count || root.required),
      '当前需求和缺口按树中路线计算。候选物料列出可替换的来源，不计入需求总量。');
    const tabs=el('div','mes-pom-tabs'), panel=el('div','mes-pom-panel');
    body.append(tabs,panel);
    let request=0;
    const names={ore_vein:'矿脉',small_ore:'小矿',crop:'作物',drop:'掉落',plant:'植物',other:'自然资源'};
    function amounts(missing) {
      const rows=missing?gaps:sim.materials;
      if (missing) {
        if (blockers.length) panel.append(el('p','muted','仅统计当前路线可采集的缺口。解决生产阻塞后，需求数量可能变化。'));
      } else {
        const costs=el('div','mes-cost-grid');
        sim.parts.forEach((n,i)=>costs.append(el('div','',costLabels[i]+'  '+scoreText(n))));
        panel.append(costs);
      }
      if (!rows.length) {
        panel.append(el('p','muted',missing?'当前没有已知的采集需求。':'本次无需投入材料。'));
        return;
      }
      const table=el('table','mes-materials');
      function line(values,header,gap) {
        const tr=el('tr',gap?'mes-gather':'');
        values.forEach(value=>tr.append(el(header?'th':'td','',String(value))));
        table.append(tr);
        return tr;
      }
      line(['物品 / 单位','需求','库存投入','前序','待采集','余量'],true);
      for (const m of rows) {
        const tr=line([(m.name || m.key)+' · '+m.unit,m.required,m.stock,m.earlier,m.gather,m.surplus],false,m.gather);
        tr.title=m.key;
        const reason=m.dimensions;
        if (m.gather && reason) tr.firstChild.append(el('small','',reason));
      }
      const scroll=el('div','mes-pom-table');
      scroll.append(table);
      panel.append(scroll);
    }
    function candidates() {
      if (!sim.candidateCount) {
        panel.append(el('p','muted','本次没有匹配的 POM 物料。'));
        return;
      }
      const filter=el('div','mes-source-bar'), search=textInput('','搜索名称或物品键');
      const nav=el('div','mes-source-bar'), list=el('div','mes-pom-panel');
      let query='', first=0;
      filter.append(search,button('搜索',()=>{ query=search.value; return load(0); }));
      search.onkeydown=ev=>{ if (ev.key==='Enter') { ev.preventDefault(); query=search.value; load(0); } };
      panel.append(filter,nav,list);
      async function load(offset,item,group=0) {
        const id=++request;
        const active=()=>id===request && list.isConnected && body.closest('dialog')?.open;
        if (!item && !group) first=offset;
        nav.replaceChildren(el('span','muted','读取候选物料…'));
        list.replaceChildren();
        try {
          const r=await tool('autobuild_tree_sim_status',{joint:true,serial:sim.serial,revision:sim.revision,
            materialOffset:offset,materialIndex:item?.index ?? -1,materialGroup:group,materialQuery:group?'':query});
          if (!active()) return;
          if (!r.ok || r.serial!==sim.serial || r.revision!==sim.revision || !Array.isArray(r.rows))
            throw Error(r.message || '物料清单已失效');
          const end=offset+r.rows.length;
          nav.replaceChildren(el('span','muted',(item?item.name+' · 用途 ':group?'同槽 POM 候选 ':'候选物料 ')+
            (r.total?(offset+1)+'–'+end+' / '+r.total:'没有匹配项')));
          if (item || group) nav.append(button('返回名单',()=>load(first)));
          if (offset) nav.append(button('上一页',()=>load(Math.max(0,offset-16),item,group)));
          if (end<r.total) nav.append(button('下一页',()=>load(end,item,group)));
          for (const row of r.rows) {
            const line=el('section','mes-pom-row');
            if (item) {
              line.append(el('strong','',row.product+' · '+(row.machine || '手工')),
                el('span','', (row.slot?'输入槽 '+row.slot+' · 每批 ×'+row.amount:'水源供给 · 每批 '+row.amount+' mB')+
                  (row.choices>1?' · '+row.choices+' 个可选输入':'')+(row.conditional?' · 条件待核实':'')),
                el('small','muted',row.recipe));
              if (row.choices>1) line.append(button('查看同槽 POM 候选',()=>load(0,null,row.group)));
            } else {
              const head=el('div','mes-source-bar');
              head.append(el('strong','',row.name || row.key),chip('现有 '+row.stock+' '+row.unit,row.stock?'ok':'muted'));
              if (!row.accessible) head.append(chip('维度未开放','warn'));
              if (row.uses) head.append(button('用途 '+row.uses,()=>load(0,row)));
              line.append(head,el('small','muted',row.key));
              for (const s of row.sources) {
                const level=s.kind==='crop'
                  ? (s.cropLevel==null?'作物未分级':'作物 '+s.cropLevel+' 级')
                  : (s.tier==null?'未分级':'T'+s.tier);
                const summary=(names[s.kind] || s.kind)+' · '+level+
                  (s.preferred && row.sources.length>1?' · 优先来源':'');
                const dims=s.dimensions.length?s.dimensions.join(' / '):'不限维度';
                const source=el('details','');
                source.append(el('summary','',summary+' · '+(s.accessible?'可采':'受限')+
                  (s.dimensions.length?' · '+s.dimensions.length+' 个维度':' · 不限维度')),el('small','muted',dims));
                line.append(source);
              }
            }
            list.append(line);
          }
          body.scrollTop=0;
        } catch (error) {
          if (active()) nav.replaceChildren(el('span','mes-tool-error',error.message),button('重试',()=>load(offset,item,group)));
        }
      }
      load(0);
    }
    function assets() {
      const seen=new Set();
      function visit(node) {
        if (!node) return;
        if (node.recipe && (node.ghost || node.station || node.stationMissing)) {
          const key=node.machineItemKey || node.station?.posKey || node.machineName || node.recipe.machineId;
          if (!seen.has(key)) {
            seen.add(key);
            panel.append(el('div','mes-tool-piece',(node.ghost?'待建 · ':node.stationMissing?'待核实 · ':'已有 · ')+
              (node.machineName || node.recipe.machineName || key)));
          }
        }
        if (node.tool) {
          const use=node.tool;
          const box=el('div','mes-tool-piece');
          box.append(el('strong','',nodeTitle(node)+' · 需 '+use.requested+' 次 · 制造 '+use.made+' 件 · 缺 '+use.shortage+' 次'));
          for (const p of use.pieces) box.append(el('small','muted',
            [p.name,materialName(p.material),p.grade>=0?p.grade+' 级':'',p.reusable?'复用':'余 '+p.after+' 次'].filter(Boolean).join(' · ')));
          if (use.reason) box.append(el('small','mes-tool-error',use.reason));
          panel.append(box);
        } else if (node.catalyst) panel.append(el('div','mes-tool-piece','催化剂 · '+nodeTitle(node)+' · '+node.statusNote));
        for (const child of node.children || []) visit(child);
        visit(node.machineTree);
      }
      visit(root);
      if (!panel.childElementCount) panel.append(el('p','muted','没有设备或工具需求。'));
    }
    const views=[['当前需求',()=>amounts(false)],['候选物料 '+(sim.candidateCount || 0),candidates],
      ['待采集 '+gaps.length,()=>amounts(true)],['生产阻塞 '+blockers.length,issues],
      ['设备与工具 · 待建 '+machines.length,assets]];
    function select(index) {
      request++;
      Array.from(tabs.children).forEach((b,i)=>{ b.className=i===index?'primary sm':'ghost sm'; b.setAttribute('aria-pressed',String(i===index)); });
      panel.replaceChildren();
      views[index][1]();
      body.scrollTop=0;
    }
    views.forEach(([label],i)=>tabs.append(button(label,()=>select(i))));
    select(blockers.length ? 3 : gaps.length ? 2 : 0);
  }

  function compactPath(path) {
    const items=path.split(' → ');
    return items.length<=7 ? path : [items[0], '…', ...items.slice(-5)].join(' → ');
  }

  function renderProgress(sim) {
    const running = sim?.state === 'RUNNING';
    $('btnTreeStart').disabled = !sim?.canPreview || !sim?.revision;
    $('btnTreeStart').title = sim?.canPreview ? '预览 v' + sim.revision : '完整方案通过库存和现场复核后才能下单';
    const stop = $('btnTreeStop');
    stop.textContent='停止求解';
    stop.hidden = !running;
    stop.disabled = !sim?.serial || sim.stopping;
    const list = $('btnMaterials');
    list.disabled = !sim?.materials;
    list.textContent = sim?.materials ? '材料清单 · 待采集 ' +
      sim.materials.filter(m=>m.gather && !sim.missingSources?.[m.key]).length +
      (sim.blockers?.length ? ' · 阻塞 '+sim.blockers.length : '') : '材料清单';
    const info = $('treeSimInfo');
    info.replaceChildren();
    if (!sim) return;
    const path=running && sim.currentPath;
    if (sim.stockKinds != null) {
      const graph=el('div','tree-graph-progress');
      graph.append(chip('起始库存 '+sim.stockKinds+' 种','muted'),
        chip('库存可达 '+(sim.stockUnlocked ?? sim.unlocked)+' 项','ok'),
        chip('含采集可达 '+sim.unlocked+' 项','accent'),chip('传播深度 '+sim.wave+' 层','accent'));
      info.append(graph);
    }
    if (path) {
      const line=el('div','',compactPath(path));
      line.title=path;
      info.append(line);
    }
    info.append(el('div','', [
      sim.stopping && running ? '正在停止' : sim.phase || '准备仿真',
      sim.revision && '成本 ' + scoreText(sim.cost),
      '已读 '+scoreText(sim.products)+' 种产物 / '+scoreText(sim.recipes)+' 个候选',
      sim.backtracks>0 && '局部回退 '+scoreText(sim.backtracks)+' 次',
      running && '待处理 '+scoreText(sim.queued)+' 项',
      ((sim.elapsedMs || 0)/1000).toFixed(1)+' 秒',
      sim.notice, sim.connection || (sim.issue!==sim.phase && sim.issue), sim.coverage
    ].filter(Boolean).join('  ·  ')));
  }

  async function simulateCurrent() {
    if (!S.entryId) { toast('先在右侧点一个物品', true); return; }
    await runSimulation(S.entryId, { auto: false });
  }

  /**
   * 对 entryId 发起仿真并轮询到 READY/ERROR/CANCELLED。
   * 返回时若 token 已变（用户又点了别的物品 / 又点了重算），本次结果直接丢。
   */
  async function runSimulation(entryId, opts) {
    opts = opts || {};
    if (!entryId) return;
    resetSimulation();
    const token = S.simToken;
    S.simEntryId = entryId;
    S.simResult = {
      joint:true, revision:0, state: 'RUNNING',
      targetName: (S.entry && (S.entry.displayName || (S.entry.item && S.entry.item.displayName))) || '',
      count: S.entry ? S.entry.count : undefined,
    };
    renderAll();
    let r;
    try {
      r = await tool('autobuild_tree_simulate', { entryId, joint:true, weights, allowMachines:$('mesAllowMachines').checked, mode:$('mesMode').value, policy:policy() });
    } catch (e) {
      if (token !== S.simToken) return;
      S.simResult = null;
      renderAll();
      toast(String(e.message || e), true);
      return;
    }
    if (token !== S.simToken || S.entryId !== entryId) {
      if (r?.started && r.serial) signalStop(r.serial).catch(()=>{});
      return;
    }
    if (r && r.ok === false) {
      S.simResult = null; renderAll();
      toast(r.message || r.error || '仿真启动失败', true);
      return;
    }
    if (!r || !r.started) {
      S.simResult = null; renderAll();
      toast('仿真没有启动（快照失败？）', true);
      return;
    }
    S.simResult.serial = r.serial;
    renderStatus();
    if (!opts.auto) toast('仿真求解中…');
    scheduleSimPoll(token, entryId, 600);
  }

  function scheduleSimPoll(token, entryId, delay) {
    if (S.simPoll) clearTimeout(S.simPoll);
    S.simPoll = setTimeout(() => { pollSim(token, entryId); }, delay == null ? 600 : delay);
  }

  function signalStop(serial) {
    return tool('autobuild_tree_sim_status',{joint:true,serial,stop:true,signalOnly:true});
  }

  async function pollSim(token, entryId) {
    S.simPoll = null;
    const active = () => token === S.simToken && entryId === S.entryId;
    if (!active()) return;
    const {serial,revision:after=0} = S.simResult;
    if (S.previewSerial===serial) { scheduleSimPoll(token,entryId,400); return; }
    const read = args => tool('autobuild_tree_sim_status',{joint:true,serial,...args});
    try {
      const st = await read({after,draftAfter:S.simResult.draftVersion || 0});
      if (!active()) return;
      if (!st.joint || st.serial !== serial) throw Error('仿真已失效');
      if (st.clearDraft) {
        S.simTree=null;
        S.collapsed.clear();
      }
      const changed = st.part != null;
      const live = st.draftPart!=null && !changed && !st.revision;
      if (live) {
        let piece=st, text=piece.draftPart, page=0;
        while (piece.draftMore) {
          piece=await read({draftPage:++page,draftVersion:st.draftVersion});
          if (!active()) return;
          if (piece.serial!==serial || piece.draftVersion!==st.draftVersion || piece.draftPart==null)
            throw Error('草图已更新，请重新读取');
          text+=piece.draftPart;
        }
        const root=JSON.parse(text);
        if (!root.progress) throw Error('草图节点缺失');
        delete st.draftPart;
        if (S.simTree && S.collapsed.size) restoreCollapsed(S.simTree,root);
        S.simTree=root;
      }
      if (changed) {
        let piece = st, text = piece.part, page = 0;
        while (piece.more) {
          piece = await read({revision:st.revision,page:++page});
          if (!active()) return;
          if (piece.serial !== serial || piece.revision !== st.revision || piece.part == null)
            throw Error('仿真分页已失效');
          text += piece.part;
        }
        const data = JSON.parse(text);
        delete st.part;
        Object.assign(st,data);
        const root = data.witness || data.partialTree;
        if (!root) throw Error('仿真树缺失');
        if (S.simTree && S.collapsed.size) restoreCollapsed(S.simTree,root);
        S.simTree = root;
      }
      S.simResult = { ...S.simResult, ...st, connection:'' };
      if (st.state!=='RUNNING') S.simResult.stopping=false;
      if (changed) renderAll();
      else if (live) {
        renderTargetHeader();
        renderStatus();
        renderTree();
      } else {
        renderStatus();
        if (!S.simTree || (S.simTree.progress && st.state!=='RUNNING')) renderTree();
        if (st.state !== 'RUNNING') { renderTargetHeader(); renderPlanInfo(); }
      }
      if (st.state === 'RUNNING') scheduleSimPoll(token,entryId,st.latest > st.revision ? 70 : st.revision ? 600 : 350);
    } catch (e) {
      if (!active()) return;
      const reason = String(e.message || e);
      S.simResult.canPreview = false;
      if (/失效|已被替换|已释放/.test(reason)) {
        S.simTree=null;
        Object.assign(S.simResult,{state:'CANCELLED',phase:'仿真已失效',issue:reason});
        renderAll();
      } else {
        S.simResult.connection = '读取中断，正在重试 · ' + reason;
        renderStatus();
        scheduleSimPoll(token,entryId,1800);
      }
    }
  }

  // Backend paths index recipe slots. Match unchanged siblings by identity even when slots move.
  function restoreCollapsed(before,after) {
    const collect = root => {
      const ids = new Map(), counts = new Map();
      for (const f of flattenTree(root,new Set(),false,Infinity)) {
        const n = f.node, parent = ids.get(f.path.slice(0,f.path.lastIndexOf('/'))) || '';
        const key = parent + '/' + branchKey(n);
        const num = counts.get(key) || 0;
        counts.set(key,num+1);
        ids.set(f.path,key+'#'+num);
      }
      return ids;
    };
    const old = collect(before), wanted = new Set([...S.collapsed].map(p=>old.get(p)));
    S.collapsed = new Set([...collect(after)].filter(([,id])=>wanted.has(id)).map(([p])=>p));
  }

  // ---------------------------------------------------------------- 机器状态弹窗
  function closeMachineModal() {
    S.machine = null;
    const m = $('machineModal');
    if (m) m.style.display = 'none';
  }

  function mRow(parent, label, value) {
    const row = el('div', 'mstate-row');
    row.appendChild(el('span', 'mstate-k', label));
    const v = el('span', 'mstate-v');
    if (value && value.nodeType) v.appendChild(value);
    else if (Array.isArray(value)) { for (const x of value) if (x) v.appendChild(x); }
    else v.textContent = (value == null || value === '') ? '—' : String(value);
    row.appendChild(v);
    parent.appendChild(row);
    return row;
  }
  function mSection(parent, title) {
    const sec = el('div', 'mstate-section');
    sec.appendChild(el('div', 'mstate-h', title));
    const grid = el('div', 'mstate-grid');
    sec.appendChild(grid);
    parent.appendChild(sec);
    return grid;
  }
  function mChip(text, tone) { return el('span', 'chip ' + (tone || 'muted'), text); }
  function mChips(list) {
    const w = el('span', 'mstate-chips');
    for (const c of (list || [])) if (c) w.appendChild(c);
    return w;
  }
  function mMono(text) { return el('span', 'mstate-mono', text); }
  function mBanner(root, tone, text) {
    const b = el('div', 'mstate-banner ' + (tone || 'info'), text);
    root.appendChild(b);
    return b;
  }

  /** 点节点上的机器图标（或列表里的机器小图标）：有真实站点 → autobuild_station_info 弹窗；ghost → 只展示待建要求。 */
  function openMachine(path) {
    const fn = S.flat.find((x) => x.path === path);
    if (!fn || !fn.node) return;
    const n = fn.node;
    const st = n.station || null;
    const coordsOk = !!(st && typeof st.x === 'number' && typeof st.y === 'number' && typeof st.z === 'number');
    const canQuery = !n.ghost && !n._place && coordsOk;
    const m = { path, node: n, canQuery, loading: !!canQuery, info: null, error: '' };
    S.machine = m;
    const modal = $('machineModal');
    if (modal) modal.style.display = 'flex';
    renderMachineModal();
    if (!canQuery) return;
    tool('autobuild_station_info', { x: st.x, y: st.y, z: st.z }).then((r) => {
      if (S.machine !== m) return;   // 弹窗已关闭 / 已换成别的机器 → 丢弃回包
      m.loading = false;
      if (r && r.ok === false) m.error = r.message || r.error || '读取失败';
      else m.info = r || {};
      renderMachineModal();
    }).catch((e) => {
      if (S.machine !== m) return;
      m.loading = false;
      m.error = String((e && e.message) || e);
      renderMachineModal();
    });
  }

  function renderMachineModal() {
    const m = S.machine;
    if (!m) return;
    const n = m.node;
    const info = m.info || {};
    const st = n.station || {};
    const place = n.place || {};
    const rec = n.recipe || {};
    const ghost = !!n.ghost;
    const isPlace = !!n._place;
    const name = info.name || nodeMachineName(n) || '';
    const machineId = info.machineId || nodeMachineId(n) || '';
    const machineType = info.machineType || st.type || (isPlace ? '' : (rec.kind || '')) || '';
    const fallbackTier = n.minTier != null ? n.minTier : (rec.minTier != null ? rec.minTier : (st.tier != null ? st.tier : null));
    const tier = info.tier != null ? info.tier : fallbackTier;
    const x = info.x != null ? info.x : st.x;
    const y = info.y != null ? info.y : st.y;
    const z = info.z != null ? info.z : st.z;
    const dim = info.dim;
    const hasCoords = x != null && y != null && z != null;

    const titleEl = $('machineModalTitle');
    if (titleEl) titleEl.textContent = '机器状态';
    const sub = $('machineModalSub');
    if (sub) {
      sub.textContent = [
        name || (isPlace ? '放置机器' : '机器'),
        tier != null ? 'T' + tier : '',
        ghost ? '待建机器' : (isPlace ? '放置步骤' : ''),
        (!ghost && !isPlace && hasCoords) ? '(' + x + ', ' + y + ', ' + z + ')' : '',
      ].filter(Boolean).join(' · ');
    }
    const body = $('machineModalBody');
    if (!body) return;
    if (window.GtnhIcons) window.GtnhIcons.release(body);
    body.textContent = '';
    const root = el('div', 'mstate');
    body.appendChild(root);

    // 头部：机器图标 + 名称 + 状态 chip
    const head = el('div', 'mstate-head');
    const icoKey = isPlace ? n.itemKey : nodeMachineIcon(n);
    if (icoKey && window.GtnhIcons) head.appendChild(window.GtnhIcons.make(icoKey, name || '机', 'mstate-ico'));
    head.appendChild(el('span', 'mstate-name', name || (isPlace ? '放置机器' : '机器')));
    const headChips = [];
    if (ghost) headChips.push(mChip('待建机器', 'warn'));
    if (isPlace) headChips.push(mChip('放置', 'accent'));
    if (tier != null) headChips.push(mChip('T' + tier, 'muted'));
    if (headChips.length) head.appendChild(mChips(headChips));
    root.appendChild(head);

    // ---- ghost / 放置：无真实坐标，不调用 station_info ----
    if (ghost || isPlace || !m.canQuery) {
      if (n._reuse) {
        mBanner(root, 'info', '本单已有相同设备的放置步骤。');
      } else if (ghost) {
        mBanner(root, 'warn', '待建机器：当前没有可用的真实站点，本步骤按「稍后会有这台机器」继续展开（仿真预览）。没有真实坐标，因此不查询机器状态。');
      } else if (isPlace) {
        mBanner(root, 'warn', '放置步骤：把机器物品放到工作区内的空位。机器尚未建成（待建），此步骤不查询真实站点坐标。');
      } else if (!m.loading) {
        mBanner(root, 'info', '这个步骤没有绑定真实站点（例如手工合成 / 背包合成），不查询机器状态；下方显示配方要求的机器 / 工序信息。');
      }

      const g = mSection(root, isPlace ? '放置信息' : (ghost ? '待建机器要求' : '配方机器要求'));
      mRow(g, '需要的机器', name || '—');
      mRow(g, '机器 ID', machineId || '—');
      mRow(g, '最低 Tier', tier != null ? 'T' + tier : '—');
      if (!isPlace) mRow(g, '配方工序', [rec.kind, rec.machineId || rec.machineName].filter(Boolean).join(' · ') || '—');
      mRow(g, '机器物品', place.itemKey || n.machineItemKey || '—');
      if (place.deviceId) mRow(g, '放置设备', place.deviceId);
      if (place.title) mRow(g, '放置标题', place.title);
      if (isPlace) {
        mRow(g, '步骤状态', n._reuse ? '复用本工单已计划的设备' : mChips([mChip('待建', 'warn'), mChip('放置 ×1', 'accent')]));
        mRow(g, '说明', n._reuse ? '这一步不重复制造或放置设备。' : '先从库存取出或制造设备，再放到工作区空位。');
      } else {
        mRow(g, '设备来源', n.sharedMachine ? '复用已规划的设备' : n.machineTree && n.machineTree.stock > 0 ? '已有库存' : (n.machineTree && n.machineTree.recipe ? '展开放置步骤查看制造配方' : '制造路线尚未确认'));
        mRow(g, '原因', n.statusNote || '未检测到满足条件的可用站点（按待建机器继续仿真）');
      }
      mRow(g, '真实站点坐标', ghost ? '无（ghost，不调用 autobuild_station_info）' : '无（未绑定真实站点，不调用 autobuild_station_info）');
      if (!ghost && !isPlace && n.statusNote) mRow(g, '节点说明', n.statusNote);

      if (window.GtnhIcons) window.GtnhIcons.observe(body);
      return;
    }

    // ---- 有真实站点：先展示 loading / error / 状态 ----
    if (m.loading) mBanner(root, 'info', '正在读取机器状态（autobuild_station_info）…');
    if (m.error) mBanner(root, 'err', '读取机器状态失败：' + m.error);

    const gBasic = mSection(root, '机器');
    mRow(gBasic, '机器名', name || '—');
    mRow(gBasic, '机器 ID', machineId || '—');
    mRow(gBasic, '类型', machineType || '—');
    mRow(gBasic, 'Tier', tier != null ? 'T' + tier : '—');
    if (info.blockName) mRow(gBasic, '方块名', info.blockName);
    if (info.metaTileId != null || st.metaTileId != null) {
      const mt = info.metaTileId != null ? info.metaTileId : st.metaTileId;
      mRow(gBasic, 'MetaTileId', mMono(String(mt)));
    }
    mRow(gBasic, '配方工序', [rec.kind, rec.machineName || rec.machineId].filter(Boolean).join(' · ') || '—');

    const gPos = mSection(root, '位置与区域');
    mRow(gPos, '坐标', hasCoords ? mMono(x + ', ' + y + ', ' + z) : '—');
    mRow(gPos, '维度', dim != null ? 'dim ' + dim : '—');
    const area = info.area;
    if (area) {
      const av = el('span', 'mstate-chips');
      av.appendChild(el('span', null, (area.label || '未命名区域') + (area.index != null ? ' · #' + area.index : '')));
      av.appendChild(mChip(area.enabled ? '已启用' : '已停用', area.enabled ? 'ok' : 'warn'));
      if (area.scope) av.appendChild(mChip('范围 ' + area.scope, 'muted'));
      if (area.facing) av.appendChild(mChip('朝向 ' + area.facing, 'muted'));
      mRow(gPos, '所属区域', av);
    } else {
      mRow(gPos, '所属区域', mChips([mChip(info.loaded === false ? '区块未加载，无法判断' : '不在任何工作区', 'warn')]));
    }

    if (!m.loading && !m.error) {
      const gState = mSection(root, '运行状态');
      mRow(gState, '已找到', mChips([info.found ? mChip('已找到', 'ok') : mChip('未找到', 'warn')]));
      mRow(gState, '已登记', mChips([info.registered ? mChip('已登记', 'ok') : mChip('未登记', 'warn')]));
      mRow(gState, '已加载', mChips([info.loaded ? mChip('已加载', 'ok') : mChip('未加载', 'warn')]));
      mRow(gState, '方块实体', mChips([info.hasTileEntity ? mChip('有', 'ok') : mChip('无', 'muted')]));
      mRow(gState, '是否运行', info.active === true ? mChips([mChip('运行中', 'ok')])
        : (info.active === false ? mChips([mChip('未在运行', 'muted')]) : '未知'));

      const gMaint = mSection(root, '维护监视');
      const maint = info.maintenance;
      if (maint) {
        mRow(gMaint, '维护状态', mChips([mChip(maint.state || '未知', maint.state === 'OK' || maint.state === 'HEALTHY' ? 'ok' : 'warn')]));
        if (maint.lastHealth) mRow(gMaint, '上次健康', maint.lastHealth);
        if (maint.lastIssueCode) mRow(gMaint, '问题代码', maint.lastIssueCode);
        if (maint.detail) mRow(gMaint, '维护详情', maint.detail);
        mRow(gMaint, '监视', mChips([mChip(maint.enabled ? '已启用' : '已停用', maint.enabled ? 'ok' : 'muted')]));
        mRow(gMaint, '自动维护', mChips([mChip(maint.autoMaintenance ? '开' : '关', maint.autoMaintenance ? 'ok' : 'muted')]));
        if (maint.id) mRow(gMaint, '维护条目', mMono(maint.id));
      } else {
        mRow(gMaint, '维护监视', '未纳入维护监视');
      }
    }
    if (window.GtnhIcons) window.GtnhIcons.observe(body);
  }

  // Tool settings live only in this page and the submitted order.
  const toolSettings = new Map();
  let world = '';
  const setting = () => toolSettings.get(S.entryId) || toolSettings.get(null) || {};
  function policy() {
    return { ...JSON.parse(JSON.stringify(setting())), manufacture: $('mesToolMake').checked };
  }
  function materialName(name) {
    return ({Flint:'燧石',Iron:'铁',Bronze:'青铜',Steel:'钢',WroughtIron:'锻铁',Wood:'木',Rubber:'橡胶'})[name] || name;
  }
  function syncPolicy() {
    const p = setting(), select = $('mesToolLevel');
    $('mesToolMake').checked = p.manufacture !== false;
    const value = p.exactLevel == null ? '' : String(p.exactLevel);
    const extra = select.querySelector('[data-extra]');
    if (extra && extra.value !== value) extra.remove();
    if (value && !Array.from(select.options).some(opt => opt.value === value)) {
      const option = new Option('工具 · ' + value + ' 级', value);
      option.dataset.extra = '1';
      select.insertBefore(option,select.lastElementChild);
    }
    select.value = value;
    const count = new Set([...Object.keys(p.exactLevels || {}), ...Object.keys(p.toolMaterials || {})]).size;
    $('btnToolPolicy').textContent = '工具策略' + (count ? ' · ' + count + ' 项单独设置' : '');
  }
  function setWorld(key) {
    if (key === world) return;
    world = key;
    toolSettings.clear();
    resetSimulation();
    $('mesTreeDialog').close();
    syncPolicy();
  }
  function modal(title, hint) {
    const dialog = $('mesTreeDialog');
    dialog.replaceChildren();
    const head = el('header', 'mes-tool-head');
    head.append(el('strong', '', title), button('关闭', () => dialog.close()));
    const body = el('div', 'mes-tool-body');
    if (hint) body.append(el('p', 'muted', hint));
    dialog.append(head, body);
    if (!dialog.open) dialog.showModal();
    return body;
  }
  function button(label, fn, primary = false) {
    const b = el('button', primary ? 'primary sm' : 'ghost sm', label);
    b.type = 'button';
    b.onclick = async () => {
      b.disabled = true;
      try { await fn(); } catch (e) {
        if (b.isConnected && b.closest('dialog')) {
          const body = b.closest('dialog').querySelector('.mes-tool-body');
          body.querySelector('.mes-tool-error')?.remove();
          body.append(el('p','mes-tool-error',e.message));
        } else toast(e.message, true);
      } finally { b.disabled = false; }
    };
    return b;
  }
  function field(body, label, input) {
    const row = el('label','mes-tool-field');
    row.append(el('span','',label),input); body.append(row);
    return input;
  }
  function textInput(value, placeholder = '') {
    const input = el('input'); input.value = value || ''; input.placeholder = placeholder;
    return input;
  }
  function check(body, label, yes) {
    const input = el('input'); input.type = 'checkbox'; input.checked = !!yes;
    return field(body, label, input);
  }
  // Read the worker's own observations, without launching a recipe preview.
  function showSources(node) {
    const serial=S.simResult?.serial, key=node.sourceKey || node.item?.key;
    if (!serial || !key) return toast('当前节点没有仿真来源记录');
    const body=modal('候选来源 · '+nodeTitle(node), '第 '+serial+' 轮 · '+statusLine({node}));
    const bar=el('div','mes-source-bar'), list=el('div','mes-source-list');
    body.append(bar,list);
    const active=()=>body.isConnected && body.closest('dialog')?.open && S.simResult?.serial===serial;
    async function load(offset) {
      bar.replaceChildren(el('span','muted','正在读取本轮记录…'));
      try {
        const r=await tool('autobuild_tree_sim_status',{joint:true,serial,sourceKey:key,
          sourceTool:!!(node.sourceTool || node.tool),sourceOffset:offset});
        if (!active()) return;
        if (!r.ok || r.serial!==serial || !Array.isArray(r.sources))
          throw Error(r.message || r.error || '本轮未保留候选记录');
        list.replaceChildren();
        const end=offset+r.sources.length;
        bar.replaceChildren(el('span','muted',r.total ?
          '候选记录 '+(offset+1)+'–'+end+' / '+r.total : '本轮没有该节点的候选记录'));
        if (offset) bar.append(button('上一页',()=>load(Math.max(0,offset-24))));
        if (end<r.total) bar.append(button('下一页',()=>load(end)));
        bar.append(button('刷新记录',()=>load(offset)));
        for (const row of r.sources) {
          const item=el('section','mes-source-row');
          const title=[row.device || row.machine || '配方',row.eut>0?row.eut+' EU/t':row.tier>0?'配方 T'+row.tier:'',row.inputs].filter(Boolean).join(' · ');
          const rejected=row.reason?.includes('已回退');
          item.append(el('strong','',title),el('span','muted',row.id || ''),
            el('span',rejected?'mes-tool-error':'',row.reason));
          list.append(item);
        }
        body.scrollTop=0;
      } catch (err) {
        if (active()) bar.replaceChildren(el('span','mes-tool-error',err.message),button('重试',()=>load(offset)));
      }
    }
    load(0);
  }

  function showTools(node) {
    const use = node?.tool, key = node?.item?.key, p = policy();
    const body = modal(use ? nodeTitle(node) : '工具策略', use ? '本工序按实际批次分配。全单统计按同类工具合并，已复用设备只计一次。' :
      '自动模式优先复用库存工具。需要制造时，优先从低等级、可起步的配方中选择。');
    if (use) {
      if (S.simResult?.joint) body.append(button('本轮候选来源',()=>showSources(node)));
      const same = allTools(S.treeRoot).filter(n => n.item?.key === key);
      const total = same.reduce((sum,n) => sum + n.tool.requested,0);
      body.append(el('strong','', '本步 ' + use.requested + ' 次 · 全单 ' + total + ' 次 · 缺 ' + use.shortage + ' 次 · 制造 ' + use.made + ' 件'));
      if (use.reason) body.append(el('p','mes-tool-error',use.reason));
      for (const t of use.pieces) {
        const row = el('div','mes-tool-piece');
        row.append(el('b','', (t.planned ? '计划制造' : '库存') + ' #' + t.ordinal + ' · ' + t.name));
        const wear = t.perCraft > 0 && !t.reusable ? t.spent * t.perCraft : 0;
        row.append(el('span','muted', [materialName(t.material), t.grade >= 0 ? '等级 ' + t.grade : '',
          t.maximum > 0 && t.durability >= 0 ? '预计耐久 ' + t.durability + ' → ' +
            Math.max(0,t.durability - wear) + ' / ' + t.maximum : '',
          wear ? '本步消耗 ' + wear : '', t.charge >= 0 ? '电量 ' + t.charge : ''].filter(Boolean).join(' · ')));
        row.append(el('span','', t.reusable ? '本步复用' : '可用 ' + t.before + ' 次，分配 ' + t.spent + ' 次，余 ' + t.after + ' 次'));
        body.append(row);
      }
      const wanted = p.toolMaterials?.[key] || p.material;
      const material = wanted === '燧石' ? 'Flint' : wanted;
      if (material && use.pieces.some(t => t.material && t.material.toLowerCase() !== material.toLowerCase()))
        body.append(el('p','muted','未能全部使用优先材质 ' + wanted + '，本步已分配其他合格工具。'));
      const peers = flattenTree(S.treeRoot,new Set(),false).filter(f => f.node.tool && f.node.item?.key === key);
      if (peers.length > 1) body.append(button('定位首次使用', () => {
        $('mesTreeDialog').close();
        S.collapsed.clear(); S.missingOnly = false; renderEntrySelect(); S.viewMode = 'list'; applyViewMode(); renderTree();
        const row = $('treeListView').querySelectorAll('.tree-row')[S.flat.findIndex(f => f.path===peers[0].path)];
        row?.scrollIntoView({block:'center'}); row?.focus();
      }));
    }
    const inherited = p.exactLevel == null ? '自动' : p.exactLevel + ' 级';
    body.append(el('p','muted', '指定等级后只使用该等级的工具。材质与等级须同时符合实际配方。' +
      (key ? '留空继承本单设置。' : '留空自动选择，点击树中的工具可单独指定。')));
    const grade = textInput(String((key ? p.exactLevels?.[key] : p.exactLevel) ?? ''),
      key ? '继承本单 · ' + inherited : '自动');
    grade.type='number'; grade.min='0'; grade.max='127'; grade.step='1';
    field(body,key ? '此工具指定等级' : '本单指定等级',grade);
    const mat = field(body,key ? '此工具材质' : '优先材质', textInput(key ? p.toolMaterials?.[key] : p.material,'留空自动选择'));
    const names = el('datalist'); names.id = 'mesMaterials';
    for (const v of new Set(['Flint','Iron','Bronze','Steel','WroughtIron','Wood','Rubber',...(use?.pieces || []).map(t => t.material).filter(Boolean)]))
      names.append(new Option(v === 'Flint' ? '燧石' : v, v));
    mat.setAttribute('list',names.id); body.append(names);
    const lock = check(body,'锁定材质，不允许替代',key ? p.fixedTools?.includes(key) : p.locked);
    const entry = S.entryId;
    function readPolicy() {
      if (!grade.checkValidity()) throw Error('等级应为 0 到 127 的整数，或留空');
      if (lock.checked && !mat.value.trim()) throw Error('锁定时请选择材质');
      if (key) {
        p.exactLevels ||= {};
        if (grade.value === '') delete p.exactLevels[key]; else p.exactLevels[key] = Number(grade.value);
        p.toolMaterials ||= {};
        if (mat.value.trim()) p.toolMaterials[key] = mat.value.trim(); else delete p.toolMaterials[key];
        p.fixedTools = (p.fixedTools || []).filter(k => k !== key);
        if (lock.checked) p.fixedTools.push(key);
      } else {
        if (grade.value === '') delete p.exactLevel; else p.exactLevel = Number(grade.value);
        Object.assign(p,{material:mat.value.trim(),locked:lock.checked});
      }
      return p;
    }
    body.append(button(entry ? '应用并重新仿真' : '应用到本页',async () => {
      if (entry !== S.entryId) throw Error('合成目标已变化');
      toolSettings.set(entry,readPolicy()); syncPolicy(); $('mesTreeDialog').close(); if (entry) await simulateCurrent();
    },true));
  }
  function allTools(root) {
    const out = [], seen = new Set();
    function walk(n) {
      if (!n) return;
      if (n.tool) out.push(n);
      (n.children || []).forEach(walk);
      if (n.machineTree && !seen.has(n.machineItemKey)) { seen.add(n.machineItemKey); walk(n.machineTree); }
    }
    walk(root);
    return out;
  }
  async function exportTree() {
    if (!S.treeRoot || (S.simResult?.joint && !S.simTree) || S.entry?.entryId !== S.entryId)
      return toast('请等待合成树生成后再导出',true);
    const btn = $('btnExportTree');
    if (btn.disabled) return;
    btn.disabled = true;
    btn.textContent = '正在导出…';
    try {
      // Freeze the current result before asynchronous icon requests. Ignore viewport and filters.
      const entry = S.entry, sim = S.simResult, revision = S.revision, origin = world;
      const snapshot = sim?.joint ? S.simTree : S.treeRoot;
      let tree = flattenTree(snapshot,new Set(),false,Infinity);
      if (tree.some(fn => fn.node.truncated)) {
        let full;
        if (sim?.joint) throw Error('当前版本传输不完整，请重新读取');
        if (S.simTree) {
          const r = await tool('autobuild_tree_sim_status',{exportSvg:true});
          if (r.serial === sim.serial) full = r.witness || r.partialTree;
        } else {
          const r = await tool('autobuild_tree_status',{entryId:entry.entryId,exportSvg:true});
          if (r.revision === revision) full = r.plan?.root;
        }
        if (!full || world !== origin || entry.entryId !== S.entryId)
          throw Error('合成树已变化，请重新导出');
        tree = flattenTree(full,new Set(),false,Infinity);
      }
      const rows = tree.map(fn => ({
        node:fn.node, depth:fn.depth, title:nodeTitle(fn.node), chip:chipInfo(fn),
        status:statusLine(fn), machineKey:nodeHasMachineInfo(fn.node) ? nodeMachineIcon(fn.node) : '',
      }));
      const title = (entry.item?.displayName || rows[0].title) + '×' + (entry.count || rows[0].node.required) + (sim?.joint ? (sim.outcome==='SHORTAGE' ? ' 材料不齐' : ['BLOCKED','UNRESOLVED'].includes(sim.outcome) ? ' 条件待核实' : sim.revision ? ' v'+sim.revision : ' 诊断') : '');
      const missing = await downloadTreeSvg(rows,title);
      const cut = rows.some(r => r.node.truncated);
      toast('已生成 SVG · ' + rows.length + ' 个节点' + (missing ? ' · ' + missing + ' 种图标用文字代替' : '')
        + (cut ? ' · 已达到导出节点上限，部分分支未展开' : ''),cut);
    } catch (e) { toast('导出失败 · ' + e.message,true); }
    finally { btn.disabled = false; btn.textContent = '导出 SVG'; }
  }

  // ---------------------------------------------------------------- bind
  function bind() {
    const on = (id, fn) => { const e = $(id); if (e) e.onclick = fn; };
    on('btnTreeMore',() => { S.viewLimit+=1600; renderTree(); });
    on('btnWeights',showWeights);
    on('btnMaterials',showMaterials);
    on('btnTreeStop',async () => {
      const sim=S.simResult;
      if (!sim?.serial) return;
      sim.stopping=true;
      renderProgress(sim);
      try { await signalStop(sim.serial); }
      catch (e) {
        if (S.simResult?.serial===sim.serial) { S.simResult.stopping=false; renderStatus(); toast(e.message,true); }
      }
    });
    $('mesAllowMachines').onchange = $('mesMode').onchange = () => { if (S.entryId) simulateCurrent(); };
    $('mesToolLevel').onchange = e => {
      const value = e.target.value;
      if (value === 'custom') { syncPolicy(); showTools(); return; }
      const p = policy();
      if (value === '') delete p.exactLevel; else p.exactLevel = Number(value);
      toolSettings.set(S.entryId || null,p);
      syncPolicy();
      if (S.entryId) simulateCurrent();
    };
    on('btnTreeSimulate', () => simulateCurrent());
    on('btnExportTree', exportTree);
    on('btnToolPolicy', () => showTools());
    $('mesToolMake').onchange = () => {
      if (S.entryId) {
        toolSettings.set(S.entryId,policy());
        simulateCurrent();
      } else toolSettings.set(null,policy());
    };
    on('btnTreeViewGraph', () => {
      S.viewMode = 'graph'; applyViewMode(); renderTree();
      setTimeout(() => { try { const f = window.__treeFlow; if (f && f.fitView) f.fitView(); } catch (e) { /* ignore */ } }, 60);
    });
    on('btnTreeViewList', () => { S.viewMode = 'list'; applyViewMode(); renderTree(); });
    on('btnTreeZoomIn', () => zoomIn());
    on('btnTreeZoomOut', () => zoomOut());
    on('btnTreeZoomFit', () => zoomFit());
    on('btnTreeReplan', async () => {
      const r = await act(() => tool('autobuild_tree_replan', { entryId: S.entryId || undefined, rescan: true }), '正在重扫站点并重算队列…');
      if (r) {
        S.revision = null;
        resetSimulation();
        await refreshTree(true);
      }
    });
    on('btnTreeStart', async () => {
      const sim = S.simResult;
      if (!S.entryId || !sim?.canPreview || !sim.revision) return;
      if (S.previewSerial!=null) return;
      S.previewSerial=sim.serial;
      let r;
      try {
        r = await act(() => window.mesSubmit({
          serial:sim.serial,revision:sim.revision,policy:policy(),
          source:'CRAFT', entryId:S.entryId, mode:$('mesMode').value,
          allowMachines:$('mesAllowMachines').checked,
        }));
      } finally { S.previewSerial=null; }
      if (r) {
        S.revision = null; await refreshTree(true);
      }
    });
    on('btnTreeManual', async () => {
      if (!S.entry) return;
      const r = await act(() => tool('autobuild_tree_manual', { entryId: S.entryId, manual: !S.entry.manualTree }));
      if (r) { S.revision = null; await refreshTree(true); }
    });
    on('btnTreePattern', () => openPatternDialog());
    on('btnTreeExpand', () => {
      if (S.collapsed.size === 0) {
        // 收起次级：折叠所有「不是根、且还能展开」的节点（对仿真见证树 / ghost 子树同样有效）。
        for (const fn of (S.flat || [])) if (fn.expandable && fn.depth >= 1) S.collapsed.add(fn.path);
      } else S.collapsed = new Set();
      renderEntrySelect();
      renderTree();
    });
    on('btnTreeMissing', () => {
      S.missingOnly = !S.missingOnly;
      renderEntrySelect();
      renderTree();
    });
    const sel = $('treeEntrySelect');
    if (sel) sel.onchange = () => selectEntry(sel.value);
    on('btnTreeAdd', async () => {
      const q = ($('treeAddQuery').value || '').trim();
      if (!q) { toast('填物品名或注册名', true); return; }
      const count = Number($('treeAddCount').value) || 1;
      const args = { count, manual: $('treeAddManual').checked };
      if (/@\d+$/.test(q)) args.itemKey = q;
      else if (q.indexOf(':') >= 0) { args.registryId = q; args.meta = 0; }
      else args.query = q;
      const r = await act(() => tool('autobuild_tree_queue_add', args), '已加入队列');
      if (r) { S.entryId = r.entryId; S.revision = null; S.collapsed = new Set(); resetSimulation(); await refreshTree(true); }
    });
    on('btnTreeRemove', async () => {
      if (!S.entryId) return;
      if (!(await window.__rtsConfirm('删除当前条目', '从生产队列删除当前条目？', { okText: '删除' }))) return;
      const r = await act(() => tool('autobuild_tree_queue_remove', { entryId: S.entryId }));
      if (r) { S.entryId = null; S.revision = null; resetSimulation(); closeMachineModal(); await refreshTree(true); }
    });
    on('btnTreeCount', async () => {
      if (!S.entryId) return;
      const count = Number($('treeCountInput').value) || 1;
      const r = await act(() => tool('autobuild_tree_queue_count', { entryId: S.entryId, count }));
      if (r) { S.revision = null; resetSimulation(); await refreshTree(true); }
    });
    on('btnTreeClear', async () => {
      if (!(await window.__rtsConfirm('清空生产队列', '清空整个生产队列？', { okText: '清空' }))) return;
      const r = await act(() => tool('autobuild_tree_queue_clear', {}));
      if (r) { S.entryId = null; S.revision = null; resetSimulation(); closeMachineModal(); await refreshTree(true); }
    });
    on('btnModalClose', closeDialog);
    on('btnMachineClose', closeMachineModal);
    if (!S.keyBound) {
      S.keyBound = true;
      document.addEventListener('keydown', (e) => {
        if (e.key === 'Escape' && S.machine) closeMachineModal();
      });
    }
    on('btnPatternClose', closePatternDialog);
    on('btnPatternSave', confirmPatternSave);
    on('btnPatToggleAuto', () => { if (S.draft) { S.draft.showAuto = !S.draft.showAuto; renderPatternDialog(); } });
    on('btnPatSubFav', () => {
      if (!S.draft) return;
      for (const r of S.draft.rows) {
        if (r.root) continue;
        if (r.autoPlanned && !S.draft.showAuto) continue;
        S.draft.targets[r.itemKey] = 'favorite';
      }
      renderPatternDialog();
    });
    on('btnPatSubPat', () => {
      if (!S.draft) return;
      for (const r of S.draft.rows) {
        if (r.root) continue;
        if (r.autoPlanned && !S.draft.showAuto) continue;
        S.draft.targets[r.itemKey] = 'pattern';
      }
      renderPatternDialog();
    });
  }

  // ---------------------------------------------------------------- public hooks
  async function onShow() {
    bind();
    S.loaded = true;
    S.revision = null;
    if (window.GtnhNei && window.GtnhNei.onShow) window.GtnhNei.onShow();
    await refreshTree(true);
  }
  function onShowPatterns() { loadPatterns(); }

  window.GtnhTree = { onShow, onShowPatterns, tick, onItemPicked: pickItem, toggleCollapse, openPath, openMachine };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', bind); else bind();
  setInterval(tick, 1200);
})();
