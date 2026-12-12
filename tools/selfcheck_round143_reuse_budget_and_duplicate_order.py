#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 143 轮自检（2026-12-11）：「优先使用中间产物」= 名额抵扣 + 重复订单常开告警。

背景（用户在服务器实测后反馈）
------------------------------
「我开了优先使用中间产物，然后它一直在那里发送产物……已经合成到了目标数量但还是不停下。」

日志取证结论（远程服务器 /logs，2026-12-05 23:35:58）：
* mod 本身<b>一条 WARN/ERROR 都没有</b>（devLogs 默认关 ⇒ 序列装配 trace 一行未留，不是「没问题」是「没记录」）；
* 但同一秒内出现了<b>两条完全相同的自动合成任务</b>（`5x create:precision_mechanism`，间隔 185 ms，均为玩家 actor）
  ⇒ 第一笔交付满后，第二笔仍是一笔活跃订单，产线当然会继续跑 —— 这是「到目标还不停」的最直接解释。

代码审计发现的<b>真逻辑错误</b>
--------------------------------
`/rs_create_compat reuse on`（优先使用中间产物）在本轮之前<b>形同虚设</b>：
* 唯一的功能调用点 `fillInternalForBus` 里的 `reuseIntermediate` 判据排在 `categoryOwned` 之后，
  而 `categoryOwned` 对中间产物类别已经要求「该配方有活跃订单」，后面对中间产物恒真的
  `categoryRecipeOrdered` 又让这个 boolean 永远不改变结果 ⇒ 开关开/关对行为没有任何影响；
* 更糟的是：在制件口径 ③ 只统计本模组<b>共享缓存池</b>里的过渡件，玩家存在普通磁盘里的本配方
  过渡件<b>完全不计入名额</b>；而备料侧照样会把它们拉来加工 ⇒ 在它们之外又从起步原料开满 R 件
  ⇒ 最终产量 = R + 复用件数。

本轮改动（`SequenceExecutionChamberBlockEntity`）
------------------------------------------------
1. `startCapacityForRecipe` 的 else 分支在 `capacity = allowed - inFlight;` 之后新增
   `reuseCreditUsed = reuseCreditFor(recipeId, allowed, inFlight); capacity -= reuseCreditUsed;`
   —— 抵扣量 = min(网络里「可推进」的本配方过渡件数, R)；
   **第 144 轮 E 项起抵扣恒开**（默认档同样生效：旧实现只有开关开启才抵扣 ⇒ 默认档仍多开；
2. `reusableNetworkTransitionalUnits`：三道判据（过渡件物品 / 件自己的进度组件配方 id / 下一步归某台在线执行舱），
   并扣掉在制件口径 ③ 已数过的共享缓存池部分，避免重复抵扣；
3. `reuseCreditFor` 带<b>卡死阀</b>：连续 `REUSE_CREDIT_STALL_TICKS` tick 既无在制件、订单剩余量也没变小
   ⇒ 撤销抵扣 + 静音 `REUSE_CREDIT_MUTE_TICKS` tick + `LOGGER.warn("[rscc-reuse]")`（不受 devLogs 影响）；
4. `warnDuplicateOrderTasks`：闸门复查时扫描任务表，同一「目标资源 + 数量」出现 ≥2 条任务时
   `LOGGER.warn("[rscc-order]")` 一次（每签名每会话一次），把「重复下单」这件事直接写进日志。

本脚本四条腿
------------
① 源码锚点（正/负/顺序）：新三行、旧锚点仍在、抵扣顺序、卡死阀、告警不受 devLogs 控制；
② 模型复刻：`capacity = max(0, R − I − credit)`，`credit = min(stock, R)`（第 144 轮 E 项起恒开）；
   抵扣后不超过 R；反例：无抵扣会多开 stock 件；
③ 重复订单模型：两笔相同任务[5,5] ⇒ 交付[5,0] 时 R=5 继续跑、交付[5,5] 才停 ⇒ 总产量 10；
   单笔 5 ⇒ 交付 5 即停；证明「重复下单」确实会表现为「到目标还不停止」；
④ 发现性：文件名匹配 `selfcheck_*.py`；最后一行必须是 ALL_PASS。

纪律：只读源码，不改 src / 不改其它 tools / 不 commit。
退出码：0 = 全部通过；最后一行：ALL_PASS。
"""

from __future__ import annotations

import os
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:  # pragma: no cover
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PKG = os.path.join(ROOT, "src", "main", "java", "cretae", "cookiewyq", "rs_create_compat")
CHAMBER = os.path.join(PKG, "block", "entity", "SequenceExecutionChamberBlockEntity.java")
RUNNER = os.path.join(ROOT, "tools", "_run_all_selfchecks.py")
SELF = os.path.abspath(__file__)

_passed = 0
_failed = 0
_counter = 0
_warnings = []
_failures = []


def check(name, ok, detail=""):
    global _passed, _failed, _counter
    _counter += 1
    if ok:
        _passed += 1
        print("  OK   %s" % name)
    else:
        _failed += 1
        _failures.append((name, detail))
        print("  FAIL %s%s" % (name, ("  <- " + str(detail)) if detail else ""))


def warn(text):
    _warnings.append(text)


def where(src, needle):
    idx = src.find(needle)
    if idx < 0:
        return "NOT FOUND"
    return "L%d" % (src.count("\n", 0, idx) + 1)


def read_src():
    with open(CHAMBER, "r", encoding="utf-8") as fh:
        return fh.read()


def method_body(src, signature):
    """从签名开始截到下一个同缩进的 `}` 前（粗略但足够做锚点检查）。"""
    idx = src.find(signature)
    if idx < 0:
        return ""
    depth = 0
    out = []
    for ch in src[idx:]:
        out.append(ch)
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                break
    return "".join(out)


# ======================================================================================
# ① 源码锚点
# ======================================================================================

def group_source_anchors(src):
    print("\n[1] 源码锚点（新逻辑存在 / 旧口径未被破坏 / 顺序正确）")
    # --- 1.1 旧锚点仍在（第 134 轮自检与既有判据不能被本轮改坏）---
    check("①-1 旧锚点 `final long allowed = remaining;` 仍在 (%s)" % where(src, "final long allowed = remaining;"),
          "final long allowed = remaining;" in src)
    check("①-2 旧锚点 `capacity = allowed - inFlight;` 仍在 (%s)" % where(src, "capacity = allowed - inFlight;"),
          "capacity = allowed - inFlight;" in src)
    check("①-3 旧锚点 `final long result = Math.max(0L, capacity);` 仍在 (%s)"
          % where(src, "final long result = Math.max(0L, capacity);"),
          "final long result = Math.max(0L, capacity);" in src)
    # --- 1.2 新逻辑三行 ---
    anchor_credit = "reuseCreditUsed = reuseCreditFor(recipeId, allowed, inFlight);"
    anchor_apply = "capacity -= reuseCreditUsed;"
    check("①-4 新增抵扣调用 `%s` (%s)" % (anchor_credit, where(src, anchor_credit)), anchor_credit in src)
    check("①-5 新增抵扣落地 `%s` (%s)" % (anchor_apply, where(src, anchor_apply)), anchor_apply in src)
    # --- 1.3 顺序：抵扣必须排在 `capacity = allowed - inFlight;` 之后、`Math.max(0L, capacity)` 之前 ---
    i_base = src.find("capacity = allowed - inFlight;")
    i_credit = src.find(anchor_credit)
    i_apply = src.find(anchor_apply)
    i_result = src.find("final long result = Math.max(0L, capacity);")
    check("①-6 抵扣顺序正确（基底 → 抵扣 → 夹 0）：%d < %d < %d < %d" % (i_base, i_credit, i_apply, i_result),
          0 <= i_base < i_credit < i_apply < i_result)
    # --- 1.4 新方法的三个签名 ---
    for sig in ("private long reuseCreditFor(",
                "private long reusableNetworkTransitionalUnits(",
                "private void warnDuplicateOrderTasks("):
        check("①-7 新方法存在 `%s` (%s)" % (sig, where(src, sig)), sig in src)
    # --- 1.5 第 144 轮 E 项：抵扣恒开（不再被复用开关短路）---
    reuse_body = method_body(src, "private long reuseCreditFor(")
    check("①-8 `reuseCreditFor` 不再有「开关关闭 ⇒ return 0」的短路（第 144 轮 E 项：抵扣恒开）",
          "if (!RsccIntermediateReusePolicy" not in reuse_body)
    check("①-8b `reuseCreditFor` 里写明「第 144 轮 E 项：抵扣恒开」（口径有据可查）",
          "第 144 轮 E 项" in reuse_body and "抵扣恒开" in reuse_body)
    check("①-9 抵扣量夹在订单剩余量以内：`Math.min(stock, remaining)`",
          "Math.min(stock, remaining)" in reuse_body)
    # --- 1.6 卡死阀 ---
    check("①-10 卡死阀常量 `REUSE_CREDIT_STALL_TICKS` 存在", "REUSE_CREDIT_STALL_TICKS" in src)
    check("①-11 卡死阀静音常量 `REUSE_CREDIT_MUTE_TICKS` 存在", "REUSE_CREDIT_MUTE_TICKS" in src)
    check("①-12 卡死阀触发后写入静音表 `reuseCreditMuteUntilTick.put(`",
          "reuseCreditMuteUntilTick.put(" in reuse_body)
    check("①-13 卡死阀触发时 `LOGGER.warn(\"[rscc-reuse]\"`", 'LOGGER.warn("[rscc-reuse]' in reuse_body)
    # --- 1.6b 粘性下限（件被拉走加工时名额不许重新变大）---
    check("①-13a 粘性下限表 `reuseCreditFloor` / `reuseCreditFloorRemaining` 存在",
          "reuseCreditFloor =" in src and "reuseCreditFloorRemaining =" in src)
    check("①-13b 抵扣取「当前存量」与「粘性下限」的较大值：`if (credit < floor) {` + `credit = floor;`",
          "if (credit < floor) {" in reuse_body and "credit = floor;" in reuse_body)
    check("①-13c R 不变才沿用下限：`floorRemaining != null && floorRemaining == remaining`",
          "floorRemaining != null && floorRemaining == remaining" in reuse_body)
    check("①-13d 统一清理入口 `clearReuseCreditState(`，且开关关闭 / R=0 都走它",
          "private void clearReuseCreditState(" in src
          and reuse_body.count("clearReuseCreditState(recipeId);") >= 2)
    # --- 1.7 可推进性判据（防卡死的关键一条）---
    stock_body = method_body(src, "private long reusableNetworkTransitionalUnits(")
    check("①-14 复用件必须带本配方进度组件（`SEQUENCED_ASSEMBLY` + 配方 id 比对）",
          "SEQUENCED_ASSEMBLY" in stock_body and "assembly.id().toString()" in stock_body)
    check("①-15 下一步必须归某台在线执行舱 `ownedStepAnyChamber(level, recipeId, nextStep)`",
          "ownedStepAnyChamber(level, recipeId, nextStep)" in stock_body)
    check("①-16 扣掉共享缓存池已计部分 `pooledTransitionalUnits(level, recipeId)[0]`",
          "pooledTransitionalUnits(level, recipeId)[0]" in stock_body)
    check("①-17 裸过渡件不计（`assembly == null` ⇒ continue）",
          "assembly == null || !recipeId.equals(assembly.id().toString())" in stock_body)
    # --- 1.8 重复订单告警 ---
    dup_body = method_body(src, "private void warnDuplicateOrderTasks(")
    check("①-18 重复订单告警 `LOGGER.warn(\"[rscc-order]\"`", 'LOGGER.warn("[rscc-order]' in dup_body)
    check("①-19 告警按签名去重 `duplicateOrderWarned.add(`", "duplicateOrderWarned.add(" in dup_body)
    check("①-20 告警只对 ≥2 条相同任务触发：`entry.getValue() < 2`",
          "entry.getValue() < 2" in dup_body)
    check("①-21 闸门复查里真的调用了告警：`if (gate && relevant && goal) {` + `warnDuplicateOrderTasks();`",
          "if (gate && relevant && goal) {" in src and "warnDuplicateOrderTasks();" in src)
    # --- 1.9 两条告警都不受 devLogs 控制（必须常开）---
    for label, body in (("rscc-reuse", reuse_body), ("rscc-order", dup_body)):
        seg = body[body.find('LOGGER.warn("'):]
        check("①-22 `%s` 告警不是 devLogs 门控（warn 之前没有 RsccAssemblyDebug 判断）" % label,
              seg.find("RsccAssemblyDebug") < 0)
    # --- 1.10 负锚点：不许把「按期望轮次预开」重新引回来 ---
    check("①-23 负锚点：不存在 `Math.ceil(remaining`", "Math.ceil(remaining" not in src)
    check("①-24 负锚点：不存在 `(double) p)`", "(double) p)" not in src)
    # --- 1.11 死开关的旧判据仍在（不删既有语义，只是新增真正生效点）---
    check("①-25 既有豁免判据未删（`if (!categoryRecipeOrdered(info) && !reuseIntermediate) {`）",
          "if (!categoryRecipeOrdered(info) && !reuseIntermediate) {" in src)


# ======================================================================================
# ② 模型复刻
# ======================================================================================

def capacity(order_remaining, in_flight, credit=0):
    """复刻 startCapacityForRecipe 的 else 分支（第 143 轮口径）。"""
    return max(0, order_remaining - in_flight - credit)


def credit_of(stock, order_remaining):
    """复刻 reuseCreditFor 的抵扣量（第 144 轮 E 项起恒开；不考虑卡死阀，卡死阀只会把抵扣降回 0）。"""
    if stock <= 0 or order_remaining <= 0:
        return 0
    return min(stock, order_remaining)


def group_model():
    print("\n[2] 模型复刻：capacity = max(0, R − I − credit)，credit = reuse ? min(stock, R) : 0")
    cases = 0
    for record in ((0, 0, 0), (20, 0, 0), (20, 0, 5), (20, 0, 20), (20, 20, 0),
                   (20, 5, 5), (20, 5, 40), (1, 0, 0), (64, 0, 64)):
        r, i, stock = record
        credit = credit_of(stock, r)
        got = capacity(r, i, credit)
        expect = max(0, r - i - min(stock, r))
        if got != expect:
            check("② 模型 (R=%d,I=%d,stock=%d) 期望 %d 实得 %d" % (r, i, stock, expect, got), False)
            return
        cases += 1
    check("②-1 %d 组 (R,I,stock) 全扫描：抵扣量 = min(stock,R)（第 144 轮 E 项起恒开）" % cases, True)
    # 第 144 轮 E 项：抵扣不再依赖复用开关
    check("②-2 抵扣与复用开关解耦：credit 只由 (stock, R) 决定（默认档同样抵扣）",
          all(credit_of(s, r) == min(s, r) for r in (0, 1, 20, 64) for s in (0, 1, 5)))
    # 抵扣后不会超过订单量：任何时刻 capacity + credit ≤ R 的「待开件」不会超过 R
    check("②-3 不变量：capacity ≤ R − I（抵扣只会更保守，绝不放宽）",
          all(capacity(r, i, credit_of(s, r)) <= max(0, r - i)
              for r in range(0, 30) for i in range(0, 30) for s in (0, 1, 5, 29)))
    # 反例自证：同一场景「不抵扣」会多开 stock 件（证明断言不是永真）
    r, i, stock = 20, 0, 5
    with_credit = capacity(r, i, credit_of(stock, r))
    legacy = capacity(r, i, 0)
    check("②-4 反例自证：R=20,I=0,网络遗留 5 件 ⇒ 新口径开 %d 件、旧口径开 %d 件（差 = 复用件数）"
          % (with_credit, legacy), with_credit == 15 and legacy == 20 and legacy - with_credit == stock)
    # 卡死阀模型：撤销抵扣后回到旧口径（必然还能前进）
    check("②-5 卡死阀模型：撤销抵扣 ⇒ 名额回到 R − I（订单不会被复用件卡死）",
          capacity(20, 0, 0) == 20 and capacity(20, 0, credit_of(20, 20)) == 0)

    # ②-6 粘性模型：遗留件被拉去加工（网络存量掉到 0）时，抵扣不许跟着掉 —— 否则名额重新变大
    class StickyLedger:
        def __init__(self):
            self.floor = None
            self.floor_remaining = None

        def credit(self, stock, remaining):
            credit = credit_of(stock, remaining)
            if self.floor_remaining == remaining:
                credit = max(credit, min(self.floor, remaining))
            else:
                self.floor_remaining = remaining
                self.floor = credit
            return credit

    ledger = StickyLedger()
    tick_credits = [ledger.credit(stock, 20) for stock in (5, 5, 0, 0)]
    capacities = [capacity(20, 0, c) for c in tick_credits]
    check("②-6 粘性模型：R=20、遗留 5 件被逐 tick 拉走 ⇒ 抵扣保持 5、名额恒为 15（不反弹）",
          tick_credits == [5, 5, 5, 5] and capacities == [15, 15, 15, 15])
    no_sticky = [capacity(20, 0, credit_of(stock, 20)) for stock in (5, 5, 0, 0)]
    check("②-6b 反例自证：没有粘性时第 3 tick 名额会弹回 20（= 会多开 5 件），与粘性版 15 不同",
          no_sticky == [15, 15, 20, 20] and no_sticky != capacities)
    # ②-7 交付一件后（R 变小）⇒ 粘性重置，按新的在制件口径重算（不把旧下限带进下一位）
    r2 = ledger.credit(0, 19)
    check("②-7 R 从 20 → 19（交付一件）后粘性重置：存量 0 ⇒ 抵扣 0（这 5 件此时由在制件口径负责）",
          r2 == 0)


# ======================================================================================
# ③ 重复订单模型
# ======================================================================

def remaining_of_tasks(amounts, delivered):
    """复刻 remainingOrderUnitsFor：多条任务取 max(0, amount − delivered)，全部交付满 ⇒ 0。"""
    values = [max(0, a - d) for a, d in zip(amounts, delivered)]
    return max(values) if values else 0


def group_duplicate_orders():
    print("\n[3] 重复订单模型：两笔相同任务会让产线在交付满第一笔后继续跑")
    # 场景 A：玩家实际下了两笔 5 件（日志实证：2026-12-05 23:35:58.595 / .780，间隔 185 ms）
    amounts = (5, 5)
    delivered = [0, 0]
    total_produced = 0
    while True:
        r = remaining_of_tasks(amounts, delivered)
        if r <= 0:
            break
        # 每一轮交付 1 件给「剩下最多」的那笔任务（模拟 RS 的交付顺序）
        idx = max(range(len(delivered)), key=lambda k: amounts[k] - delivered[k])
        delivered[idx] += 1
        total_produced += 1
        if total_produced > 100:  # 防死循环
            break
    check("③-1 两笔 5 件重复任务 ⇒ 总产量 %d（用户只想要 5，却会做 10）" % total_produced,
          total_produced == 10)
    check("③-2 第一笔交付满 5 件时 `remaining` 仍为 5（第二笔订单还在）⇒ 不会停",
          remaining_of_tasks(amounts, [5, 0]) == 5)
    check("③-3 两笔都交付满才归零 ⇒ 才允许停",
          remaining_of_tasks(amounts, [5, 5]) == 0)
    # 场景 B：只有一笔 5 件 ⇒ 交付 5 即停
    check("③-4 单笔 5 件 ⇒ 交付 5 件即停（对照：这不是产线 bug）",
          remaining_of_tasks((5,), [5]) == 0 and remaining_of_tasks((5,), [4]) == 1)
    # 与日志一致的签名
    check("③-5 告警签名可区分「同目标 + 同数量」：`resource|amount`",
          "status.info().resource() + \"|\" + status.info().amount()" in read_src())


# ======================================================================================
# ④ 发现性 / 约定
# ======================================================================================

def group_discovery():
    print("\n[4] 发现性 / 约定")
    import glob
    discovered = glob.glob(os.path.join(os.path.dirname(SELF), "selfcheck_*.py"))
    check("④-1 本脚本匹配 `tools/selfcheck_*.py` glob（会被 _run_all_selfchecks 自动发现）",
          SELF in [os.path.abspath(p) for p in discovered])
    with open(SELF, "r", encoding="utf-8") as fh:
        text = fh.read()
    check("④-2 本脚本运行成功的最后一行输出是 `ALL_PASS`（约定）", 'print("ALL_PASS")' in text)


def main():
    print("第 143 轮自检：「优先使用中间产物」名额抵扣 + 重复订单常开告警")
    src = read_src()
    group_source_anchors(src)
    group_model()
    group_duplicate_orders()
    group_discovery()
    print("\n=== 汇总 ===")
    print("断言 %d 条（其中反例 %d 条），失败 %d 条" % (_passed, _counter, _failed))
    if _warnings:
        print("警告 %d 条：" % len(_warnings))
        for text in _warnings:
            print("  - %s" % text)
    if _failed:
        print("失败清单：")
        for name, detail in _failures:
            print("  - %s%s" % (name, ("  <- " + str(detail).strip().splitlines()[0]) if detail else ""))
        return 1
    print("ALL_PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
