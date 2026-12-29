# skbProfiTracker

<img src="docs/skbprofitracker-icon.png" alt="skbProfiTracker mod icon" width="128">

**English** · [简体中文](README.zh-CN.md)

A client-side Fabric mod for Hypixel SkyBlock primarily targeting **Minecraft 26.3**. Version `0.1.12` is the final compatibility release for **Minecraft 26.2** (26.2 is now EOL). Track drops, explicit costs, and active time while mining or doing Slayer, including the Rift.

## Install

Download the JAR from [GitHub Releases](https://github.com/oknyj2005/skbProfiTracker/releases/latest). Each release includes `SHA256SUMS.txt` so you can verify the download.

Choose the JAR matching your Minecraft version and put it in your Minecraft instance's `mods` folder with **Fabric API** and **Fabric Language Kotlin** for that version. The mod requires **Fabric Loader 0.18.1 or later** and **Java 25 or later**.

## What the numbers mean

- **Profit** is the current value of recorded drops and coins. When there are recorded costs with a value, the HUD shows **Costs** and **Net profit**. Hover over the costs row in inventory to see the breakdown.
- Market prices come from the selected Bazaar mode (**Insta Sell** or **Sell Offer**), then Auction House lowest BIN if available. NPC sell value acts as a floor. The mod stores counts, time, and recorded coin amounts, so previous drops are valued at current prices.
- Only rows worth more than 1M coins appear individually. Mining combines 80 Flawed or 6,400 Rough of the same gemstone into each whole Fine, and the plain Mining slice combines 160 raw Tungsten, Umber, or Titanium into each whole Enchanted ore. Leftovers and Flawless keep their original tiers and prices. Hover over converted rows for raw counts or select a slice and click `[Edit]` to correct them.
- **Session** covers the current game launch. **Total** accumulates across launches. Mining has separate Mining, Corpse, and Nucleus slices. Slayer has one slice per boss type, and the Rift has its own tracker.
- Active time uses a **60-second grace window**. Two mining or combat signals within three seconds can start the timer. A confirmed mining consumable use can start Mining immediately. Pickups extend a running timer. Confirmed travel between Dwarven Mines and a Glacite Mineshaft carries over the time remaining in the original window.
- Use `/skbprofit nucleustime on` to enable regular Mining timing on entry to the Crystal Hollows. The Nucleus slice tracks bundle rewards and material costs.

## HUD controls

Open inventory or chat to switch views, choose a slice, pause, or click the price badge. To browse more than 10 detailed item rows, hover over the list and scroll.

In inventory, hover over an item in a specific slice to use **[+]**, **[-]**, or **[x]**. Both Session and Total receive the correction for that slice. **[x]** removes the shown quantity. **All** combines the slices and keeps item editing disabled.

Click the Session reset button twice to confirm. For a Total reset, use the confirmation in chat. It keeps the original activity and slice if you change views. Resetting Total also clears Session for that target.

## Commands

| Command | Action |
| --- | --- |
| `/skbprofit` | Show the current tracker status |
| `/skbprofit gui` | Move, scale, or align the HUD |
| `/skbprofit mode [session\|total]` | Switch the displayed view |
| `/skbprofit price [insta\|offer]` | Switch the Bazaar pricing mode |
| `/skbprofit types` | List slices for the current activity in chat |
| `/skbprofit mining [slice]` | List or select a Mining slice. Use `all` to combine slices |
| `/skbprofit slayer [type]` | List or select a Slayer type. Use `all` to combine types |
| `/skbprofit nucleustime [on\|off]` | Set whether regular Mining timing starts on entry to the Crystal Hollows |
| `/skbprofit pause` | Pause or resume tracking |
| `/skbprofit reset [session\|total]` | Request a reset of the selected activity and slice |
| `/skbprofit costs` | Show the cost breakdown in chat |
| `/skbprofit loot [n]` | List recent chat loot entries |
| `/skbprofit debug` | Toggle diagnostics and show tracker state and the loaded build |

## What's new in 0.1.12

- **Final release for Minecraft 26.2**: `0.1.12` is the last `26.2-fabric` build; future releases target **Minecraft 26.3** (`26.3-fabric`) only.
- Unified pickup settlement across inventory, Sacks, Stash, Bazaar/Forge, Supercraft, and Slayer drop announcements, with `MAIN`/`ALPHA` isolation and `/skbprofit review` / `/skbprofit explain`.
- Updated gemstone/ore compaction display, Rift boss tracking, closing settlement on world change/disconnect, and price JSON numeric validation.

See the [changelog](CHANGELOG.md) for the full release notes.

## Build and test

Build with **JDK 25**.

```bash
./gradlew -Penable26_3=true :26.3-fabric:build
bash tools/sim/run.sh
```

On Windows, use `.\gradlew.bat -Penable26_3=true :26.3-fabric:build` from PowerShell and run the simulation script with Git Bash. The JAR is written to `build/versions/`. The offline checks cover capture rules, consumable confirmation, travel timing, and HUD controls.

Read the [handover](docs/HANDOVER.md), [capture pipeline](docs/CAPTURE_PIPELINE.md), and [Slayer drop table](docs/SLAYER_TABLE.md) for project details.

## Credits and license

The architecture and HUD framework are derived from [Feesh](https://github.com/Sleepy-Panda/Feesh). Drop and item references include SkyHanni and NotEnoughUpdates. Market prices come from the Hypixel Bazaar API and the EliteSkyBlock auction API.

Licensed under [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for attribution.
