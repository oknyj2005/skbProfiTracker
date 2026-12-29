# AGENTS.md

本文件记录 `skbProfiTracker` 的版本维护边界与协作约定。项目架构与开发细节见 [docs/HANDOVER.md](docs/HANDOVER.md)。

## Minecraft 版本支持策略

- **Minecraft 26.2 停止更新（EOL）**：`0.1.12`（tag `v0.1.12`）是 `26.2-fabric` 的**最后一个发布版本**。
- 自 `0.1.12` 之后，**不再为 Minecraft 26.2 开发新功能、修复问题、运行兼容性验收或发布新的 `26.2` JAR**。
- 后续所有开发、缺陷修复、测试与 GitHub 发布**仅面向 Minecraft 26.3（`26.3-fabric`）**。

## 构建与发布约定

- **主发布目标**：后续发版只发布 `26.3-fabric` 构建产物及对应的 `SHA256SUMS.txt`。
- **CI 调整说明**：`.github/workflows/build.yml` 在 `v0.1.12` 同时构建并发布 `26.2-fabric` 与 `26.3-fabric`；从下一版本起，应移除 `:26.2-fabric:build` 并仅打包上传 `26.3-fabric` JAR。
- **预处理依赖提示**：当前 `versions/mainProject` 仍为 `26.2-fabric`，且 `root.gradle.kts` 将 `26.3-fabric` 链接到 `26.2-fabric`；在正式将 `mainProject` 迁移到 `26.3-fabric` 前，不要随意删除 `:26.2-fabric` 工程节点以免破坏预处理构建图。
- **本地部署脚本**：`tools/deploy.sh` 当前仍限定 `+26.2-fabric.jar`；如需部署 `26.3-fabric`，请先向用户确认目标客户端目录后再更新脚本。
- **发版前提**：必须收到用户明确指令才执行发版；发版前更新 `gradle.properties`、`CHANGELOG.md`（及 README 摘要），确认构建与离线检查通过后再提交、打 `v*` 标签并推送。

## 仓库边界与安全规范

- **不要擅自修改用户的游戏存档 `data.json`**；如需迁移或修复存档，须先说明方案并征得确认，修改前必须备份。
- **不要在游戏运行时覆盖 `mods/` 目录下的 JAR**。
- **提交范围**：根目录下的 `wolf-slayer-helper/`、`skbprofitracker-coin-icon.png`、`skbprofitracker-project-icon.png` 不属于 `skbProfiTracker` 发布内容，除非用户明确要求，否则不要将其提交进仓库。
