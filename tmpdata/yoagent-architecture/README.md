# YoAgent SDK (`:biz_agent`) & AI SDK (`:lib_ai`) 全模块架构设计总纲（v3.0）

> **版本**：v3.0（八大核心引擎自底向上体系化重构 + 三大专项伴生设计）  
> **生效范围**：`:lib_ai`（AI SDK / Model Provider）、`:biz_agent`（Agent SDK 公共七大引擎 + 感知/实时扩展 + 独立 Agent 插件）、`:app/provider/biz_agent`（宿主薄适配网关）、`:biz_ggec_*`（硬件能力收敛层）

---

## 一、核心架构哲学：严格分层与八大引擎解耦封装

1. **AI SDK（`:lib_ai` — 引擎 08 Model Provider）**：
   - 纯净的多厂商 AI 协议传输与能力抽象层，覆盖 OpenAI（Responses / Chat / Realtime GA & Live）、Anthropic（Messages / Thinking / CacheControl）、Google Gemini（GenerateContent / ContextCache / Gemini Live `GoAway` & 续传）、Qwen / DeepSeek 等，**严禁渗入任何 Agent/业务/设备语义**。
2. **Agent SDK 公共基座（`:biz_agent` — 引擎 01–07 + 扩展 09–10）**：
   - 纯 Java 21 通用多智能体操作系统内核 + 薄 Android 壳，拆分为 **7 个强封装引擎**（Agent Core、Context、Memory、Skill、Tool、MCP Adapter、Workflow）与 **2 个多模态实时扩展**（Media Perception、3-Tier Realtime & Wakeup FSM）。
   - **铁律**：引擎之间通过 `internal/port/*` 解耦，严禁跨引擎直接 import 内部实现类；基座严禁提及任何具体 Agent 插件或硬件设备词汇。
3. **Agent 插件层（`:biz_agent/agents/*` — 伴生设计 11）**：
   - `YoBotAgentPlugin`（Personal Agent）、`GeneralChatPlugin`、`MemoryCuratorPlugin` 等独立插件互不依赖，仅消费公共 `api/spi/model`。

---

## 二、全套架构设计文档索引（00–11）

### 总纲与全量源码审查
| 编号 | 文档 | 核心覆盖范围 |
|---|---|---|
| **00** | [00-sdk-audit-and-8-engine-blueprint.md](./00-sdk-audit-and-8-engine-blueprint.md) | **`:biz_agent` + `:lib_ai` 全量源码审查报告、八大引擎成熟度评分矩阵、自底向上封装全景图、10 项门禁与 P0/P1/P2 路线图** |

### 八大核心引擎自底向上规格书（含源码缺陷、架构图、状态机、接口契约）
| 编号 | 核心引擎 | 文档 | 关键架构主题 |
|---|---|---|---|
| **01** | **Agent Core** | [01-agent-core.md](./01-agent-core.md) | 统一 `AgentRun` 生命周期 FSM、`CancellationScope` 取消树、`BudgetGovernor` + `LoopDetector`、ReAct 推理循环、大小脑协同、Sub-Agent 委派与 Handoff |
| **02** | **Context Engine** | [02-context-engine.md](./02-context-engine.md) | 三区结构化 `PromptBlock`（Zone A/B/C）、Prompt Cache 断点、校准 Token 计量、Tool Result Clearing、LLM+启发式持久化增量压缩 FSM 与 Artifact Spilling |
| **03** | **Memory Engine** | [03-memory-engine.md](./03-memory-engine.md) | 四层认知记忆（Working/Core/Episodic/Semantic+Procedural）、双时态事实冲突消解 FSM、实时 `AsyncEmbeddingWorker`、BM25+Vector+Graph RRF 检索与 Sleep-Time 巩固 FSM |
| **04** | **Skill Engine** | [04-skill-engine.md](./04-skill-engine.md) | 对齐 `agentskills.io` `SKILL.md` 开放标准、多根优先级发现、三阶渐进式披露 FSM、`activate_skill` / `read_skill_resource`、路径沙箱与依赖动态联动 |
| **05** | **Tool Engine** | [05-tool-engine.md](./05-tool-engine.md) | 四维分类与零信任提权、纯 Java JSON Schema 校验、读并发/写保序批次调度、工具级熔断器/限流、HITL 策略缓存与超时安全拒签 FSM、产物溢出 |
| **06** | **MCP Adapter** | [06-mcp-adapter.md](./06-mcp-adapter.md) | MCP `2025-03-26` / `2025-11-25` 协议栈、Streamable HTTP/SSE/In-Process 传输、JSON-RPC 2.0、Server 生命周期与重连 FSM、五大原语安全桥接与 OAuth 2.1 |
| **07** | **Workflow Engine** | [07-workflow-engine.md](./07-workflow-engine.md) | DAG+循环+并行扇出/扇入状态图、Superstep 调度与 `StateReducer`、强类型 JSON Checkpoint、节点重试/Saga 补偿、一等 `interrupt()` 接入 HITL 审批 |
| **08** | **Model Provider** | [08-model-provider-lib-ai.md](./08-model-provider-lib-ai.md) | `:lib_ai` 统一适配 OpenAI GPT / Anthropic Claude / Google Gemini（含 Gemini Live `GoAway` & 续传）/ Qwen / DeepSeek、修复 `LibAiModelGateway` 五大断点、429 冷却与故障转移 FSM |

### 专项多模态实时扩展与垂直插件设计
| 编号 | 专项文档 | 核心覆盖范围 |
|---|---|---|
| **09** | [09-media-perception-pipeline.md](./09-media-perception-pipeline.md) | 统一媒体感知管线（`MediaInputSource` → `MediaPerceptionHub` → `MediaProcessor` SPI，零设备/视觉硬耦合） |
| **10** | [10-realtime-and-wakeup-fsm.md](./10-realtime-and-wakeup-fsm.md) | 三层正交实时流状态机（3×4×3×4）、四平面 `SessionSignal`、90s 热保温续传与独立 `:app` GGEC Bot 7 态表现层 |
| **11** | [11-yobot-personal-agent-and-host-integration.md](./11-yobot-personal-agent-and-host-integration.md) | `YoBotAgentPlugin` Personal Agent 插件规范与 `:app` 宿主/硬件边界收敛 |

---

## 三、10 项编译期自动化架构门禁（`biz_agent` + `lib_ai`）

| # | Gradle 门禁任务 | 强制约束 |
|---|---|---|
| 1 | `checkBizAgentCorePureJava` | `api/spi/model/agents/internal/port/internal/kernel` 必须纯 Java 21，严禁 import `android.*`、`com.yovo.lib_ai.*`、`com.yovo.lib_common.*` |
| 2 | `checkBizAgentPublicBoundary` | `api/spi/model/agents` 严禁 import `internal.*`；外部模块严禁 import `biz_agent.internal.*` |
| 3 | `checkBizAgentEncapsulation` | 每个 `agents/<feature>` 包最多暴露 1 个 `public *Plugin` 类，内部协作者必须包私有 |
| 4 | `checkBizAgentFeatureIsolation` | 平台基座严禁 import `agents.*`；`agents/<A>` 严禁 import `agents/<B>`；基座严禁硬编码具体 Agent 名称 |
| 5 | `checkBizAgentNoDeviceTerms` | `:biz_agent` 全模块零设备/硬件词汇（`pendant`/`earbuds`/`headset`/`ble`/`hallSensor`/`biz_ggec` 等） |
| 6 | `checkBizAgentPerceptionDecoupling` | 实时/对话/唤醒内核严禁直接耦合图像采样或视觉专有类型 |
| 7 | `checkBizAgentExplicitImports` | 禁止通配符 `import .*` |
| 8 | `checkBizAgentLogSeam` | 禁止绕过 `AgentLogger` 直接调用 `android.util.Log` |
| 9 | `checkBizAgentEngineIsolation` | `internal/kernel/<engineA>` 严禁直接 import `internal/kernel/<engineB>` 具体实现类，跨引擎必须走 `internal/port/*` |
| 10 | `checkLibAiNoBusinessTerms` | `:lib_ai` 保持 100% 纯 AI 协议传输层，严禁渗入 Agent/Memory/Skill/Workflow/设备业务词汇 |
