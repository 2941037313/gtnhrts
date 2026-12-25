# GTNH-RTS 旧版像素图标美术规范与绘画提示词清单

> 本文保留给旧版像素界面。现在的五页签主界面主要使用代码绘制图标。请使用 [当前出图提示词](UI_ART_PROMPTS.md)，直接覆盖以下 26 张图片只能影响仍调用旧加载器的控件。

旧版「液态玻璃 × Minecraft 玩家容器风格」前端有 **26 个像素图标槽位**，原有占位图标为 16×16。

---

## 一、画师通用规范（请发给画师 / 填入绘图风格前缀）

- **画布尺寸**：推荐 **`16×16` 像素**（也完全支持 **`32×32` 像素**，游戏内以 `GL_NEAREST` 最近邻无模糊缩放渲染）。
- **文件格式**：32-bit **透明背景 PNG**（RGBA），主体居中，四周保留 1px 安全边距（16×16 画布主体约占 12×12 ~ 14×14）。
- **美术风格**：**Minecraft / GregTech: New Horizons (GTNH) / AE2 科技工业风像素画**。
  - 深色轮廓描边（推荐深钢蓝黑 `#161B24`，避免纯黑死硬）；
  - 统一左上角 45° 柔和高光 + 右下角暗部过渡（类似 Minecraft 1.7.10 / Modernity / GTNH 物品贴图手感）；
  - 色彩饱和度适中偏清透，适配**深色与浅色液态玻璃底板**（避免纯白无描边或纯黑无高光导致在浅/深主题下隐身）；
  - **不要自带外框/按钮底板**（外层液态玻璃槽位框已由前端代码统一绘制）。
- **通用英文风格后缀**（若用 AI 辅助出草图可拼接在每条提示词后）：
  ```text
  16x16 pixel art game icon, Minecraft GregTech AE2 sci-fi industrial mod style, crisp pixel edges, no anti-aliasing, dark navy-charcoal 1px outline (#161B24), top-left lighting, centered on transparent background, no background box, no border frame, clean readable silhouette
  ```

### 替换与实时预览方式（两种任选）
1. **直接替换源码打包**：将画好的 PNG 覆盖到  
   `src/main/resources/assets/gtnhrts/textures/gui/pixel_icons/<文件名>.png`  
   重新执行 `.\package.ps1` 即可。
2. **游戏内资源包热重载（推荐给画师边画边看！）**：新建一个普通 MC 资源包，放入  
   `assets/gtnhrts/textures/gui/pixel_icons/<文件名>.png`  
   加载该资源包后，每次覆盖 PNG 在游戏里按 **`F3 + T`** 即可秒级热刷新查看实机效果！

---

## 二、26 个像素图标详细清单与提示词

### A. 顶部核心文件夹页签（5 个）
> 位于主液态玻璃窗口顶边（类似玩家背包顶部页签），显示尺寸约 16×16 ~ 18×18。

| # | 文件名 | 界面位置与含义 | 中文绘画需求 / 提示词 | 英文参考提示词 |
|---|---|---|---|---|
| 1 | `nav_home.png` | 顶部页签 · **基地总览** | 像素风科幻工业基地控制塔/微型堡垒，钢灰建筑主体，顶部带发亮天蓝色能量信标核心，干净稳重 | isometric tiny sci-fi industrial base command tower with glowing cyan beacon crystal on roof, steel gray and blue accents |
| 2 | `nav_crafting.png` | 顶部页签 · **自动合成** | 像素风工作台与发光科技齿轮结合：经典木质/金属合成台面板，中央嵌一枚发青蓝光的精密工业齿轮 | pixel art crafting table fused with a glowing cyan mechanical gear at center, warm oak trim and brushed steel |
| 3 | `nav_storage.png` | 顶部页签 · **工作区域 / 仓储** | 像素风工业金属存储箱 / AE2 存储单元柜，银灰箱体、金色锁扣、正面带一条发浅蓝光的存储状态指示条 | pixel art industrial metallic storage chest / ME drive cabinet, brushed steel body, gold latch, glowing blue LED strip |
| 4 | `nav_lines.png` | 顶部页签 · **产线管理** | 像素风自动化工厂管道网络节点：金属输料管汇入中央能量分流器，末端带青/绿/金三色原料流向光点 | pixel art factory automation pipe network hub with glowing cyan, emerald, and gold conduit nodes |
| 5 | `nav_blueprints.png` | 顶部页签 · **蓝图库** | 像素风经典建筑蓝图卷轴：深钴蓝色图纸、白色等轴测线框网格、右下角微卷起露出钢质轴芯 | pixel art architectural blueprint scroll, cobalt blue paper with crisp white isometric grid lines, rolled corner |

---

### B. 左侧上舱：专项玩法耳栏（5 个）
> 位于主窗口左侧外部独立玻璃耳栏上半段（类似玩家背包左侧与 AE2 终端左侧快捷按钮），显示尺寸约 20×20。

| # | 文件名 | 界面位置与含义 | 中文绘画需求 / 提示词 | 英文参考提示词 |
|---|---|---|---|---|
| 6 | `nav_special.png` | 左耳栏 · **农业 · 养蜂 · 神秘时代** | 像素风生态徽章：一片鲜嫩翠绿作物嫩芽为主体，右下点缀一小块金色六边形蜂巢与一颗微光紫色魔力结晶 | pixel art vibrant emerald crop leaf sprout paired with a tiny golden honeycomb cell and a small arcane purple crystal |
| 7 | `nav_oresim.png` | 左耳栏 · **世界探索 / 矿脉雷达** | 像素风科技探测雷达准星：青色圆形扫描环与十字准星，中心锁定一块闪烁金/青光泽的粗矿石晶簇 | pixel art cyan sci-fi radar crosshair ring locking onto a sparkling golden-cyan raw ore cluster in the center |
| 8 | `nav_tinkers.png` | 左耳栏 · **匠魂工坊** | 像素风匠魂熔铸锻锤：斜置 45° 的厚重钢铝锤头带炽热橙金熔融锻纹，深色橡木锤柄 | pixel art Tinkers Construct forging hammer tilted 45 degrees, heavy steel head with glowing molten orange edge, oak handle |
| 9 | `nav_world.png` | 左耳栏 · **建造与导航** | 像素风精密工业指南针：银钢外圈、深蓝盘面、红白双色尖锐磁针指向东北，带微弱青色坐标刻度 | pixel art precision steel navigation compass, dark slate dial, crisp red-and-cyan needle pointing northeast |
| 10 | `nav_ai.png` | 左耳栏 · **AI 指挥官** | 像素风璀璨四角星芒神经核心：紫青渐变发光菱星主体，周围带两颗细小白色脉冲星点 | pixel art luminous four-point neural star core in arcane violet and electric cyan gradient with tiny white sparkles |

---

### C. 左侧下舱：窗口与环境快捷控制（6 个）
> 位于主窗口左侧外部独立玻璃耳栏下半段，显示尺寸约 20×20。

| # | 文件名 | 界面位置与含义 | 中文绘画需求 / 提示词 | 英文参考提示词 |
|---|---|---|---|---|
| 11 | `ctrl_nei_dock.png` | 左耳栏 · **NEI 侧栏开关** | 像素风三栏停靠窗口图标：中间深灰主窗，左右两侧带发青蓝光的小格子侧栏，直观表达左右 NEI 面板 | pixel art three-column UI window icon with glowing cyan left and right sidebar panels flanking a slate center window |
| 12 | `ctrl_builder_3d.png` | 左耳栏 · **3D 俯视建造** | 像素风等轴测全息投影立方体：通透冰蓝色半透明线框方块，棱角发亮白色高光，表达 3D 幽灵投影建造 | pixel art isometric glowing cyan holographic wireframe cube block with bright white crystal edges |
| 13 | `ctrl_island.png` | 左耳栏 · **收起到灵动岛** | 像素风顶部悬浮胶囊图标：圆润深色药丸胶囊内含绿/蓝双状态指示灯，下方带一个小巧向上的折叠箭尖 | pixel art sleek dark top pill capsule with tiny emerald and cyan indicator dots and a small upward chevron below |
| 14 | `ctrl_theme_dark.png` | 左耳栏 · **切换深色主题** | 像素风弯月与星光：柔和暖金色新月，右侧伴随一颗小巧发淡青白光的四角星 | pixel art warm golden crescent moon with a tiny pale cyan four-point star beside it |
| 15 | `ctrl_theme_light.png` | 左耳栏 · **切换浅色主题** | 像素风暖金太阳：中心亮白暖金圆盘，四周 8 道对称利落像素光芒 | pixel art radiant warm golden sun with bright core and 8 symmetrical crisp pixel rays |
| 16 | `ctrl_settings.png` | 左耳栏 · **模组设置** | 像素风钢制精密 8 齿机械齿轮：亮银金属高光、深灰阴影、中央镂空轴孔 | pixel art metallic brushed-steel 8-tooth mechanical cog gear with crisp bevel highlights and hollow center |

---

### D. 顶栏右侧：导航与全局搜索（3 个）
> 位于顶部页签右侧的轻量化玻璃导航条内，显示尺寸约 16×16。

| # | 文件名 | 界面位置与含义 | 中文绘画需求 / 提示词 | 英文参考提示词 |
|---|---|---|---|---|
| 17 | `hdr_back.png` | 顶栏 · **返回上一页** | 像素风金属左向箭头：银白金属斜面箭头，轮廓利落，略带冷色高光 | pixel art crisp brushed-silver left-pointing arrow with beveled highlight |
| 18 | `hdr_forward.png` | 顶栏 · **前进下一页** | 像素风金属右向箭头：与 `hdr_back` 严格水平镜像对称 | pixel art crisp brushed-silver right-pointing arrow, exact mirror of back arrow |
| 19 | `hdr_search.png` | 顶栏 · **全局搜索框** | 像素风玻璃放大镜：银色圆框、淡青色反光玻璃镜片、斜向深灰金属手柄 | pixel art magnifying glass with silver rim, sky-blue reflective glass lens, diagonal dark steel handle |

---

### E. 底部机械执行坞栏与状态核（7 个）
> 位于主窗口底部嵌入式机器控制条中，左侧为动态状态核，右侧为执行指令像素槽位，显示尺寸约 16×16。

| # | 文件名 | 界面位置与含义 | 中文绘画需求 / 提示词 | 英文参考提示词 |
|---|---|---|---|---|
| 20 | `act_resume.png` | 底栏 · **恢复中断任务** | 像素风青色逆时针回环续做箭头：环形亮青箭头带白色高光，表达断点恢复 | pixel art glowing cyan circular counter-clockwise resume arrow with white specular pixel |
| 21 | `act_play.png` | 底栏 · **启动 / 继续队列** | 像素风翠绿启动三角形：饱满翡翠绿右向三角播放键，左上边缘带高光 | pixel art emerald green play triangle icon with crisp top-left highlight and dark outline |
| 22 | `act_pause.png` | 底栏 · **暂停任务** | 像素风琥珀金双竖暂停柱：两根圆润厚实的金橙色竖条，立体高光 | pixel art amber-gold double vertical pause bars with glossy top-left highlight |
| 23 | `act_stop.png` | 底栏 · **急停所有任务** | 像素风赤红急停方块：饱和宝石红圆角实心方块按键，带警报式高光切面 | pixel art crimson red emergency stop square button with crisp beveled highlight |
| 24 | `act_autobuild.png` | 底栏 · **自动建造开关** | 像素风高压能量闪电：明黄至亮白渐变锯齿闪电，力量感强 | pixel art bright electric gold-to-white lightning bolt icon with crisp dark outline |
| 25 | `act_queue.png` | 底栏 · **生产队列** | 像素风工业任务清单板：银白金属夹板/清单卡，三条带青/绿/金彩点的任务横杠 | pixel art metallic task clipboard / queue list card with three rows marked by cyan, green, and gold status dots |
| 26 | `status_core.png` | 底栏左侧 · **指挥核心状态灯** | **重要：请画成纯白-银灰明度阶（灰阶无彩色）** 的菱形/八边形晶体核心！前端会根据「空闲（灰蓝）/ 运行（翠绿）/ 暂停（琥珀）/ 烧制（熔橙）/ 待启动（天蓝）」自动给晶体实时着色 | pixel art monochrome white-and-silver faceted energy core crystal (grayscale only for runtime color tinting), bright center specular highlight |
