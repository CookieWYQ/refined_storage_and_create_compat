# rs_create_compat 1.2.7

> 2026-12-19 · 主题：**序列装配串单修复（只下单陀螺仪却产出精密构件）+ 轻质复合装甲块再调整（更轻、更省料）**

## 一、改了什么

0. **序列装配串单修复**（`SequenceExecutionChamberBlockEntity`）
   - **根因**：旧口径用「任务的 `status.items()`（含工序投入物）」当订单证据。陀螺仪的步骤投入物
     `cogwheel` / `shaft` 恰好是精密构件结果池里的废料 → 只下陀螺仪单被误判成「精密构件也有单」；
     同时旧的订单目标集 = 过渡件 + 全部结果池（含投入侧 `cogwheel` / `shaft` / 起步原料 `golden_sheet`），
     执行仓自己的 `ensureTask` 补给任务又把精密构件反复判成有单 → 精密构件分名额、拉金板开工、
     抢机器预留（`machine_reserved_by`），把陀螺仪订单挤住。12-13 / 12-19 日志里两条配方
     `capacity` 的 R/D 逐刻相同（R=2 D=8）就是同一条陀螺仪任务的指纹。
   - **改法**：`taskTouches` 只认任务根目标（`taskMentions` 仅留给 `computeOrderStartTimeFor` 排先后）；
     新增 `orderGoalItems` = 过渡件 + 结果池 −（投入物 ∪ 起步原料），替换订单判定四处目标集；
     `remainingOrderUnitsFor` 在「读得到任务表但本配方无活跃任务」时返回 `NO_ORDER_READABLE(-2)`
     （不再留 `-1` 被当候选去预留机器）。
   - **验证**：`selfcheck_round151_order_goal_scope.py`（40 条）通过；复刻 12-19 现场的反例模型
     在新口径下：精密构件不再有单、名额 0、不参与预留；陀螺仪正常。`andesite_alloy` 这类
     两边共享副产物的任务仍可能偶发命中两边（已在自检里文档化，不判负）。
1. **质量 0.25 → 0.1**（石头的 1/20）
   - 新增 `data/sable/physics_block_properties/rscc_lightweight_composite_armor.json`：
     `priority: 1002`、`selector: "rs_create_compat:lightweight_composite_armor"`、`properties: {"sable:mass": 0.1}`。
   - `priority: 1002` 高于 Sable 自带 `super_light.json` 的 `1001`，按 Sable 2.0.6 的「priority 升序、后应用覆盖」规则，
     本方块最终 `sable:mass = 0.1`。`data/sable/tags/block/super_light.json` 仍保留本方块作为 0.25 兜底；Sable 自己的文件未改。
2. **配方：4 张铁板 + 1 个黏液球 → 64 块**（原为 8 张铁板 + 1 个黏液球 → 4 块）
   - `crafting_shaped`：`" I " / "ISI" / " I "`，`I = create:iron_sheet`、`S = minecraft:slime_ball`，`result.count = 64`。
   - 折合 1/16 张铁板/块，比原配方（2 张铁板/块）省 32 倍。
3. **同步更新**：中英 lang 帮助文本（质量比例 1/8 → 1/20，仍不写配方数字、保留「配方见 JEI」）、
   `README.md` / `README_en.md`、`docs/ROUND148_LIGHTWEIGHT_ARMOR.md`、`selfcheck_round148_lightweight_armor.py` 断言。

## 二、验证

- 本轮是**纯数据 / 文档改动**（配方 JSON、Sable 物理属性 JSON、lang、文档与自检），按你的要求**不做服务器 / 客户端重启验证**，只校验数据格式与数值：
  - `python tools/selfcheck_round148_lightweight_armor.py` 通过（质量 0.1、priority 1002、配方图案 / 数量 64 / 产物 id 等断言）；
  - 全量自检 `python tools/_run_all_selfchecks.py` 通过。
- 发布物 `build/libs/rs_create_compat-1.2.7.jar`，**3062437 B**，SHA-256 `1f620baacc334d7ccd858d784fd10410b90b885a1e7b24969b8a61e2c4cc0921`。
- 三处部署回读全等（本地实例 `Create：Enjoy`、服务端 `/mods`、`/client_files/mods`），每处恰好一个启用 jar。

## 三、备注

- 上一版 1.2.6 的「序列装配共用机器公平份额」仍在；若陀螺仪仍被精密构件挤住，请把重启后的 `latest.log` 里
  `[rscc-assembly] capacity ... share=`、`machine_reserved_by=`、`gate ...` 行发我。

## 四、附：12-19 12:54 服务器崩溃定位（服务器日志 / 崩溃报告分析）

- **不是卡死、也不是我们模组把自己锁住**：崩溃报告的 `Error` 文案是原版 watchdog 的格式化 bug
  （`k / 1000F` 把纳秒当微秒打印，显示成 `60000004.00 seconds`），真实含义是「同一批 300 tick
  持续低 TPS」：按 `MinecraftServer.runServer()` 的追帧公式反推，12:52:57 续命后到 12:54:11 的
  291 个 tick 平均约 **256 ms/tick（≈3.9 TPS）**，正好在 60 秒 watchdog 阈值处先触发崩溃；
  这段时间 `Server` 线程一直在正常打日志（12:54 秒 ~14 行/秒），不是单 tick 卡死。
- 崩溃报告里抓到的栈顶 `EnergyCubeCluster.cubeAt ← Snapshot.capacity ← FEEnergyCubeBlockEntity.getClusterCapacity
  ← ClusterEnergyCapability.getMaxEnergyStored ← create_simple_generator StressGeneratorEntity.extractPowerTo`
  是**瞬时采样**：`create_simple_generator` 每 tick 调 `getMaxEnergyStored()`，`Snapshot.capacity()` 走
  `getChunkNow`（非阻塞）并最多遍历 64 个成员，只是「那一瞬间在跑什么」的证据，不是 60 秒的来源。
- **真正的背景是长期低 TPS**：12-13 午后的服务器日志里 `Can't keep up!` 就每 ~20–25 秒一次
  （`k≈6–9 s / 300 tick`），12-19 12:45–12:51 用户跑序列装配测试期间 `[rscc-assembly]` INFO 日志
  460–681 行/分钟、smartfeedingtroughs 调试日志 700–1100 行/分钟；崩溃瞬间的现场是 5638 个方块实体
  （item_silo 911、cable 876、encased_shaft 437、fluid_tank 369、lootr:decorated_pot 320）、
  3192 个已加载区块、605 个实体（鸡 142 只等）、`max-tick-time=60s` 的默认 watchdog。
- 结论：这次是**原版 ServerHangWatchdog 在持续 ~4 TPS 下按设计强行关服**，不是我们模组在启动/装配
  链路里卡死；要避免再触发：降低常驻实体/方块实体/区块负载，或把 `server.properties` 的
  `max-tick-time` 调大/设 `-1`（不推荐长期关）。本轮已把 12-19 12:45–12:51 的装配串单（精密构件空转）
  修掉，可减少一部分无效装配负载。
