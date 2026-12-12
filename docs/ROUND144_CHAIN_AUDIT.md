# 第 144 轮：整条合成链端到端审计（2026-12-12）

> 触发：用户 2026-12-12 00:04 的原话 ——「你再进行一些检测，再看一下有没有什么逻辑错误。
> 把正一条和成链从头到尾整条都捋一遍，看有没有什么错误。」
>
> 本轮**不改设计、不 bump 版本、不构建 jar、不部署**：只做「整链逐段审计 + 修掉两处明确是错误的
> 代码路径 + 把其余发现按影响排序写清楚（含未修原因）」。
>
> **2026-12-12 00:43 复修**：用户拍板「肯定啊，按照最优方案修复」⇒ 144-A / 144-B / 144-E / 144-S
> 已按最优方案落地（不改其它未列项），完整实现与验证见 **§六**；§一～§五保留审计当时的原始记录。

---

## 一、整条链的 8 段（本轮走查的标的）

以 `create:sequenced_assembly/precision_mechanism`（5 loops / 15 步 / 3 种 deploying 投入物交替、
主产物 120% + 8 种概率废料）与 `create:sequenced_assembly/sturdy_sheet`（3 步、过渡件无组件）为样本。

| # | 段 | 关键实现 | 本轮的结论 |
|---|---|---|---|
| S0 | 下单 | RS 终端 → `CraftingCalculator` → `TaskImpl`（EXTERNAL 根样板） | 样板 inputs = **一次完整合成**的全部输入（`collectInputs`：主原料只算一次、步输入 × loops × 重复、候选组算一份）；iterations = 订单件数 |
| S1 | 抽料 / 派发 | `TaskImpl` 先把整单输入抽进任务内部暂存，再按迭代把**一次迭代的输入** `accept` 给执行器 | 每轮 `iterationsToSendToSink--` 只在 sink 接受之后，因此 sink 拒收时 RS 会保留并重试（不吞料） |
| S2 | 执行器上游缓冲 | `SequenceAssemblyExecutorBlockEntity#accept`：SIMULATE 整批复演、EXECUTE **恒 ACCEPTED** 只写缓冲，`doWork` 每 tick drain 回网络 | 「EXECUTE 非 ACCEPTED = RS 吞料」这条边被堵死；缓冲 9+9 格 / 64 000+64 000 mB，硬上限之外落世界并记 error（不交还 RS） |
| S3 | 执行仓门控 | `tickBusScheduler`：`gate`（网络有任务）→ `relevant`（与本仓产线相关）→ `goal`（有人为本产线**产物 / 在制件**下单）→ `busConfigGate` + `frozen` | 默认 10 tick 复查；挂起 / 继续由 `suspendEpoch` 做到当 tick 生效 |
| S4 | 备料 | `fillInternalForBus`：类别目标（`BUS_TARGET_BATCHES=1`）→ 起步原料按「R − inFlight(− 复用抵扣)」夹量 → `SequenceMaterialGuard` 预留夹量 → `pullItem/pullFluid` 网络 → 仓内 | 目标量是「1 份/类别」的补缺口模型，不是囤一大批；预留只扣 `extracting`（单调收敛，不活锁） |
| S5 | 推料 | 输出总线 `RsccChamberExportStrategy`：从**仓内**按类别取料 → 逐工位断言（`stationAcceptsPush` / 一次一份 / 步骤专用投入物只给机械手 / 被外来件占位就不推） → 推给机器 | 抽取层只按物品匹配（不要求过滤项步序 == 件步序），因此「同一台机器连续做多个步」推得动；「冲压一次就回去」那条旧机制已被移除 |
| S6 | 加工与在制流转 | 机器推进步序 → 输入总线回收（`RsccChamberImportStrategy`；成品 / 废料 / 过渡件按步判定）→ 跨阶段直接交接（不经网络，先 SIMULATE 再抽 + 余量还回） | 收回侧与推料侧共用 `SequenceMaterialGuard.judgeStep`，两侧结论互补；未发现复制路径 |
| S7 | 交付与收尾 | 成品入网 → RS `afterInsert` 减 `expectedOutputs` → `iterationsReceived` → `RsccTaskDeliveredMixin` 镜像 → 执行仓 remaining / 停止；任务结束边沿 `flushResidualInputs` + 在制登记表收尾 | 停止判据 = 每任务 `ordered − delivered`；正常完成 / 取消 / 挂起三条边沿各有一套收尾 |

**负结论（本轮逐条核对过、未发现问题的）**：
交付镜像本身是「按任务、按资源、取 max」的单调读数；概率配方「失败才补发」的公式不会自我放大；
跨阶段直接交接不会复制 / 销毁；收回路径（仓内 / 机器 / 流体 / 留驻窗口）都是
「SIMULATE 夹量 → 按实际量抽取 → 插入 → 差额原样还回」；网络满时一律整格不动（不搬一半）；
重复任务（同 resource+amount）会各算一笔订单（代码按任务分别算 remaining，`max` 不求和）。

---

## 二、本轮修掉的两处真逻辑错误

### 错误 C：取消 / 收尾后的任务仍被当成「活订单」

**机制**：玩家在监视器里按原生「取消」时，RS 只做两件事（`TaskImpl#cancel`）：
状态置 `RETURNING_INTERNAL_STORAGE` + `cancelled = true`；任务**仍留在 `getStatuses()` 里**，
直到内部暂存还回网络、状态走到 `COMPLETED` 才被移除。本仓此前所有任务遍历只筛「挂起」，
**从不看 `TaskStatus.state()`**（全仓只有看门狗用 `TaskState`），于是：

- 取消后的那段时间（正常网络下几个 work tick，默认 ≤ 9 tick）本仓仍按未完成订单继续起件 / 备料 / 生产；
- 若网络满、RS 的内部暂存还不回去，这条任务可以**长期停在 RETURNING** ⇒ 本仓为一条已取消的订单
  持续消耗原料，直到内部暂存终于还完（或玩家手动拆线）。

**修法**（`SequenceExecutionChamberBlockEntity`）：新增唯一判据
`isLiveTask(TaskStatus)`（只读 `status.state()`；穷举 switch、**无 default** —— RS 将来新增状态时
编译期就会报错，而不是被静默当成「非活」），只把 `READY / EXTRACTING_INITIAL_RESOURCES / RUNNING`
视为活任务，并在 7 处任务遍历加过滤：
`relevantTaskState` / `hasGoalTask` / `orderedRecipes` / `remainingOrderUnitsFor` /
`computeRemainingOrderUnits` / `orderDeliveredInFull` / `deliveredUnitsForRecipe`。

**为什么不会把正常完成弄坏**：正常完成的任务也已交付满；把它从「订单」里排除后
`remainingOrderUnitsFor` 在循环里得到 -1，紧接着既有的「读得到、但没有需求 ⇒ `NO_ORDER_READABLE`」
升级把它变成「一件都不放行」（与原来的 0 行为等价，只是提前一两个 work tick 收尾）。

### 错误 D：交付镜像按「插入顺序」淘汰，可能把仍在跑的老任务的已交付量清零

**机制**：`AssemblyWatchdog.TASK_DELIVERED` 存每个任务的已交付件数（= root EXTERNAL 样板的
`iterationsReceived` 镜像，执行仓「剩余量」的唯一权威读数）。旧实现是普通 `HashMap` + 512 条软上限，
超限时**按插入顺序**删最老的键。长会话里第 513 个任务一出现，最早创建但**仍在跑**的大订单读数被清零
⇒ `publishedTaskDelivered` 返回 0 ⇒ remaining 回到整单量 ⇒ 执行仓重新开满名额 ⇒ **超额生产**
（且与第 143 轮的重复订单问题叠加时更明显）。

**修法**（`AssemblyWatchdog`）：
1. 外层表改成**访问顺序** `LinkedHashMap(16, 0.75F, true)`：活跃任务每 tick 都被
   `computeIfAbsent` / `merge` 访问，天然留在队尾；被淘汰的只会是已经收尾、再也不会被读的任务；
2. `onTaskTerminated` 显式清掉该任务的镜像键（任务进入收尾态后不会再被当订单，留着只占软上限）；
   注意把清理放在 `RECORDS.isEmpty()` 早退**之前**（旧写法会把没有挂起记录的任务的镜像清理一起跳过）。

---

## 三、发现但本轮**未修**的问题（按影响排序，全部如实写明原因）

> **2026-12-12 复修状态**：144-A / 144-B / 144-E / 144-S 已在 §六按最优方案修复；
> 下表保留审计当时的原始记录（未修原因现在只对其余编号有效）。

> 这些都需要产品拍板或实机取证，本轮刻意不改。编号沿用本报告。

| # | 严重度 | 问题 | 机制 / 证据 | 建议 |
|---|---|---|---|---|
| 144-A | **高（功能缺口）** | **序列装配件被当作其它配方的原料（父订单 / 子样板）时，BUS 模式下整条产线不会开工** | RS 的 `CraftingTree` 会把本模组的 EXTERNAL 样板选为**子样板**并把每轮输入 accept 给执行器、drain 进网络；但本仓「有单」判据 `hasGoalTask()` 只看 `status.info().resource()`（任务**根产物**）是否落在本仓产物集合。父订单的根产物是上层物品 ⇒ `goal=false` ⇒ `isAutoCraftingEnabled()=false` ⇒ 备料 / 推料整条短路。父任务于是永远停在 RUNNING（输入堆在网络里），直到玩家取消。FACE 模式因为没有订单闸门反而"能跑"（但 FACE 另有已知缺陷）。**日志里没有出现过这种订单，所以不是用户当前现场的直接解释** | 需要产品决策：①文档明确「只支持直接下单序列装配产物」；或 ②读 RS 的 pattern 级 `iterationsReceived` / `scheduled` 做子样板识别（需要扩 mixin 暴露「哪些外部样板是本模组的」），并把 remaining 改成按样板迭代数而不是父任务 amount。**不建议**用「related 即算有单」的宽松判据（会把「定量保持器维持金板」重新变成误开工） |
| 144-B | 中高 | **任务结束边沿被「相关但非本产线订单」的任务挡住 ⇒ 残留不回流、死件不清** | `taskEnded` 的判据用 `relevant`（超集：包含输入类 / 起步原料），而 `idleNow = (!gate || !relevant)`。于是「本产线订单已结束，但网络里还有一条为**原料**（如金板）供料 / 维持库存的任务」时 `gate=true、relevant=true` ⇒ 永不触发结束边沿 ⇒ `flushResidualInputs` 不跑、`busTaskEndFired` 不置位 ⇒ `clearDeadStationPieces` 直接返回。若那条供应任务长期不结束（卡在 EXTRACTING / 定量保持器反复补），机器 / 置物台上的残留会一直无人回收，可能占死加工位 | 结束边沿改用 `goal`（本产线产物）而不是 `relevant` 判空闲；同时给「翻转分支」加与 `BUS_GATE_END_CONFIRM` 一致的连续确认（现在翻转是单次观测即触发，见 144-F）。**需要拍板**：`flushResidualInputs` 在别的任务在跑时提前回流是否可接受（物品不销毁、只会被重新备料） |
| 144-E | 中 | **「优先使用中间产物」的抵扣只在开关 ON 时生效；默认档（OFF）仍可能因网络里的遗留过渡件多开** | 中间产物类别在**有活跃订单**时本来就会参与备料（`categoryOwned` 只要求 `recipeOrdered`），这与复用开关无关；而「可推进的网络过渡件」只在 `reuseCreditFor`（开关 ON 分支）里从名额扣掉。默认档下这些件被拉来加工时也会占在制件数，但名额闸门在它们被拉走前的那几个节拍已经放行了新的起步原料 ⇒ 多开约 `ceil(R/2)` 件（有遗留件时），且与第 143 轮修的是同一机制 | 产品决策：把「可推进的网络过渡件」**无条件**计入在制（复用抵扣恒开），或把 OFF 语义改成「不拉遗留中间产物」（但会与「当前在制那件必须能推进」冲突，需要更细的归属判据）。改动会改变默认档行为，因此本轮未动 |
| 144-F | 中 | **结束边沿在「gate/relevant 翻转」的第一次观测就触发（没有连续确认）** | `gateIdleStreak` 的 3 次确认只用于后面的 `idleNow` 收尾分支；翻转分支（`taskEnded`）单次观测即 `flushResidualInputs`。RS 网络图重建 / 自动合成组件瞬时空会让 gate 闪一下 false ⇒ 本仓把仓内输入类 / 过渡件提前写回网络（物品不丢，但产生搬运抖动、可能推迟一步） | 翻转分支也要求连续 K 次观测一致；**但这与用户「门控一翻转同一 tick 内先停备料并立刻回流」的硬要求冲突**，需要拍板取舍（或只对「gate true→false」保留即时、对 relevant/goal 翻转加确认） |
| 144-G | 中 | **在制名额分量 ① 只认「登记工位仍压着东西」：传送带式产线中离开登记格的件不被任何分量计数** | `inFlightBreakdownForRecipe` 的 [0] 要求 `stationIsOccupied(登记格 / 工位)`，[1] 只扫仓内存储，[2] 只扫共享缓存池，[3] 只数成品。件在传送带上被带走、又还没进仓 / 网络时没有任何分量数它 ⇒ `capacity = R − inFlight` 恢复 ⇒ 多抽一份起步原料。**站台 / 置物台布局下不会触发**（本轮用户现场不是传送带） | 若要支持传送带布局：把「本链登记过、但已不在登记格」的件也计入（需要更精确的「已交付 / 已回收」判据），或要求传送带式产线用缓存仓 + 输入总线收件。**需要实机证据** |
| 144-H | 低（数学） | **在制件数被 `BUS_ITEM_TARGET_MAX = 64` 夹住，真实在制 > 64 时 capacity 口径被放宽** | `inFlightUnitsForRecipe = min(四分量之和, 64)`，而 `capacity = R − inFlight`。真实在制 150、R=100 时会继续开新件（本应 0）。需要 ≥65 件同时在线，正常产线到不了 | 把 64 上限只用于诊断 / 求和保护，不参与 capacity 计算（或改成 `min(sum, Math.max(R, 64))` 之类），属可选加固 |
| 144-I | 中 | **步骤专用投入物：`stationStuckOn` 在「料还没到工位」时也累计卡住计时，缺料 3 秒后会粘 10 秒** | 判定条件表声称「条件① 东西确实在那儿由调用方保证」，但 pull 侧 / 推料侧调用时料**本来就不在**工位上（正在决定要不要拉 / 推）。缺料或预留等待 ≥ `STATION_STUCK_TICKS=60` tick 后判定「卡住」并粘 `STATION_STUCK_REARM_TICKS=200` tick ⇒ 即使料随后补上，`inputMaterialWantedNow` 仍返回 false ⇒ 供料黑障最多 ~10 秒（cogwheel 还会被废料例外收回，形成抖动） | 只应在「料确实压在工位上」（`heldOnStation == true`）时累计卡住计时；但这段逻辑经多轮修复（「齿轮永久堵」/「1 Hz 往返」），**改错会重新引入旧 bug**，因此本轮只记录、建议单独一轮带实机日志验证后再动 |
| 144-J | 低 | **步骤专用投入物的目标量跨类别相加时可多备一份** | `stepExtraStockTarget`（= 需要它的工位数）在**每个类别**上各夹一次，随后 `applyCategorySums` 把不同类别的同一物品**相加**并只按 64 夹。同一物品被两个有订单配方的输入类别引用、而只有 1 个工位缺它时目标 = 2 | 在 `applyCategorySums` 之后对 step-extra 再按 `stepExtraStockTarget` 夹一次（低风险，但会触及第 104 轮 B-3 的合并口径，建议随下轮一起改） |
| 144-K | 中 | **流体侧两处「按工位」语义缺失**：`machineHeldFluid` 把全链所有供料目标上的该流体**求和**后从目标里扣；`transferFluid` 没有物品侧那套「这台机器是不是这一步的消费者」断言 | 只要任意一个相邻目标存着 ≥ 每批量（如另一台注液机罐里还有 500 mB 岩浆），仓里就一份都不抽 ⇒ 另一台真正缺流体的机器可能长期拿不到；灌错机器时流体不丢但会被算成「已占」从而抑制后续抽取（自锁到任务结束 / 罐被消耗） | 流体侧对齐物品侧：`machineHeldFluid` 改为按**目标**扣（或只扣 `perBatch` 一份）、`transferFluid` 增加工位断言 |
| 144-L | 中 | **内部存储满时 pull 可能变成「网络 → 共享缓存池」空转** | `busItemDeficit` 用 `itemStorage.getRemainingCapacity()`（含缓存池余量），而 `itemStorage.insertItem` 内部装不下时会写进网络缓存池；但 `countOf` / `getSlots` 只算内部 ⇒ 输出总线看不到这份件。表现为「日志一直 pull，机器拿不到」 | 内部满时应直接不 pull（`getRemainingCapacity()` 只看内部），或让输出总线能取缓存池里的「本仓刚拉进来」的件 |
| 144-M | 低（理论） | **四处「余量回写」没检查返回值**（理论静默丢件） | 推料余量回写仓内 / pull 余量退回网络 / 流体余量回填罐 / 收尾还回站台。同 tick 单线程、先腾空间再插回，几乎不可能失败；但一旦失败就是无日志丢件 | 加断言 / error 日志（纯加固，不改语义） |
| 144-N | 已知 | **FACE（面输出）模式没有 BUS 那套订单闸门 / 名额夹量** | 默认输出模式仍是 FACE；`tickEngine` 的 FACE 分支没有 `goal` 闸门、没有 `startCapacityFor` 夹量，只按面配置认领 + 推料。README §九.2 已登记「面输出模式尚未补齐安全闸门」 | **实机验收请用总线输出模式**；FACE 的安全闸门需要单独一轮（把 BUS 的闸门逐条移植） |
| 144-O | 低 | 审计中发现的死判据 / 维护隐患 | `RsccChamberImportStrategy` 里「登记工位 + 留驻窗口」那一层在带组件过渡件 / 裸过渡件两条早退之后不可达；`inTransitionResidence` 的推入记录只按 `BlockPos` 键（同一工位多链共用时步序会被覆盖） | 下轮清理 / 加注释，不影响当前行为 |
| 144-P | **高（语义缺口）** | **概率主产物（p<1）时 RS 只按「订单件数」次迭代备料，差额 `1/p − 1` 不在 RS 的计划预算里** | 本模组样板把主产物登记成**确定性 1 件**（EXTERNAL 样板无法表达概率，byproduct 被 RS 禁掉），于是 RS 的 `Amount` 推出 iterations = 订单件数、`initialRequirements` = 订单件数 × 一次 craft 的输入。但 Create 轮盘 p=0.8（精密构件 120/150）⇒ 实际需要约 `订单/0.8 = 1.25×` 次 craft。多出来的输入只能由执行仓自己 `requestMissingViaAutocraft`（`ensureTask`）从网络 / 自动合成里另外补（日志里 mod 发的 `1x create:golden_sheet` / `1x create:cogwheel` 任务正是它）。若这些额外输入不可自动合成、网络也没有余量，任务会停在约 `p × 订单` 处：RS 侧 `iterationsToSendToSink` 已耗尽、只剩等产出，执行仓侧缺料，**双方都没有超时 / 自动结束**（只能等玩家补料或取消） | 无法靠改样板解决（RS 外部样板没有概率）。建议：①文档明确「p<1 的配方请给输入原料配好自动合成样板，或网络里留 ≥25% 余量」；②可在缺料横幅里对「概率配方 + 迭代已派发完」单独给一句提示（把「等产出」与「缺料」区分开）。**需拍板** |
| 144-Q | 中高（只影响带组件配方） | **样板登记把物品数据组件抹成 `DataComponentPatch.EMPTY`** | `SequenceAssemblyPatternItem#buildPattern` / `mergeInput` 登记输入候选与主产物时硬编码空组件；而 RS 的 `ItemResource` 把组件算进资源键 ⇒ 带组件（附魔书 / 药水 / 模组 NBT）的输入会按裸物品规划（网络里带组件的存货认不出 → 报缺），带组件的产物送回来也匹配不上 `expectedOutputs`（`trySatisfy` 按键查）⇒ 交付不被认领、任务永不收满。Create 内置三条配方都不带组件，因此本轮现场不受影响 | 若要做：登记改 `ItemResource.ofItemStack(...)` 并统一候选比较口径（要注意 `SequencePatternData#normalizeCandidates` 现在按物品种类去重、会丢掉组件变体；下游 `SequenceMaterialGuard` / 类别表都是按「物品」而非「物品+组件」判定的，不能只改一处）——**牵涉面较大，建议单开一轮** |
| 144-R | 中高（罕见配置） | **相同内容的样板共享同一 UUID / Pattern 对象；换绑 / 移出样板期间运行中任务无 sink** | 样板 `getId` = 内容组件串的 nameUUID ⇒ 同内容样板是同一个 RS Pattern 对象。两台执行仓各注册一次时 `providerByPattern` 后者覆盖前者，任一方注销（`remove` 按 Pattern.equals）会把双方的注册一起删掉 ⇒ 新订单算不出样板。另外换绑（拿在手上）或移走样板会立刻注销该 layout 的 sink，运行中的任务 `getSinksByPatternLayout` 返回空 ⇒ 永久 IDLE（无超时），放回样板才恢复；若样板丢了就永久卡住。纯换绑（不改变 input/output layout）不影响既有任务（sink 按 layout 查找，不按 UUID） | 至少加「样板被移出时，网络上仍有运行中任务会失去 sink」的提示；或 UUID 里带上执行器坐标 / 槽位，避免同内容样板共享 Pattern 对象。**需评估 RS 对 `PatternProviderItem#getId` 的依赖后再动** |
| 144-S | 中（与重复订单叠加时） | **被挂起任务的 `extracting` 仍算「别人的预留」⇒ 可能把供料链锁死** | `SequenceMaterialGuard.isInFlight` 只看 `TaskState`（挂起任务状态仍是 RUNNING），不看 `AssemblyWatchdog.isSuspended`；而挂起任务被 `TaskContainerMixin` 跳过 step、`initialRequirements` 永远不再下降 ⇒ 它的 extracting 预留永久占住资源。若重复订单的第二单被看门狗挂起，第一单 / 执行仓的 `availableForTake = 存量 − 预留` 就会长期取不到那批输入（`HOLD_INFLIGHT_TASK_NEED`），第一单也做不完 | 建议 `pendingExtraction` 跳过被挂起的任务（挂起的任务不会抽取；恢复后重新排队即可）。改动很小，但会改变 ETA / 预留语义，**本轮未动**，建议随 144-E 一起做 |
| 144-T | 中低（只影响模组 / 自定义配方） | **一步多种消耗物 / 多种流体只登记第一种；`keep_held_item` / 耐久工具被当消耗品** | `SequencedRecipeProbe.stepInput` 只取第一个非空 ingredient 的一个候选、`firstFluid` 只取第一种流体；`UnitEntry` 每步只有一个 `input` + 一组候选。登记按「每次加工消耗 1 件」算，而 Create 在 `keep_held_item=true` / 有耐久工具时不 shrink（只扣耐久） | 内置三条配方都不触发；扩展性缺陷，建议在 JEI 导入 / 样板生成处至少给「本步有多个输入物，仅支持第一种」的警告 |
| 144-U | 中低（极端配方） | **执行器「一次迭代的输入批量」超过 576 件 / 64000 mB 时 SIMULATE 永远拒绝** | `canBufferForIteration` 只按正常段（9 格 ×64 / 64 000 mB）复演，兜底段只在 EXECUTE 用；若单次迭代批量本身 > 正常段，SIMULATE 永远 REJECTED ⇒ 任务永远 IDLE（兜底段永远用不上）。正常 Create 配方一次迭代只有个位数～几十件，两个数量级余量 | 可在 SIMULATE 阶段改按硬上限判（或对超大单批给一条常开诊断，说明「本配方超出上游缓冲容量」） |
| 144-V | 中 | **drain 的永久停**: 网络没有对应存储 / 流体注册名丢失 + 挂起不自愈 = 永久冻结 | 缓冲 drain 每 tick 重试，物品 / 流体只有在「网络有对应存储」时才能写回；流体所属模组被卸载后该条目永久占缓冲（只有拆方块才丢弃）。而「临时写不进去」会被看门狗在 100 tick 内判成缺料并**挂起**，挂起按用户要求不自动恢复（README §九.6 已登记）⇒ 网络后来腾出空间、缓冲也写回了，任务仍冻结，必须玩家点「继续」 | 已登记的挂起语义（用户要求），但建议：①缺料横幅区分「本模组上游缓冲写不回网络（临时）」；②给 `/rs_create_compat shortagemode wait` 更醒目的指引 |

---

## 四、验证（本轮实际值）

| 项 | 结果 | 证据 |
|---|---|---|
| 独立 javac（不信 gradlew） | **`LEAD_COMPILE_OK sources=528`** | `build/round144_lead_compile2.log` |
| 新增第 144 轮自检 | **25 断言 / 0 失败 / `ALL_PASS`**（含取消后 remaining 归零模型、旧口径反例、访问顺序 vs 插入顺序淘汰反例、7 个过滤点锚点、负锚点） | `tools/selfcheck_round144_chain_audit.py`；输出 `build/round144_new_selfcheck.log` |
| 全量自检 | **212 脚本 / 0 失败** | `build/round144_selfchecks3.log`（末尾 `selfcheck 总数 212，失败 0`），由 `tools/_run_all_selfchecks.py` 跑 |
| 第 143 轮自检（旧锚点不许坏） | 47 断言 / 0 失败 / `ALL_PASS` | `build/round143_recheck.log` |

---

## 五、未做 / 边界（如实写明）

1. **没有实机复现**：错误 C / D 的结论来自「RS 源码 + 本模组调用链 + 行为模型 + 反例自证」，
   没有在真实服务器上取消任务看执行仓是否当刻停、也没有跑满 512 个任务看镜像淘汰。
2. **144-A / B / E / F 是设计层问题，需要拍板**：本轮只写清机制与建议，没有改默认行为。
3. **未 bump 版本号 / 未构建 jar / 未部署**：本轮只改源码 + 自检 + 文档。
4. 站台 / 置物台布局（用户当前现场）不受 144-G 影响；传送带布局若要做，需要先拿实机日志确认。
5. 建议下次实机验收：`/rs_create_compat devlogs on` → 下单一次 → 中途按「取消」→ 观察是否还有
   `pull` / `push` / `insert_network`（错误 C 修好后应当立即停）；长会话跑 500+ 个任务后观察
   `capacity ... delivered=` 是否还会跳回 0（错误 D 修好后不会）。

---

## 六、第 144 轮复修（用户拍板「按照最优方案修复」）：144-A / B / E / S

> 用户 2026-12-12 00:43 原话：「肯定啊，按照最优方案修复」。
> 本节记录**实际落地的代码**；§一～§五保留审计当时的原始记录（含「未修原因」）。

### 144-A 父订单 / 子样板：用「样板级进度」做结构性修复（不是文档限制）

**机制回顾**：父订单把本模组的序列装配件当原料时，RS 的 CraftingTree 选中本模组的 EXTERNAL
样板作为**非 root 子样板**；任务根产物是上层物品，旧 `hasGoalTask()` 只看根产物 ⇒ 判成无单 ⇒
`isAutoCraftingEnabled()=false` ⇒ 备料 / 推料整条短路，父任务永远 RUNNING。

**修法（4 个环节，全部只读）**：

| # | 位置 | 内容 |
|---|---|---|
| A1 | `support/AssemblyPatternIndex`（新） | 样板库把 `Pattern#id() → 本模组配方 id` 登记进来（索引键必须是 RS 任务里那份 `Pattern` 对象的随机 UUID，**不是** `getId(stack)`）；服务端停止时清表。 |
| A2 | `mixin/accessor/RsccExternalTaskPatternAccessor` | 新增 `@Accessor("originalIterationsToSendToSink")`（计划迭代数）；字段名已用 `javap -p` 对运行时 2.0.9 jar 复核。 |
| A3 | `mixin/RsccTaskDeliveredMixin` + `AssemblyWatchdog` | `getStatus` 时对**每个已登记外部样板**（root 或子样板）发布 `publishPatternProgress(taskId, patternId, planned, received)`；镜像表同样「访问顺序 + 512 软上限 + 任务收尾显式清键」。 |
| A4 | `SequenceExecutionChamberBlockEntity` | 新增 `hasChildPatternOrder()` / `childOrderRemainingForRecipe()` / `ownedAssemblyPatternIds()`；`hasGoalTask()`、`orderedRecipes()`、`remainingOrderUnitsFor()`、`computeRemainingOrderUnits()` 在旧口径读不到时改用「计划 − 已收」。 |

**口径与边界**：
- `remaining = Σ max(0, planned − received)`（同一任务内）、多任务取 **max**（与既有重复订单口径一致：
  后一笔在前一笔交付满后自然接上，绝不同时按两笔开件）。
- 只有**已登记**的本模组样板参与，因此不会把 RS 原生自动合成器的外部样板误算成本产线订单；
  样板库没登记 / 旧存档 / 非外部样板时 `patternRemaining` 返回 `-1`，调用方逐字退回旧口径。
- `hasGoalTask` 仍保留「投入物 / 起步原料绝不算订单」的二次断言；子样板证据只回答「有人要本产线的件」，
  绝不把「别人维持本产线原料库存」重新变成误开工。
- **未做**：子样板订单的「交付镜像」仍只发布 root 样板（监控界面的进度列口径不变）；
  子样板的缺料提示未单独区分（属展示层，不影响生产正确性）。

### 144-B 结束边沿改看「本产线订单」+ 读不到任务表时不算空闲

- `idleNow` 从 `(!gate || !relevant)` 改为 `taskTableReadable && (!gate || !goal) && !frozen`：
  即使网络里还有「为原料供料 / 维持库存」的相关任务（relevant=true），只要没有任何以本产线
  产物 / 在制件为目标的活跃任务（goal=false），就算空闲 ⇒ 残留回流、死件清理不再被挡住。
- 结束边沿改为 `!frozen && gate && busGoalTaskGate && !goal`：任务表里**还有别的任务**（gate=true）
  却没有任何本产线订单 ⇒ 这是最可信的「取消了本条任务」证据，**当 tick 回流**（用户原要求不变）。
- 「网络整体空闲」（gate true→false）不再单次观测即触发，统一交给既有 `BUS_GATE_END_CONFIRM`
  连续确认分支收尾；新增 `isTaskTableReadable()`：网络 / 自动合成组件读不到时**一律不算空闲**，
  保持上一轮门控 —— 这同时修掉了 144-F 里「网络图重建闪一下 ⇒ 误把残留搬回网络」的主路径。
- 「新订单开始」边沿也改用 goal（`goal && !busGoalTaskGate`），状态翻转判断包含 goal，
  避免「只有 goal 翻转时整个边沿块不执行」。
- **仍未覆盖**：goal 在「任务表非空、但本产线任务恰好被 RS 瞬时移出再放回」的那一帧仍可能翻转；
  该窗口比整表为空小一个量级，且最坏结果是残留回流一次（物品不丢、会被重新备料），本轮不再加
  额外确认以免违背「取消要立即回流」的硬要求。

### 144-E 复用抵扣恒开（默认档同样抵扣）

- `reuseCreditFor` 删除「开关关闭 ⇒ return 0」的短路：网络里「可推进的遗留过渡件」在默认档下同样
  会被中间产物类别拉来加工、同样占在制件数，不抵扣就会多开（与第 143 轮同一机制的另一半）。
- 复用开关保留其**真实语义**：`fillInternalForBus` 的 `reuseIntermediate` 仍控制「没有活跃订单时，
  是否允许把网络里的遗留中间产物拉进产线」；它不再改变名额账本。
- 卡死阀保持原样（连续 600 tick 无交付进展 / 无在制件 ⇒ 撤销抵扣 + 静音 1200 tick + 常开 WARN），
  确保「抵扣了但件推不动」时订单不会被锁死。

### 144-S 挂起任务的 `extracting` 不再算「别人的预留」

- `SequenceMaterialGuard.pendingExtraction(statuses, ownTaskIds)` 在汇总 `extracting` 之前跳过
  `AssemblyWatchdog.isSuspended(taskId)` 的任务：挂起任务被 `TaskContainerMixin` 跳过、永远不会再
  `extract`，它的预留是**过期读数**；旧实现会让重复订单里第二单的挂起永久占住第一单要用的料
  （`availableForTake = 存量 − 预留` 长期取不到 ⇒ `HOLD_INFLIGHT_TASK_NEED`）。恢复后重新排队即可。

### 验证（复修后实测）

| 项 | 结果 | 证据 |
|---|---|---|
| 独立 javac | **`LEAD_COMPILE_OK sources=529`** | `build/round144_lead_compile3.log`（脚本输出同名 `build/lead_compile.*.log`） |
| 第 144 轮自检（扩充） | **57 断言 / 0 失败 / `ALL_PASS`**（A/B/E/S 正负锚点 + 顺序 + 4 组模型反例） | `tools/selfcheck_round144_chain_audit.py` |
| 第 143 轮自检（口径同步） | **48 断言 / 0 失败 / `ALL_PASS`**（①-8 改为「不再被开关短路」、模型改为抵扣恒开） | `tools/selfcheck_round143_reuse_budget_and_duplicate_order.py` |
| 全量自检 | **212 脚本 / 0 失败** | `build/round144_fix_selfchecks3.log`（末尾 `selfcheck 总数 212，失败 0`） |
| Gradle 构建 | **`BUILD SUCCESSFUL in 7m 30s`**，版本 **1.2.1** | `build/round144_gradle_build.log`；`build/libs/rs_create_compat-1.2.1.jar` = 2,975,332 B / sha256 `56344f527348454881582683dea829955e63679cb1be96d6935de34b8a93b032` / `build_info` = `modVersion=1.2.1 sources=529 dirty=true` |
| 部署（服务端 + 客户端） | SFTP `/mods` 与 `/client_files/mods` 均回读 **sha256 一致**；旧 `1.2.0` 同目录改名 `.disabled` | `tools/deploy_rscc.py --apply` 输出 |
| 专服真启动 | **PASS**：`[rscc-build] version=1.2.1 … sources=529` + `Done`，无 Mixin / dist 致命标记；探针目录在 `run/` 之外、`run/` 只读自证 | `build/round144_server_probe.out`、`build/dedicated_server_probe.regression.log` |
| 客户端真启动 | **PASS**：`CLIENT_BOOT_VERDICT=PASS`（本模组版本行 / `[rscc-*]` + `Sound engine started`） | `build/round144_client_probe.out`、`build/client_boot_probe.log` |

### 复修后的实机验收清单

1. `/rs_create_compat devlogs on`；**父订单**：在上层配方里用序列装配件当原料下单，观察本仓是否
   在父任务 RUNNING 后开始 `pull` / `feed`（修复前 BUS 模式整条线不动）；日志里
   `capacity ... remaining=` 应为「父订单还差的本产线件数」而不是父任务 amount。
2. **144-B**：本产线订单完成后，若网络里还有原料补给任务，观察是否在约 1.5 秒内出现
   `reason=task_end_confirmed`（修复前可能永远等不到）。
3. **144-E（默认档）**：网络里先放几件未完成过渡件，再下单；观察起步原料只备
   `R − 可推进遗留件数` 份，总产量 = R（不再 R + 遗留件数）。
4. **144-S**：制造两笔重复订单并把第二笔挂起，确认第一笔仍能取到那批输入料（不再长期
   `HOLD_INFLIGHT_TASK_NEED`）。
