# 第 148 轮：轻质复合装甲块（Create 航空学建材）

> 用户需求（2026-12-12 12:04，语音转写整理）：
> 「航空学里方块撞到之后会断，但很硬的方块又很重。所以要一种又轻、又不容易被撞坏的建材。
> 外观、名字、材料我都没想好——先把这一种方块以及它的合成表搞了。」
>
> 落地版本：`1.2.4`；后续在 `1.2.6` 之后按用户要求再调：质量 0.25 → **0.1**、配方 8 铁板 → 4 块 改为 4 铁板 → **64** 块。
> 相关自检：`tools/selfcheck_round148_lightweight_armor.py`（35 项）。

---

## 一、先把「撞断 / 很重」的机制查清楚

翻 `sable-neoforge-1.21.1-2.0.6.jar`（航空学的物理引擎）后确认：

| 行为 | Sable 的实现 | 结论 |
| --- | --- | --- |
| 撞击破碎 | 只有 `#sable:fragile` 方块（或自己实现 `BlockWithSubLevelCollisionCallback` 的方块）才会注册 `FragileBlockCallback`，阈值为 **4 m/s** | 不进 fragile 标签 = **撞不碎** |
| 方块质量 | 数据包注册表 `sable:physics_block_properties` 的 `sable:mass`（默认 1.0；`#sable:heavy` = 2.0、`#sable:normal` = 1.0、`#sable:light` = 0.5、`#sable:super_light` = 0.25）。同注册表的定义按 `priority` **升序**应用，后应用者直接覆盖 `sable:mass` | 先用 `#sable:super_light` 兜底 0.25，再用 `priority: 1002` 的专属定义覆盖为 **0.1** |
| 碰撞体 | 非 fragile 方块是实心碰撞体（`VoxelNeighborhoodState` 里 fragile/带回调的才会被当成 `CORNER`） | 撞上去不会碎，飞行器也不会穿过去 |

**重要反直觉点**：不要为了让方块「更硬」去实现 `BlockWithSubLevelCollisionCallback` ——
Sable 会把带回调的方块从实体碰撞里摘出去（当角点），飞行器会**穿过**装甲。正确做法就是
「普通完整方块 + 不 fragile + 高质量数值」。

## 二、新方块：`lightweight_composite_armor`（轻质复合装甲块）

| 项 | 值 |
| --- | --- |
| 注册 ID | `rs_create_compat:lightweight_composite_armor` |
| 中文名 | 轻质复合装甲块 |
| 英文名 | Lightweight Composite Armor |
| 方块类 | `block/LightweightCompositeArmorBlock extends Block`（无方块实体、无 tick） |
| 硬度 / 爆炸抗性 | **5.0 / 1200**（铁块级硬度、黑曜石级抗炸） |
| 工具 | `#minecraft:mineable/pickaxe` + `#minecraft:needs_iron_tool`，需铁镐及以上 |
| 声音 / 地图色 | `METAL` / `METAL` |
| 航空学质量 | **0.1**（`rscc_lightweight_composite_armor.json` 以 `priority: 1002` 覆盖；`#sable:super_light` 标签保留作 0.25 兜底；石头 2.0、木板 0.5、羊毛 0.25） |
| 撞击 | **不碎**（不进 `#sable:fragile`、不实现碰撞回调） |

### 外观

16×16 程序生成（`tools/gen_lightweight_composite_armor_texture.py`，可复现）：

- **钢制外框**：`#15181B` 描边 + `#AAB4BE` 左上高光 + `#434A51` 右下阴影（1px 硬边，无渐变）；
- **碳纤维斜纹芯**：`#424A53` / `#525B65` 按 45° 棋盘交替，横向 / 纵向都无缝平铺；
- **四角黄铜铆钉**：`#C79A4E` / `#EBCB7A` / `#8E6828`，呼应 Create 的黄铜语汇。

> 名字 / 外观 / 材料都是本轮先定的一版，用户看过之后可以随时改名 / 换贴图 / 换配方。

### 合成表

```json
{
  "type": "minecraft:crafting_shaped",
  "pattern": [" I ", "ISI", " I "],
  "key": {
    "I": { "item": "create:iron_sheet" },
    "S": { "item": "minecraft:slime_ball" }
  },
  "result": { "id": "rs_create_compat:lightweight_composite_armor", "count": 64 }
}
```

- 4 张 Create **铁板**（上下左右各 1 张，动力冲压机压铁锭）+ 1 个**黏液球**（中心，弹性缓冲芯材）→ **64** 块；
- 折合 1/16 张铁板 / 块（≈ 1/16 个铁锭 / 块），适合大面积铺机体外壳；
- 第 149 轮按用户要求把芯材从**蜜脾**换成**黏液球**（蜜脾不易量产）；黏液球的「弹性」
  也正好对应「撞不碎」的缓冲芯语义。
- 后续按用户要求把外围从 8 张铁板减到 4 张（只留上下左右）、产出从 4 块提高到 64 块；
  以上述数值为准。

## 三、数据包文件

| 文件 | 作用 |
| --- | --- |
| `data/sable/physics_block_properties/rscc_lightweight_composite_armor.json` | 专属物理属性：`priority: 1002`、`selector` 直指本方块、`sable:mass = 0.1`（覆盖 Sable 的 0.25） |
| `data/sable/tags/block/super_light.json` | 把方块登记进 `#sable:super_light`（0.25 兜底） |
| `data/minecraft/tags/block/needs_iron_tool.json` | 需要铁镐及以上 |
| `data/minecraft/tags/block/mineable/pickaxe.json` | 镐可挖（追加一项） |
| `data/rs_create_compat/recipe/lightweight_composite_armor.json` | 合成表 |
| `data/rs_create_compat/loot_table/blocks/lightweight_composite_armor.json` | 掉落自身（抗爆） |

> **优先级语义**（从 Sable 2.0.6 字节码核对）：`PhysicsBlockPropertiesDefinitionLoader` 把注册表里的
> 定义按 `priority` 升序排序后依次 `applyToBlocks`，`BlockStateMixin` 直接覆盖 `sable:mass`。
> Sable 自带 `super_light.json` 的 `priority` 是 1001，其它文件默认 1000；本模组的 1002 在它们之后
> 应用，所以最终质量是 **0.1**。`super_light` 标签仍保留：若覆盖文件缺失，方块仍按 0.25 走。
>
> `data/sable/tags/block/super_light.json` 用的是「同路径标签合并」：Sable 自己的
> `super_light.json` 仍生效，本模组的文件只是把新方块追加进同一个标签（`replace: false`）。
> 没装 Sable / 航空学时这个文件不会被读取，不影响其它玩法。

## 四、自检清单（`tools/selfcheck_round148_lightweight_armor.py`）

- A1–A7：注册、硬度 / 抗炸、工具要求、音色、创造标签页；
- B1–B2：`#sable:super_light` 标签内容（0.25 兜底）；
- B3–B5：专属物理属性覆盖文件（`selector`、`sable:mass = 0.1`、`priority = 1002 > 1001`）；
- C1–C3：没有实现碰撞回调、没有 fragile 标签、Java 里不写死质量；
- D1–D4：合成表类型 / 图案（`" I " / "ISI" / " I "`）/ 材料 / 产出（64）；
- E1–E11（含 E9b）：blockstate、方块 / 物品模型、战利品表、16×16 不透明贴图、生成脚本、中英 lang
  （帮助文本不写旧配方数字 / 旧质量比例）、`mineable/pickaxe`、`needs_iron_tool`；
- F1–F4：实现回调 / 写死质量 / 登记 fragile / 覆盖文件 selector、质量或优先级不对，反例都会被判负。
