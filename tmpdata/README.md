# `tmpdata` — 个人数据与架构文档目录

> **定位**：本目录用于存放个人整理的技术调研、架构设计文档、实验记录与个人数据资料。

---

## 一、目录索引

| 目录 / 文件 | 说明 |
|---|---|
| [yoagent-architecture/README.md](./yoagent-architecture/README.md) | **YoAgent 平台基座与 YoBot Personal Agent 全模块架构设计总纲** |
| [yoagent-architecture/01-platform-kernel-and-runtime.md](./yoagent-architecture/01-platform-kernel-and-runtime.md) | 模块 01：基座运行时、Actor 泳道、模型路由、Guardrails 与可观测性 |
| [yoagent-architecture/02-media-perception-pipeline.md](./yoagent-architecture/02-media-perception-pipeline.md) | 模块 02：统一媒体感知管线（彻底解耦多模态输入源与自适应处理器） |
| [yoagent-architecture/03-realtime-and-wakeup-fsm.md](./yoagent-architecture/03-realtime-and-wakeup-fsm.md) | 模块 03：三层解耦实时状态机、离线唤醒路由与 GGEC Bot 表现层架构 |
| [yoagent-architecture/04-tools-and-mcp-governance.md](./yoagent-architecture/04-tools-and-mcp-governance.md) | 模块 04：四维工具分类体系与 MCP Resources / Skills / HITL 治理 |
| [yoagent-architecture/05-dual-brain-cognition-and-workflow.md](./yoagent-architecture/05-dual-brain-cognition-and-workflow.md) | 模块 05：大小脑双认知协同（System 1/2）、后台循环与状态图工作流 |
| [yoagent-architecture/06-multiturn-context-and-memory-os.md](./yoagent-architecture/06-multiturn-context-and-memory-os.md) | 模块 06：多轮对话压缩器、Prompt Cache 分区与三层本地个人记忆 OS |
| [yoagent-architecture/07-yobot-personal-agent-and-host-integration.md](./yoagent-architecture/07-yobot-personal-agent-and-host-integration.md) | 模块 07：`YoBot` Personal Agent 插件设计与宿主/设备边界收敛规范 |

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
