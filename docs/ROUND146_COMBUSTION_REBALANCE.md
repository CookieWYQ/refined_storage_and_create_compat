# 第 146 轮：燃烧发电机扩容重平衡（16 格 / 100 桶 / 高热量优先 / 完整 I/O）

> 用户原话（2026-12-12 09:38，语音转写整理）：
> **「固体材料槽里面默认也是什么都放进去的，但是只会消耗可以使用的；默认消耗就是优先消耗那些热高的
> （产生能量多的）。把它改成和降解室发电机一样是 16 个；流体燃料改成 100 桶。最关键的一点：它的
> inventory 是暴露的——我可以从里面提取流体、也可以从里面提取物品，可以从外面输入物品、可以从外面
> 输入流体，都是完全正确的。煤炭的发电量改成 800，煤炭块 8000，原木 750，木板 400，岩浆 1000，
> 柴油 10000，汽油 10000；消耗量不变。这个新的发电机界面也要像之前那个界面一样有显示电量的能量条。」**

## 0. 一轮话总结

| # | 结论 | 证据 |
|---|---|---|
| ① | 固体燃料从 **9 格（3×3）扩到 16 格（4×4）**，与降解室发电机同口径；界面 176×166 → **176×182**，52 个槽框全部烘进 PNG | `CombustionGeneratorSpec` / `CombustionGeneratorMenu` / `combustion_generator.png` |
| ② | 流体罐默认从 16,000 mB 提到 **100,000 mB = 100 桶** | `Config.combustionGeneratorTankCapacity` |
| ③ | 固体槽**什么都能放**（不再有 `isItemValid` 白名单），机器只消耗数据包表认得的；不认得的原样保留 | `CombustionGeneratorBlockEntity` 的 `ItemStackHandler` |
| ④ | **高热量优先**：16 格固体 + 罐内流体统一按 `energyPerTick()`（FE/t）从高到低选，同值按环形游标轮转 | `consumeFuel` |
| ⑤ | **物品 / 流体库存全向可插可抽**：`Capabilities.ItemHandler.BLOCK` + `Capabilities.FluidHandler.BLOCK` 都返回真实例，插入与抽取都可用 | `registerCapabilities` / `getInventory` / `getFluidHandler` |
| ⑥ | 重新平衡（消耗量不变）：煤/木炭 **800**、煤炭块 **8,000**、原木 **750**、木板 **400**、岩浆 **1,000**、柴油/汽油 **10,000**（FE/t） | `data/rs_create_compat/combustion_fuel/builtin.json` |
| ⑦ | 界面保留并与降解室发电机同一条 **RS 能量条**（`RsccEnergyBar`，高 51），悬停给「存量 / 容量 FE」 | `CombustionGeneratorScreen#init/renderBg` |

## 1. 16 格 / 界面 176×182

`CombustionGeneratorSpec`：

```
INPUT_COLS = 4        INPUT_ROWS = 4        INPUT_COUNT = 16
PANEL_WIDTH = 176     PANEL_HEIGHT = 182
INPUT   = (8, 18)     4 × 4
TANK    = (96, 18)    16 × 51
ENERGY  = (120, 18)   16 × 51（RsccEnergyBar）
FLAME   = (146, 18)   14 × 14
PLAYER_INV_Y = 100    HOTBAR_Y = 158
```

* Menu：`TOTAL_SLOT_COUNT = 16 + 27 + 9 = 52`，构造器按 `INPUT_COUNT` 循环；
* PNG 重新生成：

  ```bat
  python tools/make_gui_bg.py --bg pic/bg.png --slot pic/slot.png ^
      --out src/main/resources/assets/rs_create_compat/textures/gui/combustion_generator.png ^
      --width 176 --height 182 ^
      --slots-menu "8,18,4,4" "8,100,9,3" "8,158,9,1"
  ```

* `tools/gui_slot_registry.py` 同步登记为 52 格；`selfcheck_gui_slot_alignment.py` 逐帧对位通过；
* **旧存档兼容**：`Inventory` NBT 由 9 格读进 16 格（`ItemStackHandler` 按目标尺寸反序列化，
  原 9 格原样落在前 9 格，其余为空），不需要数据迁移。

## 2. 100 桶罐

`combustionGeneratorTankCapacity` 默认 `100000`（下限 1000）。读档仍会把「超过当前配置容量」的
旧档流体夹回罐容量（`tank.getFluidAmount() > tank.getCapacity()` 防御保留）。

**老配置自动迁移**：NeoForge 的 `ModConfigSpec` 只在键缺失时写默认值，所以「在 1.2.2 里启动过」
的实例文件里已经落盘 `combustionGeneratorTankCapacity = 16000`，只改默认值对它们无效。
因此新增一次性迁移 `Config.migrateLegacyCombustionTankCapacity()`（在 commonSetup 调用）：
只有值**恰好等于历史默认值 16000** 时才写回 100000（这是「玩家没改过」的可判定证据）；
玩家自己调过的容量（例如 32000）原样保留。与范围充电器缓存的迁移口径逐字一致；
迁移异常只打一条 WARN，绝不让游戏起不来。

## 3. 高热量优先（固液统一）

`consumeFuel(room)`：

1. 候选 = 16 格里所有「非空且燃料表认得」的物品 + 罐里「燃料表认得」的流体；
2. 排序键 = `profile.energyPerTick()`（= `energy × per_tick`，每 tick 发电量），**越大越先烧**；
   固体与流体放在一起比较；
3. 同值按环形游标 `scanCursor` 轮转（同一种燃料多格时不会永远只吃第一格）；
   同热值时固体优先于流体；
4. 只考虑「这一 tick 至少能烧 1 份」的候选：缓存空间只够低热燃料时，宁可先烧低热的也不空转；
   一份都装不下 ⇒ `bufferFull = true`（暂停，绝不把电丢掉）。

> 举例：槽里有煤（800 FE/t）和木板（400 FE/t），罐里有柴油（10,000 FE/t）——
> 先烧柴油；柴油烧完烧煤；煤烧完才烧木板。

## 4. 「什么都放得进去」+ 完整 I/O 暴露

* 方块实体的 `ItemStackHandler` **不再覆写 `isItemValid`**：任何物品都能放进 16 格、也能被
  漏斗 / 管道灌进来；`getSlotLimit` 仍是 64；
* Menu 的槽改成普通 `SlotItemHandler`（不再有 `FuelSlot`），Shift 点击也不再按燃料白名单拒绝；
* 能力注册：

  | 能力 | 返回 | 插入 | 抽取 |
  |---|---|---|---|
  | `Capabilities.ItemHandler.BLOCK` | 真实的 16 格 `ItemStackHandler` | ✅（任何物品） | ✅ |
  | `Capabilities.FluidHandler.BLOCK` | 真实的 `FluidTank` | ✅（燃料表认得的流体） | ✅ |
  | `Capabilities.EnergyStorage.BLOCK` | 只输出缓存 | ❌（`canReceive=false`） | ✅ |

* 流体罐仍是**单流体罐**且只收燃料表里的流体：水 / 牛奶等非燃料被拒绝，避免把真正的燃料堵在罐外；
  罐里的燃料可以随时被管道抽走（例如换燃料种类前抽空）；
* 手持桶右键仍可直接倒燃料 / 装燃料（`FluidUtil.interactWithFluidHandler`）。

## 5. 新默认数值（数据包）

`data/rs_create_compat/combustion_fuel/builtin.json`：

| 燃料 | 一份 | 每 tick 消耗 | 发电 / tick |
|---|---|---|---|
| 煤炭 / 木炭 | 1 个 | 1 个 | **800 FE/t** |
| 煤炭块 | 1 个 | 1 个 | **8,000 FE/t** |
| 所有原木 `#minecraft:logs` | 1 个 | 1 个 | **750 FE/t** |
| 所有木板 `#minecraft:planks` | 1 个 | 1 个 | **400 FE/t** |
| 岩浆 | 100 mB | 100 mB | **1,000 FE/t** |
| 柴油 | 100 mB | 100 mB | **10,000 FE/t** |
| 汽油 | 100 mB | 100 mB | **10,000 FE/t** |

> 用户只要求改发电量、**消耗量不变**：`per_tick` 仍全为 1，流体 `amount` 仍为 100 mB。
> 所有数值仍可在自己的数据包里逐条覆盖 / 删除，代码里没有写死任何燃料数值。

## 6. 能量条

* `CombustionGeneratorScreen#init` 挂 `RsccEnergyBar.create(...)`（RS 原版 `ProgressWidget` +
  1px 黑框 + `#2C2C2C` 槽底），位置 `ENERGY_X=120 / ENERGY_Y=18`、高 51；
* `renderBg` 里 `RsccEnergyBar.drawTrack(...)` 画轨道（必须在贴图之后）；
* tooltip：`缓存：X / Y FE` + 本 tick 状态（燃烧 / 缓存满 / 等空间 / 无燃料 / 已接网络），
  全部读服务端数据槽（大数值仍走 low/high 两个 16 位槽，避免原版 short 截断）；
* JEI tooltip 追加固定说明「多种燃料并存时优先消耗 FE/t 最高的那一种」。

## 7. 改动文件

| 文件 | 改动 |
|---|---|
| `support/CombustionGeneratorSpec.java` | 4×4 / 176×182 / 新坐标 |
| `block/entity/CombustionGeneratorBlockEntity.java` | 16 格、无白名单、`consumeFuel` 高热量优先、固液统一 |
| `menu/CombustionGeneratorMenu.java` | 52 槽、普通槽、Shift 点击不再拒绝、镜像同尺寸 |
| `client/screen/CombustionGeneratorScreen.java` | 注释 / 几何 / 能量条位置随 Spec |
| `Config.java` | 罐默认 100,000 mB + 旧默认值（16000）一次性迁移 |
| `RS_Create_Compat.java` | commonSetup 调用罐容量迁移 |
| `data/.../combustion_fuel/builtin.json` | 七类燃料新数值 |
| `assets/.../lang/{zh_cn,en_us}.json` | help 文案、JEI「高热量优先」键 |
| `client/CombustionGeneratorJeiCategory.java` | tooltip 增加「高热量优先」 |
| `textures/gui/combustion_generator.png` | 176×182、52 槽框 |
| `tools/gui_slot_registry.py` | 登记 52 格 / 新坐标 |
| `tools/selfcheck_round145_combustion_generator.py` | 断言随新语义更新 |
| `tools/selfcheck_round146_combustion_rebalance.py` | 本轮新增 80 条断言 + 4 条反例 |

## 8. 验证

| 项 | 结果 |
|---|---|
| 构建 | `BUILD SUCCESSFUL`；`rs_create_compat-1.2.3.jar` = **3,054,864 B**，sha256 `481f5137…a2cf`，`build_info` = `modVersion=1.2.3 sources=545 builtAt=2026-12-12T10:34:30+0800` |
| 本轮自检 | `selfcheck_round146_combustion_rebalance.py`：**84 断言（含 4 反例）/ 0 失败 / ALL_PASS** |
| 第 145 轮自检（同步新语义） | `selfcheck_round145_combustion_generator.py`：**88 断言 / 0 失败** |
| 通用 tooltip 质检 | 54 断言 / 0 失败 |
| GUI 槽位对位 | **137 断言（含 7 反例）/ 0 失败**（新 PNG 52 格全对） |
| 全量自检 | **215 脚本 / 0 失败** |
| Mixin 两遍静态校验 | 由全量自检内的 `selfcheck_round65_dedicated_server_pass.py` 覆盖（通过） |
| 专服真启动 | **PASS**：`Done (2.512s)!`，`[rscc-build] version=1.2.3 … built=2026-12-12T10:34:30+0800`，无 Mixin / dist 致命标记；`[rscc-config] 燃烧发电机流体罐从历史默认值 16000 mB（16 桶）迁移到 100000 mB（100 桶）`，**配置文件回读 = 100000** |
| 客户端真启动 | **PASS**（`CLIENT_BOOT_VERDICT=PASS`，`Sound engine started`）；客户端探针配置同样从 16000 迁移并落盘为 100000 |
| 部署 | 本地实例 + SFTP `/mods` + `/client_files/mods` 三处 sha256 `481f5137…a2cf` 全等；旧 1.2.2 就地 `.disabled`，每处恰好 1 个启用 jar |

> 环境备注：`selfcheck_round94_grid_tooltip_search.py` 需要的 RS `2.0.9-sources.jar` 曾被 Gradle
> 缓存清理删掉。本轮从 build.gradle 声明的仓库（maven.creeperhost.net）重新取回并放回 Gradle 缓存
> （sha1 `fdec378e…`），该自检恢复通过；这不是源码改动。

## 9. 边界（如实说明）

* **未实机截图**：GUI 观感、能量条 / 罐柱只有像素对位 + 编译 + 启动探针证据；
* **流体罐只收燃料表里的流体**（不是「任何流体」）：与「单流体罐」设计一致，代价是非燃料液体
  需要先抽空罐才能灌燃料；
* **消耗速度没动**：仍是「每 tick 1 份、立刻结算」，所以 1 个煤只发 800 FE（一轮一 burn），
  这是用户明确要求的「消耗量不变」；如果以后想改成「一份烧 N 刻」，需要新增 burn-time 字段；
* **高热量优先的取整**：缓存剩余空间只够低热燃料时会先烧低热的（避免空转）；
  若用户希望「宁可等缓存空出足够空间也只烧最高热」，把 `consumeFuel` 的候选过滤改回只留最优即可。
