#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 151 轮自检：**只下单陀螺仪却产出精密构件** 的根因修复（订单目标口径与判定源）。

现场（用户原话 2026-12-13 / 2026-12-19）
----------------------------------------
「我只开了陀螺仪，从来没有开过精密构件……完全是只合成了陀螺仪」，
但游戏里先出 / 同时出了 `create:precision_mechanism`。服务端日志两次指纹一致：
两条配方（`simulated:sequenced_assembly/gyroscopic_mechanism` 与
`create:sequenced_assembly/precision_mechanism`）的 `[rscc-assembly] capacity` 诊断行
`remaining` / `delivered` **逐刻完全相同**（如 12-19 12:46:04 两条都是 `remaining=2 delivered=8`；
12-13 11:23:35 两条都是 `remaining=10 delivered=8`）—— 说明精密构件的「订单量」不是它自己的单，
而是从陀螺仪任务上读来的。

根因（三处叠加，全部在第 151 轮修掉）
------------------------------------
A. `taskTouches(status, targets)` 除了根目标 `status.info().resource()`，还扫描 `status.items()`
   （任务的输入料 / 在制件 / 库存 / 子样板物品）。只下陀螺仪时，陀螺仪任务正在处理的
   `create:cogwheel` / `create:shaft` 恰好是精密构件 resultPool 里的废料 ⇒ 精密构件被判成「有单」。
B. `orderedRecipes` 与 `recipeGoalItems` 的目标集 = 过渡件 + **完整 resultPool**，没有像
   `computeGoalItems` / `conservativeGoalItems` 那样剔掉「投入物 / 起步原料」
   （`inputCategoryItems() ∪ startIngredients()`）。结果池里 cogwheel / shaft / large_cogwheel /
   golden_sheet 同时是本仓另一步的投入物。
C. `remainingOrderUnitsFor` 末尾守卫 `if (best < 0L && !hasGoalTask())`：多配方仓里只要**别的配方**
   有单（`hasGoalTask() == true`），本配方「没有任何任务命中」就只能返回 `-1`（判不出来）
   ⇒ `startCapacityForRecipe` 给「无在制 ⇒ 保守放 1 件」⇒ 精密构件仍会拉金板、开 1 件、
   甚至凭机器排队抢占共享工位（`machine_reserved_by=create:sequenced_assembly/precision_mechanism`，
   12-13 / 12-19 日志里共 66+ 次）。

修法（只改 `SequenceExecutionChamberBlockEntity.java`）
------------------------------------------------------
1. `taskTouches` 改为**只看根目标**（与 `hasGoalTask()` 严格同源）；原「根目标或 items」语义另立
   `taskMentions`，**只**给 `computeOrderStartTimeFor` 用（保住父订单 / 子样板订单的排队先后）。
2. 新增 `orderGoalItems(...)` = 过渡件 + 产物 −（`inputCategoryItems()` ∪ `startIngredients()`）；
   `orderedRecipes` / `remainingOrderUnitsFor` / `deliveredUnitsForRecipe` / `computeOrderStartTimeFor`
   全部改用它；`recipeGoalItems` 保留给 `settledResultItems`（④ 未交付成品件要数废料成品，不能剔投入侧）。
3. `remainingOrderUnitsFor` 末尾守卫去掉 `!hasGoalTask()`：本配方无任何活跃任务命中 = 读得到、
   但没有需求（`NO_ORDER_READABLE = -2`）⇒ 名额 0；真正「判不出来」的分支（无网络 / 无组件 /
   配方解析不出 / 目标集为空）仍在前面提前返回 `-1`，保持「判不出来绝不断供」。

本脚本做三件事
--------------
① 源码锚点：三处修法各自唯一、且没有把宽口径留在「有没有单 / 还差几件」路径上；
② 反例模型：用两条配方的真实结果池 / 步骤投入物复刻 12-19 现场，证明旧口径复现
   「两条配方 R/D 相同 + 精密构件开工抢机器」，新口径下只有陀螺仪有单、精密构件名额 0、机器不被占；
③ 回归保护：真下精密构件单 / 补给类任务（cogwheel、large_cogwheel）/ 无订单 / 共享废料
   （andesite_alloy，记为已知残余风险）逐条钉死预期。
"""
import io
import math
import os
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src", "main", "java", "cretae", "cookiewyq", "rs_create_compat")
CHAMBER = os.path.join(SRC, "block", "entity", "SequenceExecutionChamberBlockEntity.java")

FAILURES = []
CHECKS = [0]


def read(path):
    with io.open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def body(text, start, end):
    begin = text.index(start)
    return text[begin:text.index(end, begin)]


def check(name, ok, detail=""):
    CHECKS[0] += 1
    if not ok:
        FAILURES.append("%s %s" % (name, ("-> " + detail) if detail else ""))
    print("%s %s%s" % ("PASS" if ok else "FAIL", name, (" | " + detail) if detail else ""))


def section(title):
    print()
    print("=" * 78)
    print(title)
    print("=" * 78)


chamber = read(CHAMBER)

# ---------------------------------------------------------------- ① 源码锚点
section("① 源码锚点：三处修法")

task_touches = body(
    chamber,
    "private static boolean taskTouches(final TaskStatus status, final Set<Item> targets) {",
    "private static boolean taskMentions(",
)
check("A-1 taskTouches 只认任务根目标 status.info().resource()（第 151 轮根因修复）",
      "status.info().resource()" in task_touches and "targets.contains(item.item())" in task_touches)
check("A-2 taskTouches 不再扫描 status.items()（输入料 / 在制件不再让别的配方被判成有单）",
      "status.items()" not in task_touches)

task_mentions = body(
    chamber,
    "private static boolean taskMentions(final TaskStatus status, final Set<Item> targets) {",
    "private boolean recipeOrdered(final String recipeId) {",
)
check("A-3 新增 taskMentions：根目标或 items 的宽口径，只服务排队先后",
      "taskTouches(status, targets)" in task_mentions and "status.items()" in task_mentions)

order_goal = body(
    chamber,
    "private Set<Item> orderGoalItems(final SequencedAssemblyRecipe recipe) {",
    "private Set<Item> orderGoalItems(final String recipeId) {",
)
check("B-1 新增 orderGoalItems(recipe)：过渡件 + 结果池全部非空产物",
      "recipe.getTransitionalItem()" in order_goal and "recipe.resultPool" in order_goal)
check("B-2 orderGoalItems 把投入侧剔掉（与 computeGoalItems / conservativeGoalItems 同一口径）",
      "inputCategoryItems()" in order_goal and "startIngredients()" in order_goal
      and "targets.removeAll(inputSide);" in order_goal)
check("B-3 orderGoalItems(recipeId) 入口按配方 id 解析，解析不出 ⇒ 空集",
      "assemblyById(level, recipeId)" in body(
          chamber,
          "private Set<Item> orderGoalItems(final String recipeId) {",
          "private Set<Item> recipeGoalItems(final String recipeId) {"))

ordered = body(chamber, "private Set<String> orderedRecipes() {", "private static boolean taskTouches(")
check("B-4 orderedRecipes 的目标集改用 orderGoalItems(recipe)（不再自己拼 resultPool）",
      "orderGoalItems(recipe)" in ordered and "recipe.resultPool" not in ordered)
check("B-5 orderedRecipes 仍要求根目标 / 子样板进度（不新造第二套「有没有订单」口径）",
      "taskTouches(status, entry.getValue())" in ordered
      and "childOrderRemainingForRecipe(recipeId) > 0L" in ordered)

remaining = body(
    chamber,
    "private long remainingOrderUnitsFor(final String recipeId) {",
    "private long deliveredUnitsForRecipe(final String recipeId) {",
)
check("B-6 remainingOrderUnitsFor 的目标集改用 orderGoalItems(recipeId)",
      "orderGoalItems(recipeId)" in remaining and "recipeGoalItems(recipeId)" not in remaining)
check("B-7 remainingOrderUnitsFor 的订单判定用严格 taskTouches（根目标），不用 taskMentions",
      "taskTouches(status, targets)" in remaining and "taskMentions(" not in remaining)
check("C-1 末尾守卫改为 if (best < 0L) ⇒ 本配方无任务命中即 NO_ORDER_READABLE（-2）",
      "if (best < 0L) {" in remaining and "return NO_ORDER_READABLE;" in remaining
      and "!hasGoalTask()" not in remaining)
check("C-2 真正「判不出来」的分支仍提前返回 -1（无网络 / 无组件 / 配方解析不出 / 目标集空）",
      remaining.count("return -1L;") >= 4)

delivered = body(
    chamber,
    "private long deliveredUnitsForRecipe(final String recipeId) {",
    "private Set<Item> orderGoalItems(final SequencedAssemblyRecipe recipe) {",
)
check("B-8 诊断读数 deliveredUnitsForRecipe 与订单口径同源（orderGoalItems + taskTouches）",
      "orderGoalItems(recipeId)" in delivered and "taskTouches(status, targets)" in delivered)

start_t = body(
    chamber,
    "private long computeOrderStartTimeFor(final String recipeId) {",
    "private void traceMachineQueueSkip(",
)
check("A-4 排队先后 computeOrderStartTimeFor 用 orderGoalItems + taskMentions（宽口径保子样板订单）",
      "orderGoalItems(recipeId)" in start_t and "taskMentions(status, targets)" in start_t
      and "taskTouches(status, targets)" not in start_t)

recipe_goal = body(
    chamber,
    "private Set<Item> recipeGoalItems(final String recipeId) {",
    "private Set<String> startIngredientRecipes(",
)
check("D-1 recipeGoalItems 保留给 ④ 未交付成品件统计（仍含完整 resultPool，不剔投入侧）",
      "recipe.resultPool" in recipe_goal and "removeAll" not in recipe_goal)
settled = body(chamber, "private Set<Item> settledResultItems(final String recipeId) {",
               "private static long countSettledIn(")
check("D-2 settledResultItems 仍走 recipeGoalItems(recipeId)（④ 不能漏数废料成品）",
      "recipeGoalItems(recipeId)" in settled)
goal_items = body(chamber, "private Set<Item> computeGoalItems(final Level level) {",
                  "private Set<Item> conservativeGoalItems() {")
check("D-3 computeGoalItems 的投入侧剔除未被改动（整仓开闸口径不变）",
      "inputSide.addAll(startIngredients());" in goal_items and "items.removeAll(inputSide);" in goal_items)


# ---------------------------------------------------------------- ② 反例模型
section("② 反例模型：复刻 2026-12-19 现场（只下单陀螺仪）")

# 真实配方数据（Create 6.0.10 / Create Simulated 1.3.3 的 sequenced_assembly JSON）
PRECISION = {
    "id": "create:sequenced_assembly/precision_mechanism",
    "transitional": "create:incomplete_precision_mechanism",
    "results": ["create:precision_mechanism", "create:golden_sheet", "create:andesite_alloy",
                "create:cogwheel", "minecraft:gold_nugget", "create:shaft",
                "create:crushed_raw_gold", "minecraft:iron_ingot", "minecraft:clock"],
    "inputs": ["create:golden_sheet", "create:cogwheel", "create:large_cogwheel",
               "minecraft:iron_nugget"],
    "start": "create:golden_sheet",
}
GYRO = {
    "id": "simulated:sequenced_assembly/gyroscopic_mechanism",
    "transitional": "simulated:incomplete_gyroscopic_mechanism",
    "results": ["simulated:gyroscopic_mechanism", "create:iron_sheet", "create:andesite_alloy",
                "create:brass_nugget", "create:crushed_raw_iron", "minecraft:compass"],
    "inputs": ["create:iron_sheet", "create:cogwheel", "create:shaft", "create:brass_nugget"],
    "start": "create:iron_sheet",
}
RECIPES = [PRECISION, GYRO]
INPUT_SIDE = set()
for _r in RECIPES:
    INPUT_SIDE.update(_r["inputs"])
    INPUT_SIDE.add(_r["start"])

# 两条配方的「投入侧」确实互相咬合 —— 这是 bug 的土壤，必须钉死
check("模型前提: 陀螺仪的步骤投入物 cogwheel / shaft 恰好是精密构件结果池里的废料",
      "create:cogwheel" in GYRO["inputs"] and "create:cogwheel" in PRECISION["results"]
      and "create:shaft" in GYRO["inputs"] and "create:shaft" in PRECISION["results"])
check("模型前提: 两条配方的起步原料（金板 / 铁板）都同时出现在自己的结果池里 ⇒ 补给类任务会命中旧目标集",
      "create:golden_sheet" in PRECISION["inputs"] and "create:golden_sheet" in PRECISION["results"]
      and "create:iron_sheet" in GYRO["inputs"] and "create:iron_sheet" in GYRO["results"])
check("模型前提: 精密构件的步骤投入物 large_cogwheel 不在任何配方的结果池里（只有 results 才污染旧目标集）",
      "create:large_cogwheel" in PRECISION["inputs"]
      and "create:large_cogwheel" not in PRECISION["results"]
      and "create:large_cogwheel" not in GYRO["results"])


def old_goals(recipe):
    """旧口径：过渡件 + 完整 resultPool（不剔投入侧）。"""
    return {recipe["transitional"]} | set(recipe["results"])


def new_goals(recipe):
    """新口径：orderGoalItems = 过渡件 + 产物 − （本仓输入类 ∪ 起步原料）。"""
    return old_goals(recipe) - INPUT_SIDE


def old_ordered(task, recipes=RECIPES):
    """旧口径 orderedRecipes/remaining：根目标或 status.items() 命中旧目标集。"""
    hit = set()
    for r in recipes:
        g = old_goals(r)
        if task["root"] in g or any(i in g for i in task["items"]):
            hit.add(r["id"])
    return hit


def new_ordered(task, recipes=RECIPES):
    """新口径：只看根目标（taskTouches）；不扫描 items。"""
    return {r["id"] for r in recipes if task["root"] in new_goals(r)}


NO_ORDER_READABLE = -2


def old_remaining(task, recipe, ordered):
    """旧口径 remainingOrderUnitsFor：有单 ⇒ max(0, amount - delivered)；无单且仓里有单 ⇒ -1。"""
    if recipe["id"] in ordered:
        return max(0, task["amount"] - task["delivered"])
    return -1 if ordered else NO_ORDER_READABLE


def new_remaining(task, recipe, ordered):
    """新口径：有单 ⇒ max(0, amount - delivered)；无单 ⇒ -2（读得到、但没有需求）。"""
    if recipe["id"] in ordered:
        return max(0, task["amount"] - task["delivered"])
    return NO_ORDER_READABLE


def capacity(remaining, inflight):
    """与 startCapacityForRecipe 同构：-2 ⇒ 0；-1 ⇒ 无在制保守 1；否则 R − inflight。"""
    if remaining == NO_ORDER_READABLE:
        return 0
    if remaining < 0:
        return 1 if inflight <= 0 else 0
    return max(0, remaining - inflight)


def reserved(remains, starts, inflights, machines=10):
    """与 computeMachineReservedRecipe 同构（只看有单 + 有空可开的配方；份额释放）。"""
    cands = [r["id"] for r in RECIPES
             if remains[r["id"]] > 0 and capacity(remains[r["id"]], inflights.get(r["id"], 0)) > 0]
    if len(cands) < 2:
        return None, cands
    def key(rid):
        s = starts.get(rid, -1)
        return (10 ** 18 if s < 0 else s, rid)
    win = min(cands, key=key)
    share = max(1, math.ceil(machines / len(cands)))
    if inflights.get(win, 0) >= share:
        return None, cands
    return win, cands


# 现场 A：只下 10 件陀螺仪，已交付 8 件；任务在制列表里有 cogwheel / shaft（处理陀螺仪步骤中）
taskA = {
    "root": "simulated:gyroscopic_mechanism", "amount": 10, "delivered": 8,
    "items": ["simulated:incomplete_gyroscopic_mechanism", "create:cogwheel",
              "create:shaft", "create:brass_nugget", "create:iron_sheet"],
    "start": 1000,
}
old_o = old_ordered(taskA)
new_o = new_ordered(taskA)
check("现场A-旧: 只下陀螺仪 ⇒ 精密构件也被判成有单（cogwheel / shaft 在 items 里命中结果池）",
      old_o == {PRECISION["id"], GYRO["id"]}, str(old_o))
check("现场A-新: 只下陀螺仪 ⇒ 只有陀螺仪有单，精密构件不再有单",
      new_o == {GYRO["id"]}, str(new_o))
old_r = {r["id"]: old_remaining(taskA, r, old_o) for r in RECIPES}
new_r = {r["id"]: new_remaining(taskA, r, new_o) for r in RECIPES}
check("现场A-旧: 两条配方 remaining 相同（2 / 2）—— 复现日志里 R/D 逐刻相同的指纹",
      old_r[PRECISION["id"]] == 2 and old_r[GYRO["id"]] == 2, str(old_r))
check("现场A-新: 精密构件 remaining=-2（读得到、但没有需求），陀螺仪 remaining=2",
      new_r[PRECISION["id"]] == NO_ORDER_READABLE and new_r[GYRO["id"]] == 2, str(new_r))
old_cap = {r["id"]: capacity(old_r[r["id"]], 0) for r in RECIPES}
new_cap = {r["id"]: capacity(new_r[r["id"]], 0) for r in RECIPES}
check("现场A-旧: 精密构件拿到名额 2 ⇒ 会拉金板开工（用户看到的「只下陀螺仪却出精密构件」）",
      old_cap[PRECISION["id"]] == 2, str(old_cap))
check("现场A-新: 精密构件名额 0（不拉金板、不开工），陀螺仪名额 2",
      new_cap[PRECISION["id"]] == 0 and new_cap[GYRO["id"]] == 2, str(new_cap))

# 机器预约：两条都被判有单 ⇒ 精密构件单号字典序更小 ⇒ 赢家 = 精密构件 ⇒ 陀螺仪被 machine_reserved_by 挡
starts = {PRECISION["id"]: 900, GYRO["id"]: 1000}  # 旧口径下精密构件从「items 命中」也算出起点
win_old, cand_old = reserved(old_r, starts, {})
win_new, cand_new = reserved(new_r, starts, {})
check("现场A-旧: 两条都算有单 ⇒ 精密构件抢到机器预留 ⇒ 陀螺仪拿不到工位（machine_reserved_by）",
      cand_old == [PRECISION["id"], GYRO["id"]] and win_old == PRECISION["id"],
      "cands=%s win=%s" % (cand_old, win_old))
check("现场A-新: 只有陀螺仪候选（contenders<2）⇒ 机器不预留 ⇒ 陀螺仪不再被精密构件挡",
      cand_new == [GYRO["id"]] and win_new is None, "cands=%s win=%s" % (cand_new, win_new))


# 现场 B：网络里出现 1× / 2× 的补给类任务（cogwheel / golden_sheet）—— 12-19 日志里成片出现
for root, name in (("create:cogwheel", "cogwheel"), ("create:golden_sheet", "golden_sheet")):
    task = {"root": root, "amount": 2, "delivered": 0, "items": [root], "start": 2000}
    check("现场B-旧: 补给任务 %s ×2 ⇒ 精密构件被判有单（结果池废料 / 起步原料命中）" % name,
          PRECISION["id"] in old_ordered(task), str(old_ordered(task)))
    check("现场B-新: 补给任务 %s ×2 ⇒ 两条配方都不算有单（它是投入侧，不是订单）" % name,
          new_ordered(task) == set(), str(new_ordered(task)))
taskLC = {"root": "create:large_cogwheel", "amount": 1, "delivered": 0,
          "items": ["create:large_cogwheel"], "start": 2100}
check("现场B-新: 补给任务 large_cogwheel ×1 ⇒ 两条配方都不算有单（旧口径本来也命不中结果池）",
      new_ordered(taskLC) == set() and old_ordered(taskLC) == set(), str(new_ordered(taskLC)))

# 回归：真下精密构件单 ⇒ 只有精密构件有单（哪怕 items 里带着陀螺仪的投入物）
taskP = {"root": "create:precision_mechanism", "amount": 5, "delivered": 1,
         "items": ["create:incomplete_precision_mechanism", "create:cogwheel",
                   "create:large_cogwheel", "create:golden_sheet"], "start": 3000}
check("回归: 真下精密构件单 ⇒ 新口径只有精密构件有单",
      new_ordered(taskP) == {PRECISION["id"]}, str(new_ordered(taskP)))
check("回归: 精密构件单下 remaining=4、名额=4（正常生产不被误伤）",
      new_remaining(taskP, PRECISION, new_ordered(taskP)) == 4
      and capacity(4, 0) == 4)
check("回归: 精密构件单期间陀螺仪不被判有单（不反向串单）",
      GYRO["id"] not in new_ordered(taskP))

# 回归：只有一条配方有单时，remaining 与旧口径等价（单配方仓行为逐字不变）
taskG1 = {"root": "simulated:gyroscopic_mechanism", "amount": 3, "delivered": 1,
          "items": ["simulated:incomplete_gyroscopic_mechanism"], "start": 4000}
single_old = {GYRO["id"]: old_remaining(taskG1, GYRO, {GYRO["id"]}),
              PRECISION["id"]: old_remaining(taskG1, PRECISION, {GYRO["id"]})}
single_new = {GYRO["id"]: new_remaining(taskG1, GYRO, new_ordered(taskG1)),
              PRECISION["id"]: new_remaining(taskG1, PRECISION, new_ordered(taskG1))}
check("回归: 单配方有单时 remaining 与旧口径等价（陀螺仪 2/2）；差别只在无单配方的 -1 → -2",
      single_old[GYRO["id"]] == single_new[GYRO["id"]] == 2
      and single_old[PRECISION["id"]] == -1 and single_new[PRECISION["id"]] == -2,
      "old=%s new=%s" % (single_old, single_new))

# 无订单
check("回归: 一条任务都没有 ⇒ 两条配方 remaining=-2 ⇒ 名额 0（不抖动着开工）",
      capacity(NO_ORDER_READABLE, 0) == 0 and capacity(NO_ORDER_READABLE, 3) == 0)
check("回归: 真正判不出来（-1）仍走保守下限「无在制 ⇒ 1 件」",
      capacity(-1, 0) == 1 and capacity(-1, 2) == 0)

# 已知残余风险：andesite_alloy 是两条配方共享的废料、又不是任何一步的投入物 ⇒ 以它为目标的任务
# 仍会同时命中两条配方。12-19 日志里没有出现过以它为目标的 RS 任务（已 grep 核实），记在这里不假装没有。
taskShared = {"root": "create:andesite_alloy", "amount": 4, "delivered": 0,
              "items": ["create:andesite_alloy"], "start": 5000}
check("已知残余风险（文档化，不判负）: andesite_alloy 类共享废料任务仍同时命中两条配方",
      new_ordered(taskShared) == {PRECISION["id"], GYRO["id"]}, str(new_ordered(taskShared)))


# ---------------------------------------------------------------- 汇总
print()
print("=" * 78)
if FAILURES:
    print("FAILED %d / %d" % (len(FAILURES), CHECKS[0]))
    for f in FAILURES:
        print("  - " + f)
    sys.exit(1)
print("ALL PASS (%d checks)" % CHECKS[0])
