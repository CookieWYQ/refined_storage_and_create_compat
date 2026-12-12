#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 145 轮质检：**每个容器界面都必须手动渲染一次 tooltip**（用户要求的通用质检脚）。

## 为什么要有这条规则

用户原话：「你每次过的那个每个界面必须手动调用一次那个渲染图体（tooltip）。」

1.21.1 的 `AbstractContainerScreen#render` 方法体里**没有任何** `renderTooltip` 调用
（用 `javap -c` 逐字节核实过；源码 `neoforge-21.1.248-sources.jar` 里 render() 只做
背景 / 事件 / 控件 / 槽位 / 浮动物品，最后直接 return）。`protected void renderTooltip(...)`
是原版特意留给子类的钩子 —— **不手动调，槽位物品的悬浮提示永远不会出现**。

第 95 轮 `InventoryProxyScreen`、第 108 轮 `FEEnergyCubeScreen` 都踩过这一条；
第 145 轮用户报「降解室发电机 ToolTip 没渲染」又踩了一次（`DecompositionGeneratorScreen` 只画了
箭头自己的提示，漏了 `renderTooltip`）。因此把这条纪律固化成可执行质检，避免以后再犯。

## 判据（只认源码 token，不认注释）

C-1  `src/main/java/**/*Screen.java` 里每个 `extends AbstractContainerScreen` 的类：
     - 必须覆写 `public void render(GuiGraphics...)`；
     - render 方法体内必须同时有 `super.render(guiGraphics, mouseX, mouseY, partialTick)`
       （否则背景 / 控件 / 槽位都不会画）与 `renderTooltip(guiGraphics, mouseX, mouseY)`
       （否则悬浮提示永远不出现）。
     - 这两个调用必须真的在 **render 方法体**里（用括号配对切方法体，防止「写在旁边的方法里」骗过脚本）。

C-2  `extends AbstractRecipeCategory` 的 JEI 分类：
     - 必须覆写 `getTooltip(final ITooltipBuilder ...)`；
     - 方法体内必须至少有一次 `tooltip.add(`（空实现 = 页面没有 tooltip，等同没做）。

C-3  反例自证：在内存里把 C-1 / C-2 的坏写法拼出来，断言判据真的判负（证明脚本有区分力）。

## 用法 / 退出码

    python tools/selfcheck_gui_tooltip_render.py
    退出码 0 = 全部通过；1 = 有失败。最后一行 `ALL_PASS` / `FAILED`。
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

checks = []
failures = []


def check(name: str, ok: bool, detail: str = "") -> None:
    checks.append((name, ok, detail))
    if not ok:
        failures.append((name, detail))


def read(path: str) -> str:
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def method_body(source: str, signature: str) -> str | None:
    """从 `signature` 第一次出现处开始，按花括号配对切出方法体（不含签名本身）。

    返回 None 表示方法不存在。这是**静态文本**配对：本仓库的 Java 方法体里花括号都是配平的
    （字符串常量里不含裸花括号；`Component.translatable("...")` 不含），足够可靠。
    """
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
# C-1：容器界面必须渲染 tooltip
# ======================================================================================

screen_files = []
for directory, _, files in os.walk(JAVA):
    for name in files:
        if name.endswith("Screen.java"):
            screen_files.append(os.path.join(directory, name))
screen_files.sort()

container_screens = 0
for path in screen_files:
    source = read(path)
    if "extends AbstractContainerScreen" not in source:
        continue
    container_screens += 1
    rel = os.path.relpath(path, JAVA).replace("\\", "/")
    body = method_body(source, "public void render(final GuiGraphics guiGraphics")
    if body is None:
        body = method_body(source, "public void render(GuiGraphics")
    check(f"C-1a {rel} 覆写 render", body is not None,
          "没有 public void render(GuiGraphics...) 覆写")
    if body is None:
        continue
    check(f"C-1b {rel} 调 super.render", "super.render(guiGraphics, mouseX, mouseY, partialTick)" in body,
          "render 方法体里没有 super.render(...)")
    check(f"C-1c {rel} 调 renderTooltip", "renderTooltip(guiGraphics, mouseX, mouseY)" in body,
          "render 方法体里没有 renderTooltip(guiGraphics, mouseX, mouseY) —— 槽位物品悬浮提示永远不会出现")

check("C-1d 至少扫描到一个容器界面", container_screens > 0, f"container_screens={container_screens}")

# ======================================================================================
# C-2：JEI 分类必须有 tooltip
# ======================================================================================

jei_categories = 0
for directory, _, files in os.walk(JAVA):
    for name in files:
        if not name.endswith(".java"):
            continue
        path = os.path.join(directory, name)
        source = read(path)
        if "extends AbstractRecipeCategory" not in source:
            continue
        jei_categories += 1
        rel = os.path.relpath(path, JAVA).replace("\\", "/")
        body = method_body(source, "public void getTooltip(final ITooltipBuilder")
        if body is None:
            body = method_body(source, "public void getTooltip(ITooltipBuilder")
        check(f"C-2a {rel} 覆写 getTooltip", body is not None,
              "JEI 分类没有覆写 getTooltip(ITooltipBuilder, ...)（页面不会产生任何 tooltip）")
        if body is None:
            continue
        check(f"C-2b {rel} tooltip.add", "tooltip.add(" in body,
              "getTooltip 方法体里一次 tooltip.add( 都没有（空实现 = 等同没做）")

check("C-2c 至少扫描到一个 JEI 分类", jei_categories > 0, f"jei_categories={jei_categories}")

# ======================================================================================
# C-3：反例自证（判据真的有区分力）
# ======================================================================================


def detect_missing_render_tooltip(source: str) -> bool:
    body = method_body(source, "public void render(final GuiGraphics guiGraphics")
    return body is None or "renderTooltip(guiGraphics, mouseX, mouseY)" not in body


sample = (
    "public class FooScreen extends AbstractContainerScreen<FooMenu> {\n"
    "    @Override\n"
    "    public void render(final GuiGraphics guiGraphics, final int mouseX, final int mouseY,\n"
    "                       final float partialTick) {\n"
    "        super.render(guiGraphics, mouseX, mouseY, partialTick);\n"
    "    }\n"
    "}\n"
)
check("C-3a 反例：漏 renderTooltip 必须判负", detect_missing_render_tooltip(sample),
      "反例没有被识别（判据失效）")
fixed = sample.replace("        super.render(guiGraphics, mouseX, mouseY, partialTick);\n",
                       "        super.render(guiGraphics, mouseX, mouseY, partialTick);\n"
                       "        renderTooltip(guiGraphics, mouseX, mouseY);\n")
check("C-3b 正例：补上后必须判正", not detect_missing_render_tooltip(fixed),
      "正例被误判为负")


def detect_empty_jei_tooltip(source: str) -> bool:
    body = method_body(source, "public void getTooltip(final ITooltipBuilder")
    return body is None or "tooltip.add(" not in body


sample_jei = (
    "public class BarCategory extends AbstractRecipeCategory<Foo> {\n"
    "    @Override\n"
    "    public void getTooltip(final ITooltipBuilder tooltip, final Foo recipe,\n"
    "                           final IRecipeSlotsView view, final double mouseX, final double mouseY) {\n"
    "        if (mouseX < 0) { return; }\n"
    "    }\n"
    "}\n"
)
check("C-3c 反例：空 JEI getTooltip 必须判负", detect_empty_jei_tooltip(sample_jei),
      "反例没有被识别（判据失效）")

# ======================================================================================
# 汇总
# ======================================================================================

passed = sum(1 for _, ok, _ in checks if ok)
for name, ok, detail in checks:
    if not ok:
        print(f"[FAIL] {name}: {detail}")
print(f"checks={len(checks)} passed={passed} failed={len(failures)} "
      f"container_screens={container_screens} jei_categories={jei_categories}")
if failures:
    print("FAILED")
    sys.exit(1)
print("ALL_PASS")
sys.exit(0)
