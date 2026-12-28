# `tmpdata` — 个人数据与架构文档目录

> **定位**：本目录用于存放个人整理的技术调研、架构设计文档、实验记录与个人数据资料。

---

## 一、目录索引

| 目录 / 文件 | 说明 |
|---|---|
| [yoagent-architecture/README.md](./yoagent-architecture/README.md) | **YoAgent SDK (`:biz_agent`) & AI SDK (`:lib_ai`) 全模块架构设计总纲（v3.0）** |
| [yoagent-architecture/00-sdk-audit-and-8-engine-blueprint.md](./yoagent-architecture/00-sdk-audit-and-8-engine-blueprint.md) | **总纲 00**：全量源码审查报告、八大引擎成熟度评分矩阵、封装全景图与 P0/P1/P2 演进路线图 |
| [yoagent-architecture/01-agent-core.md](./yoagent-architecture/01-agent-core.md) | **引擎 01**：Agent Core（统一任务生命周期 FSM、推理循环、取消树、预算治理、大小脑与 Sub-Agent） |
| [yoagent-architecture/02-context-engine.md](./yoagent-architecture/02-context-engine.md) | **引擎 02**：Context Engine（三区 Prompt Cache 块、精确 Token 计量、Tool Clearing、增量摘要压缩与产物溢出） |
| [yoagent-architecture/03-memory-engine.md](./yoagent-architecture/03-memory-engine.md) | **引擎 03**：Memory Engine（四层记忆、双时态事实冲突消解 FSM、实时 Embedding、混合 RRF 与 Sleep-Time 巩固） |
| [yoagent-architecture/04-skill-engine.md](./yoagent-architecture/04-skill-engine.md) | **引擎 04**：Skill Engine（`agentskills.io` `SKILL.md`、多根发现、三阶渐进式披露 FSM、`activate_skill` 与路径沙箱） |
| [yoagent-architecture/05-tool-engine.md](./yoagent-architecture/05-tool-engine.md) | **引擎 05**：Tool Engine（四维治理、JSON Schema 校验、读并发/写保序调度、熔断限流、HITL 策略缓存与产物溢出） |
| [yoagent-architecture/06-mcp-adapter.md](./yoagent-architecture/06-mcp-adapter.md) | **引擎 06**：MCP Adapter（MCP 2025 协议栈、Streamable HTTP/SSE、握手与重连 FSM、五大原语桥接与 OAuth 2.1） |
| [yoagent-architecture/07-workflow-engine.md](./yoagent-architecture/07-workflow-engine.md) | **引擎 07**：Workflow Engine（DAG+循环+并行扇出扇入、强类型 Checkpoint、重试/Saga 补偿与一等 `interrupt()` HITL） |
| [yoagent-architecture/08-model-provider-lib-ai.md](./yoagent-architecture/08-model-provider-lib-ai.md) | **引擎 08**：Model Provider（`:lib_ai` 适配 GPT / Claude / Gemini + Gemini Live `GoAway`/续传 + Gateway 断点修复） |
| [yoagent-architecture/09-media-perception-pipeline.md](./yoagent-architecture/09-media-perception-pipeline.md) | **伴生 09**：统一媒体感知管线（彻底解耦多模态输入源与自适应处理器） |
| [yoagent-architecture/10-realtime-and-wakeup-fsm.md](./yoagent-architecture/10-realtime-and-wakeup-fsm.md) | **伴生 10**：三层解耦实时状态机、离线唤醒路由与 GGEC Bot 7 态前端表现层 |
| [yoagent-architecture/11-yobot-personal-agent-and-host-integration.md](./yoagent-architecture/11-yobot-personal-agent-and-host-integration.md) | **伴生 11**：`YoBot` Personal Agent 插件设计与宿主/设备边界收敛规范 |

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
