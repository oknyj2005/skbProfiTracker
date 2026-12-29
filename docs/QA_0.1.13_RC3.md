# 0.1.13-rc3 验收记录

## 挖矿宝石收益

挖矿面板按同一种宝石的 Fine 单价计算，数量为 `Fine + Flawed / 80 + Rough / 6400`。换算发生在读取收益视图时。背包、Sack、压缩匹配以及 Session 和 Total 账本仍使用原始品级和整数数量。Flawless 独立按原价计算。Slayer 和 Rift 不参与换算。

宝石行不受 100 万金币的折叠阈值限制。悬停查看原始品级和数量。选定 Mining、Corpse 或 Nucleus 切片后，点击 Fine 行的 [Edit] 展开原始品级，再用原有的加减或删除操作修正。All 仍为只读。

固定价格回放使用以下数据，价格仅用于测试。

| 输入 | 显示与计价 |
|---|---|
| 3200 Rough Ruby、80 Flawed Ruby、2 Fine Ruby | 3.5 Fine Ruby，测试单价 40000，价值 140000 |
| 1 Rough Jade | 0.00015625 Fine Jade，测试单价 64000，价值 10 |
| 1 Flawless Ruby | 保持原品级，测试价值 3000000 |
| 上述 Session 合计，计时 1800 秒 | 总额 3140010，时薪 6280020 |
| Total 再加 Nucleus 的 40 Flawed Ruby，切换秒卖价 | Fine Ruby 单价 30000，Flawless Ruby 单价 2500000，All 和类型汇总均为 2620010 |

额外离线检查覆盖 12 种宝石。每种输入 6400 Rough、80 Flawed、1 Fine 和 2 Flawless，均得到 3 Fine 和 2 Flawless。Glossy Gemstone 与 Gemstone Mixture 保留各自的行。检查前后原始数量一致。

## RC2 回退

两版原 RC2 的 VerifyRc2Adversarial 各通过 2/8。RC3 的两版分别通过 8/8，VerifyRc1 原始检查和边界检查分别通过 24/24 和 15/15。

| 检查 | 修复与结果 |
|---|---|
| ADV-1、2 | 每笔批量出售分别考虑 200 毫秒扫描延迟。80 毫秒延迟及连续两次批量出售后，具名 Sack 出售均匹配 64。 |
| ADV-3 | 有时间窗口的无来源批量出售给予 1 秒额外延迟，最多回看 30 秒。5 秒窗口延迟到第 6 秒时仍匹配 200。 |
| ADV-4 | 已匹配的混合到货从可预留队列中排除。无后续扫描时也只在到期后结算这部分。599 毫秒时第一笔仍待结算，600 毫秒时完成，第二笔争议收据到期后余量为 0，后续真实收益使账本从 20 增至 23。 |
| ADV-5 | 两次实际到账均早于公告，随后出现 JACKPOT 时合计为 2。 |
| ADV-6、7 | 前一版本的跨世界合并去重及无目标保护继续通过。 |
| ADV-8 | 连点 64、64、32，先同步 80 再关闭容器，剩余 80 仍能排除。 |

## 复测

使用 JDK 25 和项目已有的离线依赖。构建使用版本覆盖参数，保留项目默认版本及 RC2 原包。

```powershell
./gradlew.bat --offline -Penable26_3=true '-Pmod.version=0.1.13-rc3' check build
& 'C:/Program Files/Git/bin/bash.exe' tools/sim/run.sh
foreach ($v in '26.2','26.3') {
    ./tools/replay/replay.ps1 $v
    ./tools/replay/audit.ps1 $v
}
```

离线回放验证了面板行文本、数量、两种价格、时薪及跨切片汇总。客户端实际排版、悬停、点击操作和实服消息时序尚待验收。无来源交易仍依赖时间窗口推断，不能保证每一笔都能准确区分。
