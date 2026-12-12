# 第 143 轮落地说明（2026-12-11）：「优先使用中间产物」真正生效 + 重复订单常开取证

> 触发：用户 2026-12-11 23:40 的原话 ——「我上周测试了一下这个序列装配的这个合成，发现它还是存在问题……
> 你先查看一下服务器上面有没有日志，虽然说并没有记录。以及这个东西得稳定一点，得确保它是完全正常运作的。
> 你再看一下现在是不是有什么逻辑错误。」随后补充现场：「准确来说是有可能会出现，就比如说我开了
> **优先使用中间产物**，然后它一直在那里**发送产物**、发送产物，**但是已经合成到了目标数量还是不停下**，
> 一直在那动。」并勾选了「原料被吞 / 机器上卡件 / 置物台残留」与「订单卡住不推进」。

## 1. 日志取证（先回答「服务器上有没有日志」）

| 来源 | 结论 |
| --- | --- |
| 远程服务器 `sfe4-connect.simpfun.cn:2010`（`create_enjoy`）`/logs`：`2026-12-02` ~ `2026-12-11` 每日归档 + 当前 `latest.log`（576 KB）+ `debug-1..5.log.gz` | **mod 一条 WARN / ERROR 都没有**（按 logger `cretae.cookiewyq.*` + `[WARN|ERROR]` 交叉筛：0 命中） |
| 远程 `debug-1.log.gz`（2026-12-05 23:29 → 12-09 04:03，6.9 MB） | mod 的诊断行只有 `[rscc-collect]` / `[rscc-terminal-open]` / `[rscc-ultimine]` / `[rscc-config]` / `[rscc-build]`；**没有任何 `[rscc-assembly]` / `[rscc-trace]`** |
| 本地客户端（`D:\minecraft\.minecraft\versions\Create：Enjoy\logs`，2026-12-06 11:47–16:40） | 同上：无 mod WARN / ERROR；`devLogs=off`（`[rscc] diag logging ON … devLogs=off`） |
| 远程 `/crash-reports` | 最近崩溃为 2026-11-21（FML 装载期），与序列装配无关 |

**为什么「没日志」不等于「没问题」**：`docs/SEQUENCE_ASSEMBLY_LOG_GUIDE.md` 已写明，自 2026-10-06 起
`RsccAssemblyDebug` 默认关（`devLogs=false`），序列装配的 trace 行<b>一行都不会产生</b>；
只有 WARN / 错误 / `[rscc-build]` / 会话锚点是必要的常开行。因此这次的现场<b>根本没有被记录</b>，
只能从 RS 自己的 DEBUG 行反推。

### 1.1 日志里唯一能直接解释「到目标还不停止」的证据

`debug-1.log.gz`，2026-12-05 23:35:58：

```
23:35:58.595 Created task 3a982ea8… for 5x ItemResource[item=create:precision_mechanism] for PlayerActor[name=CallMeACookieWYQ]
23:35:58.780 Created task 24c3a4af… for 5x ItemResource[item=create:precision_mechanism] for PlayerActor[name=CallMeACookieWYQ]
23:36:05.953 Task 3a982ea8… RUNNING -> RETURNING_INTERNAL_STORAGE
23:36:06.004 Task 3a982ea8… COMPLETED                    （第一笔 5 件交付完）
23:36:42.108 Task 24c3a4af… RETURNING_INTERNAL_STORAGE -> COMPLETED
                                                         （第二笔又跑了 36 秒才交付完）
```

两条「目标 + 数量完全相同」的任务在 **185 ms** 内被创建，且都是玩家 actor（本模组自己的请求走
`Actor.EMPTY`，在日志里显示为 `Actor$$Lambda…`；同一时段的 `1x golden_sheet` / `1x cogwheel`
请求就是 lambda actor，可以对照）。**第一笔交付满 5 件时，第二笔仍是一笔活跃订单** ⇒ 本仓按订单继续生产 ⇒
玩家看到的就是「已经到目标数量了，机器还在一直发产物」。慢服上点一次合成没有即时反馈、再点一次，
就会留下这种重复任务。

### 1.2 代码审计发现的真逻辑错误（与日志互相印证）

**错误 A：「优先使用中间产物」开关此前形同虚设。**
全工程只有一处功能性读取（`fillInternalForBus` 里 `reuseIntermediate`），但它排在
`categoryOwned(info)` 之后：`categoryOwned` 对中间产物类别已经要求「该配方的步骤归本仓 **且**
`recipeOrdered(recipe)`」；而紧随其后的 `categoryRecipeOrdered(info)` 对中间产物类别
（id 不是 `input:` 前缀）**恒为 true**。于是 `reuseIntermediate` 这个 boolean 永远不改变任何一个
`continue` ⇒ 开关开 / 关的行为逐字相同。

**错误 B（真正会造成「超额生产」的那条）：网络里遗留的过渡件没有算进「在制件」。**
在制件口径 ③（`inFlightBreakdownForRecipe` 的 `pool`）只统计本模组<b>共享缓存池</b>
（`RsccSharedCache`）里的过渡件；玩家存在<b>普通磁盘 / 存储方块</b>里的本配方过渡件完全不在其中。
而备料侧本来就会把这些过渡件从网络拉到机器上继续加工（中间产物类别参与备料）。
于是开启复用开关后：那些遗留件会被加工成成品，而名额仍按 `R − inFlight` 从起步原料<b>再开满 R 件</b>
⇒ **最终产量 = 订单 R + 复用件数**，并且只要网络里还有遗留件，产线就一直在动、停不下来。

> 备注：错误 A 与错误 B 是同一段代码的两面 —— A 说明「开关没有真正接进任何判定」，
> B 说明「接进去时唯一正确的位置是名额账本」。第 143 轮把两者一起修掉。

## 2. 改动（`block/entity/SequenceExecutionChamberBlockEntity.java`）

| # | 位置 | 内容 |
| --- | --- | --- |
| 1 | `startCapacityForRecipe` else 分支 | 保留既有 `final long allowed = remaining;` / `capacity = allowed - inFlight;`；其后新增 `reuseCreditUsed = reuseCreditFor(recipeId, allowed, inFlight); capacity -= reuseCreditUsed;`（`capacity` 由 `final long` 改为 `long`，结果统一仍走 `Math.max(0L, capacity)` 夹 0） |
| 2 | 新增 `reuseCreditFor(String,long,long)` | 开关关 ⇒ 0（默认档逐字不变）；开关开 ⇒ `min(网络可推进过渡件数, R)`，并带<b>粘性下限</b>（见 #3）；带**卡死阀**：连续 `REUSE_CREDIT_STALL_TICKS=600` tick 既无在制件、剩余量也没变小 ⇒ 撤销抵扣 + 静音 `REUSE_CREDIT_MUTE_TICKS=1200` tick + `LOGGER.warn("[rscc-reuse]…")`（常开，不受 devLogs 影响） |
| 2b | 新增 `clearReuseCreditState(String)` | 统一清理一条配方的易失抵扣状态（卡死阀观察窗口 + 粘性下限）；R 归零 / 开关关闭 / 卡死阀触发三处调用 |
| 3 | 新增 `reusableNetworkTransitionalUnits(Level,String)` | 三道判据：①物品 == 配方 `getTransitionalItem()`；②件自己的 `create:sequenced_assembly` 进度组件里配方 id == 本配方（**裸件不计**）；③下一步归某台在线执行舱（`ownedStepAnyChamber`）。并扣掉共享缓存池已计部分（`pooledTransitionalUnits(...)[0]`），避免重复抵扣。**粘性下限**：网络里那几件被拉进本仓加工后网络存量会掉到 0，抵扣不许跟着掉（否则名额重新变大 ⇒ 又开一批起步原料，本 bug 的变体）；只要 `R` 还没变小（还没交付进展）就保持首次观察到的抵扣深度，`R` 一变立刻重置 |
| 4 | 新增 `warnDuplicateOrderTasks()` | 闸门每次复查（约 10 tick）扫任务表：同一「资源 + 数量」≥2 条 ⇒ `LOGGER.warn("[rscc-order]…")` 每签名每会话一次，把「重复下单」直接写进日志（常开） |
| 5 | `tickBusScheduler` | 在 `orderedRecipesCache` 赋值后调用 `if (gate && relevant && goal) warnDuplicateOrderTasks();` |
| 6 | 名额诊断行 | trace 增 `;REUSE=`、机器行增 ` reuse=`（只加字段，不改既有键序；`;P=` / ` allowed=` / ` cap=` 等锚点保持原样） |

**默认档不变**的保证：`reuseCreditFor` 第一条业务判据就是 `RsccIntermediateReusePolicy.reuseIntermediates(level)`
为假 ⇒ `return 0L`，与第 134 轮口径逐字一致；既有 `reuseIntermediate` 判据<b>一个字都没删</b>。

## 3. 验证（Lead 串行执行）

| 项 | 结果 | 证据 |
| --- | --- | --- |
| 独立编译（不信任 gradlew） | **`LEAD_COMPILE_OK sources=528`** | `tools/_lead_compile.ps1`；classpath 125 jar / 排除同族 13 个；`rs=2.0.9`、`quartz-arsenal=1.0.6` |
| 新增第 143 轮自检 | **40 断言 / 40 条反例扫描 / 0 失败 / `ALL_PASS`** | `tools/selfcheck_round143_reuse_budget_and_duplicate_order.py` |
| 第 134 轮自检（旧锚点不许坏） | **61 断言 / 0 失败 / `ALL_PASS`** | `tools/selfcheck_round134_on_demand_replenish.py` |
| 第 70 轮自检（策略开关读取点契约） | **24 checks / `SELFCHECK OK`**（1f2 上界 8 → 9，新增的一处写明是「执行舱名额抵扣（第 143 轮）」） | `tools/selfcheck_round70_intermediate_label.py` |
| 候选管线自检 | **35 checks / `SELFCHECK OK`** | `tools/selfcheck_candidate_pipeline.py` |
| 全量自检 | 见 `build/round143_selfcheck_all.log` 末尾汇总 | `tools/_run_all_selfchecks.py` |

自检怎么钉住新口径（不是「照着新代码写字符串」）：

- 正锚点：抵扣三行的**出现顺序**（基底 → 抵扣 → 夹 0）、开关短路 `return 0L` 在读取之后、
  `Math.min(stock, remaining)`、卡死阀两常量、`reuseCreditMuteUntilTick.put(`、两条 `LOGGER.warn`、
  `duplicateOrderWarned.add(`、`entry.getValue() < 2`；
- 负锚点：`Math.ceil(remaining` / `(double) p)` 仍为 0 处（第 134 轮推翻的口径不许回潮）；
- 模型：`capacity = max(0, R − I − credit)` 对 (R,I,stock,reuse) 全扫描；开关关 ⇒ 与 `max(0, R − I)` 逐字一致；
  反例自证：`R=20, I=0, 遗留 5 件` ⇒ 新口径开 15、旧口径开 20（差恰好 = 复用件数）；
- 重复订单模型：两笔 5 件 ⇒ 第一笔交付满时 `remaining` 仍为 5、总产量 10；单笔 5 件 ⇒ 交付 5 即停。

## 4. 未做 / 没实机验证（诚实清单）

1. **本轮没有跑真实订单**。证据只到：远程日志取证 + 源码审计 + 编译 + 自检 + 模型。
   代码路径依赖 RS 2.0.9 的 `getResources(PlayerActor.class)` 视图给出<b>带组件</b>的 `ItemResource`
   （`pooledTransitionalUnits` 已在同一份数据上工作，口径同源），但「普通磁盘里的过渡件会以带组件条目
   出现在该视图里」这一点仍需实机确认 —— 若某天发现它只返回合并条目（不带组件），抵扣会恒为 0，
   行为退回本轮之前（不会更糟，但修复不生效）。**验收动作见 §5 第 3 条。**
2. **没有 bump 版本号 / 没有构建 jar / 没有部署**：本轮只改源码 + 自检，未发布（用户未要求）。
3. 重复订单只做「告警」，<b>没有</b>自动去重（去重等于替玩家决定「哪一笔不算」，属于改变 RS 语义，需用户拍板）。
4. 用户勾选的另外两项（原料被吞 / 机器上卡件 / 置物台残留、订单卡住不推进）本轮没有新增证据，
   因此没有改对应路径；若复现，按 §5 的取证流程先拿 `[rscc-assembly]` / `[rscc-reuse]` / `[rscc-order]` 日志。

## 5. 下次实机验收动作（建议照做，2 分钟）

1. 进服先 `/rs_create_compat devlogs on`（本轮的两条新告警是常开的，但装配 trace 仍需这个开关）；
2. 下单 5 件精密构件，**只点一次**「合成」；观察是否出现 `[rscc-order]`（出现 = 确实存在重复任务）与
   `[rscc-reuse]`（出现 = 抵扣卡死阀触发，说明那批过渡件推不动）；
3. 打开复用开关（`/rs_create_compat reuse on`），在网络里先放几件「未完成精密构件」，再下单 5 件：
   预期开局起步原料只备 `5 − 遗留可推进件数` 份，交付总量恰好 5 件（不再是 5 + 遗留件数）；
   若遗留件数 ≥ 5 ⇒ 预期先不再从起步原料开新件，而是把这批遗留件做完；
4. 若订单卡住：`/rs_create_compat diag run` 导出 `chambers[].inFlightUnits[]`，并附上
   `[rscc-reuse]` / `[rscc-assembly]` 行 —— 这三样能区分「抵扣卡死」「机器不接」「订单重复」。

## 6. 交付物

- 代码：`src/main/java/cretae/cookiewyq/rs_create_compat/block/entity/SequenceExecutionChamberBlockEntity.java`
- 自检：`tools/selfcheck_round143_reuse_budget_and_duplicate_order.py`（新）；
  `tools/selfcheck_round70_intermediate_label.py`（1f2 上界 8 → 9 + 说明，其余断言未动）
- 记录：本文件
- 日志取证样本：`build/_srvlogs/`（远程 `/logs` 归档与当前 latest.log 的本地副本，共 20 个文件）
