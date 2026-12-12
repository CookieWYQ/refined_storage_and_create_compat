#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 147 轮自检：燃烧发电机「界面重排 + 火焰精灵 + 真流体贴图」。

用户原话（2026-12-12 11:54，两张截图）
--------------------------------------
① 「这个界面有点难看，尤其是箭头」——截图里那个「棕色方块 + 白条」其实是旧代码拿
   `furnace.png` 的硬编码 uv（176,0）抠火焰；1.20.2 起原版把火焰拆成了独立 sprite，
   而本整合包装了 Create 风格界面包、把 `furnace.png` 整张重画，于是抠出来的是一块
   资源包底图 + 白箭头（用户眼里的「箭头」）。
② 「流体燃料槽里面的流体……必须要像精致存储一样是实打实的流体的纹理，而不是这样子白色的」
   ——旧 drawTank 用 `fill` 画一根 tint 纯色柱，柴油这类 tint 是白色的流体就是一根白条。
③ 「能量槽就保持一致就可以了」——能量条继续用 RsccEnergyBar（RS 原版 ProgressWidget）。

断言分组
--------
A. 布局：Spec 顶部四组「燃料格 8..80 → 罐 94..110 → 火焰 124..138 → 能量条 152..168」，
   间距 14px、左右留白 8px、罐 / 能量条同高 70，全部由常量计算，不允许再出现旧坐标。
B. 火焰：Screen 不再引用 FURNACE_TEXTURE / 176,0 等旧 uv；改用
   `blitSprite(container/furnace/lit_progress)`（资源包可覆盖），不工作时压暗。
C. 流体：drawTankFluid 用 `getStillTexture` + POSITION_TEX_COLOR + 16px 平铺；
   不再出现「tint 纯色柱」的 fill；直接画前先 `guiGraphics.flush()` 保证层次。
D. 能量条：RsccEnergyBar 原样保留（用户明确说「保持一致」）。
E. 反例自证：旧火焰 uv 写法、纯色柱写法必须被本脚本判负。
"""

from __future__ import annotations

import os
import re
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:  # pragma: no cover
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, "src", "main", "java", "cretae", "cookiewyq", "rs_create_compat")
SPEC_PATH = os.path.join(JAVA, "support", "CombustionGeneratorSpec.java")
SCREEN_PATH = os.path.join(JAVA, "client", "screen", "CombustionGeneratorScreen.java")

checks = []
failures = []


def check(name: str, ok: bool, detail: str = "") -> None:
    checks.append((name, ok, detail))
    if not ok:
        failures.append((name, detail))


def read(path: str) -> str:
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def code_only(source: str) -> str:
    """去掉注释再做「旧写法不许残留」的负向判定（javadoc 里会解释旧写法，不能误判）。"""
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    return re.sub(r"//[^\n]*", "", source)


def constant(source: str, name: str) -> int:
    match = re.search(r"\b%s\s*=\s*(-?\d+)\s*;" % re.escape(name), source)
    if match is None:
        raise AssertionError("常量 %s 不存在" % name)
    return int(match.group(1))


spec = read(SPEC_PATH)
screen = read(SCREEN_PATH)
screen_code = code_only(screen)

# ======================================================================================
# A. 顶部一行布局（全部从常量推导，间距必须相等）
# ======================================================================================
input_x = constant(spec, "INPUT_X")
input_cols = constant(spec, "INPUT_COLS")
pitch = constant(spec, "SLOT_PITCH")
panel_w = constant(spec, "PANEL_WIDTH")
tank_x = constant(spec, "TANK_X")
tank_w = constant(spec, "TANK_WIDTH")
flame_x = constant(spec, "FLAME_X")
flame_size = constant(spec, "FLAME_SIZE")
energy_x = constant(spec, "ENERGY_X")
tank_h = constant(spec, "TANK_HEIGHT")
energy_h = constant(spec, "ENERGY_HEIGHT")

input_right = input_x + input_cols * pitch  # 8 + 4*18 = 80（含槽间距的实际占位）
gap1 = tank_x - input_right
gap2 = flame_x - (tank_x + tank_w)
gap3 = energy_x - (flame_x + flame_size)
right_margin = panel_w - (energy_x + tank_w)

check("A1 燃料格右边界 = 80", input_right == 80, "实际 %d" % input_right)
check("A2 罐 x = 94 / 火焰 x = 124 / 能量条 x = 152",
      (tank_x, flame_x, energy_x) == (94, 124, 152), "实际 %r" % ((tank_x, flame_x, energy_x),))
check("A3 三处间距统一 14px", gap1 == gap2 == gap3 == 14, "实际 %r" % ((gap1, gap2, gap3),))
check("A4 左右留白都是 8px", input_x == right_margin == 8,
      "左 %d / 右 %d" % (input_x, right_margin))
check("A5 罐 / 能量条同高 70（= 燃料格 4 行实际高度）",
      tank_h == energy_h == 70, "罐 %d / 条 %d" % (tank_h, energy_h))
check("A6 火焰落在 70 高条的垂直中线（y = 18 + (70-14)/2 = 46）",
      constant(spec, "FLAME_Y") == 18 + (tank_h - flame_size) // 2 == 46,
      "实际 %d" % constant(spec, "FLAME_Y"))
check("A7 罐与能量条同 y = 18",
      constant(spec, "TANK_Y") == constant(spec, "ENERGY_Y") == 18, "不同行")

# 旧坐标不许残留（第 146 轮的位置）
for stale in ("TANK_X = 96", "ENERGY_X = 120", "FLAME_X = 146", "FLAME_Y = 18",
              "TANK_HEIGHT = 51", "ENERGY_HEIGHT = 51"):
    check("A8 旧坐标已移除：%s" % stale, stale not in spec, "还残留在 Spec 里")

# ======================================================================================
# B. 火焰：独立 sprite + 不使用旧 furnace.png 硬编码 uv
# ======================================================================================
check("B1 用 vanilla 独立 sprite container/furnace/lit_progress",
      'withDefaultNamespace("container/furnace/lit_progress")' in screen, "没换 sprite")
check("B2 从 GUI sprite 管理器取（资源包可覆盖）",
      "getGuiSprites().getSprite(FLAME_SPRITE)" in screen, "没走 GUI sprite")
check("B3 不再引用 furnace.png / 176,0 旧 uv",
      "FURNACE_TEXTURE" not in screen_code and "FLAME_LIT_U" not in screen_code
      and "FLAME_EMPTY_U" not in screen_code and "container/furnace.png" not in screen_code,
      "旧写法还在")
check("B4 不工作时用顶点色 tint 把同一精灵压暗（0.35）",
      "final float tint = menu.isWorking() ? 1.0F : 0.35F;" in screen
      and "guiGraphics.blit(x, y, 0, size, size, sprite, tint, tint, tint, 1.0F)" in screen,
      "没有压暗逻辑 / 用了不生效的 setColor")

# ======================================================================================
# C. 流体：真实 still 贴图 + tint 顶点色 + 16px 平铺
# ======================================================================================
check("C1 取流体 still 贴图", "getStillTexture(fluid)" in screen, "没取 still 贴图")
check("C2 顶点格式 POSITION_TEX_COLOR（RS AbstractFluidRenderer 同款）",
      "DefaultVertexFormat.POSITION_TEX_COLOR" in screen
      and "GameRenderer::getPositionTexColorShader" in screen, "没有顶点着色")
check("C3 16px 平铺常量存在", "FLUID_TILE = 16" in screen, "没有平铺常量")
check("C4 从罐底向上循环平铺（while covered < filled）",
      "while (covered < filled)" in screen and "covered += tileHeight" in screen, "没有平铺循环")
check("C5 直接用 Tesselator 画之前先 flush 背景",
      "guiGraphics.flush();" in screen, "没有 flush，背景会把液体盖住")
check("C6 不再用 fill 画 tint 纯色柱（用户看到的白条）",
      "final int color = 0xFF000000" not in screen_code, "纯色柱写法还在")
check("C7 空罐 / 容量为 0 时只画槽底", "menu.getTankCapacity() <= 0" in screen, "缺少空罐判断")
check("C8 still 贴图缺失时有兜底（自定义流体）", "if (still == null)" in screen, "没有兜底")

# ======================================================================================
# D. 能量条保持 RS 原版（用户：保持一致就可以）
# ======================================================================================
check("D1 仍挂 RsccEnergyBar", "addRenderableWidget(RsccEnergyBar.create(" in screen, "能量条丢了")
check("D2 仍画 1px 黑框 + #2C2C2C 槽底", "RsccEnergyBar.drawTrack(guiGraphics," in screen, "轨道丢了")
check("D3 能量条高度读 Spec（70）", "CombustionGeneratorSpec.ENERGY_HEIGHT" in screen, "高度写死")
check("D4 没有新增第二条能量条 / 自绘进度条",
      screen.count("RsccEnergyBar.create(") == 1, "能量条条数不是 1")


# ======================================================================================
# E. 反例自证
# ======================================================================================
def old_flame(source: str) -> bool:
    return "FURNACE_TEXTURE" in source and "FLAME_LIT_U" in source


check("E1 反例：旧火焰 uv 写法必须判负",
      old_flame('guiGraphics.blit(FURNACE_TEXTURE, x, y, FLAME_LIT_U, FLAME_LIT_V, 14, 14, 256, 256);'),
      "反例没有被识别")


def flat_tint_tank(source: str) -> bool:
    return "final int color = 0xFF000000 | (tint & 0x00FFFFFF);" in source


check("E2 反例：tint 纯色柱必须判负",
      flat_tint_tank("final int color = 0xFF000000 | (tint & 0x00FFFFFF); guiGraphics.fill(...);"),
      "反例没有被识别")


def missing_flush(source: str) -> bool:
    return "guiGraphics.flush();" not in source and "Tesselator.getInstance().begin(" in source


check("E3 反例：直接画却不 flush 必须判负",
      missing_flush("BufferBuilder b = Tesselator.getInstance().begin(...);"),
      "反例没有被识别")

# ======================================================================================
# 汇总
# ======================================================================================
print("=" * 78)
print("第 147 轮自检：燃烧发电机界面重排 + 火焰 sprite + 真流体贴图")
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
