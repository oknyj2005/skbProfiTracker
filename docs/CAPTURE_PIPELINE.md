# How loot is captured

This is the short version of the pipeline, written down so future changes have a map. Every rule
here exists because a real duplicate or a real miss was traced back to that exact spot.

## How pickups arrive

| Entry point | Trigger | Latency |
|---|---|---|
| Inventory diff | `ClientTickEvent`, every 4 ticks (200 ms) | up to 200 ms |
| Sacks message | `[Sacks] +N Name (Sack)` | 0–60 s, Hypixel batches these |
| Stash pickup | Empty baseline, overflow in one tracked activity, then a named pickup with a stated or measured count | On successful pickup |
| Personal Slayer drop | Server announcement for a reward listed in `SlayerDropAnnouncements` | 2 s, longer if a helmet outcome needs confirmation |
| Loot block | `LAPIS CORPSE LOOT!` / `CRYSTAL NUCLEUS LOOT BUNDLE` | immediate |

These paths and explicit Slayer drop announcements converge on the ledger. The generated loot source lists decide whether a recognized key may enter an activity or named reward bucket.

## One gate for names

`ItemTable` maps the in-game display name (`Enchanted Mithril`, `[Lvl 1] Ghoul (LEGENDARY)`,
`Sharpened Claw Rune I`) to a price key (`ENCHANTED_MITHRIL`, `GHOUL;4`, `SNAKE_RUNE;1`) plus a
colour. Anything not in the table is dropped and reported once per name per five minutes:

```
[skbprofit] unknown loot: Glacite Powder x8870 (not in the item table, not counted)
```

When a new drop appears, the table is the file to edit — not the scanners.

## Settlement order

Each connection owns a `PickupSettlement.Session`. Its engine queues the original inventory
differences, their observation times and targets, and the delayed Sack batches. The inventory
wait is normally 600 ms and goes up to 2 seconds for a transaction or container. A queued
withdrawal takes precedence over the corresponding Sack candidate. Inventory, Sack, recovered
Stash and confirmed Slayer gains post through `Session.post`. Corpse and Nucleus retain their
separate final reward lists.

`DeliveryBook` groups incoming receipts by key and reads the live balances. `ReceiptPlanner`
computes a proposed allocation by time interval, source and available quantity. Each edge
links a receipt ID to a credit ID. The ledger validates the complete correction against both
live views before reducing either. A failed plan leaves the original credits intact.
Unresolved competing receipts expire into `/skbprofit review`. A valid later packet may still
correct a posted amount. See [regression and replay instructions](SETTLEMENT_REGRESSION.md).

## Attribution: which bucket gets it

Mining splits into `Mining`, `Corpse` and `Nucleus`. Only the loot-block path can write the latter
two. The inventory diff writes `Mining`. An observed reward line can explain a matching future
inventory gain or Sack batch in the delivery window.

Slayer picks the active quest type (`Revenant Horror`, `Tarantula Broodfather`, …) from the
sidebar, and keeps the last one seen so a boss's loot still lands after the quest line disappears.

For a listed Revenant reward such as Severed Hand, the personal drop announcement supplies
the item and quantity even with a full inventory. A later `From stash` line followed by
`all items` supplies no count and cannot independently establish a new drop. When a Sack
report covers several kills, an exact quantity match across its time window takes priority
over the closest announcement.

Stash overflow messages identify the stash type and leave the items and quantities unspecified.
The preview can recover a single identified item when the server first confirmed that stash
type was emptied, then observed an overflow in one tracked activity, and within 60 seconds
reported a count or a named all-items pickup with a matching inventory increase. A world change, a detected commerce or conversion event,
or an activity change breaks the attribution. Cases with incomplete evidence appear in
`/skbprofit review`.

## The fences

Every rule below suppresses a *false* credit. They are ordered by how often they fire.

| Fence | Why it exists |
|---|---|
| Session gate | The overlay must be visible and not paused, or nothing is booked |
| Container offset | A stack moving from a chest into the inventory is not loot (`increase − min(increase, containerDecrease)`) |
| Armour folded into the container | Taking a helmet off is not loot; only five extra slots, only while the inventory screen is open |
| Screen transition rebuilds the baseline | The click that closes a menu lands between two scans |
| Conversion screens skipped | Crafting / anvil / enchanting / brewing / furnace turn A into B |
| Menu screens skipped | Skyblock Menu, Fast Travel, Collections hold no items |
| Screen close grace (1.5 s) | The client rewrites slots right after a menu closes |
| Sack withdrawal | A signed decrease explains the matching quantity. Independent excess can still be booked. |
| Sack deposit netting | A manual deposit is remembered up to 120 s and consumed *per unit* against the next `[Sacks] +` line |
| Removal credit (10 s) | Drop and pick up, or the compactor: 160 ore → 1 block |
| Supercraft guard | The supercrafted stack appears in the sacks list and must not count twice |
| Auction purchase guard | `You purchased X for N coins!` / `You claimed X from …'s auction!` fence the item for 10 s |
| Mining consumable confirmation | A right click is booked as a cost when a server inventory update confirms the decrease in the hand that used the item. Client-side block placement predictions do not count. Consuming the item does not start the mining clock. |
| Purchase delivery | A receipt from a Bazaar instant buy or order claim is matched by item and amount across the sack and inventory. Matched units do not extend the activity timer. |
| Bazaar inventory | Opening the market bounds late purchase matching. Trading removes stock without charging an activity cost. Delivery quantities are matched before any eligible excess enters the ledger. |
| Fossil Excavator | Excavation reward chat supplies the quantities to leave out of inventory and sack gains. During the excavator screen, Mining time and costs stay unchanged. |
| Hollows-only items | `OIL_BARREL` only counts inside Crystal Hollows, within 8 s of a treasure chest announcement |

## Time

Active seconds are driven by strong signals such as mining and attacking. Pickups can extend an
active clock. The grace window is 60 s. An active normal Mining clock carries its remaining grace
across confirmed Dwarven Mines–Mineshaft transfers, including the loading time up to
the original deadline. Coordinate jumps within the Glacite route also retain that deadline. Walking
does not refresh the window. An open Slayer boss fight keeps its active clock alive.

## Testing without the game

`ScanRules`, `CaptureBuffer` and `PickupSettlementEngine` run without Minecraft.
`tools/sim` replays inventory and Sack timing, sale and Forge receipts, and Stash recovery:

```bash
bash tools/sim/run.sh
```

`tools/deploy.sh` runs the same checks before it touches the client's `mods` folder, so a build
whose decision table regressed never reaches the game.

## 自动压缩（compactor）

触发条件由 Hypixel 决定，不是玩家每挖一块就压：

- 该物品在 sack 里达到 **25% 容量**，并且该物品开启了自动压缩，才会批量压一次
- 因此一次压缩量很大（例如 1,520 个 Flawed → 19 个 Fine）

`[Sacks]` 消息对两种情况的表达不同，代码三条路径对应处理：

| 情况 | 消息形态 | 处理 |
|---|---|---|
| 原料净增加 | 没有与成品对应的负数原料 | 保留已观察到的净增量。单看成品行无法确认其来源 |
| 原料净减少 | `Removed: -N 原料` 且 `Added: +X 产物` | 按配方匹配库存转换，保留已记的原料，只补记本批净变化中被合成抵掉的新原料 |
| 两半分在不同消息 | 已知压缩批次中有剩余负数原料 | 把剩余原料放入 10 分钟池子，后续匹配到的库存转换不增加利润 |

已确认压缩的剩余原料可保留 10 分钟。只有扣减行时，先核对取出，再给未解释的配方原料保留 15 秒等待成品。背包取出和压缩共用可抵扣数量。重置不会把物品转换变成新的收益。

日志（`/skbprofit debug` 打开 verbose 可看全部）：

```
[sacks] compaction 19 FINE_PERIDOT_GEM from -1520 FLAWED_PERIDOT_GEM, 0 pooled, +0 new input
[sacks] compaction 27 FINE_PERIDOT_GEM from -2100 FLAWED_PERIDOT_GEM, 0 pooled, +60 new input
```
