# 第 145 轮：燃烧发电机 + 全界面 Tooltip 质检 + 降解室 JEI 发电需求

> 用户原话（2026-12-12 01:51）：**「降解室发电机。他的 ToolTip 并没有被渲染。你赶紧给他补上，
> 同时你写一个那个什么质检脚本，是吧？你每次过的那个每个界面必须手动调用一次那个渲染 tooltip。
> 然后呢再新增一种新的发电机……燃烧发电机：把煤炭这样子的东西输进去可以转换发电；
> 也可以输入流体，比如岩浆 / 柴油动力的柴油；可扩展、不要写死，柴油太强我会删掉、岩浆太弱我会加强；
> 一旦有的话就立刻消耗……数据驱动……默认柴油 / 岩浆 / 汽油，煤炭 / 木头支持标签（所有原木、所有木头）；
> 缓存默认 50 MFE。」**
>
> 追问澄清：「**是 JEI 界面** —— 就是用 JEI 查看它的发电需求：每 tick 消耗多少个物品 /
> 多少 mB 燃料，然后能发多少电。」

## 0. 一轮话总结

| # | 结论 | 证据 |
|---|---|---|
| ① | 用户说的「ToolTip 没渲染」有**两处真实缺陷**：机器界面漏调原版 `renderTooltip`（物品悬停永远没提示）；JEI 页的 tooltip 只在 24×16 箭头矩形里才 add（鼠标停在文字 / 槽位上就永远看不到） | `AbstractContainerScreen#render` 源码逐字节核实（无 `renderTooltip` 调用）；`DecompositionGeneratorJeiCategory#getTooltip` 旧实现 |
| ② | 新增通用质检 `tools/selfcheck_gui_tooltip_render.py`：**每个 `AbstractContainerScreen` 子类都必须在 render 方法体里手动调一次 `renderTooltip(guiGraphics, mouseX, mouseY)`**；JEI 分类必须覆写 `getTooltip` 且至少 add 一行 | 49→54 断言、含 4 条反例自证；已纳入全量自检 |
| ③ | 新增「燃烧发电机」：固体 / 流体燃料，**立刻消耗、立刻发电**；燃料数值 100% 数据包驱动（`data/<ns>/combustion_fuel/*.json`），支持 item / tag / fluid / fluid_tag；默认缓存 50,000,000 FE | `support/CombustionFuelTable`、`block/entity/CombustionGeneratorBlockEntity`、`data/rs_create_compat/combustion_fuel/builtin.json` |
| ④ | 画面走「约定好的方法」：`tools/make_gui_bg.py --slots-menu` 生成 176×166 九宫格背景 + 烘焙 45 个槽框；`renderBg` 一次 9 参 blit；`tools/gui_slot_registry.py` 登记 + 槽位对位自检 135 断言全过 | `textures/gui/combustion_generator.png`、`selfcheck_gui_slot_alignment.py` |
| ⑤ | JEI 页回答「每 tick 消耗多少 → 发多少电」：`每 tick 消耗：X 个 / Y mB`、`发电：Z FE/t`、`单份：…`；tooltip 覆盖整页；点 GUI 火焰跳 JEI | `client/CombustionGeneratorJeiCategory` / `CombustionGeneratorJeiPlugin` |
| ⑥ | 专服安全：燃料表由服务端数据包加载，客户端 JEI 通过 `OnDatapackSyncEvent` 整表下发（`SyncCombustionDisplayPacket` + `CombustionDisplayCache`） | `network/CombustionDisplaySync`、`support/CombustionDisplayCache` |

## 1. 修复一：ToolTip 没渲染（两处）+ 通用质检

### 1.1 机器界面：漏调 `renderTooltip`

1.21.1 的 `AbstractContainerScreen#render` 方法体里**没有任何** `renderTooltip` 调用
（源码 `neoforge-21.1.248-sources.jar` 核实：render 只做背景 / 事件 / 控件 / 槽位 / 浮动物品，直接 return）。
`protected void renderTooltip(...)` 是原版留给子类的钩子 —— 不手动调，槽位物品悬浮提示永远不会出现。
本工程第 95 轮 `InventoryProxyScreen`、第 108 轮 `FEEnergyCubeScreen` 都踩过；第 145 轮
`DecompositionGeneratorScreen` 又踩了一次（只画了箭头自己的 tooltip）。

修法：`DecompositionGeneratorScreen#render` 在 `super.render` 之后、自绘 tooltip 之前补
`renderTooltip(guiGraphics, mouseX, mouseY)`。全仓库 14 个容器界面现在逐个核对（`selfcheck_gui_tooltip_render.py`）。

### 1.2 JEI 页：tooltip 只在箭头矩形里 add

旧 `DecompositionGeneratorJeiCategory#getTooltip` 的判据是「鼠标落在 24×16 箭头里」——
JEI 箭头 widget 本身可以吃掉鼠标事件，玩家通常把鼠标停在文字 / 槽位上 ⇒ 体验上就是「这一页没有 tooltip」。
现在改成**整页范围**判据（JEI 只在鼠标不在槽位上时调用本方法），并给出完整「发电需求」：

```
发电需求：每 20 刻消耗 1 个（0.05 个/刻），单件发电 50 FE（2.5 FE/t）
```

箭头矩形内额外给两句升级说明（原口径保留）。

### 1.3 质检脚本：每个界面必须手动渲染 tooltip

`tools/selfcheck_gui_tooltip_render.py`：

* **C-1** 每个 `extends AbstractContainerScreen` 的 `*Screen.java`：
  * 必须覆写 `public void render(GuiGraphics...)`；
  * 方法体内必须有 `super.render(guiGraphics, mouseX, mouseY, partialTick)`；
  * 方法体内必须有 `renderTooltip(guiGraphics, mouseX, mouseY)`；
  * 用括号配对切方法体，写在旁边的方法里**不算**。
* **C-2** 每个 `extends AbstractRecipeCategory` 的 JEI 分类：必须覆写
  `getTooltip(final ITooltipBuilder ...)` 且方法体内至少一次 `tooltip.add(`（空实现 = 没做）。
* **C-3** 反例自证：漏 renderTooltip / 空 JEI getTooltip 必须判负，补上后必须判正。

结果：**54 断言 / 0 失败 / `ALL_PASS`**（15 个容器界面 + 2 个 JEI 分类）。

## 2. 新机器：燃烧发电机（`combustion_generator`）

### 2.1 行为口径

* **立刻消耗**：不是熔炉式「点火 → 烧 N 刻 → 结算」。每个 tick 只要缓存还有空间、手里有燃料，
  就**立刻**扣掉一份燃料并**立刻**把这一份的发电量写进缓存。
* **不浪费燃料**：缓存剩余空间不够一整份时，只烧「装得下的份数」；一份都装不下就一份都不扣。
* **两条燃料路径**：固体（9 格物品输入）优先，固体这一 tick 没烧到才轮到流体罐（100 mB / 份等）。
* **只输出能量**：`receiveEnergy` 恒 0；RS 网络节点 `EnergyProvider` + 相邻六面按配置推送。
* **没接网络也发电**：机器逻辑由方块实体承担，网络只负责取电。
* **拆方块不丢**：9 格物品 + 流体罐 + 缓存按 `BlockContentReleaser` 三档结算（流体永远不喷一地，
  不能回网就存进方块物品 NBT）。

### 2.2 数据驱动（用户「不要写死 / 可删可加强」）

文件：`data/<namespace>/combustion_fuel/*.json`（内置：`data/rs_create_compat/combustion_fuel/builtin.json`）。

```json
{
  "replace": false,
  "mod_loaded": "createdieselgenerators",
  "remove": ["fluid:createdieselgenerators:diesel"],
  "entries": [
    { "item": "minecraft:coal", "energy": 16000, "per_tick": 1 },
    { "tag": "minecraft:logs", "energy": 4000 },
    { "fluid": "minecraft:lava", "amount": 100, "energy": 2000 },
    { "fluid_tag": "c:diesel", "amount": 100, "energy": 120000 }
  ]
}
```

| 字段 | 语义 |
|---|---|
| `item` / `tag` | 固体燃料：一份 = 1 个物品；`tag` 是懒匹配（所有原木 = `#minecraft:logs`） |
| `fluid` / `fluid_tag` | 流体燃料：必须写 `amount`（一份 = 多少 mB） |
| `energy` | 一份燃料发多少 FE（必填，> 0） |
| `per_tick` | 每 tick 消耗几份（默认 1；上限 64） |
| `replace` | true = 清空此前累积的全部条目（含内置表） |
| `remove` | `item id` / `#item tag` / `fluid:id` / `fluid#tag` |
| `mod_loaded` | 该 mod 没装就整份跳过 |

覆盖顺序：内置命名空间 `rs_create_compat` **永远最先**，其余命名空间按字母序；同一 id 后写覆盖先写；
精确 id 永远优先于所有 tag；tag 按声明顺序匹配。于是：

* **删掉柴油**：`"remove": ["fluid:createdieselgenerators:diesel"]`
* **加强岩浆**：再写一条 `{"fluid":"minecraft:lava","amount":100,"energy":20000}`（后写覆盖先写）
* **只留自己的表**：`"replace": true` + 自己的 entries

### 2.3 默认表（内置）

| 燃料 | 一份 | 发电 / 份 | 每 tick 消耗 | 发电 / tick |
|---|---|---|---|---|
| 煤炭 `minecraft:coal` | 1 个 | 16,000 FE | 1 个 | 16,000 FE/t |
| 木炭 `minecraft:charcoal` | 1 个 | 16,000 FE | 1 个 | 16,000 FE/t |
| 煤炭块 `minecraft:coal_block` | 1 个 | 160,000 FE | 1 个 | 160,000 FE/t |
| 所有原木 `#minecraft:logs` | 1 个 | 4,000 FE | 1 个 | 4,000 FE/t |
| 所有木板 `#minecraft:planks` | 1 个 | 1,000 FE | 1 个 | 1,000 FE/t |
| 岩浆 `minecraft:lava` | 100 mB | 2,000 FE | 100 mB | 2,000 FE/t |
| 柴油 `createdieselgenerators:diesel` | 100 mB | 120,000 FE | 100 mB | 120,000 FE/t |
| 汽油 `createdieselgenerators:gasoline` | 100 mB | 160,000 FE | 100 mB | 160,000 FE/t |

> 柴油 / 汽油明显强于岩浆（用户口径：柴油太强会删、岩浆太弱会加强）；全部可在数据包里改，
> 代码里没有写死任何一份燃料 id / 数值（`selfcheck_round145` A3 会盯）。

### 2.4 配置（`rs_create_compat-common.toml`）

| 键 | 默认 | 说明 |
|---|---|---|
| `combustionGeneratorCapacity` | 50,000,000 FE（50 MFE） | 内部能量缓存上限（只输出） |
| `combustionGeneratorPushPerTick` | 10,000 FE/t | 向相邻方块推送的限速 |
| `combustionGeneratorTankCapacity` | 16,000 mB | 流体燃料罐容量 |

> **数据槽拆分**：原版 `ContainerData` 网络同步走 **short**（16 位有符号），50,000,000 直接放一个槽会被
> 截断。所有可能超过 32767 的值（存量 / 容量 / 罐量 / 发电量 …）都拆成 low/high 两个槽传输，
> 由 `CombustionGeneratorMenu` 合并（`DATA_SLOT_COUNT = 26`）。

### 2.5 GUI（176×166）

```
+--------------------------------------------+
| 标题                                        |
|  ┌──┬──┬──┐  ┌────┐  ┌────┐  ┌──┐          |  y = 18
|  ├──┼──┼──┤  │流体│  │能量│  │火│          |
|  ├──┼──┼──┤  │ 罐 │  │ 条 │  │焰│          |
|  └──┴──┴──┘  └────┘  └────┘  └──┘          |
|  玩家背包 3 × 9                              |  PLAYER_INV_Y = 84
|  快捷栏 1 × 9                                |  HOTBAR_Y = 142
+--------------------------------------------+
```

* 背景：`tools/make_gui_bg.py --bg pic/bg.png --slot pic/slot.png --width 176 --height 166
  --slots-menu "8,18,3,3" "8,84,9,3" "8,142,9,1"` → `textures/gui/combustion_generator.png`；
* `renderBg` 一次 **9 参 blit**（176×166 不是 256×256，7 参会画错），槽框全部烘焙进 PNG；
* 流体罐 / 能量条轨道 / 火焰是**动态量**，现画（流体罐 = 按比例染色柱；火焰 = 原版熔炉精灵）；
* tooltip：槽位物品（`renderTooltip`）、能量条（RS `ProgressWidget`）、流体罐（流体名 + mB）、
  火焰（上一 tick 消耗口径 + 点击进 JEI 提示）；
* 手持桶右键可往罐里倒燃料（`FluidUtil.interactWithFluidHandler`；水 / 牛奶被燃料表拒绝）。

### 2.6 JEI

* 分类「燃烧发电」（`combustion_generator`），催化剂 = 燃烧发电机物品；
* 每条配方布局：输入槽（物品 / 流体，tag 条目轮播）+ 原版箭头 + 三行文字：
  `每 tick 消耗：X 个 / Y mB`、`发电：Z FE/t`、`单份：…`；
* tooltip 覆盖整页（含 tag 条目说明「任意匹配燃料都可用；精确条目优先」）；
* 点 GUI 火焰区域 → 打开该分类；
* 数据下发：`OnDatapackSyncEvent`（进服 + `/reload`）→ `SyncCombustionDisplayPacket` →
  `CombustionDisplayCache`（专用服务器上 JEI 也有数据）。

## 3. 改动文件

### 新增（Java，14 个）

| 文件 | 作用 |
|---|---|
| `support/CombustionGeneratorSpec.java` | 唯一数值来源：库存 / 界面几何 / 上限 |
| `support/CombustionFuelProfile.java` | 一种燃料的数值快照 |
| `support/CombustionFuelTable.java` | 数据包燃料表（item/tag/fluid/fluid_tag、replace/remove、懒 tag） |
| `support/CombustionFuelDataLoader.java` | `data/<ns>/combustion_fuel/*.json` 重载监听器 |
| `support/CombustionDisplayEntry.java` / `CombustionDisplayCache.java` | JEI 展示条目 / 客户端只读镜像 |
| `block/CombustionGeneratorBlock.java` | 方块（active 变体 / 菜单 / 拆方块结算 / 桶交互） |
| `block/entity/CombustionGeneratorBlockEntity.java` | 立刻消耗 + 能量缓存 + 流体罐 + 数据槽 + 能力 |
| `network/CombustionGeneratorNetworkNode.java` | RS 网络能量提供者 |
| `network/SyncCombustionDisplayPacket.java` / `CombustionDisplaySync.java` | S2C 整表下发 |
| `menu/CombustionGeneratorMenu.java` | 45 槽菜单 + 数据槽 low/high 合并 |
| `client/screen/CombustionGeneratorScreen.java` | 176×166 界面 |
| `client/CombustionJeiRecipe.java` / `CombustionGeneratorJeiCategory.java` / `CombustionGeneratorJeiPlugin.java` | JEI |

### 修改

`RS_Create_Compat`（注册 / 创造页 / 能力 / S2C 包）、`ClientInit`（界面注册）、`Config`（3 个配置项）、
`ClientPayloadHooks` + `ClientPayloadSink`（display 镜像写入）、`DecompositionGeneratorScreen`（补 `renderTooltip`）、
`DecompositionGeneratorJeiCategory`（整页 tooltip + 发电需求）、`gui_slot_registry.py`、角色 5 个登记表类自检。

### 资源

`data/rs_create_compat/combustion_fuel/builtin.json`、`blockstates/combustion_generator.json`、
`models/block/combustion_generator{,_active}.json`、`models/item/combustion_generator.json`、
`textures/block/combustion_generator_{side,top,bottom}_{inactive,active}.png`（脚本
`tools/gen_combustion_generator_textures.py`）、`textures/gui/combustion_generator.png`、
`loot_table/blocks/combustion_generator.json`、`recipe/combustion_generator.json`、
`advancement{,_recipes}/combustion_generator.json`（由 `tools/gen_advancements.py` 生成）、中英语言键。

## 4. 验证

| 项 | 结果 |
|---|---|
| 独立 javac | `LEAD_COMPILE_OK sources=545` |
| 新质检（tooltip） | 54 断言 / 0 失败 / `ALL_PASS` |
| 本轮自检 | 84 断言 / 0 失败 / `ALL_PASS` |
| GUI 槽位对位 | 135 断言（含 7 反例）/ 0 失败 / `ALL_PASS`（新 PNG 45 格全对） |
| 全量自检 | **214 脚本 / 0 失败**（`build/round145_selfchecks3.log`） |
| Mixin 两遍静态校验 | 42 个 mixin（客户端）/ 42 个（专服，跳过 13 个 client 段），**问题 0** |
| 构建 | `BUILD SUCCESSFUL in 59s`；`rs_create_compat-1.2.2.jar` = **3,054,271 B**，sha256 `b9341ef4…0539`，`build_info` = `modVersion=1.2.2 sources=545 dirty=true` |
| 部署 | 本地实例 + SFTP `/mods` + `/client_files/mods` 三处 sha256 全等；旧 1.2.1 / 1.2.0 就地 `.disabled`，每处恰好只剩 1 个启用 jar |
| 专服真启动 | **PASS**：`Done (2.791s)!` + `[rscc-build] version=1.2.2 … sources=545`，无 Mixin 致命标记；燃料表日志 `item=3 fluid=1 itemTag=2`，缺 `createdieselgenerators` 时柴油 / 汽油条目被安全跳过 |
| 客户端真启动 | **PASS**（`CLIENT_BOOT_VERDICT=PASS`，`Sound engine started`） |

## 5. 边界（如实说明）

* **未实机截图**：GUI / 流体罐染色柱 / JEI 页的观感只有像素对位 + 编译 + 自检证据；
  本轮构建后照例做专服 / 客户端真启动探针，但不在游戏里逐项点开界面。
* **流体罐是染色柱（`fill`）而不是贴图**：动态液位必须按比例画，静态面板仍然全在 PNG 里；
  如果以后要「像 RS 网格那样贴 still 纹理」，可以复用 `GhostMarkerRenderer.renderFluid`。
* **只支持「一种流体」的罐**（换燃料种类前要把罐倒空），不支持多流体混装 —— 数据表是一对一映射，
  混装会让「这一罐到底按哪种烧」产生歧义。
* **数据槽 split 是本机自己的修复**：降解室发电机的旧数据槽（容量 100 万）仍走原版 short 同步，
  若用户看到它的电量读数异常，可另开一轮按同一 low/high 方案修（本轮不改旧机器，避免连带回归）。
* **JEI `getTooltip` 是否被 JEI 调用**已按 JEI 19.27 字节码核实（`RecipeLayout` 在鼠标不在槽位上时调用），
  但「玩家实际悬停位置」无法在无客户端截图的情况下逐像素复现。
