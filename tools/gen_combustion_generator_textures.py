#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成「燃烧发电机」的正式方块贴图（16×16，纯程序绘制，可复现）。

## 画风依据（与 gen_decomposition_generator_textures.py 同一套工程成文规则）
1. `icon/icon_README.md` §3.3/§3.4：16×16、无平滑渐变 / 抗锯齿 / 噪点纹理，只用 1px 硬边分层
   （描边 / 左上高光 / 右下阴影 / 凸台 / 凹槽）。
2. RS 机壳灰阶沿用工程色板：`#494949` / `#7A7A7A` / `#858585` / `#727272` / `#222222` / `#141414`。
3. 「每方块一个强调色」：本机是燃烧 / 火焰语义 ⇒ 强调色用工程既有的暖色
   （`sequence_execution_chamber_front_active.png` 的橙红系）：暗火 `#8A3B12`、
   中火 `#C96A1E`、亮火 `#FFB347`、余烬 `#FF6A00`。

## 面语义
| 文件 | 用在哪 | 构图 |
| --- | --- | --- |
| `combustion_generator_side[_active].png` | N/E/S/W | 机壳凸台 + 中央燃烧窗（三道炉栅；active 栅间透出橙色火光 + 右下指示灯） |
| `combustion_generator_top[_active].png` | UP（燃料投放口） | 亮灰顶面 + 中央圆形投料口（active 口内发光） |
| `combustion_generator_bottom[_active].png` | DOWN（散热 / 电力输出） | 暗灰底面 + 三道散热筋（active 中筋发亮） |

运行：`python tools/gen_combustion_generator_textures.py`
输出：`src/main/resources/assets/rs_create_compat/textures/block/combustion_generator_*.png`
"""
from __future__ import annotations

import os

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "src", "main", "resources", "assets", "rs_create_compat",
                   "textures", "block")

SIZE = 16


def rgb(value: int) -> tuple[int, int, int, int]:
    return ((value >> 16) & 0xFF, (value >> 8) & 0xFF, value & 0xFF, 255)


BORDER = rgb(0x141414)
BORDER_2 = rgb(0x222222)
CASE = rgb(0x7A7A7A)
CASE_ACTIVE = rgb(0x767472)
LIGHT = rgb(0x858585)
SHADOW = rgb(0x494949)
RECESS = rgb(0x111316)
RECESS_ACTIVE = rgb(0x1A0F08)

TOP = rgb(0x858585)
TOP_ACTIVE = rgb(0x8A857F)
BOTTOM = rgb(0x5C5C5C)
BOTTOM_ACTIVE = rgb(0x565452)
FIN_DARK = rgb(0x222222)

EMBER_DARK = rgb(0x8A3B12)
EMBER = rgb(0xC96A1E)
FLAME = rgb(0xFFB347)
FLAME_HI = rgb(0xFFE0A8)


def blank() -> Image.Image:
    return Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))


def fill(image: Image.Image, x0: int, y0: int, x1: int, y1: int, color) -> None:
    """左闭右开矩形填充。"""
    for y in range(max(0, y0), min(SIZE, y1)):
        for x in range(max(0, x0), min(SIZE, x1)):
            image.putpixel((x, y), color)


def border(image: Image.Image, color) -> None:
    fill(image, 0, 0, SIZE, 1, color)
    fill(image, 0, SIZE - 1, SIZE, SIZE, color)
    fill(image, 0, 0, 1, SIZE, color)
    fill(image, SIZE - 1, 0, SIZE, SIZE, color)


def bevel(image: Image.Image, light, shadow) -> None:
    """左上 1px 高光 / 右下 1px 阴影（硬边，无渐变）。"""
    fill(image, 1, 1, SIZE - 1, 2, light)
    fill(image, 1, 1, 2, SIZE - 1, light)
    fill(image, 1, SIZE - 2, SIZE - 1, SIZE - 1, shadow)
    fill(image, SIZE - 2, 1, SIZE - 1, SIZE - 1, shadow)


def side(active: bool) -> Image.Image:
    image = blank()
    base = CASE_ACTIVE if active else CASE
    fill(image, 0, 0, SIZE, SIZE, base)
    border(image, BORDER)
    fill(image, 1, 1, SIZE - 1, 2, LIGHT)        # 顶面高光
    fill(image, 1, 1, 2, SIZE - 1, LIGHT)        # 左面高光
    fill(image, 1, SIZE - 2, SIZE - 1, SIZE - 1, SHADOW)
    fill(image, SIZE - 2, 1, SIZE - 1, SIZE - 1, SHADOW)
    # 中央凹槽（燃烧窗）
    fill(image, 3, 4, 13, 12, BORDER_2)
    fill(image, 4, 5, 12, 11, RECESS_ACTIVE if active else RECESS)
    # 三道炉栅：active 时栅缝透出火光
    for index in range(3):
        x = 5 + index * 2
        fill(image, x, 5, x + 1, 11, SHADOW)
    if active:
        fill(image, 5, 6, 6, 7, FLAME_HI)
        fill(image, 7, 8, 8, 10, FLAME)
        fill(image, 9, 6, 10, 9, EMBER)
        fill(image, 3, 11, 13, 12, EMBER_DARK)
        fill(image, 15, 15, 16, 16, EMBER)       # 右下指示灯
    else:
        fill(image, 3, 11, 13, 12, BORDER_2)
    return image


def top(active: bool) -> Image.Image:
    image = blank()
    fill(image, 0, 0, SIZE, SIZE, TOP_ACTIVE if active else TOP)
    border(image, BORDER)
    bevel(image, LIGHT, SHADOW)
    # 中央投料口（圆形近似 + 内部凹槽）
    fill(image, 4, 4, 12, 12, BORDER_2)
    fill(image, 5, 5, 11, 11, RECESS_ACTIVE if active else RECESS)
    fill(image, 6, 6, 10, 10, EMBER_DARK if active else BORDER_2)
    if active:
        fill(image, 6, 6, 8, 8, FLAME_HI)
        fill(image, 8, 8, 10, 10, EMBER)
    return image


def bottom(active: bool) -> Image.Image:
    image = blank()
    fill(image, 0, 0, SIZE, SIZE, BOTTOM_ACTIVE if active else BOTTOM)
    border(image, BORDER)
    bevel(image, SHADOW, BORDER_2)
    # 三道散热筋
    for index in range(3):
        x = 3 + index * 4
        fill(image, x, 3, x + 2, 13, FIN_DARK)
        fill(image, x, 3, x + 1, 13, SHADOW)
    if active:
        fill(image, 7, 6, 9, 10, FLAME)          # 中筋发亮 = 正在输出电力
        fill(image, 7, 8, 9, 10, EMBER)
    return image


def main() -> int:
    os.makedirs(OUT, exist_ok=True)
    outputs = {
        "combustion_generator_side_inactive.png": side(False),
        "combustion_generator_side_active.png": side(True),
        "combustion_generator_top_inactive.png": top(False),
        "combustion_generator_top_active.png": top(True),
        "combustion_generator_bottom_inactive.png": bottom(False),
        "combustion_generator_bottom_active.png": bottom(True),
    }
    for name, image in outputs.items():
        image.save(os.path.join(OUT, name))
        print("Generated:", name)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
