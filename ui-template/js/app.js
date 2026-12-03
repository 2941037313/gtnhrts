window.GTNH_UI = window.GTNH_UI || {};

/**
 * GTNH-RTS Commander — Dual Architecture Controller (MuoniumPlayer v2.7.1-gtnh.3 + iOSMusic)
 * - 1:1 MuoniumPlayer v2.7.1 Dynamic Island (Left circular icon plate, 5 official styles,
 *   336x148 MusicCardLayout expanded card, seamless 2-way standalone <-> 3-way Muonium Mixin carousel)
 * - Complete UI coverage for ALL 13 RtsUiApi subsystems + Blueprint Library + GTNH Planner + 8-Tool 3D Workspace
 */
(function () {
  const API = window.RtsUiApi;
  const THEMES = window.GTNH_UI.THEMES;
  const TIERS = window.GTNH_UI.GT_TIERS;
  const GLASS = window.GTNH_UI.GlassEngine;

  const B3D_HOTBAR = [
    { key: "gregtech:gt.blockmachines@433",  name: "HV 化学反应釜",   abbr: "釜", tier: "HV", color: "#38BDF8", stock: 2,  kind: "SINGLE" },
    { key: "gregtech:gt.blockmachines@1000", name: "电动高炉 (EBF)", abbr: "炉", tier: "HV", color: "#F59E0B", stock: 1,  kind: "MULTIBLOCK" },
    { key: "gregtech:gt.blockcasings3@11",   name: "超净间过滤方块", abbr: "净", tier: "HV", color: "#A855F7", stock: 64, kind: "SINGLE" },
    { key: "gregtech:gt.blockmachines@5132", name: "不锈钢流体管",   abbr: "管", tier: "HV", color: "#94A3B8", stock: 48, kind: "SINGLE" },
    { key: "gregtech:gt.blockmachines@1423", name: "HV 银质电缆",    abbr: "缆", tier: "HV", color: "#FACC15", stock: 96, kind: "SINGLE" },
    { key: "appliedenergistics2:tile.BlockCableBus@16", name: "AE2 智能线缆", abbr: "ME", tier: "EV", color: "#6366F1", stock: 32, kind: "SINGLE" }
  ];

  function isMultiblockItem(itOrName) {
    if (!itOrName) return false;
    if (typeof itOrName === "object" && itOrName.kind) return itOrName.kind === "MULTIBLOCK";
    const s = String(typeof itOrName === "object" ? itOrName.name : itOrName);
    return /电动高炉|EBF|砖高炉|蒸馏塔|大型|真空冷冻|多方块|控制器/i.test(s);
  }

  const B3D_TOOL_LABELS = {
    single: "智能投影建造",
    box: "3D 框选铺设",
    blueprint: "蓝图采集与摆放",
    culling: "隐藏遮蔽切片",
    demolish: "安全 1x1 拆除",
    wrench: "格雷扳手连接",
    region: "3D 名单区域框选",
    nav: "寻路与物品交互"
  };

  const ISLAND_STYLES = [
    { id: "LIQUID_GLASS",  name: "液态玻璃" },
    { id: "PILL",          name: "经典胶囊" },
    { id: "COMPACT",       name: "紧凑状态" },
    { id: "BOUNCE",        name: "回弹胶囊" },
    { id: "MUSIC_CAPSULE", name: "音乐胶囊" }
  ];

  const MUONIUM_TRACKS = [
    { title: "夜に駆ける", artist: "YOASOBI", abbr: "夜", colorA: "#EC4899", colorB: "#4F46E5", durationSec: 261, liked: true },
    { title: "Aria Math (GTNH Mix)", artist: "C418", abbr: "A", colorA: "#38BDF8", colorB: "#0F766E", durationSec: 309, liked: false },
    { title: "红莲华", artist: "LiSA", abbr: "莲", colorA: "#F43F5E", colorB: "#991B1B", durationSec: 237, liked: true },
    { title: "Starlight Assembly", artist: "GregTech OST", abbr: "星", colorA: "#A855F7", colorB: "#1E3A8A", durationSec: 284, liked: false }
  ];

  const BACKEND_PROFILES = {
    sdl_gpu:    { id: "sdl_gpu",    short: "SDL_GPU 456 FPS", name: "Angelica 2.2+ SDL_GPU / Vulkan (60Hz HUD复用)", baseFps: 456, jitter: 14, ping: 24,  skiaMs: "0.262 ms" },
    opengl:     { id: "opengl",     short: "OpenGL 218 FPS",  name: "Angelica OpenGL Core (主 FBO 直画)",            baseFps: 218, jitter: 10, ping: 34,  skiaMs: "0.410 ms" },
    heavy_base: { id: "heavy_base", short: "大基地 36 FPS",    name: "后期超大基地压测 (低帧黄/红健康色演示)",         baseFps: 36,  jitter: 12, ping: 148, skiaMs: "0.310 ms" }
  };

  const state = {
    route: "home",               // home | ai | crafting | blueprints | storage | lines | special | oresim | tinkers | world
    history: ["home"],
    histIdx: 0,
    themeId: "mp-liquid-glass",
    // MuoniumPlayer v2.7.1-gtnh.3 Seamless Dynamic Island
    muoniumModInstalled: true,   // true = optional Mixin 3-way carousel; false = standalone identical 2-way island
    backendProfile: "sdl_gpu",
    islandStyle: "LIQUID_GLASS", // LIQUID_GLASS | PILL | COMPACT | BOUNCE | MUSIC_CAPSULE
    islandExpanded: false,
    islandCardView: "MUSIC",     // "MUSIC" | "RTS" inside exact 336x148 MusicCardLayout expanded card!
    islandRotate: true,
    islandLockedPage: null,      // null (auto rotate) | "STATUS" | "NOW_PLAYING" | "RTS_QUEUE"
    islandActivePage: "STATUS",
    islandPageChangedAt: performance.now(),
    islandDurations: { STATUS: 4.5, NOW_PLAYING: 5.5, RTS_QUEUE: 5.0 },
    islandShowFps: true,
    islandShowPing: true,
    islandShowClock: true,
    islandNotice: null,          // { title, value, tone, expiresAt }
    musicPlaying: true,
    musicIdx: 0,
    musicPosSec: 112,
    liveFps: 456,
    livePing: 24,
    sidebarCollapsed: false,
    worldMode: false,
    showNei: true,
    neiQuery: "",
    neiBookmarks: [
      "gregtech:gt.blockmachines@1000",
      "gregtech:gt.blockmachines@1102",
      "gregtech:gt.metaitem.01@32703",
      "appliedenergistics2:tile.BlockController"
    ],
    searchQuery: "",
    // Sub-tabs & interactive page state
    aiSubTab: "config",          // config | tools | http
    aiSelectedTool: "plan_craft",
    aiToolArgs: '{"query":"纳米处理器","count":16}',
    aiToolResult: "",
    craftSubTab: "queue",        // queue | tree | search | pinned
    craftExactInput: "gregtech:gt.metaitem.01@32703",
    bpSubTab: "library",         // library | planner
    bpSelectedId: "bp_ebf_hv",
    bpSearch: "",
    storageSubTab: "filter",     // filter | stations | lists | diag
    stationTypeFilter: "ALL",
    diagCoord: { x: 145, y: 65, z: -26 },
    lineFilter: "ALL",           // ALL | BLACK_BOX | PASSIVE | SINGLE_MACHINE_IO
    specialTab: "crops",         // crops | bees | tc4
    cropZoneId: "farm_north",
    cropAutoStat: true,
    cropSearch: "",
    beeRadius: 32,
    beeSearch: "",
    beeCustomSpecies: "",
    oreTab: "veins",             // veins | oil | esp
    oreRadiusChunks: 24,
    oreOilQuery: "",
    ticToolId: "pickaxe",
    ticActiveSlot: 0,
    ticMatSearch: "",
    ticCount: 1,
    ticParts: ["钴 (Cobalt)", "纸 (Paper)", "玛玉灵 (Manyullyn)", "钢 (Steel)"],
    // Overlays
    queuePopoverOpen: false,
    overlay: null,               // null | themes | palette | settings
    settingsCat: "glass",        // glass | runtime | layout | compat
    paletteSlot: "accent",
    customColors: {},
    scene: "mc_daylight",
    // 3D Build & Safe Demolition workspace state
    b3dTool: "single",           // single (auto-match!) | box | blueprint | culling | demolish | wrench | region | nav
    b3dHotbarIdx: 0,
    b3dDrawer: null,             // null | browse | blueprint | planner | proj | demo
    b3dPlannerId: "pl_epoxy",
    b3dBrowseQuery: "",
    b3dBoxFill: "solid",         // solid | hollow | walls | floor | stairs | cylinder
    b3dBpCapture: false,         // true when picking 3D cuboid corners A->B to capture blueprint
    b3dBpCaptureName: "",
    b3dRegionLabel: "",
    b3dCuboid: { tool: null, a: null, b: null, screenA: null, screenB: null },
    b3dCullingEnabled: false,
    b3dCullMode: "y_slice",      // y_slice | roof | shell | box
    b3dCullY: 68,
    b3dDemoMode: "SINGLE",       // SINGLE | BOX | CONNECTED | INSTANT
    b3dDemoChainMax: 64,
    b3dRegionKind: "whitelist",  // whitelist | blacklist | passive
    b3dWrenchSide: "NORTH",
    b3dStructClicks: 64,
    b3dNavAction: "walk",        // walk | use
    b3dUseTimes: 1,
    b3dCompassOpen: false,
    b3dPins: []
  };

  // ======================== Helpers ========================
  const getTheme = id => THEMES.find(t => t.id === (id || state.themeId)) || THEMES[0];
  const getTier = id => TIERS.find(t => t.id === id) || TIERS[3];
  const tierBadge = id => {
    const t = getTier(id);
    return `<span class="mp-tier" style="--tier-bg:${t.bg};--tier-fg:${t.fg};">${t.id}</span>`;
  };
  const esc = s => String(s || "").replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));

  function isLightHex(hex) {
    const c = (hex || "#000000").replace("#", "");
    const r = parseInt(c.slice(0, 2), 16) || 0;
    const g = parseInt(c.slice(2, 4), 16) || 0;
    const b = parseInt(c.slice(4, 6), 16) || 0;
    return (0.299 * r + 0.587 * g + 0.114 * b) > 160;
  }

  function hexToHsb(hex) {
    const c = (hex || "#64A8FF").replace("#", "");
    const r = (parseInt(c.slice(0, 2), 16) || 0) / 255;
    const g = (parseInt(c.slice(2, 4), 16) || 0) / 255;
    const b = (parseInt(c.slice(4, 6), 16) || 0) / 255;
    const max = Math.max(r, g, b), min = Math.min(r, g, b), d = max - min;
    let h = 0;
    if (d !== 0) {
      if (max === r) h = ((g - b) / d) % 6;
      else if (max === g) h = (b - r) / d + 2;
      else h = (r - g) / d + 4;
      h = Math.round(h * 60);
      if (h < 0) h += 360;
    }
    return { h, s: max === 0 ? 0 : Math.round((d / max) * 100), b: Math.round(max * 100) };
  }

  function hsbToHex(h, s, v) {
    s /= 100; v /= 100;
    const c = v * s, x = c * (1 - Math.abs(((h / 60) % 2) - 1)), m = v - c;
    let r = 0, g = 0, b = 0;
    if (h < 60) { r = c; g = x; } else if (h < 120) { r = x; g = c; }
    else if (h < 180) { g = c; b = x; } else if (h < 240) { g = x; b = c; }
    else if (h < 300) { r = x; b = c; } else { r = c; b = x; }
    const toH = n => Math.round((n + m) * 255).toString(16).padStart(2, "0").toUpperCase();
    return `#${toH(r)}${toH(g)}${toH(b)}`;
  }

  function toast(resOrMsg) {
    const msg = typeof resOrMsg === "string" ? resOrMsg : (resOrMsg && resOrMsg.message) || "操作完成";
    const host = document.getElementById("mp-toast-stack");
    const el = document.createElement("div");
    el.className = "mp-toast";
    el.textContent = msg;
    host.appendChild(el);
    setTimeout(() => {
      el.style.opacity = "0";
      el.style.transform = "translateY(-6px)";
      el.style.transition = "all 180ms ease";
      setTimeout(() => el.remove(), 200);
    }, 2400);
  }

  function bindSPlayerRipples() {
    document.addEventListener("pointerdown", e => {
      const btn = e.target.closest(".mp-btn, .mp-icon-btn, .mp-play-fab, .mp-nav-item, .b3d-tool-btn");
      if (!btn) return;
      const r = btn.getBoundingClientRect();
      const diam = Math.hypot(r.width, r.height) * 1.45;
      const rip = document.createElement("span");
      rip.className = "s-ripple";
      rip.style.width = `${diam}px`;
      rip.style.height = `${diam}px`;
      rip.style.left = `${e.clientX - r.left}px`;
      rip.style.top = `${e.clientY - r.top}px`;
      btn.appendChild(rip);
      setTimeout(() => rip.remove(), 780);
    }, { passive: true });
  }

  // ======================== Theme, GlassLook Two-Tier Thinning & Layout ========================
  function resolvedPalette(theme) {
    return Object.assign({}, theme.pal, state.customColors[theme.id] || {});
  }

  function syncGlassLookCssVars() {
    const cfg = GLASS.getConfig();
    const root = document.documentElement;
    // Exact MuoniumPlayer v2.7.1-gtnh.3 GlassLook.java lines 448 & 459:
    // rootFactor(0.12) = 4.9%, interiorFactor(0.12) = 0.07% (whisper-thin crystal glass!)
    const rootPct = Math.round(GLASS.mpRootFactor(cfg.mpTintStrength) * 100);
    const interiorPct = Math.max(0, Math.min(44, Math.round(GLASS.mpInteriorFactor(cfg.mpTintStrength) * 100 + 2)));
    const cardPct = Math.max(3, Math.min(50, Math.round(GLASS.mpInteriorFactor(cfg.mpTintStrength) * 100 + 4)));
    const borderPct = Math.round(14 + Math.min(1.2, cfg.mpEdgeGlow) * 10);
    root.style.setProperty("--glass-root-pct", `${rootPct}%`);
    root.style.setProperty("--glass-interior-pct", `${interiorPct}%`);
    root.style.setProperty("--glass-card-pct", `${cardPct}%`);
    root.style.setProperty("--glass-border-pct", `${borderPct}%`);
  }

  function applyTheme(themeId, opts) {
    const options = Object.assign({ wave: true }, opts || {});
    const theme = getTheme(themeId);
    state.themeId = theme.id;
    const pal = resolvedPalette(theme);
    const root = document.documentElement;

    root.style.setProperty("--mp-bg", pal.bg);
    root.style.setProperty("--mp-surface", pal.surface);
    root.style.setProperty("--mp-hover", pal.hover);
    root.style.setProperty("--mp-ink", pal.ink);
    root.style.setProperty("--mp-muted", pal.muted);
    root.style.setProperty("--mp-accent", pal.accent);
    root.style.setProperty("--mp-accent-hover", pal.accentHover);
    root.style.setProperty("--mp-input", pal.input);
    root.style.setProperty("--mp-nav", pal.nav);
    root.style.setProperty("--mp-border", pal.border);
    root.style.setProperty("--mp-on-accent", isLightHex(pal.accent) ? "#0B1220" : "#FFFFFF");

    document.body.classList.toggle("true-glass", !!theme.isTrueGlass);

    if (theme.isTrueGlass && theme.glass) {
      GLASS.setConfig(Object.assign({ engine: theme.engine, enabled: true }, theme.glass));
    } else {
      GLASS.setConfig({ engine: "solid", enabled: false });
    }
    syncGlassLookCssVars();

    if (options.wave) {
      if (theme.engine === "muonium") {
        const tBtn = document.getElementById("header-theme-btn");
        const r = tBtn ? tBtn.getBoundingClientRect() : { left: window.innerWidth * 0.72, top: 44, width: 80, height: 28 };
        GLASS.triggerThemeWave(r.left + r.width * 0.5, r.top + r.height * 0.5, pal.accent);
      }
      publishIslandNotice("当前主题", theme.shortName, "info", 1900);
    }

    const lbl = document.getElementById("header-theme-name");
    if (lbl) lbl.textContent = theme.shortName;
  }

  // ======================== Navigation ========================
  function navigate(route, pushHistory) {
    state.route = route;
    if (pushHistory !== false && state.history[state.histIdx] !== route) {
      state.history = state.history.slice(0, state.histIdx + 1);
      state.history.push(route);
      state.histIdx = state.history.length - 1;
    }
    document.querySelectorAll(".mp-nav-item[data-route]").forEach(b => {
      b.classList.toggle("active", b.dataset.route === route);
    });
    renderStage();
  }

  function renderSidebarPinned() {
    const host = document.getElementById("sidebar-pinned");
    if (!host) return;
    const selName = B3D_HOTBAR[state.b3dHotbarIdx].name;
    host.innerHTML = B3D_HOTBAR.slice(0, 4).map((it, idx) => `
      <button class="mp-pinned-row ${selName === it.name ? "selected" : ""}" data-pin-idx="${idx}">
        <div class="mp-cover-sq" style="background:linear-gradient(145deg,${it.color},rgba(10,16,28,0.86));">${it.abbr}</div>
        <div class="mp-pinned-meta">
          <div class="mp-pinned-title">${it.name}</div>
          <div class="mp-pinned-sub mono">${it.tier} · 库存 ${it.stock}</div>
        </div>
      </button>
    `).join("");

    host.querySelectorAll("[data-pin-idx]").forEach(btn => btn.addEventListener("click", () => {
      state.b3dHotbarIdx = parseInt(btn.dataset.pinIdx, 10);
      renderSidebarPinned();
      toast(`已设为当前幽灵投影方块：${B3D_HOTBAR[state.b3dHotbarIdx].name}`);
    }));
  }

  // ======================== Main Stage Router (All 10 Full-Featured Console Pages) ========================
  function renderStage() {
    const stage = document.getElementById("mp-stage");
    stage.innerHTML = "";
    const wrap = document.createElement("div");
    wrap.className = "mp-page-anim";
    stage.appendChild(wrap);

    if (state.route === "home") renderHome(wrap);
    else if (state.route === "ai") renderAi(wrap);
    else if (state.route === "crafting") renderCrafting(wrap);
    else if (state.route === "blueprints") renderBlueprints(wrap);
    else if (state.route === "storage") renderStorage(wrap);
    else if (state.route === "lines") renderLines(wrap);
    else if (state.route === "special") renderSpecial(wrap);
    else if (state.route === "oresim") renderOreSim(wrap);
    else if (state.route === "tinkers") renderTinkers(wrap);
    else if (state.route === "world") renderWorld(wrap);
  }

  // --- Route 1: Global Overview & Unified 4-Channel Workflow ---
  function renderHome(wrap) {
    const gs = API.getGlobalStatus();
    const job = API.crafting().getActiveJob();
    const looked = API.world().getLookedBlockPos();
    const hasRec = API.hasRecoverableJob();
    const ps = API.projection().getStatus();
    const ds = API.demolition().getStatus();
    const ore = API.oresim().getStatus();

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">基地总览与工作流 · RtsUiApi</h1>
          <div class="mp-sub">纯客户端 GTNH-RTS ${API.getModVersion()} · 坐标 (${gs.playerFeet.x}, ${gs.playerFeet.y}, ${gs.playerFeet.z}) · ${gs.dimensionName}</div>
        </div>
        <div style="display:flex;gap:7px;flex-wrap:wrap;">
          ${hasRec ? `<button class="mp-btn sm primary" data-hact="resume">↺ 恢复中断任务</button>` : ""}
          <button class="mp-btn sm" data-hact="scan">⟳ 扫描站点</button>
          <button class="mp-btn sm primary" data-hact="world">◎ 进入 3D 建造工作台</button>
          <button class="mp-btn sm danger" data-hact="stop">■ 一键全停</button>
        </div>
      </div>

      ${hasRec ? `
        <div class="mp-card" style="margin-bottom:14px;flex-direction:row;align-items:center;justify-content:space-between;border-color:color-mix(in srgb,var(--mp-accent) 52%,transparent);">
          <div>
            <span class="mp-chip accent">断点续做可用 · RtsWorkflowResume</span>
            <div style="font-size:12.5px;font-weight:600;margin-top:5px;">${API.getRecoverySummary()}</div>
          </div>
          <button class="mp-btn sm primary" data-hact="resume">立即续做 ›</button>
        </div>
      ` : ""}

      <div class="mp-hero-grid">
        <div class="mp-hero-card accent-hero">
          <div style="display:flex;justify-content:space-between;align-items:flex-start;gap:12px;">
            <div>
              <span class="mp-chip accent">${gs.activeJob ? `并行生产中 · ${job.parallel} 台运行` : "生产队列已暂停"}</span>
              <div style="font-size:19px;font-weight:750;margin-top:8px;">${job ? `${job.name} ×${job.count}` : "当前无活跃任务"}</div>
              <div class="mp-sub">${job ? `${job.summary} · 阶段 ${job.stagesDone}/${job.stagesTotal} · ETA ${job.eta}` : "前往合成队列或蓝图库下单"}</div>
            </div>
            <div class="mp-cover-sq" style="width:48px;height:48px;font-size:19px;border-radius:13px;background:linear-gradient(145deg,${job ? job.color : "#38BDF8"},#1D4ED8);">${job ? job.abbr : "GT"}</div>
          </div>
          <div class="mp-progress"><div class="mp-progress-fill" style="width:${job ? job.progress : 0}%"></div></div>
          <div style="display:flex;gap:7px;flex-wrap:wrap;">
            <button class="mp-btn sm primary" data-hact="toggle-craft">${API.crafting().isRunningQueue() ? "⏸ 暂停新派发" : "▶ 执行全部队列"}</button>
            <button class="mp-btn sm" data-jump="crafting">合成配方树</button>
            <button class="mp-btn sm" data-jump="blueprints">蓝图与 Planner</button>
            <button class="mp-btn sm" data-jump="ai">✦ AI 指挥官</button>
          </div>
        </div>

        <div class="mp-hero-card">
          <div style="display:flex;justify-content:space-between;align-items:center;">
            <span class="mp-chip ok">四通道实时工作流 · Workflow</span>
            <span class="mono" style="font-size:11px;color:var(--mp-muted);">准星: ${looked.name}</span>
          </div>
          <div style="display:grid;grid-template-columns:1fr 1fr;gap:7px;font-size:11.5px;">
            <div class="mp-setting-row" style="padding:7px 10px;"><span>◫ 幽灵投影</span><span class="mono">${ps.totalCount} (${ps.autoBuildEnabled ? "自建开" : "停"})</span></div>
            <div class="mp-setting-row" style="padding:7px 10px;"><span>⛏ 安全拆除</span><span class="mono">${ds.queueLength} (${ds.avoidAoETools ? "防3x3" : "全工具"})</span></div>
            <div class="mp-setting-row" style="padding:7px 10px;"><span>◎ 种子挖矿</span><span class="mono">${ore.miningActive ? ore.miningTarget : "待机"}</span></div>
            <div class="mp-setting-row" style="padding:7px 10px;"><span>❀ 农/蜂/TC4</span><span class="mono">${gs.cropsBusy || gs.beesBusy ? "运行中" : "就绪"}</span></div>
          </div>
          <div style="display:flex;gap:7px;flex-wrap:wrap;margin-top:auto;">
            <button class="mp-btn sm primary" data-hact="world">进入 3D 建造</button>
            <button class="mp-btn sm" data-hact="structlib">❖ 准星全息建造</button>
            <button class="mp-btn sm" data-jump="world">世界导航</button>
          </div>
        </div>
      </div>

      <div class="mp-stat-grid">
        ${[
          ["AI 指挥官 & HTTP", gs.localServerRunning ? `:${gs.localServerPort}` : "已停", `26 项工具 · ${gs.aiBusy ? "思考中" : "就绪"}`, "ai"],
          ["蓝图库 & Planner", `${API.blueprints().getAll().length} 蓝图 / ${API.planner().getAllLines().length} 链`, "采集 · 清点缺料 · 一键投射", "blueprints"],
          ["站点 & 箱子名单", `${gs.stationCount} 站 / ${gs.readableChestCount} 箱`, `模式: ${API.storage().getConfig().filterMode} · ${gs.ae2WirelessLinked ? "AE2直连" : "无无线"}`, "storage"],
          ["特色与产线", `${gs.enabledLines} 产线 · 5 矿脉`, `ESP:${ore.espEnabled ? ore.espStyle : "关"} · 匠魂就绪`, "special"]
        ].map(([lbl, val, sub, target]) => `
          <div class="mp-stat-card" data-jump="${target}">
            <div style="font-size:11px;color:var(--mp-muted);">${lbl}</div>
            <div class="mono" style="font-size:18px;font-weight:750;margin:3px 0;">${val}</div>
            <div style="font-size:11px;color:var(--mp-muted);">${sub}</div>
          </div>
        `).join("")}
      </div>

      <div class="mp-card" style="margin-bottom:14px;">
        <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;">
          <div>
            <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
              <div class="mp-h2">MuoniumPlayer v2.7.1-gtnh.3 原版同款灵动岛 &amp; 无缝三态联动</div>
              <span class="mp-chip ${state.muoniumModInstalled ? "ok" : "accent"}">${state.muoniumModInstalled ? "已装 Muonium · 唯一灵动岛三态轮播" : "未装 Muonium · gtnhrts 独立同款二态"}</span>
            </div>
            <div class="mp-sub">1:1 还原左侧圆形托盘、5 款原版样式（含 26px 音乐胶囊与 336×148 展开卡）；左键展开，右键快切轮播页。</div>
          </div>
          <div style="display:flex;gap:6px;flex-wrap:wrap;">
            <button class="mp-btn sm ${state.muoniumModInstalled ? "primary" : ""}" data-hact="toggle-muonium">${state.muoniumModInstalled ? "♪ 模拟卸载 Muonium" : "♪ 模拟装入 Muonium"}</button>
            <button class="mp-btn sm ${!state.islandLockedPage && state.islandRotate ? "primary" : ""}" data-ipage="AUTO">⟳ 自动轮播</button>
            <button class="mp-btn sm ${state.islandActivePage === "STATUS" ? "primary" : ""}" data-ipage="STATUS">FPS 状态</button>
            ${state.muoniumModInstalled ? `<button class="mp-btn sm ${state.islandActivePage === "NOW_PLAYING" ? "primary" : ""}" data-ipage="NOW_PLAYING">♪ 正在播放</button>` : ""}
            <button class="mp-btn sm ${state.islandActivePage === "RTS_QUEUE" ? "primary" : ""}" data-ipage="RTS_QUEUE">⚙ RTS 队列</button>
          </div>
        </div>
        <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;padding-top:6px;border-top:1px solid color-mix(in srgb,var(--mp-border) 18%,transparent);">
          <div style="display:flex;gap:5px;flex-wrap:wrap;align-items:center;">
            <span style="font-size:11px;color:var(--mp-muted);">5 款样式：</span>
            ${ISLAND_STYLES.map(s => `<button class="mp-btn sm ${state.islandStyle === s.id ? "primary" : ""}" data-histyle="${s.id}">${s.name}</button>`).join("")}
          </div>
          <div style="display:flex;gap:5px;flex-wrap:wrap;align-items:center;">
            <span style="font-size:11px;color:var(--mp-muted);">后端压测：</span>
            ${Object.values(BACKEND_PROFILES).map(bp => `<button class="mp-btn sm ${state.backendProfile === bp.id ? "primary" : ""}" data-hbp="${bp.id}">${bp.short}</button>`).join("")}
          </div>
        </div>
      </div>

      <div class="mp-card">
        <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;">
          <div>
            <div class="mp-h2">液态玻璃着色器实时切换（MuoniumPlayer &amp; iOSMusic 原版玻璃材质）</div>
            <div class="mp-sub">统一采用 MuoniumPlayer SPlayer 单窗结构，可自由切换两套原版物理折射玻璃着色器与 18 套主题。</div>
          </div>
          <div style="display:flex;gap:6px;flex-wrap:wrap;">
            <button class="mp-btn sm ${state.themeId === "mp-liquid-glass" ? "primary" : ""}" data-quick-theme="mp-liquid-glass">Muonium 液态玻璃</button>
            <button class="mp-btn sm ${state.themeId === "mp-crystal" ? "primary" : ""}" data-quick-theme="mp-crystal">Muonium 琉璃</button>
            <button class="mp-btn sm ${state.themeId === "iosmusic-glass" ? "primary" : ""}" data-quick-theme="iosmusic-glass">iOSMusic 色散液玻</button>
            <button class="mp-btn sm" data-hact="open-glass-tuner">⚙ 玻璃与模组设置</button>
          </div>
        </div>
      </div>
    `;

    wrap.querySelectorAll("[data-jump]").forEach(el => el.addEventListener("click", () => navigate(el.dataset.jump)));
    wrap.querySelectorAll("[data-ipage]").forEach(b => b.addEventListener("click", () => {
      const p = b.dataset.ipage;
      if (p === "AUTO") {
        state.islandLockedPage = null;
        state.islandRotate = true;
        publishIslandNotice("灵动岛轮播", state.muoniumModInstalled ? "FPS · 音乐 · RTS 三态轮播" : "FPS · RTS 二态轮播", "info", 1800);
      } else {
        selectIslandPage(p, true);
      }
      renderStage();
    }));
    wrap.querySelectorAll("[data-histyle]").forEach(b => b.addEventListener("click", () => {
      state.islandStyle = b.dataset.histyle;
      const stObj = ISLAND_STYLES.find(x => x.id === state.islandStyle);
      publishIslandNotice("灵动岛样式", stObj ? stObj.name : state.islandStyle, "info", 1800);
      renderStage();
    }));
    wrap.querySelectorAll("[data-hbp]").forEach(b => b.addEventListener("click", () => { setBackendProfile(b.dataset.hbp); renderStage(); }));
    wrap.querySelectorAll("[data-quick-theme]").forEach(b => b.addEventListener("click", () => {
      applyTheme(b.dataset.quickTheme, { wave: true });
      renderStage();
    }));
    wrap.querySelectorAll("[data-hact]").forEach(b => b.addEventListener("click", () => {
      const a = b.dataset.hact;
      if (a === "toggle-muonium") { setMuoniumModInstalled(!state.muoniumModInstalled); renderStage(); }
      else if (a === "resume") { toast(API.resumeInterruptedJob()); publishIslandNotice("断点续做", "已恢复并行任务", "ok", 1900); syncGlobalBars(); renderStage(); }
      else if (a === "scan") toast(API.crafting().scanStationsAroundPlayer());
      else if (a === "world") toggleWorldMode(true);
      else if (a === "stop") { toast(API.stopAll()); publishIslandNotice("一键急停", "全部自动化与建造已停止", "err", 2200); syncGlobalBars(); renderStage(); }
      else if (a === "toggle-craft") {
        if (API.crafting().isRunningQueue()) toast(API.crafting().setPauseNewDispatches(!API.crafting().isPauseNewDispatches()));
        else { toast(API.crafting().startQueueAll()); publishIslandNotice("生产队列已启动", "并行执行全部合成任务", "ok", 1900); }
        syncGlobalBars(); renderStage();
      }
      else if (a === "structlib") { toast(API.projection().startStructureLibAutoBuildLookedBlock(64)); publishIslandNotice("StructureLib", "全息多方块自动建造已触发", "ok", 2000); }
      else if (a === "open-glass-tuner") openOverlay("settings");
    }));
  }

  // --- Route 2: AI Assistant (Full AiUiApi: Chat, Presets, 26-Tool JSON Debugger, Local HTTP Port/Token) ---
  function renderAi(wrap) {
    const ai = API.ai();
    const cfg = ai.getConfig();
    const msgs = ai.getMessages();
    const busy = ai.isBusy();
    const tools = ai.getAvailableTools();
    const selTool = tools.find(t => t.name === state.aiSelectedTool) || tools[0];

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">AI 指挥官 · AiUiApi</h1>
          <div class="mp-sub">状态：<b>${ai.getActivePhase()}</b> · API：${cfg.apiEnabled ? "启用" : "停用"} · 模型：${cfg.model} · 本地 HTTP：${cfg.localServerRunning ? cfg.localServerBaseUrl : "已停止"}</div>
        </div>
        <div style="display:flex;gap:7px;">
          <button class="mp-btn sm" id="ai-test-btn">⚡ 测试连接</button>
          <button class="mp-btn sm danger" id="ai-clear-btn">清空对话</button>
        </div>
      </div>

      <div class="ai-layout">
        <div class="mp-card ai-chat-pane">
          <div class="ai-log" id="ai-log">
            ${msgs.map(m => {
              if (m.role === "TOOL_CALL") {
                return `
                  <details class="ai-msg TOOL_CALL">
                    <summary>⚙ TOOL_CALL · <span class="mono">${esc(m.toolName)}</span> <span style="opacity:0.65;font-weight:400;">(${m.time})</span></summary>
                    <pre class="mono">args: ${esc(m.toolArgsJson)}\nresult: ${esc(m.toolResultJson)}</pre>
                  </details>
                `;
              }
              return `<div class="ai-msg ${m.role}">${esc(m.text)}</div>`;
            }).join("")}
          </div>

          <div style="display:flex;gap:5px;flex-wrap:wrap;">
            ${ai.getQuickPromptSuggestions().map(p => `<button class="mp-btn sm" data-qprompt="${esc(p)}">${esc(p)}</button>`).join("")}
          </div>

          <div style="display:flex;gap:8px;align-items:center;">
            <input class="mp-input" id="ai-input" placeholder="输入自然语言指令（支持多轮 Function Calling 调用 26 项模组工具）..." ${busy ? "disabled" : ""} />
            ${busy ? `<button class="mp-btn danger" id="ai-cancel-btn">取消</button>` : `<button class="mp-btn primary" id="ai-send-btn">发送 ›</button>`}
          </div>
        </div>

        <div class="mp-card" style="overflow-y:auto;max-height:600px;">
          <div class="mp-tabs" style="margin-bottom:4px;">
            <button class="mp-tab-pill ${state.aiSubTab === "config" ? "active" : ""}" data-aisub="config">厂商预设与参数</button>
            <button class="mp-tab-pill ${state.aiSubTab === "tools" ? "active" : ""}" data-aisub="tools">26 工具调试器</button>
            <button class="mp-tab-pill ${state.aiSubTab === "http" ? "active" : ""}" data-aisub="http">本地 HTTP 服务</button>
          </div>

          ${state.aiSubTab === "config" ? `
            <div class="mp-setting-row">
              <span style="font-size:12px;font-weight:650;">启用内置 LLM API (apiEnabled)</span>
              <button class="mp-switch ${cfg.apiEnabled ? "on" : ""}" id="cfg-en-sw"></button>
            </div>
            <div style="display:flex;flex-wrap:wrap;gap:5px;">
              ${ai.getProviderPresets().map(p => `<button class="mp-btn sm ${cfg.baseUrl === p.baseUrl ? "primary" : ""}" data-preset="${p.id}">${p.name}</button>`).join("")}
            </div>
            <label style="font-size:11.5px;color:var(--mp-muted);">Base URL
              <input class="mp-input mono" id="cfg-url" value="${esc(cfg.baseUrl)}" style="margin-top:4px;" />
            </label>
            <label style="font-size:11.5px;color:var(--mp-muted);">Model
              <input class="mp-input mono" id="cfg-model" value="${esc(cfg.model)}" style="margin-top:4px;" />
            </label>
            <label style="font-size:11.5px;color:var(--mp-muted);">API Key (${cfg.maskedApiKey || "未设置"})
              <input class="mp-input mono" id="cfg-key" type="password" value="${esc(cfg.apiKey)}" style="margin-top:4px;" />
            </label>
            <label style="font-size:11.5px;color:var(--mp-muted);">最大工具轮次 (maxToolRounds: ${cfg.maxToolRounds})
              <input type="range" id="cfg-rounds" min="1" max="12" value="${cfg.maxToolRounds}" style="width:100%;" />
            </label>
            <label style="font-size:11.5px;color:var(--mp-muted);">附加系统提示词 (systemPromptExtra)
              <input class="mp-input" id="cfg-extra" value="${esc(cfg.systemPromptExtra)}" style="margin-top:4px;" />
            </label>
            <button class="mp-btn primary" id="ai-save-cfg">保存至 config/gtnhrts.cfg</button>
          ` : state.aiSubTab === "tools" ? `
            <div style="font-size:11.5px;color:var(--mp-muted);">选中工具后可编辑 JSON 参数并同步执行（executeToolSync）：</div>
            <div class="mp-list" style="max-height:190px;overflow-y:auto;">
              ${tools.map(t => `
                <div class="mp-track-row ${t.name === selTool.name ? "selected" : ""}" style="min-height:36px;padding:4px 9px;" data-sel-tool="${t.name}">
                  <div class="mp-track-main">
                    <div class="mono" style="font-size:11.5px;font-weight:700;color:var(--mp-accent);">${t.name}</div>
                    <div style="font-size:10.5px;color:var(--mp-muted);">${t.desc}</div>
                  </div>
                </div>
              `).join("")}
            </div>
            <div style="font-size:11px;color:var(--mp-muted);margin-top:4px;">参数 JSON (${selTool.name})：</div>
            <textarea class="mp-input mono" id="ai-tool-args" style="height:56px;padding:7px 9px;resize:vertical;">${esc(state.aiToolArgs)}</textarea>
            <button class="mp-btn sm primary" id="ai-tool-exec">▶ 执行 ${selTool.name}</button>
            ${state.aiToolResult ? `<pre class="mono" style="margin:0;padding:8px;border-radius:8px;background:rgba(0,0,0,0.36);font-size:10.5px;max-height:140px;overflow:auto;color:#CBE4FF;">${esc(state.aiToolResult)}</pre>` : ""}
          ` : `
            <div class="mp-setting-row">
              <div>
                <div style="font-size:12.5px;font-weight:650;">启用本地 HTTP+JSON 服务</div>
                <div class="mp-sub mono">仅绑定 127.0.0.1:${cfg.localServerPort}/api/v1</div>
              </div>
              <button class="mp-switch ${cfg.localServerRunning ? "on" : ""}" id="ai-http-sw"></button>
            </div>
            <label style="font-size:11.5px;color:var(--mp-muted);">监听端口 (1024..65535)
              <input class="mp-input mono" id="http-port" type="number" value="${cfg.localServerPort}" style="margin-top:4px;" />
            </label>
            <label style="font-size:11.5px;color:var(--mp-muted);">可选 Bearer Token（留空不校验）
              <input class="mp-input mono" id="http-token" value="${esc(cfg.localServerToken)}" placeholder="例如 gtnh-secret-token" style="margin-top:4px;" />
            </label>
            <button class="mp-btn sm primary" id="http-apply-btn">应用并重启本地 HTTP 服务</button>
            <pre class="mono" style="margin:0;padding:9px;border-radius:10px;background:rgba(0,0,0,0.34);font-size:10.5px;line-height:1.6;color:#CBE4FF;overflow-x:auto;">GET  /api/v1/health
GET  /api/v1/tools
GET  /api/v1/status
POST /api/v1/tools/call
POST /api/v1/tool/&lt;toolName&gt;
POST /api/v1/chat</pre>
          `}
        </div>
      </div>
    `;

    const logEl = wrap.querySelector("#ai-log");
    if (logEl) logEl.scrollTop = logEl.scrollHeight;

    const doSend = text => {
      const res = ai.sendMessage(text, () => { if (state.route === "ai") renderStage(); syncGlobalBars(); });
      if (!res.ok) toast(res);
      else publishIslandNotice("AI 指挥官", "多轮工具调用思考中…", "info", 1800);
      renderStage();
    };
    const sendBtn = wrap.querySelector("#ai-send-btn"), inp = wrap.querySelector("#ai-input");
    if (sendBtn && inp) {
      sendBtn.addEventListener("click", () => doSend(inp.value));
      inp.addEventListener("keydown", e => { if (e.key === "Enter") doSend(inp.value); });
    }
    const cancelBtn = wrap.querySelector("#ai-cancel-btn");
    if (cancelBtn) cancelBtn.addEventListener("click", () => { toast(ai.cancelCurrentRequest()); renderStage(); });
    wrap.querySelectorAll("[data-qprompt]").forEach(b => b.addEventListener("click", () => doSend(b.dataset.qprompt)));
    wrap.querySelector("#ai-clear-btn").addEventListener("click", () => { toast(ai.clearConversation()); renderStage(); });
    wrap.querySelector("#ai-test-btn").addEventListener("click", () => { toast("正在异步测试 LLM 接口延迟..."); ai.testConnectionAsync(r => toast(r)); });
    wrap.querySelectorAll("[data-aisub]").forEach(b => b.addEventListener("click", () => { state.aiSubTab = b.dataset.aisub; renderStage(); }));
    wrap.querySelectorAll("[data-preset]").forEach(b => b.addEventListener("click", () => { toast(ai.applyProviderPreset(b.dataset.preset)); renderStage(); }));
    const enSw = wrap.querySelector("#cfg-en-sw");
    if (enSw) enSw.addEventListener("click", () => { toast(ai.updateLlmConfig(!cfg.apiEnabled, cfg.baseUrl, cfg.apiKey, cfg.model, cfg.maxToolRounds, cfg.systemPromptExtra)); renderStage(); });
    const saveCfg = wrap.querySelector("#ai-save-cfg");
    if (saveCfg) saveCfg.addEventListener("click", () => {
      toast(ai.updateLlmConfig(cfg.apiEnabled, wrap.querySelector("#cfg-url").value, wrap.querySelector("#cfg-key").value, wrap.querySelector("#cfg-model").value, parseInt(wrap.querySelector("#cfg-rounds").value, 10), wrap.querySelector("#cfg-extra").value));
      renderStage();
    });
    wrap.querySelectorAll("[data-sel-tool]").forEach(row => row.addEventListener("click", () => {
      state.aiSelectedTool = row.dataset.selTool;
      const t = tools.find(x => x.name === state.aiSelectedTool);
      state.aiToolArgs = t ? t.schema : "{}";
      renderStage();
    }));
    const execBtn = wrap.querySelector("#ai-tool-exec");
    if (execBtn) execBtn.addEventListener("click", () => {
      state.aiToolArgs = wrap.querySelector("#ai-tool-args").value;
      let parsed = {};
      try { parsed = JSON.parse(state.aiToolArgs || "{}"); } catch (_) {}
      state.aiToolResult = ai.executeToolSync(selTool.name, parsed);
      ai.appendSystemNotice(`[工具直调] ${selTool.name} 执行完成`);
      toast(`已执行工具：${selTool.name}`);
      renderStage();
    });
    const httpSw = wrap.querySelector("#ai-http-sw");
    if (httpSw) httpSw.addEventListener("click", () => { toast(ai.setLocalServerConfig(!cfg.localServerRunning, cfg.localServerPort, cfg.localServerToken)); renderStage(); });
    const httpApply = wrap.querySelector("#http-apply-btn");
    if (httpApply) httpApply.addEventListener("click", () => {
      const p = Math.max(1024, Math.min(65535, parseInt(wrap.querySelector("#http-port").value, 10) || 25575));
      const tk = wrap.querySelector("#http-token").value;
      toast(ai.setLocalServerConfig(true, p, tk));
      renderStage();
    });
  }

  // --- Route 3: Full Crafting, Stock, Queue, Exact Resolve, Recipe Tree & Pinned ---
  function renderCrafting(wrap) {
    const cr = API.crafting();
    const queue = cr.getQueueEntries();
    const items = cr.searchItems(state.searchQuery, 20);
    const pinned = cr.getPinnedRecipes();

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">合成、库存与队列 · CraftingUiApi</h1>
          <div class="mp-sub">AE2 无线终端：<b>${cr.hasLinkedAe2WirelessTerminal() ? "已绑定" : "未绑定"}</b> · 缓存存储：${cr.getCachedStorageCount()} 容器 · 暂停新派发：${cr.isPauseNewDispatches() ? "是" : "否"}</div>
        </div>
        <div style="display:flex;gap:6px;flex-wrap:wrap;">
          <button class="mp-btn sm" data-ca="index">⟳ 索引仓储+AE2</button>
          <button class="mp-btn sm" data-ca="clrcache">清缓存</button>
          <button class="mp-btn sm" data-ca="replan">重扫重规划</button>
          <button class="mp-btn sm" data-ca="deposit">📦 一键存仓</button>
          <button class="mp-btn sm ${cr.isPauseNewDispatches() ? "danger" : ""}" data-ca="pause-disp">${cr.isPauseNewDispatches() ? "已暂停新派发" : "暂停新派发"}</button>
          <button class="mp-btn sm primary" data-ca="start-all">▶ 执行全部</button>
          <button class="mp-btn sm danger" data-ca="clear-q">清空队列</button>
        </div>
      </div>

      <div class="mp-tabs">
        <button class="mp-tab-pill ${state.craftSubTab === "queue" ? "active" : ""}" data-csub="queue">生产队列 (${queue.length})</button>
        <button class="mp-tab-pill ${state.craftSubTab === "tree" ? "active" : ""}" data-csub="tree">多阶段合成树 (planCraft)</button>
        <button class="mp-tab-pill ${state.craftSubTab === "search" ? "active" : ""}" data-csub="search">物品搜索、精确解析与存取 (${items.length})</button>
        <button class="mp-tab-pill ${state.craftSubTab === "pinned" ? "active" : ""}" data-csub="pinned">NEI 钉选配方 (${pinned.length})</button>
      </div>

      ${state.craftSubTab === "queue" ? `
        <div class="mp-list">
          ${queue.length ? queue.map((q, idx) => `
            <div class="mp-track-row ${idx === cr.getSelectedQueueIndex() ? "selected" : ""}" data-qsel="${idx}">
              <span class="mono" style="width:22px;font-size:11.5px;color:var(--mp-muted);">${String(idx + 1).padStart(2, "0")}</span>
              <div class="mp-cover-sq" style="background:linear-gradient(145deg,${q.color},rgba(12,18,32,0.86));">${q.abbr}</div>
              <div class="mp-track-main">
                <div style="display:flex;align-items:center;gap:7px;">
                  <span class="mp-track-title">${q.name}</span>
                  ${tierBadge(q.tier)}
                </div>
                <div class="mp-track-sub">${q.summary} · 阶段 ${q.stagesDone}/${q.stagesTotal}</div>
              </div>
              <span class="mp-chip ${q.status === "running" ? "accent" : q.status === "ready" ? "ok" : "err"}">${q.status === "running" ? `${q.progress}%` : q.status === "ready" ? "就绪" : q.eta}</span>
              <div style="display:flex;align-items:center;gap:4px;">
                <button class="mp-btn sm primary" data-qrun="${idx}" title="单独启动此队列项">▶</button>
                <button class="mp-btn sm" data-qadj="${idx}:-1">−</button>
                <span class="mono" style="min-width:34px;text-align:center;font-weight:700;">×${q.count}</span>
                <button class="mp-btn sm" data-qadj="${idx}:1">+</button>
                <button class="mp-icon-btn" style="width:26px;height:26px;" data-qdel="${idx}" title="移除">✕</button>
              </div>
            </div>
          `).join("") : `<div class="mp-card"><div class="mp-sub">队列为空。可前往「物品搜索」或「蓝图库」添加合成目标。</div></div>`}
        </div>
      ` : state.craftSubTab === "tree" ? `
        <div id="craft-tree-host"></div>
        <div class="mp-card" style="margin-top:12px;flex-direction:row;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px;">
          <div class="mp-sub">点击拓扑图中任意节点可查看详情，或直接针对缺料节点一键补单 / 钉选机器配方：</div>
          <div style="display:flex;gap:6px;">
            <button class="mp-btn sm primary" id="tree-order-miss">+ 补造缺失：环氧树脂基板 ×4</button>
            <button class="mp-btn sm" id="tree-pin-sel">📌 钉选 HV 化学反应釜 #1</button>
          </div>
        </div>
      ` : state.craftSubTab === "search" ? `
        <div class="mp-card" style="margin-bottom:12px;flex-direction:row;align-items:center;gap:8px;flex-wrap:wrap;">
          <span style="font-size:12px;font-weight:650;">精确 ID 解析 (resolveExactItem)：</span>
          <input class="mp-input mono" id="exact-id-in" value="${esc(state.craftExactInput)}" style="flex:1;min-width:220px;" placeholder="registryId@meta 或 fluid:name" />
          <button class="mp-btn sm primary" id="exact-resolve-btn">解析并查库存</button>
        </div>
        <div class="mp-list">
          ${items.map(it => `
            <div class="mp-track-row">
              <div class="mp-cover-sq" style="background:linear-gradient(145deg,${it.color},rgba(12,18,32,0.86));">${it.abbr}</div>
              <div class="mp-track-main">
                <div style="display:flex;align-items:center;gap:7px;">
                  <span class="mp-track-title">${it.name}</span>
                  ${tierBadge(it.tier)}
                </div>
                <div class="mp-track-sub mono">${it.key}</div>
              </div>
              <span class="mp-chip ${it.fluid ? "accent" : "ok"} mono">${it.fluid ? `${(it.stock / 1000).toFixed(1)}B` : `库存 ${it.stock}`}</span>
              <button class="mp-btn sm" data-fetch="${esc(it.name)}">取料</button>
              <button class="mp-btn sm" data-put="${esc(it.name)}">放准星箱</button>
              <button class="mp-btn sm" data-pinitem="${esc(it.name)}">📌 钉选</button>
              <button class="mp-btn sm primary" data-addq="${esc(it.key)}">+ 加队列</button>
            </div>
          `).join("")}
        </div>
      ` : `
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px;">
          <span class="mp-sub">钉选后多阶段规划将固定优先使用指定机器/电路配方</span>
          <button class="mp-btn sm danger" data-ca="clear-pin">清空全部钉选</button>
        </div>
        <div class="mp-list">
          ${pinned.length ? pinned.map(p => `
            <div class="mp-track-row">
              <span class="mp-chip accent">📌 已钉选</span>
              <div class="mp-track-main">
                <div class="mp-track-title">${p.item}</div>
                <div class="mp-track-sub">${p.machine}</div>
              </div>
            </div>
          `).join("") : `<div class="mp-card"><div class="mp-sub">暂无钉选配方。可在「物品搜索」点击「📌 钉选」添加。</div></div>`}
        </div>
      `}
    `;

    if (state.craftSubTab === "tree") {
      window.GTNH_UI.NodeGraph.create(wrap.querySelector("#craft-tree-host"), node => {
        toast(`节点：${node.title} · ${node.machine} (${node.sub})`);
      });
      const om = wrap.querySelector("#tree-order-miss"), psBtn = wrap.querySelector("#tree-pin-sel");
      if (om) om.addEventListener("click", () => { toast(cr.addToQueue("gregtech:gt.metaitem.01@32702", 4)); syncGlobalBars(); });
      if (psBtn) psBtn.addEventListener("click", () => toast(cr.pinRecipe("环氧树脂基板", "HV 化学反应釜 #1 · 电路 #1")));
    }

    wrap.querySelectorAll("[data-csub]").forEach(b => b.addEventListener("click", () => { state.craftSubTab = b.dataset.csub; renderStage(); }));
    wrap.querySelectorAll("[data-qsel]").forEach(r => r.addEventListener("click", () => { cr.setSelectedQueueIndex(parseInt(r.dataset.qsel, 10)); syncGlobalBars(); renderStage(); }));
    wrap.querySelectorAll("[data-qrun]").forEach(b => b.addEventListener("click", e => {
      e.stopPropagation();
      const idx = parseInt(b.dataset.qrun, 10);
      toast(cr.startQueueEntry(idx));
      publishIslandNotice("单任务启动", cr.getActiveJob() ? cr.getActiveJob().name : "队列执行中", "ok", 1800);
      syncGlobalBars(); renderStage();
    }));
    wrap.querySelectorAll("[data-qadj]").forEach(b => b.addEventListener("click", e => { e.stopPropagation(); const [i, d] = b.dataset.qadj.split(":").map(Number); toast(cr.adjustQueueCount(i, d)); syncGlobalBars(); renderStage(); }));
    wrap.querySelectorAll("[data-qdel]").forEach(b => b.addEventListener("click", e => { e.stopPropagation(); toast(cr.removeQueueEntry(parseInt(b.dataset.qdel, 10))); syncGlobalBars(); renderStage(); }));
    wrap.querySelectorAll("[data-addq]").forEach(b => b.addEventListener("click", () => { toast(cr.addToQueue(b.dataset.addq, 1)); syncGlobalBars(); }));
    wrap.querySelectorAll("[data-fetch]").forEach(b => b.addEventListener("click", () => toast(cr.fetchFromStorage(b.dataset.fetch, 16))));
    wrap.querySelectorAll("[data-put]").forEach(b => b.addEventListener("click", () => toast(cr.putItemIntoContainer(API.world().getLookedBlockPos(), b.dataset.put, 16))));
    wrap.querySelectorAll("[data-pinitem]").forEach(b => b.addEventListener("click", () => toast(cr.pinRecipe(b.dataset.pinitem, "优先 HV 自动化工作站"))));
    const exBtn = wrap.querySelector("#exact-resolve-btn");
    if (exBtn) exBtn.addEventListener("click", () => { state.craftExactInput = wrap.querySelector("#exact-id-in").value; toast(cr.resolveExactItem(state.craftExactInput)); });
    wrap.querySelectorAll("[data-ca]").forEach(b => b.addEventListener("click", () => {
      const a = b.dataset.ca;
      if (a === "index") { toast(cr.startStorageIndex(true)); renderStage(); }
      else if (a === "clrcache") { toast(cr.clearStorageCache(true)); renderStage(); }
      else if (a === "replan") toast(cr.scanAndReplanQueue());
      else if (a === "deposit") toast(cr.depositSurplusToChest(6));
      else if (a === "pause-disp") { toast(cr.setPauseNewDispatches(!cr.isPauseNewDispatches())); renderStage(); }
      else if (a === "start-all") { toast(cr.startQueueAll()); publishIslandNotice("队列启动", "正在并行执行全部合成", "ok", 1800); syncGlobalBars(); renderStage(); }
      else if (a === "clear-q") { toast(cr.clearQueue()); syncGlobalBars(); renderStage(); }
      else if (a === "clear-pin") { toast(cr.clearPinnedRecipes()); renderStage(); }
    }));
  }

  // --- Route 4: Blueprint Library & GTNH Planner (BlueprintPanel + RtsPlannerLinePanel!) ---
  function renderBlueprints(wrap) {
    const bpApi = API.blueprints();
    const plApi = API.planner();
    const allBps = bpApi.getAll().filter(b => !state.bpSearch || b.name.toLowerCase().includes(state.bpSearch.toLowerCase()) || b.category.includes(state.bpSearch));
    const selBp = allBps.find(b => b.id === state.bpSelectedId) || allBps[0];
    const plLines = plApi.getAllLines();

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">蓝图库与 GTNH Planner · BlueprintPanel &amp; Planner</h1>
          <div class="mp-sub">对应 UnifiedCommandDock 的 BLUEPRINTS 与 PLANNER 模块：选区采集、材料清点补单、一键投射与产线导入</div>
        </div>
        <div style="display:flex;gap:7px;">
          <button class="mp-btn sm primary" id="bp-capture-3d-btn">⬚ 在 3D 中收集蓝图</button>
          <button class="mp-btn sm" id="bp-capture-btn">+ 快捷收集当前选区</button>
          <button class="mp-btn sm" id="pl-import-btn">⬇ 导入 GTNH Planner 产线</button>
        </div>
      </div>

      <div class="mp-tabs">
        <button class="mp-tab-pill ${state.bpSubTab === "library" ? "active" : ""}" data-bpsub="library">蓝图库与材料清点 (${bpApi.getAll().length})</button>
        <button class="mp-tab-pill ${state.bpSubTab === "planner" ? "active" : ""}" data-bpsub="planner">GTNH Planner 产线链 (${plLines.length})</button>
      </div>

      ${state.bpSubTab === "library" ? `
        <div class="mp-hero-grid">
          <div class="mp-card">
            <div style="display:flex;gap:7px;">
              <input class="mp-input" id="bp-search-in" value="${esc(state.bpSearch)}" placeholder="按名称或分类过滤蓝图..." />
            </div>
            <div class="mp-list" style="max-height:390px;overflow-y:auto;">
              ${allBps.map(b => `
                <div class="mp-track-row ${selBp && selBp.id === b.id ? "selected" : ""}" data-bpsel="${b.id}">
                  <div class="mp-cover-sq" style="background:linear-gradient(145deg,${b.color},rgba(12,18,32,0.85));">蓝</div>
                  <div class="mp-track-main">
                    <div style="display:flex;align-items:center;gap:6px;">
                      <span class="mp-track-title">${b.name}</span>
                      ${tierBadge(b.tier)}
                    </div>
                    <div class="mp-track-sub mono">${b.category} · 尺寸 ${b.size} · ${b.blocks} 格 · 旋转 ${b.rotation}°</div>
                  </div>
                  <button class="mp-icon-btn" style="width:26px;height:26px;" data-bpdel="${b.id}" title="删除蓝图">✕</button>
                </div>
              `).join("")}
            </div>
          </div>

          ${selBp ? `
            <div class="mp-card">
              <div style="display:flex;justify-content:space-between;align-items:center;">
                <div>
                  <div class="mp-h2">${selBp.name}</div>
                  <div class="mp-sub mono">尺寸 ${selBp.size} · ${selBp.blocks} 方块 · 旋转 ${selBp.rotation}° · 镜像 ${selBp.mirrored ? "开" : "关"}</div>
                </div>
                ${tierBadge(selBp.tier)}
              </div>
              <div style="display:flex;gap:6px;flex-wrap:wrap;">
                <button class="mp-btn sm" id="bp-rot">↻ 旋转 90°</button>
                <button class="mp-btn sm" id="bp-mir">⇄ 镜像翻转</button>
                <button class="mp-btn sm primary" id="bp-place">◫ 一键投射至 3D 建造</button>
                <button class="mp-btn sm" id="bp-order">🛒 缺料一键加合成队列</button>
              </div>
              <div style="font-size:11.5px;color:var(--mp-muted);margin-top:4px;">材料清点清单 (BlueprintMaterialInspector)：</div>
              <div class="mp-list">
                ${selBp.materials.map(m => {
                  const okStock = m.stock >= m.need;
                  return `
                    <div class="mp-track-row" style="min-height:40px;padding:5px 10px;">
                      <div class="mp-track-main">
                        <div style="font-size:12px;font-weight:600;">${m.name}</div>
                        <div class="mono" style="font-size:10px;color:var(--mp-muted);">${m.key}</div>
                      </div>
                      <span class="mp-chip ${okStock ? "ok" : "err"} mono">${m.stock} / ${m.need}${okStock ? " ✓" : ` (缺 ${m.need - m.stock})`}</span>
                    </div>
                  `;
                }).join("")}
              </div>
            </div>
          ` : `<div class="mp-card"><div class="mp-sub">暂无匹配蓝图</div></div>`}
        </div>
      ` : `
        <div class="mp-list" style="gap:12px;">
          ${plLines.map(l => `
            <div class="mp-card">
              <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;">
                <div>
                  <div style="display:flex;align-items:center;gap:7px;">
                    <span class="mp-h2">${l.name}</span>
                    ${tierBadge(l.tier)}
                    <span class="mp-chip accent mono">${l.euPerTick} EU/t</span>
                  </div>
                  <div class="mp-sub">目标产出：${l.targetOutput}</div>
                </div>
                <div style="display:flex;gap:6px;">
                  <button class="mp-btn sm" data-plqueue="${l.id}">+ 缺失机器加入队列</button>
                  <button class="mp-btn sm primary" data-plproj="${l.id}">◫ 一键投射产线机器</button>
                </div>
              </div>
              <div class="mp-list">
                ${l.steps.map(s => `
                  <div class="mp-track-row" style="min-height:40px;padding:5px 10px;">
                    <div class="mp-track-main">
                      <div style="font-size:12px;font-weight:650;">${s.machine}</div>
                      <div style="font-size:11px;color:var(--mp-muted);">${s.recipe}</div>
                    </div>
                    <span class="mp-chip ${s.owned >= s.need ? "ok" : "warn"} mono">已有 ${s.owned} / 需 ${s.need}</span>
                  </div>
                `).join("")}
              </div>
            </div>
          `).join("")}
        </div>
      `}
    `;

    wrap.querySelectorAll("[data-bpsub]").forEach(b => b.addEventListener("click", () => { state.bpSubTab = b.dataset.bpsub; renderStage(); }));
    wrap.querySelector("#bp-capture-3d-btn").addEventListener("click", () => {
      state.b3dTool = "blueprint";
      state.b3dBpCapture = true;
      toggleWorldMode(true);
      seedDemoCuboid(true);
      toast("已进入 3D 蓝图收集：直接拖动长方体六面轴柄，或在世界左键点选 A→B 重新框选");
    });
    wrap.querySelector("#bp-capture-btn").addEventListener("click", () => {
      toast(bpApi.captureNew(`基地蓝图 #${bpApi.getAll().length + 1}`, "选区收集", "8×5×8", 320));
      syncGlobalBars(); renderStage();
    });
    wrap.querySelector("#pl-import-btn").addEventListener("click", () => { toast(plApi.importSampleLine()); state.bpSubTab = "planner"; renderStage(); });
    const sIn = wrap.querySelector("#bp-search-in");
    if (sIn) sIn.addEventListener("input", e => { state.bpSearch = e.target.value; renderStage(); });
    wrap.querySelectorAll("[data-bpsel]").forEach(r => r.addEventListener("click", () => { state.bpSelectedId = r.dataset.bpsel; renderStage(); }));
    wrap.querySelectorAll("[data-bpdel]").forEach(b => b.addEventListener("click", e => { e.stopPropagation(); toast(bpApi.remove(b.dataset.bpdel)); syncGlobalBars(); renderStage(); }));
    if (selBp) {
      const rBtn = wrap.querySelector("#bp-rot"), mBtn = wrap.querySelector("#bp-mir"), pBtn = wrap.querySelector("#bp-place"), oBtn = wrap.querySelector("#bp-order");
      if (rBtn) rBtn.addEventListener("click", () => { toast(bpApi.rotate(selBp.id)); renderStage(); });
      if (mBtn) mBtn.addEventListener("click", () => { toast(bpApi.toggleMirror(selBp.id)); renderStage(); });
      if (pBtn) pBtn.addEventListener("click", () => { toast(bpApi.placeAsProjections(selBp.id)); publishIslandNotice("蓝图已投射", selBp.name, "ok", 2000); syncGlobalBars(); });
      if (oBtn) oBtn.addEventListener("click", () => { toast(bpApi.orderMissingMaterials(selBp.id)); syncGlobalBars(); });
    }
    wrap.querySelectorAll("[data-plproj]").forEach(b => b.addEventListener("click", () => { toast(plApi.projectMachines(b.dataset.plproj)); publishIslandNotice("Planner 投射", "产线机器幽灵投影已生成", "ok", 2000); }));
    wrap.querySelectorAll("[data-plqueue]").forEach(b => b.addEventListener("click", () => { toast(plApi.queueMissingMachines(b.dataset.plqueue)); syncGlobalBars(); }));
  }

  // --- Route 5: Full Storage & Stations (3D Region Forms + Single-Coord Diagnostic + StationType Filter) ---
  function renderStorage(wrap) {
    const st = API.storage();
    const cfg = st.getConfig();
    const allStations = API.crafting().getStationsSortedByDistance();
    const stations = state.stationTypeFilter === "ALL" ? allStations : allStations.filter(s => s.type === state.stationTypeFilter);
    const looked = API.world().getLookedBlockPos();
    const diag = st.diagnoseCoord(state.diagCoord);

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">站点与箱子读取名单 · StorageUiApi</h1>
          <div class="mp-sub">模式：<b>${cfg.filterMode}</b> · 半径 ${cfg.horizontalRadius}m · 限高 ${cfg.verticalRadius === 0 ? "球形不限" : `±${cfg.verticalRadius}格`} · 可读箱子 ${cfg.readableChestCount} 个</div>
        </div>
        <div style="display:flex;gap:7px;flex-wrap:wrap;">
          <button class="mp-btn sm primary" data-stact="wl-look">+ 准星箱子加白</button>
          <button class="mp-btn sm danger" data-stact="bl-look">✕ 准星箱子加黑</button>
          <button class="mp-btn sm" data-stact="scan">⟳ 重扫工作站</button>
        </div>
      </div>

      <div class="mp-tabs">
        <button class="mp-tab-pill ${state.storageSubTab === "filter" ? "active" : ""}" data-ssub="filter">读取范围与策略</button>
        <button class="mp-tab-pill ${state.storageSubTab === "stations" ? "active" : ""}" data-ssub="stations">基地站点 (${allStations.length})</button>
        <button class="mp-tab-pill ${state.storageSubTab === "lists" ? "active" : ""}" data-ssub="lists">白/黑/被动保护名单与 3D 区域</button>
        <button class="mp-tab-pill ${state.storageSubTab === "diag" ? "active" : ""}" data-ssub="diag">单坐标权限诊断</button>
      </div>

      ${state.storageSubTab === "filter" ? `
        <div class="mp-hero-grid">
          <div class="mp-card">
            <div class="mp-h2">过滤模式 (StorageFilterMode)</div>
            <div style="display:flex;gap:7px;">
              ${[["BLACKLIST","黑名单模式"],["WHITELIST","白名单模式"],["HYBRID","混合模式 (推荐)"]].map(([m, lbl]) => `
                <button class="mp-btn sm ${cfg.filterMode === m ? "primary" : ""}" style="flex:1;" data-fmode="${m}">${lbl}</button>
              `).join("")}
            </div>
            <label style="font-size:12px;display:flex;flex-direction:column;gap:5px;margin-top:6px;">
              <div style="display:flex;justify-content:space-between;"><span>水平/球形半径 (4..256)</span><span class="mono">${cfg.horizontalRadius} m</span></div>
              <input type="range" id="st-hr" min="4" max="256" value="${cfg.horizontalRadius}" />
            </label>
            <label style="font-size:12px;display:flex;flex-direction:column;gap:5px;">
              <div style="display:flex;justify-content:space-between;"><span>垂直限高 (0=球形, 1..128=圆柱)</span><span class="mono">${cfg.verticalRadius === 0 ? "0 (球形)" : `±${cfg.verticalRadius} 格`}</span></div>
              <input type="range" id="st-vr" min="0" max="128" value="${cfg.verticalRadius}" />
            </label>
          </div>

          <div class="mp-card">
            <div class="mp-h2">边界策略开关（自动持久化）</div>
            <div class="mp-setting-row">
              <div><div style="font-size:12.5px;font-weight:600;">白名单受半径限制 (whitelistRespectsRange)</div><div class="mp-sub">关闭后远距离白名单箱子也可跨区读取</div></div>
              <button class="mp-switch ${cfg.whitelistRespectsRange ? "on" : ""}" data-stsw="wlRange"></button>
            </div>
            <div class="mp-setting-row">
              <div><div style="font-size:12.5px;font-weight:600;">混合模式包含范围内非黑名单 (hybridIncludeInRange)</div><div class="mp-sub">${cfg.hybridIncludeInRange ? "范围内非黑名单 + 范围外白名单" : "白名单大区 + 黑名单抠洞"}</div></div>
              <button class="mp-switch ${cfg.hybridIncludeInRange ? "on" : ""}" data-stsw="hybInc"></button>
            </div>
            <div class="mp-setting-row">
              <div><div style="font-size:12.5px;font-weight:600;">白名单模式允许 AE2 无线终端</div><div class="mp-sub">allowAe2InWhitelistMode</div></div>
              <button class="mp-switch ${cfg.allowAe2InWhitelistMode ? "on" : ""}" data-stsw="ae2Wl"></button>
            </div>
            <div class="mp-sub mono">当前准星方块：${looked.name} @(${looked.x}, ${looked.y}, ${looked.z})</div>
          </div>
        </div>
      ` : state.storageSubTab === "stations" ? `
        <div style="display:flex;gap:6px;margin-bottom:10px;flex-wrap:wrap;">
          ${[["ALL","全部站点"],["GT_MACHINE","格雷机器"],["MULTIBLOCK","多方块"],["STORAGE","存储/AE2"]].map(([t, l]) => `<button class="mp-btn sm ${state.stationTypeFilter === t ? "primary" : ""}" data-sttype="${t}">${l}</button>`).join("")}
        </div>
        <div class="mp-list">
          ${stations.map(s => `
            <div class="mp-track-row">
              ${tierBadge(s.tier)}
              <div class="mp-track-main">
                <div style="display:flex;align-items:center;gap:6px;">
                  <span class="mp-track-title">${s.name}</span>
                  ${s.cleanroom ? `<span class="mp-chip accent">超净间</span>` : ""}
                  ${s.blacklisted ? `<span class="mp-chip err">黑名单</span>` : s.whitelisted ? `<span class="mp-chip ok">白名单</span>` : ""}
                </div>
                <div class="mp-track-sub mono">${s.state} · ${s.dist.toFixed(1)}m · @(${s.pos.x},${s.pos.y},${s.pos.z})</div>
              </div>
              <button class="mp-btn sm" data-walk="${s.pos.x},${s.pos.y},${s.pos.z}">寻路</button>
              <button class="mp-btn sm" data-clean="${s.pos.x},${s.pos.y},${s.pos.z}">清机</button>
            </div>
          `).join("")}
        </div>
      ` : state.storageSubTab === "lists" ? `
        <div class="mp-card" style="margin-bottom:12px;flex-direction:row;align-items:center;gap:8px;flex-wrap:wrap;">
          <span style="font-size:12px;font-weight:650;">新增 3D 区域 (长方体角点 A → B)：</span>
          <select class="mp-input" id="reg-kind" style="width:132px;">
            <option value="whitelist">白名单大区</option>
            <option value="blacklist">黑名单屏蔽区</option>
            <option value="passive">被动产线保护区</option>
          </select>
          <input class="mp-input" id="reg-label" placeholder="区域备注名（如 化工被动区）" style="width:168px;" />
          <input class="mp-input mono" id="reg-c1" value="130,63,-36" style="width:108px;" title="长方体角点 A (x1,y1,z1)" />
          <span style="color:var(--mp-muted);">→</span>
          <input class="mp-input mono" id="reg-c2" value="148,70,-18" style="width:108px;" title="长方体角点 B (x2,y2,z2)" />
          <button class="mp-btn sm primary" id="reg-add-btn">+ 保存区域</button>
          <button class="mp-btn sm" id="reg-3d-btn">⬚ 去 3D 框选区域</button>
        </div>
        <div style="display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px;">
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;"><div class="mp-h2" style="color:#34D399;">白名单 (${cfg.whitelistBlocks.length}格/${cfg.whitelistRegions.length}区)</div><button class="mp-btn sm" data-clrlist="whitelist">清空</button></div>
            ${cfg.whitelistBlocks.map((b, i) => `<div class="mp-track-row" style="min-height:36px;padding:4px 8px;"><div class="mp-track-main"><div style="font-size:11.5px;">${b.label}</div><div class="mono" style="font-size:10px;color:var(--mp-muted);">(${b.pos.x},${b.pos.y},${b.pos.z})</div></div><button class="mp-icon-btn" style="width:22px;height:22px;font-size:10px;" data-rmlist="whitelistBlocks:${i}">✕</button></div>`).join("")}
            ${cfg.whitelistRegions.map(r => `<div class="mp-chip ok">${r.label}</div>`).join("")}
          </div>
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;"><div class="mp-h2" style="color:#FB7185;">存储黑名单 (${cfg.blacklistBlocks.length}格/${cfg.blacklistRegions.length}区)</div><button class="mp-btn sm" data-clrlist="blacklist">清空</button></div>
            ${cfg.blacklistBlocks.map((b, i) => `<div class="mp-track-row" style="min-height:36px;padding:4px 8px;"><div class="mp-track-main"><div style="font-size:11.5px;">${b.label}</div><div class="mono" style="font-size:10px;color:var(--mp-muted);">(${b.pos.x},${b.pos.y},${b.pos.z})</div></div><button class="mp-icon-btn" style="width:22px;height:22px;font-size:10px;" data-rmlist="blacklistBlocks:${i}">✕</button></div>`).join("")}
            ${cfg.blacklistRegions.map(r => `<div class="mp-chip err">${r.label}</div>`).join("")}
          </div>
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;"><div class="mp-h2" style="color:#FFB020;">被动产线保护 (${cfg.passiveBlockedBlocks.length}格/${cfg.passiveBlockedRegions.length}区)</div><button class="mp-btn sm" data-clrlist="passive">清空</button></div>
            ${cfg.passiveBlockedBlocks.map((b, i) => `<div class="mp-track-row" style="min-height:36px;padding:4px 8px;"><div class="mp-track-main"><div style="font-size:11.5px;">${b.label}</div><div class="mono" style="font-size:10px;color:var(--mp-muted);">(${b.pos.x},${b.pos.y},${b.pos.z})</div></div><button class="mp-icon-btn" style="width:22px;height:22px;font-size:10px;" data-rmlist="passiveBlockedBlocks:${i}">✕</button></div>`).join("")}
            ${cfg.passiveBlockedRegions.map(r => `<div class="mp-chip warn">${r.label}</div>`).join("")}
          </div>
        </div>
      ` : `
        <div class="mp-card" style="max-width:580px;">
          <div class="mp-h2">单坐标读写权限诊断 (isStorageReadable / isInWhitelist / isInBlacklist)</div>
          <div style="display:flex;gap:8px;align-items:center;">
            <input class="mp-input mono" id="diag-x" type="number" value="${state.diagCoord.x}" style="width:90px;" />
            <input class="mp-input mono" id="diag-y" type="number" value="${state.diagCoord.y}" style="width:80px;" />
            <input class="mp-input mono" id="diag-z" type="number" value="${state.diagCoord.z}" style="width:90px;" />
            <button class="mp-btn sm primary" id="diag-run">诊断坐标</button>
          </div>
          <div class="mp-setting-row">
            <span>综合判定：<b>${diag.readable ? "✓ 允许读取/提取" : "✕ 禁止读取"}</b> · 距离 ${diag.dist}m (${diag.inRange ? "半径内" : "超半径"})</span>
            <div style="display:flex;gap:5px;">
              ${diag.inWl ? `<span class="mp-chip ok">白名单</span>` : ""}
              ${diag.inBl ? `<span class="mp-chip err">黑名单</span>` : ""}
              ${diag.inPas ? `<span class="mp-chip warn">被动保护</span>` : ""}
            </div>
          </div>
        </div>
      `}
    `;

    wrap.querySelectorAll("[data-ssub]").forEach(b => b.addEventListener("click", () => { state.storageSubTab = b.dataset.ssub; renderStage(); }));
    wrap.querySelectorAll("[data-fmode]").forEach(b => b.addEventListener("click", () => { toast(st.setFilterMode(b.dataset.fmode)); renderStage(); }));
    wrap.querySelectorAll("[data-sttype]").forEach(b => b.addEventListener("click", () => { state.stationTypeFilter = b.dataset.sttype; renderStage(); }));
    const hr = wrap.querySelector("#st-hr"), vr = wrap.querySelector("#st-vr");
    if (hr) hr.addEventListener("change", () => { toast(st.setHorizontalRadius(Number(hr.value))); renderStage(); });
    if (vr) vr.addEventListener("change", () => { toast(st.setVerticalRadius(Number(vr.value))); renderStage(); });
    wrap.querySelectorAll("[data-stsw]").forEach(sw => sw.addEventListener("click", () => {
      const k = sw.dataset.stsw;
      if (k === "wlRange") toast(st.setWhitelistRespectsRange(!cfg.whitelistRespectsRange));
      else if (k === "hybInc") toast(st.setHybridIncludeInRange(!cfg.hybridIncludeInRange));
      else if (k === "ae2Wl") toast(st.setAllowAe2InWhitelistMode(!cfg.allowAe2InWhitelistMode));
      renderStage();
    }));
    wrap.querySelectorAll("[data-stact]").forEach(b => b.addEventListener("click", () => {
      const a = b.dataset.stact;
      if (a === "wl-look") { toast(st.toggleLookedBlockWhitelist()); renderStage(); }
      else if (a === "bl-look") { toast(st.toggleLookedBlockBlacklist()); renderStage(); }
      else toast(API.crafting().scanStationsAroundPlayer());
    }));
    wrap.querySelectorAll("[data-walk]").forEach(b => b.addEventListener("click", () => { const [x, y, z] = b.dataset.walk.split(",").map(Number); toast(API.crafting().walkToStation({ x, y, z })); }));
    wrap.querySelectorAll("[data-clean]").forEach(b => b.addEventListener("click", () => { const [x, y, z] = b.dataset.clean.split(",").map(Number); toast(API.crafting().cleanupMachine({ x, y, z })); }));
    wrap.querySelectorAll("[data-rmlist]").forEach(b => b.addEventListener("click", () => { const [w, i] = b.dataset.rmlist.split(":"); toast(st.removeListBlock(w, Number(i))); renderStage(); }));
    wrap.querySelectorAll("[data-clrlist]").forEach(b => b.addEventListener("click", () => { toast(st.clearList(b.dataset.clrlist)); renderStage(); }));
    const rAdd = wrap.querySelector("#reg-add-btn");
    if (rAdd) rAdd.addEventListener("click", () => {
      const parseC = s => { const a = s.split(",").map(Number); return { x: a[0] || 0, y: a[1] || 64, z: a[2] || 0 }; };
      toast(st.addRegion(wrap.querySelector("#reg-kind").value, wrap.querySelector("#reg-label").value || "自定义长方体区域", parseC(wrap.querySelector("#reg-c1").value), parseC(wrap.querySelector("#reg-c2").value)));
      renderStage();
    });
    const r3d = wrap.querySelector("#reg-3d-btn");
    if (r3d) r3d.addEventListener("click", () => {
      state.b3dRegionKind = wrap.querySelector("#reg-kind").value || "whitelist";
      state.b3dRegionLabel = wrap.querySelector("#reg-label").value.trim();
      state.b3dTool = "region";
      toggleWorldMode(true);
      seedDemoCuboid(true);
      toast("已进入 3D 区域框选：直接调整长方体六面轴柄，或在世界点击 A→B 重新框选");
    });
    const dRun = wrap.querySelector("#diag-run");
    if (dRun) dRun.addEventListener("click", () => {
      state.diagCoord = { x: Number(wrap.querySelector("#diag-x").value) || 0, y: Number(wrap.querySelector("#diag-y").value) || 64, z: Number(wrap.querySelector("#diag-z").value) || 0 };
      renderStage();
    });
  }

  // --- Route 6: Production Lines (Full Create/Edit Form + Filter) ---
  function renderLines(wrap) {
    const api = API.lines();
    const list = api.getAllLines().filter(l => state.lineFilter === "ALL" || l.mode === state.lineFilter);

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">产线管理 · ProductionLineUiApi</h1>
          <div class="mp-sub">统一管理黑盒产线 / 被动产线 / 单机显式 I/O 代理产线的自定义创建、启停与增删</div>
        </div>
      </div>

      <div class="mp-card" style="margin-bottom:14px;">
        <div class="mp-h2">新建 / 保存产线配置 (putLine)</div>
        <div style="display:grid;grid-template-columns:1.3fr 1fr 0.6fr 1.6fr auto;gap:8px;align-items:center;">
          <input class="mp-input" id="ln-name" placeholder="产线名称（如 PTFE 聚四氟乙烯线）" />
          <select class="mp-input" id="ln-mode">
            <option value="BLACK_BOX">BLACK_BOX 黑盒产线</option>
            <option value="PASSIVE">PASSIVE 被动产线</option>
            <option value="SINGLE_MACHINE_IO">SINGLE_MACHINE_IO 单机显式 I/O</option>
          </select>
          <select class="mp-input mono" id="ln-tier">${TIERS.slice(1, 9).map(t => `<option value="${t.id}" ${t.id === "HV" ? "selected" : ""}>${t.id}</option>`).join("")}</select>
          <input class="mp-input" id="ln-io" placeholder="输入/输出端口说明（如 氯仿+氢氟酸 → PTFE）" />
          <button class="mp-btn sm primary" id="add-line-btn">+ 保存产线</button>
        </div>
      </div>

      <div class="mp-tabs">
        ${[["ALL","全部产线"],["BLACK_BOX","黑盒产线"],["PASSIVE","被动产线"],["SINGLE_MACHINE_IO","单机显式 I/O"]].map(([k, lbl]) => `
          <button class="mp-tab-pill ${state.lineFilter === k ? "active" : ""}" data-lf="${k}">${lbl}</button>
        `).join("")}
      </div>

      <div class="mp-list">
        ${list.map(l => `
          <div class="mp-track-row">
            ${tierBadge(l.tier)}
            <div class="mp-track-main">
              <div style="display:flex;align-items:center;gap:7px;">
                <span class="mp-track-title">${l.name}</span>
                <span class="mp-chip accent">${l.mode}</span>
              </div>
              <div class="mp-track-sub">${l.io} · ${l.machines} 台设备 · ID: ${l.id}</div>
            </div>
            <button class="mp-switch ${l.enabled ? "on" : ""}" data-ltog="${l.id}"></button>
            <button class="mp-icon-btn" style="width:28px;height:28px;" data-ldel="${l.id}" title="删除产线">✕</button>
          </div>
        `).join("")}
      </div>
    `;

    wrap.querySelectorAll("[data-lf]").forEach(b => b.addEventListener("click", () => { state.lineFilter = b.dataset.lf; renderStage(); }));
    wrap.querySelectorAll("[data-ltog]").forEach(sw => sw.addEventListener("click", () => { toast(api.toggleLineEnabled(sw.dataset.ltog)); renderStage(); }));
    wrap.querySelectorAll("[data-ldel]").forEach(b => b.addEventListener("click", () => { toast(api.removeLine(b.dataset.ldel)); renderStage(); }));
    wrap.querySelector("#add-line-btn").addEventListener("click", () => {
      const name = wrap.querySelector("#ln-name").value.trim() || "聚四氟乙烯 (PTFE) 化工线";
      const mode = wrap.querySelector("#ln-mode").value;
      const tier = wrap.querySelector("#ln-tier").value;
      const io = wrap.querySelector("#ln-io").value.trim() || "氯仿 + 氢氟酸 → 液态 PTFE";
      toast(api.putLine(name, mode, io, tier, 3));
      renderStage();
    });
  }

  // --- Route 7: Special Automation — Full CropsNH (Target Species Picker + Custom ID + Zone + Gr≤23), Bees (Target Species + Search), TC4 ---
  function renderSpecial(wrap) {
    const crops = API.crops(), bees = API.bees(), tc4 = API.tc4();
    const cs = crops.getStatus(), bs = bees.getStatus(), ts = tc4.getStatus();
    const allCropMuts = crops.getAllLiveMutations();
    const mut = crops.previewMutation(cs.selectedTarget);
    const cq = (state.cropSearch || "").trim().toLowerCase();
    const filteredCropMuts = allCropMuts.filter(m => !cq || m.target.toLowerCase().includes(cq) || (m.id && m.id.toLowerCase().includes(cq)) || m.y2.toLowerCase().includes(cq));
    const zones = crops.getAllZones();
    const filteredBeeMuts = bees.getAllLiveMutations().filter(m => !state.beeSearch || m.target.toLowerCase().includes(state.beeSearch.toLowerCase()) || m.parents.toLowerCase().includes(state.beeSearch.toLowerCase()) || m.note.toLowerCase().includes(state.beeSearch.toLowerCase()));

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">特色自动化 · CropsNH / 养蜂 / 神秘时代 4</h1>
          <div class="mp-sub">对应 CropsUiApi · BeesUiApi · Tc4UiApi 纯客户端全功能实时控制 · 支持任意指定目标杂交品种</div>
        </div>
      </div>

      <div class="mp-tabs">
        <button class="mp-tab-pill ${state.specialTab === "crops" ? "active" : ""}" data-sp="crops">❀ CropsNH 杂交与提属性</button>
        <button class="mp-tab-pill ${state.specialTab === "bees" ? "active" : ""}" data-sp="bees">🐝 林业 / Gendustry 养蜂</button>
        <button class="mp-tab-pill ${state.specialTab === "tc4" ? "active" : ""}" data-sp="tc4">✦ 神秘时代 4 研究台</button>
      </div>

      ${state.specialTab === "crops" ? `
        <div class="mp-hero-grid">
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;">
              <div class="mp-h2">指定杂交品种与双层土壤狙击</div>
              <span class="mp-chip ${cs.busy ? "accent" : "ok"}">${cs.busy ? "运行中" : "就绪"}</span>
            </div>

            <div style="display:flex;gap:6px;align-items:center;">
              <input class="mp-input" id="crop-target-in" value="${esc(state.cropSearch)}" placeholder="输入或搜索目标杂交品种/ID（如 钛矿作物 / Diareed / cropsnh:titania）..." style="flex:1;" />
              <button class="mp-btn sm primary" id="crop-apply-custom" title="按输入名称或 CropsNH ID 直接指定目标杂交品种">✓ 指定品种</button>
            </div>

            <div style="display:flex;gap:6px;align-items:center;">
              <span style="font-size:11px;color:var(--mp-muted);white-space:nowrap;">品种目录 (${allCropMuts.length})：</span>
              <select class="mp-input" id="crop-target-sel" style="flex:1;height:30px;font-size:11.5px;">
                ${mut.custom ? `<option value="${esc(mut.target)}" selected>★ 自定义指定：${esc(mut.target)}</option>` : ""}
                ${allCropMuts.map(m => `<option value="${esc(m.target)}" ${cs.selectedTarget === m.target ? "selected" : ""}>[T${m.tier}] ${esc(m.target)} · y-2: ${esc(m.y2)}</option>`).join("")}
              </select>
            </div>

            <div class="mp-list" style="max-height:142px;overflow-y:auto;">
              ${filteredCropMuts.length ? filteredCropMuts.map(m => `
                <div class="mp-track-row ${cs.selectedTarget === m.target ? "selected" : ""}" style="min-height:36px;padding:4px 9px;" data-cmut="${esc(m.target)}">
                  <span class="mp-chip accent mono" style="height:19px;font-size:10px;padding:0 6px;">T${m.tier}</span>
                  <div class="mp-track-main">
                    <div style="font-size:12px;font-weight:650;">${esc(m.target)}</div>
                    <div style="font-size:10px;color:var(--mp-muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${esc(m.steps.join(" → "))} · y-2: ${esc(m.y2)}</div>
                  </div>
                  ${cs.selectedTarget === m.target ? `<span class="mp-chip ok" style="height:18px;font-size:9.5px;">当前目标</span>` : ""}
                </div>
              `).join("") : `<div style="font-size:11.5px;color:var(--mp-muted);padding:10px 6px;text-align:center;">预设表无匹配，点击上方「✓ 指定品种」可直接按自定义名称/ID 杂交「${esc(state.cropSearch)}」</div>`}
            </div>

            <div class="mp-setting-row" style="flex-direction:column;align-items:flex-start;gap:4px;">
              <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap;">
                <span style="font-size:12.5px;font-weight:700;">当前指定目标：${esc(mut.target)}</span>
                <span class="mp-chip accent mono" style="height:19px;font-size:10px;">Tier ${mut.tier}</span>
                ${mut.id ? `<span class="mono" style="font-size:10px;color:var(--mp-muted);">${esc(mut.id)}</span>` : ""}
              </div>
              <div class="mp-sub">杂交路径：${esc(mut.steps.join(" → "))}</div>
              <div class="mp-sub">双层土壤狙击：<b>y-1</b> ${esc(mut.y1)} · <b>y-2</b> <span style="color:var(--mp-accent);">${esc(mut.y2)}</span></div>
            </div>

            <div style="display:grid;grid-template-columns:repeat(3,1fr);gap:8px;font-size:11px;">
              <label>Gr 上限 (≤23防杂草) <span class="mono" id="c-grv">${Math.min(23, cs.maxGr)}</span><input type="range" id="c-gr" min="1" max="23" value="${Math.min(23, cs.maxGr)}" style="width:100%;" /></label>
              <label>Ga 上限 <span class="mono" id="c-gav">${cs.maxGa}</span><input type="range" id="c-ga" min="1" max="31" value="${cs.maxGa}" style="width:100%;" /></label>
              <label>Re 上限 <span class="mono" id="c-rev">${cs.maxRe}</span><input type="range" id="c-re" min="0" max="31" value="${cs.maxRe}" style="width:100%;" /></label>
            </div>
            <div class="mp-setting-row" style="padding:7px 10px;">
              <span style="font-size:11.5px;">杂交出目标品种后自动在农田区内提属性</span>
              <button class="mp-switch ${state.cropAutoStat ? "on" : ""}" id="crop-autostat-sw"></button>
            </div>
            <div style="display:flex;gap:6px;flex-wrap:wrap;">
              <button class="mp-btn sm primary" id="crop-start-zone">▶ 在 [${state.cropZoneId}] 杂交：${esc(mut.target.split(" ")[0])}</button>
              <button class="mp-btn sm" id="crop-start-stat">↑ 仅提属性</button>
              <button class="mp-btn sm" id="crop-farm">🌾 自动收割托管</button>
              <button class="mp-btn sm danger" id="crop-stop">■ 停止</button>
            </div>
          </div>

          <div class="mp-card">
            <div class="mp-h2">农田区管理 (${zones.length}) · 点击选择执行区域</div>
            <div class="mp-sub">当前状态：${esc(cs.activeTask)}</div>
            <div class="mp-list">
              ${zones.map(z => `
                <div class="mp-track-row ${state.cropZoneId === z.id ? "selected" : ""}" data-czsel="${z.id}">
                  <div class="mp-track-main">
                    <div class="mp-track-title">${z.name} <span class="mono" style="font-size:10.5px;color:var(--mp-muted);">(${z.id})</span></div>
                    <div class="mp-track-sub mono">(${z.x1},${z.z1})→(${z.x2},${z.z2}) Y=${z.cropY} · ${z.underSoil}</div>
                  </div>
                  <button class="mp-icon-btn" style="width:26px;height:26px;" data-rmzone="${z.id}">✕</button>
                </div>
              `).join("")}
            </div>
            <div style="display:grid;grid-template-columns:1fr 0.85fr 0.85fr 0.65fr;gap:6px;margin-top:4px;">
              <input class="mp-input" id="cz-name" placeholder="新农田名" />
              <input class="mp-input mono" id="cz-c1" value="126,-60" title="角点1 x1,z1" />
              <input class="mp-input mono" id="cz-c2" value="134,-52" title="角点2 x2,z2" />
              <input class="mp-input mono" id="cz-y" type="number" value="65" title="作物 Y 层高度" />
            </div>
            <div style="display:flex;gap:6px;align-items:center;">
              <select class="mp-input" id="cz-soil" style="flex:1;height:30px;font-size:11.5px;">
                <option value="铁块 (y-2 狙击槽)">y-2 狙击方块：铁块 (Ferru)</option>
                <option value="金块 (y-2 狙击槽)">y-2 狙击方块：金块 (Aurelia)</option>
                <option value="钻石块 (y-2 狙击槽)">y-2 狙击方块：钻石块 (Diareed)</option>
                <option value="钛块 (y-2 狙击槽)">y-2 狙击方块：钛块 (Titania)</option>
                <option value="橡胶木原木 (y-2 加速)">y-2 狙击方块：橡胶木原木 (Stickreed)</option>
                <option value="标准湿润耕地 (无 y-2 限制)">无特殊 y-2 矿块要求</option>
              </select>
              <button class="mp-btn sm primary" id="crop-add-zone">+ 创建农田区</button>
            </div>
          </div>
        </div>
      ` : state.specialTab === "bees" ? `
        <div class="mp-hero-grid">
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;">
              <div class="mp-h2">附近蜂箱扫描 (半径 ${state.beeRadius}m)</div>
              <input type="range" id="bee-rad" min="8" max="64" step="4" value="${state.beeRadius}" style="width:110px;" />
            </div>
            <div class="mp-list">
              ${bees.findNearbyApiaries().map(a => `
                <div class="mp-track-row">
                  <div class="mp-track-main">
                    <div class="mp-track-title">${a.name}</div>
                    <div class="mp-track-sub">蜂后：${a.queen} · @(${a.pos.x},${a.pos.y},${a.pos.z})</div>
                  </div>
                  <span class="mp-chip accent mono">${a.progress}%</span>
                </div>
              `).join("")}
            </div>
          </div>
          <div class="mp-card">
            <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;">
              <div class="mp-h2">指定目标蜂种与育种突变表 (${bs.busy ? `育种中: ${bs.activeTarget}` : "待机"})</div>
              <button class="mp-btn sm danger" id="bee-stop">停止</button>
            </div>
            <div style="display:flex;gap:6px;">
              <input class="mp-input" id="bee-custom-in" value="${esc(state.beeCustomSpecies)}" placeholder="直接输入任意目标蜂种（如 Stargazer / Infinity / 钛蜂）..." style="flex:1;" />
              <button class="mp-btn sm primary" id="bee-custom-go">▶ 指定育种</button>
            </div>
            <input class="mp-input" id="bee-q" value="${esc(state.beeSearch)}" placeholder="按蜂种/亲本/产出过滤突变表（如 Titanium / Noble / 核电）..." />
            <div class="mp-list" style="max-height:255px;overflow-y:auto;">
              ${filteredBeeMuts.map(m => `
                <div class="mp-track-row" style="min-height:44px;padding:5px 9px;">
                  <div class="mp-track-main">
                    <div class="mp-track-title">${m.target} <span class="mp-chip ok">${m.chance}</span></div>
                    <div class="mp-track-sub">${m.parents} · ${m.note}</div>
                  </div>
                  <button class="mp-btn sm primary" data-breed="${esc(m.target)}">育种</button>
                </div>
              `).join("")}
            </div>
          </div>
        </div>
      ` : `
        <div class="mp-card" style="max-width:620px;">
          <div style="display:flex;justify-content:space-between;align-items:center;">
            <div>
              <div class="mp-h2">神秘时代 4 研究台自动解题 · Tc4UiApi</div>
              <div class="mp-sub">模组检测：${ts.available ? "已加载 Thaumcraft 4" : "未加载"} · 研究台界面：${ts.tableOpen ? "已打开" : "未打开"}</div>
            </div>
            <span class="mp-chip ${ts.missingAspects === 0 ? "ok" : "warn"}">${ts.missingAspects === 0 ? "已完成" : `待连线 ${ts.missingAspects} 节点`}</span>
          </div>
          <div class="mp-setting-row">
            <div>
              <div style="font-size:13px;font-weight:700;">${ts.currentNote}</div>
              <div class="mp-sub">${ts.lastSolved}</div>
            </div>
            <button class="mp-btn primary" id="tc4-solve-btn">✦ 一键自动解题</button>
          </div>
        </div>
      `}
    `;

    wrap.querySelectorAll("[data-sp]").forEach(b => b.addEventListener("click", () => { state.specialTab = b.dataset.sp; renderStage(); }));
    wrap.querySelectorAll("[data-cmut]").forEach(b => b.addEventListener("click", () => { toast(crops.setSelectedTarget(b.dataset.cmut)); renderStage(); }));
    const cropSel = wrap.querySelector("#crop-target-sel");
    if (cropSel) cropSel.addEventListener("change", e => { toast(crops.setSelectedTarget(e.target.value)); renderStage(); });
    const cropIn = wrap.querySelector("#crop-target-in");
    const applyCustomCrop = () => {
      const val = (cropIn ? cropIn.value : state.cropSearch).trim();
      if (!val) { toast("请先输入要指定的杂交品种名称或 ID"); return; }
      toast(crops.setSelectedTarget(val));
      renderStage();
    };
    if (cropIn) {
      cropIn.addEventListener("input", e => {
        const pos = e.target.selectionStart;
        state.cropSearch = e.target.value;
        renderStage();
        const nextInp = document.querySelector("#crop-target-in");
        if (nextInp) { nextInp.focus(); nextInp.setSelectionRange(pos, pos); }
      });
      cropIn.addEventListener("keydown", e => { if (e.key === "Enter") applyCustomCrop(); });
    }
    const cropApplyBtn = wrap.querySelector("#crop-apply-custom");
    if (cropApplyBtn) cropApplyBtn.addEventListener("click", applyCustomCrop);

    wrap.querySelectorAll("[data-czsel]").forEach(r => r.addEventListener("click", () => { state.cropZoneId = r.dataset.czsel; renderStage(); }));
    const grEl = wrap.querySelector("#c-gr"), gaEl = wrap.querySelector("#c-ga"), reEl = wrap.querySelector("#c-re");
    if (grEl) grEl.addEventListener("input", () => { wrap.querySelector("#c-grv").textContent = grEl.value; });
    if (gaEl) gaEl.addEventListener("input", () => { wrap.querySelector("#c-gav").textContent = gaEl.value; });
    if (reEl) reEl.addEventListener("input", () => { wrap.querySelector("#c-rev").textContent = reEl.value; });
    const asSw = wrap.querySelector("#crop-autostat-sw");
    if (asSw) asSw.addEventListener("click", () => { state.cropAutoStat = !state.cropAutoStat; renderStage(); });
    const cZoneStart = wrap.querySelector("#crop-start-zone");
    if (cZoneStart) cZoneStart.addEventListener("click", () => {
      toast(crops.startAutoMutationInZone(state.cropZoneId, mut.target, state.cropAutoStat, Number(grEl.value), Number(gaEl.value), Number(reEl.value)));
      publishIslandNotice("CropsNH 杂交启动", `${mut.target} · [${state.cropZoneId}]`, "ok", 2200);
      renderStage();
    });
    const cStat = wrap.querySelector("#crop-start-stat");
    if (cStat) cStat.addEventListener("click", () => { toast(crops.startStatLeveling(mut.target, Number(grEl.value), Number(gaEl.value), Number(reEl.value))); renderStage(); });
    const cFarm = wrap.querySelector("#crop-farm");
    if (cFarm) cFarm.addEventListener("click", () => { toast(crops.startAutoFarmInZoneId(state.cropZoneId)); renderStage(); });
    const cStop = wrap.querySelector("#crop-stop");
    if (cStop) cStop.addEventListener("click", () => { toast(crops.stop()); renderStage(); });
    const cAdd = wrap.querySelector("#crop-add-zone");
    if (cAdd) cAdd.addEventListener("click", () => {
      const p1 = wrap.querySelector("#cz-c1").value.split(",").map(Number);
      const p2 = wrap.querySelector("#cz-c2").value.split(",").map(Number);
      const cy = Number(wrap.querySelector("#cz-y").value) || 65;
      const soil = wrap.querySelector("#cz-soil").value;
      toast(crops.createAndSaveZone(wrap.querySelector("#cz-name").value.trim() || "南区矿作狙击田", p1[0] || 126, p1[1] || -60, p2[0] || 134, p2[1] || -52, cy, soil));
      renderStage();
    });
    wrap.querySelectorAll("[data-rmzone]").forEach(b => b.addEventListener("click", e => { e.stopPropagation(); toast(crops.removeZone(b.dataset.rmzone)); renderStage(); }));
    const bRad = wrap.querySelector("#bee-rad"), bQ = wrap.querySelector("#bee-q");
    if (bRad) bRad.addEventListener("change", () => { state.beeRadius = Number(bRad.value); renderStage(); });
    if (bQ) bQ.addEventListener("input", e => {
      const pos = e.target.selectionStart;
      state.beeSearch = e.target.value;
      renderStage();
      const nextQ = document.querySelector("#bee-q");
      if (nextQ) { nextQ.focus(); nextQ.setSelectionRange(pos, pos); }
    });
    const bCustomIn = wrap.querySelector("#bee-custom-in"), bCustomGo = wrap.querySelector("#bee-custom-go");
    const runCustomBee = () => {
      const sp = (bCustomIn ? bCustomIn.value : state.beeCustomSpecies).trim();
      if (!sp) { toast("请先输入要指定的目标蜂种名称"); return; }
      state.beeCustomSpecies = sp;
      toast(bees.startBreeding(sp));
      publishIslandNotice("养蜂育种启动", sp, "ok", 2200);
      renderStage();
    };
    if (bCustomIn) {
      bCustomIn.addEventListener("input", e => { state.beeCustomSpecies = e.target.value; });
      bCustomIn.addEventListener("keydown", e => { if (e.key === "Enter") runCustomBee(); });
    }
    if (bCustomGo) bCustomGo.addEventListener("click", runCustomBee);
    wrap.querySelectorAll("[data-breed]").forEach(b => b.addEventListener("click", () => { toast(bees.startBreeding(b.dataset.breed)); renderStage(); }));
    const bStop = wrap.querySelector("#bee-stop");
    if (bStop) bStop.addEventListener("click", () => { toast(bees.stop()); renderStage(); });
    const tcBtn = wrap.querySelector("#tc4-solve-btn");
    if (tcBtn) tcBtn.addEventListener("click", () => { toast(tc4.solveOpenResearchTable()); renderStage(); });
  }

  // --- Route 8: OreSim (Veins + Radius + Oil Search + ESP Style & ShowAll) ---
  function renderOreSim(wrap) {
    const ore = API.oresim();
    const st = ore.getStatus();
    const veins = ore.findNearestVeins(state.searchQuery);
    const oils = ore.findNearestOilFields().filter(o => !state.oreOilQuery || o.name.toLowerCase().includes(state.oreOilQuery.toLowerCase()));

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">矿脉与地下油田雷达 · OreSimUiApi</h1>
          <div class="mp-sub mono">种子：${st.seedSet ? st.seed : "未设置"} · 搜索半径 ${state.oreRadiusChunks} 区块 · ESP：${st.espEnabled ? `${st.espStyle} (${st.espRangeBlocks}格)` : "关闭"}</div>
        </div>
        <div style="display:flex;gap:7px;flex-wrap:wrap;align-items:center;">
          <span style="font-size:11px;color:var(--mp-muted);">搜索半径 ${state.oreRadiusChunks}ch</span>
          <input type="range" id="ore-rad-ch" min="8" max="64" step="4" value="${state.oreRadiusChunks}" style="width:90px;" />
          <button class="mp-btn sm" id="ore-detect">读取单人种子</button>
          ${st.miningActive ? `<button class="mp-btn sm danger" id="ore-stop">■ 停止挖矿</button>` : ""}
        </div>
      </div>

      <div class="mp-tabs">
        <button class="mp-tab-pill ${state.oreTab === "veins" ? "active" : ""}" data-otab="veins">GTNH 矿脉预测 (${veins.length})</button>
        <button class="mp-tab-pill ${state.oreTab === "oil" ? "active" : ""}" data-otab="oil">地下流体油田 (${oils.length})</button>
        <button class="mp-tab-pill ${state.oreTab === "esp" ? "active" : ""}" data-otab="esp">ESP 透视风格与种子配置</button>
      </div>

      ${state.oreTab === "veins" ? `
        <div class="mp-list">
          ${veins.map(v => `
            <div class="mp-track-row">
              <div class="mp-cover-sq" style="background:${v.color};">${v.name.slice(0, 1)}</div>
              <div class="mp-track-main">
                <div style="display:flex;align-items:center;gap:6px;">
                  <span class="mp-track-title">${v.name}</span>
                  ${tierBadge(v.tier)}
                  <span class="mp-chip">${v.dim}</span>
                </div>
                <div class="mp-track-sub mono">距离 ${v.dist}m · 中心 @(${v.x}, ${v.y}, ${v.z})</div>
              </div>
              <button class="mp-switch ${v.esp ? "on" : ""}" data-vesp="${v.id}" title="切换单矿脉 ESP"></button>
              <button class="mp-btn sm primary" data-vmine="${esc(v.name)}">自动挖矿 ›</button>
            </div>
          `).join("")}
        </div>
      ` : state.oreTab === "oil" ? `
        <input class="mp-input" id="oil-q" value="${esc(state.oreOilQuery)}" placeholder="过滤油田类型（如 重质原油 / 天然气）..." style="margin-bottom:10px;max-width:340px;" />
        <div class="mp-list">
          ${oils.map(o => `
            <div class="mp-track-row">
              <div class="mp-cover-sq" style="background:${o.color};">油</div>
              <div class="mp-track-main">
                <div class="mp-track-title">${o.name} <span class="mp-chip accent mono">${o.rate}</span></div>
                <div class="mp-track-sub mono">${o.region} · 坐标 X=${o.x}, Z=${o.z}</div>
              </div>
              <button class="mp-btn sm" data-oilwalk="${o.x},65,${o.z}">Baritone 寻路</button>
            </div>
          `).join("")}
        </div>
      ` : `
        <div class="mp-hero-grid">
          <div class="mp-card">
            <div class="mp-h2">存档 64 位种子管理</div>
            <div style="display:flex;gap:7px;">
              <input class="mp-input mono" id="ore-seed-in" value="${esc(st.seed)}" placeholder="输入世界种子..." />
              <button class="mp-btn sm primary" id="ore-seed-save">保存</button>
              <button class="mp-btn sm danger" id="ore-seed-clr">清空</button>
            </div>
            <div style="display:flex;gap:7px;margin-top:6px;">
              <button class="mp-btn sm" id="ore-en-all">全部矿脉开启 ESP</button>
              <button class="mp-btn sm" id="ore-dis-all">全部关闭</button>
            </div>
            <div style="margin-top:8px;">
              <div style="font-size:12px;color:var(--mp-muted);margin-bottom:6px;">ESP 渲染风格 (setEspStyle)：</div>
              <div style="display:flex;gap:6px;">
                ${[["OUTLINE_BEAM","线框+光柱"],["BOX","半透方块框"],["CENTER_ONLY","仅中心柱"]].map(([k, l]) => `<button class="mp-btn sm ${st.espStyle === k ? "primary" : ""}" data-estyle="${k}">${l}</button>`).join("")}
              </div>
            </div>
          </div>
          <div class="mp-card">
            <div class="mp-h2">ESP 渲染开关</div>
            <div class="mp-setting-row"><span>启用 ESP 透视 (setEspEnabled)</span><button class="mp-switch ${st.espEnabled ? "on" : ""}" data-oesw="esp"></button></div>
            <div class="mp-setting-row"><span>显示所有矿脉 (setShowAllVeinsInEsp)</span><button class="mp-switch ${st.showAllVeinsInEsp ? "on" : ""}" data-oesw="all"></button></div>
            <div class="mp-setting-row"><span>显示矿脉中心柱 (setShowVeinCenters)</span><button class="mp-switch ${st.showVeinCenters ? "on" : ""}" data-oesw="cen"></button></div>
            <div class="mp-setting-row"><span>显示地下油田 (setShowFluidFields)</span><button class="mp-switch ${st.showFluidFields ? "on" : ""}" data-oesw="oil"></button></div>
            <label style="font-size:12px;">ESP 渲染范围：<span class="mono">${st.espRangeBlocks} 格</span>
              <input type="range" id="ore-rng" min="64" max="512" step="32" value="${st.espRangeBlocks}" style="width:100%;" />
            </label>
          </div>
        </div>
      `}
    `;

    wrap.querySelector("#ore-rad-ch").addEventListener("change", e => { state.oreRadiusChunks = Number(e.target.value); renderStage(); });
    wrap.querySelectorAll("[data-otab]").forEach(b => b.addEventListener("click", () => { state.oreTab = b.dataset.otab; renderStage(); }));
    wrap.querySelector("#ore-detect").addEventListener("click", () => { toast(ore.tryAutoDetectSingleplayerSeed()); renderStage(); });
    const stopBtn = wrap.querySelector("#ore-stop");
    if (stopBtn) stopBtn.addEventListener("click", () => { toast(ore.stopMiner()); renderStage(); });
    wrap.querySelectorAll("[data-vesp]").forEach(sw => sw.addEventListener("click", () => { toast(ore.toggleVeinEsp(sw.dataset.vesp)); renderStage(); }));
    wrap.querySelectorAll("[data-vmine]").forEach(b => b.addEventListener("click", () => { toast(ore.startMineNearestVein(b.dataset.vmine)); publishIslandNotice("种子挖矿启动", b.dataset.vmine, "ok", 2000); renderStage(); }));
    const oilQ = wrap.querySelector("#oil-q");
    if (oilQ) oilQ.addEventListener("input", () => { state.oreOilQuery = oilQ.value; renderStage(); });
    wrap.querySelectorAll("[data-oilwalk]").forEach(b => b.addEventListener("click", () => { const [x, y, z] = b.dataset.oilwalk.split(",").map(Number); toast(API.world().walkTo({ x, y, z })); }));
    const sSave = wrap.querySelector("#ore-seed-save"), sClr = wrap.querySelector("#ore-seed-clr");
    if (sSave) sSave.addEventListener("click", () => { toast(ore.setWorldSeed(wrap.querySelector("#ore-seed-in").value)); renderStage(); });
    if (sClr) sClr.addEventListener("click", () => { toast(ore.clearSeed()); renderStage(); });
    const eAll = wrap.querySelector("#ore-en-all"), dAll = wrap.querySelector("#ore-dis-all");
    if (eAll) eAll.addEventListener("click", () => { toast(ore.enableAllVeins()); renderStage(); });
    if (dAll) dAll.addEventListener("click", () => { toast(ore.disableAllVeins()); renderStage(); });
    wrap.querySelectorAll("[data-estyle]").forEach(b => b.addEventListener("click", () => { toast(ore.setEspStyle(b.dataset.estyle)); renderStage(); }));
    wrap.querySelectorAll("[data-oesw]").forEach(sw => sw.addEventListener("click", () => {
      const k = sw.dataset.oesw;
      if (k === "esp") toast(ore.setEspEnabled(!st.espEnabled));
      else if (k === "all") toast(ore.setShowAllVeinsInEsp(!st.showAllVeinsInEsp));
      else if (k === "cen") toast(ore.setShowVeinCenters(!st.showVeinCenters));
      else if (k === "oil") toast(ore.setShowFluidFields(!st.showFluidFields));
      renderStage();
    }));
    const rng = wrap.querySelector("#ore-rng");
    if (rng) rng.addEventListener("change", () => { toast(ore.setEspRangeBlocks(Number(rng.value))); renderStage(); });
  }

  // --- Route 9: Full Tinkers' Construct (All 4 Slots Independently Selectable + Search + Quantity!) ---
  function renderTinkers(wrap) {
    const tic = API.tinkers();
    const tools = tic.getAvailableTools();
    const allMats = tic.getAvailableMaterials();
    const mats = allMats.filter(m => !state.ticMatSearch || m.name.toLowerCase().includes(state.ticMatSearch.toLowerCase()) || m.trait.includes(state.ticMatSearch));
    const tool = tools.find(t => t.id === state.ticToolId) || tools[0];
    if (state.ticActiveSlot >= tool.parts.length) state.ticActiveSlot = 0;
    const pickedMats = tool.parts.map((_, i) => allMats.find(m => m.name === state.ticParts[i]) || allMats[0]);
    const head = pickedMats[0];
    const totalDur = Math.round(pickedMats.reduce((s, m) => s + m.dur, 0) * 0.65);
    const avgSpd = (pickedMats.reduce((s, m) => s + m.spd, 0) / pickedMats.length).toFixed(1);
    const traits = [...new Set(pickedMats.map(m => m.trait))].join(" · ");

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">匠魂定制工坊 · TinkersUiApi</h1>
          <div class="mp-sub">冶炼炉：${tic.isSmelteryAvailable() ? "在线就绪" : "未就绪"} · 点击右侧任意部件槽位再选左侧材质</div>
        </div>
        <div style="display:flex;gap:7px;align-items:center;">
          <button class="mp-btn sm" id="tic-dec">−</button>
          <span class="mono" style="min-width:34px;text-align:center;font-weight:700;">×${state.ticCount}</span>
          <button class="mp-btn sm" id="tic-inc">+</button>
          <button class="mp-btn sm" id="tic-q">+ 加入队列</button>
          <button class="mp-btn sm primary" id="tic-now">▶ 冶炼炉立即合成</button>
        </div>
      </div>

      <div class="mp-tabs">
        ${tools.map(t => `<button class="mp-tab-pill ${t.id === tool.id ? "active" : ""}" data-ttool="${t.id}">${t.name}</button>`).join("")}
      </div>

      <div class="mp-hero-grid">
        <div class="mp-card">
          <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;">
            <div class="mp-h2">为【${tool.parts[state.ticActiveSlot]}】选择材质</div>
            <input class="mp-input" id="tic-ms" value="${esc(state.ticMatSearch)}" placeholder="搜材质/特性..." style="width:150px;height:28px;" />
          </div>
          <div class="mp-list">
            ${mats.map(m => `
              <div class="mp-track-row ${state.ticParts[state.ticActiveSlot] === m.name ? "selected" : ""}" data-tmat="${esc(m.name)}">
                <div class="mp-cover-sq" style="background:${m.color};width:28px;height:28px;"></div>
                <div class="mp-track-main">
                  <div class="mp-track-title">${m.name}</div>
                  <div class="mp-track-sub mono">挖掘:${m.tier} · 耐久:${m.dur} · 速度:${m.spd} · ${m.trait}</div>
                </div>
              </div>
            `).join("")}
          </div>
        </div>

        <div class="mp-hero-card accent-hero">
          <span class="mp-chip accent">${tool.name} · 点击槽位切换当前编辑部件</span>
          <div style="display:grid;grid-template-columns:1fr 1fr;gap:8px;">
            ${tool.parts.map((p, i) => `
              <button class="mp-setting-row" style="flex-direction:column;align-items:flex-start;gap:2px;padding:9px 11px;cursor:pointer;text-align:left;color:var(--mp-ink);border-color:${i === state.ticActiveSlot ? "var(--mp-accent)" : ""};" data-tslot="${i}">
                <span style="font-size:10.5px;color:var(--mp-muted);">${i === state.ticActiveSlot ? "▶ " : ""}${p}</span>
                <span style="font-size:12.5px;font-weight:700;">${state.ticParts[i] || "钢 (Steel)"}</span>
              </button>
            `).join("")}
          </div>
          <div style="display:grid;grid-template-columns:repeat(4,1fr);gap:7px;text-align:center;">
            ${[["挖掘等级", head.tier], ["综合耐久", totalDur], ["综合速度", avgSpd], ["攻击力", head.atk + 2]].map(([k, v]) => `
              <div class="mp-setting-row" style="flex-direction:column;gap:2px;padding:8px 4px;">
                <span style="font-size:10px;color:var(--mp-muted);">${k}</span>
                <span class="mono" style="font-size:14px;font-weight:750;">${v}</span>
              </div>
            `).join("")}
          </div>
          <div class="mp-sub">综合词条特性：<b>${traits}</b></div>
        </div>
      </div>
    `;

    wrap.querySelectorAll("[data-ttool]").forEach(b => b.addEventListener("click", () => { state.ticToolId = b.dataset.ttool; renderStage(); }));
    wrap.querySelectorAll("[data-tslot]").forEach(b => b.addEventListener("click", () => { state.ticActiveSlot = parseInt(b.dataset.tslot, 10); renderStage(); }));
    wrap.querySelectorAll("[data-tmat]").forEach(r => r.addEventListener("click", () => { state.ticParts[state.ticActiveSlot] = r.dataset.tmat; renderStage(); }));
    wrap.querySelector("#tic-ms").addEventListener("input", e => { state.ticMatSearch = e.target.value; renderStage(); });
    wrap.querySelector("#tic-dec").addEventListener("click", () => { state.ticCount = Math.max(1, state.ticCount - 1); renderStage(); });
    wrap.querySelector("#tic-inc").addEventListener("click", () => { state.ticCount = Math.min(16, state.ticCount + 1); renderStage(); });
    wrap.querySelector("#tic-q").addEventListener("click", () => toast(tic.queueCustomTool(tool.name, head.name, state.ticCount)));
    wrap.querySelector("#tic-now").addEventListener("click", () => toast(tic.craftCustomToolNow(tool.name, head.name, state.ticCount)));
  }

  // --- Route 10: World Navigation, Wrench, UseItem, Manual StructureLib & Instant 1x1 Demolition ---
  function renderWorld(wrap) {
    const w = API.world();
    const feet = w.getPlayerFeet();
    const looked = w.getLookedBlockPos();

    wrap.innerHTML = `
      <div class="mp-section-head">
        <div>
          <h1 class="mp-h1">世界导航、扳手与安全操作 · WorldNavUiApi</h1>
          <div class="mp-sub mono">玩家坐标 (${feet.x}, ${feet.y}, ${feet.z}) · 准星目标 ${looked.name} @(${looked.x}, ${looked.y}, ${looked.z})</div>
        </div>
        <div style="display:flex;gap:7px;">
          <button class="mp-btn sm ${w.isRtsCameraEnabled() ? "primary" : ""}" id="w-cam-btn">RTS 俯视视角：${w.isRtsCameraEnabled() ? "开" : "关"}</button>
          <button class="mp-btn sm primary" id="w-b3d-btn">◎ 打开 3D 空间建造工作台</button>
        </div>
      </div>

      <div class="mp-hero-grid">
        <div class="mp-card">
          <div class="mp-h2">Baritone 坐标寻路 &amp; 手持物品右键交互</div>
          <div style="display:flex;gap:7px;">
            <input class="mp-input mono" id="w-x" type="number" value="${looked.x}" placeholder="X" />
            <input class="mp-input mono" id="w-y" type="number" value="${looked.y}" placeholder="Y" />
            <input class="mp-input mono" id="w-z" type="number" value="${looked.z}" placeholder="Z" />
          </div>
          <div style="display:flex;gap:7px;flex-wrap:wrap;">
            <button class="mp-btn sm primary" id="w-walk">◎ Baritone 寻路至此 (walkTo)</button>
            <button class="mp-btn sm" id="w-wrench">🔧 格雷扳手连接 ${state.b3dWrenchSide}</button>
            <button class="mp-btn sm danger" id="w-mine-now">⛏ 立即安全 1x1 拆除 (mineSingleBlockNow)</button>
          </div>
          <div style="display:flex;gap:7px;align-items:center;margin-top:4px;">
            <input class="mp-input" id="w-item" value="编程电路 #1 / 扳手" style="flex:1;" />
            <input class="mp-input mono" id="w-times" type="number" min="1" max="64" value="${state.b3dUseTimes}" style="width:68px;" />
            <button class="mp-btn sm" id="w-use">右键交互</button>
          </div>
        </div>

        <div class="mp-card">
          <div class="mp-h2">指定控制器坐标触发 StructureLib 全息多方块</div>
          <div class="mp-sub">无需手动贴脸右键全息投影仪，自动配合 AE2 零 GUI 直拉完成多方块搭建。</div>
          <div style="display:flex;gap:7px;">
            <input class="mp-input mono" id="sl-x" type="number" value="${looked.x}" />
            <input class="mp-input mono" id="sl-y" type="number" value="${looked.y}" />
            <input class="mp-input mono" id="sl-z" type="number" value="${looked.z}" />
          </div>
          <label style="font-size:12px;">最大自动右键次数 (maxClicks: <span class="mono" id="sl-cv">${state.b3dStructClicks}</span>)
            <input type="range" id="sl-c" min="8" max="256" step="8" value="${state.b3dStructClicks}" style="width:100%;" />
          </label>
          <div style="display:flex;gap:7px;">
            <button class="mp-btn sm primary" id="sl-run-pos">❖ 按坐标触发全息建造</button>
            <button class="mp-btn sm" id="sl-run-look">❖ 准星控制器建造</button>
          </div>
        </div>
      </div>
    `;

    const readPos = (px, py, pz) => ({ x: Number(wrap.querySelector(px).value) || 0, y: Number(wrap.querySelector(py).value) || 64, z: Number(wrap.querySelector(pz).value) || 0 });
    wrap.querySelector("#w-cam-btn").addEventListener("click", () => { toast(w.toggleRtsCamera()); renderStage(); });
    wrap.querySelector("#w-b3d-btn").addEventListener("click", () => toggleWorldMode(true));
    wrap.querySelector("#w-walk").addEventListener("click", () => toast(w.walkTo(readPos("#w-x", "#w-y", "#w-z"))));
    wrap.querySelector("#w-wrench").addEventListener("click", () => toast(w.wrenchConnect(readPos("#w-x", "#w-y", "#w-z"), state.b3dWrenchSide)));
    wrap.querySelector("#w-mine-now").addEventListener("click", () => toast(API.demolition().mineSingleBlockNow(readPos("#w-x", "#w-y", "#w-z"), looked.name)));
    wrap.querySelector("#w-use").addEventListener("click", () => {
      state.b3dUseTimes = Math.max(1, Number(wrap.querySelector("#w-times").value) || 1);
      toast(w.useItemOnBlock(readPos("#w-x", "#w-y", "#w-z"), `${wrap.querySelector("#w-item").value} ×${state.b3dUseTimes}`));
    });
    const slC = wrap.querySelector("#sl-c");
    slC.addEventListener("input", () => { state.b3dStructClicks = Number(slC.value); wrap.querySelector("#sl-cv").textContent = String(state.b3dStructClicks); });
    wrap.querySelector("#sl-run-pos").addEventListener("click", () => toast(API.projection().startStructureLibAutoBuild(readPos("#sl-x", "#sl-y", "#sl-z"), state.b3dStructClicks)));
    wrap.querySelector("#sl-run-look").addEventListener("click", () => toast(API.projection().startStructureLibAutoBuildLookedBlock(state.b3dStructClicks)));
  }

  // ======================== Bottom ControlsBar + iOSMusic Right Rail ========================
  function syncGlobalBars() {
    const cr = API.crafting();
    const job = cr.getActiveJob();
    const running = cr.isRunningQueue();
    const ps = API.projection().getStatus();

    document.getElementById("nav-queue-cnt").textContent = String(cr.getQueueEntries().length);
    document.getElementById("nav-bp-cnt").textContent = String(API.blueprints().getAll().length);
    document.getElementById("nav-chest-cnt").textContent = String(API.storage().getConfig().readableChestCount);

    if (job) {
      document.getElementById("bar-cover").textContent = job.abbr;
      document.getElementById("bar-cover").style.background = `linear-gradient(145deg,${job.color},rgba(12,18,32,0.85))`;
      document.getElementById("bar-title").textContent = `${job.name} ×${job.count}`;
      document.getElementById("bar-sub").textContent = running ? job.summary : `已暂停 · 阶段 ${job.stagesDone}/${job.stagesTotal}`;
      document.getElementById("bar-scrubber-fill").style.width = `${job.progress}%`;
    } else {
      document.getElementById("bar-title").textContent = "生产队列空闲";
      document.getElementById("bar-sub").textContent = "前往合成与队列或蓝图库添加任务";
      document.getElementById("bar-scrubber-fill").style.width = "0%";
    }
    document.getElementById("bar-play-btn").textContent = running ? "⏸" : "▶";
    document.getElementById("bar-auto-btn").classList.toggle("active", ps.autoBuildEnabled);
    document.getElementById("bar-ae2-chip").textContent = cr.hasLinkedAe2WirelessTerminal() ? "AE2 直连" : "本地箱子";

    renderQueuePopover();
    renderIsland();
  }

  function renderQueuePopover() {
    const pop = document.getElementById("mp-queue-popover");
    const cr = API.crafting();
    const qList = cr.getQueueEntries();
    pop.innerHTML = `
      <div style="display:flex;justify-content:space-between;align-items:center;">
        <div>
          <div style="font-size:14px;font-weight:700;">待产队列 (${qList.length})</div>
          <div style="font-size:11px;color:var(--mp-muted);">MuoniumPlayer QueuePopover · dimmedLiquidBackdrop</div>
        </div>
        <button class="mp-btn sm" id="pop-goto-craft">完整管理</button>
      </div>
      <div class="mp-list" style="overflow-y:auto;max-height:310px;">
        ${qList.map((q, idx) => `
          <div class="mp-track-row ${idx === cr.getSelectedQueueIndex() ? "selected" : ""}" style="min-height:46px;padding:6px 10px;" data-pq="${idx}">
            <div class="mp-cover-sq" style="width:28px;height:28px;font-size:11.5px;background:${q.color};">${q.abbr}</div>
            <div class="mp-track-main">
              <div style="font-size:12px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${q.name}</div>
              <div style="font-size:10.5px;color:var(--mp-muted);">×${q.count} · 阶段 ${q.stagesDone}/${q.stagesTotal}</div>
            </div>
            ${tierBadge(q.tier)}
          </div>
        `).join("")}
      </div>
    `;
    pop.querySelector("#pop-goto-craft").addEventListener("click", () => {
      state.queuePopoverOpen = false;
      pop.classList.remove("open");
      navigate("crafting");
    });
    pop.querySelectorAll("[data-pq]").forEach(r => r.addEventListener("click", () => {
      cr.setSelectedQueueIndex(parseInt(r.dataset.pq, 10));
      syncGlobalBars();
      if (state.route === "crafting") renderStage();
    }));
  }

  // ===========================================================================
  // Verbatim MuoniumPlayer v2.7.1-gtnh.3 Dynamic Island (DownloadDynamicIsland + MusicCardLayout)
  // ===========================================================================
  const islandScaleSpring = new GLASS.BounceSpring(1.0);
  let islandSpringRaf = 0;
  let islandSpringLast = 0;
  let lastRenderedIslandKey = "";

  function pulseIslandSpring(kick) {
    islandScaleSpring.value = kick || 0.93;
    islandScaleSpring.velocity = 0.85;
    if (islandSpringRaf) return;
    islandSpringLast = performance.now();
    const step = now => {
      const dt = Math.min(0.05, Math.max(0.004, (now - islandSpringLast) / 1000));
      islandSpringLast = now;
      const v = islandScaleSpring.stepTo(1.0, dt);
      const el = document.getElementById("dynamic-island");
      if (el) el.style.transform = Math.abs(v - 1.0) < 0.0015 && Math.abs(islandScaleSpring.velocity) < 0.01 ? "" : `scale(${v.toFixed(4)})`;
      if (Math.abs(v - 1.0) < 0.0015 && Math.abs(islandScaleSpring.velocity) < 0.01) islandSpringRaf = 0;
      else islandSpringRaf = requestAnimationFrame(step);
    };
    islandSpringRaf = requestAnimationFrame(step);
  }

  const fpsHealthClass = fps => fps >= 90 ? "good" : fps >= 45 ? "neutral" : fps >= 25 ? "warn" : "bad";
  const pingHealthClass = ping => ping <= 60 ? "good" : ping <= 120 ? "neutral" : ping <= 250 ? "warn" : "bad";
  const formatNowClock = () => { const d = new Date(); return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`; };
  const formatSec = sec => { const s = Math.max(0, Math.floor(sec)); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`; };
  const getCurrentTrack = () => MUONIUM_TRACKS[state.musicIdx % MUONIUM_TRACKS.length];

  function getAvailableIslandPages() {
    const pages = [];
    if (state.islandShowFps || state.islandShowPing || state.islandShowClock) pages.push("STATUS");
    if (state.muoniumModInstalled) pages.push("NOW_PLAYING");
    pages.push("RTS_QUEUE");
    return pages;
  }

  function syncMuoniumModButton() {
    const btn = document.getElementById("muonium-mod-btn");
    if (!btn) return;
    btn.classList.toggle("primary", state.muoniumModInstalled);
    btn.textContent = state.muoniumModInstalled ? "♪ 联动: 已装" : "◎ 独立岛";
  }

  function publishIslandNotice(title, value, tone, durationMs) {
    state.islandNotice = { title: title || "", value: value || "", tone: tone || "info", expiresAt: performance.now() + (durationMs || 2200) };
    renderIsland();
    pulseIslandSpring(0.93);
  }

  function selectIslandPage(page, lockMode) {
    const pages = getAvailableIslandPages();
    const valid = pages.includes(page) ? page : pages[0];
    state.islandActivePage = valid;
    state.islandPageChangedAt = performance.now();
    state.islandNotice = null;
    if (lockMode === true) state.islandLockedPage = valid;
    else if (lockMode === false) state.islandLockedPage = null;
    renderIsland();
    pulseIslandSpring(0.95);
  }

  function cycleIslandPageManual() {
    const pages = getAvailableIslandPages();
    const next = pages[(pages.indexOf(state.islandActivePage) + 1) % pages.length];
    state.islandActivePage = next;
    state.islandPageChangedAt = performance.now();
    state.islandNotice = null;
    if (state.islandLockedPage) state.islandLockedPage = next;
    renderIsland();
    pulseIslandSpring(0.95);
  }

  function setMuoniumModInstalled(installed) {
    state.muoniumModInstalled = !!installed;
    const pages = getAvailableIslandPages();
    if (!pages.includes(state.islandActivePage)) state.islandActivePage = pages[0];
    if (state.islandLockedPage && !pages.includes(state.islandLockedPage)) state.islandLockedPage = null;
    if (!state.muoniumModInstalled) state.islandCardView = "RTS";
    syncMuoniumModButton();
    if (state.muoniumModInstalled) {
      publishIslandNotice("Muonium v2.7.1 已联动", "唯一灵动岛 · FPS / 音乐 / RTS 三态轮播", "ok", 2500);
      toast("已模拟装入 MuoniumPlayer v2.7.1-gtnh.3：自动通过可选 Mixin 合体为唯一三态灵动岛");
    } else {
      publishIslandNotice("独立同款灵动岛", "无音乐 Mod · FPS ↔ RTS 二态轮播", "info", 2500);
      toast("已模拟未装 MuoniumPlayer：启用 gtnhrts 自带精简 Skija 同款灵动岛");
    }
  }

  function setBackendProfile(profileId) {
    const bp = BACKEND_PROFILES[profileId] || BACKEND_PROFILES.sdl_gpu;
    state.backendProfile = bp.id;
    state.liveFps = bp.baseFps;
    state.livePing = bp.ping;
    selectIslandPage("STATUS", false);
    publishIslandNotice("渲染后端模拟", `${bp.short} · Skia ${bp.skiaMs}`, bp.baseFps < 45 ? "warn" : "ok", 2200);
  }

  function stepMusicTrack(delta) {
    state.musicIdx = (state.musicIdx + delta + MUONIUM_TRACKS.length) % MUONIUM_TRACKS.length;
    state.musicPosSec = 0;
    state.musicPlaying = true;
    const tr = getCurrentTrack();
    if (!state.islandExpanded) {
      state.islandActivePage = "NOW_PLAYING";
      state.islandPageChangedAt = performance.now();
    }
    renderIsland();
    pulseIslandSpring(0.94);
    toast(`正在播放：${tr.title} · ${tr.artist}`);
  }

  function buildAmbientStatusChipsHtml(compact) {
    const chips = [];
    if (state.islandShowFps) chips.push(`<span class="island-chip"><span class="island-chip-ico fps-ico">◔</span><span class="island-chip-val mono ${fpsHealthClass(state.liveFps)}">${state.liveFps}</span><span class="island-chip-unit">FPS</span></span>`);
    if (state.islandShowPing && !compact) chips.push(`<span class="island-chip"><span class="island-chip-ico">⛓</span><span class="island-chip-val mono ${pingHealthClass(state.livePing)}">${state.livePing}</span><span class="island-chip-unit">ms</span></span>`);
    if (state.islandShowClock) chips.push(`<span class="island-chip"><span class="island-chip-ico">◷</span><span class="island-chip-val mono neutral">${formatNowClock()}</span></span>`);
    return `<div class="island-ambient-row">${chips.join(`<span class="island-chip-sep"></span>`)}</div>`;
  }

  function renderIsland() {
    const island = document.getElementById("dynamic-island");
    if (!island) return;
    const job = API.crafting().getActiveJob();
    const running = API.crafting().isRunningQueue();
    const ps = API.projection().getStatus();
    const ds = API.demolition().getStatus();
    const tr = getCurrentTrack();
    const bp = BACKEND_PROFILES[state.backendProfile] || BACKEND_PROFILES.sdl_gpu;
    const pages = getAvailableIslandPages();
    const activePage = pages.includes(state.islandActivePage) ? state.islandActivePage : pages[0];
    const now = performance.now();
    if (state.islandNotice && now >= state.islandNotice.expiresAt) state.islandNotice = null;
    const notice = state.islandNotice;
    const style = state.islandStyle;

    const renderKey = `${state.islandExpanded}|${state.islandCardView}|${state.worldMode}|${style}|${notice ? `N:${notice.title}:${notice.value}` : `P:${activePage}`}`;
    const slideCls = renderKey !== lastRenderedIslandKey ? "island-page-slot animate-slide" : "island-page-slot";
    lastRenderedIslandKey = renderKey;

    island.className = "dynamic-island";
    if (state.islandExpanded) {
      island.classList.add("expanded");
    } else {
      island.classList.add(`style-${style.toLowerCase()}`);
      if (notice && style === "BOUNCE") island.classList.add(`notice-${notice.tone}`);
    }

    const worldBtnsHtml = state.worldMode ? `
      <div style="display:flex;gap:4px;margin-left:4px;">
        <button class="mp-btn sm ${state.showNei ? "primary" : ""}" id="isl-nei-btn" style="height:21px;padding:0 7px;font-size:10px;">NEI</button>
        <button class="mp-btn sm primary" id="isl-dash-btn" style="height:21px;padding:0 8px;font-size:10px;">⊞ 控制台</button>
      </div>
    ` : "";

    if (!state.islandExpanded) {
      // --- COLLAPSED ISLAND: 1:1 VERBATIM MUONIUMPLAYER 5 STYLES ---
      let html = "";
      const showHueRim = style === "LIQUID_GLASS";
      const showMarquee = style === "LIQUID_GLASS" && (API.ai().isBusy() || !!notice);

      if (style === "BOUNCE") {
        // Exact BounceIslandMath.java: brand + dash-separated chips or semantic notice!
        const brand = state.muoniumModInstalled ? "Muonium" : "GTNH-RTS";
        if (notice) {
          html = `
            <span class="bounce-brand">${esc(notice.title)}</span>
            <span class="bounce-dash">-</span>
            <span class="${slideCls}" style="font-size:11.5px;color:#E6F2FF;white-space:nowrap;">${esc(notice.value)}</span>
            ${worldBtnsHtml}
          `;
        } else if (activePage === "STATUS") {
          html = `
            <span class="bounce-brand">${brand}</span>
            <span class="bounce-dash">-</span>
            <div class="${slideCls}">
              ${state.islandShowFps ? `<span class="island-chip"><span class="island-chip-val mono ${fpsHealthClass(state.liveFps)}">${state.liveFps}</span><span class="island-chip-unit">FPS</span></span>` : ""}
              ${state.islandShowPing ? `<span class="bounce-dash">-</span><span class="island-chip"><span class="island-chip-val mono ${pingHealthClass(state.livePing)}">${state.livePing}</span><span class="island-chip-unit">ms</span></span>` : ""}
              ${state.islandShowClock ? `<span class="bounce-dash">-</span><span class="island-chip"><span class="island-chip-val mono neutral">${formatNowClock()}</span></span>` : ""}
            </div>
            ${worldBtnsHtml}
          `;
        } else if (activePage === "NOW_PLAYING" && state.muoniumModInstalled) {
          html = `
            <span class="bounce-brand">♪</span>
            <div class="${slideCls}" style="font-size:11.5px;white-space:nowrap;">
              <span style="font-weight:700;">${esc(tr.title)}</span>
              <span class="bounce-dash">-</span>
              <span style="color:rgba(153,168,194,0.92);">${esc(tr.artist)}</span>
            </div>
            ${worldBtnsHtml}
          `;
        } else {
          html = `
            <span class="bounce-brand">RTS</span>
            <span class="bounce-dash">-</span>
            <div class="${slideCls}" style="font-size:11.5px;white-space:nowrap;">
              <span style="font-weight:700;">${state.worldMode ? B3D_HOTBAR[state.b3dHotbarIdx].name : (job ? `${job.name.split(" ")[0]} ×${job.count}` : "待机")}</span>
              <span class="bounce-dash">-</span>
              <span class="mono" style="color:#99FFBD;font-weight:700;">${state.worldMode ? `投${ps.totalCount}/拆${ds.queueLength}` : (job ? `${job.progress}%` : "就绪")}</span>
            </div>
            ${worldBtnsHtml}
          `;
        }
      } else if (style === "MUSIC_CAPSULE") {
        // Exact MusicCapsuleCard.ROW_HEIGHT = 26px: 18x18 rounded cover + single line + 6-bar spectrum!
        const isMusic = !notice && activePage === "NOW_PLAYING" && state.muoniumModInstalled;
        const cA = isMusic ? tr.colorA : (job ? job.color : "#64A8FF");
        const cB = isMusic ? tr.colorB : "#1E3A8A";
        const abbr = isMusic ? tr.abbr : (activePage === "STATUS" ? "F" : (job ? job.abbr : "GT"));
        const line = notice ? `${notice.title} · ${notice.value}` : isMusic ? `${tr.title} · ${tr.artist}` : activePage === "STATUS" ? `${state.liveFps} FPS · ${state.livePing} ms · ${formatNowClock()}` : (state.worldMode ? `${B3D_TOOL_LABELS[state.b3dTool]} · ${B3D_HOTBAR[state.b3dHotbarIdx].name}` : (job ? `${job.name} ×${job.count} · ${job.progress}%` : "GTNH-RTS 待机"));
        html = `
          <div style="width:18px;height:18px;border-radius:5px;flex-shrink:0;display:flex;align-items:center;justify-content:center;font-size:10px;font-weight:800;color:#fff;background:linear-gradient(145deg,${cA},${cB});">${abbr}</div>
          <div class="${slideCls}" style="font-size:11.5px;font-weight:650;white-space:nowrap;max-width:240px;overflow:hidden;text-overflow:ellipsis;">${esc(line)}</div>
          <div class="island-eq6 ${(isMusic ? state.musicPlaying : running) ? "" : "paused"}"><span></span><span></span><span></span><span></span><span></span><span></span></div>
          ${worldBtnsHtml}
        `;
      } else {
        // Exact LIQUID_GLASS (38px) / PILL (34px) / COMPACT (30px): Left circular icon plate + CONTENT_GAP(11px) + centered content!
        let plateHtml = "";
        let contentHtml = "";
        let showMicroBar = false;

        if (notice) {
          plateHtml = `<div class="island-plate"><div class="mp-glass-spinner" style="width:15px;height:15px;"></div></div>`;
          contentHtml = `
            <div class="${slideCls}">
              <div class="island-notice-stack">
                <span class="island-notice-title">${esc(notice.title)}</span>
                <span class="island-notice-val">${esc(notice.value)}</span>
              </div>
            </div>
          `;
        } else if (activePage === "STATUS") {
          // Exact DownloadDynamicIsland.renderAmbientIcon: shows circular album art in left plate when playing (or GT badge standalone)
          plateHtml = state.muoniumModInstalled
            ? `<div class="island-plate has-art"><div class="island-plate-art" style="background:linear-gradient(145deg,${tr.colorA},${tr.colorB});">${tr.abbr}</div></div>`
            : `<div class="island-plate">GT</div>`;
          contentHtml = `<div class="${slideCls}">${buildAmbientStatusChipsHtml(style === "COMPACT")}</div>`;
        } else if (activePage === "NOW_PLAYING" && state.muoniumModInstalled) {
          plateHtml = `<div class="island-plate has-art"><div class="island-plate-art" style="background:linear-gradient(145deg,${tr.colorA},${tr.colorB});">${tr.abbr}</div></div>`;
          contentHtml = `
            <div class="${slideCls}" style="gap:5px;max-width:230px;">
              <span style="font-size:12px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${esc(tr.title)}</span>
              ${style !== "COMPACT" ? `<span style="font-size:11px;color:rgba(153,168,194,0.92);white-space:nowrap;">· ${esc(tr.artist)}</span>` : ""}
            </div>
          `;
        } else {
          // Page: RTS_QUEUE — Left plate holds verbatim renderLiquidGlassSpinner when running!
          showMicroBar = running && !!job && !state.worldMode;
          plateHtml = running
            ? `<div class="island-plate"><div class="mp-glass-spinner" style="width:15px;height:15px;"></div></div>`
            : `<div class="island-plate has-art"><div class="island-plate-art" style="background:${job ? job.color : "#64A8FF"};">${job ? job.abbr : "GT"}</div></div>`;
          contentHtml = state.worldMode
            ? `<div class="${slideCls}" style="gap:6px;"><span class="mp-chip accent" style="height:19px;font-size:10px;">${B3D_TOOL_LABELS[state.b3dTool]}</span><span style="font-size:12px;font-weight:700;white-space:nowrap;">${B3D_HOTBAR[state.b3dHotbarIdx].name}</span><span class="mono" style="font-size:10.5px;color:rgba(153,168,194,0.92);">投${ps.totalCount}/拆${ds.queueLength}</span></div>`
            : `<div class="${slideCls}" style="gap:6px;"><span style="font-size:12px;font-weight:700;white-space:nowrap;">${job ? `${job.name.split(" ")[0]} ×${job.count}` : "GTNH-RTS"}</span><span class="mono" style="font-size:11.5px;color:#99FFBD;font-weight:700;">${job ? `${job.progress}%` : "就绪"}</span>${style !== "COMPACT" ? `<span style="font-size:10.5px;color:rgba(153,168,194,0.92);white-space:nowrap;">${running ? `${job ? job.parallel : 0}台并行` : "已暂停"}</span>` : ""}</div>`;
        }

        html = `
          ${showHueRim ? `<div class="island-hue-rim"></div>` : ""}
          ${showMarquee ? `<div class="island-marquee"></div>` : ""}
          ${plateHtml}
          ${contentHtml}
          ${worldBtnsHtml}
          ${showMicroBar ? `<div class="island-micro-bar"><div class="island-micro-bar-fill" style="width:${job.progress}%"></div></div>` : ""}
        `;
      }

      island.innerHTML = html;
      const nBtn = island.querySelector("#isl-nei-btn"), dBtn = island.querySelector("#isl-dash-btn");
      if (nBtn) nBtn.addEventListener("click", e => { e.stopPropagation(); toggleNei(); });
      if (dBtn) dBtn.addEventListener("click", e => { e.stopPropagation(); toggleWorldMode(false); });
    } else {
      // --- EXPANDED ISLAND: EXACT MusicCardLayout.java (344 x 152px, r=28px, 48px cover, 5-key transport!) ---
      const isMusicView = state.muoniumModInstalled && state.islandCardView === "MUSIC";
      const trPct = Math.round((state.musicPosSec / Math.max(1, tr.durationSec)) * 100);
      const jobPct = job ? job.progress : 0;

      island.innerHTML = isMusicView ? `
        <div class="mc-top">
          <div class="mc-cover" style="background:linear-gradient(145deg,${tr.colorA},${tr.colorB});">${tr.abbr}</div>
          <div class="mc-meta">
            <div class="mc-title">${esc(tr.title)}</div>
            <div class="mc-sub">${esc(tr.artist)} · Muonium v2.7.1</div>
          </div>
          <div class="mc-badge-col">
            <button class="mc-badge-btn active" data-cview="MUSIC" title="音乐卡片">♪</button>
            <button class="mc-badge-btn" data-cview="RTS" title="切换至 GTNH-RTS 任务卡片">⚙</button>
            <button class="mc-badge-btn" id="isl-close" title="收起">✕</button>
          </div>
        </div>
        <div class="mc-seek-row">
          <span class="mono">${formatSec(state.musicPosSec)}</span>
          <div class="mc-seek-track" id="mc-seek-m"><div class="mc-seek-fill" style="width:${trPct}%;"></div></div>
          <span class="mono">${formatSec(tr.durationSec)}</span>
        </div>
        <div class="mc-controls">
          <button class="mc-ctrl ${tr.liked ? "liked" : ""}" id="mc-like" title="喜欢">${tr.liked ? "♥" : "♡"}</button>
          <button class="mc-ctrl" id="mc-prev" title="上一首">⏮</button>
          <button class="mc-play-disc" id="mc-play" title="播放/暂停">${state.musicPlaying ? "⏸" : "▶"}</button>
          <button class="mc-ctrl" id="mc-next" title="下一首">⏭</button>
          <button class="mc-ctrl" id="mc-rot" title="${state.islandRotate && !state.islandLockedPage ? "轮播中：点击切下一页" : "恢复自动轮播"}">${state.islandRotate && !state.islandLockedPage ? "⟳" : "⏸"}</button>
        </div>
        <div class="mc-telemetry-foot">
          ${buildAmbientStatusChipsHtml(false)}
          <span class="mono">${bp.skiaMs}</span>
        </div>
      ` : `
        <div class="mc-top">
          <div class="mc-cover" style="background:linear-gradient(145deg,${job ? job.color : "#38BDF8"},#1D4ED8);">${job ? job.abbr : "GT"}</div>
          <div class="mc-meta">
            <div class="mc-title">${state.worldMode ? `3D · ${B3D_HOTBAR[state.b3dHotbarIdx].name}` : (job ? `${job.name} ×${job.count}` : "GTNH-RTS 待机")}</div>
            <div class="mc-sub">投影 ${ps.totalCount} · 安全拆 ${ds.queueLength} · AI ${API.ai().getActivePhase()}</div>
          </div>
          <div class="mc-badge-col">
            ${state.muoniumModInstalled ? `<button class="mc-badge-btn" data-cview="MUSIC" title="切换至 Muonium 音乐卡片">♪</button>` : ""}
            <button class="mc-badge-btn active" data-cview="RTS" title="GTNH-RTS 任务卡片">⚙</button>
            <button class="mc-badge-btn" id="isl-close" title="收起">✕</button>
          </div>
        </div>
        <div class="mc-seek-row">
          <span class="mono">${jobPct}%</span>
          <div class="mc-seek-track" id="mc-seek-r"><div class="mc-seek-fill" style="width:${jobPct}%;background:linear-gradient(90deg,var(--mp-accent),#99FFBD);"></div></div>
          <span class="mono">${job ? job.eta : "就绪"}</span>
        </div>
        <div class="mc-controls">
          <button class="mc-ctrl" id="mc-r-resume" title="断点续做">↺</button>
          <button class="mc-ctrl" id="mc-r-world" title="${state.worldMode ? "返回主控制台" : "进入 3D 建造"}">${state.worldMode ? "⊞" : "◫"}</button>
          <button class="mc-play-disc" id="mc-r-play" title="启停队列">${running ? "⏸" : "▶"}</button>
          <button class="mc-ctrl danger" id="mc-r-stop" title="一键急停 [P]">■</button>
          <button class="mc-ctrl" id="mc-rot" title="切换自动轮播">${state.islandRotate && !state.islandLockedPage ? "⟳" : "⏸"}</button>
        </div>
        <div class="mc-telemetry-foot">
          ${buildAmbientStatusChipsHtml(false)}
          <span class="mono">${state.muoniumModInstalled ? "Mixin 三态" : "独立二态"}</span>
        </div>
      `;

      island.querySelector("#isl-close").addEventListener("click", e => { e.stopPropagation(); state.islandExpanded = false; renderIsland(); pulseIslandSpring(0.94); });
      island.querySelectorAll("[data-cview]").forEach(b => b.addEventListener("click", e => { e.stopPropagation(); state.islandCardView = b.dataset.cview; renderIsland(); pulseIslandSpring(0.96); }));
      const rotBtn = island.querySelector("#mc-rot");
      if (rotBtn) rotBtn.addEventListener("click", e => {
        e.stopPropagation();
        if (state.islandRotate && !state.islandLockedPage) { state.islandRotate = false; state.islandLockedPage = activePage; toast("已锁定当前灵动岛页面"); }
        else { state.islandRotate = true; state.islandLockedPage = null; toast("已开启灵动岛自动轮播"); }
        renderIsland();
      });

      if (isMusicView) {
        island.querySelector("#mc-like").addEventListener("click", e => { e.stopPropagation(); tr.liked = !tr.liked; renderIsland(); });
        island.querySelector("#mc-prev").addEventListener("click", e => { e.stopPropagation(); stepMusicTrack(-1); });
        island.querySelector("#mc-play").addEventListener("click", e => { e.stopPropagation(); state.musicPlaying = !state.musicPlaying; renderIsland(); });
        island.querySelector("#mc-next").addEventListener("click", e => { e.stopPropagation(); stepMusicTrack(1); });
        island.querySelector("#mc-seek-m").addEventListener("click", e => {
          e.stopPropagation();
          const r = e.currentTarget.getBoundingClientRect();
          state.musicPosSec = Math.round(Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)) * tr.durationSec);
          renderIsland();
        });
      } else {
        island.querySelector("#mc-r-resume").addEventListener("click", e => { e.stopPropagation(); toast(API.resumeInterruptedJob()); syncGlobalBars(); });
        island.querySelector("#mc-r-world").addEventListener("click", e => { e.stopPropagation(); state.islandExpanded = false; toggleWorldMode(!state.worldMode); });
        island.querySelector("#mc-r-play").addEventListener("click", e => {
          e.stopPropagation();
          if (API.crafting().isRunningQueue()) toast(API.stopAll());
          else toast(API.crafting().startQueueAll());
          syncGlobalBars();
        });
        island.querySelector("#mc-r-stop").addEventListener("click", e => { e.stopPropagation(); toast(API.stopAll()); syncGlobalBars(); });
        island.querySelector("#mc-seek-r").addEventListener("click", e => {
          e.stopPropagation();
          if (job) {
            const r = e.currentTarget.getBoundingClientRect();
            job.progress = Math.max(5, Math.min(100, Math.round(((e.clientX - r.left) / r.width) * 100)));
            syncGlobalBars();
          }
        });
      }
    }
  }

  function startIslandTicker() {
    setInterval(() => {
      const bp = BACKEND_PROFILES[state.backendProfile] || BACKEND_PROFILES.sdl_gpu;
      state.liveFps = Math.max(12, bp.baseFps + Math.round((Math.random() - 0.48) * bp.jitter));
      state.livePing = Math.max(8, bp.ping + Math.round((Math.random() - 0.5) * 6));

      if (state.muoniumModInstalled && state.musicPlaying) {
        const tr = getCurrentTrack();
        state.musicPosSec += 0.5;
        if (state.musicPosSec >= tr.durationSec) { state.musicIdx = (state.musicIdx + 1) % MUONIUM_TRACKS.length; state.musicPosSec = 0; }
      }

      const now = performance.now();
      let needRender = false;
      if (state.islandNotice && now >= state.islandNotice.expiresAt) {
        state.islandNotice = null;
        state.islandPageChangedAt = now;
        needRender = true;
      }

      if (!state.islandExpanded && !state.islandNotice && state.islandRotate && !state.islandLockedPage) {
        const pages = getAvailableIslandPages();
        const curDurMs = (state.islandDurations[state.islandActivePage] || 5.0) * 1000;
        if (pages.length > 1 && (now - state.islandPageChangedAt) >= curDurMs) {
          state.islandActivePage = pages[(pages.indexOf(state.islandActivePage) + 1) % pages.length];
          state.islandPageChangedAt = now;
          pulseIslandSpring(0.96);
          needRender = true;
        }
      }

      if (needRender || state.islandExpanded || (!state.islandNotice && state.islandActivePage === "STATUS")) {
        renderIsland();
      }
    }, 500);
  }

  // ======================== 3D Building & Safe 1x1 Demolition Spatial Workspace ========================
  function toggleWorldMode(next) {
    state.worldMode = next != null ? next : !state.worldMode;
    document.body.classList.toggle("world-mode", state.worldMode);
    if (state.worldMode) {
      state.queuePopoverOpen = false;
      document.getElementById("mp-queue-popover").classList.remove("open");
      state.islandActivePage = "RTS_QUEUE";
      state.islandPageChangedAt = performance.now();
      renderB3dAll();
    } else {
      state.b3dCompassOpen = false;
      document.getElementById("b3d-compass-pop").classList.remove("open");
    }
    renderIsland();
    pulseIslandSpring(0.93);
  }

  function toggleNei() {
    state.showNei = !state.showNei;
    document.getElementById("viewport-frame").classList.toggle("show-nei", state.showNei);
    document.body.classList.toggle("b3d-nei", state.showNei);
    document.getElementById("header-nei-btn").classList.toggle("active", state.showNei);
    renderIsland();
    toast(state.showNei ? "已开启 GTNH 2.9.0 NEI 两侧与底部 26px 留空保护区" : "已隐藏 NEI 侧栏");
  }

  // ======================== Unified Original rtsbuilding 3D Cuboid (Point A -> B + 6-Axis Handles) ========================
  function isCuboidModeActive() {
    if (state.b3dTool === "region") return true;
    if (state.b3dTool === "blueprint" && state.b3dBpCapture) return true;
    if (state.b3dTool === "demolish" && state.b3dDemoMode === "BOX") return true;
    if (state.b3dTool === "culling" && state.b3dCullMode === "box") return true;
    return false;
  }

  function getCuboidConfig() {
    if (state.b3dTool === "blueprint" && state.b3dBpCapture) {
      return { color: "#38BDF8", title: "蓝图收集选区", confirmLabel: "✓ 保存为蓝图" };
    }
    if (state.b3dTool === "box") {
      const fills = { solid: "实心", hollow: "空心", walls: "墙面", floor: "地板", stairs: "阶梯", cylinder: "圆柱" };
      return { color: "#3B82F6", title: `范围建造 (${fills[state.b3dBoxFill] || "实心"})`, confirmLabel: "◫ 确认建造" };
    }
    if (state.b3dTool === "region") {
      const m = {
        whitelist: { color: "#22C55E", title: "白名单区域", confirmLabel: "✓ 保存白名单" },
        blacklist: { color: "#F43F5E", title: "黑名单屏蔽区", confirmLabel: "✓ 保存黑名单" },
        passive:   { color: "#F59E0B", title: "被动产线保护区", confirmLabel: "✓ 保存被动保护" }
      };
      return m[state.b3dRegionKind] || m.whitelist;
    }
    if (state.b3dTool === "demolish" && state.b3dDemoMode === "BOX") {
      return { color: "#FB7185", title: "安全 1x1 区域拆除", confirmLabel: "⛏ 加入拆除队列" };
    }
    return { color: "#A855F7", title: "RtsCullingBox 隐藏遮蔽区", confirmLabel: "👁 应用遮蔽" };
  }

  function getCuboidMetrics() {
    const c = state.b3dCuboid;
    if (!c || !c.a || !c.b) return null;
    const min = { x: Math.min(c.a.x, c.b.x), y: Math.min(c.a.y, c.b.y), z: Math.min(c.a.z, c.b.z) };
    const max = { x: Math.max(c.a.x, c.b.x), y: Math.max(c.a.y, c.b.y), z: Math.max(c.a.z, c.b.z) };
    const w = max.x - min.x + 1, h = max.y - min.y + 1, d = max.z - min.z + 1;
    return { min, max, w, h, d, vol: w * h * d, sizeText: `${w}×${h}×${d}` };
  }

  function resetCuboid() {
    state.b3dCuboid = { tool: state.b3dTool, a: null, b: null, screenA: null, screenB: null };
  }

  function seedDemoCuboid(silent) {
    const cx = Math.round(window.innerWidth * 0.48), cy = Math.round(window.innerHeight * 0.48);
    state.b3dCuboid = {
      tool: state.b3dTool,
      a: { x: 138, y: 64, z: -34 },
      b: { x: 145, y: 68, z: -27 },
      screenA: { x: cx - 105, y: cy - 60 },
      screenB: { x: cx + 105, y: cy + 60 }
    };
    renderB3dAll();
    if (!silent) toast("已显示 3D 长方体选区 (8×5×8 · 320格)：左键拉动红/绿/蓝面轴柄外扩，右键内缩，或点画布 A→B 重选");
  }

  function adjustCuboidFace(axis, edge, delta) {
    const m = getCuboidMetrics();
    if (!m) return;
    const nextMin = Object.assign({}, m.min), nextMax = Object.assign({}, m.max);
    if (edge === "min") nextMin[axis] = Math.min(nextMax[axis], nextMin[axis] + delta);
    else nextMax[axis] = Math.max(nextMin[axis], nextMax[axis] + delta);
    state.b3dCuboid.a = nextMin;
    state.b3dCuboid.b = nextMax;
    const sa = state.b3dCuboid.screenA, sb = state.b3dCuboid.screenB;
    if (sa && sb) {
      const left = Math.min(sa.x, sb.x), right = Math.max(sa.x, sb.x);
      const top = Math.min(sa.y, sb.y), bottom = Math.max(sa.y, sb.y);
      let nl = left, nr = right, nt = top, nb = bottom;
      const stepPx = 14 * delta;
      if (axis === "x") {
        if (edge === "min") nl = Math.max(96, Math.min(nr - 80, nl + stepPx));
        else nr = Math.min(window.innerWidth - 140, Math.max(nl + 80, nr + stepPx));
      } else if (axis === "y") {
        // +Y expands upward (smaller top), -Y expands downward (larger bottom)
        if (edge === "max") nt = Math.max(92, Math.min(nb - 58, nt - stepPx));
        else nb = Math.min(window.innerHeight - 175, Math.max(nt + 58, nb - stepPx));
      }
      state.b3dCuboid.screenA = { x: nl, y: nt };
      state.b3dCuboid.screenB = { x: nr, y: nb };
    }
    const nm = getCuboidMetrics();
    renderB3dAll();
    toast(`已调整长方体 ${edge === "max" ? "+" : "-"}${axis.toUpperCase()} 面 → ${nm.sizeText} (${nm.vol} 格)`);
  }

  function confirmCuboidAction() {
    const m = getCuboidMetrics();
    if (!m) { toast("请先在 3D 视口左键点击角点 A 和角点 B 框出长方体选区"); return; }
    const cx = Math.round(((state.b3dCuboid.screenA ? state.b3dCuboid.screenA.x : window.innerWidth / 2) + (state.b3dCuboid.screenB ? state.b3dCuboid.screenB.x : window.innerWidth / 2)) / 2);
    const cy = Math.round(((state.b3dCuboid.screenA ? state.b3dCuboid.screenA.y : window.innerHeight / 2) + (state.b3dCuboid.screenB ? state.b3dCuboid.screenB.y : window.innerHeight / 2)) / 2);

    if (state.b3dTool === "blueprint" && state.b3dBpCapture) {
      const name = state.b3dBpCaptureName.trim() || `3D 收集蓝图 #${API.blueprints().getAll().length + 1}`;
      toast(API.blueprints().captureNew(name, "3D收集", m.sizeText, m.vol));
      state.bpSelectedId = API.blueprints().getAll()[0].id;
      state.b3dBpCapture = false;
      state.b3dBpCaptureName = "";
      publishIslandNotice("蓝图收集完成", `${name} (${m.sizeText})`, "ok", 2200);
      resetCuboid();
      syncGlobalBars();
    } else if (state.b3dTool === "box") {
      const it = B3D_HOTBAR[state.b3dHotbarIdx];
      toast(API.projection().addProjection(m.min, it, API.projection().getStatus().placementFacing, `范围建造(${state.b3dBoxFill} ${m.sizeText})`));
      state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: cx, y: cy, abbr: it.abbr, color: it.color, label: `⊞${m.sizeText} ${it.name.slice(0, 5)}` });
      publishIslandNotice("范围建造投影已生成", `${it.name} · ${m.sizeText} (${m.vol}格)`, "ok", 2200);
      resetCuboid();
    } else if (state.b3dTool === "region") {
      const kindLbl = state.b3dRegionKind === "whitelist" ? "白名单" : state.b3dRegionKind === "blacklist" ? "黑名单" : "被动保护";
      const lbl = state.b3dRegionLabel.trim() || `3D ${kindLbl}区域`;
      toast(API.storage().addRegion(state.b3dRegionKind, lbl, m.min, m.max));
      state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: cx, y: cy, abbr: "区", color: getCuboidConfig().color, label: `${kindLbl} ${m.sizeText}` });
      publishIslandNotice(`已保存${kindLbl}区域`, `${lbl} · ${m.sizeText}`, "ok", 2200);
      state.b3dRegionLabel = "";
      resetCuboid();
    } else if (state.b3dTool === "demolish" && state.b3dDemoMode === "BOX") {
      toast(API.demolition().addBox(m.min, m.max, "3D 区域拆除"));
      state.b3dPins.push({ id: "pin" + Date.now(), kind: "demo", x: cx, y: cy, abbr: "拆", color: "#FB7185", label: `安全拆 ${m.sizeText} (${m.vol}格)` });
      publishIslandNotice("选区加入安全拆除", `${m.sizeText} (${m.vol}格 · 1x1)`, "warn", 2200);
      resetCuboid();
    } else if (state.b3dTool === "culling" && state.b3dCullMode === "box") {
      state.b3dCullingEnabled = true;
      toast(`已启用 RtsCullingBox 隐藏遮蔽区 (${m.sizeText})`);
    }
    renderB3dAll(); renderIsland();
  }

  function renderB3dAll() {
    renderB3dHotbar();
    renderB3dControls();
    renderB3dContextPill();
    renderB3dDrawer();
    renderB3dPins();
  }

  function renderB3dHotbar() {
    const bar = document.getElementById("b3d-hotbar");
    bar.innerHTML = B3D_HOTBAR.map((it, i) => {
      const isMb = isMultiblockItem(it);
      return `
        <button class="b3d-slot ${i === state.b3dHotbarIdx ? "active" : ""}" data-hb="${i}" title="[${i + 1}] ${it.name} (${isMb ? "多方块→自动全息建造" : "单方块→自动虚拟投影"})">
          <span class="b3d-slot-key mono">${i + 1}</span>
          ${isMb ? `<span class="b3d-slot-mode">全息</span>` : ""}
          <span class="mp-cover-sq" style="width:26px;height:26px;font-size:11px;border-radius:7px;background:linear-gradient(145deg,${it.color},rgba(10,16,28,0.85));">${it.abbr}</span>
          <span class="b3d-slot-cnt mono">${it.stock}</span>
        </button>
      `;
    }).join("");
    bar.querySelectorAll("[data-hb]").forEach(b => b.addEventListener("click", () => {
      state.b3dHotbarIdx = parseInt(b.dataset.hb, 10);
      const cur = B3D_HOTBAR[state.b3dHotbarIdx];
      renderB3dHotbar(); renderB3dContextPill(); renderSidebarPinned(); renderIsland();
      toast(`热键 [${state.b3dHotbarIdx + 1}] ${cur.name} · 自动匹配：${isMultiblockItem(cur) ? "StructureLib 全息多方块建造" : "单方块虚拟幽灵投影"}`);
    }));
  }

  function renderB3dControls() {
    const ps = API.projection().getStatus();
    const ds = API.demolition().getStatus();
    document.querySelectorAll("[data-btool]").forEach(b => b.classList.toggle("active", b.dataset.btool === state.b3dTool));
    const cullBadge = document.getElementById("b3d-cull-badge");
    if (cullBadge) {
      cullBadge.style.display = state.b3dCullingEnabled ? "inline-block" : "none";
      cullBadge.textContent = state.b3dCullMode === "y_slice" ? `Y${state.b3dCullY}` : "隐";
    }
    const cullBanner = document.getElementById("b3d-cull-banner");
    if (cullBanner) {
      cullBanner.classList.toggle("active", state.b3dCullingEnabled);
      const cm = getCuboidMetrics();
      const modeLbl = {
        y_slice: `隐藏 Y > ${state.b3dCullY} 上方遮挡层`,
        roof: "自动隐藏屋顶与天花板",
        shell: "透视外墙壳体 · 仅显内部机器",
        box: cm ? `RtsCullingBox 长方体裁剪 (${cm.sizeText})` : "RtsCullingBox 长方体裁剪（请拉框设定）"
      }[state.b3dCullMode] || "隐藏遮挡方块";
      cullBanner.textContent = `👁 隐藏遮蔽已开启 · ${modeLbl}`;
    }
    document.getElementById("b3d-facing-btn").textContent = `🧭 ${ps.placementFacing}`;
    document.querySelectorAll("[data-bface]").forEach(b => b.classList.toggle("active", b.dataset.bface === ps.placementFacing));
    const pBtn = document.getElementById("b3d-proj-toggle");
    pBtn.className = `mp-btn sm ${ps.projectionModeEnabled ? "primary" : ""}`;
    pBtn.textContent = `投影:${ps.projectionModeEnabled ? "开" : "关"}`;
    const aBtn = document.getElementById("b3d-auto-toggle");
    aBtn.className = `mp-btn sm ${ps.autoBuildEnabled ? "primary" : ""}`;
    aBtn.textContent = `⚡ 自建:${ps.autoBuildEnabled ? "开" : "关"}`;
    document.getElementById("b3d-ae2-toggle").className = `mp-btn sm ${ps.useAe2DirectPickBlock ? "primary" : ""}`;
    const camOn = API.world().isRtsCameraEnabled();
    const rtsBtn = document.getElementById("b3d-rts-cam-btn");
    rtsBtn.className = `mp-btn sm ${camOn ? "primary" : ""}`;
    rtsBtn.textContent = `俯视:${camOn ? "开" : "关"}`;
    document.getElementById("b3d-undo-cnt").textContent = String(state.b3dPins.length);
    document.getElementById("b3d-pl-cnt").textContent = String(API.planner().getAllLines().length);
    document.getElementById("b3d-proj-cnt").textContent = String(ps.totalCount);
    document.getElementById("b3d-demo-cnt").textContent = String(ds.queueLength);
    document.getElementById("b3d-trig-browse").classList.toggle("active", state.b3dDrawer === "browse");
    document.getElementById("b3d-trig-planner").classList.toggle("active", state.b3dDrawer === "planner");
    document.getElementById("b3d-trig-proj").classList.toggle("active", state.b3dDrawer === "proj");
    document.getElementById("b3d-trig-demo").classList.toggle("active", state.b3dDrawer === "demo");
  }

  function renderB3dContextPill() {
    const pill = document.getElementById("b3d-context-pill");
    const ds = API.demolition().getStatus();
    const ps = API.projection().getStatus();
    const bps = API.blueprints().getAll();
    const selBp = bps.find(b => b.id === state.bpSelectedId) || bps[0];
    const curItem = B3D_HOTBAR[state.b3dHotbarIdx];
    const isMb = isMultiblockItem(curItem);

    pill.classList.remove("multiline");

    if (state.b3dTool === "single") {
      // Auto-Match Projection Pill: Multiblock -> StructureLib Hologram | Single Block -> Virtual Ghost!
      pill.classList.add("visible");
      if (isMb) {
        pill.innerHTML = `
          <span class="mp-chip warn" style="height:21px;">❖ 自动匹配：多方块控制器</span>
          <span style="font-size:11.5px;font-weight:700;">${curItem.name} → StructureLib 全息自动建造</span>
          <button class="mp-btn sm ${ps.useStructureLibAutoBuild ? "primary" : ""}" id="ctx-sl-auto" style="height:22px;">放置自动全息:${ps.useStructureLibAutoBuild ? "开" : "关"}</button>
          <span class="mono" style="font-size:10.5px;">${state.b3dStructClicks}次</span>
          <input type="range" id="ctx-sl-cnt" min="16" max="256" step="16" value="${state.b3dStructClicks}" style="width:64px;" />
        `;
        pill.querySelector("#ctx-sl-auto").addEventListener("click", () => { toast(API.projection().setUseStructureLibAutoBuild(!ps.useStructureLibAutoBuild)); renderB3dContextPill(); });
        pill.querySelector("#ctx-sl-cnt").addEventListener("change", e => { state.b3dStructClicks = Number(e.target.value); renderB3dContextPill(); });
      } else {
        pill.innerHTML = `
          <span class="mp-chip accent" style="height:21px;">◫ 自动匹配：单方块</span>
          <span style="font-size:11.5px;font-weight:650;">${curItem.name} → 虚拟幽灵投影（选到多方块控制器时自动切换全息建造）</span>
        `;
      }
    } else if (state.b3dTool === "box") {
      pill.classList.add("visible");
      pill.innerHTML = `
        <span style="font-weight:700;">⊞ 区域形状</span>
        ${[["solid","实心"],["hollow","空心"],["walls","墙面"],["floor","地板"],["stairs","阶梯"],["cylinder","圆柱"]].map(([k, l]) => `<button class="mp-btn sm ${state.b3dBoxFill === k ? "primary" : ""}" style="height:23px;" data-bfill="${k}">${l}</button>`).join("")}
      `;
      pill.querySelectorAll("[data-bfill]").forEach(b => b.addEventListener("click", () => { state.b3dBoxFill = b.dataset.bfill; renderB3dContextPill(); }));
    } else if (state.b3dTool === "culling") {
      // Occlusion Culling Capsule (Replaces manual StructureLib slot!)
      const m = getCuboidMetrics();
      pill.classList.add("visible", "multiline");
      pill.innerHTML = `
        <div class="b3d-ctx-row">
          <span style="font-weight:700;">👁 隐藏遮蔽 / 透视切片 (CullingWindow)</span>
          <button class="mp-btn sm ${state.b3dCullingEnabled ? "primary" : ""}" id="ctx-cull-tog" style="height:23px;">遮蔽隐藏：${state.b3dCullingEnabled ? "已开启" : "已关闭"}</button>
          <button class="mp-btn sm" id="ctx-cull-reset" style="height:23px;">恢复全部可见</button>
        </div>
        <div class="b3d-ctx-row">
          ${[["y_slice","按 Y 层切片"],["roof","隐藏屋顶天花板"],["shell","透视外墙仅显机器"],["box","区域裁剪 (RtsCullingBox)"]].map(([k, l]) => `<button class="mp-btn sm ${state.b3dCullMode === k ? "primary" : ""}" style="height:22px;padding:0 9px;" data-cmode="${k}">${l}</button>`).join("")}
          ${state.b3dCullMode === "y_slice" ? `<span class="mono" style="font-size:11px;margin-left:4px;">Y ≤ ${state.b3dCullY}</span><input type="range" id="ctx-cully" min="32" max="128" value="${state.b3dCullY}" style="width:84px;" />` : ""}
          ${state.b3dCullMode === "box" ? (m ? `<span class="mp-chip accent mono" style="height:21px;">${m.sizeText}</span><button class="mp-btn sm primary" id="ctx-cuboid-ok" style="height:22px;">✓ 应用</button><button class="mp-btn sm" id="ctx-cuboid-clr" style="height:22px;">重选</button>` : `<button class="mp-btn sm" id="ctx-cuboid-demo" style="height:22px;">显示选区</button>`) : ""}
        </div>
      `;
      pill.querySelector("#ctx-cull-tog").addEventListener("click", () => {
        state.b3dCullingEnabled = !state.b3dCullingEnabled;
        renderB3dControls(); renderB3dContextPill();
        toast(state.b3dCullingEnabled ? `已开启隐藏遮蔽` : "已关闭隐藏遮蔽，恢复全部方块渲染");
      });
      pill.querySelector("#ctx-cull-reset").addEventListener("click", () => { state.b3dCullingEnabled = false; resetCuboid(); renderB3dAll(); toast("已恢复全部方块可见"); });
      pill.querySelectorAll("[data-cmode]").forEach(b => b.addEventListener("click", () => {
        state.b3dCullMode = b.dataset.cmode;
        state.b3dCullingEnabled = true;
        if (state.b3dCullMode === "box") seedDemoCuboid(true);
        else renderB3dAll();
      }));
      const cy = pill.querySelector("#ctx-cully");
      if (cy) cy.addEventListener("input", e => { state.b3dCullY = Number(e.target.value); state.b3dCullingEnabled = true; renderB3dControls(); renderB3dContextPill(); });
      const okBtn = pill.querySelector("#ctx-cuboid-ok"), clrBtn = pill.querySelector("#ctx-cuboid-clr"), demoBtn = pill.querySelector("#ctx-cuboid-demo");
      if (okBtn) okBtn.addEventListener("click", confirmCuboidAction);
      if (clrBtn) clrBtn.addEventListener("click", () => { resetCuboid(); renderB3dAll(); });
      if (demoBtn) demoBtn.addEventListener("click", () => seedDemoCuboid(false));
    } else if (state.b3dTool === "blueprint") {
      if (state.b3dBpCapture) {
        const m = getCuboidMetrics();
        pill.classList.add("visible");
        pill.innerHTML = `
          <span style="font-weight:700;color:#38BDF8;">⬚ 蓝图收集</span>
          <input class="mp-input" id="ctx-bp-capname" value="${esc(state.b3dBpCaptureName)}" placeholder="新蓝图名称（选填）" style="height:24px;width:136px;padding:0 8px;font-size:11px;" />
          ${m ? `
            <span class="mp-chip accent mono" style="height:21px;">${m.sizeText} · ${m.vol}格</span>
            <button class="mp-btn sm primary" id="ctx-cuboid-ok" style="height:23px;">✓ 保存为蓝图</button>
            <button class="mp-btn sm" id="ctx-cuboid-clr" style="height:23px;">重选</button>
          ` : `
            <span style="font-size:11px;color:var(--mp-muted);">${state.b3dCuboid.a ? "已定角点 A，点击世界选对角点 B" : "点击世界两点 A→B 框出收集区域"}</span>
            <button class="mp-btn sm" id="ctx-cuboid-demo" style="height:23px;">显示选区</button>
          `}
          <button class="mp-btn sm" id="ctx-bp-cap-exit" style="height:23px;">返回摆放</button>
        `;
        pill.querySelector("#ctx-bp-capname").addEventListener("input", e => { state.b3dBpCaptureName = e.target.value; });
        const okBtn = pill.querySelector("#ctx-cuboid-ok"), clrBtn = pill.querySelector("#ctx-cuboid-clr"), demoBtn = pill.querySelector("#ctx-cuboid-demo");
        if (okBtn) okBtn.addEventListener("click", confirmCuboidAction);
        if (clrBtn) clrBtn.addEventListener("click", () => { resetCuboid(); renderB3dAll(); });
        if (demoBtn) demoBtn.addEventListener("click", () => seedDemoCuboid(false));
        pill.querySelector("#ctx-bp-cap-exit").addEventListener("click", () => { state.b3dBpCapture = false; resetCuboid(); renderB3dAll(); });
      } else {
        const bpIdx = Math.max(0, bps.findIndex(b => selBp && b.id === selBp.id));
        pill.classList.add("visible");
        pill.innerHTML = `
          <span style="font-weight:700;">▤ 蓝图</span>
          <button class="mp-btn sm" id="ctx-bp-prev" style="height:23px;padding:0 7px;" title="上一个蓝图">‹</button>
          <select class="mp-input" id="ctx-bp-sel" style="height:24px;width:176px;padding:0 8px;font-size:11px;">
            ${bps.map(b => `<option value="${b.id}" ${selBp && selBp.id === b.id ? "selected" : ""}>${esc(b.name)} (${b.size})</option>`).join("")}
          </select>
          <button class="mp-btn sm" id="ctx-bp-next" style="height:23px;padding:0 7px;" title="下一个蓝图">›</button>
          <button class="mp-btn sm" id="ctx-bp-rot" style="height:23px;">↻ ${selBp ? selBp.rotation : 0}°</button>
          <button class="mp-btn sm ${selBp && selBp.mirrored ? "primary" : ""}" id="ctx-bp-mir" style="height:23px;">⇄ 镜像</button>
          <button class="mp-btn sm ${state.b3dDrawer === "blueprint" ? "primary" : ""}" id="ctx-bp-lib" style="height:23px;">📂 蓝图库</button>
          <button class="mp-btn sm" id="ctx-bp-cap" style="height:23px;">⬚ 收集蓝图</button>
          <button class="mp-btn sm primary" id="ctx-bp-place" style="height:23px;">◫ 放置</button>
        `;
        const pickBp = idx => {
          if (!bps.length) return;
          const target = bps[(idx + bps.length) % bps.length];
          state.bpSelectedId = target.id;
          renderB3dContextPill();
          if (state.b3dDrawer === "blueprint") renderB3dDrawer();
          toast(`已切换蓝图：${target.name} (${target.size}, ${target.blocks}格)`);
        };
        pill.querySelector("#ctx-bp-prev").addEventListener("click", () => pickBp(bpIdx - 1));
        pill.querySelector("#ctx-bp-next").addEventListener("click", () => pickBp(bpIdx + 1));
        pill.querySelector("#ctx-bp-sel").addEventListener("change", e => {
          state.bpSelectedId = e.target.value;
          renderB3dContextPill();
          if (state.b3dDrawer === "blueprint") renderB3dDrawer();
          const cur = bps.find(x => x.id === state.bpSelectedId);
          if (cur) toast(`已切换蓝图：${cur.name} (${cur.size})`);
        });
        pill.querySelector("#ctx-bp-rot").addEventListener("click", () => { if (selBp) toast(API.blueprints().rotate(selBp.id)); renderB3dContextPill(); if (state.b3dDrawer === "blueprint") renderB3dDrawer(); });
        pill.querySelector("#ctx-bp-mir").addEventListener("click", () => { if (selBp) toast(API.blueprints().toggleMirror(selBp.id)); renderB3dContextPill(); if (state.b3dDrawer === "blueprint") renderB3dDrawer(); });
        pill.querySelector("#ctx-bp-lib").addEventListener("click", () => { state.b3dDrawer = state.b3dDrawer === "blueprint" ? null : "blueprint"; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
        pill.querySelector("#ctx-bp-cap").addEventListener("click", () => {
          state.b3dBpCapture = true;
          seedDemoCuboid(true);
          toast("已开启蓝图收集（长方体选区）：拉动六面轴柄或点击两点 A→B 调整收集范围，再点保存为蓝图");
        });
        pill.querySelector("#ctx-bp-place").addEventListener("click", () => { if (selBp) toast(API.blueprints().placeAsProjections(selBp.id)); renderB3dAll(); });
      }
    } else if (state.b3dTool === "demolish") {
      const m = state.b3dDemoMode === "BOX" ? getCuboidMetrics() : null;
      pill.classList.add("visible");
      pill.innerHTML = `
        <span style="font-weight:700;color:#FB7185;">⛏ 安全 1x1 拆除</span>
        ${[["SINGLE","单格入队"],["BOX","区域拆除"],["CONNECTED","同类连锁"],["INSTANT","立即单拆"]].map(([k, l]) => `<button class="mp-btn sm ${state.b3dDemoMode === k ? "primary" : ""}" style="height:23px;" data-dmode="${k}">${l}</button>`).join("")}
        ${state.b3dDemoMode === "BOX" ? (m ? `<span class="mp-chip err mono" style="height:21px;">${m.sizeText}</span><button class="mp-btn sm primary" id="ctx-cuboid-ok" style="height:23px;">⛏ 入队</button><button class="mp-btn sm" id="ctx-cuboid-clr" style="height:23px;">重选</button>` : `<button class="mp-btn sm" id="ctx-cuboid-demo" style="height:23px;">显示选区</button>`) : ""}
        <button class="mp-btn sm ${ds.avoidAoETools ? "primary" : ""}" id="ctx-no-aoe" style="height:23px;">防3x3:${ds.avoidAoETools ? "开" : "关"}</button>
        <span class="mono" style="font-size:11px;">冷${ds.postBreakCooldownTicks}t</span>
        <input type="range" id="ctx-cd" min="0" max="10" value="${ds.postBreakCooldownTicks}" style="width:58px;" />
      `;
      pill.querySelectorAll("[data-dmode]").forEach(b => b.addEventListener("click", () => {
        state.b3dDemoMode = b.dataset.dmode;
        if (state.b3dDemoMode === "BOX") seedDemoCuboid(true);
        else { resetCuboid(); renderB3dAll(); }
      }));
      pill.querySelector("#ctx-no-aoe").addEventListener("click", () => { toast(API.demolition().setAvoidAoETools(!ds.avoidAoETools)); renderB3dContextPill(); });
      pill.querySelector("#ctx-cd").addEventListener("change", e => { toast(API.demolition().setPostBreakCooldownTicks(Number(e.target.value))); renderB3dContextPill(); });
      const okBtn = pill.querySelector("#ctx-cuboid-ok"), clrBtn = pill.querySelector("#ctx-cuboid-clr"), demoBtn = pill.querySelector("#ctx-cuboid-demo");
      if (okBtn) okBtn.addEventListener("click", confirmCuboidAction);
      if (clrBtn) clrBtn.addEventListener("click", () => { resetCuboid(); renderB3dAll(); });
      if (demoBtn) demoBtn.addEventListener("click", () => seedDemoCuboid(false));
    } else if (state.b3dTool === "wrench") {
      pill.classList.add("visible");
      pill.innerHTML = `
        <span style="font-weight:700;">🔧 格雷扳手面</span>
        ${["NORTH","EAST","SOUTH","WEST","UP","DOWN"].map(s => `<button class="mp-btn sm ${state.b3dWrenchSide === s ? "primary" : ""}" style="height:23px;" data-wside="${s}">${s}</button>`).join("")}
      `;
      pill.querySelectorAll("[data-wside]").forEach(b => b.addEventListener("click", () => { state.b3dWrenchSide = b.dataset.wside; renderB3dContextPill(); }));
    } else if (state.b3dTool === "region") {
      const m = getCuboidMetrics();
      pill.classList.add("visible");
      pill.innerHTML = `
        <span style="font-weight:700;">⬚ 区域名单</span>
        ${[["whitelist","白名单大区"],["blacklist","黑名单屏蔽"],["passive","被动产线保护"]].map(([k, l]) => `<button class="mp-btn sm ${state.b3dRegionKind === k ? "primary" : ""}" style="height:23px;" data-rkind="${k}">${l}</button>`).join("")}
        <input class="mp-input" id="ctx-reg-lbl" value="${esc(state.b3dRegionLabel)}" placeholder="备注名（选填）" style="height:24px;width:118px;padding:0 8px;font-size:11px;" />
        ${m ? `
          <span class="mp-chip accent mono" style="height:21px;">${m.sizeText}</span>
          <button class="mp-btn sm primary" id="ctx-cuboid-ok" style="height:23px;">✓ 保存区域</button>
          <button class="mp-btn sm" id="ctx-cuboid-clr" style="height:23px;">重选</button>
        ` : `
          <span style="font-size:11px;color:var(--mp-muted);">${state.b3dCuboid.a ? "已定角点 A，点击选角点 B" : "点击两点 A→B 框出区域"}</span>
          <button class="mp-btn sm" id="ctx-cuboid-demo" style="height:23px;">显示选区</button>
        `}
      `;
      pill.querySelectorAll("[data-rkind]").forEach(b => b.addEventListener("click", () => { state.b3dRegionKind = b.dataset.rkind; renderB3dContextPill(); renderB3dPins(); }));
      pill.querySelector("#ctx-reg-lbl").addEventListener("input", e => { state.b3dRegionLabel = e.target.value; });
      const okBtn = pill.querySelector("#ctx-cuboid-ok"), clrBtn = pill.querySelector("#ctx-cuboid-clr"), demoBtn = pill.querySelector("#ctx-cuboid-demo");
      if (okBtn) okBtn.addEventListener("click", confirmCuboidAction);
      if (clrBtn) clrBtn.addEventListener("click", () => { resetCuboid(); renderB3dAll(); });
      if (demoBtn) demoBtn.addEventListener("click", () => seedDemoCuboid(false));
    } else if (state.b3dTool === "nav") {
      pill.classList.add("visible");
      pill.innerHTML = `
        <span style="font-weight:700;">◎ 寻路与交互</span>
        <button class="mp-btn sm ${state.b3dNavAction === "walk" ? "primary" : ""}" style="height:23px;" data-nact="walk">Baritone 寻路</button>
        <button class="mp-btn sm ${state.b3dNavAction === "use" ? "primary" : ""}" style="height:23px;" data-nact="use">右键交互 (useItemOnBlock)</button>
      `;
      pill.querySelectorAll("[data-nact]").forEach(b => b.addEventListener("click", () => { state.b3dNavAction = b.dataset.nact; renderB3dContextPill(); }));
    } else {
      pill.classList.remove("visible");
    }
  }

  function renderB3dDrawer() {
    const drawer = document.getElementById("b3d-right-drawer");
    drawer.classList.toggle("open", !!state.b3dDrawer);
    if (!state.b3dDrawer) return;

    if (state.b3dDrawer === "browse") {
      const items = API.crafting().searchItems(state.b3dBrowseQuery, 16);
      drawer.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center;">
          <div><div style="font-size:14px;font-weight:700;">选材与关联存储</div><div style="font-size:10.5px;color:var(--mp-muted);">点击装入当前热键槽 [${state.b3dHotbarIdx + 1}] · 支持下单合成</div></div>
          <button class="mp-icon-btn" id="dr-close" style="width:28px;height:28px;">✕</button>
        </div>
        <input class="mp-input" id="dr-bq" value="${esc(state.b3dBrowseQuery)}" placeholder="搜索方块、机器、管道..." />
        <div class="mp-list" style="flex:1;overflow-y:auto;">
          ${items.map(it => `
            <div class="mp-track-row" style="min-height:44px;padding:5px 8px;" data-bpick="${esc(it.key)}">
              <div class="mp-cover-sq" style="width:26px;height:26px;font-size:10.5px;background:${it.color};">${it.abbr}</div>
              <div class="mp-track-main">
                <div style="font-size:11.5px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${it.name}</div>
                <div class="mono" style="font-size:10px;color:var(--mp-muted);">${it.tier} · 库存 ${it.stock}</div>
              </div>
              <button class="mp-btn sm" style="height:22px;padding:0 7px;font-size:10px;" data-bcraft="${esc(it.key)}">+合成</button>
            </div>
          `).join("")}
        </div>
      `;
      drawer.querySelector("#dr-close").addEventListener("click", () => { state.b3dDrawer = null; renderB3dControls(); renderB3dDrawer(); });
      drawer.querySelector("#dr-bq").addEventListener("input", e => { state.b3dBrowseQuery = e.target.value; renderB3dDrawer(); });
      drawer.querySelectorAll("[data-bpick]").forEach(r => r.addEventListener("click", () => {
        const hit = items.find(x => x.key === r.dataset.bpick);
        if (hit) {
          B3D_HOTBAR[state.b3dHotbarIdx] = { key: hit.key, name: hit.name, abbr: hit.abbr, tier: hit.tier, color: hit.color, stock: hit.stock, kind: isMultiblockItem(hit.name) ? "MULTIBLOCK" : "SINGLE" };
          renderB3dHotbar(); renderB3dContextPill(); renderSidebarPinned(); renderIsland();
          toast(`已将「${hit.name}」装入热键槽 [${state.b3dHotbarIdx + 1}] (${isMultiblockItem(hit.name) ? "自动全息" : "自动虚影"})`);
        }
      }));
      drawer.querySelectorAll("[data-bcraft]").forEach(b => b.addEventListener("click", e => {
        e.stopPropagation();
        toast(API.crafting().addToQueue(b.dataset.bcraft, 4));
        syncGlobalBars();
      }));
    } else if (state.b3dDrawer === "blueprint") {
      const bpApi = API.blueprints();
      const bps = bpApi.getAll().filter(b => !state.bpSearch || b.name.toLowerCase().includes(state.bpSearch.toLowerCase()) || b.category.includes(state.bpSearch));
      const selBp = bps.find(b => b.id === state.bpSelectedId) || bps[0];
      drawer.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center;">
          <div><div style="font-size:14px;font-weight:700;">▤ 蓝图库切换与清点 (${bpApi.getAll().length})</div><div style="font-size:10.5px;color:var(--mp-muted);">点击即刻切换当前摆放蓝图 · 支持缺料补单</div></div>
          <button class="mp-icon-btn" id="dr-close" style="width:28px;height:28px;">✕</button>
        </div>
        <input class="mp-input" id="dr-bpq" value="${esc(state.bpSearch)}" placeholder="按名称/分类搜索蓝图..." />
        <div class="mp-list" style="max-height:175px;overflow-y:auto;">
          ${bps.length ? bps.map(b => `
            <div class="mp-track-row ${selBp && selBp.id === b.id ? "selected" : ""}" style="min-height:42px;padding:4px 8px;" data-drbp="${b.id}">
              <div class="mp-cover-sq" style="width:24px;height:24px;font-size:10px;background:${b.color};">蓝</div>
              <div class="mp-track-main">
                <div style="font-size:11.5px;font-weight:650;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${b.name}</div>
                <div class="mono" style="font-size:9.5px;color:var(--mp-muted);">${b.size} · ${b.blocks}格 · ${b.rotation}°</div>
              </div>
              ${tierBadge(b.tier)}
            </div>
          `).join("") : `<div style="font-size:11.5px;color:var(--mp-muted);padding:12px 6px;text-align:center;">未匹配到蓝图</div>`}
        </div>
        ${selBp ? `
          <div style="font-size:10.5px;color:var(--mp-muted);border-top:1px solid color-mix(in srgb,var(--mp-border) 22%,transparent);padding-top:6px;">材料清点 (${selBp.name.slice(0, 12)})：</div>
          <div class="mp-list" style="flex:1;overflow-y:auto;">
            ${selBp.materials.map(m => `
              <div class="mp-track-row" style="min-height:32px;padding:3px 7px;">
                <div style="font-size:11px;flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${m.name}</div>
                <span class="mp-chip ${m.stock >= m.need ? "ok" : "err"} mono" style="height:18px;font-size:9.5px;">${m.stock}/${m.need}</span>
              </div>
            `).join("")}
          </div>
          <div style="display:flex;gap:6px;">
            <button class="mp-btn sm primary" style="flex:1;" id="dr-bp-place">◫ 放置虚影</button>
            <button class="mp-btn sm" style="flex:1;" id="dr-bp-miss">+ 缺料补单</button>
          </div>
        ` : ""}
      `;
      drawer.querySelector("#dr-close").addEventListener("click", () => { state.b3dDrawer = null; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
      drawer.querySelector("#dr-bpq").addEventListener("input", e => {
        const pos = e.target.selectionStart;
        state.bpSearch = e.target.value;
        renderB3dDrawer();
        const nextInp = drawer.querySelector("#dr-bpq");
        if (nextInp) { nextInp.focus(); nextInp.setSelectionRange(pos, pos); }
      });
      drawer.querySelectorAll("[data-drbp]").forEach(r => r.addEventListener("click", () => {
        state.bpSelectedId = r.dataset.drbp;
        renderB3dContextPill(); renderB3dDrawer();
        const hit = bps.find(x => x.id === state.bpSelectedId);
        if (hit) toast(`已切换蓝图：${hit.name}`);
      }));
      if (selBp) {
        drawer.querySelector("#dr-bp-place").addEventListener("click", () => { toast(bpApi.placeAsProjections(selBp.id)); renderB3dAll(); });
        drawer.querySelector("#dr-bp-miss").addEventListener("click", () => { toast(bpApi.orderMissingMaterials(selBp.id)); syncGlobalBars(); });
      }
    } else if (state.b3dDrawer === "planner") {
      const plApi = API.planner();
      const lines = plApi.getAllLines();
      const sel = lines.find(l => l.id === state.b3dPlannerId) || lines[0];
      drawer.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center;">
          <div><div style="font-size:14px;font-weight:700;">📐 Planner 产线设计投影</div><div style="font-size:10.5px;color:var(--mp-muted);">RtsPlannerLinePanel · 多方块自动全息 / 单机自动虚影</div></div>
          <button class="mp-icon-btn" id="dr-close" style="width:28px;height:28px;">✕</button>
        </div>
        <div style="display:flex;gap:5px;flex-wrap:wrap;">
          ${lines.map(l => `<button class="mp-btn sm ${sel && sel.id === l.id ? "primary" : ""}" style="height:24px;font-size:10.5px;" data-bplsel="${l.id}">${l.name.replace("GTNH Planner · ", "").slice(0, 10)}</button>`).join("")}
          <button class="mp-btn sm" id="dr-pl-imp" style="height:24px;font-size:10.5px;">⬇ 导入</button>
        </div>
        ${sel ? `
          <div style="font-size:11px;color:var(--mp-muted);">${sel.targetOutput} · <span class="mono" style="color:var(--mp-accent);">${sel.euPerTick} EU/t</span></div>
          <div class="mp-list" style="flex:1;overflow-y:auto;">
            ${sel.steps.map((s, idx) => {
              const mb = isMultiblockItem(s.machine);
              return `
                <div class="mp-track-row" style="min-height:46px;padding:5px 8px;" data-plhot="${idx}">
                  <div class="mp-cover-sq" style="width:26px;height:26px;font-size:10.5px;background:${mb ? "#F59E0B" : "#38BDF8"};">${mb ? "全" : "机"}</div>
                  <div class="mp-track-main">
                    <div style="font-size:11.5px;font-weight:650;display:flex;align-items:center;gap:4px;">
                      <span>${s.machine}</span>
                      <span class="mp-chip ${mb ? "warn" : "accent"}" style="height:16px;font-size:9px;padding:0 5px;">${mb ? "自动全息" : "自动虚影"}</span>
                    </div>
                    <div style="font-size:10px;color:var(--mp-muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${s.recipe}</div>
                  </div>
                  <span class="mp-chip ${s.owned >= s.need ? "ok" : "err"} mono" style="height:18px;font-size:9.5px;">${s.owned}/${s.need}</span>
                </div>
              `;
            }).join("")}
          </div>
          <div style="display:flex;gap:6px;">
            <button class="mp-btn sm primary" style="flex:1;" id="dr-pl-proj">◫ 整条产线投射 3D</button>
            <button class="mp-btn sm" style="flex:1;" id="dr-pl-q">+ 缺机加队列</button>
          </div>
        ` : `<div class="mp-sub">暂无 Planner 产线，点击上方导入</div>`}
      `;
      drawer.querySelector("#dr-close").addEventListener("click", () => { state.b3dDrawer = null; renderB3dControls(); renderB3dDrawer(); });
      drawer.querySelectorAll("[data-bplsel]").forEach(b => b.addEventListener("click", () => { state.b3dPlannerId = b.dataset.bplsel; renderB3dDrawer(); }));
      drawer.querySelector("#dr-pl-imp").addEventListener("click", () => { toast(plApi.importSampleLine()); state.b3dPlannerId = plApi.getAllLines()[0].id; renderB3dControls(); renderB3dDrawer(); });
      if (sel) {
        drawer.querySelectorAll("[data-plhot]").forEach(r => r.addEventListener("click", () => {
          const step = sel.steps[parseInt(r.dataset.plhot, 10)];
          const mb = isMultiblockItem(step.machine);
          B3D_HOTBAR[state.b3dHotbarIdx] = {
            key: "gregtech:planner_machine", name: step.machine.split("×")[0].trim(), abbr: mb ? "全" : "机",
            tier: sel.tier, color: mb ? "#F59E0B" : "#38BDF8", stock: step.owned, kind: mb ? "MULTIBLOCK" : "SINGLE"
          };
          state.b3dTool = "single";
          renderB3dAll(); renderSidebarPinned(); renderIsland();
          toast(`已装入热键 [${state.b3dHotbarIdx + 1}]：${step.machine}（自动匹配：${mb ? "StructureLib 全息" : "单方块虚拟投影"}）`);
        }));
        drawer.querySelector("#dr-pl-proj").addEventListener("click", () => {
          toast(plApi.projectMachines(sel.id));
          sel.steps.forEach((s, i) => {
            const mb = isMultiblockItem(s.machine);
            const px = Math.round(window.innerWidth * (0.28 + i * 0.13));
            const py = Math.round(window.innerHeight * 0.48 + (i % 2 === 0 ? -18 : 18));
            state.b3dPins.push({
              id: "pin" + Date.now() + i, kind: "proj", x: px, y: py,
              abbr: mb ? "全" : "机", color: mb ? "#F59E0B" : "#38BDF8",
              label: `${mb ? "❖全息" : "◫虚影"} ${s.machine.split("×")[0].trim()}`
            });
            API.projection().addProjection({ x: 140 + i * 4, y: 65, z: -24 }, { name: s.machine, abbr: mb ? "全" : "机", tier: sel.tier, color: mb ? "#F59E0B" : "#38BDF8" }, API.projection().getStatus().placementFacing, `Planner:${sel.id}`);
          });
          publishIslandNotice("Planner 产线已投射", `${sel.steps.length} 组机器已落位 3D 视野`, "ok", 2200);
          renderB3dAll(); renderIsland();
        });
        drawer.querySelector("#dr-pl-q").addEventListener("click", () => { toast(plApi.queueMissingMachines(sel.id)); syncGlobalBars(); });
      }
    } else if (state.b3dDrawer === "proj") {
      const list = API.projection().getAllProjections();
      drawer.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center;">
          <div><div style="font-size:14px;font-weight:700;">幽灵投影队列 (${list.length})</div><div style="font-size:10.5px;color:var(--mp-muted);">支持单条旋转、删除与失败重试</div></div>
          <button class="mp-icon-btn" id="dr-close" style="width:28px;height:28px;">✕</button>
        </div>
        <div class="mp-list" style="flex:1;overflow-y:auto;">
          ${list.map(p => `
            <div class="mp-track-row" style="min-height:46px;padding:5px 8px;">
              <div class="mp-cover-sq" style="width:26px;height:26px;font-size:10.5px;background:${p.color};">${p.abbr}</div>
              <div class="mp-track-main">
                <div style="font-size:11.5px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${p.name}</div>
                <div class="mono" style="font-size:10px;color:var(--mp-muted);">@(${p.pos.x},${p.pos.y},${p.pos.z}) · ${p.facing}</div>
              </div>
              <button class="mp-icon-btn" style="width:24px;height:24px;font-size:11px;" data-prot="${p.id}" title="旋转朝向">↻</button>
              <button class="mp-icon-btn" style="width:24px;height:24px;font-size:11px;" data-pdel="${p.id}" title="移除">✕</button>
            </div>
          `).join("")}
        </div>
        <div style="display:flex;gap:6px;">
          <button class="mp-btn sm" style="flex:1;" id="dr-retry">重试失败</button>
          <button class="mp-btn sm" style="flex:1;" id="dr-clrf">清失败</button>
          <button class="mp-btn sm danger" style="flex:1;" id="dr-clrall">清空</button>
        </div>
      `;
      drawer.querySelector("#dr-close").addEventListener("click", () => { state.b3dDrawer = null; renderB3dControls(); renderB3dDrawer(); });
      drawer.querySelectorAll("[data-prot]").forEach(b => b.addEventListener("click", () => { toast(API.projection().rotateProjectionById(b.dataset.prot, 1)); renderB3dDrawer(); }));
      drawer.querySelectorAll("[data-pdel]").forEach(b => b.addEventListener("click", () => { toast(API.projection().removeProjectionById(b.dataset.pdel)); renderB3dAll(); renderIsland(); }));
      drawer.querySelector("#dr-retry").addEventListener("click", () => { toast(API.projection().retryFailed()); renderB3dAll(); });
      drawer.querySelector("#dr-clrf").addEventListener("click", () => { toast(API.projection().clearFailed()); renderB3dAll(); });
      drawer.querySelector("#dr-clrall").addEventListener("click", () => { toast(API.projection().clearAll()); state.b3dPins = state.b3dPins.filter(x => x.kind !== "proj"); renderB3dAll(); renderIsland(); });
    } else if (state.b3dDrawer === "demo") {
      const ds = API.demolition().getStatus();
      const list = API.demolition().getAllTargets();
      drawer.innerHTML = `
        <div style="display:flex;justify-content:space-between;align-items:center;">
          <div><div style="font-size:14px;font-weight:700;color:#FB7185;">安全 1x1 拆除队列 (${list.length})</div><div style="font-size:10.5px;color:var(--mp-muted);">防3x3:${ds.avoidAoETools ? "开" : "关"} · 破后冷却 ${ds.postBreakCooldownTicks}t</div></div>
          <button class="mp-icon-btn" id="dr-close" style="width:28px;height:28px;">✕</button>
        </div>
        <div class="mp-list" style="flex:1;overflow-y:auto;">
          ${list.map(t => `
            <div class="mp-track-row" style="min-height:44px;padding:5px 8px;">
              <div class="mp-track-main">
                <div style="font-size:11.5px;font-weight:600;">${t.name}</div>
                <div class="mono" style="font-size:10px;color:var(--mp-muted);">@(${t.pos.x},${t.pos.y},${t.pos.z}) · ${t.mode}</div>
              </div>
              <button class="mp-icon-btn" style="width:24px;height:24px;font-size:11px;" data-dnow="${t.id}" title="立即安全单拆">⛏</button>
              <button class="mp-icon-btn" style="width:24px;height:24px;font-size:11px;" data-ddel="${t.id}" title="移除">✕</button>
            </div>
          `).join("")}
        </div>
        <div style="display:flex;gap:6px;">
          <button class="mp-btn sm primary" style="flex:1;" id="dr-dtog">${ds.autoDemolishEnabled ? "⏸ 暂停" : "▶ 执行"}</button>
          <button class="mp-btn sm" style="flex:1;" id="dr-dret">重试失败</button>
          <button class="mp-btn sm danger" style="flex:1;" id="dr-dclr">清空</button>
        </div>
      `;
      drawer.querySelector("#dr-close").addEventListener("click", () => { state.b3dDrawer = null; renderB3dControls(); renderB3dDrawer(); });
      drawer.querySelectorAll("[data-dnow]").forEach(b => b.addEventListener("click", () => {
        const t = list.find(x => x.id === b.dataset.dnow);
        if (t) { toast(API.demolition().mineSingleBlockNow(t.pos, t.name)); API.demolition().removeTargetById(t.id); renderB3dAll(); renderIsland(); }
      }));
      drawer.querySelectorAll("[data-ddel]").forEach(b => b.addEventListener("click", () => { toast(API.demolition().removeTargetById(b.dataset.ddel)); renderB3dAll(); renderIsland(); }));
      drawer.querySelector("#dr-dtog").addEventListener("click", () => { toast(API.demolition().toggleAutoDemolish()); renderB3dAll(); });
      drawer.querySelector("#dr-dret").addEventListener("click", () => { toast(API.demolition().retryFailed()); renderB3dAll(); });
      drawer.querySelector("#dr-dclr").addEventListener("click", () => { toast(API.demolition().clearAll()); state.b3dPins = state.b3dPins.filter(x => x.kind !== "demo"); renderB3dAll(); renderIsland(); });
    }
  }

  function renderB3dPins() {
    const stage = document.getElementById("b3d-click-stage");
    let cuboidHtml = "";
    if (isCuboidModeActive()) {
      const cfg = getCuboidConfig();
      const c = state.b3dCuboid;
      const m = getCuboidMetrics();
      if (m && c.screenA && c.screenB) {
        const left = Math.min(c.screenA.x, c.screenB.x);
        const top = Math.min(c.screenA.y, c.screenB.y);
        const fw = Math.max(108, Math.abs(c.screenB.x - c.screenA.x));
        const fh = Math.max(74, Math.abs(c.screenB.y - c.screenA.y));
        const dx = Math.round(Math.max(32, Math.min(92, 18 + m.d * 5.2)));
        const dy = Math.round(Math.max(22, Math.min(64, 12 + m.d * 3.5)));
        const totW = fw + dx;
        const totH = fh + dy;
        // 8 vertices of a real 3D rectangular prism (长方体)
        const F0 = [0, dy], F1 = [fw, dy], F2 = [fw, fh + dy], F3 = [0, fh + dy];
        const B0 = [dx, 0], B1 = [fw + dx, 0], B2 = [fw + dx, fh], B3 = [dx, fh];
        const pts = list => list.map(p => `${p[0]},${p[1]}`).join(" ");

        cuboidHtml = `
          <div class="b3d-cuboid-box" id="b3d-cuboid-box" style="left:${left}px;top:${Math.max(66, top - dy)}px;width:${totW}px;height:${totH}px;--cuboid-color:${cfg.color};">
            <div class="b3d-cuboid-header mono">
              <span>⬚ ${cfg.title} · 长方体 ${m.sizeText} (${m.vol}格)</span>
              <button class="mp-btn sm primary" id="cub-head-ok" style="height:20px;padding:0 8px;font-size:10px;">${cfg.confirmLabel}</button>
            </div>
            <svg class="b3d-cuboid-svg" width="${totW}" height="${totH}" viewBox="0 0 ${totW} ${totH}">
              <!-- Shaded 3D Cuboid Faces (Front, Top, Right) -->
              <polygon points="${pts([F0, F1, F2, F3])}" fill="${cfg.color}" fill-opacity="0.13" />
              <polygon points="${pts([B0, B1, F1, F0])}" fill="${cfg.color}" fill-opacity="0.24" />
              <polygon points="${pts([F1, B1, B2, F2])}" fill="${cfg.color}" fill-opacity="0.18" />
              <!-- 3 Hidden Back Edges (Dashed) -->
              <line x1="${B3[0]}" y1="${B3[1]}" x2="${B0[0]}" y2="${B0[1]}" stroke="${cfg.color}" stroke-width="1.4" stroke-dasharray="5 4" stroke-opacity="0.48" />
              <line x1="${B3[0]}" y1="${B3[1]}" x2="${B2[0]}" y2="${B2[1]}" stroke="${cfg.color}" stroke-width="1.4" stroke-dasharray="5 4" stroke-opacity="0.48" />
              <line x1="${B3[0]}" y1="${B3[1]}" x2="${F3[0]}" y2="${F3[1]}" stroke="${cfg.color}" stroke-width="1.4" stroke-dasharray="5 4" stroke-opacity="0.48" />
              <!-- 9 Visible Front/Top/Side Edges (Solid Glowing Wireframe) -->
              <polygon points="${pts([F0, F1, F2, F3])}" fill="none" stroke="${cfg.color}" stroke-width="2.1" />
              <polyline points="${pts([F0, B0, B1, F1])}" fill="none" stroke="${cfg.color}" stroke-width="2.1" />
              <polyline points="${pts([B1, B2, F2])}" fill="none" stroke="${cfg.color}" stroke-width="2.1" />
              <!-- Corner Vertices A (min) & B (max) -->
              <circle cx="${F3[0]}" cy="${F3[1]}" r="4.2" fill="#FFFFFF" stroke="${cfg.color}" stroke-width="2" />
              <circle cx="${B1[0]}" cy="${B1[1]}" r="4.2" fill="#FFFFFF" stroke="${cfg.color}" stroke-width="2" />
            </svg>
            <div class="b3d-cuboid-corner mono" style="left:-4px;top:${fh + dy + 6}px;">A (${m.min.x},${m.min.y},${m.min.z})</div>
            <div class="b3d-cuboid-corner mono" style="left:${fw + dx - 72}px;top:-22px;">B (${m.max.x},${m.max.y},${m.max.z})</div>
            <!-- 6 Face-Mounted RtsBoxHandleRenderer Handles: Left-Click Expand (+1) / Right-Click Shrink (-1) -->
            <button class="b3d-face-handle ax-x mono" style="left:${Math.round(dx * 0.25) - 18}px;top:${Math.round(dy + fh * 0.5)}px;" data-ax="x:min:-1" data-axr="x:min:1" title="-X 面轴柄：左键外扩 +1 格 · 右键内缩 -1 格">◀ -X</button>
            <button class="b3d-face-handle ax-x mono" style="left:${Math.round(fw + dx * 0.75) + 18}px;top:${Math.round(fh * 0.5 + dy * 0.45)}px;" data-ax="x:max:1" data-axr="x:max:-1" title="+X 面轴柄：左键外扩 +1 格 · 右键内缩 -1 格">+X ▶</button>
            <button class="b3d-face-handle ax-y mono" style="left:${Math.round(fw * 0.5 + dx * 0.5)}px;top:${Math.round(dy * 0.48)}px;" data-ax="y:max:1" data-axr="y:max:-1" title="+Y 顶面轴柄：左键增高 +1 格 · 右键降低 -1 格">▲ +Y</button>
            <button class="b3d-face-handle ax-y mono" style="left:${Math.round(fw * 0.5 + dx * 0.2)}px;top:${fh + dy + 12}px;" data-ax="y:min:-1" data-axr="y:min:1" title="-Y 底面轴柄：左键下扩 +1 格 · 右键上缩 -1 格">▼ -Y</button>
            <button class="b3d-face-handle ax-z mono" style="left:${Math.round(fw * 0.72 + dx)}px;top:${Math.round(fh * 0.22)}px;" data-ax="z:min:-1" data-axr="z:min:1" title="-Z 背面轴柄：左键外扩 +1 格 · 右键内缩 -1 格">↗ -Z</button>
            <button class="b3d-face-handle ax-z mono" style="left:${Math.round(fw * 0.36)}px;top:${Math.round(dy + fh * 0.72)}px;" data-ax="z:max:1" data-axr="z:max:-1" title="+Z 正面轴柄：左键外扩 +1 格 · 右键内缩 -1 格">↙ +Z</button>
          </div>
        `;
      } else if (c.a && c.screenA) {
        cuboidHtml = `
          <div class="b3d-cuboid-anchor mono" style="left:${c.screenA.x}px;top:${c.screenA.y}px;--cuboid-color:${cfg.color};">
            ● 长方体角点 A (${c.a.x},${c.a.y},${c.a.z}) · 再点一处确定对角点 B
          </div>
        `;
      }
    }

    stage.innerHTML = cuboidHtml + state.b3dPins.map(p => `
      <div class="b3d-ghost-pin" style="left:${p.x}px;top:${p.y}px;" data-pid="${p.id}" title="右键移除">
        <div class="b3d-ghost-cube ${p.kind === "demo" ? "demo" : ""}" style="background:${p.kind === "demo" ? "rgba(225,29,72,0.55)" : `linear-gradient(145deg,${p.color}88,rgba(10,18,32,0.72))`};">${p.abbr}</div>
        <div class="b3d-ghost-tag mono">${p.label}</div>
      </div>
    `).join("");

    const headOk = stage.querySelector("#cub-head-ok");
    if (headOk) headOk.addEventListener("click", e => { e.stopPropagation(); confirmCuboidAction(); });
    stage.querySelectorAll("[data-ax]").forEach(btn => {
      btn.addEventListener("click", e => {
        e.stopPropagation();
        const [axis, edge, delta] = btn.dataset.ax.split(":");
        adjustCuboidFace(axis, edge, Number(delta));
      });
      btn.addEventListener("contextmenu", e => {
        e.preventDefault(); e.stopPropagation();
        const [axis, edge, delta] = btn.dataset.axr.split(":");
        adjustCuboidFace(axis, edge, Number(delta));
      });
    });
    stage.querySelectorAll("[data-pid]").forEach(el => el.addEventListener("contextmenu", e => {
      e.preventDefault(); e.stopPropagation();
      state.b3dPins = state.b3dPins.filter(x => x.id !== el.dataset.pid);
      renderB3dAll(); renderIsland();
      toast("已移除画布标记");
    }));
  }

  // ======================== Overlays: Theme Picker / 10-Color HSB Palette / Full Settings & Compat ========================
  function openOverlay(type) {
    state.overlay = type;
    const mask = document.getElementById("mp-overlay-mask");
    const sheet = document.getElementById("mp-overlay-sheet");
    mask.classList.add("open");

    if (type === "themes") {
      const cur = getTheme();
      const glassList = THEMES.filter(t => t.isTrueGlass);
      const mpSolid = THEMES.filter(t => !t.isTrueGlass);
      const tile = t => `
        <button class="mp-theme-tile ${t.id === cur.id ? "active" : ""}" data-pick-t="${t.id}">
          <div class="mp-swatch-strip">
            <span style="background:${t.pal.bg};"></span><span style="background:${t.pal.surface};"></span>
            <span style="background:${t.pal.accent};"></span><span style="background:${t.pal.accentHover};"></span>
          </div>
          <div style="font-size:12px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${t.shortName}</div>
          <div style="font-size:10px;color:var(--mp-muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${t.badge}</div>
        </button>
      `;

      sheet.innerHTML = `
        <div class="mp-sheet-head">
          <div>
            <div style="font-size:15.5px;font-weight:750;">主题与真液态玻璃（仅 MuoniumPlayer 17 套 + iOSMusic 官方）</div>
            <div class="mp-sub">快捷键 [ / ] 轮换 · 切换 Muonium 主题触发 3 圈液态波纹 + 灵动岛主题通知</div>
          </div>
          <div style="display:flex;gap:7px;">
            <button class="mp-btn sm primary" id="ov-open-pal">🎨 10 色 HSB 调色板</button>
            <button class="mp-icon-btn" id="ov-close">✕</button>
          </div>
        </div>
        <div class="mp-sheet-body" style="display:flex;flex-direction:column;gap:16px;">
          <div>
            <div style="font-size:12px;font-weight:700;color:var(--mp-accent);margin-bottom:8px;">💧 真·物理折射液态玻璃（MuoniumPlayer + iOSMusic 原版着色器）</div>
            <div class="mp-theme-grid">${glassList.map(tile).join("")}</div>
          </div>
          <div>
            <div style="font-size:12px;font-weight:700;color:var(--mp-muted);margin-bottom:8px;">🎵 MuoniumPlayer 官方 14 套纯色与国风瓷釉（NCMTheme.java）</div>
            <div class="mp-theme-grid">${mpSolid.map(tile).join("")}</div>
          </div>
        </div>
      `;
      sheet.querySelectorAll("[data-pick-t]").forEach(b => b.addEventListener("click", () => {
        const picked = getTheme(b.dataset.pickT);
        applyTheme(picked.id, { wave: true });
        openOverlay("themes");
        if (state.route === "home") renderStage();
      }));
      sheet.querySelector("#ov-open-pal").addEventListener("click", () => openOverlay("palette"));
      sheet.querySelector("#ov-close").addEventListener("click", closeOverlay);
    }

    else if (type === "palette") {
      const theme = getTheme();
      const pal = resolvedPalette(theme);
      const slots = [
        ["bg", "内容底色 (GENERIC_BG)"], ["surface", "卡片底色 (ELEMENT_BG)"],
        ["hover", "悬停高亮 (ELEMENT_HOVER)"], ["nav", "侧栏/底栏 (NAV_BG)"],
        ["input", "输入框 (INPUT_BG)"], ["border", "边框线 (BORDER)"],
        ["ink", "主文字 (PRIMARY_TEXT)"], ["muted", "次文字 (SECONDARY_TEXT)"],
        ["accent", "主题强调 (ACCENT)"], ["accentHover", "强调悬停 (ACCENT_HOVER)"]
      ];
      const hsb = hexToHsb(pal[state.paletteSlot]);

      sheet.innerHTML = `
        <div class="mp-sheet-head">
          <div><div style="font-size:15.5px;font-weight:750;">ThemePaletteOverlay · 10 色 HSB 调色板 (${theme.shortName})</div><div class="mp-sub">复刻 MuoniumPlayer 逐主题独立记忆调色板</div></div>
          <div style="display:flex;gap:7px;">
            <button class="mp-btn sm" id="pal-back">‹ 返回主题</button>
            <button class="mp-icon-btn" id="ov-close">✕</button>
          </div>
        </div>
        <div class="mp-sheet-body" style="display:flex;flex-direction:column;gap:12px;">
          <div style="display:grid;grid-template-columns:1fr 1fr;gap:7px;">
            ${slots.map(([k, lbl]) => `
              <button class="mp-theme-tile ${state.paletteSlot === k ? "active" : ""}" style="flex-direction:row;align-items:center;padding:7px 9px;" data-pslot="${k}">
                <span style="width:18px;height:18px;border-radius:5px;background:${pal[k]};border:1px solid rgba(255,255,255,0.28);flex-shrink:0;"></span>
                <span style="font-size:11.5px;font-weight:600;flex:1;">${lbl}</span>
                <span class="mono" style="font-size:10px;color:var(--mp-muted);">${pal[k]}</span>
              </button>
            `).join("")}
          </div>
          <div class="mp-card" style="gap:8px;">
            <label style="display:flex;align-items:center;gap:10px;font-size:12px;"><span style="width:46px;">色相 H</span><input type="range" id="hsb-h" min="0" max="360" value="${hsb.h}" style="flex:1;" /><span class="mono" id="hsb-hv" style="width:36px;">${hsb.h}°</span></label>
            <label style="display:flex;align-items:center;gap:10px;font-size:12px;"><span style="width:46px;">饱和 S</span><input type="range" id="hsb-s" min="0" max="100" value="${hsb.s}" style="flex:1;" /><span class="mono" id="hsb-sv" style="width:36px;">${hsb.s}%</span></label>
            <label style="display:flex;align-items:center;gap:10px;font-size:12px;"><span style="width:46px;">亮度 B</span><input type="range" id="hsb-b" min="0" max="100" value="${hsb.b}" style="flex:1;" /><span class="mono" id="hsb-bv" style="width:36px;">${hsb.b}%</span></label>
          </div>
          <div style="display:flex;justify-content:space-between;">
            <button class="mp-btn sm danger" id="pal-reset">恢复预设色</button>
            <button class="mp-btn sm primary" id="ov-done">完成</button>
          </div>
        </div>
      `;
      const onSlide = () => {
        const h = Number(sheet.querySelector("#hsb-h").value), s = Number(sheet.querySelector("#hsb-s").value), b = Number(sheet.querySelector("#hsb-b").value);
        sheet.querySelector("#hsb-hv").textContent = `${h}°`;
        sheet.querySelector("#hsb-sv").textContent = `${s}%`;
        sheet.querySelector("#hsb-bv").textContent = `${b}%`;
        state.customColors[theme.id] = state.customColors[theme.id] || {};
        state.customColors[theme.id][state.paletteSlot] = hsbToHex(h, s, b);
        applyTheme(theme.id, { wave: false });
      };
      ["#hsb-h", "#hsb-s", "#hsb-b"].forEach(sel => sheet.querySelector(sel).addEventListener("input", onSlide));
      sheet.querySelectorAll("[data-pslot]").forEach(b => b.addEventListener("click", () => { state.paletteSlot = b.dataset.pslot; openOverlay("palette"); }));
      sheet.querySelector("#pal-reset").addEventListener("click", () => { delete state.customColors[theme.id]; applyTheme(theme.id, { wave: false }); openOverlay("palette"); });
      sheet.querySelector("#pal-back").addEventListener("click", () => openOverlay("themes"));
      sheet.querySelector("#ov-done").addEventListener("click", closeOverlay);
      sheet.querySelector("#ov-close").addEventListener("click", closeOverlay);
    }

    else if (type === "settings") {
      const gc = GLASS.getConfig();
      const rc = API.config().getSnapshot();

      sheet.innerHTML = `
        <div class="mp-sheet-head">
          <div><div style="font-size:15.5px;font-weight:750;">SPlayerSettingsSheet · 液态玻璃 · 全部 15 项 ConfigUiApi · 兼容诊断</div><div class="mp-sub">实时微调 Muonium / iOSMusic 着色器、灵动岛三态轮播及模组全部运行参数</div></div>
          <button class="mp-icon-btn" id="ov-close">✕</button>
        </div>
        <div class="mp-sheet-body">
          <div class="mp-settings-grid">
            <div style="display:flex;flex-direction:column;gap:4px;">
              <button class="mp-nav-item ${state.settingsCat === "glass" ? "active" : ""}" style="height:36px;" data-scat="glass">💧 液态玻璃参数</button>
              <button class="mp-nav-item ${state.settingsCat === "runtime" ? "active" : ""}" style="height:36px;" data-scat="runtime">⚙ 15 项运行配置</button>
              <button class="mp-nav-item ${state.settingsCat === "layout" ? "active" : ""}" style="height:36px;" data-scat="layout">◎ 灵动岛与渲染</button>
              <button class="mp-nav-item ${state.settingsCat === "compat" ? "active" : ""}" style="height:36px;" data-scat="compat">🧩 模组兼容诊断</button>
            </div>

            <div style="display:flex;flex-direction:column;gap:9px;">
              ${state.settingsCat === "glass" ? `
                <div class="mp-setting-row">
                  <div><div style="font-size:12.5px;font-weight:700;">当前玻璃引擎</div><div class="mp-sub">${gc.engine === "muonium" ? "MuoniumPlayer (GlassLiquidSurface + BLOOM + GlassRefraction + GlassEdgeBatch)" : gc.engine === "iosmusic" ? "iOSMusic (5×5 核 + 14px 高清 RGB 色散边 + 6层阴影)" : "纯色无模糊"}</div></div>
                  <div style="display:flex;gap:5px;">
                    <button class="mp-btn sm ${gc.engine === "muonium" ? "primary" : ""}" data-geng="muonium">Muonium</button>
                    <button class="mp-btn sm ${gc.engine === "iosmusic" ? "primary" : ""}" data-geng="iosmusic">iOSMusic</button>
                  </div>
                </div>
                ${gc.engine === "muonium" ? `
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>背景模糊 glassBlurSigma (出厂 0.75)</span><span class="mono" id="gv-sig">${gc.mpBlurSigma.toFixed(2)}</span></div><input type="range" id="g-sig" min="0" max="12" step="0.05" value="${gc.mpBlurSigma}" /></label>
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>底色浓度 glassTintStrength (出厂 0.12 · 两档压薄)</span><span class="mono" id="gv-tint">${gc.mpTintStrength.toFixed(2)}</span></div><input type="range" id="g-tint" min="0" max="1" step="0.02" value="${gc.mpTintStrength}" /></label>
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>边缘光与折射 glassEdgeGlow (出厂 0.90)</span><span class="mono" id="gv-glow">${gc.mpEdgeGlow.toFixed(2)}</span></div><input type="range" id="g-glow" min="0" max="1.5" step="0.05" value="${gc.mpEdgeGlow}" /></label>
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>水银融合半径 glassFusion (kSoftMin)</span><span class="mono" id="gv-fus">${gc.mpFusionRadius.toFixed(0)}px</span></div><input type="range" id="g-fus" min="0" max="32" step="1" value="${gc.mpFusionRadius}" /></label>
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>亮部溢出 glassBloom (BLOOM_SKSL PLUS)</span><span class="mono" id="gv-blm">${gc.mpBloomStrength.toFixed(2)}</span></div><input type="range" id="g-blm" min="0" max="1" step="0.04" value="${gc.mpBloomStrength}" /></label>
                ` : `
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>iOSMusic 降采样模糊档位 blur (0..10)</span><span class="mono" id="gv-iblur">${gc.iosBlurLevel}</span></div><input type="range" id="g-iblur" min="0" max="10" step="1" value="${gc.iosBlurLevel}" /></label>
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;"><div style="display:flex;justify-content:space-between;font-size:12px;"><span>iOSMusic 玻璃透明度 glassTransparency</span><span class="mono" id="gv-itrans">${gc.iosTransparency}%</span></div><input type="range" id="g-itrans" min="15" max="94" step="1" value="${gc.iosTransparency}" /></label>
                  <div class="mp-setting-row"><div><div style="font-size:12.5px;font-weight:600;">纯磨砂模式 (FrostOnly)</div><div class="mp-sub">关闭 14px 高清 RGB 色散边</div></div><button class="mp-switch ${gc.iosFrostOnly ? "on" : ""}" id="g-ifrost"></button></div>
                `}
              ` : state.settingsCat === "runtime" ? `
                ${[
                  ["useAe2DirectPickBlock", "AE2 无线终端零 GUI 直拉方块"],
                  ["useStructureLibAutoBuild", "放控制器自动触发 StructureLib 全息建造"],
                  ["avoidAoEToolsForDemolition", "GTNH 安全拆除禁止 3x3 / AoE 工具"],
                  ["allowPathBreakBlocks", "Baritone 寻路允许破坏挡路方块"],
                  ["allowPathPlaceBlocks", "Baritone 寻路允许垫脚放置方块"],
                  ["allowSprint", "自动执行期间允许疾跑"],
                  ["freeLook", "自由视角 (FreeLook)"],
                  ["showHud", "显示游戏内常驻 HUD"],
                  ["renderPath", "3D 渲染 Baritone 寻路路径"]
                ].map(([k, lbl]) => `
                  <div class="mp-setting-row" style="padding:8px 12px;"><span style="font-size:12px;font-weight:600;">${lbl}</span><button class="mp-switch ${rc[k] ? "on" : ""}" data-rsw="${k}"></button></div>
                `).join("")}
                ${[
                  ["stationScanRadius", "站点扫描半径 (m)", 8, 128, 4],
                  ["clickCooldownTicks", "自动点击冷却 (tick)", 1, 20, 1],
                  ["machineWaitTimeoutTicks", "机器等待超时 (tick)", 400, 6000, 200],
                  ["machineStallTimeoutTicks", "卡机判定超时 (tick)", 100, 2400, 100],
                  ["demolitionPostBreakCooldownTicks", "安全拆除破后冷却 (tick)", 0, 10, 1],
                  ["toolMinDurability", "工具最低保留耐久", 1, 100, 1]
                ].map(([k, lbl, lo, hi, stp]) => `
                  <label class="mp-setting-row" style="flex-direction:column;align-items:stretch;gap:4px;padding:8px 12px;">
                    <div style="display:flex;justify-content:space-between;font-size:11.5px;"><span>${lbl}</span><span class="mono" data-rval="${k}">${rc[k]}</span></div>
                    <input type="range" data-rnum="${k}" min="${lo}" max="${hi}" step="${stp}" value="${rc[k]}" />
                  </label>
                `).join("")}
              ` : state.settingsCat === "layout" ? `
                <div class="mp-setting-row">
                  <div><div style="font-size:12.5px;font-weight:650;">MuoniumPlayer v2.7.1-gtnh.3 无缝联动模拟</div><div class="mp-sub">${state.muoniumModInstalled ? "已安装 · 可选 Mixin 合体为 FPS / 音乐 / RTS 三态灵动岛" : "未安装 · gtnhrts 独立同款灵动岛 (FPS ↔ RTS)"}</div></div>
                  <button class="mp-switch ${state.muoniumModInstalled ? "on" : ""}" id="set-muonium-sw"></button>
                </div>
                <div class="mp-setting-row">
                  <div><div style="font-size:12.5px;font-weight:650;">自动轮播切换 (IslandAmbientStatus)</div><div class="mp-sub">状态 ${state.islandDurations.STATUS}s · 音乐 ${state.islandDurations.NOW_PLAYING}s · 队列 ${state.islandDurations.RTS_QUEUE}s</div></div>
                  <button class="mp-switch ${state.islandRotate && !state.islandLockedPage ? "on" : ""}" id="set-rotate-sw"></button>
                </div>
                <div class="mp-setting-row" style="flex-direction:column;align-items:flex-start;gap:7px;">
                  <div style="font-size:12.5px;font-weight:650;">常驻状态芯片 (HudConfig.dynamicIslandAmbient*)</div>
                  <div style="display:flex;gap:6px;flex-wrap:wrap;">
                    <button class="mp-btn sm ${state.islandShowFps ? "primary" : ""}" data-achip="fps">FPS 帧率</button>
                    <button class="mp-btn sm ${state.islandShowPing ? "primary" : ""}" data-achip="ping">Ping 延迟</button>
                    <button class="mp-btn sm ${state.islandShowClock ? "primary" : ""}" data-achip="clock">实时时钟</button>
                  </div>
                </div>
                <div class="mp-setting-row" style="flex-direction:column;align-items:flex-start;gap:7px;">
                  <div style="font-size:12.5px;font-weight:650;">GTNH 2.9.0 渲染后端压测 (AngelicaBackendBridge)</div>
                  <div style="display:flex;gap:5px;flex-wrap:wrap;">
                    ${Object.values(BACKEND_PROFILES).map(bp => `<button class="mp-btn sm ${state.backendProfile === bp.id ? "primary" : ""}" data-sbp="${bp.id}">${bp.short}</button>`).join("")}
                  </div>
                </div>
                <div class="mp-setting-row" style="flex-direction:column;align-items:flex-start;gap:7px;">
                  <div style="font-size:12.5px;font-weight:650;">MuoniumPlayer 灵动岛 5 款原版样式</div>
                  <div style="display:flex;gap:5px;flex-wrap:wrap;">
                    ${ISLAND_STYLES.map(s => `<button class="mp-btn sm ${state.islandStyle === s.id ? "primary" : ""}" data-istyle="${s.id}">${s.name}</button>`).join("")}
                  </div>
                </div>
                <div class="mp-setting-row">
                  <div><div style="font-size:12.5px;font-weight:650;">切换 3D 模拟世界场景</div><div class="mp-sub">测试暗色工厂 / 白昼超净间 / 主世界 / 下界折射效果</div></div>
                  <button class="mp-btn sm" id="set-scene-btn">切换背景</button>
                </div>
              ` : `
                <div class="mp-setting-row">
                  <div><div style="font-size:12.5px;font-weight:700;">MuoniumPlayer v2.7.1-gtnh.3</div><div class="mp-sub">${state.muoniumModInstalled ? "已检测到可选 Mixin 目标 · 复用 Skija 与唯一灵动岛" : "未安装 · 当前由 gtnhrts 独立精简 Skija 驱动"}</div></div>
                  <span class="mp-chip ${state.muoniumModInstalled ? "ok" : "accent"}">${state.muoniumModInstalled ? "无缝联动" : "独立运行"}</span>
                </div>
                ${API.compat().getModules().map(m => `
                  <div class="mp-setting-row" style="padding:8px 12px;">
                    <div><div style="font-size:12px;font-weight:650;">${m.name}</div><div class="mp-sub">${m.detail}</div></div>
                    <span class="mp-chip ${m.ok ? "ok" : "err"}">${m.ok ? "在线" : "未加载"}</span>
                  </div>
                `).join("")}
              `}
            </div>
          </div>
        </div>
      `;

      sheet.querySelector("#ov-close").addEventListener("click", closeOverlay);
      sheet.querySelectorAll("[data-scat]").forEach(b => b.addEventListener("click", () => { state.settingsCat = b.dataset.scat; openOverlay("settings"); }));
      sheet.querySelectorAll("[data-geng]").forEach(b => b.addEventListener("click", () => {
        applyTheme(b.dataset.geng === "iosmusic" ? "iosmusic-glass" : "mp-liquid-glass", { wave: true });
        openOverlay("settings");
      }));

      const bindSlider = (id, lblId, fmt, fn) => {
        const el = sheet.querySelector(id);
        if (!el) return;
        el.addEventListener("input", () => { const v = Number(el.value); sheet.querySelector(lblId).textContent = fmt(v); fn(v); syncGlassLookCssVars(); });
      };
      bindSlider("#g-sig", "#gv-sig", v => v.toFixed(2), v => GLASS.setConfig({ mpBlurSigma: v }));
      bindSlider("#g-tint", "#gv-tint", v => v.toFixed(2), v => GLASS.setConfig({ mpTintStrength: v }));
      bindSlider("#g-glow", "#gv-glow", v => v.toFixed(2), v => GLASS.setConfig({ mpEdgeGlow: v }));
      bindSlider("#g-fus", "#gv-fus", v => `${v.toFixed(0)}px`, v => GLASS.setConfig({ mpFusionRadius: v }));
      bindSlider("#g-blm", "#gv-blm", v => v.toFixed(2), v => GLASS.setConfig({ mpBloomStrength: v }));
      bindSlider("#g-iblur", "#gv-iblur", v => String(v), v => GLASS.setConfig({ iosBlurLevel: v }));
      bindSlider("#g-itrans", "#gv-itrans", v => `${v}%`, v => GLASS.setConfig({ iosTransparency: v }));

      const iFrost = sheet.querySelector("#g-ifrost");
      if (iFrost) iFrost.addEventListener("click", () => { GLASS.setConfig({ iosFrostOnly: !GLASS.getConfig().iosFrostOnly }); openOverlay("settings"); });
      sheet.querySelectorAll("[data-rsw]").forEach(sw => sw.addEventListener("click", () => { toast(API.config().set(sw.dataset.rsw, !rc[sw.dataset.rsw])); openOverlay("settings"); }));
      sheet.querySelectorAll("[data-rnum]").forEach(sl => {
        sl.addEventListener("input", () => { const vEl = sheet.querySelector(`[data-rval="${sl.dataset.rnum}"]`); if (vEl) vEl.textContent = sl.value; });
        sl.addEventListener("change", () => { toast(API.config().set(sl.dataset.rnum, Number(sl.value))); });
      });
      sheet.querySelectorAll("[data-istyle]").forEach(b => b.addEventListener("click", () => {
        state.islandStyle = b.dataset.istyle;
        const stObj = ISLAND_STYLES.find(x => x.id === state.islandStyle);
        publishIslandNotice("灵动岛样式", stObj ? stObj.name : state.islandStyle, "info", 1800);
        if (state.route === "home") renderStage();
        openOverlay("settings");
      }));
      const muSw = sheet.querySelector("#set-muonium-sw");
      if (muSw) muSw.addEventListener("click", () => { setMuoniumModInstalled(!state.muoniumModInstalled); if (state.route === "home") renderStage(); openOverlay("settings"); });
      const rotSw = sheet.querySelector("#set-rotate-sw");
      if (rotSw) rotSw.addEventListener("click", () => {
        if (state.islandRotate && !state.islandLockedPage) { state.islandRotate = false; state.islandLockedPage = state.islandActivePage; }
        else { state.islandRotate = true; state.islandLockedPage = null; }
        renderIsland(); if (state.route === "home") renderStage(); openOverlay("settings");
      });
      sheet.querySelectorAll("[data-achip]").forEach(b => b.addEventListener("click", () => {
        const k = b.dataset.achip;
        if (k === "fps") state.islandShowFps = !state.islandShowFps;
        else if (k === "ping") state.islandShowPing = !state.islandShowPing;
        else if (k === "clock") state.islandShowClock = !state.islandShowClock;
        renderIsland(); openOverlay("settings");
      }));
      sheet.querySelectorAll("[data-sbp]").forEach(b => b.addEventListener("click", () => { setBackendProfile(b.dataset.sbp); if (state.route === "home") renderStage(); openOverlay("settings"); }));
      const scBtn = sheet.querySelector("#set-scene-btn");
      if (scBtn) scBtn.addEventListener("click", () => {
        const keys = Object.keys(window.GTNH_UI.WorldBackdrop.SCENES);
        state.scene = keys[(keys.indexOf(state.scene) + 1) % keys.length];
        toast(`已切换背景：${window.GTNH_UI.WorldBackdrop.setScene(state.scene).name}`);
      });
    }
  }

  function closeOverlay() {
    state.overlay = null;
    document.getElementById("mp-overlay-mask").classList.remove("open");
  }

  // ======================== Interactive NEI Search & Bookmarks ========================
  function renderNeiMock() {
    const allItems = API.crafting().searchItems("", 64);
    const items = API.crafting().searchItems(state.neiQuery, 48);
    const bookmarks = state.neiBookmarks.map(k => allItems.find(x => x.key === k)).filter(Boolean);

    const tileHtml = (list, side) => list.length ? list.map(it => {
      const mb = isMultiblockItem(it.name);
      return `
        <div style="position:relative;width:36px;height:36px;border-radius:8px;background:color-mix(in srgb,var(--mp-surface) 74%,transparent);border:1px solid color-mix(in srgb,var(--mp-border) 38%,transparent);display:flex;align-items:center;justify-content:center;cursor:pointer;"
             title="${esc(it.name)} [${it.tier}] · 库存 ${it.stock}${mb ? " · 多方块(自动全息)" : ""}\n${side === "right" ? "左键：3D装入热键/控制台下单 · 右键：加队列 · Shift+点：收藏书签" : "左键：3D装入热键/控制台下单 · 右键：移出书签"}"
             data-neikey="${esc(it.key)}" data-neiside="${side}">
          <span style="width:22px;height:22px;border-radius:6px;background:${it.color};color:#fff;font-size:11px;font-weight:800;display:flex;align-items:center;justify-content:center;">${it.abbr}</span>
          ${mb ? `<span style="position:absolute;right:1px;top:1px;width:6px;height:6px;border-radius:50%;background:#F59E0B;"></span>` : ""}
        </div>
      `;
    }).join("") : `<div style="grid-column:1/-1;font-size:10.5px;color:var(--mp-muted);text-align:center;padding:12px 4px;">${side === "right" ? "无匹配物品，试试 @gregtech / @ae2 / HV" : "Shift+点击右侧物品收藏"}</div>`;

    ["nei-left-grid", "b3d-nei-left"].forEach(id => { const e = document.getElementById(id); if (e) e.innerHTML = tileHtml(bookmarks, "left"); });
    ["nei-right-grid", "b3d-nei-right"].forEach(id => { const e = document.getElementById(id); if (e) e.innerHTML = tileHtml(items, "right"); });
    ["nei-left-cnt", "b3d-nei-left-cnt"].forEach(id => { const e = document.getElementById(id); if (e) e.textContent = String(bookmarks.length); });
    ["nei-right-cnt", "b3d-nei-right-cnt"].forEach(id => { const e = document.getElementById(id); if (e) e.textContent = `${items.length}/${allItems.length}`; });

    const equipToHotbar = it => {
      B3D_HOTBAR[state.b3dHotbarIdx] = {
        key: it.key, name: it.name, abbr: it.abbr, tier: it.tier, color: it.color, stock: it.stock,
        kind: isMultiblockItem(it.name) ? "MULTIBLOCK" : "SINGLE"
      };
      renderB3dHotbar(); renderB3dContextPill(); renderSidebarPinned(); renderIsland();
      toast(`已从 NEI 装入热键槽 [${state.b3dHotbarIdx + 1}]：${it.name} (${isMultiblockItem(it.name) ? "自动全息" : "自动虚影"})`);
    };

    document.querySelectorAll("[data-neikey]").forEach(el => {
      const it = allItems.find(x => x.key === el.dataset.neikey);
      if (!it) return;
      el.addEventListener("click", e => {
        if (e.shiftKey && el.dataset.neiside === "right") {
          if (state.neiBookmarks.includes(it.key)) {
            state.neiBookmarks = state.neiBookmarks.filter(k => k !== it.key);
            toast(`已从 NEI 左侧书签移除：${it.name}`);
          } else {
            state.neiBookmarks.unshift(it.key);
            toast(`已收藏至 NEI 左侧书签：${it.name}`);
          }
          renderNeiMock();
          return;
        }
        if (state.worldMode) {
          equipToHotbar(it);
        } else {
          toast(API.crafting().addToQueue(it.key, 1));
          syncGlobalBars();
          if (state.route === "crafting") renderStage();
        }
      });
      el.addEventListener("contextmenu", e => {
        e.preventDefault();
        if (el.dataset.neiside === "left") {
          state.neiBookmarks = state.neiBookmarks.filter(k => k !== it.key);
          renderNeiMock();
          toast(`已移出 NEI 书签：${it.name}`);
        } else {
          toast(API.crafting().addToQueue(it.key, 1));
          syncGlobalBars();
          if (state.route === "crafting") renderStage();
        }
      });
    });
  }

  function syncNeiSearchInputs(val) {
    state.neiQuery = val;
    ["nei-search-in", "b3d-nei-search-in"].forEach(id => {
      const el = document.getElementById(id);
      if (el && el.value !== val) el.value = val;
    });
    renderNeiMock();
  }

  // ======================== Bootstrap ========================
  function init() {
    GLASS.init(document.getElementById("glass-canvas"));
    window.GTNH_UI.WorldBackdrop.init(document.getElementById("world-canvas"));
    bindSPlayerRipples();

    document.querySelectorAll(".mp-nav-item[data-route]").forEach(b => b.addEventListener("click", () => navigate(b.dataset.route)));
    document.getElementById("nav-back").addEventListener("click", () => { if (state.histIdx > 0) { state.histIdx--; navigate(state.history[state.histIdx], false); } });
    document.getElementById("nav-fwd").addEventListener("click", () => { if (state.histIdx < state.history.length - 1) { state.histIdx++; navigate(state.history[state.histIdx], false); } });
    document.getElementById("sidebar-toggle").addEventListener("click", () => {
      state.sidebarCollapsed = !state.sidebarCollapsed;
      document.getElementById("app-shell").classList.toggle("sidebar-collapsed", state.sidebarCollapsed);
    });
    document.getElementById("global-search").addEventListener("input", e => {
      state.searchQuery = e.target.value;
      if (["crafting", "oresim"].includes(state.route)) renderStage();
    });
    document.getElementById("muonium-mod-btn").addEventListener("click", () => {
      setMuoniumModInstalled(!state.muoniumModInstalled);
      if (state.route === "home") renderStage();
    });
    ["nei-search-in", "b3d-nei-search-in"].forEach(id => {
      const inp = document.getElementById(id);
      if (inp) inp.addEventListener("input", e => syncNeiSearchInputs(e.target.value));
    });
    ["nei-search-clr", "b3d-nei-search-clr"].forEach(id => {
      const btn = document.getElementById(id);
      if (btn) btn.addEventListener("click", () => syncNeiSearchInputs(""));
    });
    document.getElementById("header-nei-btn").addEventListener("click", toggleNei);
    document.getElementById("header-world-btn").addEventListener("click", () => toggleWorldMode(true));
    document.getElementById("header-theme-btn").addEventListener("click", () => openOverlay("themes"));
    document.getElementById("header-theme-btn").addEventListener("contextmenu", e => { e.preventDefault(); openOverlay("palette"); });
    document.getElementById("header-settings-btn").addEventListener("click", () => openOverlay("settings"));

    // Bottom ControlsBar
    document.getElementById("bar-cover").addEventListener("click", () => { state.craftSubTab = "tree"; navigate("crafting"); });
    document.getElementById("bar-resume-btn").addEventListener("click", () => { toast(API.resumeInterruptedJob()); syncGlobalBars(); });
    document.getElementById("bar-play-btn").addEventListener("click", () => {
      if (API.crafting().isRunningQueue()) { toast(API.stopAll()); publishIslandNotice("队列已暂停", "全部自动化已停止", "warn", 1800); }
      else { toast(API.crafting().startQueueAll()); publishIslandNotice("队列启动", "并行执行全部合成任务", "ok", 1800); }
      syncGlobalBars();
      if (state.route === "home") renderStage();
    });
    document.getElementById("bar-stop-btn").addEventListener("click", () => { toast(API.stopAll()); publishIslandNotice("一键急停", "全部任务与寻路已终止", "err", 2200); syncGlobalBars(); });
    document.getElementById("bar-auto-btn").addEventListener("click", () => { toast(API.projection().toggleAutoBuild()); syncGlobalBars(); });
    document.getElementById("bar-ai-btn").addEventListener("click", () => navigate("ai"));
    document.getElementById("bar-world-btn").addEventListener("click", () => toggleWorldMode(true));
    document.getElementById("bar-queue-btn").addEventListener("click", e => {
      e.stopPropagation();
      state.queuePopoverOpen = !state.queuePopoverOpen;
      document.getElementById("mp-queue-popover").classList.toggle("open", state.queuePopoverOpen);
    });
    document.getElementById("bar-scrubber").addEventListener("click", e => {
      const r = e.currentTarget.getBoundingClientRect();
      const job = API.crafting().getActiveJob();
      if (job) {
        job.progress = Math.max(5, Math.min(100, Math.round(((e.clientX - r.left) / r.width) * 100)));
        syncGlobalBars();
        if (state.route === "home") renderStage();
      }
    });

    // Dynamic Island (left click opens exact 336x148 card; right click cycles carousel; outside click collapses!)
    const islandEl = document.getElementById("dynamic-island");
    islandEl.addEventListener("click", e => {
      e.stopPropagation();
      if (!state.islandExpanded) {
        state.islandCardView = (state.muoniumModInstalled && state.islandActivePage === "NOW_PLAYING") ? "MUSIC" : "RTS";
        state.islandExpanded = true;
        renderIsland();
        pulseIslandSpring(0.92);
      }
    });
    islandEl.addEventListener("contextmenu", e => {
      e.preventDefault();
      if (!state.islandExpanded) {
        cycleIslandPageManual();
        if (state.route === "home") renderStage();
      }
    });

    // 3D Workspace events
    document.querySelectorAll("[data-btool]").forEach(b => b.addEventListener("click", () => {
      state.b3dTool = b.dataset.btool;
      if (state.b3dTool !== "blueprint") state.b3dBpCapture = false;
      if (isCuboidModeActive()) seedDemoCuboid(true);
      else { resetCuboid(); renderB3dAll(); }
      renderIsland();
    }));
    document.getElementById("b3d-undo-btn").addEventListener("click", () => {
      const last = state.b3dPins.pop();
      toast(last && last.kind === "demo" ? API.demolition().undoLastAdd() : API.projection().undoLastAction());
      renderB3dAll(); renderIsland();
    });
    document.getElementById("b3d-settings-btn").addEventListener("click", () => openOverlay("settings"));
    document.getElementById("b3d-trig-browse").addEventListener("click", () => { state.b3dDrawer = state.b3dDrawer === "browse" ? null : "browse"; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
    document.getElementById("b3d-trig-planner").addEventListener("click", () => { state.b3dDrawer = state.b3dDrawer === "planner" ? null : "planner"; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
    document.getElementById("b3d-trig-proj").addEventListener("click", () => { state.b3dDrawer = state.b3dDrawer === "proj" ? null : "proj"; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
    document.getElementById("b3d-trig-demo").addEventListener("click", () => { state.b3dDrawer = state.b3dDrawer === "demo" ? null : "demo"; renderB3dControls(); renderB3dContextPill(); renderB3dDrawer(); });
    document.getElementById("b3d-facing-btn").addEventListener("click", e => {
      e.stopPropagation();
      state.b3dCompassOpen = !state.b3dCompassOpen;
      document.getElementById("b3d-compass-pop").classList.toggle("open", state.b3dCompassOpen);
    });
    document.querySelectorAll("[data-bface]").forEach(b => b.addEventListener("click", () => {
      toast(API.projection().setPlacementFacing(b.dataset.bface));
      state.b3dCompassOpen = false;
      document.getElementById("b3d-compass-pop").classList.remove("open");
      renderB3dControls();
    }));
    document.getElementById("b3d-proj-toggle").addEventListener("click", () => { toast(API.projection().toggleProjectionMode()); renderB3dControls(); });
    document.getElementById("b3d-auto-toggle").addEventListener("click", () => { toast(API.projection().toggleAutoBuild()); renderB3dControls(); syncGlobalBars(); });
    document.getElementById("b3d-ae2-toggle").addEventListener("click", () => { toast(API.projection().setUseAe2DirectPickBlock(!API.projection().getStatus().useAe2DirectPickBlock)); renderB3dControls(); });
    document.getElementById("b3d-rts-cam-btn").addEventListener("click", () => { toast(API.world().toggleRtsCamera()); renderB3dControls(); });
    document.getElementById("b3d-stop-btn").addEventListener("click", () => { toast(API.stopAll()); publishIslandNotice("一键急停", "全部建造与拆除已停止", "err", 2000); renderB3dControls(); syncGlobalBars(); });

    // Click on open 3D viewport
    document.getElementById("b3d-click-stage").addEventListener("click", e => {
      if (!state.worldMode) return;
      const gx = 135 + Math.round((e.clientX / window.innerWidth) * 24);
      const gz = -40 + Math.round((e.clientY / window.innerHeight) * 24);
      const pos = { x: gx, y: 65, z: gz };

      // Unified Original rtsbuilding Cuboid Selection (Point A -> Point B + 6-Axis Handles)
      if (isCuboidModeActive()) {
        const c = state.b3dCuboid;
        if (!c.a || (c.a && c.b)) {
          state.b3dCuboid = { tool: state.b3dTool, a: { x: gx, y: 64, z: gz }, b: null, screenA: { x: e.clientX, y: e.clientY }, screenB: null };
          toast(`已设定长方体角点 A (${gx}, 64, ${gz})，请再点击一处确定对角点 B`);
        } else {
          const gyB = Math.min(72, Math.max(66, 64 + Math.max(2, Math.round(Math.abs(e.clientY - c.screenA.y) / 36))));
          state.b3dCuboid.b = { x: gx, y: gyB, z: gz };
          state.b3dCuboid.screenB = { x: e.clientX, y: e.clientY };
          const m = getCuboidMetrics();
          toast(`已框出长方体 ${m.sizeText} (${m.vol} 格)：可点击红/绿/蓝轴柄微调各面，再点确认执行`);
        }
        renderB3dAll(); renderIsland();
        return;
      }

      if (state.b3dTool === "demolish") {
        if (state.b3dDemoMode === "INSTANT") {
          toast(API.demolition().mineSingleBlockNow(pos, "准星目标方块"));
        } else {
          toast(API.demolition().addBlock(pos, `目标方块 (${state.b3dDemoMode})`, state.b3dDemoMode));
          state.b3dPins.push({ id: "pin" + Date.now(), kind: "demo", x: e.clientX, y: e.clientY, abbr: "拆", color: "#F43F5E", label: `安全拆(${state.b3dDemoMode}) @${gx},${gz}` });
        }
      } else if (state.b3dTool === "blueprint") {
        const bps = API.blueprints().getAll();
        const bp = bps.find(b => b.id === state.bpSelectedId) || bps[0];
        if (bp) {
          toast(API.blueprints().placeAsProjections(bp.id));
          state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: e.clientX, y: e.clientY, abbr: "蓝", color: bp.color, label: `${bp.name.slice(0, 8)} @${gx},${gz}` });
        }
      } else if (state.b3dTool === "culling") {
        state.b3dCullingEnabled = true;
        state.b3dCullY = Math.max(32, Math.min(128, 52 + Math.round((1 - e.clientY / window.innerHeight) * 44)));
        toast(`已按点击高度设定隐藏遮蔽切片：隐藏 Y > ${state.b3dCullY} 上方遮挡方块`);
      } else if (state.b3dTool === "wrench") {
        toast(API.world().wrenchConnect(pos, state.b3dWrenchSide));
      } else if (state.b3dTool === "nav") {
        toast(state.b3dNavAction === "use" ? API.world().useItemOnBlock(pos, "手持工具") : API.world().walkTo(pos));
      } else if (state.b3dTool === "box") {
        const it = B3D_HOTBAR[state.b3dHotbarIdx];
        toast(API.projection().addProjection(pos, it, API.projection().getStatus().placementFacing, `框选(${state.b3dBoxFill})`));
        state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: e.clientX, y: e.clientY, abbr: it.abbr, color: it.color, label: `${it.name.slice(0, 6)} @${gx},${gz}` });
      } else {
        // Unified Auto-Match Projection: Multiblock -> StructureLib Hologram | Single Block -> Virtual Ghost!
        const it = B3D_HOTBAR[state.b3dHotbarIdx];
        if (isMultiblockItem(it)) {
          toast(API.projection().startStructureLibAutoBuild(pos, state.b3dStructClicks));
          API.projection().addProjection(pos, it, API.projection().getStatus().placementFacing, "自动全息多方块");
          state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: e.clientX, y: e.clientY, abbr: "全", color: "#F59E0B", label: `❖自动全息 ${it.name.slice(0, 8)} @${gx},${gz}` });
          publishIslandNotice("自动匹配全息多方块", `${it.name} · StructureLib`, "ok", 2000);
        } else {
          toast(API.projection().addProjection(pos, it, API.projection().getStatus().placementFacing, "自动单方块虚拟投影"));
          state.b3dPins.push({ id: "pin" + Date.now(), kind: "proj", x: e.clientX, y: e.clientY, abbr: it.abbr, color: it.color, label: `◫单格虚影 ${it.name.slice(0, 6)} @${gx},${gz}` });
        }
      }
      renderB3dAll(); renderIsland();
    });

    // Global dismiss & keyboard shortcuts
    document.getElementById("mp-overlay-mask").addEventListener("click", e => { if (e.target.id === "mp-overlay-mask") closeOverlay(); });
    document.addEventListener("click", e => {
      if (state.islandExpanded && !e.target.closest("#dynamic-island")) {
        state.islandExpanded = false;
        renderIsland(); pulseIslandSpring(0.95);
      }
      if (state.queuePopoverOpen && !e.target.closest("#mp-queue-popover, #bar-queue-btn")) {
        state.queuePopoverOpen = false;
        document.getElementById("mp-queue-popover").classList.remove("open");
      }
      if (state.b3dCompassOpen && !e.target.closest("#b3d-compass-pop, #b3d-facing-btn")) {
        state.b3dCompassOpen = false;
        document.getElementById("b3d-compass-pop").classList.remove("open");
      }
    });

    document.addEventListener("keydown", e => {
      if (e.target.tagName === "INPUT" || e.target.tagName === "TEXTAREA" || e.target.tagName === "SELECT") return;
      if (e.key === "[" || e.key === "]") {
        const idx = THEMES.findIndex(t => t.id === state.themeId);
        const next = THEMES[(idx + (e.key === "]" ? 1 : -1) + THEMES.length) % THEMES.length];
        applyTheme(next.id, { wave: true });
        if (state.route === "home") renderStage();
      } else if (e.key === "Escape") {
        if (state.overlay) closeOverlay();
        else if (state.islandExpanded) { state.islandExpanded = false; renderIsland(); }
        else if (state.worldMode) toggleWorldMode(false);
      } else if ((e.key === "p" || e.key === "P") && !e.ctrlKey) {
        toast(API.stopAll()); publishIslandNotice("一键急停", "全部自动化与建造已停止", "err", 2200); syncGlobalBars();
      } else if (state.worldMode && e.key >= "1" && e.key <= "6") {
        state.b3dHotbarIdx = parseInt(e.key, 10) - 1;
        renderB3dHotbar(); renderB3dContextPill(); renderIsland();
      } else if (state.worldMode && (e.key === "r" || e.key === "R")) {
        toast(API.projection().rotatePlacementFacing(1)); renderB3dControls();
      } else if (state.worldMode && e.ctrlKey && e.key.toLowerCase() === "z") {
        e.preventDefault();
        document.getElementById("b3d-undo-btn").click();
      }
    });

    // Initial render (default: 1:1 MuoniumPlayer v2.7.1 Liquid Glass + 3-column NEI preset!)
    document.getElementById("viewport-frame").classList.toggle("show-nei", state.showNei);
    document.body.classList.toggle("b3d-nei", state.showNei);
    document.getElementById("header-nei-btn").classList.toggle("active", state.showNei);
    window.GTNH_UI.WorldBackdrop.setScene(state.scene);
    applyTheme("mp-liquid-glass", { wave: false });
    syncMuoniumModButton();
    renderNeiMock();
    renderSidebarPinned();
    renderB3dAll();
    syncGlobalBars();
    navigate("home", false);
    startIslandTicker();
  }

  document.addEventListener("DOMContentLoaded", init);
})();
