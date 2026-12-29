# 利润追踪结算修复方案

## 目标与范围

从当前工作区继续，保留已有未提交改动。普通收益优先采用背包与 Sack 中观察到的实际到账量。已核对的 Slayer 个人公告补足无法通过入库观察确认的掉落。Stash 取回与转存只解释对应的搬运数量。冰尸与 Nucleus 继续使用各自的服务端奖励块归属来源。

本轮先修三处 Stash 对账问题，再迁移目前已经由公告独立记账的掉落。其他已见过公告的物品可作为后续回放样本。现有存档格式、价格策略和 MAIN/ALPHA 写入隔离作为回归验收条件。

## 已验证的依据

- 在同一次 Vanguard 冰尸截图中，头盔翻倍了 2 个 Umber Key 和 8 个 Suspicious Scrap，`REWARDS` 分别列出 4 个和 16 个。头盔删掉的 Glacite Amalgamation 没出现在列表。**这种奖励块已经给出最终数量。** 逐行按 `REWARDS` 入账，头盔提示只用于解释。
- 普通 Slayer 掉落公告可与删除提示同时出现。公开实战里先公告 `4x Hamster Wheel`，接着提示同一份 `Hamster Wheel x4` 已被删除。普通公告在该场景中只证明这次掷中了什么。 [公开实战](https://www.reddit.com/r/HypixelSkyblock/comments/1yioufq/womp_womp_womp_womp_womp_womp/) · [头盔对话样式](https://hypixelskyblock.minecraft.wiki/w/High_Class_Archfiend_Helmet#Dialogue)
- 当前代码已经回放出三处问题。Stash 取回 5 个和新挖 3 个合成一次背包 `+8` 时记 0。同名旧物从 Stash 进背包会提前消耗明确发到 Sack 的 Bazaar 收据。转 Sack 的汇总提示也会使匹配窗口内未解释的新增被整批跳过。

## 第一步　按物品和数量结算 Stash 搬运

### 采集入口和结算顺序

1. 在 [背包扫描](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L479) 同时检查 `screenToggled`、`stashOpen`、`JUST_CLOSED`、`shouldSkipPickup()`、`hasDelivery`、`applyRemovalCredit` 和延迟 hold 释放路径。把“活动本来允许记到哪里”和“这部分可能是搬运”分开保存。开关 Stash 或命中 3 秒保护期时，保留原始增量、观察时刻的候选切片及阻挡原因。只有 Stash 干扰的增量进入待对账队列，保留独立的暂停、真实容器、交易与环境限制。容器槽位减少与聊天取回指向同一份物品时只解释一次。
2. 在 [背包结算](../src/main/kotlin/com/skbprofitracker/events/publishers/PickupSettlement.kt#L162) 和 [Sack 结算](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L114) 按数量匹配。先分配有独立来源证据的库存流转，包括已关联的容器移出、`pendingWithdrawal`、手动存袋 `deposits` 和确认为放回的 `returns`。随后扣除已确认的 Stash 搬运，再依各通道现有规则匹配余量，包括背包的移除与压缩补偿、Bazaar/Forge 到货、合成成品和挖矿奖励。仅凭时间和同名推断的取出或放回额度不能抢占明确的 Stash 数量。每次扣减受未解释数量和证据余额共同约束，记录证据 ID 和余额。同一库存变化只分配一次，余量再走原有活动和白名单判断。
3. 在 [背包扫描入队前](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L545) 改掉 Stash 相关增量先执行 `reconcileCompactedPickup`、`applyRemovalCredit` 或 `hasDelivery` 短路的路径。疑似冲突时保留原始快照差量及同一扫描的移除证据，由结算引擎先分配已确认的搬运，再让余量核销这些凭据。检查 `screenToggled` 和 hold 释放是否绕过这一步，保留普通压缩和取出撤销的行为。
4. [购买解析](../src/main/kotlin/com/skbprofitracker/capture/NonLootDeliveries.kt#L4) 必须把明确的 `to/into your sacks` 传到实际收据，使用 `canEnterSack=true, sackOnly=true`。检查 `hasInventoryReceipt` 和 `takeInventory` 都排除这类收据。未指定目的地的购买维持跨通道共享额度。单独测试目的地约束，防止 Stash 扣减恰好掩盖错误。

### 证据从哪里来

- **取回背包**。按连接、领取消息块和 Stash 类型关联 `From stash: Item` 与 `You picked up N items ...`。只在领取明细完整、唯一物品名能唯一映射 key 时分配总量。尾缀 `(x17)` 只代表重复行数，禁止作为物品数量。已见样本中连续 17 行最终报告 1088 件。`all items` 可建立领空基线，不能推出数量。旧库存取回也可确认搬运，补记新掉落另需 [StashRecovery](../src/main/kotlin/com/skbprofitracker/capture/StashRecovery.kt#L4) 的空基线、活动和溢出证据。
- **转入 Sack**。当前只确认汇总提示 `You have successfully transferred your items from this stash to your sacks!`。第一版仅在有验证过的逐项来源时创建指定目的地的搬运证据，例如同一操作前后完整、可比的 Stash 明细差量。缺明细时，能与本次操作关联且来源未明的正数保留为 `STASH_MIXED`，附原文和候选数量。继续处理独立确认的收益与移除。混合 7+3 的精确拆分作为**有逐项证据时的模拟验收**。
- **Sack 时间关联**。同连接内，以批次接收时刻往前推。带 `Last Ns.` 时在原标注长度上加 15 秒投递容差，回看长度以 35 秒为常规上限，且保留完整的原标注长度。无标注或 `windowMs == 0` 时回看 35 秒。批次暂缓 600 ms，允许批次之后才到的操作提示参与匹配。候选区间两端都包含边界。该区间只筛选可能关联的操作，不能证明同一批内的数量归属，也不改动原观察时间或重置校验。首版参数外的已知异常迟到批次标记待核对。
- **迟到与歧义**。先到背包增量、后到领取提示时，在已有待结算期内补配。超时后仅允许凭确切入账 ID 更正。多种物品只有合计、缺行、跨连接或同名竞争无法消歧时不猜分配，不抢占其他收据，写入 `review`。

## 第二步　把 Slayer 公告、到账与 Stash 补记合并

先以高阶恶魔骰子跑通，再覆盖 Pointy Eye、Ever Regenerating Heart、Packmaster Shard 和五种 Slayer Fragment。每个 key 必须在同一批修改中完成公告入队、普通拾取解禁、Stash 互斥和去重验证。逐项替换 [账本的按 key 屏蔽](../src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt#L295)，保留白名单、暂停、连接与重置校验。

### 同一笔掉落只有一个结算入口

1. 由 [系统包入口](../src/main/java/com/skbprofitracker/mixin/ClientPacketListenerMixin.java#L72) 把个人掉落、`WOMP WOMP`、`JACKPOT` 传给 [SlayerDropPublisher](../src/main/kotlin/com/skbprofitracker/events/publishers/SlayerDropPublisher.kt#L16) 的同一条 `onServerChat(sequence, message)` 链路。按连接和包序号防重放，整行匹配，拒绝玩家引用、广播他人掉落和本地提示。禁止从通用 ChatEvent 再触发一次。由壳层提供名称到 key 的映射，纯 Kotlin 解析器统一公告前缀 `4x Item`、结果后缀 `Item x4` 和省略数量的单件文案。支持 `You just DELETED` 与 `Your High Class Archfiend Helmet just DELETED` 等已核实个人样式。保留不同包序号的同文独立掉落。
2. [结算引擎](../src/main/kotlin/com/skbprofitracker/capture/PickupSettlementEngine.kt#L4) 为一次掉落维护连接、事件 ID、物品、原观察时间、候选切片、数量、头盔结果、已入账 ID 及剩余可匹配量。背包、Sack、公告、[applyStash](../src/main/kotlin/com/skbprofitracker/events/publishers/PickupSettlement.kt#L147) 的恢复候选都进入同一判定。**先到的证据可以建候选，只有账本接受的数量才能建立已入账凭据。** 明确取消的数量另存删除结论。先到的背包若目标为空或账本拒绝，后续可信公告仍可按公告中的 Boss 归属入账。拒绝原因若为暂停、环境或重置，仍按原事件资格判断。
3. **Stash 互斥和迟到补记**。`applyStash` 将迁移 key 的有凭据恢复候选交给引擎。能以空基线、溢出上下文、领取明细和数量唯一确认本次新掉落时，该候选可让尚未入账的公告完成结算，包括戴头盔且未看到结果行的情况。已入账则只核销对应恢复量。背包增加另用 Stash 搬运凭据扣除，同一批可单独结算有独立依据的新增余量。泛化溢出提示只提供上下文。删除候选保持关闭，证据相互矛盾时记录待核对。关联凭据过期后，已确认的取回仍按搬运处理。只有能独立证明全新且与已补记候选无冲突的恢复量才可入账。
4. **归属冲突**。明确的个人公告把同一笔掉落归到 `Activity.SLAYER + drop.slayer.questName`，覆盖 Lootshare、刚切图和未激活普通桶时的原归属。已有入账时，按唯一匹配的原 credit ID 调用新增的账本原子更正接口。候选无法唯一关联时保留原账并写入待核对。

### 原子更正与凭据保留

- 普通取出撤销继续用 15 秒 `UNDO_WINDOW_MS`。迁移 key 另保留最长 65 秒的掉落关联与账本回执，仍指向原入账 ID 和同一份可更正余额。普通撤销成功后须同步扣减关联余额，重归属后关联指向实际去向，防止两个窗口各撤一次。已有账本回执的迟到删除可以走同一接口只撤不迁。
- [BucketLedger](../src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt#L341) 在客户端线程内按 `sessionDelta`、`totalDelta` 预检并一次提交。按原观察时刻核对环境、源视图版本及余额、目标视图的重置时刻和入账资格。原 Session 已重置且原 Total 有效时只迁 Total，新切片 Session 不增加。若源 Total 已失效，或仍需迁移的目标视图已在原观察后重置，或可更正余额不足，所有仍有效的视图保留原状并记录原因。只有成功提交后才核销关联、附上更正回执并通知界面，同一更正 ID 幂等。不能用分开的 `reverseCredit` 和普通入账拼接迁移。

### 等待、迟到与头盔

以下时间为首版工程参数，验收后按实服样本校准。现有 35 秒是部分匹配逻辑的窗口，不能视为所有服务器通知的延迟上限。

| 环节 | 首版规则 |
| --- | --- |
| 短等待 | 对迁移物品，从第一条相关事实起等 2 秒。关闭界面、hold 释放和 Sack 到期调用 `settleInventory` 时都走同一最终入账门槛。600 ms 后可把证据交给掉落结算候选，继续保留其待结算数量供 `noteWithdrawal` 核销，不能重复排队或提前写账。到期先推进本轮已到输入及相关背包、Sack 任务。若关联批次还在 600 ms 延迟队列，先等该批完成。普通物品保持原节奏。 |
| 公告独立补记 | 优先确认最终实到量，包括能唯一关联的 Stash 恢复和 Hunting Box 到货证据。无实到时，采样公告时头部装备 ID，并按已验证的物品和来源规则判断。确定不受影响的已验证个人公告可按正常数量补记。可能受影响时，凭相匹配的最终结果入账或确认删除。只有公告且结果未知时保持待核对，后续实际到账仍可结算。两秒静默和泛化溢出提示均不证明收到了这一件。实服若验证某类消息中省略结果等于正常获得，再按该类来源启用规则。 |
| 双向抵扣 | 公告先补记和实到先入账都保留关联记录。首版保留 65 秒，覆盖 60 秒 Stash 恢复窗口与结算余量。按观察或接收时间判定，先结算已关联的排队事件再清理。背包用短时邻近与来源，Sack 用批次覆盖区间与验证过的延迟容差，Stash 用原溢出 ID。保留期内不能仅凭同名扣除其他真实掉落。 |
| 删除和翻倍 | 唯一匹配的删除数量记 0，结果行本身不产生收益。两条同名无法区分时标记。迟到删除只按原入账 ID 更正，并记录实际撤销量。已明确到账 2 或公告已明确最终数量 2 时只记 2。普通 Slayer 的双倍消息组合尚缺实服配对样本，禁止对已含数量的公告再盲乘。 |
| 生命周期 | 同一连接换区保留已建立的 Slayer 候选、原目标、原时间及延迟关联。首个新世界快照只建基线，新世界同名增加必须有独立证据才能关联旧候选。`WorldChangedEvent` 继续清除背包基线和旧世界待扫描差量、Stash 空基线及未确认溢出，递增 `stashEvidenceRevision`，令旧恢复任务失效。换区前已确证并绑定到掉落 ID 的证据可留在 Slayer 关联记录中。切连接或环境清空全部待结算与匹配状态。重置按原观察时间和账本版本执行。队列限长并清理过期记录，容量淘汰写入诊断。 |

## 第三步　冰尸对照与整体验收

冰尸按 [ChatLootBlock](../src/main/kotlin/com/skbprofitracker/events/publishers/ChatLootBlock.kt#L35) 里的最终奖励清单入账。头盔结果只作诊断。结果和尸体块头通过同一系统包序列建立诊断关联。尚未确定来源的结果保存在同连接、同世界的缓存，首版最多 32 条、回看块头前 2 秒。块头到达后，可凭本次开尸上下文及尸体专属物品等独立线索认领，确认后按包序号一次核销。删除项可以不在清单中。存在同名 Slayer 候选时，先判定结果来源，再允许更正收益。若块头或块尾到达后仍无法归属，留下待核对记录，不按同名或最近块头强行匹配。换区清除尚未认领的缓存。

块内的已识别结果行在 [ChatLootParser](../src/main/kotlin/com/skbprofitracker/events/publishers/ChatLootParser.kt#L50) 判定缩进物品行之前按 `trimStart()` 识别，避免误报 `unknown loot`。保留原钥匙成本、粉末过滤及奖励入背包与 Sack 的去重。Nucleus 沿用自身奖励块。

| 验收场景 | 预期 |
| --- | --- |
| 同一扫描多 8 个 Mithril，已确认 5 个来自旧 Stash | 记 3 个 |
| 上述场景分别在 Stash 打开、开关当拍、关后 3 秒内、领取提示晚于快照时触发 | 均保留候选切片且只记 3。真实容器移动、暂停场景仍执行原限制 |
| Stash 明确取回 5 个，背包同一扫描增加 8 个，又有 2 个同名普通移除补偿额度 | 搬运只解释 5，移除补偿最多解释余量中的 2，最后记 1。纯搬运场景不核销普通补偿或压缩凭据 |
| 领取行带 `(x17)`，合计 1088 件，或没有数量只报 `all items` | 唯一且完整的物品明细用 1088，只有 all 时数量未知，均不得推算为 17 |
| Bazaar 明确直送 Sack，期间独立拾取同名物品 3 个，随后 Sack 到货 10 个 | 背包记 3，Sack 的购买量记 0 |
| 旧 Stash 取回 10 个 Mithril 到背包，同时 Bazaar 购买 10 个同名物品明确进入 Sack | 两笔合计记 0。购买收据只用于 Sack 里的 10 个 |
| Stash 转 Sack 与新掉落同批，证据分别确认 7 个 Umber 为搬运、3 个 Mithril 为新产出 | 记 3 个 Mithril。只有汇总时记录来源歧义 |
| Sack 同物品本批 +10，已确认手动存袋 4、Stash 转入 3、独立新掉落 3 | 前两笔各按来源核销，记 3，任一流转证据重放无额外扣减 |
| 第 10 秒转 Sack，第 17 秒收到 `Last 5s.`，以及无 `Last Ns.` 的等价批次 | 两种时间窗口均保留关联，纯搬运记 0，只有汇总时保留歧义。另测 600 ms 内迟到的转存提示、区间边界和明确不重叠的正常批次 |
| 高阶骰子公告与背包 +1 分别先到与后到 | 都记 1 个 |
| 高阶骰子公告确认实际获得，背包已满，之后从 Stash 取回 | 前后合计记 1 个 |
| 先观察空 Item Stash，再溢出、公告、领取和背包回声。分别在补记前、补记后 60 秒窗口内取回 | 两种时序各只记 1 次。测试实际走到恢复候选和搬运证据两条路径 |
| 戴头盔时，骰子公告和泛化溢出提示先到，后续领取证据唯一确认是这次的新骰子 | 仅有公告和泛化提示时待核对。明确恢复后记 1，背包回声记 0。加入已删除或混有旧同名库存的样本，分别验证删除与歧义 |
| Fragment 先补记，35 秒后 Sack 才报告同一笔。另一笔同名掉落在保留期内有独立证据 | 迟到回声不再记，独立掉落正常入账 |
| Packmaster Shard 进入 Hunting Box，仅有已验证个人公告且可排除头盔歧义 | 短等待后记 1，连续两条独立公告各记一次 |
| 戴头盔时出现 Packmaster Shard 公告，无结果行。分别有、无可唯一关联的 Hunting Box 实到证据 | 有证据按实到记。只有公告时保留待核对，后续明确到账可以补记 |
| 背包先到，目标为空，随后收到可信 Blaze 个人公告 | 符合环境与暂停条件时，Inferno 记 1。已被错误切片接受的同一笔最终也只保留一份 |
| 2 秒、65 秒边界前后各一毫秒，含排队中批次与迟到删除 | 验证到期先后顺序、关联清理、原 credit ID 和两种视图的实际变化 |
| 关界面、hold 释放或无关 Sack 批次使 `settleInventory` 在 600 ms 触发，2 秒前还有同一物品的已确认取出 | 迁移件未提前入账，取出仍能取消对应待结算量。普通件延迟保持原样 |
| 在第 16 秒及第 64 秒收到可唯一关联的公告或删除 | 能使用迁移件的原回执更正。若普通撤销先成功，只处理剩余可更正余额 |
| 同连接换区后，迟到的个人公告或 Sack 能关联原掉落。新世界背包又出现同名物品 | 原候选按原时刻和切片结算。首扫不记收益，独立新掉落照常记，旧 Stash 基线和未确认溢出不起作用 |
| 已在其他切片入账的掉落需要迁入 Slayer 切片。分别重置源 Session、目标 Session、目标 Total，再重复更正请求 | 源 Session 已清空且 Total 仍有效时只迁 Total。目标重置阻止任一应迁视图时整笔保持原状。重复请求不改账 |
| 高阶骰子公告出现但有唯一对应的删除消息 | 从开始到结束都记 0 |
| 同名掉落两笔，一笔有独立到账证据，另一笔被删除 | 保留实际到账的那笔 |
| 移入对账的物品有实际拾取，服务器本次缺公告 | 按现有拾取资格和数量正常入账 |
| 原公告已写 `2x` 且同次到账为 2 | 只记 2，后续结果提示不会再乘一次 |
| `4x Item` 配 `Item x4` 删除，含两种头盔文案、重复包、玩家引用及无关公告 | 只取消匹配的 4 个，同包重放与玩家引用不改账 |
| 冰尸结果行分别出现在块头前及块内，前置 0、4、6 个空格 | 只解析真实奖励行，无 unknown loot 警告，无 Slayer 误扣 |
| 块头前缓存有一个被删除因而未列进清单的冰尸物品，旁边存在同名 Slayer 候选 | 有开尸来源证据才归入冰尸诊断。来源不明时保留待核对。两具尸体连开时同一结果不能重复关联 |
| Vanguard 奖励块列 Umber Key 4 个、Suspicious Scrap 16 个，同次提示原来的 2 和 8 翻倍，另有被删除的 Glacite Amalgamation | 只记 4 和 16，Glacite Amalgamation 记 0 |
| Forge 消耗已经购买的 600 个钨矿，后有 620 个真掉落 | 仍记 620。Bazaar 卖袋后新掉落 500 仍全部保留 |
| 切连接、暂停、Session/Total 重置、旧存档重读 | 按原连接和重置版本结算。Alpha-only 场景向 MAIN 写入 0 次 |

### 两层测试与交付

1. **纯逻辑回放**。现有离线基线为 553 项。把 Stash 搬运解析、Slayer 公告和头盔结果匹配、状态推进放进无 Minecraft 依赖的 `capture/` 类，加入 [run.sh 的编译列表](../tools/sim/run.sh#L24)。使用假时钟、可注入的名称解析和账本回执，直接测试生产规则与上表的交错顺序。
2. **集成回放**。使用带游戏依赖的独立测试入口，通过生产 Publisher、实际扫描判定和内存账本验证公告、删除、取回与冰尸组合。直接塞已知目标到队列的测试无法覆盖第一步的入口丢失。至少验证一条从原始界面与快照变化经过入队到最终 Session/Total 的完整路径。将入口、脱敏样本和断言放入版本控制，避免依赖本机 `build/` 下的临时文件。测试只用临时存档。
3. **交付**。提交 26.2 实测 JAR、两版构建结果、两层回放报告、待核对的服务端样本清单。背包保持每四 Tick 扫描。额外的 65 秒状态只跟踪迁移 key，按物品和来源查找相关候选，使用限长内存诊断。实机对比连续挖矿、大批 Sack 和空闲时的帧时间，确认没有因结算引入新的明显尖峰。

```bash
bash tools/sim/run.sh
./gradlew -Penable26_3=true :26.2-fabric:check :26.2-fabric:build :26.3-fabric:check :26.3-fabric:build
```
