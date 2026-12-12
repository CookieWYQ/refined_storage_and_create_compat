#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 145 轮自检：燃烧发电机 + 「每个界面必须手动渲染 tooltip」质检 + 降解室 JEI tooltip 修复。

用户原话（本轮）
----------------
① 「降解室发电机。他的 ToolTip 并没有被渲染。你赶紧给他补上」→ 随后澄清「是 JEI 界面」：
   用 JEI 查看发电需求（每 tick 消耗多少物品 / 多少 mB → 发多少电）。
② 「写一个质检脚本：每个界面必须手动调用一次那个渲染 tooltip」。
③ 「新增一种新的发电机……燃烧发电机：煤炭等固体 / 岩浆等流体 / 柴油 / 汽油，立刻消耗立刻发电；
   高可配置、数据驱动（可删柴油、加强岩浆）、支持标签（所有原木 / 所有木头）；默认缓存 50 MFE」。

本脚本只读源码 / 数据 / 贴图，不跑 gradle、不改文件。

断言分组
--------
A. 数据驱动：默认燃料表 JSON 有用户点名的 6 类燃料（煤 / 原木标签 / 木板标签 / 岩浆 / 柴油 / 汽油），
   字段合法；Java 侧**没有**任何燃料 id 写死（燃料只存在于数据包）。
B. 立刻消耗语义：方块实体没有 progress/进度字段（不是熔炉式），有「缓存空间不足不扣燃料」判据，
   并且 per_tick 生效。
C. JEI：分类注册 / 配方数据来自服务端镜像 / 页面写出「每 tick 消耗 + FE/t」/ tooltip 覆盖整页。
D. 数据下发：S2C 包注册 + OnDatapackSyncEvent 发送 + 客户端只读镜像。
E. 界面：背景由 make_gui_bg 生成（PNG 尺寸 + 45 格全对位由 selfcheck_gui_slot_alignment 覆盖），
   render 里手动调 renderTooltip（通用质检脚本的同一判据）。
F. 数值 / 注册：配置默认 50,000,000 FE、方块 / 物品 / 方块实体 / 菜单 / 创造页签全部注册。
G. 反例自证：把坏写法拼进源码副本，断言上面的判据确实判负。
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
DATA = os.path.join(RES, "data", "rs_create_compat")
MODID = "rs_create_compat"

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


def method_body(source: str, signature: str):
    start = source.find(signature)
    if start < 0:
        return None
    brace = source.find("{", start)
    if brace < 0:
        return None
    depth = 0
    for index in range(brace, len(source)):
        char = source[index]
        if char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return source[brace + 1:index]
    return None


# ======================================================================================
# A. 数据驱动
# ======================================================================================

fuel_path = os.path.join(DATA, "combustion_fuel", "builtin.json")
check("A0 默认燃料表存在", os.path.exists(fuel_path), fuel_path)
fuel = read_json(fuel_path)
entries = fuel.get("entries", [])
texts = json.dumps(fuel, ensure_ascii=False)
for needle, label in [
    ("minecraft:coal", "煤"),
    ("minecraft:logs", "原木标签"),
    ("minecraft:planks", "木板标签"),
    ("minecraft:lava", "岩浆"),
    ("createdieselgenerators:diesel", "柴油"),
    ("createdieselgenerators:gasoline", "汽油"),
]:
    check(f"A1 默认表含{label}", needle in texts, f"缺少 {needle}")

for index, entry in enumerate(entries):
    has_one = sum(1 for key in ("item", "tag", "fluid", "fluid_tag") if key in entry) == 1
    check(f"A2#{index} 条目只声明一种燃料", has_one, str(entry))
    check(f"A2#{index} 条目 energy 为正", isinstance(entry.get("energy"), int) and entry["energy"] > 0,
          str(entry))
    if "fluid" in entry or "fluid_tag" in entry:
        check(f"A2#{index} 流体条目有 amount", isinstance(entry.get("amount"), int)
              and entry["amount"] > 0, str(entry))

# Java 侧不得写死任何燃料 id（数据只允许出现在数据包 / 文档 / 自检里）
java_sources = []
for directory, _, files in os.walk(JAVA):
    for name in files:
        if name.endswith(".java"):
            path = os.path.join(directory, name)
            java_sources.append((path, read(path)))
def strip_comments(source: str) -> str:
    """去掉 // 行注释与 /* ... */ 块注释：javadoc 里的示例 id 不算「代码写死」。"""
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.DOTALL)
    source = re.sub(r"//[^\n]*", "", source)
    return source


hardcoded = []
for path, source in java_sources:
    source = strip_comments(source)
    # 只看本轮新增 / 修改的燃烧发电机相关类：其它机器（降解表 / 归流仓）本来就会引用原木 / 木板 id，
    # 那些与燃烧燃料无关，不能误判。
    if "combustion" not in source.lower():
        continue
    for needle in ("minecraft:coal", "minecraft:logs", "minecraft:planks",
                   "createdieselgenerators:diesel", "createdieselgenerators:gasoline"):
        if needle in source:
            hardcoded.append((os.path.basename(path), needle))
check("A3 Java 侧没有写死燃料 id", not hardcoded, str(hardcoded[:5]))

# ======================================================================================
# B. 立刻消耗语义
# ======================================================================================

be_path = os.path.join(JAVA, "block", "entity", "CombustionGeneratorBlockEntity.java")
be = read(be_path)
check("B1 方块实体存在", os.path.exists(be_path), be_path)
# 第 146 轮：固体 / 流体统一走 consumeFuel（先按 FE/t 选最热的一份），份数限流拆成
# itemOperations / fluidOperations 两个纯函数。
consume = method_body(be, "private boolean consumeFuel(")
item_ops = method_body(be, "private static int itemOperations(")
fluid_ops = method_body(be, "private static int fluidOperations(")
check("B2 有 consumeFuel（固液统一选择）", consume is not None, "缺失")
check("B3 有 itemOperations / fluidOperations 份数限流", item_ops is not None
      and fluid_ops is not None, "缺失")
if consume:
    check("B4 按缓存空间限流（room）", "room" in consume and "operations" in consume,
          "缺少 room 限流")
    check("B5 优先级键 = energyPerTick（第 146 轮：先烧 FE/t 最高的）",
          "energyPerTick()" in consume and "best.profile" in consume, "没有按发电量排序")
    check("B6 固体 / 流体一起比较（不是固体永远优先）",
          "fluidProfile" in consume and "FuelCandidate" in consume, "固液优先级没有统一")
    check("B7 消耗后立刻写缓存", "energyStorage.addInternal(" in consume, "没有立刻写缓存")
    check("B8 流体按 amount × operations 扣 mB",
          "profile.amount() * best.operations" in consume, "没有按 amount 扣 mB")
if item_ops:
    check("B9 固体份数 = per_tick / 槽内数量 / room 三重限流",
          "profile.perTick()" in item_ops and "available" in item_ops and "room /" in item_ops,
          "三重限流缺失")
if fluid_ops:
    check("B10 流体份数 = per_tick / 罐内份数 / room 三重限流",
          "profile.perTick()" in fluid_ops and "amountAvailable" in fluid_ops
          and "room /" in fluid_ops, "三重限流缺失")
check("B11 没有熔炉式进度字段", "progress" not in be.lower(), "出现了 progress：应立刻消耗，不应有进度条")
for anchor in ("burnedThisTick = false;", "consumeFuel(room)"):
    check(f"B12 serverTick 含 {anchor}", anchor in be, "缺失")

# ======================================================================================
# C. JEI
# ======================================================================================

category_path = os.path.join(JAVA, "client", "CombustionGeneratorJeiCategory.java")
category = read(category_path)
check("C1 JEI 分类存在", os.path.exists(category_path), category_path)
check("C2 分类注册配方类型", "extends AbstractRecipeCategory<CombustionJeiRecipe>" in category, "缺失")
tooltip = method_body(category, "public void getTooltip(final ITooltipBuilder")
check("C3 分类覆写 getTooltip", tooltip is not None, "缺失")
if tooltip:
    check("C4 tooltip 覆盖整页（WIDTH/HEIGHT 判据）",
          "mouseX >= WIDTH" in tooltip and "mouseY >= HEIGHT" in tooltip, "仍只判箭头矩形")
    check("C5 tooltip 有内容", "tooltip.add(" in tooltip, "空实现")
for key in ("KEY_PER_TICK_ITEM", "KEY_PER_TICK_FLUID", "KEY_ENERGY", "KEY_SINGLE_ITEM", "KEY_SINGLE_FLUID"):
    check(f"C6 有语言键 {key}", key in category, "缺失")
check("C7 每 tick 消耗用 fuelPerTick", "fuelPerTick()" in category, "缺失")
check("C8 发电用 energyPerTick", "energyPerTick()" in category, "缺失")

recipe_path = os.path.join(JAVA, "client", "CombustionJeiRecipe.java")
recipe = read(recipe_path)
check("C9 配方数据读服务端镜像", "CombustionDisplayCache.entries()" in recipe, "没有读镜像")
check("C10 配方 data-driven（逐条来自条目）", "CombustionDisplayEntry" in recipe, "缺失")

jei_plugin = read(os.path.join(JAVA, "client", "CombustionGeneratorJeiPlugin.java"))
for hook in ("registerCategories", "registerRecipes", "registerRecipeCatalysts", "registerGuiHandlers"):
    check(f"C11 插件实现 {hook}", hook in jei_plugin, "缺失")

# ======================================================================================
# D. 数据下发
# ======================================================================================

packet = read(os.path.join(JAVA, "network", "SyncCombustionDisplayPacket.java"))
check("D1 S2C 包存在", "record SyncCombustionDisplayPacket" in packet, "缺失")
sync = read(os.path.join(JAVA, "network", "CombustionDisplaySync.java"))
check("D2 OnDatapackSyncEvent 发送", "OnDatapackSyncEvent" in sync and "sendToPlayer" in sync, "缺失")
cache = read(os.path.join(JAVA, "support", "CombustionDisplayCache.java"))
check("D3 客户端只读镜像", "class CombustionDisplayCache" in cache, "缺失")
root = read(os.path.join(JAVA, "RS_Create_Compat.java"))
check("D4 主类注册 S2C 包", "SyncCombustionDisplayPacket.STREAM_CODEC" in root, "缺失")
check("D5 主类注册方块 / 物品 / 方块实体 / 菜单",
      all(name in root for name in ("COMBUSTION_GENERATOR_BLOCK", "COMBUSTION_GENERATOR_ITEM",
                                    "COMBUSTION_GENERATOR_BLOCK_ENTITY", "COMBUSTION_GENERATOR_MENU")),
      "注册不完整")
client_init = read(os.path.join(JAVA, "client", "ClientInit.java"))
check("D6 客户端注册界面", "COMBUSTION_GENERATOR_MENU.get()" in client_init, "缺失")

# ======================================================================================
# E. 界面
# ======================================================================================

screen_path = os.path.join(JAVA, "client", "screen", "CombustionGeneratorScreen.java")
screen = read(screen_path)
render = method_body(screen, "public void render(final GuiGraphics guiGraphics")
check("E1 render 里手动 renderTooltip",
      render is not None and "renderTooltip(guiGraphics, mouseX, mouseY)" in render,
      "槽位物品 tooltip 永远不会出现")
check("E2 背景一次 9 参 blit", "guiGraphics.blit(TEXTURE, leftPos, topPos, 0, 0," in screen
      and "CombustionGeneratorSpec.PANEL_WIDTH, CombustionGeneratorSpec.PANEL_HEIGHT," in screen,
      "背景不是一次整图 blit")
check("E3 没有 fill 画面板", "McGui.panel(" not in screen and "slotFrame(" not in screen, "又回到代码自绘面板")
check("E4 罐 / 火焰有 tooltip", "drawTankTooltip(" in screen and "drawFlameTooltip(" in screen, "缺失")
png = os.path.join(ASSETS, "textures", "gui", "combustion_generator.png")
check("E5 GUI 背景 PNG 存在", os.path.exists(png), png)
try:
    from PIL import Image
    with Image.open(png) as image:
        check("E5b GUI 背景尺寸 = 176×182（第 146 轮 16 格布局）",
              image.size == (176, 182), str(image.size))
except Exception as error:  # pragma: no cover
    check("E5b GUI 背景尺寸 = 176×182（第 146 轮 16 格布局）", False, str(error))
blockstate = read_json(os.path.join(ASSETS, "blockstates", "combustion_generator.json"))
check("E6 方块状态有 active/idle 两变体",
      "active=false" in blockstate.get("variants", {}) and "active=true" in blockstate.get("variants", {}),
      "缺变体")

# ======================================================================================
# F. 数值 / 注册
# ======================================================================================

config = read(os.path.join(JAVA, "Config.java"))
check("F1 默认缓存 50,000,000 FE",
      "combustionGeneratorCapacity\", 50000000" in config, "默认值不是 50 MFE")
check("F2 罐容量 / 推送可配置",
      "combustionGeneratorTankCapacity" in config and "combustionGeneratorPushPerTick" in config, "缺失")
check("F2b 罐默认 100,000 mB = 100 桶（第 146 轮）",
      "combustionGeneratorTankCapacity\", 100000" in config, "默认值不是 100 桶")
spec = read(os.path.join(JAVA, "support", "CombustionGeneratorSpec.java"))
for constant in ("PANEL_WIDTH = 176", "PANEL_HEIGHT = 182", "INPUT_COLS = 4", "INPUT_ROWS = 4",
                 "INPUT_X = 8", "INPUT_Y = 18",
                 # 第 147 轮：顶部四组一字排开（燃料格 → 罐 → 火焰 → 能量条）
                 "TANK_X = 94", "TANK_Y = 18", "TANK_HEIGHT = 70",
                 "FLAME_X = 124", "FLAME_Y = 46",
                 "ENERGY_X = 152", "ENERGY_Y = 18", "ENERGY_HEIGHT = 70",
                 "PLAYER_INV_Y = 100", "HOTBAR_Y = 158"):
    check(f"F3 Spec 常量 {constant}", constant in spec, "缺失")
menu = read(os.path.join(JAVA, "menu", "CombustionGeneratorMenu.java"))
check("F4 菜单 52 槽 = 16 + 36",
      "TOTAL_SLOT_COUNT = PLAYER_SLOT_END" in menu and "INVENTORY_SIZE" in spec, "槽数推导缺失")

# ======================================================================================
# G. 反例自证
# ======================================================================================


def detect_hardcoded(source: str) -> bool:
    return "createdieselgenerators:diesel" in source and "CombustionFuelTable" not in source


check("G1 反例：Java 写死柴油必须判负", detect_hardcoded('String x = "createdieselgenerators:diesel";'),
      "反例没有被识别")


def detect_progress(source: str) -> bool:
    return "progress" in source.lower()


check("G2 反例：出现 progress 必须判负", detect_progress("int progress = 0;"),
      "反例没有被识别")


def detect_narrow_tooltip(source: str) -> bool:
    body = method_body(source, "public void getTooltip(final ITooltipBuilder")
    return body is not None and "mouseX >= WIDTH" not in body


narrow = (
    "public void getTooltip(final ITooltipBuilder tooltip, final CombustionJeiRecipe recipe,\n"
    "                       final IRecipeSlotsView view, final double mouseX, final double mouseY) {\n"
    "    if (mouseX < ARROW_X || mouseX >= ARROW_X + 24) { return; }\n"
    "    tooltip.add(Component.literal(\"x\"));\n"
    "}\n"
)
check("G3 反例：只判箭头矩形必须判负", detect_narrow_tooltip(narrow), "反例没有被识别")

# ======================================================================================
# 汇总
# ======================================================================================

passed = sum(1 for _, ok, _ in checks if ok)
for name, ok, detail in checks:
    if not ok:
        print(f"[FAIL] {name}: {detail}")
print(f"checks={len(checks)} passed={passed} failed={len(failures)}")
if failures:
    print("FAILED")
    sys.exit(1)
print("ALL_PASS")
sys.exit(0)
