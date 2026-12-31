<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/hero-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/images/hero-light.svg">
    <img src="docs/images/hero-dark.svg" width="100%" alt="GTNH RTS Commander — 按 B 选好成品和数量，角色自动翻箱、加工并收货的 GTNH 客户端模组">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/2941037313/gtnhrts/releases/latest"><img src="https://img.shields.io/github/v/release/2941037313/gtnhrts?style=flat-square&label=%E6%AD%A3%E5%BC%8F%E7%89%88&color=0863AF" alt="最新正式版"></a>
  <a href="https://github.com/2941037313/gtnhrts/releases"><img src="https://img.shields.io/github/downloads/2941037313/gtnhrts/total?style=flat-square&label=%E4%B8%8B%E8%BD%BD%E9%87%8F&color=168A65" alt="总下载量"></a>
  <img src="https://img.shields.io/badge/GTNH-2.9.x%20%7C%20MC%201.7.10-4EA4F5?style=flat-square" alt="适用于 Minecraft 1.7.10 与 GTNH 2.9.x">
  <a href="https://github.com/2941037313/gtnhrts/actions/workflows/ci.yml?query=branch%3Anew"><img src="https://img.shields.io/github/actions/workflow/status/2941037313/gtnhrts/ci.yml?branch=new&style=flat-square&label=%E6%9E%84%E5%BB%BA" alt="new 分支构建状态"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-LGPL--3.0-516174?style=flat-square" alt="LGPL-3.0 协议"></a>
</p>

<p align="center">
  <a href="https://github.com/2941037313/gtnhrts/releases/latest"><strong>下载正式版</strong></a> ·
  <a href="#界面预览">界面预览</a> ·
  <a href="#怎么安装">怎么安装</a> ·
  <a href="#第一次合成">第一次合成</a> ·
  <a href="docs/main-build.md">玩家手册</a> ·
  <a href="docs/workspace.md">工作区和产线</a> ·
  <a href="docs/commander-themes.md">界面主题</a> ·
  <a href="https://github.com/2941037313/gtnhrts/issues/new/choose">反馈问题</a>
</p>

**GTNH RTS 是个帮你自动合成和建造的客户端模组。** 想做一组电路板，材料却散在好几个箱子里？按 **B** 选好成品、填上数量，角色就会去翻箱取料、做零件、给机器投料，再把成品收回来。卡在哪一步，点开任务就能看。

---

## 界面预览

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/showcase-home-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/images/showcase-home-light.png">
    <img src="docs/images/showcase-home-dark.png" width="100%" alt="GTNH RTS Commander 新版总览界面：左侧线性图标导航，上方查看合成队列与最近合成，下方快速下单">
  </picture>
</p>

<table>
  <tr>
    <td width="50%" align="center">
      <img src="docs/images/showcase-recipe-tree.png" width="100%" alt="新版合成树界面：展示原料、成品、工作台与缺口提示，支持 8/16/32/64 快捷设数"><br>
      <strong>合成树</strong>：原料、成品与缺口一目了然，快捷调整数量
    </td>
    <td width="50%" align="center">
      <img src="docs/images/showcase-pattern-edit.png" width="100%" alt="新版样板左右分栏编辑界面：左侧切换样板，右侧直接调整配方与用料"><br>
      <strong>样板分栏编辑</strong>：左侧随时切换样板，右侧直接改配方
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/images/showcase-veins.png" width="100%" alt="世界探索界面：集中查看矿脉、油田、结构、群系与种子反推"><br>
      <strong>世界探索</strong>：矿脉、油田、结构、群系与种子反推
    </td>
    <td width="50%" align="center">
      <img src="docs/images/showcase-stoneborn.png" width="100%" alt="深铁主题总览界面，内置浅色、暗色、深铁与像素四套主题"><br>
      <strong>四套内置主题</strong>：浅色、暗色、深铁与像素
    </td>
  </tr>
</table>

---

## 怎么安装

> [!NOTE]
> 适用于 **Minecraft 1.7.10 和 GT New Horizons 2.9.x**（LWJGL3ify，Java 17–26）。只装在自己的客户端，服务器不用装。联机前请先确认服务器允许使用自动化模组。

1. 退出游戏，下载 [gtnhrts-0.2.12.jar](https://github.com/2941037313/gtnhrts/releases/download/v0.2.12/gtnhrts-0.2.12.jar)。保留整合包里的 **ModularUI2**。
2. 在启动器里打开整合包的游戏目录，把旧版 gtnhrts 移出 `mods`，再把新 JAR 放进去。只留一份。
3. 进世界，关掉背包和聊天框，按 **B**。没反应就去 **选项 → 控制**，找到 **GTNH RTS**，把冲突的按键换掉。

**[v0.2.12 更新说明](docs/releases/v0.2.12.md)** · [SHA-256 校验文件](https://github.com/2941037313/gtnhrts/releases/download/v0.2.12/SHA256SUMS.txt) · [操作指南](docs/main-build.md) · [旧版手册](docs/guide.md)

**旧存档升级提醒**　启用产线的进料箱和出料箱默认可取可存。紧挨机器或管道的普通箱子也可能被用于归仓。仅供产线内部周转的箱子，请在 **工作区 → 产线 → 新建产线 → 单独保护缓冲箱** 中选中并保存。[查看箱子设置和漏斗收货示例](docs/workspace.md#给组装机接两个箱子)

---

## 第一次合成

先做 **1 个熔炉**。把工作台放在角色能走到的地方，准备 8 个圆石，给背包留一个空位。装有 ServerUtilities 时，工作台和要用的箱子都要放在[本队认领区块](docs/workspace.md#扫描范围)里，等领地同步后再开始。

1. 圆石在箱子里时，按 **B → 库存 → 检查全部库存**。知道在哪个箱子里，也可以在 **工作区 → 仓储** 选中它，点 **检查此处**。材料都在背包里可以跳过。
2. 在 **样板** 点 **＋**，搜「熔炉」，中键点熔炉，在 **合成预览** 填 **1**。核对材料、缺口和预计用时后，点 **开始合成** 或 **加入队列**。也可以左键点 NEI 配方旁的 **★** 打开预览，右键看合成树。蓝色 **＋** 左键加入队列，右键立即下单。
3. 在 **总览** 点队列里的物品查看合成树，点数量修改订单总量，点箭头上移或下移。右键可置顶或置底，点任务右侧的红色按钮可取消。已开工的订单也能改总量，已经投料的批次会收完。
4. 回到游戏画面按 **P** 暂停或继续，**Shift + P** 停止任务。遇到能重试的卡单，按屏幕底部提示的键重试。按 **Esc** 后可以用鼠标左键拖动任务浮窗，游戏会记住位置。

- **管理样板**：在 **样板** 网格里，左键选中后在右侧编辑，点左侧其他样板即可切换。多产物配方可点右侧产物格[切换下单目标](docs/main-build.md#挑选和保存做法)。中键打开合成预览，右键可以编辑合成树、暂停或恢复样板、删除样板。给 NEI 里能识别的配方点爱心也会生成样板，取消爱心不影响手动保存的样板。
- **外观与做法策略**：**设置 → 外观** 可以调整格子大小、合并库存和样板，或切换主题，默认使用蓝白配色的 **浅色**。**设置 → 合成** 默认选择 **仅样板**，缺少做法时需要手选。希望系统自动补全做法时，改为 **样板优先**。[了解如何指定材料和保存样板](docs/main-build.md#挑选和保存做法)

- **自动移动**可在 **设置 → 移动与寻路** 里调整。默认安全飞行会绕开热管和裸线之间不足 4 格的通道。在同一页可以[划禁飞区](docs/advanced.md#给厂房划禁飞区)，让角色在车间内走路、从屋顶上方飞过。

> [!TIP]
> 切换页面或关窗重开后，**合成树** 会记住上次打开的做法、手选材料和数量。退出存档或断开服务器后会清空这份临时记忆。想留到下次登录，用 **保存样板**。

---

## 还能拿它做什么

| 我想做的事 | 怎么用 |
| --- | --- |
| 从几只箱子里凑一组铁锭 | 在库存搜「铁锭」，左键取一组，右键只取一个。第一只箱子不够，角色会去下一只接着拿。 |
| 确认角色会去哪里开箱 | 装有 ServerUtilities 时只使用[本队认领区块](docs/workspace.md#扫描范围)，没有领地或尚未同步时停下。只有未安装时才使用附近区块。 |
| 看某只箱子或储罐里有什么 | 在 **工作区 → 仓储** 左键单击设备，右侧直接显示[库存记录](docs/storage.md#查看一只箱子或储罐)。单一流体会显示大图标、名称和升数。 |
| 不让角色动某几个箱子 | 在 **工作区 → 仓储** 右键箱子，点 **拉黑**。想恢复使用，到 **黑名单** 点 **解除拉黑**。只想用几只箱子时，在 **仓储设置** 开启 **只用指定仓储**，再右键 **指定此仓储**。 |
| 指定用组装机做箱子 | 在[合成树](docs/main-build.md#挑选和保存做法)点箱子，选组装机图标。改动只用于本单，想下次复用再点 **保存样板**。 |
| 材料不够一整单 | 在合成树点 **先做 12 个** 等按钮，只下单当前能完成的数量。剩余数量不会排队。 |
| 在基地上空摆一排机器 | 按 **G** 切换俯视，先摆投影，确认方向再建。[建造和飞行](docs/advanced.md#俯视建造) |
| 从 ME 网络取液、往抽屉存液 | 准备相应的容器，在库存里选 **流体**。[查看取存方法](docs/storage.md#直接从-me-网络取液) |

<details>
<summary><strong>展开更多玩法（只进/只出箱、工具自动归还、高炉排查、找矿与魔法自动化等 14 项）</strong></summary>

<br>

| 我想做的事 | 怎么用 |
| --- | --- |
| 原料箱只出，收货箱只进 | 右键箱子打开 **用途与优先级**，原料箱只勾 **可取**，收货箱只勾 **可存**。普通箱两项都勾。两项都取消会暂停存取，格子右上角显示暂停标记。可以[按组或多选设置](docs/storage.md#指定哪些箱子可以用)。 |
| 让工具用完回原箱 | **设置 → 仓储 → 归还借用的工具和模具** 默认开启。**归还名单** 默认填 `tools`，可用逗号追加 `模组名:物品名@数值` 或 `ore:矿辞名`。只想归还 GT 研钵可改填 `gregtech:gt.metatool.01@24`。自带和本单新做的工具留在背包里，换下的旧透镜和模头完工后装回原机。原箱禁止存入时也不会把借来的工具送去别处。 |
| 优先把余料和副产物放进指定箱子 | 在 **工作区 → 仓储** 右键箱子，打开 **用途与优先级**。用 **− / +** 或输入整数，数字越大越先存，默认 0。只在允许写入且有容量的容器中选择。成品和背包里原有的同类物品会留下。可在 **设置 → 仓储** 关闭 **余料和副产物自动归仓**。 |
| 让角色晚上自己找床 | 打开 **设置 → 移动与寻路 → 夜间自动找床睡觉**，默认关闭。主世界入夜或遇到雷暴时，关掉界面、停止手动移动，等其他自动任务结束，角色就会在附近找床。 |
| 重新做一笔取消的订单 | 在 **总览 → [合成记录](docs/main-build.md#查看合成记录)** 点 **再下一单**。想先改数量或做法，点物品打开草稿。 |
| 给箱子指定木板 | 点树顶的箱子，选 **改用料**，搜索木种或把背包里的木板拖到输入格。想改用哪种原木，再点树中的木板。 |
| 查看哪道工序最慢 | 点合成树的 **瓶颈** 定位，展开 **步骤** 查看每步的进度、数量和用时。 |
| 找出哪台高炉有问题 | 在 **工作区 → 机器** 左键单击机型看详情。同组有多台时，再点一次同一格查看单台的线圈、炉温和供电，也可以筛选 **仅异常**。 |
| 让机器从指定的箱子进料、出料 | 在 **工作区 → 绑定机器** 左键点机器，直接设置进出料和参数。可参考[给组装机接两个箱子](docs/workspace.md#给组装机接两个箱子)。 |
| 拆除排队期间长草的泥土 | 普通泥土长成草方块后仍会继续铲。原位置换了别的方块，或 GT 机器型号变了，角色会停手。 |
| 培育作物、养蜂、做研究、找矿 | 在 **工具** 里选玩法。[作物、养蜂和探索](docs/advanced.md#作物养蜂和探索) |
| 用锤子自动挖矿 | 带上采收等级足够的 GT 锻造锤或匠魂大锤。角色用匠魂大锤时先潜行再挖单格，跳过带额外范围改造的工具。GT 锤可能改变掉落物。 |
| 重进后接着找矿 | 按 **O → 种子反推** 查看上次的种子和进度。主世界支持 GT 小矿时，可在 [X=16、Z=16 附近采样](docs/advanced.md#重新进服后找矿)，无需先找村庄。已核验的 S48 可用于预测矿脉，找油田要用完整种子。[扫描记录和种子保存](DEVELOPMENT.md#种子反推的扫描记录) |
| 使用血祭坛、注魔、坩埚和植物魔法设备 | 按 **B → 工具 → 农业与魔法**，查看[准备步骤](docs/main-build.md#血祭坛注魔坩埚和植物魔法)。 |

</details>

---

## 让本机 AI 软件连接游戏

在 **设置 → AI 助手 → 本机访问** 点 **复制 MCP 地址**，到电脑上的 AI 软件中添加一个 **Streamable HTTP** 服务并粘贴。默认地址是 `http://127.0.0.1:25575/mcp`，改过端口请以游戏里复制的地址为准。无需另开脚本。原有本地程序仍可使用 `/api/v1`。

游戏内助手接收你在游戏里输入的指令。MCP 让外部软件直接调用同一批游戏工具，不需要给游戏内助手配置模型。例如让它查背包、查看合成队列、诊断缺料或开始合成。游戏内的文字助手不会调用截图和读取故障日志这两项工具。外部软件可通过本地接口请求它们，截图需要进入世界并使用 OpenGL。

> [!WARNING]
> **默认开启本地接口，访问令牌留空。** 这样同一台电脑上的其他程序也能读取游戏信息、请求游戏截图和操作角色。只允许自己信任的软件连接。有需要可以设置访问令牌，在客户端填写 `Authorization: Bearer <令牌>`。不使用时关闭 **本地接口**，MCP 和原有本地接口会同时停用，不影响在游戏里使用助手。

---

## 遇到问题

先看[卡住了怎么办](docs/guide.md#卡住了怎么办)。如果还不行，[提交反馈](https://github.com/2941037313/gtnhrts/issues/new/choose)，写上 **整合包版本、模组文件名、做的东西、停在哪一步**。最好再附一张那一步的截图。

**生产记录器和自动报错默认开启。** 本机保留最近 20 次生产运行。自动化出错时会向维护者发送本次操作、游戏内坐标、背包及机器槽位等诊断信息，生产故障还可附带本次脱敏记录的压缩包。反馈时附上聊天栏的报告编号即可。点主面板底栏的纸飞机可关闭上报，在 **设置 → 合成** 可单独关闭生产记录器。[查看上报范围和保留期限](docs/item-safety.md#自动报错)

---

<p align="center">
  <a href="DEVELOPMENT.md">开发与测试</a> ·
  <a href="UI_API_REFERENCE.md">界面和本地 API</a> ·
  <a href="docs/CHANGELOG.md">更新记录</a> ·
  <a href="https://github.com/2941037313/gtnhrts/actions/workflows/ci.yml">构建状态</a> ·
  <a href="LICENSE">LGPL-3.0</a>
</p>

<p align="center">
  感谢 <a href="https://github.com/Hcrab/RTSbuilding">Hcrab / JerryLunar</a> 的俯视建造模组、<a href="https://github.com/GTNewHorizons">GTNewHorizons</a> 社区和 <a href="https://github.com/Kiwi233/Translation-of-GTNH">Kiwi233 的 GTNH 中文翻译</a>。
</p>
