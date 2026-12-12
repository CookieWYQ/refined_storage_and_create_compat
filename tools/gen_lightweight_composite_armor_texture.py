#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成「轻质复合装甲块」的 16×16 方块贴图（纯程序绘制，可复现）。

## 画风依据（与 `gen_combustion_generator_textures.py` / `gen_decomposition_generator_textures.py` 同一套规则）
1. `icon/icon_README.md` §3.3/§3.4：16×16、无平滑渐变 / 抗锯齿 / 噪点，只用 1px 硬边分层
   （描边 / 左上高光 / 右下阴影 / 凸台）。
2. 本块语义 = 「轻 + 硬」的航空建材 ⇒ **钢制边框 + 深色碳纤维斜纹芯 + 四角黄铜铆钉**：
   - 钢框读「硬」：`#15181B` 描边、`#AAB4BE` 左上高光、`#434A51` 右下阴影；
   - 斜纹芯读「复合材料 / 轻」：两组深灰 `#424A53` / `#525B65` 按 45° 棋盘交替（可无限平铺）；
   - 黄铜铆钉读「机械动力」：`#C79A4E` / `#EBCB7A` / `#8E6828`。
3. 不新增调色板外的颜色；所有色值与方块贴图同族（RS 机壳灰 + Create 黄铜）。

运行：`python tools/gen_lightweight_composite_armor_texture.py`
输出：`src/main/resources/assets/rs_create_compat/textures/block/lightweight_composite_armor.png`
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


BORDER = rgb(0x15181B)
LIGHT = rgb(0xAAB4BE)
SHADOW = rgb(0x434A51)
STEEL = rgb(0x7C8791)
WEAVE_A = rgb(0x424A53)
WEAVE_B = rgb(0x525B65)
BRASS = rgb(0xC79A4E)
BRASS_HI = rgb(0xEBCB7A)
BRASS_DK = rgb(0x8E6828)


def generate() -> Image.Image:
    image = Image.new("RGBA", (SIZE, SIZE), STEEL)

    # 芯材：45° 棋盘斜纹（2px 一格，横向 / 纵向都无缝平铺）
    for y in range(2, SIZE - 2):
        for x in range(2, SIZE - 2):
            image.putpixel((x, y), WEAVE_A if ((x + y) // 2) % 2 == 0 else WEAVE_B)

    # 钢制外框：1px 黑描边 + 左上高光 / 右下阴影（1px 硬边）
    for x in range(SIZE):
        image.putpixel((x, 0), BORDER)
        image.putpixel((x, SIZE - 1), BORDER)
    for y in range(SIZE):
        image.putpixel((0, y), BORDER)
        image.putpixel((SIZE - 1, y), BORDER)
    for x in range(1, SIZE - 1):
        image.putpixel((x, 1), LIGHT)
        image.putpixel((x, SIZE - 2), SHADOW)
    for y in range(1, SIZE - 1):
        image.putpixel((1, y), LIGHT)
        image.putpixel((SIZE - 2, y), SHADOW)

    # 四角黄铜铆钉（2×2：左上亮、右下暗，读作金属凸点）
    for corner_x, corner_y in ((2, 2), (SIZE - 4, 2), (2, SIZE - 4), (SIZE - 4, SIZE - 4)):
        image.putpixel((corner_x, corner_y), BRASS_HI)
        image.putpixel((corner_x + 1, corner_y), BRASS)
        image.putpixel((corner_x, corner_y + 1), BRASS)
        image.putpixel((corner_x + 1, corner_y + 1), BRASS_DK)
    return image


def main() -> int:
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, "lightweight_composite_armor.png")
    generate().save(path)
    print("Generated:", path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
