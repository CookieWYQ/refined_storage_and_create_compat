#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 148 轮自检：新增「轻质复合装甲块」+ 合成表（Create 航空学建材；后续轮次改质量为 0.1、配方 4 铁板 → 64 块）。

用户原话（2026-12-12 12:04）
----------------------------
「再加一种材料……其实是一种方块。它的名字、外观我都没想好，但功能是：航空学里方块撞到会断，
而很硬的方块又很重；所以要一种又轻、又不容易撞坏的建材。先把这一种方块以及它的合成表搞了。」

设计落点
--------
A. 方块本体：普通完整方块，硬度 5.0 / 爆炸抗性 1200 / 需铁镐（`needs_iron_tool`）。
B. 「轻」：`data/sable/physics_block_properties/rscc_lightweight_composite_armor.json` 以
   `priority: 1002`（高于 Sable 自带 `super_light.json` 的 1001；Sable 按 priority 升序应用、
   后应用者直接覆盖 `sable:mass`）把本方块质量定为 **0.1**（石头 2.0、木板 0.5）。
   同时保留 `data/sable/tags/block/super_light.json` 的登记作为兜底（Sable 的 0.25）。
C. 「撞不碎」：**不**实现 `BlockWithSubLevelCollisionCallback`、**不**进 `#sable:fragile`。
   Sable 只给 fragile 方块挂 `FragileBlockCallback`（撞击 4 m/s 以上才碎）；本方块是实体碰撞体，
   撞上去不会碎、飞行器也不会穿过去。
D. 合成表：3×3「上下左右 4 张铁板包 1 个黏液球」→ **64** 块（`" I " / "ISI" / " I "`；
   铁板 = Create 动力冲压机压制铁锭，黏液球 = 弹性缓冲芯材；第 149 轮由蜜脾改为黏液球；
   后续按用户要求由 8 铁板 → 4 块改为 4 铁板 → 64 块）。
E. 资源完整性：blockstate / 方块模型 / 物品模型 / 战利品表 / 贴图 / 双语 lang（帮助文本不写配方数字）。
F. 反例自证：把方块做成 fragile / 带碰撞回调 / Java 里写死质量 / 覆盖文件 selector、质量或优先级不对，
   都必须判负。
"""

from __future__ import annotations

import json
import os
import re
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:  # pragma: no cover
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, "src", "main", "java", "cretae", "cookiewyq", "rs_create_compat")
RES = os.path.join(ROOT, "src", "main", "resources")
ASSETS = os.path.join(RES, "assets", "rs_create_compat")
DATA = os.path.join(RES, "data")
MODID = "rs_create_compat"
BLOCK_ID = "lightweight_composite_armor"
BLOCK_CLASS = os.path.join(JAVA, "block", "LightweightCompositeArmorBlock.java")
MAIN = os.path.join(JAVA, "RS_Create_Compat.java")

checks = []
failures = []


def check(name: str, ok: bool, detail: str = "") -> None:
    checks.append((name, ok, detail))
    if not ok:
        failures.append((name, detail))


def read(path: str) -> str:
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def read_json(path: str):
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def code_only(source: str) -> str:
    """去掉注释再做「不许出现某写法」的负向判定（javadoc 会解释“不要这样做”）。"""
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    return re.sub(r"//[^\n]*", "", source)


def sable_override_schema_ok(data) -> bool:
    """专属物理属性覆盖文件：selector = 本方块、properties.sable:mass = 0.1（schema 同 Sable 自带文件）。"""
    mass = data.get("properties", {}).get("sable:mass")
    return (
        data.get("selector") == "%s:%s" % (MODID, BLOCK_ID)
        and isinstance(mass, (int, float))
        and not isinstance(mass, bool)
        and abs(float(mass) - 0.1) < 1e-9
    )


def sable_priority_ok(data) -> bool:
    """priority 必须是 1002：Sable 按 priority 升序应用，1002 > super_light.json 的 1001。"""
    return data.get("priority") == 1002


main = read(MAIN)
block_java = read(BLOCK_CLASS) if os.path.exists(BLOCK_CLASS) else ""
block_code = code_only(block_java)
main_code = code_only(main)

# ======================================================================================
# A. 方块注册与硬度
# ======================================================================================
check("A1 方块类存在且继承 Block",
      "class LightweightCompositeArmorBlock extends Block" in block_java, "类不存在 / 不继承 Block")
check("A2 注册 ID = %s" % BLOCK_ID,
      'BLOCKS.register("%s"' % BLOCK_ID in main, "没注册方块")
check("A3 物品注册 = BaseBlockItem 子类（带 RS 常显帮助）",
      'ITEMS.register("%s"' % BLOCK_ID in main
      and "RsccHelpBlockItem(" in main.split('BLOCKS.register("%s"' % BLOCK_ID)[1].split("// 创造模式标签页")[0],
      "物品没注册 / 不是帮助物品")
check("A4 硬度 5.0 / 爆炸抗性 1200",
      "strength(5.0F, 1200.0F)" in main, "数值不对")
check("A5 需正确工具才掉落", "requiresCorrectToolForDrops()" in main, "没要求工具")
check("A6 金属声音 / 金属地图色",
      "SoundType.METAL" in main and "MapColor.METAL" in main, "音色/地图色不对")
check("A7 已加入本模组创造标签页",
      "output.accept(LIGHTWEIGHT_COMPOSITE_ARMOR_ITEM.get())" in main, "创造页没有")

# ======================================================================================
# B/C. 轻 + 撞不碎（Sable 数据包属性）
# ======================================================================================
sable_tag = os.path.join(DATA, "sable", "tags", "block", "super_light.json")
check("B1 已登记进 #sable:super_light（0.25 兜底）", os.path.exists(sable_tag), "标签文件缺失")
if os.path.exists(sable_tag):
    data = read_json(sable_tag)
    check("B2 super_light 标签 replace=false 且包含本方块",
          data.get("replace") is False and data.get("values") == ["%s:%s" % (MODID, BLOCK_ID)],
          "内容不对：%r" % (data,))
sable_props = os.path.join(DATA, "sable", "physics_block_properties", "rscc_lightweight_composite_armor.json")
check("B3 专属物理属性覆盖文件存在", os.path.exists(sable_props), sable_props)
if os.path.exists(sable_props):
    override = read_json(sable_props)
    check("B4 覆盖文件 selector=本方块 且 sable:mass=0.1",
          sable_override_schema_ok(override), "内容不对：%r" % (override,))
    check("B5 优先级 1002 高于 Sable super_light.json 的 1001（后应用者覆盖质量）",
          sable_priority_ok(override), "priority 必须是 1002：%r" % (override.get("priority"),))
check("C1 方块类没有实现 BlockWithSubLevelCollisionCallback（否则飞行器会穿过去）",
      "BlockWithSubLevelCollisionCallback" not in block_code, "不得实现碰撞回调")
fragile = os.path.join(DATA, "sable", "tags", "block", "fragile.json")
check("C2 本模组没有把方块加进 #sable:fragile", not os.path.exists(fragile), "不得登记 fragile")
check("C3 物理属性完全数据驱动（Java 里不写死质量）",
      "sable:mass" not in block_code and "sable:mass" not in main_code, "Java 侧出现质量数值")

# ======================================================================================
# D. 合成表
# ======================================================================================
recipe_path = os.path.join(DATA, MODID, "recipe", BLOCK_ID + ".json")
check("D1 合成表存在", os.path.exists(recipe_path), recipe_path)
if os.path.exists(recipe_path):
    recipe = read_json(recipe_path)
    check("D2 crafting_shaped", recipe.get("type") == "minecraft:crafting_shaped", "类型不对")
    check("D3 上下左右 4 张铁板包 1 个黏液球（\" I \" / \"ISI\" / \" I \"）",
          recipe.get("pattern") == [" I ", "ISI", " I "]
          and recipe.get("key", {}).get("I", {}).get("item") == "create:iron_sheet"
          and recipe.get("key", {}).get("S", {}).get("item") == "minecraft:slime_ball",
          "图案 / 材料不对：%r" % (recipe.get("pattern"),))
    check("D4 产出 64 个本方块",
          recipe.get("result", {}).get("id") == "%s:%s" % (MODID, BLOCK_ID)
          and recipe.get("result", {}).get("count") == 64, "产出不对")

# ======================================================================================
# E. 资源完整性
# ======================================================================================
def asset(*parts: str) -> str:
    return os.path.join(ASSETS, *parts)


check("E1 blockstate 指向方块模型",
      read_json(asset("blockstates", BLOCK_ID + ".json")).get("variants", {}).get("", {}).get("model")
      == "%s:block/%s" % (MODID, BLOCK_ID), "blockstate 不对")
block_model = read_json(asset("models", "block", BLOCK_ID + ".json"))
check("E2 方块模型 cube_all + 本模组贴图",
      block_model.get("parent") == "minecraft:block/cube_all"
      and block_model.get("textures", {}).get("all") == "%s:block/%s" % (MODID, BLOCK_ID),
      "模型不对")
check("E3 物品模型父级 = 方块模型",
      read_json(asset("models", "item", BLOCK_ID + ".json")).get("parent")
      == "%s:block/%s" % (MODID, BLOCK_ID), "物品模型不对")
loot_path = os.path.join(DATA, MODID, "loot_table", "blocks", BLOCK_ID + ".json")
check("E4 战利品表掉自己 + survives_explosion",
      os.path.exists(loot_path)
      and "%s:%s" % (MODID, BLOCK_ID) in read(loot_path)
      and "survives_explosion" in read(loot_path), "战利品表不对")
texture_path = asset("textures", "block", BLOCK_ID + ".png")
check("E5 贴图存在", os.path.exists(texture_path), texture_path)
try:
    from PIL import Image
    with Image.open(texture_path) as image:
        check("E6 贴图 16×16 RGBA 且完全不透明",
              image.size == (16, 16) and image.mode == "RGBA"
              and image.getchannel("A").getextrema() == (255, 255), "尺寸 / alpha 不对：%r" % (image.size,))
except Exception as error:  # pragma: no cover
    check("E6 贴图可被 PIL 读取", False, str(error))
check("E7 贴图由可复现脚本生成",
      os.path.exists(os.path.join(ROOT, "tools", "gen_lightweight_composite_armor_texture.py")),
      "生成脚本缺失")
zh = read_json(asset("lang", "zh_cn.json"))
en = read_json(asset("lang", "en_us.json"))
key = "block.%s.%s" % (MODID, BLOCK_ID)
check("E8 中英双语方块名", key in zh and key in en, "缺名字")
check("E9 中英双语帮助文本", key + ".help" in zh and key + ".help" in en, "缺帮助文本")
zh_help = zh.get(key + ".help", "")
en_help = en.get(key + ".help", "")
check("E9b 帮助文本不写旧配方数字 / 旧质量比例，保留「配方见 JEI / See JEI」",
      "8 张铁板" not in zh_help and "8 Iron Sheets" not in en_help
      and "1/8" not in zh_help and "1/8" not in en_help
      and "1/20" in zh_help and "1/20" in en_help
      and "配方见 JEI" in zh_help and "See JEI" in en_help,
      "帮助文本残留旧配方 / 旧质量比例：%r / %r" % (zh_help, en_help))
pickaxe = os.path.join(DATA, "minecraft", "tags", "block", "mineable", "pickaxe.json")
check("E10 可被镐挖掘", "%s:%s" % (MODID, BLOCK_ID) in read(pickaxe), "不在 mineable/pickaxe")
needs_iron = os.path.join(DATA, "minecraft", "tags", "block", "needs_iron_tool.json")
check("E11 需要铁镐及以上", os.path.exists(needs_iron)
      and "%s:%s" % (MODID, BLOCK_ID) in read(needs_iron), "不在 needs_iron_tool")

# ======================================================================================
# F. 反例自证
# ======================================================================================
def implements_callback(source: str) -> bool:
    return "implements BlockWithSubLevelCollisionCallback" in source


check("F1 反例：实现碰撞回调必须判负",
      implements_callback("class X extends Block implements BlockWithSubLevelCollisionCallback {}"),
      "反例没有被识别")


def java_hardcodes_mass(source: str) -> bool:
    return "sable:mass" in source


check("F2 反例：Java 里写死 sable:mass 必须判负",
      java_hardcodes_mass('String p = "sable:mass";'), "反例没有被识别")


def tags_fragile(source: str) -> bool:
    return "#sable:fragile" in source or '"sable:fragile"' in source


check("F3 反例：把方块登记成 fragile 必须判负",
      tags_fragile('"values": ["rs_create_compat:lightweight_composite_armor"], "tag": "#sable:fragile"'),
      "反例没有被识别")


check("F4 反例：覆盖文件 selector / 质量 / 优先级不对都必须判负",
      not sable_override_schema_ok({"priority": 1002, "selector": "minecraft:stone",
                                    "properties": {"sable:mass": 0.1}})
      and not sable_override_schema_ok({"priority": 1002, "selector": "%s:%s" % (MODID, BLOCK_ID),
                                        "properties": {"sable:mass": 0.25}})
      and not sable_priority_ok({"priority": 1001, "selector": "%s:%s" % (MODID, BLOCK_ID),
                                 "properties": {"sable:mass": 0.1}}),
      "反例没有被识别")

# ======================================================================================
# 汇总
# ======================================================================================
print("=" * 78)
print("第 148 轮自检：轻质复合装甲块 + 合成表（航空学建材；质量为 0.1、配方 4 铁板 → 64 块）")
print("=" * 78)
for name, ok, detail in checks:
    print(("  OK   " if ok else "  FAIL ") + name + (("  —— " + detail) if detail and not ok else ""))
print("-" * 78)
if failures:
    print("失败 %d / %d：" % (len(failures), len(checks)))
    for name, detail in failures:
        print("  - %s  %s" % (name, detail))
    raise SystemExit(1)
print("全部通过：%d 项断言" % len(checks))
