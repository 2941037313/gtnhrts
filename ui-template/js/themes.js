window.GTNH_UI = window.GTNH_UI || {};

/**
 * GTNH 15 Official Voltage Tiers (ULV -> MAX)
 */
window.GTNH_UI.GT_TIERS = [
  { id: "ULV", eu: "8 EU/t",       bg: "#525866", fg: "#F8FAFC" },
  { id: "LV",  eu: "32 EU/t",      bg: "#94A3B8", fg: "#0F172A" },
  { id: "MV",  eu: "128 EU/t",     bg: "#E08E45", fg: "#1C0F06" },
  { id: "HV",  eu: "512 EU/t",     bg: "#F5C542", fg: "#1A1202" },
  { id: "EV",  eu: "2,048 EU/t",   bg: "#38BDF8", fg: "#031B29" },
  { id: "IV",  eu: "8,192 EU/t",   bg: "#22C55E", fg: "#031F0E" },
  { id: "LuV", eu: "32,768 EU/t",  bg: "#EC4899", fg: "#FFFFFF" },
  { id: "ZPM", eu: "131K EU/t",    bg: "#F43F5E", fg: "#FFFFFF" },
  { id: "UV",  eu: "524K EU/t",    bg: "#2DD4BF", fg: "#04221F" },
  { id: "UHV", eu: "2.1M EU/t",    bg: "#A855F7", fg: "#FFFFFF" },
  { id: "UEV", eu: "8.4M EU/t",    bg: "#818CF8", fg: "#FFFFFF" },
  { id: "UIV", eu: "33.5M EU/t",   bg: "#3B82F6", fg: "#FFFFFF" },
  { id: "UMV", eu: "134M EU/t",    bg: "#EF4444", fg: "#FFFFFF" },
  { id: "UXV", eu: "536M EU/t",    bg: "#F97316", fg: "#FFFFFF" },
  { id: "MAX", eu: "2.14B EU/t",   bg: "#FFFFFF", fg: "#090D16" }
];

/**
 * Official Themes — STRICTLY from:
 *   1. 2941037313/MuoniumPlayer-multiversion (ALL 17 NCMTheme.ThemePreset + GlassMaterialProfile v2)
 *   2. wasd28696-pixel/iosmusic (glass.fsh + Glass.java + Theme.java)
 */
window.GTNH_UI.THEMES = [
  // =========================================================================
  // 1. TRUE OPTICAL LIQUID GLASS THEMES (MuoniumPlayer + iOSMusic)
  // =========================================================================
  {
    id: "mp-liquid-glass",
    source: "muonium",
    engine: "muonium",
    layoutDefault: "muonium",
    name: "Muonium · 液态玻璃 (Liquid Glass)",
    shortName: "液态玻璃",
    badge: "真玻璃 · Muonium",
    isTrueGlass: true,
    desc: "1:1 原样移植 MuoniumPlayer v2.7.1-gtnh.3 GlassLiquidSurface (OverShifted 0.7/2.3/5.2/6.9 纯水滴折射透镜，无额外蓝雾/白边叠加) + GlassLook 两档透明度 (σ=0.75, 浓度=0.12 -> 根底 4.9% / 内层 0.07%, 边缘光=0.90)。",
    glass: {
      mpBlurSigma: 0.75,
      mpTintStrength: 0.12,
      mpEdgeGlow: 0.90,
      mpFusionRadius: 0.0,
      mpBloomStrength: 0.0,
      mpEdgeRefraction: 0.0,
      ior: 1.45,
      dispersion: 0.055,
      tintRgb: [0.094, 0.137, 0.192]
    },
    pal: { bg: "#182331", surface: "#26384B", hover: "#49637C", ink: "#F7FBFF", muted: "#B7C6D8", accent: "#64A8FF", accentHover: "#8BC1FF", input: "#203044", nav: "#111C2A", border: "#91A8C2", dark: true }
  },
  {
    id: "mp-crystal",
    source: "muonium",
    engine: "muonium",
    layoutDefault: "muonium",
    name: "Muonium · 琉璃 (Crystal)",
    shortName: "琉璃",
    badge: "真玻璃 · Muonium",
    isTrueGlass: true,
    desc: "MuoniumPlayer v2.7.1 第二款真玻璃透镜「琉璃」：更低雾度 (σ=0.40) 与更清透冰蓝底色 (浓度=0.09 -> 根底 4.3%)，纯粹水滴边缘折射。",
    glass: {
      mpBlurSigma: 0.40,
      mpTintStrength: 0.09,
      mpEdgeGlow: 1.05,
      mpFusionRadius: 0.0,
      mpBloomStrength: 0.0,
      mpEdgeRefraction: 0.0,
      ior: 1.48,
      dispersion: 0.068,
      tintRgb: [0.078, 0.118, 0.169]
    },
    pal: { bg: "#141E2B", surface: "#1F2E42", hover: "#3A5570", ink: "#F5FAFF", muted: "#A9BCD2", accent: "#7FC4FF", accentHover: "#A8DAFF", input: "#18293C", nav: "#0E1825", border: "#9DB8D6", dark: true }
  },
  {
    id: "mp-aurora-frost",
    source: "muonium",
    engine: "muonium",
    layoutDefault: "muonium",
    name: "Muonium · 极光霜蓝 (Aurora Frost)",
    shortName: "极光霜蓝",
    badge: "霜雾玻璃 · Muonium",
    isTrueGlass: true,
    desc: "MuoniumPlayer 霜雾玻璃档位：柔和的高斯磨砂底 (σ=4.8) 配合 #7B9CFF 极光蓝强调色，文字信息高密度页面下最沉稳护眼。",
    glass: {
      mpBlurSigma: 4.80,
      mpTintStrength: 0.34,
      mpEdgeGlow: 0.72,
      mpFusionRadius: 10.0,
      mpBloomStrength: 0.28,
      mpEdgeRefraction: 0.72,
      ior: 1.42,
      dispersion: 0.042,
      tintRgb: [0.063, 0.094, 0.153]
    },
    pal: { bg: "#101827", surface: "#17263A", hover: "#2C4660", ink: "#F3F8FF", muted: "#AAB9CF", accent: "#7B9CFF", accentHover: "#A6B8FF", input: "#1B2C44", nav: "#0C1423", border: "#5576A6", dark: true }
  },
  {
    id: "iosmusic-glass",
    source: "iosmusic",
    engine: "iosmusic",
    layoutDefault: "muonium",
    name: "iOSMusic · 原生双采液态玻璃",
    shortName: "iOSMusic 液玻",
    badge: "真玻璃 · iOSMusic",
    isTrueGlass: true,
    desc: "原样移植 wasd28696-pixel/iosmusic glass.fsh + GlassSnapshot + Glass.java：降采样 25-tap 5×5 高斯核中心 + 外圈 14px 90% 高清 RGB 1.32/1.0/0.68 折射色散边 + rgb(9,11,17) 基底 + 6% 内边缘暗角 + 6 层悬浮环境阴影 + 1px 72/255 细白描边。",
    glass: {
      iosBlurLevel: 4,
      iosTransparency: 76,
      iosFrostOnly: false,
      iosCoverSpin: true,
      tintRgb: [9 / 255, 11 / 255, 17 / 255]
    },
    pal: { bg: "#090B11", surface: "#141824", hover: "#242B3E", ink: "#F7F8FC", muted: "#B9C0D0", accent: "#FF5E9A", accentHover: "#FF85B3", input: "#171C29", nav: "#090B11", border: "#525D74", dark: true }
  },

  // =========================================================================
  // 2. MUONIUMPLAYER ALL 14 OFFICIAL SOLID & CHINESE GLAZE PRESETS (NCMTheme.java)
  // =========================================================================
  {
    id: "mp-splayer",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · SPlayer 深邃桃雅",
    shortName: "SPlayer 桃雅",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "SPlayer-Next 官方纯色暗板：#101014 内容底 + #18181C 卡片 + #2E2E33 细边 + #FFDBCB 柔桃强调色。",
    pal: { bg: "#101014", surface: "#18181C", hover: "#27272A", ink: "#E4E4E7", muted: "#A1A1AA", accent: "#FFDBCB", accentHover: "#FFE9DF", input: "#27272A", nav: "#18181C", border: "#2E2E33", dark: true }
  },
  {
    id: "mp-velvet",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 丝绒玫瑰 (Velvet Rose)",
    shortName: "丝绒玫瑰",
    badge: "官方默认",
    isTrueGlass: false,
    desc: "MuoniumPlayer 默认招牌色板：#211821 深梅丝绒 + #E48AAB 柔玫瑰粉高光。",
    pal: { bg: "#211821", surface: "#30212C", hover: "#493342", ink: "#FFF7FB", muted: "#C2AAB7", accent: "#E48AAB", accentHover: "#F4A9C4", input: "#2A1D27", nav: "#1A1219", border: "#604252", dark: true }
  },
  {
    id: "mp-aurora-tide",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 极光海 (Aurora Tide)",
    shortName: "极光海",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "深海青蓝 #0D1720 + #54D6C1 极光薄荷青强调色。",
    pal: { bg: "#0D1720", surface: "#142631", hover: "#203D4A", ink: "#EFFBFF", muted: "#91AAB5", accent: "#54D6C1", accentHover: "#7DE8D6", input: "#10212B", nav: "#091118", border: "#2B5160", dark: true }
  },
  {
    id: "mp-obsidian",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 曜石红 (Obsidian Red)",
    shortName: "曜石红",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "经典黑曜石炭黑 #1E1E1E + 标志性鲜红 #D60017。",
    pal: { bg: "#1E1E1E", surface: "#252525", hover: "#383838", ink: "#FFFFFF", muted: "#9B9B9B", accent: "#D60017", accentHover: "#F04455", input: "#292727", nav: "#191919", border: "#454545", dark: true }
  },
  {
    id: "mp-graphite",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 午夜石墨 (Midnight Graphite)",
    shortName: "午夜石墨",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "极克制的工程蓝灰石墨 #111419 + 雾钢蓝 #8FA8C7。",
    pal: { bg: "#111419", surface: "#1B2028", hover: "#323B49", ink: "#F5F7FA", muted: "#A3ACBA", accent: "#8FA8C7", accentHover: "#B4C8E5", input: "#202731", nav: "#0C0F14", border: "#4C5869", dark: true }
  },
  {
    id: "mp-sunset",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 暮色琥珀 (Sunset Ember)",
    shortName: "暮色琥珀",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "深绛暮色底 #20151B + 暖炉橙金 #F59A62。",
    pal: { bg: "#20151B", surface: "#2B1D25", hover: "#4B2D35", ink: "#FFF7F0", muted: "#CDB3A5", accent: "#F59A62", accentHover: "#FFC078", input: "#352128", nav: "#171014", border: "#70424A", dark: true }
  },
  {
    id: "mp-sage",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 鼠尾草雾 (Sage Mist)",
    shortName: "鼠尾草雾",
    badge: "官方纯色",
    isTrueGlass: false,
    desc: "深松针绿底 #121C1B + 鼠尾草绿 #72C9A2。",
    pal: { bg: "#121C1B", surface: "#1C2B29", hover: "#304742", ink: "#F1FAF5", muted: "#A8BDB4", accent: "#72C9A2", accentHover: "#9BE1BF", input: "#203632", nav: "#0D1413", border: "#4C7267", dark: true }
  },
  {
    id: "mp-porcelain",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 瓷白墨 (Porcelain Ink)",
    shortName: "瓷白墨",
    badge: "浅色瓷釉",
    isTrueGlass: false,
    desc: "温润宣纸瓷白 #F4F0EA + 陶土朱砂 #B85C38。",
    pal: { bg: "#F4F0EA", surface: "#FFFCF7", hover: "#E7DDD1", ink: "#2A2723", muted: "#817970", accent: "#B85C38", accentHover: "#D37B54", input: "#EEE7DF", nav: "#E7DED5", border: "#D4C6B8", dark: false }
  },
  {
    id: "mp-pearl",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 珍珠晨曦 (Pearl Light)",
    shortName: "珍珠晨曦",
    badge: "浅色瓷釉",
    isTrueGlass: false,
    desc: "冷冽通透的珍珠白 #EEF2F6 + 矢车菊蓝 #5E83C6。",
    pal: { bg: "#EEF2F6", surface: "#F9FBFD", hover: "#DCE5EF", ink: "#202832", muted: "#647386", accent: "#5E83C6", accentHover: "#789DDF", input: "#E7EDF4", nav: "#DDE5EE", border: "#B8C8D9", dark: false }
  },
  {
    id: "mp-cangming",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 沧溟玉釉",
    shortName: "沧溟玉釉",
    badge: "国风瓷韵",
    isTrueGlass: false,
    desc: "暖玉米白 #FAF2E0 + 沧溟青花蓝 #0E61AC。",
    pal: { bg: "#FAF2E0", surface: "#FFFBF1", hover: "#F0E4CB", ink: "#16283C", muted: "#6E7C8B", accent: "#0E61AC", accentHover: "#1D7ACE", input: "#F5EBD5", nav: "#F2E7CF", border: "#DCCFB4", dark: false }
  },
  {
    id: "mp-shuangwan",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 霜纨岫烟",
    shortName: "霜纨岫烟",
    badge: "国风瓷韵",
    isTrueGlass: false,
    desc: "素绢暖白 #FCF9E8 + 远山黛青蓝 #00808C。",
    pal: { bg: "#FCF9E8", surface: "#FFFEF6", hover: "#F1EDD8", ink: "#1E2A2B", muted: "#6F7C7D", accent: "#00808C", accentHover: "#00B7C7", input: "#F7F2DE", nav: "#F5F1DC", border: "#DCD8C0", dark: false }
  },
  {
    id: "mp-meigui",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 玫瑰月白",
    shortName: "玫瑰月白",
    badge: "国风瓷韵",
    isTrueGlass: false,
    desc: "淡月青白 #E8F0F2 + 胭脂玫瑰 #B44E60。",
    pal: { bg: "#E8F0F2", surface: "#F6FAFB", hover: "#DCE7EA", ink: "#262E31", muted: "#6B7A7F", accent: "#B44E60", accentHover: "#D87888", input: "#E1EBEE", nav: "#DEE9EC", border: "#C3D3D7", dark: false }
  },
  {
    id: "mp-qinglan",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 青岚云脂",
    shortName: "青岚云脂",
    badge: "国风瓷韵",
    isTrueGlass: false,
    desc: "云脂暖黄 #FBF1D7 + 苍竹青翠 #4E7C36。",
    pal: { bg: "#FBF1D7", surface: "#FFFAEA", hover: "#F0E4C4", ink: "#232A1D", muted: "#6F7A60", accent: "#4E7C36", accentHover: "#73AE52", input: "#F6ECD0", nav: "#F4EACD", border: "#DCD0AE", dark: false }
  },
  {
    id: "mp-xiangyun",
    source: "muonium",
    engine: "solid",
    layoutDefault: "muonium",
    name: "Muonium · 缃云晴川",
    shortName: "缃云晴川",
    badge: "国风瓷韵",
    isTrueGlass: false,
    desc: "古籍缃黄 #F7ECC0 + 晴川碧蓝 #2E7CA8。",
    pal: { bg: "#F7ECC0", surface: "#FDF7E2", hover: "#F0DFA8", ink: "#3A3320", muted: "#857A55", accent: "#2E7CA8", accentHover: "#79BEDF", input: "#F3E7BF", nav: "#EFDFA6", border: "#DCC580", dark: false }
  }
];
