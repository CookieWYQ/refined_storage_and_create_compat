# 机械动力 & 精致存储：兼容与改善 `1.2.5`

> **一句话：`1.2.5` 把「轻质复合装甲块」的合成芯材从**蜜脾**换成**黏液球**（蜜脾不好量产），
> 配方改为 `III / ISI / III`；方块属性、贴图与其它材料一字未动，老存档直接可用。**

| 项目 | 版本 |
| --- | --- |
| Minecraft | `1.21.1` |
| NeoForge | `21.1.248`（版本范围 `[21,)`） |
| 机械动力 Create | `6.0.10-280`（版本范围 `[6.0,)`） |
| 精致存储 Refined Storage 2 | `2.0.9`（版本范围 `[2.0.0,3.0.0)`） |
| 本模组 | `1.2.5` |
| 模组 ID | `rs_create_compat` |

---

## 变更

### 轻质复合装甲块配方（第 149 轮）

* **芯材由蜜脾改为黏液球**：`III / ISI / III`，`I` = `create:iron_sheet`（8 张铁板）、
  `S` = `minecraft:slime_ball`（1 个黏液球），产出仍是 **4** 块。
* 原因：蜜脾不易量产；黏液球的「弹性」也正好对应「撞不碎」的缓冲芯语义。
* 同步更新：中英 lang 帮助文本（`... Craft: 8 Iron Sheets + 1 Slimeball -> 4.`）、
  成就说明文案、第 148 轮自检断言（`D3`）。
* 方块本体、Sable 质量标签、贴图、掉落表、镐挖掘标签等**均未改动**。

---

## 自检

| 自检 | 结果 |
| --- | --- |
| `selfcheck_round148_lightweight_armor.py` | 30 项断言（含 3 个反例）全部通过 |
| 全量自检（`tools/_run_all_selfchecks.py`） | **217 个脚本 / 0 失败** |
| 专服真启动（`tools/verify_dedicated_server.ps1`） | **PASS**：`Done (8.650s)!`，日志 `[rscc-build] version=1.2.5 revision=8c2dad0+dirty` |
| 客户端真启动（`tools/verify_client_boot.ps1`） | **PASS**：`Sound engine started` + `rs_create_compat ... versions {1.2.5}` |

构建产物：`rs_create_compat-1.2.5.jar` = **3,061,250 B**，
sha256 `2a8c87a9c722468d28215cb6ceb6157e878bf7f98d0bd23362e683a8dfddf4f4`；
本地实例 + SFTP `/mods` + `/client_files/mods` 三处回读 sha256 全等，旧版统一改名 `.disabled`。

落地记录：

* `docs/ROUND148_LIGHTWEIGHT_ARMOR.md`（合成表已同步为黏液球，并注明第 149 轮修订）
