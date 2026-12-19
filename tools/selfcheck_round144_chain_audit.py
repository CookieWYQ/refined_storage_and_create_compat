#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第 144 轮自检（2026-12-12）：整条合成链端到端审计后修掉的两处「真逻辑错误」。

背景（用户 2026-12-12 的要求）
------------------------------
「你再进行一些检测，再看一下有没有什么逻辑错误。把正一条和成链从头到尾整条都捋一遍，
看有没有什么错误。」

整条链按 8 段走查（下单 → RS 抽料/派发 → 执行器上游缓冲 → 执行仓门控 → 备料 → 推料 →
机器加工/在制流转 → 交付/收尾），发现并修掉两处**明确是错误**的代码路径：

错误 C：取消 / 收尾后的任务仍被当成「活订单」
--------------------------------------------
RS 的原生取消只做两件事（`TaskImpl#cancel`）：状态置 `RETURNING_INTERNAL_STORAGE` + `cancelled=true`，
任务**仍留在 `getStatuses()` 里**，直到内部暂存还回网络、状态走到 `COMPLETED` 才被移除。
本仓此前只筛「挂起」，从不看状态 ⇒ 取消后仍按未完成订单继续起件 / 备料 / 生产；
正常网络下窗口只有几个 work tick，但网络满、暂存还不回去时这条任务可以长期停在 RETURNING
⇒ 本仓会为一条已经取消的订单持续消耗原料。
修法：新增 `isLiveTask(TaskStatus)`（只读状态字段，穷举 switch、无 default），
并在 7 处任务遍历里加过滤：relevantTaskState / hasGoalTask / orderedRecipes /
remainingOrderUnitsFor / computeRemainingOrderUnits / orderDeliveredInFull / deliveredUnitsForRecipe。

错误 D：交付镜像按「插入顺序」淘汰，可能把仍在跑的老任务的已交付量清零
--------------------------------------------------------------------
`AssemblyWatchdog.TASK_DELIVERED` 记录每个任务的已交付件数（= root EXTERNAL 样板的
iterationsReceived 镜像，执行仓的「剩余量」唯一权威读数）。旧实现是普通 HashMap + 512 条软上限，
超限时按**插入顺序**删最老的键 —— 长会话里第 513 个任务一出现，最早创建但**仍在跑**的大订单
读数被清零 ⇒ remaining 回到整单量 ⇒ 超额生产。
修法：① 外层表改成访问顺序 `LinkedHashMap(…, true)`（活跃任务每 tick 被读写，天然留在队尾，
被淘汰的只会是再也不会被读的收尾任务）；② `onTaskTerminated` 显式清掉该任务的镜像键
（任务进入收尾态后不会再被当订单，留着只会占软上限）。

本脚本四条腿
------------
① 源码锚点（正 / 负 / 顺序）：isLiveTask 存在且只排除两个终态、7 个调用点、每个方法内部都有过滤、
   过滤行在 delivered 计算之前；镜像表是访问顺序、onTaskTerminated 先清镜像后走挂起记录；
② 模型复刻：取消后 remaining 归零 vs 旧口径继续按整单量放行（反例自证）；
   正常完成（RETURNING + 已交付满）两种口径都归零（无回归）；
③ 淘汰模型：访问顺序 512 上限下，活跃老任务不被淘汰；旧「插入顺序」模型会淘汰它（反例自证）；
④ 发现性：文件名匹配 selfcheck_*.py；最后一行必须是 ALL_PASS。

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
WATCHDOG = os.path.join(PKG, "support", "AssemblyWatchdog.java")
SELF = os.path.abspath(__file__)

_passed = 0
_failed = 0
_counter = 0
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
        print("  FAIL %s%s" % (name, ("  <- " + detail) if detail else ""))


def read(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def flatten(text):
    return " ".join(text.split())


def method_slice(text, signature, limit=12000):
    """从 signature 处截到下一个方法声明前（够用即可；找不到返回 None）。"""
    idx = text.find(signature)
    if idx < 0:
        return None
    tail = text[idx + len(signature): idx + len(signature) + limit]
    for marker in ("\n    private ", "\n    public ", "\n    protected ", "\n    static ",
                   "\n    @Override", "\n    // ="):
        pos = tail.find(marker)
        if pos > 0:
            tail = tail[:pos]
    return tail


def has_live_filter(method_text):
    return method_text is not None and "isLiveTask(status)" in method_text


chamber = read(CHAMBER)
watchdog = read(WATCHDOG)

print("=" * 78)
print("① 源码锚点：isLiveTask 的判据与 7 个过滤点（第 144 轮 · 错误 C）")
print("=" * 78)

check("锚点: 新增 isLiveTask(TaskStatus) 判据",
      "private static boolean isLiveTask(final TaskStatus status) {" in chamber)
check("锚点: 判据穷举 RS 的 TaskState（READY / EXTRACTING_INITIAL_RESOURCES / RUNNING = 活）",
      "case READY, EXTRACTING_INITIAL_RESOURCES, RUNNING -> true;" in chamber)
check("锚点: RETURNING_INTERNAL_STORAGE / COMPLETED = 非活（取消 / 收尾）",
      "case RETURNING_INTERNAL_STORAGE, COMPLETED -> false;" in chamber)
helper = method_slice(chamber, "private static boolean isLiveTask(final TaskStatus status) {")
check("锚点: 判据没有 default（RS 将来新增状态时编译期报错，而不是被静默当成「非活」）",
      helper is not None and "default" not in helper)
check("锚点: 判据读的是 status.state()（RS 自己的状态字段，不靠猜测）",
      helper is not None and "status.state()" in helper)

FILTER_METHODS = [
    ("relevantTaskState", "private int relevantTaskState() {"),
    ("hasGoalTask", "private boolean hasGoalTask() {"),
    ("orderedRecipes", "private Set<String> orderedRecipes() {"),
    ("remainingOrderUnitsFor", "private long remainingOrderUnitsFor(final String recipeId) {"),
    ("computeRemainingOrderUnits", "private long computeRemainingOrderUnits() {"),
    ("orderDeliveredInFull", "private boolean orderDeliveredInFull() {"),
    ("deliveredUnitsForRecipe", "private long deliveredUnitsForRecipe(final String recipeId) {"),
]
missing = []
for name, sig in FILTER_METHODS:
    body = method_slice(chamber, sig)
    if not has_live_filter(body):
        missing.append(name)
check("锚点: 7 处任务遍历都加了 isLiveTask 过滤（缺一个都会留下取消后的生产窗口）",
      not missing, "缺少过滤: " + ", ".join(missing))
check("锚点: 过滤调用点数量 = 9（7 个既有方法 + 第 144 轮复修的两处子样板遍历）",
      chamber.count("if (!isLiveTask(status)) {") == 9,
      "实际 %d 处" % chamber.count("if (!isLiveTask(status)) {"))

# 顺序：remaining 的「过滤」必须发生在「deliveredAmount」之前，否则取消窗口里仍会先按未完成订单算一次。
remain_body = method_slice(chamber, "private long remainingOrderUnitsFor(final String recipeId) {") or ""
idx_filter = remain_body.find("!isLiveTask(status)")
idx_delivered = remain_body.find("AssemblyWatchdog.deliveredAmount(status)")
check("顺序: remainingOrderUnitsFor 里 isLiveTask 过滤在 deliveredAmount 之前",
      idx_filter >= 0 and idx_delivered >= 0 and idx_filter < idx_delivered)
compute_body = method_slice(chamber, "private long computeRemainingOrderUnits() {") or ""
idx_filter2 = compute_body.find("!isLiveTask(status)")
idx_delivered2 = compute_body.find("AssemblyWatchdog.deliveredAmount(status)")
check("顺序: computeRemainingOrderUnits 里 isLiveTask 过滤在 deliveredAmount 之前",
      idx_filter2 >= 0 and idx_delivered2 >= 0 and idx_filter2 < idx_delivered2)

# 负锚点①：把过滤行从方法体里删掉后，检测函数必须判负（防止「锚点只是字符串存在」）。
detached = remain_body.replace("if (!isLiveTask(status)) {", "").replace(
    "continue; // 已收尾", "continue; // 旧口径")
check("负锚点: 去掉 isLiveTask 过滤行后 has_live_filter 判负",
      has_live_filter(remain_body) and not has_live_filter(detached))

print()
print("=" * 78)
print("② 源码锚点：交付镜像的淘汰口径（第 144 轮 · 错误 D）")
print("=" * 78)

check("锚点: TASK_DELIVERED 外层是访问顺序 LinkedHashMap(…, true)",
      "TASK_DELIVERED = new java.util.LinkedHashMap<>(16, 0.75F, true);" in watchdog)
check("锚点: 镜像仍是「同 (任务, 资源) 取 max」的单调读数",
      "byResource.merge(resource, delivered, Math::max);" in watchdog)
check("锚点: 软上限仍是 512（只改淘汰顺序，不放大内存）",
      "TASK_DELIVERED_LIMIT = 512;" in watchdog)
term_body = method_slice(watchdog, "public static void onTaskTerminated(final UUID taskId) {") or ""
check("锚点: onTaskTerminated 内会清掉该任务的镜像键",
      "TASK_DELIVERED.remove(taskId);" in term_body)
check("顺序: 先清镜像、再走「RECORDS.isEmpty() 就返回」的挂起记录清理"
      "（否则没有挂起记录的任务永远清不到镜像）",
      "TASK_DELIVERED.remove(taskId);" in term_body
      and term_body.find("TASK_DELIVERED.remove(taskId);") < term_body.find("RECORDS.isEmpty()"))
check("负锚点: onTaskTerminated 的「早退」不再同时包含 RECORDS 判空"
      "（旧写法 taskId == null || RECORDS.isEmpty() 会把镜像清理一起跳过）",
      "taskId == null || RECORDS.isEmpty()" not in term_body)


def access_order_evict(keys, access_key, capacity):
    """与访问顺序 LinkedHashMap 同构的极小模型：访问 = 移到队尾；超容 = 删队头。"""
    order = []
    for key in keys:
        if key in order:
            order.remove(key)
        order.append(key)
        while len(order) > capacity:
            order.pop(0)
    if access_key in order:
        order.remove(access_key)
    order.append(access_key)
    return order


def insertion_order_evict(keys, capacity):
    """旧口径模型：普通 HashMap + 插入顺序淘汰（插入时删除最早的键）。"""
    order = []
    for key in keys:
        order.append(key)
        while len(order) > capacity:
            order.pop(0)
    return order


print()
print("=" * 78)
print("③ 模型：取消 / 收尾任务的 remaining 口径 + 镜像淘汰（反例自证）")
print("=" * 78)


def remaining(tasks, live_only):
    """tasks: [(state, ordered, delivered, resource_matches)] → 与 computeRemainingOrderUnits 同构。"""
    best = -1
    for state, ordered, delivered, matches in tasks:
        if not matches:
            continue
        if live_only and state not in ("READY", "EXTRACTING_INITIAL_RESOURCES", "RUNNING"):
            continue
        best = max(best, max(0, ordered - delivered))
    return best


cancel_task = [("RETURNING_INTERNAL_STORAGE", 5, 2, True)]
check("模型: 取消中的任务（RETURNING，已交付 2/5）⇒ 新口径 remaining = -1（无活订单），"
      "旧口径 remaining = 3（会再开 3 件）",
      remaining(cancel_task, True) == -1 and remaining(cancel_task, False) == 3)
done_task = [("RETURNING_INTERNAL_STORAGE", 5, 5, True)]
check("模型: 正常完成（RETURNING 且已交付满 5/5）⇒ 旧口径 remaining=0（已满）；"
      "新口径在循环里先得到 -1（没有活订单），随后由「读得到但无需求 ⇒ NO_ORDER_READABLE」升级为 -2"
      "（= 一件都不放行，与 0 的行为等价）",
      remaining(done_task, True) == -1 and remaining(done_task, False) == 0)
check("锚点: 上述升级确实存在（remainingOrderUnitsFor 末尾的 best < 0L → NO_ORDER_READABLE）"
      "（第 151 轮收紧：本配方无任务命中即无需求，不再被「别的配方有单」拖在 -1）",
      "if (best < 0L) {" in (method_slice(
          chamber, "private long remainingOrderUnitsFor(final String recipeId) {") or "")
      and "return NO_ORDER_READABLE;" in (method_slice(
          chamber, "private long remainingOrderUnitsFor(final String recipeId) {") or ""))
mixed = [("RUNNING", 5, 1, True), ("RETURNING_INTERNAL_STORAGE", 5, 0, True)]
check("模型: 一笔在跑 + 一笔刚取消 ⇒ 新口径只看在跑那笔（remaining=4），旧口径取 max=5（偏大）",
      remaining(mixed, True) == 4 and remaining(mixed, False) == 5)

keys = ["task-%04d" % i for i in range(520)]
lru = access_order_evict(keys, "task-0000", capacity=512)
check("模型: 访问顺序 512 上限 —— 被访问过的老任务 task-0000 仍在表内",
      "task-0000" in lru)
check("模型: 访问顺序 512 上限 —— 真正最久未访问的条目被淘汰（task-0001 已不在）",
      "task-0001" not in lru)
old = insertion_order_evict(keys, capacity=512)
check("模型（反例自证）: 旧的插入顺序 512 上限会把仍在跑的 task-0000 淘汰 ⇒ 交付量清零 ⇒ 超额生产",
      "task-0000" not in old)

print()
print("=" * 78)
print("④ 第 144 轮复修（用户拍板「按照最优方案修复」）：A / B / E / S 四项")
print("=" * 78)

INDEX = os.path.join(PKG, "support", "AssemblyPatternIndex.java")
MIXIN = os.path.join(PKG, "mixin", "RsccTaskDeliveredMixin.java")
ACCESSOR = os.path.join(PKG, "mixin", "accessor", "RsccExternalTaskPatternAccessor.java")
GUARD = os.path.join(PKG, "support", "SequenceMaterialGuard.java")
LIBRARY = os.path.join(PKG, "block", "entity", "SequenceAssemblyExecutorBlockEntity.java")

index_src = read(INDEX)
mixin_src = read(MIXIN)
accessor_src = read(ACCESSOR)
guard_src = read(GUARD)
library_src = read(LIBRARY)
chamber_flat = flatten(chamber)

# ---- A：父订单 / 子样板 ----
check("A-1 新增样板索引 `AssemblyPatternIndex`：登记 / 反查 / 只读",
      "public static void register(" in index_src
      and "public static Set<UUID> patternIdsOf(" in index_src
      and "private static final Map<UUID, String> PATTERN_RECIPE" in index_src)
check("A-2 索引键用 `Pattern#id()`（不是样板物品 getId ⇒ 与 RS 任务里的对象一致）",
      "PATTERN_RECIPE.put(pattern.id(), recipeId);" in index_src)
check("A-3 访问器新增 `originalIterationsToSendToSink`（计划迭代数）",
      '@Accessor("originalIterationsToSendToSink")' in accessor_src
      and "rscc$plannedIterations()" in accessor_src)
check("A-4 mixin 对所有已登记外部样板发布样板级进度（不再只认 root）",
      "AssemblyPatternIndex.isRegistered(pattern.id())" in mixin_src
      and "AssemblyWatchdog.publishPatternProgress(" in mixin_src)
check("A-5 顺序：样板级进度发布发生在 root 过滤 continue 之前（子样板才不会被丢掉）",
      mixin_src.find("publishPatternProgress(") >= 0
      and mixin_src.find("publishPatternProgress(") < mixin_src.find("if (!meta.rscc$isRootPattern())"))
check("A-6 WATCHDOG 新增 `publishPatternProgress` / `patternRemaining` / `patternReceived`"
      "（-1 = 没有数据；已收量只给诊断行）",
      "public static void publishPatternProgress(" in watchdog
      and "public static long patternRemaining(" in watchdog
      and "public static long patternReceived(" in watchdog
      and "return found ? remaining : -1L;" in watchdog)
check("A-6b 容量诊断行的 delivered= 对子样板订单也读真实已收量",
      "AssemblyWatchdog.patternReceived(status.info().id().id(), patternIds)" in chamber)
check("A-7 样板进度镜像也是访问顺序 + 512 软上限 + onTaskTerminated 显式清键",
      "TASK_PATTERN_PROGRESS =" in watchdog
      and "new java.util.LinkedHashMap<>(16, 0.75F, true)" in watchdog
      and "TASK_PATTERN_PROGRESS.remove(taskId);" in watchdog)
check("A-8 样板库把「Pattern 对象 → 配方 id」登记进索引（总样板槽 / 刷新两条路径）",
      "registerPatternRecipeIndex(stack, pattern);" in library_src
      and "AssemblyPatternIndex.register(pattern, recipeId);" in library_src
      and library_src.count("registerPatternRecipeIndex(stack, pattern);") >= 2)
check("A-9 执行仓新增子样板判据 `hasChildPatternOrder` / `childOrderRemainingForRecipe`",
      "private boolean hasChildPatternOrder()" in chamber
      and "private long childOrderRemainingForRecipe(final String recipeId)" in chamber)
check("A-10 hasGoalTask 末尾改走子样板判据（不再无条件 return false）",
      "return hasChildPatternOrder();" in chamber
      and "return false; // 没有任何为本产线下达的活跃订单" not in chamber)
check("A-11 orderedRecipes 末尾按 ownedSteps + 子样板进度补判（父订单也能开闸）",
      "if (childOrderRemainingForRecipe(recipeId) > 0L) {" in chamber
      and "for (final String recipeId : ownedSteps().keySet()) {" in chamber)
check("A-12 remainingOrderUnitsFor 优先用样板级读数（planned − received）",
      "AssemblyWatchdog.patternRemaining(status.info().id().id(), patternIds)" in chamber
      and "best = Math.max(best, childRemaining);" in chamber)

# 模型：子样板的 remaining 只看样板计划/已收，与父任务根产物数量无关。
def child_remaining(planned, received):
    return max(0, planned - received)


def old_root_remaining(parent_amount, delivered):
    return max(0, parent_amount - delivered)


check("A-模型: 父订单 10 件 × 每件要 5 个序列件、已交付 2 个 ⇒ 新口径 remaining=3，"
      "旧口径按父任务 amount=10 算成 10（严重多开）",
      child_remaining(5, 2) == 3 and old_root_remaining(10, 0) == 10)
check("A-模型: 子样板交付满（received=planned）⇒ remaining=0（不会把父任务剩余量误当本产线需求）",
      child_remaining(5, 5) == 0)
check("A-模型: 多笔任务取最大值（与既有「多笔订单取最大」同口径，绝不同时按两笔开件）",
      max(child_remaining(5, 1), child_remaining(3, 0)) == 4)

# ---- B：结束边沿改看 goal + 可读性 ----
check("B-1 新增 `isTaskTableReadable()`（读不到任务表时禁止判定结束）",
      "private boolean isTaskTableReadable()" in chamber)
check("B-2 idleNow 用 goal（本产线订单）而不是 relevant（相关任务超集）",
      "final boolean idleNow = taskTableReadable && (!gate || !goal) && !frozen;" in chamber)
check("B-3 结束边沿改看 goal：`!frozen && gate && busGoalTaskGate && !goal`",
      "final boolean taskEnded = !frozen && gate && busGoalTaskGate && !goal;" in chamber)
check("B-4 「新订单开始」边沿也改用 goal（清掉上一轮推不动证据）",
      "final boolean taskStarted = !frozen && goal && !busGoalTaskGate;" in chamber)
check("B-5 状态翻转条件包含 goal（否则 goal 单独翻转时整个边沿块不会执行）",
      "goal != busGoalTaskGate" in chamber and "busGoalTaskGate = goal;" in chamber)
check("B-6 网络整体空闲（gate true→false）交给「连续确认」分支收尾，不再单次观测即回流",
      "&& gateIdleStreak >= BUS_GATE_END_CONFIRM && !busTaskEndFired" in chamber)


def idle_now(gate, relevant, goal, frozen, readable):
    """与 tickBusScheduler 同构：旧口径看 relevant，新口径看 goal，且不可读 ⇒ 不算空闲。"""
    if not readable:
        return False
    return (not gate or not goal) and not frozen


check("B-模型: 「本产线订单已结束、但还有原料补给任务在跑」(gate=1, relevant=1, goal=0) ⇒ "
      "旧口径 idle=False（永不收尾）、新口径 idle=True（1.5 秒内收尾）",
      idle_now(True, True, False, False, True) is True
      and ((not True or not True) and not False) is False)
check("B-模型: 任务表读不到（网络图重建瞬态）⇒ idle=False（绝不误触发回流）",
      idle_now(False, False, False, False, False) is False)
check("B-模型: 全被挂起（frozen）⇒ idle=False（挂起不当作任务结束）",
      idle_now(False, False, False, True, True) is False)

# ---- E：复用抵扣恒开 ----
reuse_body_144 = method_slice(
    chamber, "private long reuseCreditFor(final String recipeId, final long remaining, final long inFlight) {") or ""
check("E-1 `reuseCreditFor` 不再被复用开关短路（第 144 轮 E 项：抵扣恒开）",
      "if (!RsccIntermediateReusePolicy.reuseIntermediates" not in reuse_body_144
      and "第 144 轮 E 项" in reuse_body_144)
check("E-2 抵扣量仍夹在订单剩余量以内 `Math.min(stock, remaining)`",
      "Math.min(stock, remaining)" in reuse_body_144)
check("E-3 卡死阀仍在（推不动的遗留件不会把订单锁死）",
      "reuseCreditMuteUntilTick.put(" in reuse_body_144 and 'LOGGER.warn("[rscc-reuse]' in reuse_body_144)


def capacity_e(r, i, stock):
    """与 startCapacityForRecipe 同构：R − I − min(stock, R)（抵扣恒开）。"""
    return max(0, r - i - min(stock, r))


check("E-模型: 默认档 R=20、网络遗留可推进件 5 ⇒ 名额 15（旧口径同名场景开 20，差 = 5 件超额）",
      capacity_e(20, 0, 5) == 15 and max(0, 20 - 0) == 20)

# ---- S：挂起任务的 extracting 不算预留 ----
guard_flat = flatten(guard_src)
check("S-1 pendingExtraction 在汇总 extracting 之前跳过被挂起的任务",
      "AssemblyWatchdog.isSuspended(status.info().id().id())" in guard_flat)
idx_susp = guard_src.find("AssemblyWatchdog.isSuspended(status.info().id().id())")
idx_merge = guard_src.find("claims.merge(item.resource(), item.extracting(), Long::sum);")
check("S-2 顺序：挂起过滤在 `claims.merge(...)` 之前（否则预留已经先被加进去了）",
      idx_susp >= 0 and idx_merge > idx_susp)


def pending_extraction(tasks, skip_suspended):
    """tasks: [(suspended, extracting)] → 与 pendingExtraction 同构的预留总量。"""
    total = 0
    for suspended, extracting in tasks:
        if skip_suspended and suspended:
            continue
        total += max(0, extracting)
    return total


check("S-模型: 重复订单第二单被挂起（它预抽 8）⇒ 旧口径预留 8（第一单永远取不到那批料）、"
      "新口径预留 0（挂起任务不会抽取，恢复后重新排队）",
      pending_extraction([(False, 2), (True, 8)], False) == 10
      and pending_extraction([(False, 2), (True, 8)], True) == 2)

print()
print("=" * 78)
print("⑤ 发现性：脚本会被 tools/_run_all_selfchecks.py 收集")
print("=" * 78)

check("发现性: 文件名匹配 tools/selfcheck_*.py",
      os.path.basename(SELF).startswith("selfcheck_") and os.path.basename(SELF).endswith(".py"))
check("发现性: 位于 tools/ 目录下", os.path.dirname(SELF) == os.path.join(ROOT, "tools"))

print()
print("=" * 78)
print("汇总：断言 %d 条，失败 %d 条" % (_counter, _failed))
if _failed:
    for name, detail in _failures:
        print("  - %s %s" % (name, detail))
    print("FAILED")
    sys.exit(1)
print("ALL_PASS")
