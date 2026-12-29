# `tmpdata` — 个人数据与架构蓝图目录

> **定位**：本目录用于存放个人整理的目标架构设计蓝图、技术调研与实验记录。  
> **纪律**：`yoagent-architecture/` 下仅保留纯净的最终目标架构设计蓝图，不含复审检查记录；复审报告统一归档于 `docs/architecture/`。

---

## 一、目录索引

| 目录 / 文件 | 说明 |
|---|---|
| [yoagent-architecture/README.md](./yoagent-architecture/README.md) | **总纲**：YoAgent Harness & YoBot Personal Agent 四层全景架构图、职责边界矩阵、十大不变量与 12 项门禁规范 |
| [yoagent-architecture/01-execution-and-orchestration-core.md](./yoagent-architecture/01-execution-and-orchestration-core.md) | **模块 01**：统一执行与编排核心（`RunCoordinator` + `ReasoningLoop`、`SessionLaneQueue`、隔离线程池、`CancellationScope`、`BudgetGovernor`、`SubAgentRunner`、`DualBrainCoordinator`） |
| [yoagent-architecture/02-context-and-artifact-engine.md](./yoagent-architecture/02-context-and-artifact-engine.md) | **模块 02**：上下文与产物引擎（三区存储隔离、前缀稳定 `PromptBlock`、多厂商缓存断点、校准计量、锚定清理、增量压缩、`ArtifactSpillStore`） |
| [yoagent-architecture/03-memory-engine-and-storage.md](./yoagent-architecture/03-memory-engine-and-storage.md) | **模块 03**：记忆引擎与解耦双存储后端（四层认知记忆、`MemoryStorageBackend` SPI：默认 `MarkdownVaultStorageBackend` + 可选 `SqliteHybridStorageBackend`、双时态图谱、`AsyncEmbeddingWorker`、`SleepTimeConsolidator`） |
| [yoagent-architecture/04-skill-engine.md](./yoagent-architecture/04-skill-engine.md) | **模块 04**：技能引擎（`agentskills.io` `SKILL.md`、6 级多根发现、三阶渐进披露、`activate_skill` 与统一符号链接沙箱） |
| [yoagent-architecture/05-tool-governance-and-sentinel.md](./yoagent-architecture/05-tool-governance-and-sentinel.md) | **模块 05**：工具治理与 Sentinel 安全引擎（全通道唯一 `ToolPort`、4D 模型、严格 JSON Schema、读写屏障、熔断限流、Sentinel HITL 闭环、`GuardrailChain` 与 `SecretRedactor`） |
| [yoagent-architecture/06-mcp-protocol-adapter.md](./yoagent-architecture/06-mcp-protocol-adapter.md) | **模块 06**：MCP 协议适配器（MCP `2025-11-25`、独立 `McpSsePool`、SSE 软重连、五大原语桥接、OAuth 2.1 与代际安全 `McpServerSessionFsm`） |
| [yoagent-architecture/07-workflow-and-proactivity-engine.md](./yoagent-architecture/07-workflow-and-proactivity-engine.md) | **模块 07**：工作流与双轨主动性引擎（唯一 `SuperstepWorkflowEngine`、并行中断无损恢复、双路径 Saga 补偿、`HeartbeatScheduler` + `CronScheduler`） |
| [yoagent-architecture/08-realtime-media-and-wakeup.md](./yoagent-architecture/08-realtime-media-and-wakeup.md) | **模块 08**：实时媒体、感知与唤醒引擎（快慢平面隔离、三层正交 FSM、`turnEpoch` 原子打断、四平面 `SessionSignal`、`MediaPerceptionHub`、环境语义仲裁 SPI 与 `WakeupEngine`） |
| [yoagent-architecture/09-model-provider-and-gateway.md](./yoagent-architecture/09-model-provider-and-gateway.md) | **模块 09**：模型提供方与协议网关（`:lib_ai` OpenAI/Anthropic/Gemini/DeepSeek/Qwen 协议规范、5 类模型角色槽与 `ModelInvocationFsm`） |
| [yoagent-architecture/10-yobot-personal-agent.md](./yoagent-architecture/10-yobot-personal-agent.md) | **模块 10**：`YoBot` Personal Agent 插件架构（统一单一 PA、跨通道连续性、分层人格与四大原生 PA 能力域） |
| [yoagent-architecture/11-device-nodes-host-and-acp-boundary.md](./yoagent-architecture/11-device-nodes-host-and-acp-boundary.md) | **模块 11**：热插拔 Device Node 联邦、宿主分层与 ACP 协议边界（`lib_device_skill` 正交重构、多节点仲裁 FSM、单所有权音频焦点与 GGEC Bot 7 态视觉） |

---

## 二、双远端 Git 同步策略（GitHub vs GitLab）

本仓库同时绑定了个人 GitHub 与公司 GitLab 两个远端，`tmpdata/` 严格执行以下隔离规则：

| 远端 / 分支 | 对 `tmpdata/` 的策略 | 保障机制 |
|---|---|---|
| **GitHub (`origin` → `main`)** | **正常跟踪、访问与推送** | `.gitignore` 不忽略 `/tmpdata/`，按正常文件提交并推送至 `origin/main` |
| **GitLab (`gitlab` → `ces`)** | **严格忽略、禁止推拉与入库** | 1. 本地 `.git/hooks/pre-commit` 在 `ces` 分支禁止暂存/提交 `tmpdata/`；<br>2. 本地 `.git/hooks/pre-push` 在推送至 `gitlab`（或任意 `gitlab.ggec.gd` 远端）前强制扫描，若待推提交或树中包含 `tmpdata/` 则直接拦截拒绝推送 |

> **从 `main` 合入 `ces` 时的标准操作**：
> ```bash
> git checkout ces
> git merge --no-commit --no-ff main
> git rm -rf --ignore-unmatch tmpdata
> git commit -m "chore(merge): 同步 main 到 ces（已剔除 tmpdata）"
> ```
