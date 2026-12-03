window.GTNH_UI = window.GTNH_UI || {};

/**
 * 1:1 Client-Side Mock Implementation of com.gtnhrts.api.ui.RtsUiApi
 * Strictly mirrors every subsystem, snapshot, method name, enum, and UiActionResult
 * documented in UI_API_REFERENCE.md so the UI template maps directly into GTNH Java/Skija.
 */
window.RtsUiApi = (function () {
  const ok = (message, code = "OK") => ({ ok: true, code, message });
  const err = (message, code = "INVALID_ARG") => ({ ok: false, code, message });

  // ===========================================================================
  // Internal Reactive State backing all 13 Subsystems
  // ===========================================================================
  const state = {
    modVersion: "0.9.4-gtnh2.9.0",
    lastNotice: "已连接 AE2 无线终端 · 基地索引 18 个可读容器",
    inWorld: true,
    dimensionId: 0,
    dimensionName: "主世界 (Overworld)",
    playerFeet: { x: 142, y: 65, z: -28 },
    lookedBlock: { x: 145, y: 65, z: -26, name: "电动高炉控制器 (EBF)" },
    rtsCameraEnabled: false,
    recoverableJob: {
      available: true,
      summary: "纳米处理器 ×16（已完成 3/5 阶段，上次在 HV 化学反应釜 #1 处中断）"
    },

    // --- 2. AI Assistant (AiUiApi) ---
    ai: {
      busy: false,
      activePhase: "就绪",
      nextMsgId: 4,
      listeners: new Set(),
      config: {
        apiEnabled: true,
        baseUrl: "https://api.deepseek.com/v1",
        apiKey: "sk-gtnh-demo-9f2a8c1e7b44",
        model: "deepseek-chat",
        maxToolRounds: 6,
        systemPromptExtra: "优先使用 AE2 无线终端直拉；拆除前务必防 3x3 误拆。",
        localServerEnabled: true,
        localServerPort: 25575,
        localServerToken: "",
        localServerRunning: true,
        localServerBoundPort: 25575
      },
      messages: [
        { id: 1, role: "SYSTEM", text: "GTNH-RTS AI 指挥官已就绪（纯客户端 Function Calling，内置 26 项模组工具）。", time: "23:18" },
        { id: 2, role: "USER", text: "帮我检查一下合成 16 个纳米处理器还缺什么料，顺便看看附近铝土矿脉。", time: "23:19" },
        {
          id: 3, role: "TOOL_CALL", time: "23:19",
          toolName: "plan_craft",
          toolArgsJson: '{"query":"纳米处理器","count":16}',
          toolResultJson: '{"stages":5,"parallelMachines":3,"missing":[{"item":"gt.metaitem.01@32702","name":"环氧树脂基板","need":16,"stock":12,"missing":4}]}'
        },
        {
          id: 4, role: "TOOL_CALL", time: "23:19",
          toolName: "find_nearest_veins",
          toolArgsJson: '{"query":"铝土","radiusChunks":24,"maxResults":3}',
          toolResultJson: '{"veins":[{"name":"铝土矿脉 (Bauxite)","x":268,"y":58,"z":-108,"dist":148}]}'
        },
        { id: 5, role: "ASSISTANT", text: "已规划完成：\n1. **纳米处理器 ×16** 共 5 个阶段，当前 3 台并行机器就绪，仅缺 **环氧树脂基板 ×4**（可点击一键补造或直接启动队列）。\n2. 最近 **铝土矿脉** 位于 `(268, 58, -108)`，距你 **148 米**，已在 OreSim 雷达标出。", time: "23:19" }
      ],
      providerPresets: [
        { id: "OPENAI",          name: "OpenAI",           baseUrl: "https://api.openai.com/v1",                         model: "gpt-4o-mini" },
        { id: "DEEPSEEK",        name: "DeepSeek",         baseUrl: "https://api.deepseek.com/v1",                       model: "deepseek-chat" },
        { id: "SILICONFLOW",     name: "SiliconFlow 硅基", baseUrl: "https://api.siliconflow.cn/v1",                     model: "Qwen/Qwen2.5-72B-Instruct" },
        { id: "QWEN_DASHSCOPE",  name: "通义千问 DashScope", baseUrl: "https://dashscope.aliyuncs.com/compatible-mode/v1", model: "qwen-plus" },
        { id: "GEMINI_OPENAI",   name: "Gemini OpenAI 兼容", baseUrl: "https://generativelanguage.googleapis.com/v1beta/openai", model: "gemini-2.5-flash" },
        { id: "OLLAMA_LOCAL",    name: "Ollama 本地",       baseUrl: "http://127.0.0.1:11434/v1",                         model: "qwen2.5:14b" },
        { id: "LM_STUDIO_LOCAL", name: "LM Studio 本地",    baseUrl: "http://127.0.0.1:1234/v1",                          model: "local-model" }
      ],
      quickPrompts: [
        "帮我合成一个砖高炉",
        "规划 16 个纳米处理器并查缺料",
        "扫描附近铝土矿脉并开启 ESP",
        "预览粘性树脂甘蔗 CropsNH 杂交路线",
        "把准星箱子加入存储白名单",
        "启动准星多方块 StructureLib 全息建造"
      ],
      tools: [
        { name: "get_status",              desc: "获取基地全局实时状态快照",             schema: '{}' },
        { name: "stop_all",                desc: "一键紧急停止全部自动化任务",            schema: '{}' },
        { name: "search_items",            desc: "中英文/注册ID模糊搜索物品与库存",       schema: '{"query":"string","limit":"int"}' },
        { name: "query_stock",             desc: "查询背包+AE2+可读箱子合并库存",        schema: '{"filter":"string","limit":"int"}' },
        { name: "plan_craft",              desc: "预览多阶段合成树与缺料明细",            schema: '{"query":"string","count":"int"}' },
        { name: "start_craft",             desc: "启动多阶段自动合成任务",                schema: '{"query":"string","count":"int"}' },
        { name: "add_to_queue",            desc: "向生产队列添加或增减数量",              schema: '{"query":"string","delta":"int"}' },
        { name: "start_queue_all",         desc: "扫描并执行全部生产队列",                schema: '{}' },
        { name: "pin_recipe",              desc: "钉选物品指定配方或机器",                schema: '{"item":"string","machine":"string"}' },
        { name: "scan_stations",           desc: "扫描玩家周围机器、工作站与箱子",        schema: '{}' },
        { name: "cleanup_machine",         desc: "清理机器残留物品与流体(保留电路)",      schema: '{"x":"int","y":"int","z":"int"}' },
        { name: "fetch_from_storage",      desc: "从 AE2/可读箱子提取指定物品",          schema: '{"query":"string","count":"int"}' },
        { name: "deposit_surplus",         desc: "自动整理背包多余物品存仓",              schema: '{"freeSlots":"int"}' },
        { name: "set_storage_filter",      desc: "切换箱子黑/白/混合名单模式与半径",      schema: '{"mode":"BLACKLIST|WHITELIST|HYBRID","radius":"int"}' },
        { name: "add_projection",          desc: "在指定坐标添加 3D 幽灵投影方块",        schema: '{"x":"int","y":"int","z":"int","item":"string"}' },
        { name: "start_structurelib",      desc: "触发 GT 多方块 StructureLib 全息建造",  schema: '{"maxClicks":"int"}' },
        { name: "add_demolition_box",      desc: "添加 3D 区域至 GTNH 安全 1x1 拆除队列", schema: '{"x1":"int","y1":"int","z1":"int","x2":"int","y2":"int","z2":"int"}' },
        { name: "preview_crop_mutation",   desc: "预览 CropsNH 多步杂交与双层土壤方案",   schema: '{"targetCrop":"string"}' },
        { name: "start_crop_mutation",     desc: "自动建田执行 CropsNH 杂交狙击",        schema: '{"targetCrop":"string"}' },
        { name: "start_bee_breeding",      desc: "启动林业/Gendustry 自动育种",          schema: '{"targetSpecies":"string"}' },
        { name: "solve_tc4_research",      desc: "自动解开当前打开的神秘时代4研究台",     schema: '{}' },
        { name: "find_nearest_veins",      desc: "OreSim 预测最近 GTNH 矿脉坐标",        schema: '{"query":"string","radiusChunks":"int"}' },
        { name: "find_nearest_oil",        desc: "OreSim 预测最近地下流体油田",           schema: '{"query":"string","radiusRegions":"int"}' },
        { name: "mine_nearest_vein",       desc: "启动 Baritone 种子引导自动挖矿",        schema: '{"query":"string"}' },
        { name: "craft_tinkers_tool",      desc: "冶炼炉定制多部件匠魂工具",              schema: '{"tool":"string","head":"string","rod":"string"}' },
        { name: "walk_to",                 desc: "Baritone 寻路至目标坐标",               schema: '{"x":"int","y":"int","z":"int"}' }
      ]
    },

    // --- 3. Crafting, Search, Stock, Queue & Stations (CraftingUiApi) ---
    crafting: {
      runningQueue: true,
      pauseNewDispatches: false,
      ae2WirelessLinked: true,
      cachedStorageCount: 18,
      selectedQueueIndex: 0,
      catalog: [
        { key: "gregtech:gt.metaitem.01@32703", name: "纳米处理器 (Nano Processor)",    abbr: "芯", tier: "HV", color: "#22D3EE", craftable: true, stock: 6 },
        { key: "gregtech:gt.blockmachines@1000", name: "电动高炉控制器 (EBF)",          abbr: "炉", tier: "HV", color: "#F59E0B", craftable: true, stock: 1 },
        { key: "gregtech:gt.blockmachines@1102", name: "HV 化学反应釜",                  abbr: "釜", tier: "HV", color: "#38BDF8", craftable: true, stock: 2 },
        { key: "gregtech:gt.blockmachines@1172", name: "超净间控制器 (Cleanroom)",       abbr: "净", tier: "HV", color: "#A855F7", craftable: true, stock: 1 },
        { key: "gregtech:gt.blockmachines@1126", name: "HV 蒸馏塔控制器 (Distillation)", abbr: "塔", tier: "HV", color: "#F97316", craftable: true, stock: 1 },
        { key: "gregtech:gt.blockmachines@1169", name: "大型化学反应釜控制器 (LCR)",     abbr: "大", tier: "HV", color: "#0EA5E9", craftable: true, stock: 1 },
        { key: "gregtech:gt.blockmachines@1002", name: "真空冷冻机控制器 (Freezer)",     abbr: "冻", tier: "HV", color: "#67E8F9", craftable: true, stock: 1 },
        { key: "gregtech:gt.blockmachines@140",  name: "砖高炉控制器 (B.B.F)",           abbr: "砖", tier: "LV", color: "#EA580C", craftable: true, stock: 2 },
        { key: "gregtech:gt.blockcasings5@1",    name: "白铜线圈方块 (Cupronickel Coil)",abbr: "圈", tier: "MV", color: "#FB923C", craftable: true, stock: 24 },
        { key: "gregtech:gt.blockcasings5@2",    name: "坎塔尔线圈方块 (Kanthal Coil)",  abbr: "坎", tier: "HV", color: "#FACC15", craftable: true, stock: 16 },
        { key: "gregtech:gt.blockcasings@11",    name: "耐热机械方块 (Heat Proof)",      abbr: "热", tier: "MV", color: "#64748B", craftable: true, stock: 64 },
        { key: "gregtech:gt.blockcasings3@11",   name: "超净间过滤方块 (Filter Casing)", abbr: "滤", tier: "HV", color: "#C084FC", craftable: true, stock: 64 },
        { key: "gregtech:gt.blockmachines@43",   name: "HV 能源仓 (Energy Hatch)",       abbr: "能", tier: "HV", color: "#EAB308", craftable: true, stock: 4 },
        { key: "gregtech:gt.blockmachines@5132", name: "不锈钢流体管 (Fluid Pipe)",      abbr: "管", tier: "HV", color: "#94A3B8", craftable: true, stock: 48 },
        { key: "gregtech:gt.blockmachines@1423", name: "HV 银质电缆 (Silver Cable)",     abbr: "缆", tier: "HV", color: "#FDE047", craftable: true, stock: 96 },
        { key: "gregtech:gt.metaitem.01@32702",  name: "环氧树脂基板 (Epoxy Board)",     abbr: "板", tier: "HV", color: "#D97706", craftable: true, stock: 12 },
        { key: "gregtech:gt.metaitem.01@11028",  name: "钛锭 (Titanium Ingot)",          abbr: "钛", tier: "EV", color: "#C084FC", craftable: true, stock: 148 },
        { key: "gregtech:gt.metaitem.01@11306",  name: "不锈钢锭 (Stainless Steel)",     abbr: "钢", tier: "HV", color: "#94A3B8", craftable: true, stock: 420 },
        { key: "gregtech:gt.metaitem.01@32602",  name: "HV 电动马达 (Electric Motor)",   abbr: "马", tier: "HV", color: "#34D399", craftable: true, stock: 24 },
        { key: "appliedenergistics2:tile.BlockController", name: "AE2 ME 控制器",        abbr: "ME", tier: "EV", color: "#6366F1", craftable: true, stock: 3 },
        { key: "appliedenergistics2:tile.BlockCableBus@16", name: "AE2 智能线缆 (Smart)", abbr: "线", tier: "EV", color: "#818CF8", craftable: true, stock: 32 },
        { key: "appliedenergistics2:item.ToolWirelessTerminal", name: "AE2 无线合成终端", abbr: "终", tier: "EV", color: "#4F46E5", craftable: true, stock: 1 },
        { key: "fluid:molten.polyethylene",      name: "熔融聚乙烯 (Polyethylene)",      abbr: "液", tier: "MV", color: "#60A5FA", craftable: true, stock: 46000, fluid: true },
        { key: "fluid:sulfuricacid",             name: "硫酸 (Sulfuric Acid)",           abbr: "酸", tier: "MV", color: "#FACC15", craftable: true, stock: 32000, fluid: true }
      ],
      queue: [
        {
          id: "q1", key: "gregtech:gt.metaitem.01@32703", name: "纳米处理器 (Nano Processor)", abbr: "芯", tier: "HV", color: "#22D3EE",
          count: 16, status: "running", progress: 64, stagesDone: 3, stagesTotal: 5, parallel: 3, eta: "01:42",
          summary: "HV 电路组装机 #1 (超净间) · 并行 3 台运行中"
        },
        {
          id: "q2", key: "gregtech:gt.blockmachines@1102", name: "HV 化学反应釜", abbr: "釜", tier: "HV", color: "#38BDF8",
          count: 4, status: "ready", progress: 0, stagesDone: 0, stagesTotal: 3, parallel: 0, eta: "00:55",
          summary: "原料已通过 AE2 无线终端校验就绪"
        },
        {
          id: "q3", key: "gregtech:gt.metaitem.01@11028", name: "热钛锭 → 真空冷冻机", abbr: "钛", tier: "EV", color: "#C084FC",
          count: 64, status: "missing", progress: 18, stagesDone: 1, stagesTotal: 4, parallel: 1, eta: "缺氯气 4B",
          summary: "电动高炉 (3600K) · 等待氯气被动产线补充"
        }
      ],
      pinnedRecipes: [
        { item: "熔融聚乙烯", machine: "HV 化学反应釜 · 电路 #1 (氧气加速路线)" },
        { item: "硅晶圆 (Silicon Wafer)", machine: "电动高炉 #1 · 镍铬线圈" },
        { item: "纳米处理器", machine: "HV 电路组装机 · 焊锡路线" }
      ],
      stations: [
        { id: "st1", type: "MULTIBLOCK", name: "电动高炉 (EBF · 3600K)", tier: "HV", pos: { x: 138, y: 65, z: -22 }, dist: 7.2,  state: "运行中 74%", cleanroom: false, blacklisted: false, whitelisted: true },
        { id: "st2", type: "MULTIBLOCK", name: "真空冷冻机 (Vacuum Freezer)", tier: "EV", pos: { x: 148, y: 65, z: -22 }, dist: 8.5, state: "空闲就绪", cleanroom: false, blacklisted: false, whitelisted: true },
        { id: "st3", type: "GT_MACHINE", name: "HV 电路组装机 #1", tier: "HV", pos: { x: 132, y: 68, z: -34 }, dist: 12.0, state: "并行加工 64%", cleanroom: true, blacklisted: false, whitelisted: true },
        { id: "st4", type: "GT_MACHINE", name: "HV 化学反应釜 #1", tier: "HV", pos: { x: 135, y: 68, z: -34 }, dist: 10.1, state: "并行加工 81%", cleanroom: true, blacklisted: false, whitelisted: true },
        { id: "st5", type: "GT_MACHINE", name: "HV 装配机 #2", tier: "HV", pos: { x: 140, y: 65, z: -36 }, dist: 9.4, state: "空闲就绪", cleanroom: false, blacklisted: false, whitelisted: false },
        { id: "st6", type: "STORAGE",    name: "AE2 ME 驱动中枢 (1,482 种)", tier: "EV", pos: { x: 144, y: 65, z: -29 }, dist: 2.2, state: "无线直连", cleanroom: false, blacklisted: false, whitelisted: true },
        { id: "st7", type: "STORAGE",    name: "抽屉墙 · 矿产主区", tier: "MV", pos: { x: 152, y: 65, z: -32 }, dist: 10.8, state: "已缓存 312 项", cleanroom: false, blacklisted: false, whitelisted: true },
        { id: "st8", type: "STORAGE",    name: "乙烯被动产线缓冲箱", tier: "HV", pos: { x: 162, y: 65, z: -18 }, dist: 22.4, state: "已屏蔽(被动保护)", cleanroom: false, blacklisted: true, whitelisted: false }
      ]
    },

    // --- 4. Storage Filter & Ranges (StorageUiApi) ---
    storage: {
      filterMode: "HYBRID", // BLACKLIST | WHITELIST | HYBRID
      horizontalRadius: 48, // 4..256
      verticalRadius: 16,   // 0=球形, 1..128=圆柱限高
      whitelistRespectsRange: true,
      hybridIncludeInRange: true,
      allowAe2InWhitelistMode: true,
      readableChestCount: 18,
      whitelistBlocks: [
        { pos: { x: 144, y: 65, z: -29 }, label: "AE2 ME 驱动中枢" },
        { pos: { x: 152, y: 65, z: -32 }, label: "抽屉墙控制器" }
      ],
      whitelistRegions: [
        { id: "wr1", label: "主基地仓库区", c1: { x: 128, y: 60, z: -48 }, c2: { x: 160, y: 74, z: -18 } }
      ],
      blacklistBlocks: [
        { pos: { x: 162, y: 65, z: -18 }, label: "乙烯缓冲箱" }
      ],
      blacklistRegions: [
        { id: "br1", label: "废料回收区", c1: { x: 170, y: 62, z: -10 }, c2: { x: 178, y: 70, z: -2 } }
      ],
      passiveBlockedBlocks: [
        { pos: { x: 162, y: 65, z: -18 }, label: "聚乙烯反应釜输出箱" },
        { pos: { x: 165, y: 65, z: -15 }, label: "硫酸蒸馏塔储罐" }
      ],
      passiveBlockedRegions: [
        { id: "pr1", label: "石化被动产线保护区", c1: { x: 158, y: 64, z: -22 }, c2: { x: 174, y: 76, z: -8 } }
      ]
    },

    // --- 5. RTS Projection & StructureLib (ProjectionUiApi) ---
    projection: {
      projectionModeEnabled: true,
      autoBuildEnabled: true,
      useAe2DirectPickBlock: true,
      useStructureLibAutoBuild: true,
      placementFacing: "NORTH", // NORTH | EAST | SOUTH | WEST
      projections: [
        { id: "p1", pos: { x: 144, y: 65, z: -24 }, name: "HV 化学反应釜", abbr: "釜", tier: "HV", color: "#38BDF8", facing: "NORTH", group: "环氧产线", status: "BUILDING" },
        { id: "p2", pos: { x: 145, y: 65, z: -24 }, name: "不锈钢流体管", abbr: "管", tier: "HV", color: "#94A3B8", facing: "EAST",  group: "环氧产线", status: "PENDING" },
        { id: "p3", pos: { x: 146, y: 65, z: -24 }, name: "超净间过滤方块", abbr: "净", tier: "HV", color: "#A855F7", facing: "NORTH", group: "超净间扩建", status: "PENDING" },
        { id: "p4", pos: { x: 147, y: 65, z: -24 }, name: "HV 银质电缆", abbr: "缆", tier: "HV", color: "#FACC15", facing: "EAST",  group: "供电干线", status: "FAILED" }
      ],
      undoStack: []
    },

    // --- 6. Safe 1x1 Demolition Queue (DemolitionUiApi) ---
    demolition: {
      autoDemolishEnabled: false,
      avoidAoETools: true,          // 防 3x3 误拆
      postBreakCooldownTicks: 3,    // 0..10 tick
      targets: [
        { id: "d1", pos: { x: 150, y: 65, z: -20 }, name: "旧 LV 导线管", mode: "SINGLE", status: "QUEUED" },
        { id: "d2", pos: { x: 151, y: 65, z: -20 }, name: "旧 LV 导线管", mode: "CONNECTED", status: "QUEUED" },
        { id: "d3", pos: { x: 152, y: 65, z: -20 }, name: "损坏青铜外壳", mode: "BOX", status: "QUEUED" }
      ],
      undoStack: []
    },

    // --- 7A. CropsNH (CropsUiApi) ---
    crops: {
      available: true,
      busy: false,
      activeTask: "待机（已完成 1 轮粘性树脂甘蔗提属性）",
      selectedTarget: "Stickreed (粘性树脂甘蔗)",
      maxGr: 21, maxGa: 31, maxRe: 0,
      zones: [
        { id: "farm_north", name: "北区双层杂交田", x1: 112, z1: -64, x2: 124, z2: -52, cropY: 65, underSoil: "铁块 (y-2 狙击槽)" },
        { id: "farm_stat",  name: "属性提纯温棚",   x1: 112, z1: -48, x2: 120, z2: -40, cropY: 65, underSoil: "标准耕地 + 水合器" }
      ],
      mutations: [
        { id: "cropsnh:stickreed",  target: "Stickreed (粘性树脂甘蔗)", steps: ["甘蔗 × 甘蔗 → Stickreed"], y1: "湿润耕地", y2: "橡胶木原木 (可选加速)", tier: 4 },
        { id: "cropsnh:rape",       target: "Rape (油菜)",             steps: ["小麦 × 蒲公英 → Rape"], y1: "湿润耕地", y2: "无特殊要求", tier: 2 },
        { id: "cropsnh:salty_root", target: "Salty Root (盐根)",       steps: ["甘蔗 × 胡萝卜 → Salty Root"], y1: "湿润耕地", y2: "沙子 / 盐矿块", tier: 4 },
        { id: "cropsnh:tine",       target: "Tine (锡矿作物)",          steps: ["甘蔗 × Stickreed → Tine"], y1: "湿润耕地", y2: "锡块 (y-2 必须狙击！)", tier: 5 },
        { id: "cropsnh:ferru",      target: "Ferru (铁矿作物)",         steps: ["小麦 + 南瓜 → Dandelion", "Dandelion × Reed → Ferru"], y1: "湿润耕地", y2: "铁块 (y-2 必须狙击！)", tier: 6 },
        { id: "cropsnh:coppon",     target: "Coppon (铜矿作物)",        steps: ["Ferru × 甘蔗 → Coppon"], y1: "湿润耕地", y2: "铜块 (y-2 必须狙击！)", tier: 6 },
        { id: "cropsnh:redwheat",   target: "Redwheat (红石小麦)",      steps: ["小麦 × 地狱疣 → Redwheat"], y1: "湿润耕地", y2: "红石块 (光照 5–12)", tier: 6 },
        { id: "cropsnh:glowheat",   target: "Glowheat (荧石麦)",        steps: ["Redwheat × 金胡萝卜 → Glowheat"], y1: "湿润耕地", y2: "荧石块 (y-2 必须狙击！)", tier: 6 },
        { id: "cropsnh:bauxia",     target: "Bauxia (铝土作物)",        steps: ["Ferru × 甘蔗 → Bauxia"], y1: "湿润耕地", y2: "铝块 / 铝土矿块 (y-2 狙击)", tier: 6 },
        { id: "cropsnh:plumbilia",  target: "Plumbilia (铅矿作物)",     steps: ["Ferru × Tine → Plumbilia"], y1: "湿润耕地", y2: "铅块 (y-2 必须狙击！)", tier: 6 },
        { id: "cropsnh:argentia",   target: "Argentia (银矿作物)",      steps: ["Plumbilia × Aurelia → Argentia"], y1: "湿润耕地", y2: "银块 (y-2 必须狙击！)", tier: 7 },
        { id: "cropsnh:aurelia",    target: "Aurelia (金矿作物)",       steps: ["Ferru × Tulip → Aurelia"], y1: "湿润耕地", y2: "金块 (y-2 必须狙击！)", tier: 8 },
        { id: "cropsnh:tearstalks", target: "Tearstalks (恶魂之泪草)",  steps: ["地狱疣 × 荧石麦 → Tearstalks"], y1: "湿润耕地", y2: "灵魂沙 / 恶魂之泪块", tier: 8 },
        { id: "cropsnh:oilberries", target: "Oilberries (石油浆果)",    steps: ["地狱疣 × Stickreed → Oilberries"], y1: "湿润耕地", y2: "油砂矿 / 煤炭块", tier: 9 },
        { id: "cropsnh:titania",    target: "Titania (钛矿作物)",       steps: ["Bauxia × Aurelia → Titania"], y1: "湿润耕地", y2: "钛块 (y-2 必须狙击！)", tier: 9 },
        { id: "cropsnh:diareed",    target: "Diareed (钻石芦苇)",       steps: ["Aurelia × Oilberries → Diareed"], y1: "湿润耕地", y2: "钻石块 (y-2 必须狙击！)", tier: 12 }
      ]
    },

    // --- 7B. Forestry / Gendustry Bees (BeesUiApi) ---
    bees: {
      available: true,
      busy: false,
      activeTarget: "Imperial (帝王蜂)",
      apiaries: [
        { name: "工业蜂箱 #1 (Gendustry)", pos: { x: 118, y: 65, z: -24 }, queen: "Noble (贵族蜂)", progress: 72 },
        { name: "工业蜂箱 #2 (Gendustry)", pos: { x: 120, y: 65, z: -24 }, queen: "Majestic (威严蜂)", progress: 48 },
        { name: "原版蜂箱 #3",             pos: { x: 122, y: 65, z: -24 }, queen: "Cultivated (培育蜂)", progress: 91 }
      ],
      mutations: [
        { target: "Imperial (帝王蜂)",    parents: "Noble × Majestic",      chance: "8%",  note: "产出蜂王浆 (Royal Jelly)" },
        { target: "Industrious (勤劳蜂)", parents: "Unweary × Diligent",    chance: "8%",  note: "产出花粉团 (Pollen)" },
        { target: "Oil (石油蜂)",         parents: "Ocean × Primeval",      chance: "8%",  note: "稳定产原油蜂脾 (HV/EV)" },
        { target: "Redstone (红石蜂)",    parents: "Industrious × Demonic", chance: "8%",  note: "稳定产红石粉与萤石" },
        { target: "Titanium (钛蜂)",      parents: "Imperial × Metallic",   chance: "5%",  note: "需下方放置钛块" },
        { target: "Tungsten (钨蜂)",      parents: "Heroic × Titanium",     chance: "5%",  note: "需下方放置钨块 (IV)" },
        { target: "Platinum (铂蜂)",      parents: "Diamond × Chrome",      chance: "3%",  note: "铂系产线辅助来源" },
        { target: "Uranium (铀蜂)",       parents: "Avenging × Radioactive",chance: "4%",  note: "核电燃料稳定产出" },
        { target: "Plutonium (钚蜂)",     parents: "Uranium × Rusty",       chance: "2%",  note: "需下方放置钚块" },
        { target: "Naquadah (硅岩蜂)",    parents: "Ender × Uranium",       chance: "2%",  note: "IV+ 后期核心蜂种" }
      ]
    },

    // --- 7C. Thaumcraft 4 (Tc4UiApi) ---
    tc4: {
      available: true,
      tableOpen: true,
      currentNote: "高阶要素链接 · 炼金离心机研究笔记",
      missingAspects: 6,
      lastSolved: "刚刚已自动连线 14 格六边形节点（耗时 0.42s）"
    },

    // --- 7D. OreSim (OreSimUiApi) ---
    oresim: {
      seed: "-482910482193847102",
      seedSet: true,
      miningActive: false,
      miningTarget: "",
      espEnabled: true,
      espStyle: "OUTLINE_BEAM", // BOX | OUTLINE_BEAM | CENTER_ONLY
      espRangeBlocks: 256,
      showVeinCenters: true,
      showFluidFields: true,
      showAllVeinsInEsp: false,
      veins: [
        { id: "bauxite",   name: "铝土矿脉 (Bauxite)",       dim: "主世界", x: 268, y: 58, z: -108, dist: 148, color: "#EAB308", esp: true,  tier: "HV" },
        { id: "ilmenite",  name: "钛铁矿脉 (Ilmenite)",      dim: "主世界", x: -44, y: 42, z: 162,  dist: 266, color: "#C084FC", esp: true,  tier: "EV" },
        { id: "manganese", name: "锰矿脉 (Manganese)",       dim: "下界",   x: 84,  y: 36, z: -214, dist: 194, color: "#F43F5E", esp: true,  tier: "HV" },
        { id: "copper",    name: "黄铜/四面铜矿脉 (Copper)",  dim: "主世界", x: 192, y: 64, z: 42,   dist: 86,  color: "#F97316", esp: false, tier: "LV" },
        { id: "mica",      name: "云母矿脉 (Mica)",          dim: "主世界", x: -120, y: 31, z: -96, dist: 271, color: "#38BDF8", esp: true,  tier: "HV" }
      ],
      oilFields: [
        { id: "oil1", name: "重质原油 (Heavy Oil)",   region: "R(2, -1)", x: 240, z: -88,  rate: "412 L/cycle", color: "#334155" },
        { id: "oil2", name: "天然气 (Natural Gas)",   region: "R(1, -2)", x: 112, z: -176, rate: "680 L/cycle", color: "#38BDF8" },
        { id: "oil3", name: "轻质原油 (Light Oil)",   region: "R(-1, 1)", x: -96, z: 128,  rate: "525 L/cycle", color: "#F59E0B" }
      ]
    },

    // --- 7E. Production Lines (ProductionLineUiApi) ---
    lines: [
      { id: "line_poly_01", name: "聚乙烯被动化工线", mode: "PASSIVE",           enabled: true,  tier: "MV", io: "乙醇 + 硫酸 → 熔融聚乙烯 (维持 64B)", machines: 4 },
      { id: "line_epoxy_02", name: "环氧树脂黑盒产线", mode: "BLACK_BOX",        enabled: true,  tier: "HV", io: "苯 + 丙烯 + 氯气 → 液态环氧树脂",    machines: 7 },
      { id: "line_ebf_03",   name: "EBF 单机显式 I/O 代理", mode: "SINGLE_MACHINE_IO", enabled: true, tier: "HV", io: "输入总线 @(137,65,-22) → 输出 @(139,65,-22)", machines: 1 },
      { id: "line_plat_04",  name: "铂系金属处理线 (待启用)", mode: "BLACK_BOX", enabled: false, tier: "IV", io: "铂金属泥 → 铂/钯/铱/锇",             machines: 14 }
    ],

    // --- 7F. Tinkers' Construct (TinkersUiApi) ---
    tinkers: {
      available: true,
      smelteryAvailable: true,
      tools: [
        { id: "pickaxe", name: "匠魂镐 (Pickaxe)",     parts: ["镐头", "绑定结", "手柄"] },
        { id: "hammer",  name: "3x3 矿锤 (Hammer)",    parts: ["锤头", "大板 A", "大板 B", "坚韧手柄"] },
        { id: "lumber",  name: "砍树斧 (Lumber Axe)",  parts: ["宽斧刃", "大板", "坚韧绑定", "坚韧手柄"] },
        { id: "cleaver", name: "劈刀 (Cleaver)",       parts: ["宽剑刃", "大板", "宽护手", "坚韧手柄"] }
      ],
      materials: [
        { id: "cobalt",    name: "钴 (Cobalt)",        tier: "钴 (4)", dur: 800,  spd: 14.0, atk: 6, trait: "强化 II", color: "#2563EB" },
        { id: "manyullyn", name: "玛玉灵 (Manyullyn)", tier: "玛玉灵 (5)", dur: 1200, spd: 9.0,  atk: 9, trait: "冷血",   color: "#9333EA" },
        { id: "steel",     name: "钢 (Steel)",         tier: "黑曜石 (3)", dur: 650,  spd: 8.0,  atk: 6, trait: "强化 II", color: "#64748B" },
        { id: "paper",     name: "纸 (Paper)",         tier: "石 (1)", dur: 30,   spd: 2.0,  atk: 1, trait: "可写 (+1槽)", color: "#E2E8F0" },
        { id: "alumite",   name: "铝钴合金 (Alumite)", tier: "黑曜石 (3)", dur: 700,  spd: 8.5,  atk: 5, trait: "强化 II", color: "#EC4899" },
        { id: "thaumium",  name: "神秘金属 (Thaumium)", tier: "黑曜石 (3)", dur: 520, spd: 7.5,  atk: 5, trait: "神秘 (+1槽)", color: "#7C3AED" }
      ]
    },

    // --- 9. Blueprint Library & GTNH Planner (BlueprintPanel + RtsPlannerLinePanel) ---
    blueprints: [
      {
        id: "bp_ebf_hv", name: "HV 双路电动高炉群 (2×EBF)", category: "多方块", size: "7×5×4", blocks: 118, tier: "HV", color: "#F59E0B",
        rotation: 0, mirrored: false, yOffset: 0,
        materials: [
          { key: "gregtech:gt.blockmachines@1000", name: "电动高炉控制器 (EBF)", need: 2, stock: 2 },
          { key: "gregtech:gt.blockcasings5@1", name: "白铜线圈方块", need: 32, stock: 24 },
          { key: "gregtech:gt.blockcasings@11", name: "耐热机械方块", need: 44, stock: 64 },
          { key: "gregtech:gt.blockmachines@43", name: "HV 能源仓", need: 4, stock: 2 }
        ]
      },
      {
        id: "bp_cleanroom_7x7", name: "7×7 超净间实验室 (Cleanroom)", category: "超净间", size: "7×7×7", blocks: 218, tier: "HV", color: "#A855F7",
        rotation: 0, mirrored: false, yOffset: 0,
        materials: [
          { key: "gregtech:gt.blockcasings3@11", name: "超净间过滤方块", need: 49, stock: 64 },
          { key: "gregtech:gt.blockcasings3@12", name: "塑料混凝土外壳", need: 148, stock: 120 },
          { key: "appliedenergistics2:tile.BlockCableBus@16", name: "AE2 智能线缆", need: 16, stock: 32 }
        ]
      },
      {
        id: "bp_poly_line", name: "MV-HV 聚乙烯被动石化线", category: "化工产线", size: "9×4×5", blocks: 64, tier: "MV", color: "#38BDF8",
        rotation: 90, mirrored: false, yOffset: 0,
        materials: [
          { key: "gregtech:gt.blockmachines@433", name: "HV 化学反应釜", need: 3, stock: 2 },
          { key: "gregtech:gt.blockmachines@5132", name: "不锈钢流体管", need: 28, stock: 48 },
          { key: "gregtech:gt.blockmachines@1423", name: "HV 银质电缆", need: 18, stock: 96 }
        ]
      },
      {
        id: "bp_crop_bay", name: "9×9 CropsNH 双层矿作狙击棚", category: "农业", size: "9×4×9", blocks: 142, tier: "LV", color: "#22C55E",
        rotation: 0, mirrored: false, yOffset: 0,
        materials: [
          { key: "minecraft:farmland@0", name: "湿润耕地", need: 80, stock: 128 },
          { key: "minecraft:iron_block@0", name: "铁块 (y-2 狙击层)", need: 40, stock: 26 }
        ]
      }
    ],
    plannerLines: [
      {
        id: "pl_epoxy", name: "GTNH Planner · HV 环氧树脂全自动产线", tier: "HV", euPerTick: 1536, targetOutput: "液态环氧树脂 1000 mB/s",
        steps: [
          { machine: "HV 蒸馏塔 ×1", recipe: "重油裂解 → 苯 + 丙烯", need: 1, owned: 1 },
          { machine: "HV 电解机 ×2", recipe: "盐水 → 氯气 + 氢氧化钠 + 氢气", need: 2, owned: 2 },
          { machine: "HV 化学反应釜 ×3", recipe: "苯 + 丙烯 + 氯气 → 环氧氯丙烷 + 双酚A", need: 3, owned: 2 },
          { machine: "HV 大型化学反应釜 ×1", recipe: "双酚A + 环氧氯丙烷 → 液态环氧树脂", need: 1, owned: 0 }
        ]
      },
      {
        id: "pl_ptfe", name: "GTNH Planner · HV 聚四氟乙烯 (PTFE) 化工链", tier: "HV", euPerTick: 1024, targetOutput: "熔融 PTFE 720 mB/s",
        steps: [
          { machine: "HV 化学反应釜 ×2", recipe: "甲烷 + 氯气 → 氯仿", need: 2, owned: 2 },
          { machine: "HV 化学反应釜 ×1", recipe: "氯仿 + 氢氟酸 → 四氟乙烯", need: 1, owned: 1 },
          { machine: "HV 化学反应釜 ×1", recipe: "四氟乙烯 + 氧气 → 液态 PTFE", need: 1, owned: 0 }
        ]
      }
    ],
    compatModules: [
      { id: "gt5u", name: "GregTech 5 Unofficial (5.09.54)", ok: true, detail: "多方块/机器配方/编程电路/扳手桥接就绪" },
      { id: "ae2", name: "Applied Energistics 2 (rv3-GTNH)", ok: true, detail: "无线终端零 GUI 直拉与网络库存同步就绪" },
      { id: "nei", name: "NotEnoughItems (2.8.171-GTNH)", ok: true, detail: "两侧与底部 26px 留空 + K 键下单 + 配方钉选" },
      { id: "structlib", name: "StructureLib (1.4.47)", ok: true, detail: "控制器全息投影自动建造就绪" },
      { id: "cropsnh", name: "CropsNH / IC2 Crops", ok: true, detail: "双层土壤 y-1/y-2 狙击与提属性就绪" },
      { id: "forestry", name: "Forestry & Gendustry", ok: true, detail: "蜂箱扫描与自动育种突变表已加载" },
      { id: "tc4", name: "Thaumcraft 4", ok: true, detail: "研究台自动连线求解器就绪" },
      { id: "tinkers", name: "Tinkers' Construct", ok: true, detail: "多部件定制工具与冶炼炉浇铸就绪" },
      { id: "angelica", name: "Angelica 2.2+ (SDL_GPU / Vulkan)", ok: true, detail: "隐藏 SDL3 OpenGL 离屏 Skia + 60Hz HUD 复用" }
    ],

    // --- 8. Runtime Config (ConfigUiApi) ---
    config: {
      stationScanRadius: 48,
      clickCooldownTicks: 4,
      machineWaitTimeoutTicks: 2400,
      machineStallTimeoutTicks: 600,
      useAe2DirectPickBlock: true,
      useStructureLibAutoBuild: true,
      avoidAoEToolsForDemolition: true,
      demolitionPostBreakCooldownTicks: 3,
      allowPathBreakBlocks: false,
      allowPathPlaceBlocks: true,
      allowSprint: true,
      freeLook: true,
      showHud: true,
      renderPath: true,
      toolMinDurability: 12
    }
  };

  function emitAi(method, ...args) {
    state.ai.listeners.forEach(l => {
      if (l && typeof l[method] === "function") l[method](...args);
    });
  }

  function nowClock() {
    const d = new Date();
    return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
  }

  // ===========================================================================
  // Public RtsUiApi Facade (Exact match to UI_API_REFERENCE.md)
  // ===========================================================================
  const api = {
    // --- 1. Global ---
    get: () => api,
    getModVersion: () => state.modVersion,
    getLastNotice: () => state.lastNotice,
    hasRecoverableJob: () => state.recoverableJob.available,
    getRecoverySummary: () => state.recoverableJob.summary,
    resumeInterruptedJob() {
      if (!state.recoverableJob.available) return err("当前没有可恢复的中断任务", "NOT_FOUND");
      state.recoverableJob.available = false;
      state.crafting.runningQueue = true;
      state.lastNotice = "已从断点恢复：纳米处理器 ×16";
      return ok("已恢复中断任务并续接 3 台并行机器");
    },
    stopAll() {
      state.crafting.runningQueue = false;
      state.projection.autoBuildEnabled = false;
      state.demolition.autoDemolishEnabled = false;
      state.crops.busy = false;
      state.bees.busy = false;
      state.oresim.miningActive = false;
      state.ai.busy = false;
      state.ai.activePhase = "已中止";
      state.lastNotice = "已一键停止全部自动化任务";
      return ok("已一键停止全部自动化任务、寻路与建造");
    },
    getGlobalStatus() {
      return {
        inWorld: state.inWorld,
        dimensionId: state.dimensionId,
        dimensionName: state.dimensionName,
        playerFeet: Object.assign({}, state.playerFeet),
        activeJob: state.crafting.runningQueue ? state.crafting.queue[0] : null,
        ae2WirelessLinked: state.crafting.ae2WirelessLinked,
        stationCount: state.crafting.stations.length,
        readableChestCount: state.storage.readableChestCount,
        pendingProjections: state.projection.projections.length,
        pendingDemolitions: state.demolition.targets.length,
        recoverableJob: state.recoverableJob.available,
        cropsBusy: state.crops.busy,
        beesBusy: state.bees.busy,
        tc4TableOpen: state.tc4.tableOpen,
        miningActive: state.oresim.miningActive,
        enabledLines: state.lines.filter(l => l.enabled).length,
        aiBusy: state.ai.busy,
        localServerRunning: state.ai.config.localServerRunning,
        localServerPort: state.ai.config.localServerBoundPort
      };
    },

    // --- 2. AiUiApi ---
    ai: () => ({
      isBusy: () => state.ai.busy,
      getActivePhase: () => state.ai.activePhase,
      getMessages: () => state.ai.messages.slice(),
      getQuickPromptSuggestions: () => state.ai.quickPrompts.slice(),
      getProviderPresets: () => state.ai.providerPresets.slice(),
      getAvailableTools: () => state.ai.tools.slice(),
      getState: () => ({ busy: state.ai.busy, activePhase: state.ai.activePhase, messageCount: state.ai.messages.length, localServerRunning: state.ai.config.localServerRunning }),
      getConfig: () => {
        const c = state.ai.config;
        return Object.assign({}, c, {
          maskedApiKey: c.apiKey ? `${c.apiKey.slice(0, 6)}••••${c.apiKey.slice(-4)}` : "",
          hasEffectiveApiKey: !!c.apiKey,
          localServerBaseUrl: `http://127.0.0.1:${c.localServerBoundPort}/api/v1`
        });
      },
      addListener: l => state.ai.listeners.add(l),
      removeListener: l => state.ai.listeners.delete(l),
      appendSystemNotice(text) {
        const msg = { id: ++state.ai.nextMsgId, role: "SYSTEM", text, time: nowClock() };
        state.ai.messages.push(msg);
        emitAi("onMessageAdded", msg);
      },
      clearConversation() {
        state.ai.messages = [{ id: ++state.ai.nextMsgId, role: "SYSTEM", text: "对话上下文与消息日志已清空。", time: nowClock() }];
        emitAi("onHistoryCleared");
        return ok("已清空 AI 对话历史");
      },
      cancelCurrentRequest() {
        state.ai.busy = false;
        state.ai.activePhase = "已取消";
        emitAi("onBusyStateChanged", false, "已取消");
        return ok("已取消当前 AI 请求");
      },
      applyProviderPreset(presetId) {
        const p = state.ai.providerPresets.find(x => x.id === presetId);
        if (!p) return err("未找到厂商预设", "NOT_FOUND");
        state.ai.config.baseUrl = p.baseUrl;
        state.ai.config.model = p.model;
        emitAi("onConfigChanged", this.getConfig());
        return ok(`已套用预设：${p.name} (${p.model})`);
      },
      updateLlmConfig(apiEnabled, baseUrl, apiKey, model, maxToolRounds, extraPrompt) {
        Object.assign(state.ai.config, { apiEnabled, baseUrl, apiKey, model, maxToolRounds, systemPromptExtra: extraPrompt });
        emitAi("onConfigChanged", this.getConfig());
        return ok("LLM 配置已保存至 config/gtnhrts.cfg");
      },
      testConnectionAsync(cb) {
        setTimeout(() => {
          const ms = 140 + Math.floor(Math.random() * 190);
          cb(ok(`连接成功 (${ms}ms): ${state.ai.config.model} · 200 OK`));
        }, 380);
      },
      setLocalServerConfig(enabled, port, token) {
        state.ai.config.localServerEnabled = enabled;
        state.ai.config.localServerPort = port;
        state.ai.config.localServerBoundPort = port;
        state.ai.config.localServerToken = token || "";
        state.ai.config.localServerRunning = enabled;
        emitAi("onConfigChanged", this.getConfig());
        return ok(enabled ? `本地 HTTP 服务已监听 127.0.0.1:${port}/api/v1` : "本地 HTTP 服务已关闭");
      },
      executeToolSync(name, args) {
        if (name === "get_status") return JSON.stringify(api.getGlobalStatus(), null, 2);
        if (name === "stop_all") return JSON.stringify(api.stopAll(), null, 2);
        if (name === "find_nearest_veins") return JSON.stringify({ veins: state.oresim.veins.slice(0, 3) }, null, 2);
        if (name === "find_nearest_oil") return JSON.stringify({ oilFields: state.oresim.oilFields }, null, 2);
        if (name === "scan_stations") return JSON.stringify({ count: state.crafting.stations.length, stations: state.crafting.stations.slice(0, 4) }, null, 2);
        return JSON.stringify({ ok: true, tool: name, args: args || {}, message: `已模拟执行工具 ${name}` }, null, 2);
      },
      sendMessage(text, cb) {
        if (!text || !text.trim()) return err("请输入指令内容");
        if (state.ai.busy) return err("AI 正在思考中", "BUSY");
        const userMsg = { id: ++state.ai.nextMsgId, role: "USER", text: text.trim(), time: nowClock() };
        state.ai.messages.push(userMsg);
        emitAi("onMessageAdded", userMsg);

        state.ai.busy = true;
        state.ai.activePhase = "思考中...";
        emitAi("onBusyStateChanged", true, state.ai.activePhase);

        const q = text.trim();
        let toolName = "get_status";
        let toolArgs = "{}";
        let reply = "已读取当前基地全局状态，3 台并行机器正常加工中。";

        if (q.includes("砖高炉") || q.includes("合成") || q.includes("规划")) {
          toolName = "plan_craft";
          toolArgs = JSON.stringify({ query: q.includes("砖高炉") ? "砖高炉控制器" : "纳米处理器", count: q.includes("16") ? 16 : 1 });
          reply = q.includes("砖高炉")
            ? "已调用 `plan_craft` 完成 **砖高炉控制器 (B.B.F)** 规划：共 2 阶段，耐火砖库存充足，随时可点击【合成与队列】启动执行。"
            : "已调用 `plan_craft` 完成多阶段规划，当前缺料明细已同步至合成配方树视图。";
        } else if (q.includes("矿") || q.includes("油") || q.includes("ESP")) {
          toolName = "find_nearest_veins";
          toolArgs = '{"query":"铝土","radiusChunks":24}';
          reply = "已调用 `find_nearest_veins`：最近 **铝土矿脉** 在 `(268, 58, -108)`，距离 148 米；OreSim ESP 高亮已开启。";
        } else if (q.includes("甘蔗") || q.includes("杂交") || q.includes("农")) {
          toolName = "preview_crop_mutation";
          toolArgs = '{"targetCrop":"Stickreed"}';
          reply = "已调用 `preview_crop_mutation`：推荐在「北区双层杂交田」执行 `甘蔗 × 甘蔗 → Stickreed`，已配置 `y-1` 湿润耕地与 `y-2` 加速狙击层。";
        } else if (q.includes("白名单") || q.includes("箱子")) {
          toolName = "set_storage_filter";
          toolArgs = '{"mode":"HYBRID","action":"toggleLookedBlockWhitelist"}';
          api.storage().toggleLookedBlockWhitelist();
          reply = "已将准星目标切换进存储白名单，并自动持久化至 `config/gtnhrts.cfg`。";
        } else if (q.includes("StructureLib") || q.includes("全息") || q.includes("多方块")) {
          toolName = "start_structurelib";
          toolArgs = '{"maxClicks":64}';
          reply = "已对准星指向的 **电动高炉控制器 (EBF)** 触发 StructureLib 全息投影仪 + AE2 零 GUI 直拉建造！";
        }

        setTimeout(() => {
          if (!state.ai.busy) return;
          state.ai.activePhase = `调用工具: ${toolName}`;
          emitAi("onBusyStateChanged", true, state.ai.activePhase);
          const resultJson = this.executeToolSync(toolName, JSON.parse(toolArgs));
          const tcMsg = { id: ++state.ai.nextMsgId, role: "TOOL_CALL", toolName, toolArgsJson: toolArgs, toolResultJson: resultJson, time: nowClock() };
          state.ai.messages.push(tcMsg);
          emitAi("onToolCalled", toolName, toolArgs, resultJson);
          emitAi("onMessageAdded", tcMsg);

          setTimeout(() => {
            if (!state.ai.busy) return;
            const asstMsg = { id: ++state.ai.nextMsgId, role: "ASSISTANT", text: reply, time: nowClock() };
            state.ai.messages.push(asstMsg);
            state.ai.busy = false;
            state.ai.activePhase = "就绪";
            emitAi("onMessageAdded", asstMsg);
            emitAi("onBusyStateChanged", false, "就绪");
            const outcome = { success: true, reply, error: null, executedTools: [toolName] };
            emitAi("onTurnFinished", outcome);
            if (cb) cb(outcome);
          }, 420);
        }, 360);

        return ok("指令已发送至 AI 指挥官");
      }
    }),

    // --- 3. CraftingUiApi ---
    crafting: () => ({
      searchItems(query, limit = 24) {
        const raw = (query || "").trim().toLowerCase();
        if (!raw) return state.crafting.catalog.slice(0, limit);
        const tokens = raw.split(/\s+/).filter(Boolean);
        return state.crafting.catalog.filter(x => {
          const modId = (x.key.split(":")[0] || "").toLowerCase();
          const nameL = x.name.toLowerCase();
          const keyL = x.key.toLowerCase();
          const tierL = (x.tier || "").toLowerCase();
          return tokens.every(tk => {
            if (tk.startsWith("@")) {
              const m = tk.slice(1);
              if (!m) return true;
              if (m === "ae2" || m === "ae") return modId.includes("appliedenergistics");
              if (m === "gt" || m === "gt5") return modId.includes("gregtech");
              return modId.includes(m);
            }
            return nameL.includes(tk) || keyL.includes(tk) || tierL === tk;
          });
        }).slice(0, limit);
      },
      queryStock(query, limit = 20) {
        return this.searchItems(query, limit);
      },
      getActiveJob: () => state.crafting.queue[state.crafting.selectedQueueIndex] || state.crafting.queue[0],
      isRunningQueue: () => state.crafting.runningQueue,
      isPauseNewDispatches: () => state.crafting.pauseNewDispatches,
      setPauseNewDispatches(v) {
        state.crafting.pauseNewDispatches = !!v;
        return ok(v ? "已暂停派发新机器（运行中机器将继续完成）" : "已恢复自动派发机器");
      },
      getQueueEntries: () => state.crafting.queue,
      getSelectedQueueIndex: () => state.crafting.selectedQueueIndex,
      setSelectedQueueIndex(idx) {
        state.crafting.selectedQueueIndex = Math.max(0, Math.min(state.crafting.queue.length - 1, idx));
      },
      addToQueue(itemKey, delta = 1) {
        const found = state.crafting.queue.find(q => q.key === itemKey);
        if (found) {
          found.count = Math.max(1, found.count + delta);
          return ok(`队列已更新：${found.name} ×${found.count}`);
        }
        const cat = state.crafting.catalog.find(c => c.key === itemKey);
        if (!cat) return err("未找到目标物品", "NOT_FOUND");
        state.crafting.queue.push({
          id: "q" + Date.now(), key: cat.key, name: cat.name, abbr: cat.abbr, tier: cat.tier, color: cat.color,
          count: Math.max(1, delta), status: "ready", progress: 0, stagesDone: 0, stagesTotal: 3, parallel: 0, eta: "01:10",
          summary: "已加入生产队列 · 等待重规划"
        });
        return ok(`已加入生产队列：${cat.name} ×${Math.max(1, delta)}`);
      },
      adjustQueueCount(idx, delta) {
        const q = state.crafting.queue[idx];
        if (!q) return err("队列项不存在", "NOT_FOUND");
        q.count = Math.max(1, q.count + delta);
        return ok(`${q.name} 数量调整为 ×${q.count}`);
      },
      removeQueueEntry(idx) {
        if (idx < 0 || idx >= state.crafting.queue.length) return err("队列项不存在", "NOT_FOUND");
        const removed = state.crafting.queue.splice(idx, 1)[0];
        state.crafting.selectedQueueIndex = Math.min(state.crafting.selectedQueueIndex, Math.max(0, state.crafting.queue.length - 1));
        return ok(`已从队列移除：${removed.name}`);
      },
      scanAndReplanQueue() {
        state.crafting.cachedStorageCount = 18;
        return ok("基地重扫完成：8 个工作站在线，18 个可读容器已同步规划");
      },
      startQueueAll() {
        state.crafting.runningQueue = true;
        state.crafting.pauseNewDispatches = false;
        return ok(`已启动全部 ${state.crafting.queue.length} 项队列自动生产`);
      },
      startQueueEntry(idx) {
        const q = state.crafting.queue[idx];
        if (!q) return err("队列项不存在", "NOT_FOUND");
        state.crafting.selectedQueueIndex = idx;
        state.crafting.runningQueue = true;
        q.status = "running";
        return ok(`已单独启动队列项：${q.name} ×${q.count}`);
      },
      clearQueue() {
        state.crafting.queue = [];
        state.crafting.runningQueue = false;
        state.crafting.selectedQueueIndex = 0;
        return ok("已清空全部生产队列");
      },
      resolveExactItem(spec) {
        const s = (spec || "").trim().toLowerCase();
        const hit = state.crafting.catalog.find(c => c.key.toLowerCase() === s || c.key.toLowerCase().includes(s) || c.name.toLowerCase().includes(s));
        return hit ? ok(`精确解析成功：${hit.name} (${hit.key}) · 当前库存 ${hit.stock}`) : err(`未找到精确匹配：${spec}`, "NOT_FOUND");
      },
      startStorageIndex(forceWireless = true) {
        state.crafting.cachedStorageCount = 18 + Math.floor(Math.random() * 4);
        return ok(`已重建基地存储索引（${state.crafting.cachedStorageCount} 个容器${forceWireless ? " + 强制刷新 AE2 无线终端" : ""}）`);
      },
      clearStorageCache(deleteDisk = false) {
        state.crafting.cachedStorageCount = 0;
        return ok(`已清理存储缓存${deleteDisk ? "（并删除磁盘缓存文件）" : ""}`);
      },
      putItemIntoContainer(pos, itemName, count = 16) {
        return ok(`已向容器 @(${pos.x},${pos.y},${pos.z}) 投放 ${itemName} ×${count}`);
      },
      startCraftByQuery(query, count = 1) {
        const hits = this.searchItems(query, 1);
        if (!hits.length) return err("未匹配到可合成物品", "NOT_FOUND");
        this.addToQueue(hits[0].key, count);
        state.crafting.runningQueue = true;
        return ok(`已启动多阶段合成：${hits[0].name} ×${count}`);
      },
      getPinnedRecipes: () => state.crafting.pinnedRecipes,
      pinRecipe(item, machine) {
        state.crafting.pinnedRecipes.unshift({ item, machine });
        return ok(`已钉选配方：${item} → ${machine}`);
      },
      clearPinnedRecipes() {
        state.crafting.pinnedRecipes = [];
        return ok("已清空全部 NEI 钉选配方");
      },
      getStationsSortedByDistance: () => state.crafting.stations.slice().sort((a, b) => a.dist - b.dist),
      scanStationsAroundPlayer() {
        return ok(`扫描完成：半径 ${state.config.stationScanRadius}m 内发现 ${state.crafting.stations.length} 个工作站与仓储`);
      },
      walkToStation(pos) {
        return ok(`Baritone 已出发前往工作站 @(${pos.x}, ${pos.y}, ${pos.z})`);
      },
      cleanupMachine(pos) {
        return ok(`已清理机器 @(${pos.x}, ${pos.y}, ${pos.z}) 残留物品与流体（已保留编程电路）`);
      },
      fetchFromStorage(name, count) {
        return ok(`已从 AE2/可读箱子提取：${name} ×${count}`);
      },
      depositSurplusToChest(freeSlots = 6) {
        return ok(`已整理背包多余物品至最近白名单箱子（保留 ${freeSlots} 格空位）`);
      },
      hasLinkedAe2WirelessTerminal: () => state.crafting.ae2WirelessLinked,
      getCachedStorageCount: () => state.crafting.cachedStorageCount
    }),

    // --- 4. StorageUiApi ---
    storage: () => ({
      getConfig: () => Object.assign({}, state.storage),
      setFilterMode(mode) {
        if (!["BLACKLIST", "WHITELIST", "HYBRID"].includes(mode)) return err("无效名单模式");
        state.storage.filterMode = mode;
        return ok(`箱子读取模式已切换为：${mode}`);
      },
      cycleFilterMode() {
        const list = ["BLACKLIST", "WHITELIST", "HYBRID"];
        const next = list[(list.indexOf(state.storage.filterMode) + 1) % list.length];
        return this.setFilterMode(next);
      },
      setHorizontalRadius(r) {
        state.storage.horizontalRadius = Math.max(4, Math.min(256, Math.round(r)));
        return ok(`水平读取半径：${state.storage.horizontalRadius}m`);
      },
      setVerticalRadius(r) {
        state.storage.verticalRadius = Math.max(0, Math.min(128, Math.round(r)));
        return ok(state.storage.verticalRadius === 0 ? "垂直限高：0（全向球形）" : `垂直限高：±${state.storage.verticalRadius} 格（圆柱）`);
      },
      setWhitelistRespectsRange(v) { state.storage.whitelistRespectsRange = !!v; return ok("白名单范围限制已保存"); },
      setHybridIncludeInRange(v) { state.storage.hybridIncludeInRange = !!v; return ok("混合模式策略已更新"); },
      setAllowAe2InWhitelistMode(v) { state.storage.allowAe2InWhitelistMode = !!v; return ok("白名单 AE2 无线终端读取开关已更新"); },
      toggleLookedBlockWhitelist() {
        const p = state.lookedBlock;
        const idx = state.storage.whitelistBlocks.findIndex(b => b.pos.x === p.x && b.pos.y === p.y && b.pos.z === p.z);
        if (idx >= 0) {
          state.storage.whitelistBlocks.splice(idx, 1);
          return ok(`已将准星目标 (${p.x},${p.y},${p.z}) 移出白名单`);
        }
        state.storage.whitelistBlocks.push({ pos: { x: p.x, y: p.y, z: p.z }, label: `准星箱子 (${p.name})` });
        return ok(`已将准星目标 (${p.x},${p.y},${p.z}) 加入白名单`);
      },
      toggleLookedBlockBlacklist() {
        const p = state.lookedBlock;
        const idx = state.storage.blacklistBlocks.findIndex(b => b.pos.x === p.x && b.pos.y === p.y && b.pos.z === p.z);
        if (idx >= 0) {
          state.storage.blacklistBlocks.splice(idx, 1);
          return ok(`已将准星目标 (${p.x},${p.y},${p.z}) 移出黑名单`);
        }
        state.storage.blacklistBlocks.push({ pos: { x: p.x, y: p.y, z: p.z }, label: `准星屏蔽 (${p.name})` });
        return ok(`已将准星目标 (${p.x},${p.y},${p.z}) 加入黑名单`);
      },
      removeListBlock(which, idx) {
        if (state.storage[which]) state.storage[which].splice(idx, 1);
        return ok("已移除名单条目");
      },
      addRegion(which, label, c1, c2) {
        const keyMap = { whitelist: "whitelistRegions", blacklist: "blacklistRegions", passive: "passiveBlockedRegions" };
        const arr = state.storage[keyMap[which]];
        if (!arr) return err("未知区域类型");
        const minX = Math.min(c1.x, c2.x), minY = Math.min(c1.y, c2.y), minZ = Math.min(c1.z, c2.z);
        const maxX = Math.max(c1.x, c2.x), maxY = Math.max(c1.y, c2.y), maxZ = Math.max(c1.z, c2.z);
        const w = maxX - minX + 1, h = maxY - minY + 1, d = maxZ - minZ + 1;
        arr.push({ label: `${label || "长方体区域"} [${w}×${h}×${d}] (${minX},${minY},${minZ})→(${maxX},${maxY},${maxZ})` });
        return ok(`已添加 ${w}×${h}×${d} 长方体区域至${which === "whitelist" ? "白名单" : which === "blacklist" ? "黑名单" : "被动保护区"}并持久化`);
      },
      clearList(which) {
        if (which === "whitelist") { state.storage.whitelistBlocks = []; state.storage.whitelistRegions = []; }
        else if (which === "blacklist") { state.storage.blacklistBlocks = []; state.storage.blacklistRegions = []; }
        else if (which === "passive") { state.storage.passiveBlockedBlocks = []; state.storage.passiveBlockedRegions = []; }
        return ok(`已清空${which === "whitelist" ? "白名单" : which === "blacklist" ? "黑名单" : "被动保护名单"}`);
      },
      diagnoseCoord(pos) {
        const inWl = state.storage.whitelistBlocks.some(b => b.pos.x === pos.x && b.pos.y === pos.y && b.pos.z === pos.z);
        const inBl = state.storage.blacklistBlocks.some(b => b.pos.x === pos.x && b.pos.y === pos.y && b.pos.z === pos.z);
        const inPas = state.storage.passiveBlockedBlocks.some(b => b.pos.x === pos.x && b.pos.y === pos.y && b.pos.z === pos.z);
        const dx = pos.x - state.playerFeet.x, dz = pos.z - state.playerFeet.z, dy = Math.abs(pos.y - state.playerFeet.y);
        const dist = Math.hypot(dx, dz);
        const inRange = dist <= state.storage.horizontalRadius && (state.storage.verticalRadius === 0 || dy <= state.storage.verticalRadius);
        const readable = !inBl && !inPas && (state.storage.filterMode === "WHITELIST" ? inWl : (inRange || inWl));
        return { readable, inWl, inBl, inPas, dist: Math.round(dist), inRange };
      },
      getPassiveBlockedBlocks: () => state.storage.passiveBlockedBlocks,
      getPassiveBlockedRegions: () => state.storage.passiveBlockedRegions
    }),

    // --- 5. ProjectionUiApi ---
    projection: () => ({
      getStatus: () => ({
        projectionModeEnabled: state.projection.projectionModeEnabled,
        autoBuildEnabled: state.projection.autoBuildEnabled,
        useAe2DirectPickBlock: state.projection.useAe2DirectPickBlock,
        useStructureLibAutoBuild: state.projection.useStructureLibAutoBuild,
        placementFacing: state.projection.placementFacing,
        totalCount: state.projection.projections.length,
        failedCount: state.projection.projections.filter(p => p.status === "FAILED").length
      }),
      getAllProjections: () => state.projection.projections,
      toggleProjectionMode() {
        state.projection.projectionModeEnabled = !state.projection.projectionModeEnabled;
        return ok(`RTS 幽灵投影模式：${state.projection.projectionModeEnabled ? "开启" : "关闭"}`);
      },
      toggleAutoBuild() {
        state.projection.autoBuildEnabled = !state.projection.autoBuildEnabled;
        return ok(`自动建造执行：${state.projection.autoBuildEnabled ? "开启" : "暂停"}`);
      },
      setUseAe2DirectPickBlock(v) {
        state.projection.useAe2DirectPickBlock = !!v;
        state.config.useAe2DirectPickBlock = !!v;
        return ok(`AE2 无线终端零 GUI 直拉方块：${v ? "开启" : "关闭"}`);
      },
      setUseStructureLibAutoBuild(v) {
        state.projection.useStructureLibAutoBuild = !!v;
        state.config.useStructureLibAutoBuild = !!v;
        return ok(`StructureLib 全息多方块自动建造：${v ? "开启" : "关闭"}`);
      },
      rotatePlacementFacing(turns = 1) {
        const dirs = ["NORTH", "EAST", "SOUTH", "WEST"];
        const next = dirs[(dirs.indexOf(state.projection.placementFacing) + turns + 4) % 4];
        state.projection.placementFacing = next;
        return ok(`默认放置朝向：${next}`);
      },
      setPlacementFacing(dir) {
        state.projection.placementFacing = dir;
        return ok(`默认放置朝向：${dir}`);
      },
      addProjection(pos, item, facing, groupLabel) {
        const entry = {
          id: "p" + Date.now() + Math.random().toString(16).slice(2, 5),
          pos, name: item.name, abbr: item.abbr, tier: item.tier || "HV", color: item.color || "#38BDF8",
          facing: facing || state.projection.placementFacing, group: groupLabel || "手动投影", status: "PENDING"
        };
        state.projection.projections.push(entry);
        state.projection.undoStack.push(entry.id);
        return ok(`已添加幽灵投影：${item.name} @(${pos.x},${pos.y},${pos.z})`);
      },
      removeProjectionById(id) {
        state.projection.projections = state.projection.projections.filter(p => p.id !== id);
        return ok("已移除幽灵投影");
      },
      rotateProjectionById(id, turns = 1) {
        const dirs = ["NORTH", "EAST", "SOUTH", "WEST"];
        const p = state.projection.projections.find(x => x.id === id);
        if (!p) return err("未找到该投影", "NOT_FOUND");
        p.facing = dirs[(dirs.indexOf(p.facing) + turns + 4) % 4];
        return ok(`已旋转投影「${p.name}」朝向至 ${p.facing}`);
      },
      startStructureLibAutoBuild(pos, maxClicks = 64) {
        return ok(`已向控制器 @(${pos.x},${pos.y},${pos.z}) 启动 StructureLib 全息建造 (maxClicks=${maxClicks})`);
      },
      undoLastAction() {
        const lastId = state.projection.undoStack.pop();
        if (!lastId) return err("没有可撤销的投影操作", "NOT_FOUND");
        state.projection.projections = state.projection.projections.filter(p => p.id !== lastId);
        return ok("已撤销上一步投影操作");
      },
      retryFailed() {
        let n = 0;
        state.projection.projections.forEach(p => { if (p.status === "FAILED") { p.status = "PENDING"; n++; } });
        return ok(n ? `已重试 ${n} 个失败投影` : "当前无失败投影项");
      },
      clearFailed() {
        const before = state.projection.projections.length;
        state.projection.projections = state.projection.projections.filter(p => p.status !== "FAILED");
        return ok(`已清理 ${before - state.projection.projections.length} 个失败投影`);
      },
      clearAll() {
        state.projection.projections = [];
        state.projection.undoStack = [];
        return ok("已清空全部幽灵投影");
      },
      startStructureLibAutoBuildLookedBlock(maxClicks = 64) {
        return ok(`已对准星控制器「${state.lookedBlock.name}」触发 StructureLib 全息建造 (maxClicks=${maxClicks})`);
      }
    }),

    // --- 6. DemolitionUiApi ---
    demolition: () => ({
      getStatus: () => ({
        autoDemolishEnabled: state.demolition.autoDemolishEnabled,
        avoidAoETools: state.demolition.avoidAoETools,
        postBreakCooldownTicks: state.demolition.postBreakCooldownTicks,
        queueLength: state.demolition.targets.length
      }),
      getAllTargets: () => state.demolition.targets,
      toggleAutoDemolish() {
        state.demolition.autoDemolishEnabled = !state.demolition.autoDemolishEnabled;
        return ok(`安全 1x1 自动拆除队列：${state.demolition.autoDemolishEnabled ? "运行中" : "已暂停"}`);
      },
      setAvoidAoETools(v) {
        state.demolition.avoidAoETools = !!v;
        state.config.avoidAoEToolsForDemolition = !!v;
        return ok(`防 3x3 / AoE 工具误拆保护：${v ? "开启" : "关闭"}`);
      },
      setPostBreakCooldownTicks(ticks) {
        const t = Math.max(0, Math.min(10, Math.round(ticks)));
        state.demolition.postBreakCooldownTicks = t;
        state.config.demolitionPostBreakCooldownTicks = t;
        return ok(`破后安全停顿：${t} tick`);
      },
      addBlock(pos, name = "目标方块", mode = "SINGLE") {
        const item = { id: "d" + Date.now() + Math.random().toString(16).slice(2, 5), pos, name, mode, status: "QUEUED" };
        state.demolition.targets.push(item);
        state.demolition.undoStack.push(item.id);
        return ok(`已加入安全 1x1 拆除队列 (${mode}) @(${pos.x},${pos.y},${pos.z})`);
      },
      addBox(c1, c2, label = "长方体拆除区") {
        const minX = Math.min(c1.x, c2.x), minY = Math.min(c1.y, c2.y), minZ = Math.min(c1.z, c2.z);
        const maxX = Math.max(c1.x, c2.x), maxY = Math.max(c1.y, c2.y), maxZ = Math.max(c1.z, c2.z);
        const w = maxX - minX + 1, h = maxY - minY + 1, d = maxZ - minZ + 1, vol = w * h * d;
        const item = { id: "d" + Date.now() + Math.random().toString(16).slice(2, 5), pos: { x: minX, y: minY, z: minZ }, name: `${label} [${w}×${h}×${d} · ${vol}格]`, mode: "BOX", status: "QUEUED" };
        state.demolition.targets.push(item);
        state.demolition.undoStack.push(item.id);
        return ok(`已将 ${w}×${h}×${d} (${vol} 格) 长方体加入安全 1x1 拆除队列`);
      },
      undoLastAdd() {
        const id = state.demolition.undoStack.pop();
        if (!id) return err("没有可撤销的拆除目标", "NOT_FOUND");
        state.demolition.targets = state.demolition.targets.filter(t => t.id !== id);
        return ok("已撤销上一次添加的拆除目标");
      },
      removeTargetById(id) {
        state.demolition.targets = state.demolition.targets.filter(t => t.id !== id);
        return ok("已移除该待拆目标");
      },
      retryFailed() {
        let n = 0;
        state.demolition.targets.forEach(t => { if (t.status === "FAILED") { t.status = "QUEUED"; n++; } });
        return ok(n ? `已重试 ${n} 个失败拆除目标` : "当前无失败拆除项");
      },
      mineSingleBlockNow(pos, name = "目标方块") {
        return ok(`已按 GTNH 工具匹配立即精确 1x1 拆除「${name}」@(${pos.x},${pos.y},${pos.z})（防 3x3 保护已生效）`);
      },
      clearAll() {
        state.demolition.targets = [];
        state.demolition.undoStack = [];
        return ok("已清空安全拆除队列");
      }
    }),

    // --- 7A. CropsUiApi ---
    crops: () => ({
      isAvailable: () => state.crops.available,
      getStatus: () => Object.assign({}, state.crops),
      getAllZones: () => state.crops.zones,
      getAllLiveMutations: () => state.crops.mutations,
      previewMutation(targetName) {
        const raw = String(targetName || state.crops.selectedTarget || "").trim();
        if (!raw) return state.crops.mutations[0];
        const q = raw.toLowerCase();
        const exact = state.crops.mutations.find(m =>
          m.target.toLowerCase() === q ||
          (m.id && m.id.toLowerCase() === q) ||
          m.target.toLowerCase().includes(q)
        );
        if (exact) return exact;
        return {
          id: raw.includes(":") ? raw : `cropsnh:${raw.toLowerCase().replace(/\s+/g, "_")}`,
          target: raw,
          steps: [`自动反查 CropsNH 注册表亲本链 → ${raw}`],
          y1: "湿润耕地 (自动检测土壤需求)",
          y2: "按 CropsNH 实时配方动态狙击 y-2 方块",
          tier: "动态",
          custom: true
        };
      },
      setSelectedTarget(targetName) {
        const raw = String(targetName || "").trim();
        if (!raw) return err("请填写或选择目标杂交品种", "INVALID_ARG");
        const resolved = this.previewMutation(raw);
        state.crops.selectedTarget = resolved.target;
        return ok(`已指定杂交目标品种：${resolved.target}`);
      },
      startAutoMutation(targetName) {
        const raw = String(targetName || state.crops.selectedTarget || "").trim();
        if (!raw) return err("请先指定目标杂交品种", "INVALID_ARG");
        const resolved = this.previewMutation(raw);
        state.crops.busy = true;
        state.crops.selectedTarget = resolved.target;
        state.crops.activeTask = `双层土壤狙击杂交中：${resolved.target}`;
        return ok(`已启动 CropsNH 自动杂交：${resolved.target}`);
      },
      startStatLeveling(targetName, gr, ga, re) {
        const g = Math.max(1, Math.min(23, Math.round(gr || 21)));
        const a = Math.max(1, Math.min(31, Math.round(ga || 31)));
        const r = Math.max(0, Math.min(31, Math.round(re || 0)));
        state.crops.busy = true;
        state.crops.maxGr = g; state.crops.maxGa = a; state.crops.maxRe = r;
        state.crops.activeTask = `提属性中：${targetName} (Gr≤${g} Ga≤${a} Re≤${r})`;
        return ok(`已启动属性提纯：${targetName} (Gr ${g} / Ga ${a} / Re ${r})`);
      },
      stop() {
        state.crops.busy = false;
        state.crops.activeTask = "已停止";
        return ok("已停止 CropsNH 农业自动化");
      },
      createAndSaveZone(name, x1 = 126, z1 = -60, x2 = 134, z2 = -52, cropY = 65, underSoil = "双层矿块狙击槽") {
        const id = "farm_" + (state.crops.zones.length + 1);
        state.crops.zones.push({ id, name: name || `新农田区 #${state.crops.zones.length + 1}`, x1, z1, x2, z2, cropY, underSoil });
        return ok(`已创建并持久化农田区：${name || id}`);
      },
      startAutoMutationInZone(zoneId, targetName, alsoStat, gr, ga, re) {
        const raw = String(targetName || state.crops.selectedTarget || "").trim();
        if (!raw) return err("请先指定目标杂交品种", "INVALID_ARG");
        const resolved = this.previewMutation(raw);
        const g = Math.max(1, Math.min(23, Math.round(gr || 21)));
        const a = Math.max(1, Math.min(31, Math.round(ga || 31)));
        const r = Math.max(0, Math.min(31, Math.round(re || 0)));
        state.crops.busy = true;
        state.crops.selectedTarget = resolved.target;
        state.crops.maxGr = g; state.crops.maxGa = a; state.crops.maxRe = r;
        state.crops.activeTask = `农田 [${zoneId}] 自动杂交：${resolved.target}${alsoStat ? ` + 提属性(${g}/${a}/${r})` : ""}`;
        return ok(`已启动农田区 [${zoneId}] 杂交任务：${resolved.target}${alsoStat ? "（完成后自动提属性）" : ""}`);
      },
      startAutoFarmInZoneId(zoneId) {
        state.crops.busy = true;
        state.crops.activeTask = `农田 [${zoneId}] 自动收割与维护托管中`;
        return ok(`已开启农田区 [${zoneId}] 自动收割托管`);
      },
      removeZone(id) {
        state.crops.zones = state.crops.zones.filter(z => z.id !== id);
        return ok(`已删除农田区：${id}`);
      }
    }),

    // --- 7B. BeesUiApi ---
    bees: () => ({
      isAvailable: () => state.bees.available,
      getStatus: () => Object.assign({}, state.bees),
      findNearbyApiaries: () => state.bees.apiaries,
      getAllLiveMutations: () => state.bees.mutations,
      startBreeding(species) {
        state.bees.busy = true;
        state.bees.activeTarget = species;
        return ok(`已启动林业/Gendustry 自动育种：${species}`);
      },
      stop() {
        state.bees.busy = false;
        return ok("已停止养蜂育种任务");
      }
    }),

    // --- 7C. Tc4UiApi ---
    tc4: () => ({
      isAvailable: () => state.tc4.available,
      getStatus: () => Object.assign({}, state.tc4),
      solveOpenResearchTable() {
        state.tc4.missingAspects = 0;
        state.tc4.lastSolved = `已自动连线解开「${state.tc4.currentNote}」（消耗基础要素 11 点）`;
        return ok(state.tc4.lastSolved);
      }
    }),

    // --- 7D. OreSimUiApi ---
    oresim: () => ({
      getStatus: () => Object.assign({}, state.oresim),
      setWorldSeed(seed) {
        state.oresim.seed = String(seed).trim();
        state.oresim.seedSet = !!state.oresim.seed;
        return ok(`已设置并持久化世界种子：${state.oresim.seed}`);
      },
      tryAutoDetectSingleplayerSeed() {
        state.oresim.seed = "-482910482193847102";
        state.oresim.seedSet = true;
        return ok("已从本地单人存档自动读取 64 位种子");
      },
      clearSeed() {
        state.oresim.seed = "";
        state.oresim.seedSet = false;
        return ok("已清空当前存档种子");
      },
      findNearestVeins: (q = "") => state.oresim.veins.filter(v => !q || v.name.toLowerCase().includes(q.toLowerCase())),
      findNearestOilFields: () => state.oresim.oilFields,
      startMineNearestVein(name) {
        state.oresim.miningActive = true;
        state.oresim.miningTarget = name;
        return ok(`已启动 Baritone 种子引导自动挖矿：${name}（防岩浆保护已启用）`);
      },
      stopMiner() {
        state.oresim.miningActive = false;
        return ok("已停止自动挖矿");
      },
      setEspEnabled(v) { state.oresim.espEnabled = !!v; return ok(`矿脉 ESP 透视：${v ? "开启" : "关闭"}`); },
      setEspStyle(s) { state.oresim.espStyle = s; return ok(`ESP 渲染风格：${s}`); },
      setEspRangeBlocks(r) { state.oresim.espRangeBlocks = r; return ok(`ESP 渲染范围：${r} 格`); },
      setShowVeinCenters(v) { state.oresim.showVeinCenters = !!v; return ok("矿脉中心点显示已更新"); },
      setShowFluidFields(v) { state.oresim.showFluidFields = !!v; return ok("地下油田显示已更新"); },
      setShowAllVeinsInEsp(v) { state.oresim.showAllVeinsInEsp = !!v; return ok("全部矿脉 ESP 开关已更新"); },
      toggleVeinEsp(id) {
        const v = state.oresim.veins.find(x => x.id === id);
        if (v) v.esp = !v.esp;
        return ok(`${v ? v.name : id} ESP：${v && v.esp ? "开" : "关"}`);
      },
      enableAllVeins() { state.oresim.veins.forEach(v => { v.esp = true; }); return ok("已开启全部矿脉 ESP"); },
      disableAllVeins() { state.oresim.veins.forEach(v => { v.esp = false; }); return ok("已关闭全部矿脉 ESP"); }
    }),

    // --- 7E. ProductionLineUiApi ---
    lines: () => ({
      getAllLines: () => state.lines,
      toggleLineEnabled(id) {
        const l = state.lines.find(x => x.id === id);
        if (!l) return err("产线不存在", "NOT_FOUND");
        l.enabled = !l.enabled;
        return ok(`产线「${l.name}」已${l.enabled ? "启用" : "停用"}`);
      },
      putLine(name, mode, io, tier = "HV", machines = 2) {
        const id = `line_${Date.now().toString(36).slice(-4)}`;
        state.lines.push({ id, name, mode, enabled: true, tier, io: io || "待配置输入输出端口", machines });
        return ok(`已保存产线：${name} (${mode})`);
      },
      removeLine(id) {
        state.lines = state.lines.filter(x => x.id !== id);
        return ok("已删除产线配置");
      }
    }),

    // --- 7F. TinkersUiApi ---
    tinkers: () => ({
      isAvailable: () => state.tinkers.available,
      isSmelteryAvailable: () => state.tinkers.smelteryAvailable,
      getAvailableTools: () => state.tinkers.tools,
      getAvailableMaterials: () => state.tinkers.materials,
      queueCustomTool(toolName, headName, count = 1) {
        return ok(`已加入匠魂队列：${headName} ${toolName} ×${count}`);
      },
      craftCustomToolNow(toolName, headName, count = 1) {
        return ok(`已启动冶炼炉自动浇铸与组装：${headName} ${toolName} ×${count}`);
      }
    }),

    // --- 7G. WorldNavUiApi ---
    world: () => ({
      isInWorld: () => state.inWorld,
      getPlayerFeet: () => state.playerFeet,
      getLookedBlockPos: () => state.lookedBlock,
      getCurrentDimensionId: () => state.dimensionId,
      isRtsCameraEnabled: () => state.rtsCameraEnabled,
      toggleRtsCamera() {
        state.rtsCameraEnabled = !state.rtsCameraEnabled;
        return ok(`RTS 俯视战术视角：${state.rtsCameraEnabled ? "开启" : "关闭"}`);
      },
      walkTo(pos) { return ok(`Baritone 寻路前往 @(${pos.x}, ${pos.y}, ${pos.z})`); },
      wrenchConnect(pos, side) { return ok(`已用格雷扳手连接 @(${pos.x}, ${pos.y}, ${pos.z}) ${side} 面`); },
      useItemOnBlock(pos, item) { return ok(`已手持 ${item} 右键交互 @(${pos.x}, ${pos.y}, ${pos.z})`); }
    }),

    // --- 9. Blueprints, GTNH Planner & Compat Diagnostics ---
    blueprints: () => ({
      getAll: () => state.blueprints,
      captureNew(name, category, size, blocks) {
        const id = "bp_" + Date.now().toString(36).slice(-4);
        const cnt = blocks || 96;
        state.blueprints.unshift({
          id, name: name || "新收集蓝图", category: category || "3D收集", size: size || "8×5×8", blocks: cnt, tier: "HV", color: "#38BDF8",
          rotation: 0, mirrored: false, yOffset: 0,
          materials: [
            { key: "gregtech:gt.blockcasings@11", name: "耐热机械方块", need: Math.max(8, Math.round(cnt * 0.45)), stock: 64 },
            { key: "gregtech:gt.blockmachines@1423", name: "HV 银质电缆", need: Math.max(4, Math.round(cnt * 0.25)), stock: 96 }
          ]
        });
        return ok(`已收集选区 (${size || "8×5×8"}, ${cnt} 格) 并保存蓝图：${name || "新收集蓝图"}`);
      },
      rotate(id) {
        const b = state.blueprints.find(x => x.id === id);
        if (!b) return err("蓝图不存在", "NOT_FOUND");
        b.rotation = (b.rotation + 90) % 360;
        return ok(`蓝图「${b.name}」旋转至 ${b.rotation}°`);
      },
      toggleMirror(id) {
        const b = state.blueprints.find(x => x.id === id);
        if (!b) return err("蓝图不存在", "NOT_FOUND");
        b.mirrored = !b.mirrored;
        return ok(`蓝图「${b.name}」镜像：${b.mirrored ? "开" : "关"}`);
      },
      placeAsProjections(id) {
        const b = state.blueprints.find(x => x.id === id);
        if (!b) return err("蓝图不存在", "NOT_FOUND");
        state.projection.projections.push({
          id: "p" + Date.now(), pos: { x: state.playerFeet.x + 6, y: state.playerFeet.y + b.yOffset, z: state.playerFeet.z - 4 },
          name: `${b.name} (${b.blocks}格)`, abbr: "蓝", tier: b.tier, color: b.color, facing: state.projection.placementFacing, group: "蓝图投射", status: "PENDING"
        });
        return ok(`已将蓝图「${b.name}」(${b.blocks} 格, ${b.rotation}°) 投射至 3D 幽灵投影队列`);
      },
      orderMissingMaterials(id) {
        const b = state.blueprints.find(x => x.id === id);
        if (!b) return err("蓝图不存在", "NOT_FOUND");
        const missing = b.materials.filter(m => m.stock < m.need);
        if (!missing.length) return ok(`蓝图「${b.name}」全部材料库存充足，无需补单`);
        missing.forEach(m => {
          state.crafting.queue.push({
            id: "q" + Date.now() + Math.random().toString(16).slice(2, 4), key: m.key, name: m.name, abbr: m.name.slice(0, 1),
            tier: b.tier, color: b.color, count: m.need - m.stock, status: "ready", progress: 0, stagesDone: 0, stagesTotal: 2, parallel: 0, eta: "00:45", summary: `蓝图「${b.name}」缺料补单`
          });
        });
        return ok(`已将 ${missing.length} 种缺料一键加入合成队列`);
      },
      remove(id) {
        state.blueprints = state.blueprints.filter(x => x.id !== id);
        return ok("已删除蓝图文件");
      }
    }),

    planner: () => ({
      getAllLines: () => state.plannerLines,
      importSampleLine() {
        const id = "pl_" + Date.now().toString(36).slice(-4);
        state.plannerLines.unshift({
          id, name: "GTNH Planner · EV 钛金属四氯化钛全链", tier: "EV", euPerTick: 4096, targetOutput: "钛锭 16/min",
          steps: [
            { machine: "EV 化学反应釜 ×2", recipe: "金红石 + 碳 + 氯气 → 四氯化钛", need: 2, owned: 1 },
            { machine: "EV 电动高炉 (Nichrome) ×2", recipe: "四氯化钛 + 镁 → 热钛锭 + 氯化镁", need: 2, owned: 1 },
            { machine: "HV 真空冷冻机 ×1", recipe: "热钛锭 → 钛锭", need: 1, owned: 1 }
          ]
        });
        return ok("已从剪贴板导入 GTNH Planner 产线配方链：EV 钛金属全链");
      },
      projectMachines(id) {
        const l = state.plannerLines.find(x => x.id === id);
        if (!l) return err("产线不存在");
        return ok(`已按「${l.name}」生成 ${l.steps.length} 组产线机器幽灵投影与管道连接方案`);
      },
      queueMissingMachines(id) {
        const l = state.plannerLines.find(x => x.id === id);
        if (!l) return err("产线不存在");
        const miss = l.steps.filter(s => s.owned < s.need);
        if (!miss.length) return ok("该产线全部机器已齐备");
        miss.forEach(s => {
          state.crafting.queue.push({
            id: "q" + Date.now() + Math.random().toString(16).slice(2, 4), key: "gregtech:planner_machine", name: s.machine.split("×")[0].trim(),
            abbr: "机", tier: l.tier, color: "#38BDF8", count: s.need - s.owned, status: "ready", progress: 0, stagesDone: 0, stagesTotal: 3, parallel: 0, eta: "01:30", summary: `${l.name} 缺机补单`
          });
        });
        return ok(`已将 ${miss.length} 项缺失机器加入合成队列`);
      }
    }),

    compat: () => ({
      getModules: () => state.compatModules
    }),

    // --- 8. ConfigUiApi ---
    config: () => ({
      getSnapshot: () => Object.assign({}, state.config),
      set(key, val) {
        if (!(key in state.config)) return err("未知配置项");
        state.config[key] = val;
        if (key === "useAe2DirectPickBlock") state.projection.useAe2DirectPickBlock = !!val;
        if (key === "useStructureLibAutoBuild") state.projection.useStructureLibAutoBuild = !!val;
        if (key === "avoidAoEToolsForDemolition") state.demolition.avoidAoETools = !!val;
        if (key === "demolitionPostBreakCooldownTicks") state.demolition.postBreakCooldownTicks = val;
        return ok(`配置 ${key} 已自动持久化至 config/gtnhrts.cfg`);
      }
    })
  };

  return api;
})();
