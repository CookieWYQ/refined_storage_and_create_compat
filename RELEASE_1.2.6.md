# rs_create_compat 1.2.6

> 2026-12-13 · 主题：**序列装配「共用机器」不再让一条大订单把新订单饿死**

## 一、这一版修的是什么（用户现场：要陀螺仪，出来一堆精密构件）

现场服务端日志（`/logs/latest.log`，2026-12-12 深夜那局）抓到了完整证据链：

- 同一台执行仓 `chamber@(419,100,98)` 同时挂着两条配方：
  - `create:sequenced_assembly/precision_mechanism`（精密构件），订单 10 件；
  - `simulated:sequenced_assembly/gyroscopic_mechanism`（陀螺仪，`simulated` 模组的序列装配配方），订单 10 件、**已交付 0 件**。
- 11:23:35 → 11:24:57 的 82 秒里，精密构件那条订单把 10 个工位**全部**开满（`capacity ... precision_mechanism allowed=10 cap=10`），
  陀螺仪的订单**一次也开不出来**：日志里 66 条
  `skip ... reason=machine_reserved_by=create:sequenced_assembly/precision_mechanism category_recipe=[simulated:sequenced_assembly/gyroscopic_mechanism]`。
- 精密构件的加工件一件件从机器里出来、直接进网络（`net_after=138 → 139`），**看起来就是"我下的是陀螺仪，却出来一堆精密构件"**。

根因（代码）：`SequenceExecutionChamberBlockEntity#computeMachineReservedRecipe` 的排队是**纯 FIFO、无抢占、无份额**——
「谁的下单时刻更早，谁独占这台机器，直到它自己的订单做完」。先来的订单如果件数 ≥ 工位数，后来的订单在**它整单做完之前一件都开不出来**；
而那台机器上此时物理上还在加工的，就是先来那条配方的件，于是用户看到的产物全是精密构件。

## 二、改法：共用机器「公平份额」

1. **份额**：`share = ceil(工位数 / 此刻有活跃订单的配方数)`（至少 1 件）。工位数沿用唯一真源 `supplyStations()`（置物台 + 对着它的机械手 = 一台）。
2. **赢家占满就释放**：`computeMachineReservedRecipe` 末尾新增——赢家在自己机器上的在制件数 ≥ 份额时返回 `null`（不排他），
   空出来的工位由落选配方按它自己那份接手。
3. **开件名额也吃同一个份额**：`startCapacityForRecipe` 的 `capacity = R − inFlight` 再夹一层 `min(capacity, share − inFlight)`，
   否则释放了机器、名额却仍按整单 R 开满，赢家会立刻把工位再抢回去。
4. **只收紧、绝不放松**：只有一条配方有单 / 只有一台机器 / 判不出来（`R<0`）时，份额 = 不设限，**行为逐字等于改动前**；
   任何情形下新名额 ≤ 旧名额。
5. **诊断行新增 ` share=`**：`capacity <recipe> remaining=R delivered=D inflight=I(...) allowed=A cap=C reuse=REUSE share=<n|-> p=P`。
   下次现场一条日志就能看出「这条配方分到几件份额」。

## 三、附带修正

- **轻质复合装甲块的 tooltip 不再写合成配方**（用户口径：配方归 JEI / REI，tooltip 只写功能）：
  `合成：8 张铁板 + 1 个黏液球 → 4 块` / `Craft: 8 Iron Sheets + 1 Slimeball -> 4` 已删除，改为「配方见 JEI」。

## 四、验证

- `gradlew build` 通过；自检 **217/217 通过**（`selfcheck_round23_machine_queue.py` 由 66 项扩到 74 项：
  新增锚点 ⑦b–⑦e、推演 ⑫–⑮：份额公式、份额释放、名额夹子只收紧、单订单/单机器行为不变、三配方份额）。
- 发布物 `build/libs/rs_create_compat-1.2.6.jar`，`3,061,756 B`，
  SHA-256 `4ecb7e42e497517825b6b7dfa502858a88028b0353d805b08e7dd3f38150a8e0`。
- 三处部署回读全等（本地实例 `Create：Enjoy`、服务端 `/mods`、`/client_files/mods`），每处恰好一个启用 jar。

## 五、还需要现场确认的一件事

这次修复的是「共用机器被先来的大订单独占」这个已证实的机制。日志里还有 11:26 之后 42 条
`gate ... autocrafting=true relevant=false reason=unrelated_task_only`，说明当时**还有一条活跃订单被本仓判为"与产线无关"**。
如果换 1.2.6 之后陀螺仪还是被精密构件挤住，请把**重启后**的 `latest.log` 里这几类行发我：

- `[rscc-assembly] capacity ... share=`
- `[rscc-assembly] ... machine_reserved_by=`
- `[rscc-assembly] chamber@(...) gate ...`
- 以及 `/rscc chain-debug`（若版本里有该命令）的输出

一眼就能定位是份额没生效，还是"无关任务"判定把订单挡在门外。
