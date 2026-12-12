# 机械动力 & 精致存储：兼容与改善 `1.2.4`

> **一句话：`1.2.4` 修掉燃烧发电机界面里的两个观感缺陷 —— 截图里的「箭头」其实是旧代码
> 从资源包重画过的 `furnace.png` 里抠错的火焰；流体罐现在画真实的流体 still 贴图（不再是白条），
> 顶部四组元素重排成一行。同时新增 Create 航空学建材「轻质复合装甲块」：又轻、撞不碎。**

| 项目 | 版本 |
| --- | --- |
| Minecraft | `1.21.1` |
| NeoForge | `21.1.248`（版本范围 `[21,)`） |
| 机械动力 Create | `6.0.10-280`（版本范围 `[6.0,)`） |
| 精致存储 Refined Storage 2 | `2.0.9`（版本范围 `[2.0.0,3.0.0)`） |
| 本模组 | `1.2.4` |
| 模组 ID | `rs_create_compat` |

---

## 变更

### 燃烧发电机 `combustion_generator`（第 147 轮）

* **「箭头」修复**：旧火焰是从 `furnace.png` 的硬编码 `(176,0)` 抠的 —— 1.20.2 起原版把熔炉火焰
  拆成了独立 sprite，而本整合包的 Create 风格界面包又会重画整张 `furnace.png`，所以抠出来的是
  「棕色方块 + 白条」。现在改用 `blitSprite(container/furnace/lit_progress)`，跟着资源包走；
  不燃烧时同一精灵压暗，位置仍是 JEI 燃烧配方的可点区域。
* **顶部一行布局**：固体燃料 4×4（8..80）→ 流体罐（94..110）→ 火焰（124..138）→ 能量条（152..168），
  间距统一 14px、左右留白 8px；罐 / 能量条同高 70，与燃料格 4 行上下对齐。
* **流体罐画真贴图**：改用 RS `AbstractFluidRenderer` 同款「still 贴图 + tint 顶点色 + 16px 从底向上
  平铺」，柴油等 tint 为白色的流体不再是一根白条；贴图缺失的流体仍保留纯色兜底。
* **能量条保持原样**：仍是全模组唯一的 `RsccEnergyBar`（RS 原版 `ProgressWidget`），
  高度 51 → 70（RS sprite 本身 16×70）。
* 液体是直接绘制，画前先 `guiGraphics.flush()`，避免被缓冲的背景 / 槽底盖住。

### 新方块：轻质复合装甲块 `lightweight_composite_armor`（第 148 轮）

* **又轻**：Sable 物理质量 **0.25**（石头 2.0 / 木板 0.5 / 羊毛 0.25），
  通过 `#sable:super_light` 数据包标签登记。
* **撞不碎**：不进 `#sable:fragile`、不实现碰撞回调 —— 航空学里不会因撞击碎裂，
  同时仍是实心碰撞体（飞行器不会穿过去）。
* 硬度 **5.0**、爆炸抗性 **1200**、需铁镐；金属音色。
* 外观：16×16 钢框 + 45° 碳纤维斜纹芯 + 四角黄铜铆钉（程序生成，可复现）。
* 合成：`III / IHI / III`（8 张 `create:iron_sheet` + 1 个 `minecraft:honeycomb`）→ **4 块**。
* 已加入创造模式标签页、镐挖掘标签、战利品表与中英双语 lang / 帮助文本。

---

## 自检

| 自检 | 结果 |
| --- | --- |
| `selfcheck_round147_gui_arrow_fluid.py` | 32 项断言（含 3 个反例）全部通过 |
| `selfcheck_round148_lightweight_armor.py` | 30 项断言（含 3 个反例）全部通过 |
| 全量自检（`tools/_run_all_selfchecks.py`） | **217 个脚本 / 0 失败** |
| 专服真启动（`tools/verify_dedicated_server.ps1`） | **PASS**：`Done (3.246s)!`，日志 `[rscc-build] version=1.2.4` |
| 客户端真启动（`tools/verify_client_boot.ps1`） | **PASS**：`Sound engine started` + `[rscc-*]` 启动指纹 |

构建产物：`rs_create_compat-1.2.4.jar` = **3,061,246 B**，
sha256 `417ac6bc5180165314cae43e1243aec6c711aef0f5f40ecbc26dce8fe8956e71`；
本地实例 + SFTP `/mods` + `/client_files/mods` 三处回读 sha256 全等，旧版统一改名 `.disabled`。

落地记录：

* `docs/ROUND147_GUI_AND_FLUID.md`
* `docs/ROUND148_LIGHTWEIGHT_ARMOR.md`
