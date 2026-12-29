# skbProfiTracker

<img src="docs/skbprofitracker-icon.png" alt="skbProfiTracker 模组图标" width="128">

[English](README.md) · **简体中文**

本项目以 **Minecraft 26.3** 为主版本，`0.1.12` 是 **Minecraft 26.2** 的最后一个兼容版本（此后 26.2 停止更新）。这款 Hypixel SkyBlock 客户端 Fabric Mod 记录挖矿和 Slayer（含 Rift）的掉落、实际成本与活跃时间。

## 安装

从 [GitHub Releases](https://github.com/oknyj2005/skbProfiTracker/releases/latest) 下载 JAR。每次发布都附带 `SHA256SUMS.txt`，可用于核对下载文件。

选择与客户端版本匹配的 JAR，并将它和对应版本的 **Fabric API**、**Fabric Language Kotlin** 放进对应客户端的 `mods` 目录。需要 **Fabric Loader 0.18.1 或更高版本**以及 **Java 25 或更高版本**。

## 数字怎么算

- **Profit** 显示已记录的掉落和金币按当前价格折算的价值。有可估价的成本时，面板会显示 **Costs** 和 **Net profit**。在背包中悬停成本行可查看明细。
- 市价先按设定取 Bazaar 的**即时卖出**或**挂单卖出**价，再查拍卖行最低 BIN。NPC 收购价作为下限。存档记录数量、时间和实际金币数，历史掉落也按最新快照估值。
- 只有累计价值超过 1M 金币的物品才单列，其余计入 Other items。挖矿时，同种宝石每 80 个 Flawed 或 6400 个 Rough 折算为 1 个 Fine，可混合凑整；普通 Mining 切片中每 160 个原矿 Tungsten、Umber 或 Titanium 折算为 1 个对应附魔矿。余料和 Flawless 保留原品级和原价。悬停折算行可看原始数量，选定切片后点 `[Edit]` 可按原品级修正。
- **Session** 对应本次游戏启动，**Total** 跨启动累计。挖矿分为 Mining、Corpse 和 Nucleus。Slayer 按 Boss 类型分开，Rift 单独统计。
- 活跃计时有 **60 秒宽限**。三秒内收到两次挖掘或攻击等强信号即可开表，确认使用挖矿消耗品也能直接启动 Mining。拾取可以延长已开启的计时。确认在矮人矿区与冰洞之间换服后，会接上原本剩余的宽限。
- 可用 `/skbprofit nucleustime on` 在进入 Crystal Hollows 时自动开启普通 Mining 计时。Nucleus 切片记录宝箱奖励和材料成本。

## 面板操作

打开背包或聊天即可切换视图、选择切片、暂停，也可以点击价格标签换价档。物品明细一次显示最多 10 行，鼠标放在列表上滚动可以翻看后续条目。

在背包里选中单个切片后，悬停物品行可用 **[+]**、**[-]**、**[x]**。修正会作用于该切片的 Session 和 Total，**[x]** 扣除行上显示的数量。**All** 汇总各切片，物品行只读。

Session 重置要在同一按钮上点两次。Total 重置需要在聊天栏确认，切换视图后仍会按最初所选的活动和切片执行。重置 Total 也会清空该目标的 Session。

## 命令

| 命令 | 作用 |
| --- | --- |
| `/skbprofit` | 查看当前追踪状态 |
| `/skbprofit gui` | 移动、缩放或对齐面板 |
| `/skbprofit mode [session\|total]` | 切换显示视图 |
| `/skbprofit price [insta\|offer]` | 切换 Bazaar 价档 |
| `/skbprofit types` | 在聊天栏列出当前活动的切片 |
| `/skbprofit mining [slice]` | 列出或切换挖矿切片，`all` 为汇总 |
| `/skbprofit slayer [type]` | 列出或切换 Slayer 类型，`all` 为汇总 |
| `/skbprofit nucleustime [on\|off]` | 设置进入 Crystal Hollows 时自动开启普通 Mining 计时 |
| `/skbprofit pause` | 暂停或继续追踪 |
| `/skbprofit reset [session\|total]` | 发起所选活动和切片的重置 |
| `/skbprofit costs` | 在聊天栏查看成本明细 |
| `/skbprofit loot [n]` | 查看最近的聊天战利品记录 |
| `/skbprofit debug` | 开关诊断并显示追踪状态和已加载版本 |

## 0.1.12 更新摘要

- **Minecraft 26.2 最终版本**：`0.1.12` 为最后一个 `26.2-fabric` 构建，后续更新仅发布 **Minecraft 26.3**（`26.3-fabric`）。
- 统一背包、Sacks、Stash、Bazaar/Forge、Supercraft 与 Slayer 个人掉落公告的结算链路，支持 `MAIN`/`ALPHA` 隔离与 `/skbprofit review`、`/skbprofit explain`。
- 更新宝石/原矿折算展示、Rift Boss 追踪、切图/断线收尾结算及价格 JSON 数值校验。

完整变更见[更新日志](CHANGELOG.md)。

## 构建与测试

使用 **JDK 25** 构建。

```bash
./gradlew -Penable26_3=true :26.3-fabric:build
bash tools/sim/run.sh
```

Windows 下可在 PowerShell 执行 `.\gradlew.bat -Penable26_3=true :26.3-fabric:build`，离线检查用 Git Bash 运行。JAR 产物位于 `build/versions/`。离线检查覆盖物品采集、消耗品确认、冰洞往返计时和面板操作。

开发资料见[交接文档](docs/HANDOVER.md)、[采集流程](docs/CAPTURE_PIPELINE.md)和 [Slayer 掉落表](docs/SLAYER_TABLE.md)。

## 致谢与许可

架构与面板框架派生自 [Feesh](https://github.com/Sleepy-Panda/Feesh)。掉落与物品资料参考 SkyHanni 和 NotEnoughUpdates。市价来自 Hypixel Bazaar API 与 EliteSkyBlock 拍卖 API。

采用 [Apache License 2.0](LICENSE)，归属说明见 [NOTICE](NOTICE)。
