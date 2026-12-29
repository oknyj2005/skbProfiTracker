# Gemini 独立审计与回归记录（2026-12-19）

基线工作树基于 `0.1.12`（含 GPT 至 `2026-12-19` 的 `QA_SETTLEMENT_EDGES.md` 改动）。主版本为 `26.3-fabric`，兼容版本为 `26.2-fabric`。本文先登记审计条目与状态，再记录本轮对优先项（#1、#2、#3）的真实类可控时钟复现、最小修复与双版本验证结果。

## 一、审计编号摘要

| 编号 | 类别 / 严重度 | 问题摘要 | 触发条件 | 证据位置 | 建议修复 | 验证状态 |
|---|---|---|---|---|---|---|
| #1 | 确定问题 / 高 | `MAIN` 切世界/断线前 `captureScope` 清零导致已入队背包收益被丢弃且断线收尾失效 | ① `MAIN` 侧边栏在 `WorldChangedEvent` 前被移除/短暂离开 SkyBlock 侧边栏（`onServerScoreboardChanged` 或中间 tick 调 `refresh()` 令 `readyForCapture=false`）；② Esc 断线/经大厅断线时 `captureScope` 已为 `null` | `TrackingEnvironment.kt` L49-58, L72-108；`ClientPacketListenerMixin.java` L43-71；`PickupSettlement.kt` L38-49, L105-109, L199-224, L422-496；`ChatLootBlock.kt` L101-118；`CorpseLootPublisher.kt` L41-89；`ActivityBucket.kt` L341-350 | ① `onServerScoreboardChanged` 仅检查侧边栏冲突，不因短暂非 SkyBlock 清零 `readyForCapture`；② 切图与断线收尾（`onWorldChanged`、`finish`、`TrackingScopeClosing`、`GameClosedEvent`、`CorpseLootPublisher.finish`、`ChatLootBlock.onWorldChanged`/`onClosing`、`ActivityBucket.pickupTargetForSettlement`、`DeliveryBook.refreshDisputes`、`correctSplit`）对已确认且未冲突的同连接 `scope` 使用 `closingScope`/`canSettle(scope)`，活体采集仍严格要求 `captureScope` | **已复现并最小修复（26.3/26.2 均通过，含交叉复核补强）** |
| #2 | 确定问题 / 高 | `/pickupstash`（`all items` / 带数量）`lateStash` 抢跑 4-tick 背包扫描，误撤正常掉落并把旧 Stash 库存记为收益 | 正常掉落 `+N` 在 `600..2000ms` 前已入账；玩家执行 `/pickupstash` 且服务端槽位已进背包但尚未到下一次 4-tick 扫描（0–199ms）；`onStashChat` 先运行使 `pendingStash==false`，`lateStash` 误撤正常掉落并跳过正向交付拦截，随后扫描将旧库存入账 | `PickupSettlement.kt` L252-265, L309-319；`InventoryItemPickupPublisher.kt` L68, L312-323, L347-416 | 在 `InventoryItemPickupPublisher.onChat` 收到 `You picked up ... stash!` 且 `isInventoryLoaded` 时，先复用同一 `now` 调用 `detectInventoryChangesAt(now)`（消除聊天与预扫描跨毫秒漂移；`onGuiClosed` 同步复用同一 `now`），使已到包的新增立刻进入 `engine.inventory`。若实服存在“聊天包早于槽位包跨 tick 到达”的顺序（无数量 `all items`），仍保留为条件与未实服验证项 | **已复现并最小修复（26.3/26.2 均通过，含跨毫秒时钟漂移验证；子情形 2B 未实服验证）** |
| #3 | 确定问题 / 高 | `Total` 重置后跨越重置时刻的 `[Sacks]` 批次跳过 `noteWithdrawal`，导致重置后的取袋变成纯收益 | `t0` 重置 `Total`；`t0+200ms` 从 Sack 取物入队 `sackCandidate`；`t0+500ms` 到达 `Last 5s.` 的 `-N` 批次，窗口起点 `observedAt < totalResetAt` 使 `poolPrefix == null`，L264 直接跳过 `noteWithdrawal` | `SacksItemPickupPublisher.kt` L117, L178-285；`BucketLedger.kt` L761-762；`PickupSettlement.kt` L502-544 | ① 新增 `spansPostTotal = target != null && BucketLedger.acceptsTotal(target, batch.receivedAtMs)`，仅在 `bucket == null || !spansPostTotal` 时跳过 `noteWithdrawal`（阻止纯重置前排队批次吞掉重置后新掉落），仅在 `poolPrefix != null` 时写入压缩池（保留 `L3` 护栏）；② 当 `poolPrefix == null` 时对同批压缩产物仍从同批 `removed` 扣除直接原料，防止同批压缩原料漏入 `noteWithdrawal` 误吞重置后新掉落 | **已复现并最小修复（26.3/26.2 均通过，含同批压缩护栏）** |
| #4 | 确定问题 / 高 | 原生 `/gfs` 消息 `Moved <N> <Item> from your Sacks to your inventory.` 未解析 | 活跃 Mining/Slayer 中执行 `/gfs`，且 `[Sacks]` 减量延迟 >7s、或同拍混有真掉落、或入包即压缩 | `InventoryItemPickupPublisher.kt` L107, L388-398；`PickupSettlement.kt` L517-520；对照 `docs/DESIGN.md` L72 与参考实现 | 增加锚定正则匹配原生 `/gfs` 提示并走取袋记录，同时锚定 `SACK_GRAB` | 暂缓（待实服确认消息细节及下一批安排） |
| #5 | 确定问题 / 高 | 容器内右键半组、部分 `QUICK_MOVE` 或双击 `PICKUP_ALL` 后立即按 Esc 将仓库物品计为收益 | 箱子/末影箱/背包内未等槽位同步即 Esc，实际入包少于整格数量或 `PICKUP_ALL` 未记录 | `MultiPlayerGameModeMixin.java` L28-35；`InventoryItemPickupPublisher.kt` L197-211；`ContainerTransferTracker.kt` L41-46, L111-127 | 透传 `ContainerInput` 与 `buttonNum`，处理右键半组与 `PICKUP_ALL`，并对 `clicked` 回退允许合理部分核销 | 暂缓（本轮聚焦 #1–#3） |
| #6 | 部分复核说明 / 中 | `DeliveryBook` 争议收据到期/切图时核销 `NonLootDeliveries` 收据 | ① 同图 3s 场景经核对 `SettlementEdges.java` L66-74 与 `AuditFixes.java` L105-115 为**既有刻意设计口径**（争议期间不让后续另一渠道自动抵扣，保留待复核）；② 切图 `closing=true` 时立刻消费仍可能到来的跨图 Sack 购买收据仍为待评估边界 | `DeliveryBook.kt` L100-104, L152-170, L224-235；对照 `SettlementEdges.java` L66-74 | 同图口径维持现状不改；切图 `closing` 行为需结合跨图 Sack 购买实服样本再定 | 同图口径已确认；切图边界暂缓 |
| #7 | 确定问题 / 中高 | `SlayerDropSettlement` 未公告翻倍实到先入账，2–5s 后延迟公告 + `JACKPOT` 再次翻倍（4×） | 佩戴头盔时 `6x` 先到且 >2s 后结算入账，2–5s 内补到 `3x` 公告并接 `JACKPOT` | `SlayerDropSettlement.kt` L16-22, L56-62, L290-305, L334-355 | `announce` 关联已有 `arrived` 事件时同步更新公告基础量与头盔标志 | 暂缓（本轮聚焦 #1–#3） |
| #8 | 确定问题 / 中 | 26.3 主版本与 26.2 兼容版本构建/CI/部署配置仍以 26.2 为主 | 默认构建、`.github/workflows/build.yml`、`tools/deploy.sh` 均只构建/拒绝非 26.2 | `versions/mainProject`、`settings.gradle.kts`、`root.gradle.kts`、`.github/workflows/build.yml`、`tools/deploy.sh` | 统一双版本构建与默认主版本 | 不在本次修改范围（按指令不改发布/CI） |
| #9 | 确定问题 / 中 | `message.contains("Auction")` 宽泛匹配在后台拍卖通知或玩家聊天时吞掉 5 秒背包收益 | 活跃追踪期间收到 `[Auction] ... bought your ...` 或聊天出现 `Auction` | `InventoryItemPickupPublisher.kt` L372-376, L685 | 改为精确锚定的拍卖入包提示（或仅依赖已有的 `PurchaseDelivery` 与拍卖行关闭窗口） | 暂缓（本轮聚焦 #1–#3） |
| #10 | 确定问题 / 中 | ① `SacksItemPickupPublisher` 的 `compactionHappened` 为整批布尔值，误把同批无关取物放入 10 分钟压缩池；② `CaptureBuffer.noteCompactionInput` 累加不刷新时间 | ① 同批 A 压缩且 B 有未匹配移除；② `noteCompactionInput` 在旧桶临近 10 分钟到期前累加新量 | `SacksItemPickupPublisher.kt` L183, L270-273；`CaptureBuffer.kt` L21-28, L104-109 | ① 改为按父原料集合记录；② `compactionInputs` 改为分条队列过期 | 暂缓（本轮聚焦 #1–#3） |
| #11 | 确定问题 / 中 | `PriceCache.refreshAuctions` 未判断 `isNumber`，非数字 JSON 原始值中断整批价格刷新 | 拍卖 API 返回任意字符串/布尔元数据字段 | `PriceCache.kt` L103-108, L127-131 | 检查 `element.asJsonPrimitive.isNumber` 与 `isFinite()` | 暂缓（本轮聚焦 #1–#3） |
| #12 | 确定问题 / 中低 | ① `CorpseLootPublisher` 省钥匙提示未判暂停且未锚定；② `ActivityBucket.checkTeleport` 读取 20-tick 滞后 `WorldUtils` 区名；③ Nucleus 材料丢弃重捡未撤回 `pendingNucleus` | 对应边界操作 | `CorpseLootPublisher.kt` L24, L65-69；`ActivityBucket.kt` L315-321；`WorldUtils.kt` L13-32；`CostLedger.kt` L111-139 | 分别加暂停门控与锚定、跳变时即时读区名、撤回对应挂账 | 暂缓（本轮聚焦 #1–#3） |
| H1–H4 | 假设 / 中–低 | H1 头盔结果中 `◆ Snake Rune I`/`Smite VI` 命名；H2 宠物满级消息组件空格位置；H3 非 `InventoryScreen` 副手交换；H4 无明细非分页 Stash 转袋分两批 | 依赖实服组件格式或服务端行为 | `SlayerDropAnnouncements.kt` L21-55；`PetLevelUpPublisher.kt` L14；`InventoryItemPickupPublisher.kt` L692-725；`StashRecovery.kt` L244-248 | 采集实服样本后再决定是否调整，不凭猜测扩大归因 | 未实服验证 |
| P1–P3 | 性能与体积优化 | P1 4-tick 扫描每拍对未跟踪物品反复 `CustomData.copyTag()` 深拷贝；P2 HUD 每帧 `currentTarget()`/`Enum.valueOf` 分配；P3 67 个 `FunctionReferenceImpl` 类（~64KB）+ 编译器瘦身参数（~20–30KB）+ 死代码与未用 Gradle 插件 | 常态运行 / 打包 | `ItemUtils.kt` L33-40；`InventoryItemPickupPublisher.kt` L730-809；`ProfitOverlay.kt` L104；`BucketLedger.kt` L131-149, L275-279；`build.unobfuscated-26.x.gradle.kts` L11-13, L75-79 | 按需排期优化（实测 `items.json` 仅 8KB 压缩、ZIP-9 反而变大，已排除） | 已实测取证，本轮不做重构 |

---

## 二、优先项（#1、#2、#3）回归复现与验证记录

回归夹具位于 `tools/replay/GeminiAudit20261219.java`（已接入 `tools/replay/replay.ps1` 的 `$r2` 序列），直接运行当前真实生产编译类（`versions/26.3-fabric/build/classes/kotlin/main` 与 `versions/26.2-fabric/build/classes/kotlin/main`）、可控时钟（`Fixture` + `GuiUtils.time`）、独立内存账本（`PersistentDataManager` mock）与真实 `OfflineScope` / `ConnectionEnvironment`。修前复现直接在未修改任何生产 `.kt` 代码的既有双版本字节码上执行，双版本（26.3 与 26.2）修前与修后每一项数值完全一致。

### 2.1 修前 vs 预期 vs 修后明细（`GeminiAudit20261219`，共 40 项断言，格式为 `Session/Total`）

#### #1：`MAIN` 切世界 / 断线的 `captureScope` 收尾

| 场景编号 | 测试内容（含对照/相邻/边界/跨 scope/Session-Total） | 修前实际 (26.3 & 26.2) | 预期 | 修后实际 (26.3 & 26.2) | 结论 |
|---|---|---:|---:|---:|---|
| `#1a` | `readyForCapture=false` 后切图，已满 600ms 等待期的背包收益 `4` 正常结算 | `0/0` (FAIL) | `4/4` | `4/4` (PASS) | 修复验证 |
| `#1a-adjacent` | 切图恢复后相邻真实新增 `+3`（总计 `4+3`） | `3/3` (FAIL) | `7/7` | `7/7` (PASS) | 修复验证 |
| `#1b` | `Umber Corpse` 战利品块未收尾时 `readyForCapture=false` 切图，补记 `UMBER_KEY` 成本 | `0/0` (FAIL) | `1/1` | `1/1` (PASS) | 修复验证 |
| `#1c (TrackingScopeClosing)` | 断线事件（`readyForCapture=false`）结算已满等待期背包收益 `4` + 二次 `finish` 幂等 | `0/0` / `0/0` (FAIL) | `4/4` / `4/4` | `4/4` / `4/4` (PASS) | 修复验证 |
| `#1c (GameClosedEvent)` | 关游戏事件（`readyForCapture=false`）结算已满等待期背包收益 `4` + 二次 `finish` 幂等 | `0/0` / `0/0` (FAIL) | `4/4` / `4/4` | `4/4` / `4/4` (PASS) | 修复验证 |
| `#1c-sack` | 断线事件（`readyForCapture=false`）结算已满 600ms 延迟期的待处理 `[Sacks]` 批次 `+6` | `0/0` (FAIL) | `6/6` | `6/6` (PASS) | 修复验证（发现并同步修复 `ActivityBucket.pickupTargetAt` 收尾路径） |
| `#1c-mixed` | 混合交付（Bazaar 10 + Stash 5 + 真掉落 3 = 18）在 `readyForCapture=false` 断线时仅结算真掉落 `3` | `0/0` (FAIL) | `3/3` | `3/3` (PASS) | 修复验证 |
| `#1d-control` | 未满 600ms（100ms）增幅切图不强记 + 标记 `TRANSFER` 复核；断线不强记 | `0/0` (PASS) / `TRANSFER=0` (FAIL) / `0/0` (PASS) | `0/0` / `TRANSFER=1` / `0/0` | `0/0` / `TRANSFER=1` / `0/0` (PASS) | 修复验证 |
| `#1e-conflict` | 同连接出现 `alpha.hypixel.net` 冲突后（`CONFLICT`），切图/断线绝不写入 | `0/0` (PASS) | `0/0` | `0/0` (PASS) | 安全不串账 |
| `#1e-cross-scope` | 切至 `ALPHA` 后旧 `MAIN` 会话触发切图/断线，既不写 `MAIN` 也不写 `ALPHA` | `0/0` & `0/0` (PASS) | `0/0` & `0/0` | `0/0` & `0/0` (PASS) | 跨 scope 隔离 |
| `#1e-null-ledger` | `PersistentDataManager.activeData == null`（损坏账本）时切图/断线不抛异常不写入 | `0/0` (PASS) | `0/0` | `0/0` (PASS) | 安全护栏 |
| `#1f` | 观测后重置 `Session` 再 `readyForCapture=false` 切图：`Session=0, Total=4`；重置 `Total` 则双方均拒记 `0/0` | `0/0` (FAIL) / `0/0` (PASS) | `0/4` / `0/0` | `0/4` / `0/0` (PASS) | Session/Total 独立 |

> 说明：修前复现时 `#1c` 夹具初版使用领先于 `System.currentTimeMillis()` 的模拟时间；修后验证暴露了 `PickupSettlement.registerFinalSettlement()` 调用真实 `System.currentTimeMillis()`（未由 `Fixture` 改写），遂将 `#1c`/`#1c-sack`/`#1d-control` 观测时间置于墙钟前 `1800ms`/`2000ms`/`100ms` 以直接命中真实 `EventBus` 回调（修前在 L200 `captureScope != scope` 处即已提前返回，故修前必为 `0/0`）。此外，实服代理下 `onServerScoreboardChanged` 的具体包序未在实服抓包验证，因此修复同时覆盖了源头（仅检冲突不误清 `readyForCapture`）与收尾层（`closingScope`/`canSettle`）。

#### #2：`/pickupstash` 聊天领先 4-tick 背包扫描

| 场景编号 | 测试内容 | 修前实际 (26.3 & 26.2) | 预期 | 修后实际 (26.3 & 26.2) | 结论 |
|---|---|---:|---:|---:|---|
| `#2a` | 正常掉落 `+5 Tungsten` 已入账 650ms，随后旧 Stash `+640` 到包且 `all items` 聊天早于下一次 4-tick 扫描 | `640/640` (FAIL：误撤正常 5 且误记旧库存 640) | `5/5` | `5/5` (PASS) | 修复验证 |
| `#2a-adjacent` | 紧随 `#2a` 的真实掉落 `+12` | `652/652` (FAIL) | `17/17` | `17/17` (PASS) | 修复验证 |
| `#2b` | 溢出回补：`overflow` 发生于 `Session` 重置之前，重置后正常 `+5` 入账，随后 `+640` 回补在扫描前到达 + `all items` | `645/645` (FAIL：640 被当作重置后新掉落记入 `Session`) | `5/645` | `5/645` (PASS) | 修复验证（Session/Total 独立） |
| `#2c` | 带数量自动压缩：`1 E` 入账 650ms 后 `160 T` 自动压缩成 `+1 E` 到包且聊天先于扫描 | `1/1` (PASS：但修前实为“误撤旧 1 + 误记新 1”两错抵消) | `1/1` | `1/1` (PASS) | 正常保持 |
| `#2c-raw` | 带数量未压缩：`1 E` 入账 650ms 后 `160` 原矿 `T` 到包且 `160 items` 聊天先于扫描 | `E=0/0`, `T=160/160` (FAIL：误撤合法 `1 E` 且误记旧 `160 T`) | `E=1/1`, `T=0/0` | `E=1/1`, `T=0/0` (PASS) | 修复验证 |
| `#2d-control` | 正常对照 `S1 late`（200 先入包 650ms 后才聊天，聊天后 350ms 真掉落 +64） | `64/64` (PASS) | `64/64` | `64/64` (PASS) | 对照无回归 |
| `#2e` | `Session` 重置后旧 Stash `+640` 在扫描前到达 + `all items` | `0/5` (PASS) | `0/5` | `0/5` (PASS) | Session/Total 独立 |
| `#2f-cross-scope` | `MAIN` 已入账 `+5`，切至 `ALPHA` 后在扫描前领取旧 Stash `+640` | `MAIN=5/5`, `ALPHA=0/0` (PASS) | `MAIN=5/5`, `ALPHA=0/0` | `MAIN=5/5`, `ALPHA=0/0` (PASS) | 跨 scope 隔离 |

> 条件与未实服验证项（子情形 2B）：本修复解决了“服务端物品槽位包已入包、客户端尚未到 4-tick 扫描周期”的客户端扫描竞态（`isInventoryLoaded` 门控同时确保世界加载稳定前不触发额外基线检测）。若实服存在“无数量 `all items` 聊天包先于物品槽位包跨 tick 到达”的极端顺序，当拍背包尚无新物品，客观上与 `S1 late`（已入账 650ms 的旧 Stash 补发聊天）无法区分；本轮不凭猜测扩大归因或破坏 `S1 late` 语义，保留为条件边界。

#### #3：`Total` 重置跨越 `[Sacks]` 取袋批次

| 场景编号 | 测试内容 | 修前实际 (26.3 & 26.2) | 预期 | 修后实际 (26.3 & 26.2) | 结论 |
|---|---|---:|---:|---:|---|
| `#3a-setup` / `#3a-after-reset` | 预挖 `100` 后重置 `Total` 归零 | `100/100` -> `0/0` (PASS) | `100/100` -> `0/0` | `100/100` -> `0/0` (PASS) | 基线确认 |
| `#3a` | `Total` 重置后取袋 `640`，随后收到跨越重置时刻的 `[Sacks] -640 (Last 5s.)` | `640/640` (FAIL) | `0/0` | `0/0` (PASS) | 修复验证 |
| `#3a-adjacent` | 紧随 `#3a` 的真实背包 `+7` 与重置后新鲜 Sack `+9` | `656/656` (FAIL) | `16/16` | `16/16` (PASS) | 修复验证 |
| `#3b` | `Total` 重置后同拍混合取袋 `640` + 真掉落 `15`，随后收到跨越批次 `-640` | `655/655` (FAIL) | `15/15` | `15/15` (PASS) | 修复验证 |
| `#3c-L3-guard` | `L3` 回归护栏：跨越 `Total` 重置的未匹配 `-160 Tungsten` 不得污染重置后压缩池（后续 `+1 Enchanted Tungsten` 必须保留） | `1/1` (PASS) | `1/1` | `1/1` (PASS) | 护栏保持 |
| `#3c-pre-queued` | 纯重置前排队批次（`receivedAtMs < totalResetAt`）的 `-160 Tungsten` 延迟触发时，不得吞掉重置后新鲜背包掉落 `+160` | `160/160` (PASS) | `160/160` | `160/160` (PASS) | 护栏保持 |
| `#3d-boundary` (`observedAt = resetAt - 1`) | 精确边界：批次含 `+12` 与 `-640`，起点早于 `Total` 重置 1ms（拒记旧 `+12` 且核销新 `-640`） | `640/640` (FAIL) | `0/0` | `0/0` (PASS) | 边界修复 |
| `#3d-boundary` (`observedAt = resetAt`) | 精确边界：起点恰好等于 `Total` 重置（接受 `+12` 且核销 `-640`） | `12/12` (PASS) | `12/12` | `12/12` (PASS) | 边界保持 |
| `#3e` | 仅重置 `Session`（不重置 `Total`），跨越批次含 `+20` 与 `-640` | `0/120` (PASS) | `0/120` | `0/120` (PASS) | Session/Total 独立 |
| `#3f-cross-scope` | 切至 `ALPHA` 后注入旧 `MAIN` 批次（`+99 / -15`），不得修改 `MAIN` 或 `ALPHA` 真实 `+15` | `MAIN=0/0`, `ALPHA=15/15` (PASS) | `MAIN=0/0`, `ALPHA=15/15` | `MAIN=0/0`, `ALPHA=15/15` (PASS) | 跨 scope 隔离 |

### 2.2 本轮最小修改涉及文件

- 生产代码（共享源码，双版本 26.3 / 26.2 一致编译）：
  - `src/main/kotlin/com/skbprofitracker/capture/NonLootDeliveries.kt`
  - `src/main/kotlin/com/skbprofitracker/capture/PickupSettlementEngine.kt`
  - `src/main/kotlin/com/skbprofitracker/environment/TrackingEnvironment.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/PickupSettlement.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/DeliveryBook.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/SacksItemPickupPublisher.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/InventoryItemPickupPublisher.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/ChatLootBlock.kt`
  - `src/main/kotlin/com/skbprofitracker/events/publishers/CorpseLootPublisher.kt`
  - `src/main/kotlin/com/skbprofitracker/tracker/BucketLedger.kt`
  - `src/main/kotlin/com/skbprofitracker/tracker/CostLedger.kt`
  - `src/main/kotlin/com/skbprofitracker/tracker/ActivityBucket.kt`
- 回归与文档：
  - `tools/replay/GeminiAudit20261219.java`（新增，共 95 项断言）
  - `tools/replay/GuiUtils.java`（新增默认 0 的 `step` 字段以支持多时钟读取的毫秒漂移回归，不影响既有套件）
  - `tools/replay/replay.ps1`（将 `GeminiAudit20261219` 加入 `$r2`）
  - `docs/QA_GEMINI_AUDIT_20261219.md`（新增）
- 未改动任何发布/CI/部署/版本配置（`.github/workflows/build.yml`、`tools/deploy.sh`、`gradle.properties`、`settings.gradle.kts`、`root.gradle.kts`、`versions/mainProject` 均保持原样），保留 GPT 与用户已有全部工作树改动。

### 2.3 实测命令与双版本验证结果（最终状态，纯离线缓存 + 本机 JDK 25 `D:\JDK\JDK25\jdk-25.0.5+8`）

| 命令 | 结果 | 关键输出 |
|---|---|---|
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; .\gradlew.bat --offline -Penable26_3=true check build` | **PASS** (exit 0) | `BUILD SUCCESSFUL in 31s`；产出 `build/versions/skbProfiTracker-0.1.12+26.3-fabric.jar` (`922,575 B`) 与 `build/versions/skbProfiTracker-0.1.12+26.2-fabric.jar` (`922,575 B`) |
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; & 'C:/Program Files/Git/bin/bash.exe' tools/sim/run.sh` | **PASS** (exit 0) | `ALL 694 CHECKS PASSED` |
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; .\tools\replay\replay.ps1 26.3` | **PASS** (exit 0) | `UpgradeQA 175/0`、`Additional 17/0`、`Verify 6/6`、`Mixed 18/0`、`Recheck 100/0`、`ClockCheck 5/5`、`CrossProbe 81/0`、`CrossClock 10/10`、`ReceiptChecks 64 PASS`、`Follow 101/0`、`Permutations 1200/0`、`Ordering 480/0`、`Transitions 14/0`、`DeliveryRegression GEMS PASS`、`AuditClock 13/13`、`ReportChecks PASS`、`R2Delivery PASS`、`R2Compaction 42`、`R2Slayer 90`、`R2Stash 16/0`、`SettlementEdges PASS`、`AUDIT261219 TOTAL 95 FAIL 0`、`Closing 7/0` |
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; .\tools\replay\replay.ps1 26.2` | **PASS** (exit 0) | 与 26.3 完全一致，全套件通过（含 `AUDIT261219 TOTAL 95 FAIL 0`、`Closing 7/0`） |
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; .\tools\replay\audit.ps1 26.3` | **PASS** (exit 0) | `AUDIT 94 FAIL 0`、`INPUT 86 FAIL 0` |
| `$env:JAVA_HOME="D:\JDK\JDK25\jdk-25.0.5+8"; .\tools\replay\audit.ps1 26.2` | **PASS** (exit 0) | `AUDIT 94 FAIL 0`、`INPUT 86 FAIL 0` |

### 2.4 交叉审查线索逐项核验与第二轮最小修复（共 7 项线索）

| 交叉审查线索 | 现态核验结论 | 修前实际 (26.3 & 26.2) | 预期 | 修后实际 (26.3 & 26.2) | 最小修复与护栏 |
|---|---|---|---|---|---|
| 1. Sack 批次关闭后下游仍查 `captureScope` | `ActivityBucket.pickupTargetAt` 已在首轮改为 `pickupTargetForSettlement`；复查发现 `PickupSettlement.runTick` L155 仍调 `stashTarget(now)`（依赖 `captureScope`），及 `prepareSack`/`correctSplit`（见 4、6） | `#1c-sack` 首轮修前 `0/0` | `6/6` | `6/6` (PASS) | `runTick` 在 `allowClosing` 下跳过 `stash.validateTarget`；收尾目标仅查历史 `bucketHistory` |
| 2. Stash 聊天与预扫描分别读时钟 | **证实生产缺陷**：`InventoryItemPickupPublisher.kt` L355 与 L408 两次读 `System.currentTimeMillis()`，时钟前进 `+1ms` 即令 `now - gain.at = -1`，`pendingStash`/`matchStash` 全失效 | `#2g-all` (`+1ms`/`+5ms`): `640/640`；`#2g-raw` (`+1ms`): `E=0/0, T=160/160`（`0ms` 对照 PASS） | `5/5`；`E=1/1, T=0/0` | `5/5`；`E=1/1, T=0/0` (PASS) | 保留 `detectInventoryChanges(Boolean, Boolean)` 原签名（护住 `UpgradeQA` 反射），抽 `detectInventoryChangesAt(now, ...)` 由 `onChat` 与 `onGuiClosed` 共享单次 `now` |
| 3. 跨 `Total` 重置的未释放/跨越批次 | ① 纯重置前排队批次（`receivedAtMs < totalResetAt`）已由 `spansPostTotal` 护住（`#3c-pre-queued` `160/160`）；② **新证实生产缺陷**：跨越 `Total` 重置批次（`observedAt < totalResetAt <= receivedAtMs`，`poolPrefix == null`）若含同批压缩（`+1 E, -160 T`），L200 跳过扣除导致 `-160 T` 漏入 `noteWithdrawal` 吞掉重置后新鲜 `+160 T`；③ 未证实/维持设计：跨 `Session` 重置的 `matchWithdrawal` 受 `evidenceThrough`/`deliveryCutoff` 既有设计约束，不改口径 | `#3g`: `0/0`；`#3g-mixed`: `T=0/0, M=0/0`；`#3h` (`ALL` 过滤): `0/0` | `#3g`: `160/160`；`#3g-mixed`: `T=160/160, M=0/0, E=0/0` | `#3g`: `160/160`；`#3g-mixed`: `T=160/160, M=0/0, E=0/0`；`#3h`: `0/0` (PASS) | `poolPrefix == null` 分支对同批直接/二阶压缩原料从同批 `removed` 扣除（绝不写跨批压缩池、绝不入账旧产物） |
| 4. Forge split `correctSplit`/`currentForDelivery` 关闭权限 | **证实生产缺陷**：`PickupSettlement.kt` L107 写死 `it.item.currentForDelivery`（`allowClosing=false`），`PENDING` Forge 拆分认领在 `readyForCapture=false` 断线时无法撤销暂记 `2` 并重复入账补发 `2` | `#1g`: `4/4`；`#1g-control (CONFLICT)`: `2/2` | `#1g`: `0/0`；`#1g-control`: `2/2`；`#1g-session-reset (true/false)`: `0/4` | 全部 PASS（`#1g`: `0/0`、`CONFLICT`: `2/2`、`session-reset`: `0/4`） | L107 改为 `it.item.isCurrentForDelivery(settlingClose)` |
| 5. 直接断线的 `Corpse` 成本 | **证实生产缺陷**：无 `WorldChangedEvent` 直接断线或关游戏时未触发 `CorpseLootPublisher` 收尾，已记尸体数与奖励但丢钥匙成本；且必须在 `PersistentDataManager.init()` 落盘前执行 | `#1h (TrackingScopeClosing/GameClosedEvent)`: `0/0` | `1/1`（二次关闭幂等 `1/1`；省钥匙/暂停/CONFLICT/跨 scope 均 `0/0`） | 全部 PASS（9 项断言全通过） | `ChatLootBlock.onClosing(scope)` + `CorpseLootPublisher.finish(scope)`，挂入 `PickupSettlement.registerFinalSettlement()`（位于 `SkbMod.kt` L61，`PersistentDataManager.init()` 之前，且不改 `CorpseLootPublisher.init()` lambda 序号） |
| 6. Bazaar 争议重检关闭权限 | **证实生产缺陷**：`excludeDelivery`（L487）与 `prepareSack`（L494）调 `deliveries.refreshDisputes` 未传 `settlingClose`，`readyForCapture=false` 时活体信用被视为空而误清争议，吞掉后续独立 `+5` 真掉落 | `#1i-sack`: `10/10`；`#1i-inv`: `10/10` | `#1i-sack`: `15/15`；`#1i-inv`: `15/15`；`#1i-control (Session reset)`: `0/10` | 全部 PASS（`15/15`、`15/15`、`0/10`） | 两处改传 `settlingClose`；`Session` 重置后因 `sessionRevision` 变化仍会正常解除争议 |
| 7. Java 反射重载与回放时钟一致性 | 核验全部 `tools/replay/**/*.java` 反射目标：`BucketLedger.add`/`reverseCredit`、`CostLedger.onCorpseOpened`、`InventoryItemPickupPublisher.detectInventoryChanges(Boolean, Boolean)`、`CorpseLootPublisher.init$lambda$1`、`Session.tick` 均保持单一原签名与原 lambda 编号；`#1c`/`#1c-sack`/`#1d-control` 对齐墙钟防 GC 抖动 | 26.2 曾因 `$default` 重载触发 `ReportChecks` 反射异常（已修复） | 双版本 `replay.ps1` + `audit.ps1` 全绿 | 26.3 & 26.2 均 100% PASS | 使用独立内部方法名而非在反射方法上追加默认参数；保留 `Fixture.java` 原样，在 `GuiUtils.java` 增加默认 0 的 `step` 覆盖跨毫秒测试 |

### 2.5 第三轮 GPT 静态反例（`#X03`–`#X06`）及两项附加核查结果

| 编号 / 反例 | 核验结论与真实调用链 | 修前实际 (26.3 & 26.2) | 预期 | 修后实际 (26.3 & 26.2) | 最小修复与边界限制 |
|---|---|---|---|---|---|
| `#X03`（跨 Total 重置未匹配 `-160` 吞真矿） | **证实**：`t=0` 重置 Mining Total -> `t=500` `[Sacks] -160 Tungsten (Last 5s.)`（`poolPrefix=null, spansPostTotal=true`）-> `t=1100` `applySettledBatch` 调 `noteWithdrawal` L572 写入 `buffer.notePendingWithdrawal(T, 160, 500)` -> `t=1300` 真矿 `+160` 入包被 `afterTransfers` L352 `takePendingWithdrawal` 吞掉 | `#X03`: `0/0` (FAIL)；对照 `#X03-ctrl-sack-gui` `0/0`、无重置 `#X03-ctrl-no-reset` `0/0` | `#X03`: `160/160`；对照均 `0/0` | `#X03`: `160/160`；对照均 `0/0` (PASS) | `noteWithdrawal` 新增 `reservePending = (poolPrefix != null)`，跨 `Total` 重置批次仅核销已观测取袋（含 `+600ms` 内扫描到的 Sack GUI `sackCandidate`），不再投机写入 `notePendingWithdrawal`。限制：若重置后跨窗口内发生无聊天提示的非 Sack-GUI 取袋且槽位晚于 `[Sacks]` 超过 `600ms` 才入包，则无法由跨重置批次追补拦截 |
| `#X04`（跨 Total 重置多级压缩整数除法多扣 `800 Rough`） | **证实**：`Fine Jade +1`、`Flawed Jade -40`、`Rough Jade -4000`（两级比例均 80）；原 `remainingProducts = 1 - (40 / 80) = 1` 丢失已扣的 `40 Flawed`，向下误扣 `min(4000, 6400) = 4000 Rough`，吞掉本应留给真实取袋的 `800 Rough` | `#X04-spanning`: `800/800` (FAIL)；`#X04-spanning-mixed`（含 250 真矿）: `1050/1050` (FAIL)；无重置对照 `#X04-no-reset-ctrl`: `0/0` (PASS) | `0/0`；混合 `250/250`；对照 `0/0` | `0/0`；混合 `250/250`；对照 `0/0` (PASS) | `SacksItemPickupPublisher` `poolPrefix == null` 分支改为沿 `ItemTable.compactionRecipe` 逐级计算精确缺口（`needed = required - direct`，最多 5 级），与 `poolPrefix != null` 递归算术完全对齐，绝不写跨批压缩池 |
| `#X05`（Forge 拆分 4：先 2 入账、后 2 进 Sack 队列，600ms 内 `WorldChanged`） | **证实**：`onWorldChanged` 调 `engine.drainWorld` 清空 `engine.credits`，但 `engine.sacks` 与 `NonLootDeliveries` 中 `PENDING` Forge 认领仍存活；随后同连接换图恢复或 `finish` 触发 `takeSack -> confirm -> correctSplit`，因 `credits` 已空导致冲回失败并把后 2 重复入账 | `#X05-warp-recover`: `4/4` (FAIL)；`#X05-warp-finish`: `4/4` (FAIL)；无换图/无关新图 Bazaar/Session 重置对照均 PASS | `0/0` & `0/0`；反对照新图 Bazaar `2/2`、Session 重置 `0/4` | 全部 **PASS**（5 项全绿） | `NonLootDeliveries.hasProvisional` + `PickupSettlementEngine.drainWorld(onCreditCleared)` + `Session.carriedSplitCredits`：仅把匹配存活 `PENDING` Forge 暂记分段的信用转存至专用队列供 `correctSplit` 核销，保持 `engine.credits` 在切图时完全清空（不泄露给 `DeliveryBook`/`lateStash`/`noteWithdrawal`），且仍严格校核 `isCurrentForDelivery(settlingClose)` 与 `SACK_DELAY_MS` |
| `#X06`（Corpse 已开耗 key 未收尾时重置 `Session` 或 `Total`） | **证实**：`CorpseLootPublisher` 已在 `onStart` 记录 `pendingStartMs`，但 `CostLedger.recordCorpseKeyCost` 直接 `merge` 进 `sessionCosts`/`totalCosts`，未按 `BucketLedger.recordItemCost`（Nucleus/消耗品既有归属口径）校验 `resetAt` | 断线：`Session` 重置 `1/1`（预期 `0/1`）、`Total` 重置 `1/1`（预期 `0/0`）；正常 footer 关闭同为 `1/1`；重置后新开对照 `1/1` | `0/1`、`0/0`、footer `0/1` & `0/0`、新开 `1/1` 及幂等 | 全部 **PASS**（7 项全绿） | `BucketLedger.recordSettledItemCost`（复用 `recordItemCost` 既有 `TOTAL`/`SESSION` 边界判定并支持 `allowClosing`），`CostLedger.recordCorpseKeyCost` 传入 `CorpseLootPublisher` 的 `pendingStartMs`。注：回放中 `CorpseLootPublisher` 使用墙钟 `System.currentTimeMillis()`、`BucketLedger.reset` 使用 `GuiUtils.now()`，实服两者统一使用真实墙钟 |
| 附加 A：`stash` closing 跳过 `validateTarget` | **良性/无缺陷**：`Batch.Stash` 在 `onStashChat` 入队时已完成目标校验并移除 `overflows`；`finish` 中紧随 `runTick` 的 `onWorldChanged -> invalidateStash()` 立即清空剩余未领取溢出。`#1j` 验证已就绪 `Batch.Stash` 在 `readyForCapture=false` 断线时正常结算 `5/5` | `#1j`: `5/5` (PASS) | `5/5` | `5/5` (PASS) | 维持 `!allowClosing && stash.hasOverflow`，无额外改动 |
| 附加 B：Bazaar closing 争议状态 | **已对齐收尾权限 + 既有未证实风险留档**：`#1i-sack`/`#1i-inv` 已验证 `readyForCapture=false` 切图/断线期间不误清争议且保留 `ReviewReason.DELIVERY` 复核标记（`#1i-sack-review`/`#1i-inv-review` PASS）；`Session` 重置后合法清争议（`#1i-control` `0/10`）。未证实风险：`onWorldChanged` 中 `drainWorld`（清 `credits`）在 `deliveries.worldChanged` 之前执行，以及切图时退役争议收据对跨图迟到 Sack 购买的影响属既有 `#6` 边界，尚缺实服抓包样本，本轮不凭猜测改动 | `#1i-sack`/`#1i-inv` 及其 `DELIVERY` 标记均 PASS | 保留争议与 `DELIVERY` 标记 | 全部 **PASS** | 保持既有顺序，将跨图 Sack 争议行为继续标为未实服验证项 |

### 2.6 未处理风险与后续交接说明

> 说明：以上全部回放与模拟均为离线可控时钟验证，**不等同于 Hypixel 实服验证**（不部署，真实客户端包序、代理侧边栏刷新顺序、实服聊天格式差异仍需实服核验）。

1. **已记录但本轮暂缓的确定问题**：`#4`（原生 `/gfs` 提示）、`#5`（容器右键半组/`PICKUP_ALL` 后立即 Esc）、`#7`（未公告翻倍 Slayer 掉落延迟公告再翻倍）、`#9`（`contains("Auction")` 宽匹配）、`#10`（`compactionHappened` 整批布尔与压缩池不刷新过期）、`#11`（`PriceCache.refreshAuctions` 非数字原始值）、`#12`（省钥匙暂停门控/传送 20-tick 滞后/Nucleus 材料重捡撤回）。
2. **明确排除/不在本轮范围**：`#6` 同图 3s 争议收据口径已确认为既有设计（见 `SettlementEdges.java`）；`#8` 双版本发布/CI/部署脚本按要求未改动；`P1–P3` 性能与体积优化暂不做重构。
3. **需实服取证的边界与假设**：`#2` 子情形 2B（无数量 `all items` 聊天包早于槽位包跨 tick 到达）、`#1` 实服代理精确侧边栏/断线包序，以及 `H1–H4`。
