# 机械动力 & 精致存储：兼容与改善 `1.2.2`

> **一句话：`1.2.2` 新增「燃烧发电机」（固体 / 流体燃料立刻发电，燃料表 100% 数据包驱动），
> 并修掉降解室发电机的 ToolTip 两处真实缺陷（机器界面漏调 `renderTooltip`、JEI 页 tooltip 只在箭头
> 矩形里出现），同时新增一条通用质检：每个容器界面必须手动渲染一次 tooltip。**

| 项目 | 版本 |
| --- | --- |
| Minecraft | `1.21.1` |
| NeoForge | `21.1.248`（版本范围 `[21,)`） |
| 机械动力 Create | `6.0.10-280`（版本范围 `[6.0,)`） |
| 精致存储 Refined Storage 2 | `2.0.9`（版本范围 `[2.0.0,3.0.0)`） |
| 本模组 | `1.2.2` |
| 模组 ID | `rs_create_compat` |

---

## 新增

### 燃烧发电机 `combustion_generator`

* **立刻消耗**：燃料到位的下一 tick 就扣燃料、写电（不是熔炉式进度条）；缓存装不下就一份都不扣。
* **固体**：9 格物品燃料（煤 / 木炭 / 煤炭块 / 所有原木 / 所有木板 …，按 tag 匹配）。
* **流体**：自带燃料罐（默认 16,000 mB），岩浆 / 柴油 / 汽油 …；手持桶右键可直接倒燃料。
* **数据驱动**：`data/<namespace>/combustion_fuel/*.json` 定义 item / tag / fluid / fluid_tag +
  `energy` / `amount` / `per_tick`；支持 `replace` / `remove` / `mod_loaded`。
  删柴油 = `"remove": ["fluid:createdieselgenerators:diesel"]`；加强岩浆 = 同 id 再写一条覆盖。
  **代码里没有写死任何燃料 id / 数值。**
* **默认表**：煤 16,000 FE/个、原木 4,000 FE/个、木板 1,000 FE/个、岩浆 2,000 FE/100 mB、
  柴油 120,000 FE/100 mB、汽油 160,000 FE/100 mB，均为每 tick 1 份。
* **缓存默认 50,000,000 FE（50 MFE）**，只输出；RS 网络能量池 + 相邻六面推送（默认 10,000 FE/t）。
* **界面**：`tools/make_gui_bg.py` 生成的 176×166 九宫格背景（45 个槽框烘焙进 PNG），一次 9 参 blit；
  能量条 / 流体罐 / 火焰均带 tooltip。
* **JEI**：新增「燃烧发电」分类，逐条写出「每 tick 消耗多少物品 / 多少 mB → 发多少 FE/t」；
  点界面火焰跳 JEI；专服数据由 S2C 整表快照下发。

## 修复

1. **降解室发电机：槽位物品没有悬浮提示。** 1.21.1 的 `AbstractContainerScreen#render` 不会自动调用
   `renderTooltip`（原版留给子类的钩子），本界面只画了箭头自己的 tooltip。已在 `render` 里补
   `renderTooltip(guiGraphics, mouseX, mouseY)`。
2. **降解室发电机 JEI 页：tooltip 几乎看不到。** 旧实现只在 24×16 的箭头矩形里 add；现在覆盖整页，
   并写出完整「发电需求」（每 X 刻消耗 1 个、单件发电、平均 FE/t）；箭头区域保留升级说明。
3. **新增通用质检** `tools/selfcheck_gui_tooltip_render.py`：每个 `AbstractContainerScreen` 子类都必须在
   `render` 方法体里手动调一次 `renderTooltip(...)`；每个 JEI 分类必须覆写 `getTooltip` 且至少 add 一行。
   含 4 条反例自证。

## 兼容性 / 存档

* **旧存档 / 旧机器零改动**：只新增方块与配方，不改任何既有方块实体 NBT 布局。
* **燃料表缺 mod 时安全跳过**：没装 `createdieselgenerators` 时柴油 / 汽油条目只打一条日志，不影响其它燃料。
* 新增数据包目录 `combustion_fuel`；旧数据包不需要改。

## 验证

| 项 | 结果 |
|---|---|
| 独立 javac | `LEAD_COMPILE_OK sources=545` |
| 全量自检 | **214 脚本 / 0 失败** |
| 通用 tooltip 质检 | **54 断言 / 0 失败 / `ALL_PASS`** |
| 第 145 轮自检 | **84 断言 / 0 失败 / `ALL_PASS`** |
| GUI 槽位对位 | **135 断言（含 7 反例）/ 0 失败**（新 PNG 45 格全对） |
| Mixin 两遍静态校验 | 问题 0 |
| 构建 | `BUILD SUCCESSFUL in 59s`；jar **3,054,271 B**，sha256 `b9341ef4573351c8d88f3f3de1c7f12ebdf6b03ff109a0fb051419fe363a0539` |
| 部署 | 本地实例 + SFTP `/mods` + `/client_files/mods` 回读 sha256 全等；旧版本已 `.disabled` |
| 专服真启动 | **PASS**（`Done (2.791s)` + `[rscc-build] version=1.2.2`） |
| 客户端真启动 | **PASS**（`Sound engine started`） |

详细走查与边界见 `docs/ROUND145_COMBUSTION_GENERATOR.md`。
