/* 区域规划器：俯视地图（Vue 3 + SVG，本地 vendor，无构建）
 *
 * 数据：autobuild_map_data（areas / stations / storages / orders / player）
 * 划区：在图上拖一个 X/Z 矩形 → 填 name / scope / Y 范围 → autobuild_area_add
 * 删除：autobuild_area_remove { index }
 */
(() => {
  'use strict';
  if (typeof Vue === 'undefined') return;

  const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
  const ICON_CACHE = new Map();

  const app = Vue.createApp({
    data() {
      return {
        snap: null,
        err: '',
        loading: false,
        saving: false,
        mode: 'browse',
        view: { x: -48, z: -32, w: 96, h: 64 },
        drag: null,
        draft: null,
        draftName: '',
        draftScope: 'BOTH',
        draftYMin: 0,
        draftYMax: 0,
        draftThickness: 12,
        hover: null,
        showGrid: true,
        centered: false,
        datumY: null,
        onlyAtDatum: false,
        showPath: true,
        showTrail: false,
        showRows: true,
        clearingTrail: false,
        slice: null,
        sliceKey: '',
        sliceBusy: false,
        sliceErr: '',
        renderW: 0,
        icons: {},
        jmTiles: [],
        jmLayers: [],
        jmLayer: 'day',
        jmReady: false,
        jmErr: '',
      };
    },
    computed: {
      areas() { return (this.snap && this.snap.areas) || []; },
      stations() { return (this.snap && this.snap.stations) || []; },
      storages() { return (this.snap && this.snap.storages) || []; },
      orders() { return (this.snap && this.snap.orders) || []; },
      player() { return (this.snap && this.snap.player) || null; },
      viewBoxText() { const v = this.view; return v.x + ' ' + v.z + ' ' + v.w + ' ' + v.h; },
      gridStep() {
        const t = this.view.w / 8;
        const steps = [1, 2, 4, 8, 16, 32, 64, 128, 256, 512];
        for (const s of steps) if (s >= t) return s;
        return 1024;
      },
      gridXs() {
        const v = this.view;
        const out = [];
        const step = this.gridStep;
        const first = Math.ceil(v.x / step) * step;
        for (let x = first; x <= v.x + v.w && out.length < 200; x += step) out.push(x);
        return out;
      },
      gridZs() {
        const v = this.view;
        const out = [];
        const step = this.gridStep;
        const first = Math.ceil(v.z / step) * step;
        for (let z = first; z <= v.z + v.h && out.length < 200; z += step) out.push(z);
        return out;
      },
      // 画布每 1 个世界单位对应多少 CSS 像素：让标签/标记在各种屏宽下保持稳定的屏幕尺寸。
      pxPerUnit() { return this.renderW > 0 ? this.renderW / this.view.w : 0; },
      labelSize() {
        const k = this.pxPerUnit;
        return k > 0 ? Math.max(0.15, 12 / k) : Math.max(0.35, this.view.w / 80);
      },
      markerR() {
        const k = this.pxPerUnit;
        return k > 0 ? Math.max(0.1, 5.5 / k) : Math.max(0.35, this.view.w / 150);
      },
      draftRect() {
        if (!this.draft) return null;
        const d = this.draft;
        const x = Math.min(d.x1, d.x2), z = Math.min(d.z1, d.z2);
        return { x: x, y: z, w: Math.abs(d.x2 - d.x1) + 1, h: Math.abs(d.z2 - d.z1) + 1 };
      },
      draftBounds() {
        if (!this.draft) return null;
        const d = this.draft;
        return {
          x1: Math.min(d.x1, d.x2), x2: Math.max(d.x1, d.x2),
          z1: Math.min(d.z1, d.z2), z2: Math.max(d.z1, d.z2),
        };
      },
      hoverText() {
        if (!this.hover) return '—';
        return Math.floor(this.hover.x) + ', ' + Math.floor(this.hover.z);
      },
      statusLine() {
        const s = this.snap || {};
        const p = this.player;
        const bits = [];
        if (p) bits.push('玩家 ' + p.x + ', ' + p.y + ', ' + p.z);
        bits.push('区域 ' + this.areas.length);
        bits.push('站点 ' + this.stations.length);
        bits.push('仓储 ' + this.storages.length);
        bits.push('订单 ' + this.orders.length);
        if (s.dim != null) bits.push('dim ' + s.dim);
        bits.push('足迹 ' + this.trailCount);
        if (this.navPointsRaw.length) bits.push('路径 ' + this.navPointsRaw.length + ' 点（' + (this.navPath.state || '?') + '）');
        return bits.join(' · ');
      },
      shownAreas() {
        if (!this.onlyAtDatum) return this.areas;
        return this.areas.filter((a) => this.areaOnPlane(a));
      },
      trailCount() { return ((this.snap && this.snap.trail && this.snap.trail.points) || []).length; },
      rows() { return (this.snap && this.snap.rows) || []; },
      trailSegments() {
        const pts = (this.snap && this.snap.trail && this.snap.trail.points) || [];
        const segs = [];
        let cur = null;
        for (let i = 0; i < pts.length; i++) {
          const p = pts[i];
          if (p[4] || !cur) { cur = []; segs.push(cur); }
          cur.push((p[0] + 0.5) + ',' + (p[2] + 0.5));
        }
        return segs;
      },
      navPath() { return (this.snap && this.snap.navPath) || null; },
      navPointsRaw() { return (this.navPath && this.navPath.points) || []; },
      navPathPoints() {
        const pts = this.navPointsRaw;
        const out = [];
        for (let i = 0; i < pts.length; i++) out.push((pts[i][0] + 0.5) + ',' + (pts[i][2] + 0.5));
        return out.join(' ');
      },
      navNextPoint() {
        const idx = Number(this.navPath && this.navPath.index);
        const pts = this.navPointsRaw;
        if (!pts.length) return null;
        return pts[Math.max(0, Math.min(pts.length - 1, Number.isFinite(idx) ? idx : 0))];
      },
      navGoal() { return this.navPath && this.navPath.goal; },
      devices() { return (this.snap && this.snap.devices) || []; },
      jmVisible() {
        const v = this.view;
        return (this.jmTiles || []).filter((t) => {
          const x = t.rx * 512, z = t.rz * 512;
          return x < v.x + v.w && x + 512 > v.x && z < v.z + v.h && z + 512 > v.z;
        });
      },
      slotKeys() {
        const out = new Set();
        for (const r of this.rows) for (const s of (r.slots || [])) {
          if (s.machine) out.add(s.machine[0] + ',' + s.machine[2]);
        }
        return out;
      },
      /** 设备排里已经画成「槽位」的格子，不再重复画一遍站点方块。 */
      stationMarks() {
        if (!this.showRows) return this.stations;
        const keys = this.slotKeys;
        return this.stations.filter((s) => !keys.has(s.x + ',' + s.z));
      },
    },
    watch: {
      view: {
        deep: true,
        handler() { this.applyViewBox(); this.scheduleSlice(220); },
      },
      datumY() { this.afterDatum(); },
    },
    methods: {
      applyViewBox() {
        const svg = this.$refs.svg;
        if (svg) svg.setAttribute('viewBox', this.viewBoxText);
      },
      /** 设备排的「线」折线：每格线取方块中心 → SVG "x,z x,z …"。 */
      rowLinePoints(r) {
        const pts = (r && r.lines) || [];
        const out = [];
        for (let i = 0; i < pts.length; i++) out.push((pts[i][0] + 0.5) + ',' + (pts[i][2] + 0.5));
        return out.join(' ');
      },
      slotStateLabel(st) {
        const k = String(st || '').toLowerCase();
        if (k === 'free') return '空槽';
        if (k === 'reserved') return '已预留';
        if (k === 'built') return '已建成';
        return st || '—';
      },
      slotCaption(s) {
        const nm = (s && s.deviceName) || '';
        if (!nm) return '';
        return nm.replace(/^高压/, '').replace(/^蒸汽/, '').slice(0, 3);
      },
      deviceLabel(d) {
        const te = (d && d.te) || '';
        if (te === 'TileTankWater') return '集水器壁板';
        if (te.indexOf('Pipe') >= 0) return '管道';
        if (d && d.name && d.name !== '机器') return d.name;
        return te || '设备';
      },
      iconKey(id, meta) { return String(id || '') + '@' + (meta == null ? 0 : meta); },
      slotIconKey(s) { return this.iconKey(s.itemRegistryId, s.itemMeta); },
      supplyIconKey(r) {
        if (!r || !r.supplyItem) return '';
        const p = String(r.supplyItem).split('@');
        return this.iconKey(p[0], p[1] == null ? 0 : p[1]);
      },
      deviceIconKey(d) { return this.iconKey(d.id, d.meta); },
      /** 给槽位/供能/设备方块预取方块贴图（autobuild_item_icon，带缓存）。 */
      prefetchIcons() {
        const map = {};
        for (const r of this.rows) {
          for (const s of (r.slots || [])) {
            if (s.itemRegistryId) map[this.slotIconKey(s)] = { id: s.itemRegistryId, meta: s.itemMeta };
          }
          if (r.supplyItem) {
            const p = String(r.supplyItem).split('@');
            map[this.iconKey(p[0], p[1] == null ? 0 : p[1])] = { id: p[0], meta: p[1] ? Number(p[1]) : 0 };
          }
        }
        for (const d of this.devices) if (d.id) map[this.deviceIconKey(d)] = { id: d.id, meta: d.meta || 0 };
        for (const k of Object.keys(map)) {
          if (this.icons[k]) continue;
          const cached = ICON_CACHE.get(k);
          if (cached) { this.icons[k] = cached; continue; }
          const v = map[k];
          this.iconUrlFor(v.id, v.meta).then((u) => { if (u) this.icons[k] = u; });
        }
      },
      /** 每个设备型号一个稳定色相（同一台机器在边框/图例里颜色一致）。 */
      deviceColor(id) {
        const str = String(id || '');
        let h = 0;
        for (let i = 0; i < str.length; i++) h = (h * 31 + str.charCodeAt(i)) % 360;
        return 'hsl(' + h + ' 58% 56%)';
      },
      // ---- 基准面 Y ----
      areaOnPlane(a) {
        return this.datumY != null && a.minY <= this.datumY && this.datumY <= a.maxY;
      },
      areaMiss(a) {
        return this.datumY != null && !this.areaOnPlane(a);
      },
      nudgeDatum(d) {
        if (this.datumY == null || Number.isNaN(this.datumY)) this.datumY = this.player ? this.player.y : 64;
        this.datumY = Math.max(0, Math.min(255, Number(this.datumY) + d));
      },
      datumToPlayer() {
        if (this.player) this.datumY = this.player.y;
      },
      afterDatum() {
        if (this.draft && this.datumY != null) {
          this.draftYMin = this.datumY;
          this.draftYMax = this.datumY + (Number(this.draftThickness) || 12) - 1;
        }
        this.scheduleSlice(0);
      },
      applyThickness() {
        if (this.draft && this.datumY != null) {
          this.draftYMin = this.datumY;
          this.draftYMax = this.datumY + (Number(this.draftThickness) || 12) - 1;
        }
      },
      desiredSliceKey() {
        if (this.datumY == null || Number.isNaN(this.datumY)) return '';
        const v = this.view;
        const cols = Math.max(16, Math.min(128, Math.ceil(v.w)));
        const rows = Math.max(16, Math.min(128, Math.ceil(v.h)));
        const x0 = Math.floor(v.x + v.w / 2 - cols / 2);
        const z0 = Math.floor(v.z + v.h / 2 - rows / 2);
        return [this.datumY, x0, z0, cols, rows].join(',');
      },
      scheduleSlice(delay) {
        if (this.datumY == null) return;
        clearTimeout(this._sliceTimer);
        this._sliceTimer = setTimeout(() => this.loadSlice(), delay == null ? 250 : delay);
      },
      /** 方块贴图：按 id@meta 取 64x64 物品图标（带缓存）。 */
      async iconUrlFor(id, meta) {
        const k = id + '@' + meta;
        if (ICON_CACHE.has(k)) return ICON_CACHE.get(k);
        ICON_CACHE.set(k, '');
        try {
          const r = await window.__rts.tool('autobuild_item_icon', { registryId: id, meta: meta });
          const u = r && r.dataUrl ? r.dataUrl : '';
          ICON_CACHE.set(k, u);
          return u;
        } catch (e) {
          ICON_CACHE.set(k, '');
          return '';
        }
      },
      async cellsToDataUrl(r) {
        const cols = r.cols, rows = r.rows;
        const px = 16; // 每格 16px 贴图
        const cv = document.createElement('canvas');
        cv.width = cols * px; cv.height = rows * px;
        const ctx = cv.getContext('2d');
        ctx.imageSmoothingEnabled = false;
        const details = r.details || [];
        const byPos = {};
        const keys = {};
        for (let i = 0; i < details.length; i++) {
          const d = details[i];
          byPos[d.x + ',' + d.z] = d;
          if (d.id) keys[d.id + '@' + d.meta] = { id: d.id, meta: d.meta };
        }
        const keyList = Object.keys(keys);
        const urls = {};
        await Promise.all(keyList.map(async (k) => {
          urls[k] = await this.iconUrlFor(keys[k].id, keys[k].meta);
        }));
        const imgs = {};
        await Promise.all(keyList.map((k) => new Promise((res) => {
          const u = urls[k];
          if (!u) { res(); return; }
          const img = new Image();
          img.onload = () => { imgs[k] = img; res(); };
          img.onerror = () => res();
          img.src = u;
        })));
        for (let z = 0; z < rows; z++) {
          const row = (r.cells && r.cells[z]) || '';
          for (let x = 0; x < cols; x++) {
            const ch = row.charAt(x);
            if (ch === '.') continue;
            if (ch === '~') { ctx.fillStyle = 'rgba(59,130,246,.55)'; ctx.fillRect(x * px, z * px, px, px); continue; }
            if (ch === '?') { ctx.fillStyle = 'rgba(220,38,38,.28)'; ctx.fillRect(x * px, z * px, px, px); continue; }
            const d = byPos[(r.x0 + x) + ',' + (r.z0 + z)];
            const img = d ? imgs[d.id + '@' + d.meta] : null;
            if (img) ctx.drawImage(img, x * px, z * px, px, px);
            else { ctx.fillStyle = '#475569'; ctx.fillRect(x * px, z * px, px, px); }
          }
        }
        return cv.toDataURL();
      },
      async loadSlice() {
        if (this.sliceBusy) return;
        const key = this.desiredSliceKey();
        if (!key || key === this.sliceKey) return;
        if (this.jmReady && this.jmVisible.length) {
          // 有 JourneyMap 俯拍图时不再扫 topdown 切片
          this.slice = null;
          this.sliceKey = key;
          return;
        }
        const rts = window.__rts;
        if (!rts || !rts.tool) return;
        const v = this.view;
        const cols = Math.max(16, Math.min(128, Math.ceil(v.w)));
        const rows = Math.max(16, Math.min(128, Math.ceil(v.h)));
        const x0 = Math.floor(v.x + v.w / 2 - cols / 2);
        const z0 = Math.floor(v.z + v.h / 2 - rows / 2);
        this.sliceBusy = true;
        try {
          // 底图 = 俯拍图：每个 X/Z 列取最高方块（不再是一层 Y 的切片）
          const r = await rts.tool('autobuild_map_topdown', {
            x0, z0, x1: x0 + cols - 1, z1: z0 + rows - 1,
          });
          const href = await this.cellsToDataUrl(r);
          this.slice = { href: href, x: r.x0, y: r.z0, w: r.cols, h: r.rows };
          this.sliceKey = key;
          this.sliceErr = '';
        } catch (e) {
          this.sliceErr = String(e.message || e);
        } finally {
          this.sliceBusy = false;
        }
        if (this.desiredSliceKey() !== this.sliceKey) this.scheduleSlice(80);
      },
      aspect() {
        const svg = this.$refs.svg;
        if (!svg) return 0.62;
        const r = svg.getBoundingClientRect();
        if (!r.width || !r.height) return 0.62;
        return r.height / r.width;
      },
      syncAspect() {
        const svg = this.$refs.svg;
        if (svg) {
          const r = svg.getBoundingClientRect();
          if (r.width) this.renderW = r.width;
        }
        const a = this.aspect();
        if (a > 0.1 && a < 10) this.view = { ...this.view, h: this.view.w * a };
      },
      setMode(m) {
        this.mode = m;
        this.drag = null;
      },
      toWorld(e) {
        const svg = this.$refs.svg;
        const r = svg.getBoundingClientRect();
        const v = this.view;
        return {
          x: v.x + ((e.clientX - r.left) / r.width) * v.w,
          z: v.z + ((e.clientY - r.top) / r.height) * v.h,
        };
      },
      onWheel(e) {
        const r = this.$refs.svg.getBoundingClientRect();
        const fx = (e.clientX - r.left) / r.width;
        const fy = (e.clientY - r.top) / r.height;
        const k = e.deltaY > 0 ? 1.15 : 1 / 1.15;
        const nw = clamp(this.view.w * k, 8, 2048);
        const nh = nw * (this.view.h / this.view.w);
        this.view = {
          x: this.view.x + fx * this.view.w - fx * nw,
          z: this.view.z + fy * this.view.h - fy * nh,
          w: nw, h: nh,
        };
      },
      onDown(e) {
        if (!this.$refs.svg) return;
        if (this.mode === 'draw') {
          if (e.button !== 0) return;
          const p = this.toWorld(e);
          const x = Math.floor(p.x), z = Math.floor(p.z);
          this.drag = { type: 'draw', x1: x, z1: z };
          this.draft = { x1: x, z1: z, x2: x, z2: z };
        } else {
          if (e.button !== 0 && e.button !== 1) return;
          this.drag = { type: 'pan', px: e.clientX, py: e.clientY, vx: this.view.x, vz: this.view.z };
        }
        try { e.currentTarget.setPointerCapture(e.pointerId); } catch (_) { /* ignore */ }
      },
      onMove(e) {
        if (!this.$refs.svg) return;
        const p = this.toWorld(e);
        this.hover = p;
        if (!this.drag) return;
        if (this.drag.type === 'pan') {
          const r = this.$refs.svg.getBoundingClientRect();
          const dx = ((e.clientX - this.drag.px) / r.width) * this.view.w;
          const dz = ((e.clientY - this.drag.py) / r.height) * this.view.h;
          this.view = { ...this.view, x: this.drag.vx - dx, z: this.drag.vz - dz };
        } else if (this.drag.type === 'draw') {
          this.draft = {
            x1: this.drag.x1, z1: this.drag.z1,
            x2: Math.floor(p.x), z2: Math.floor(p.z),
          };
        }
      },
      onUp() {
        if (this.drag && this.drag.type === 'draw' && this.draft) this.finishDraft();
        this.drag = null;
      },
      finishDraft() {
        if (!this.draftBounds) return;
        if (this.datumY == null) this.datumY = this.player ? this.player.y : 64;
        this.draftYMin = this.datumY;
        this.draftYMax = this.datumY + (Number(this.draftThickness) || 12) - 1;
      },
      centerPlayer() {
        const p = this.player;
        if (!p) return;
        this.view = { x: p.x + 0.5 - this.view.w / 2, z: p.z + 0.5 - this.view.h / 2, w: this.view.w, h: this.view.h };
      },
      fitAll() {
        let minX = 1e9, maxX = -1e9, minZ = 1e9, maxZ = -1e9;
        const add = (x, z) => {
          if (x < minX) minX = x; if (x > maxX) maxX = x;
          if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
        };
        this.areas.forEach((a) => { add(a.minX, a.minZ); add(a.maxX, a.maxZ); });
        this.stations.forEach((s) => add(s.x, s.z));
        this.storages.forEach((s) => add(s.x, s.z));
        if (this.player) add(this.player.x, this.player.z);
        if (minX > maxX) return;
        const pad = Math.max(8, Math.max(maxX - minX, maxZ - minZ) * 0.12);
        const aw = this.aspect();
        let W = (maxX - minX + 1) + 2 * pad;
        let H = (maxZ - minZ + 1) + 2 * pad;
        // 让视图比例等于画布比例：内容太宽就加高，太高就加宽（原实现把大的一边缩小，会裁掉工作区）。
        if (H / W < aw) H = W * aw; else W = H / aw;
        this.view = {
          x: minX - pad - (W - (maxX - minX + 1)) / 2,
          z: minZ - pad - (H - (maxZ - minZ + 1)) / 2,
          w: W, h: H,
        };
      },
      focusArea(a) {
        const w = clamp((a.maxX - a.minX + 1) * 1.6, 24, 512);
        const h = w * this.aspect();
        const cx = (a.minX + a.maxX) / 2 + 0.5, cz = (a.minZ + a.maxZ) / 2 + 0.5;
        this.view = { x: cx - w / 2, z: cz - h / 2, w, h };
      },
      async refresh() {
        if (this.loading) return;
        const rts = window.__rts;
        if (!rts || !rts.tool) return;
        this.loading = true;
        try {
          this.snap = await rts.tool('autobuild_map_data', {});
          this.err = '';
          this.prefetchIcons();
          this.loadJourneyMap();
        } catch (e) {
          this.err = String(e.message || e);
        } finally {
          this.loading = false;
        }
        if (!this.centered && this.player) {
          this.centered = true;
          this.centerPlayer();
        }
        if (this.datumY == null && this.player) this.datumY = this.player.y;
      },
      /** 底图 = JourneyMap 渲染好的俯拍图 tile（rtsforeman 遥测服务 /rtsforeman/v1/map/tiles）。 */
      async loadJourneyMap() {
        try {
          const resp = await fetch('/rtsforeman/v1/map/tiles?layer=' + encodeURIComponent(this.jmLayer || 'day'));
          if (!resp.ok) throw new Error('HTTP ' + resp.status);
          const j = await resp.json();
          this.jmTiles = (j && j.tiles) || [];
          this.jmLayers = (j && j.layers) || [];
          this.jmReady = !!(j && j.available);
          this.jmErr = '';
        } catch (e) {
          this.jmErr = String((e && e.message) || e);
        }
      },
      async saveDraft() {
        if (!this.draft || !this.draftBounds || this.saving) return;
        const b = this.draftBounds;
        this.saving = true;
        this.err = '';
        try {
          await window.__rts.tool('autobuild_area_add', {
            name: this.draftName || ('工作区 ' + (this.areas.length + 1)),
            scope: this.draftScope,
            x1: b.x1, y1: Number(this.draftYMin), z1: b.z1,
            x2: b.x2, y2: Number(this.draftYMax), z2: b.z2,
          });
          this.draft = null;
          this.draftName = '';
          await this.refresh();
        } catch (e) {
          this.err = String(e.message || e);
        } finally {
          this.saving = false;
        }
      },
      async removeArea(a) {
        if (!(await window.__rtsConfirm('删除工作区', '删除工作区「' + a.label + '」？', { okText: '删除' }))) return;
        try {
          await window.__rts.tool('autobuild_area_remove', { index: a.index });
          await this.refresh();
        } catch (e) {
          this.err = String(e.message || e);
        }
      },
      async clearTrail() {
        if (this.clearingTrail) return;
        this.clearingTrail = true;
        try {
          await window.__rts.tool('autobuild_map_trail_clear', {});
          await this.refresh();
        } catch (e) {
          this.err = String(e.message || e);
        } finally {
          this.clearingTrail = false;
        }
      },
      async onShow() {
        this.$nextTick(() => this.syncAspect());
        await this.refresh();
      },
    },
    mounted() {
      this._onResize = () => this.syncAspect();
      window.addEventListener('resize', this._onResize);
      this.$nextTick(() => this.syncAspect());
      setInterval(() => {
        const tab = document.getElementById('tabMap');
        if (tab && tab.offsetParent !== null) this.refresh();
      }, 3000);
    },
  });

  if (window.Antd) app.use(window.Antd);
  const vm = app.mount('#mapApp');
  window.GtnhMap = { onShow() { return vm.onShow(); }, refresh() { return vm.refresh(); } };
})();
