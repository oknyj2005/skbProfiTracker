# 利润追踪待修复清单

记录日期为 2026-12-11。各条目保留修复前证据与验收条件，当前状态见文末。回放使用构造的聊天和库存事件、实际记账代码及内存账本。涉及 Hypixel 消息格式或到达顺序的条件，需要用游戏日志补证。

## 第一轮

| 编号 | 问题与证据 | 验收条件 |
| --- | --- | --- |
| 1 | **已回放。Supercraft 原料被当成取出。** 原先已记 100 个 Mithril。合成 10 个附魔 Mithril 并移除 1600 原料后，已记的 100 被撤销，之后新挖的 1500 也被返还记录抵消。 [Sack 批次](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L154) | 配方能解释的原料消耗不撤销收益、不生成返还。同批真正取出的数量仍正常对账。此例最终保留 1600 个原料收益。 |
| 2 | **已回放。Resourceful 提示被连续开尸复用。** 首具 Umber 确实省钥匙，5 秒内开 Vanguard，现有代码记两具尸体但零把 Skeleton Key。 [开尸结算](../src/main/kotlin/com/skbprofitracker/events/publishers/CorpseLootPublisher.kt#L40) | 每条提示最多给一具付费尸体免钥匙。覆盖提示在块头之前或之后、连续开尸和免费 Lapis 尸体。 |
| 3 | **已核对。Nucleus 命令忽略参数，切片用时和文档有出入。** `on`、`off` 都会取反。Crystal Nucleus 的时间仍记到 Mining。 [命令](../src/main/kotlin/com/skbprofitracker/features/commands/SkbProfitCommand.kt#L54) · [计时](../src/main/kotlin/com/skbprofitracker/tracker/ActivityBucket.kt#L622) | `on`、`off` 可重复执行。若要独立统计 Nucleus 用时，先定跑团起止，再验证普通晶洞挖矿仍归 Mining。命令、面板与文档对齐。 |
| 4A | **已回放。暂停时接任务导致下次击杀漏记。** 暂停接第二单，恢复后完成，击杀数只有 1/2。 [任务聊天](../src/main/kotlin/com/skbprofitracker/events/publishers/PurseWatcher.kt#L60) | 暂停期间也推进任务生命周期。恢复后完成的有效任务恰好记一次击杀。 |
| 4B | **已回放。Slayer 费用在类型延迟时丢失。** 已捕获 50,000 金币扣款。Boss 类型在 2.5 秒后才供给时，费用结算为空。 [费用结算](../src/main/kotlin/com/skbprofitracker/capture/SlayerCoinFlow.kt#L52) | Hub 接单后能按本次任务类型结算扣款。验证早到和迟到的侧边栏、切图及上一单类型残留。 |
| 5A | **已回放。暂停时仍记挖矿消耗品成本。** 在矮人矿区暂停时确认使用 Fiesta Flask，记录了一瓶成本。 [消耗品成本](../src/main/kotlin/com/skbprofitracker/tracker/CostLedger.kt#L193) | 暂停时确认的消耗不记成本。恢复后在 Hub 使用再进矿区的现有口径可正常工作。 |
| 5B | **已回放。暂停时取物状态污染下一次取物。** 暂停期间的 Sack 报告没有清除 `skipped`。恢复后第二次取物先被背包记账，后到的 Sack 减少却消耗了陈旧记录，账上留下 640 个虚增。 [取物状态](../src/main/kotlin/com/skbprofitracker/capture/CaptureBuffer.kt#L208) | 暂停期间对应通知可清理临时状态。恢复后第二次取物在缺少其他提示的条件下仍能撤销，账本增量为零。 |
| 6A | **已回放区域判定。** 区名为 `The End` 时 Voidgloom 匹配失败。 `Dragon's Nest` 正常。实际需要覆盖的区名以游戏侧边栏为准。 [区域表](../src/main/kotlin/com/skbprofitracker/tracker/SlayerRegions.kt#L11) | 有效 Voidgloom 任务在正确的末地刷怪区开始追踪，其他区域保持现有行为。 |
| 6B | **已回放暂停，源码确认续表范围。** Rift Boss 侧边栏保持暂停，现有 Boss 战自动续表只覆盖普通 Slayer。Rift 能通过连续攻击走通用恢复逻辑。 [续表](../src/main/kotlin/com/skbprofitracker/tracker/ActivityBucket.kt#L404) · [Boss 战恢复](../src/main/kotlin/com/skbprofitracker/tracker/ActivityBucket.kt#L586) | 确认 Rift Boss 战的产品口径。若与普通 Slayer 对齐，Boss 信号应按该口径恢复和续表，并在战斗结束后停止续表。 |

## 讨论中单独复现的问题

| 问题 | 现状与验收条件 |
| --- | --- |
| Forge 消耗留下 Bazaar 购买收据 | **已回放。** 买 600 个附魔钨矿，背包入库还在等待收据结算时被 Forge 消耗。Sack 随后报告 620 个真实掉落，残余收据误抵扣 600，只记 20。两种结算顺序都应记 620。 [背包减量](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L568) |
| Supercraft 过滤掉同名真掉落 | **已回放。** 合成 600 个附魔钨矿，加上 400 个真实掉落，Sack 合报 +1000。目前按成品名过滤整条，记 0。应只扣能匹配的合成量 600，留下 400。 [过滤分支](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L154) |
| Stash 转 Sack 的保护丢弃整批 | **源码确认。** 35 秒内跳过同一批次的所有增减。待采集确实混有正常掉落的消息。验收用例应覆盖只排除有证据的转存量。 [整批跳过](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L132) |
| Sack 窗口跨重置或切换活动 | **待定统计口径。** 划分切片用窗口起点，判断 Session 重置用到达时间。服务器只给汇总时，该批如何归属和如何处理跨重置需要明确。 [时间字段用法](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L141) |

## 第二轮

| 编号 | 问题与证据 | 验收条件 |
| --- | --- | --- |
| 7 | **已回放前导格式码。** 两段前缀只保留第一段，三段输入连续两次抛出 `IndexOutOfBoundsException`。颜色学习发生在背包快照推进前，因此同一件未缓存物品若持续触发，会打断后续扫描。外层捕获异常，客户端可以继续运行。普通组件样式的序列化最多输出颜色和一种装饰码，游戏内哪些物品会提供第三段仍待验证。 [前缀解析](../src/main/kotlin/com/skbprofitracker/utils/ItemUtils.kt#L179) · [背包扫描](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L341) | 解析一段、两段和三段以上前导码均正确。颜色学习失败时，背包仍能采集其余物品并推进快照。 |
| 8 | **已回放 Bazaar 卖出与 Sack 减量。** 构造卖出 500 个附魔 Mithril 的通知及 Sack `-500`，随后挖进 Sack 的 500 个全被抵消。预先入账 100 个背包真掉落时，售出先把这 100 撤销，后面新产出的 500 又只记 100。实际 Sell Sacks Now 消息组合仍待取样。 [Sack 移除](../src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt#L215) | 确认为出售的数量不撤销收益、不生成返还。出售和真正取物同批时按物品和数量处理。 |
| 9 | **已回放背包压缩。** 背包原有且已记 140 个 Mithril，又捡了 30 个并压缩 160 个。快照为原料 `-130`、成品 `+1`，账本计成等值 300 个原料，比实际 170 多记 130。完整 `-160` 的对照组能排除成品。 [压缩抵扣](../src/main/kotlin/com/skbprofitracker/capture/CaptureBuffer.kt#L174) | 能确认同一笔压缩时，此例记等值 170 个原料。覆盖整批压缩、多件成品和同拍存在独立库存变动的情况。 |
| 10 | **已回放宠物键。** 普通 Golden Dragon 得到 `GOLDEN_DRAGON;4+200`，皮肤星号进入键后变成 `GOLDEN_DRAGON_✦;4+200`。如果传入的格式化名称以 `§r§6` 开头，稀有度又会被判成 `0`。 [宠物键生成](../src/main/kotlin/com/skbprofitracker/utils/ItemUtils.kt#L85) | 带装饰的 100/200 级宠物也能生成正确的基础键和满级键。检查现有账本是否已有可明确识别的旧错误键，并避免纠正时重复计数。 |
| 11 | **两项已回放。** Hub 或暂停期间上报 Goblin Egg 减少，之后开 Nucleus 仍被记为成本。1 秒内三次同种蛋各减少 1，只记 1。单次扫描报减少 3 时会记全。 [材料挂账](../src/main/kotlin/com/skbprofitracker/tracker/CostLedger.kt#L152) | 按 Nucleus 的实际交付记录材料成本。区外丢弃与暂停期间操作不挂账。真实的多次交付均计入，重复观察同一次交付只计一次。 |
| 12 | **已回放区域解析。** `Stillgore Château` 变成 `Stillgore Chteau`，无法匹配 Rift 区名。另有一条缓存条件，`Area:` 缺失时即使侧边栏存在区名也不会解析。 [区域缓存和解析](../src/main/kotlin/com/skbprofitracker/utils/WorldUtils.kt#L42) | 重音和纯 ASCII 写法均命中。若设计为用区名补足缺失的 `Area:`，也要覆盖 SkyBlock 侧边栏尚在、Tab 世界名暂缺的场景。 |
| 13 | **已回放金额显示。** `999999000` 显示 `1000M`，负值显示 `-1000M`。 [数字格式化](../src/main/kotlin/com/skbprofitracker/utils/CommonUtils.kt#L100) | 舍入到下一级单位边界时显示 `1B` 或 `-1B`，同时验证较低单位的边界。 |

## 第三轮

| 编号 | 问题与证据 | 验收条件 |
| --- | --- | --- |
| 14 | **已回放实际账本。** 六种 Automaton Parts 和普通 Goblin Egg 都在 Mining 白名单，正常入账入口却在读取白名单前按成本专用物品拦截。七种分别喂入一件全部记 0，绿蛋对照记 1。 [白名单](../src/main/resources/assets/skbprofitracker/items.json#L2145) · [成本专用过滤](../src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt#L301) | 来源符合 Mining 规则的七种物品都能入账。实际交给 Nucleus 时仍可按成本归属，买入或搬运仍走已有排除。 |
| 15 | **源码核对，已回放扫描判定。** 聊天框也被计为打开的界面。普通开关聊天那一拍先推进背包快照，再跳过已看到的增量。聊天开着时 Mining 返回 `MENU_IGNORE`，Slayer 返回 `HOLD` 并有机会随后结算。关闭后 1499 ms 内是 `JUST_CLOSED`，1500 ms 时恢复普通判定。直接由服务器公告入账的物品有独立入口。 [界面关闭事件](../src/main/kotlin/com/skbprofitracker/events/EventBus.kt#L68) · [快照与开关界面](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L437) · [扫描判定](../src/main/kotlin/com/skbprofitracker/capture/ScanRules.kt#L71) | 用真实聊天界面验证开启、打开期间、关闭当拍和关闭后 1.5 秒内的背包入库。真实容器、Sack 和 Bazaar 继续使用各自的保护。 |
| 16 | **已回放 Nucleus 聊天奖励与实际账本。** 普通挖矿关闭时领 12 个 Flawed Ruby，奖励进入 Nucleus。随后原地开挖或同一连接内切去矮人矿区，新挖的 12 个都被旧抵扣吞掉。若先由真实奖励入库消耗抵扣，新挖的 12 个正常入账。另回放了反向顺序，先挖到 12 个，再在 5 秒内领同名 Nucleus 奖励，普通 Mining 的 12 个会被撤销。 [奖励入账](../src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt#L367) · [按物品抵扣和撤销](../src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt#L394) | 独立挖到的物品在奖励前后都完整保留。真正同一笔奖励先到背包、后到公告，或次序反过来，均只在 Nucleus 记一次。覆盖普通挖矿关闭时领宝箱、恢复追踪和同连接切图。 |

本地回放代码和日志放在 `build/sack-review/`。通过 `run.ps1 -Mode Audit`、`run.ps1 -Mode Additional` 和 `run.ps1 -Mode Third` 可重跑三轮。历史 Heart 记录缺失单独保留在聊天排查记录里。当前版本回放确认已经入账的 Heart 在制作项链后保留，另有 Supercraft 同名掉落漏记，见上表。

## 重构后的验证

- **对账**。背包与 Sack 同连接共用 [PickupReconciliation](../src/main/kotlin/com/skbprofitracker/capture/PickupReconciliation.kt)。Forge 快速消耗后真实 620 完整入账。第 1、5B、8、9 项的对照组通过。Supercraft 混合批次记 400，背包压缩记等值 170。第 16 项覆盖同连接切图、先挖后领奖以及奖励与新挖矿各自入账。
- **采集与活动**。第 2、4A、4B、5A、6A、6B、7、10、11、12、13、14 项的定向回放通过。第 15 项回放验证关闭聊天不会启动背包保护期，开启时的屏幕分类也已调整，游戏内开关界面仍待实测。第 3 项 `on/off` 已按参数设置，README 采用进入 Crystal Hollows 时自动开启普通 Mining 计时的现有产品口径。
- **Sack 与存档边界**。Sack 按窗口起点同时归属活动和判断重置，跨越重置且无法拆分的批次不会进入重置后被清空的统计。Stash 成功消息缺少逐物品数量，剩余不明正数会记录诊断，已匹配收据与负数仍可结算。若服务器只提供净增，按可观察的数量处理。已存在账本内的不规范宠物键需要单独核对。
- **验证范围**。仓库离线模拟通过 478 项，MAIN/ALPHA 隔离检查通过。26.2 和 26.3 通过 `check build`。Sell Sacks Now、Nucleus 实际交付和真实聊天界面仍需要游戏样本。现在 Nucleus 的快速多次库存减量可累计，晶洞外或暂停期间的减量不会挂账。

## 重构后复查

| 编号 | 修复与回放结果 |
| --- | --- |
| R1 | **Bazaar 一键卖袋。** 识别卖出汇总并按数量匹配签名 Sack 减量。能读取按钮来源时使用该来源。没有来源的汇总只允许匹配紧邻的一批，余量不能抵扣下一个批次。卖出 500 后，新挖的 500 全部入账。 [汇总解析](../src/main/kotlin/com/skbprofitracker/capture/NonLootDeliveries.kt#L49) · [批量对账](../src/main/kotlin/com/skbprofitracker/capture/PickupReconciliation.kt#L23) |
| R2 | **先一键卖背包再单品卖袋。** 汇总出售先解释背包减量，后续单品卖袋仍使用自己的收据。回放背包卖 64、Sack 卖 100 后，新挖的 64 全部入账。 [出售数量分配](../src/main/kotlin/com/skbprofitracker/capture/PickupReconciliation.kt#L41) |
| R3 | **Supercraft 成品进背包或未收录。** 简单压缩配方在聊天确认时单独记录原料，成品进入背包也能对应 Sack 原料减量。未知配方期间仅把独立确认的取物作为返还依据。两条路径均保留先前入账的 20 个与之后挖到的 80 个。 [配方对账](../src/main/kotlin/com/skbprofitracker/capture/PickupReconciliation.kt#L70) |
| R4 | **聊天期间的钱包。** 采集与 Purse 使用共同的界面判定。回放非阻挡界面下的 50,000 召唤费和 100 战斗金币，均正常处理。实际聊天 UI 待测试。 [钱包变化](../src/main/kotlin/com/skbprofitracker/events/publishers/PurseWatcher.kt#L113) |
| R5 | **右键战斗与 Boss 计时。** 常见 RCM 武器、短弓与原版投射武器的使用计为战斗信号。Boss 侧边栏可启动尚无强信号的计时，也能在信号清空后恢复。离线通过前缀武器 ID、短弓、普通弓和非武器的对照。 [战斗信号](../src/main/kotlin/com/skbprofitracker/tracker/ActivityBucket.kt#L240) |
| R6 | **Gummy Bear 成本。** 复用服务器槽位确认。Slayer 尾窗仍在相应刷怪区域时直接计入对应切片，在 Hub 预先使用则暂存，10 分钟内遇到的下一个有效 Slayer 切片结算一次。回放两种路径各记一次 Inferno，历史的无切片账目保留原状。 [消耗品确认与归属](../src/main/kotlin/com/skbprofitracker/tracker/CostLedger.kt#L148) |
| R7 | **相邻 bug。** Forge 或未知合成消耗的 Sack 负数，旧路径会先取消同名待结算背包拾取，再决定是否允许撤销。现在先判定来源歧义。回放 Forge 消耗 80 时独立的待结算 20 完整入账。 [取物证据与歧义分支](../src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt#L714) |

批量出售的汇总文本、未知配方与取物混在同一通知、服务器处理魔法或弓箭命中以及 Gummy 服务器槽位更新，仍需实际游戏样本。离线回放针对已知格式及可观察证据，无法从同一条缺少来源与明细的通知恢复唯一结果。
