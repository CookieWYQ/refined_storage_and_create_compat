#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 146 轮自检：燃烧发电机「16 格 / 100 桶 / 高热量优先 / 完整 I/O 暴露 / 重新平衡 / 能量条」。

用户原话（2026-12-12 09:38，语音转写整理）
------------------------------------------------
① 「固体材料槽里面默认也是什么都放进去的，但是只会消耗可以使用的」；
② 「默认消耗优先消耗热高的（产生能量多的）」；
③ 「改成和降解室发电机一样是 16 个」；
④ 「流体燃料改成 100 桶」；
⑤ 「inventory 是暴露的：可以从里面提取流体 / 提取物品，也可以从外面输入物品 / 输入流体」；
⑥ 「发电量全部砍太多，先把煤炭改成 800、煤炭块 8000、原木 750、木板 400、岩浆 1000、
   柴油 10000、汽油 10000；消耗量不变」；
⑦ 「新发电机界面也要像之前那个界面一样有显示电量的能量条」。

断言分组
--------
A. 16 格布局：Spec 4×4、Menu 52 槽、PNG 176×182、登记表 52 格。
B. 100 桶罐：配置默认 100000 mB。
C. 高热量优先：consumeFuel 按 energyPerTick() 比较（固液统一），同值环形轮转。
D. 完整 I/O：物品库存不设 isItemValid、能力注册 ItemHandler + FluidHandler、可插可抽。
E. 重新平衡：builtin.json 七类燃料数值逐条精确，per_tick / amount 未变。
F. 能量条：Screen 挂 RsccEnergyBar + drawTrack + tooltip。
G. 反例自证：旧 9 格 / 旧优先顺序 / 燃料白名单 / 旧数值 必须判负。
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
TOOLS = os.path.join(ROOT, "tools")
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


BE_PATH = os.path.join(JAVA, "block", "entity", "CombustionGeneratorBlockEntity.java")
MENU_PATH = os.path.join(JAVA, "menu", "CombustionGeneratorMenu.java")
SPEC_PATH = os.path.join(JAVA, "support", "CombustionGeneratorSpec.java")
SCREEN_PATH = os.path.join(JAVA, "client", "screen", "CombustionGeneratorScreen.java")

be = read(BE_PATH)
menu = read(MENU_PATH)
spec = read(SPEC_PATH)
screen = read(SCREEN_PATH)

# ======================================================================================
# A. 16 格布局（与降解室发电机同口径）
# ======================================================================================

for fragment in ("INPUT_COLS = 4;", "INPUT_ROWS = 4;",
                 "INPUT_COUNT = INPUT_COLS * INPUT_ROWS;",
                 "INVENTORY_SIZE = INPUT_COUNT;",
                 "PANEL_HEIGHT = 182;", "PANEL_WIDTH = 176;"):
    check("A1 Spec 含 " + fragment, fragment in spec, "缺失")
check("A2 16 格 = 4 × 4", "INPUT_COLS = 4;" in spec and "INPUT_ROWS = 4;" in spec, "不是 4×4")
check("A3 Menu 机器槽数 = Spec.INVENTORY_SIZE（16）",
      "MACHINE_SLOT_COUNT = CombustionGeneratorSpec.INVENTORY_SIZE;" in menu, "槽数没跟 Spec")
check("A4 Menu 总槽数仍由 PLAYER_SLOT_END 推导（52 = 16 + 36）",
      "TOTAL_SLOT_COUNT = PLAYER_SLOT_END;" in menu, "槽数推导缺失")
check("A5 构造器按 INPUT_COUNT 循环 addSlot",
      "for (int index = 0; index < CombustionGeneratorSpec.INPUT_COUNT; index++)" in menu, "缺失")
check("A6 客户端镜像也是 INVENTORY_SIZE 格",
      "super(CombustionGeneratorSpec.INVENTORY_SIZE);" in menu, "镜像尺寸不对")
png = os.path.join(ASSETS, "textures", "gui", "combustion_generator.png")
try:
    from PIL import Image
    with Image.open(png) as image:
        check("A7 GUI 背景 PNG = 176×182", image.size == (176, 182), str(image.size))
except Exception as error:  # pragma: no cover
    check("A7 GUI 背景 PNG = 176×182", False, str(error))

sys.path.insert(0, TOOLS)
try:
    import gui_slot_registry as registry

    entry = next((item for item in registry.PAINTED
                  if item.get("png") == "combustion_generator.png"), None)
    check("A8 槽位登记表有 combustion_generator.png", entry is not None, "未登记")
    if entry is not None:
        total = sum(g["cols"] * g["rows"] for g in entry.get("groups", ()))
        groups = {g["name"]: (g["x"], g["y"], g["cols"], g["rows"]) for g in entry.get("groups", ())}
        check("A9 登记表槽位账 = 16 + 27 + 9 = 52",
              total == 52 and entry.get("menu_slots") == 52, "total=%d" % total)
        check("A10 登记表燃料格 = 4×4 @ (8,18)",
              groups.get("固体燃料 4×4") == (8, 18, 4, 4), str(groups.get("固体燃料 4×4")))
        check("A11 登记表玩家背包 / 快捷栏 y = 100 / 158",
              groups.get("玩家背包", (0, 0))[1] == 100 and groups.get("快捷栏", (0, 0))[1] == 158,
              str(groups))
except Exception as error:  # pragma: no cover
    check("A8 槽位登记表有 combustion_generator.png", False, "导入失败：%s" % error)

# ======================================================================================
# B. 100 桶流体罐
# ======================================================================================

config = read(os.path.join(JAVA, "Config.java"))
check("B1 罐容量默认 100000 mB（100 桶）",
      'combustionGeneratorTankCapacity", 100000' in config, "默认值不是 100000")
check("B2 配置注释明写「100 桶」", "100 桶" in config, "注释没更新")
check("B3 罐容量来自配置（不写死）",
      "new FluidTank(Math.max(1, Config.combustionGeneratorTankCapacity)," in be, "没读配置")
check("B4 旧档超容量会被夹回（防御仍在）",
      "tank.getFluidAmount() > tank.getCapacity()" in be, "缺读档夹取")
# 第 146 轮：只改默认值对「1.2.2 里已经启动过、配置文件落盘 16000」的实例无效，
# 因此必须有一次性的「历史默认值 → 新默认值」迁移（与范围充电器缓存迁移同一套口径）。
check("B5 Config 有旧默认值常量 16000 / 新默认值 100000",
      "COMBUSTION_TANK_CAPACITY_DEFAULT = 100000;" in config
      and "COMBUSTION_TANK_LEGACY_DEFAULT = 16000;" in config, "缺常量")
check("B6 Config 有一次性迁移方法（只迁移恰好等于旧默认值的实例）",
      "migrateLegacyCombustionTankCapacity()" in config
      and "current != COMBUSTION_TANK_LEGACY_DEFAULT" in config
      and "COMBUSTION_GENERATOR_TANK.set(COMBUSTION_TANK_CAPACITY_DEFAULT);" in config,
      "迁移逻辑缺失")
check("B6b 迁移后必须 save() 落盘（NeoForge 的 set 不写文件）",
      "COMBUSTION_GENERATOR_TANK.save();" in config, "只改内存不落盘")
root_java = read(os.path.join(JAVA, "RS_Create_Compat.java"))
check("B7 commonSetup 真的调用迁移（否则默认值改动对老实例无效）",
      "Config.migrateLegacyCombustionTankCapacity();" in root_java, "没有调用点")
check("B8 迁移失败不影响启动（异常吞掉只告警）",
      "燃烧发电机流体罐容量迁移失败（保持原值）" in config, "没有兜底日志")

# ======================================================================================
# C. 高热量优先（固液统一按 FE/t 比较）
# ======================================================================================

consume = method_body(be, "private boolean consumeFuel(")
check("C1 有 consumeFuel", consume is not None, "缺失")
if consume:
    check("C2 固体候选：16 格全扫（从 scanCursor 起）",
          "CombustionGeneratorSpec.INPUT_COUNT; offset++" in consume
          and "(scanCursor + offset) % CombustionGeneratorSpec.INPUT_COUNT" in consume,
          "没有全扫")
    check("C3 排序键 = energyPerTick()（不是第一格 / 不是固体固定优先）",
          consume.count("energyPerTick()") >= 2 and "> best.profile.energyPerTick()" in consume,
          "没有按 FE/t 比较")
    check("C4 流体也参与比较（只有更热才替换）",
          "fluidProfile.energyPerTick() > best.profile.energyPerTick()" in consume, "流体没参与排序")
    check("C5 选中后立刻写电（addInternal）", "energyStorage.addInternal(" in consume, "缺失")
    check("C6 同值轮转：烧完把游标挪到下一格",
          "scanCursor = (best.slot + 1) % CombustionGeneratorSpec.INPUT_COUNT;" in consume, "游标没更新")
    check("C7 一份都装不下时明确判「缓存满」", "bufferFull = hasFuel();" in consume, "缺少暂停语义")
check("C8 旧的「固体先烧、流体兜底」写法已不存在",
      "consumeItemFuel(room)" not in be and "consumeFluidFuel(room)" not in be, "旧路径还在")

# ======================================================================================
# D. 完整 I/O 暴露（任何方向 / 插入 + 抽取）
# ======================================================================================

check("D1 物品库存没有 isItemValid 白名单（什么都放得进去）",
      "public boolean isItemValid(" not in be, "仍有燃料白名单")
check("D2 物品槽上限仍是 64", "CombustionGeneratorSpec.INPUT_LIMIT;" in be, "槽上限丢了")
register = method_body(be, "public static void registerCapabilities(")
check("D3 有 registerCapabilities", register is not None, "缺失")
if register:
    check("D4 注册 ItemHandler.BLOCK 能力", "Capabilities.ItemHandler.BLOCK" in register, "缺失")
    check("D5 注册 FluidHandler.BLOCK 能力", "Capabilities.FluidHandler.BLOCK" in register, "缺失")
    check("D6 物品能力返回真库存（可插可抽）",
          "blockEntity.getInventory()" in register, "返回的不是真库存")
    check("D7 流体能力返回真罐（可插可抽）",
          "blockEntity.getFluidHandler()" in register, "返回的不是真罐")
check("D8 罐只拒非燃料流体（单流体罐不被水堵住）",
      "stack -> CombustionFuelTable.isFuelFluid(stack)" in be, "流体白名单没了")
fluid_handler = method_body(be, "public IFluidHandler getFluidHandler()")
check("D9 访问器 getFluidHandler 与内部罐同一实例",
      fluid_handler is not None and "return tank;" in fluid_handler, "不是同一实例")
check("D10 Menu 服务端包的是真库存",
      "machineHandler = generator.getInventory();" in menu, "不是真库存")
check("D11 Menu 槽位用 SlotItemHandler（不额外限制物品类型）",
      "new SlotItemHandler(machineHandler, index," in menu
      and "class FuelSlot" not in menu, "仍在用燃料专用槽")
check("D12 Shift 点击不再按燃料白名单拒绝（任何物品都能进机器）",
      "CombustionFuelTable.isFuelItem(slotStack)" not in menu, "shift 点击仍只让燃料进")
check("D13 旧「不是燃料」提示代码已删除", "displayClientMessage(" not in menu, "旧拒绝提示还在")

# ======================================================================================
# E. 重新平衡（用户逐条点名的数值）
# ======================================================================================

fuel = read_json(os.path.join(DATA, "combustion_fuel", "builtin.json"))
entries = fuel.get("entries", [])
by_id = {}
for item in entries:
    key = item.get("item") or item.get("fluid") or item.get("tag")
    if key:
        by_id[key] = item

expected = {
    "minecraft:coal": (800, 1, None),
    "minecraft:charcoal": (800, 1, None),
    "minecraft:coal_block": (8000, 1, None),
    "minecraft:logs": (750, 1, None),
    "minecraft:planks": (400, 1, None),
    "minecraft:lava": (1000, 1, 100),
    "createdieselgenerators:diesel": (10000, 1, 100),
    "createdieselgenerators:gasoline": (10000, 1, 100),
}
for fuel_id, (energy, per_tick, amount) in expected.items():
    item = by_id.get(fuel_id)
    label = fuel_id.split(":")[-1]
    check("E1 %s 存在" % label, item is not None, "缺失")
    if item is None:
        continue
    check("E2 %s energy = %d" % (label, energy), item.get("energy") == energy,
          "实际 %r" % item.get("energy"))
    check("E3 %s per_tick = %d（消耗量不变）" % (label, per_tick),
          item.get("per_tick") == per_tick, "实际 %r" % item.get("per_tick"))
    if amount is not None:
        check("E4 %s amount = %d（消耗量不变）" % (label, amount),
              item.get("amount") == amount, "实际 %r" % item.get("amount"))
check("E5 没有旧数值残留（16000 / 160000 / 120000）",
      not any(token in json.dumps(fuel) for token in ("16000", "160000", "120000")),
      "旧数值还在内置表里")
check("E6 燃料表仍 100% 数据驱动（Java 不写死数值）",
      not re.search(r"16000|160000|120000|8000|10000", be), "Java 侧出现燃料数值")

# ======================================================================================
# F. 能量条（与降解室发电机同一条 RsccEnergyBar）
# ======================================================================================

check("F1 Screen 挂载 RsccEnergyBar",
      "addRenderableWidget(RsccEnergyBar.create(" in screen, "没有能量条 widget")
check("F2 Screen renderBg 画能量条轨道",
      "RsccEnergyBar.drawTrack(guiGraphics," in screen, "没有轨道")
check("F3 能量条位置/高度读 Spec", "CombustionGeneratorSpec.ENERGY_X" in screen
      and "CombustionGeneratorSpec.ENERGY_HEIGHT" in screen, "位置写死")
check("F4 能量条高度 70（第 147 轮与罐 / 燃料格同高）",
      "ENERGY_HEIGHT = 70;" in spec, "高度不是 70")
check("F5 能量条 tooltip 给「缓存 / 容量 FE」",
      "combustion_generator.energy" in screen, "没有数值 tooltip")
check("F6 能量条与罐在同一行且同高（y = 18 / 18，h = 70 / 70）",
      "TANK_Y = 18;" in spec and "ENERGY_Y = 18;" in spec
      and "TANK_HEIGHT = 70;" in spec, "不同行 / 不同高")

# ======================================================================================
# G. 反例自证
# ======================================================================================


def has_fuel_whitelist(source: str) -> bool:
    return "public boolean isItemValid(" in source


check("G1 反例：库存写回 isItemValid 白名单必须判负",
      has_fuel_whitelist("public boolean isItemValid(final int slot, final ItemStack stack) { return false; }"),
      "反例没有被识别")


def lacks_priority(source: str) -> bool:
    body = method_body(source, "private boolean consumeFuel(")
    return body is not None and body.count("energyPerTick()") < 2


check("G2 反例：只按槽位顺序取第一份（不比较 FE/t）必须判负",
      lacks_priority("private boolean consumeFuel(final int room) {\n"
                     "  for (int i = 0; i < 16; i++) { burn(i); return true; }\n"
                     "  return false;\n}\n"),
      "反例没有被识别")


def old_slot_count(source: str) -> bool:
    return "INPUT_COLS = 3;" in source


check("G3 反例：Spec 写回 3×3 必须判负", old_slot_count("INPUT_COLS = 3;"), "反例没有被识别")


def old_tank(source: str) -> bool:
    return 'combustionGeneratorTankCapacity", 16000' in source


check("G4 反例：配置写回 16000 mB 必须判负", old_tank('combustionGeneratorTankCapacity", 16000'),
      "反例没有被识别")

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
