# 10 `YoBot` Personal Agent 插件架构（统一单一 PA）

> **所属层**：L2 Personal Agent 插件层（`com.yovo.biz_agent.agents.yobot`）  
> **核心定位**：`YoBot`（`agent.yobot`）是运行在 YoAgent Harness 之上的**唯一 Personal Agent**，统一承接文本对话、实时语音、穿戴环境陪伴与后台主动关怀任务，共享人格、长期记忆、技能库、设备节点与活动审计。

---

## 一、总体架构图

```mermaid
flowchart TB
    subgraph CHANNELS["全通道统一入口 (全部路由至唯一 agent.yobot)"]
        C_Text["文本对话通道\n(TEXT_CONCURRENT)"]
        C_Voice["实时语音通话通道\n(AUDIO_REALTIME)"]
        C_Ambient["穿戴贴身陪伴通道\n(AMBIENT_COMPANION)"]
        C_Bg["后台主动任务通道\n(BACKGROUND_PROACTIVE)"]
    end

    subgraph YOBOT["YoBotAgentPlugin (agents/yobot — 仅 1 个 public 类)"]
        Persona["YoBotPersonaPolicy\n消费分层 HostPersonaOverride\n(brand / core / voice / text / structured)"]
        Router["YoBotChannelPolicy\n按通道动态裁剪工具/表达长度/护栏/双工策略"]
        PrivTools["私有反射工具\nstay_silent (仅陪伴) | escalate_to_reasoner (非单轮)"]
        Trust["YoBotTrustPolicy\n后台强制只读 / 高危动作确认规则"]
    end

    subgraph PA_DOMAINS["四大原生 PA 能力域"]
        D1["1. 长期个人记忆工作台\nLiving Profile (USER/ACTIVE_CONTEXT)\n双时态事实 + 情景回忆 + 编辑/纠错/级联遗忘\n默认 Markdown Vault 纯文本后端"]
        D2["2. 双轨主动关怀引擎\nHeartbeat 静默脉冲 (HEARTBEAT_OK)\n+ Cron 隔离定时任务 (晨报/日程/提醒)"]
        D3["3. 个人能力与生态扩展\n手机系统工具 (日程/通知/搜索)\n+ MCP 外部服务 + 个人 SKILL.md 库\n+ 夜间 Dreaming 轨迹蒸馏技能"]
        D4["4. Sentinel 信任与 Activity View\n高危写操作审批 (弹窗/耳机物理键)\n+ 全链路可解释活动时间线"]
    end

    subgraph HARNESS["L1 YoAgent Harness (api / spi / model)"]
        API["RunApi / RealtimeChannelApi / MemoryApi / SkillApi / McpApi / WorkflowApi / ProactivityApi / GovernanceApi"]
    end

    CHANNELS --> YOBOT
    YOBOT --> PA_DOMAINS
    PA_DOMAINS --> API
```

---

## 二、分层结构化 `HostPersonaOverride`（消除跨通道指令冲突）

将宿主品牌定制从单一平铺字符串拆解为**通道感知的结构化契约**，彻底隔离口语长度约束与文本详答 / 结构化 JSON 输出：

```java
package com.yovo.biz_agent.model.agent;

public record HostPersonaOverride(
    @Nullable String displayName,         // 如 "GGEC Bot"
    @Nullable String brandIdentity,       // 品牌与定位（短句，全局适用）
    @Nullable String coreStyle,           // 核心性格与价值观（温暖/克制/诚实）
    @Nullable String voiceChannelStyle,   // 仅在 VOICE_REALTIME / AMBIENT_COMPANION 注入（1-3 句自然口语）
    @Nullable String textChannelStyle     // 仅在 TEXT_CONCURRENT 注入（结构清晰、可展开详答）
) {}
```

- **结构化后台任务（如 Memory 抽取 / Cron JSON 输出）**：仅应用安全规则与任务指令，**零注入** `brandIdentity` / `voiceChannelStyle` / `textChannelStyle`。
- **文本与语音同权保护**：所有通道统一启用 `guardrail.global_enable`、`guardrail.network_online` 与 `guardrail.secret_redactor`，并共享 `ToolPolicy.PERSONAL_AGENT_FULL`（受各通道的风险与并发策略约束）。

---

## 三、跨通道会话连续性与四大 PA 能力域

### 3.1 跨通道连续性状态机

```mermaid
stateDiagram-v2
    [*] --> IDLE_READY : YoBot 启动 (绑定默认 MarkdownVaultStorageBackend + 5 模型槽)

    IDLE_READY --> TEXT_ACTIVE : 用户发文本消息 (RunCoordinator)
    IDLE_READY --> VOICE_ACTIVE : 用户发起通话 / 耳机或吊坠唤醒 (RealtimeChannel)
    IDLE_READY --> AMBIENT_ACTIVE : 穿戴环境流接入 (TOUCH_TO_TALK 或 AMBIENT_COMPANION)
    IDLE_READY --> PROACTIVE_BG : Heartbeat / Cron 触发 (隔离会话 + Read-Only 沙箱)

    TEXT_ACTIVE --> VOICE_ACTIVE : 点击通话 -> 共享同一 userPrimaryTimelineId 与最近窗口 + WorkingBeliefState
    VOICE_ACTIVE --> TEXT_ACTIVE : 挂断/返回 -> 实时回合已增量落盘 Visible Transcript (进程重启零丢失)
    VOICE_ACTIVE --> AMBIENT_ACTIVE : 穿戴端退出通话页退回悬浮球 (保留活跃会话热切换模式)
    AMBIENT_ACTIVE --> VOICE_ACTIVE : 打开通话页或双击唤醒
    AMBIENT_ACTIVE --> PROACTIVE_BG : 复杂任务触发 escalate_to_reasoner (异步 System 2 协同)

    PROACTIVE_BG --> VOICE_ACTIVE : 高价值洞见通过 ProactivityArbiter -> 轻声主动触达
    PROACTIVE_BG --> TEXT_ACTIVE : 高价值洞见推入文本时间线卡片
    PROACTIVE_BG --> IDLE_READY : HEARTBEAT_OK 静默结束

    TEXT_ACTIVE --> SLEEP_CONSOLIDATING : 会话空闲 >= 3min 或未巩固 >= 10 条
    VOICE_ACTIVE --> SLEEP_CONSOLIDATING : 通话结束且进入空闲
    SLEEP_CONSOLIDATING --> IDLE_READY : Sleep-Time 巩固完成并推进水位线
```

### 3.2 四大原生 PA 能力域详细规格

| 能力域 | 核心用户价值 | 底层依赖引擎 | 关键交互与安全契约 |
|---|---|---|---|
| **1. 长期个人记忆工作台** | 像认识多年的朋友一样记住偏好、关系与近期重点 | 03 Memory Engine（默认 `MarkdownVaultStorageBackend`） | ① **Living Profile**：可视化展示/编辑 `USER`、`ACTIVE_CONTEXT` 块；<br>② **双时态事实卡**：查看“当前有效”与“历史已变更”事实，支持手动修正与回溯；<br>③ **一键遗忘**：按单条或主题级联抹除（同步清向量/倒排/图谱边）；<br>④ **透明导出**：一键导出人类可读 Markdown Vault |
| **2. 双轨主动关怀引擎** | 主动但克制，绝不无故打扰 | 07 Proactivity Engine + 08 `WakeupEngine` | ① **Heartbeat**：周期检查未决待办/电量异常/日历临近，无事输出 `HEARTBEAT_OK` 静默丢弃；<br>② **Cron 隔离任务**：早报、晚间回顾、每周整理等，默认 Read-Only 沙箱运行；<br>③ **动态免打扰与暂停尊重**：支持勿扰时段（跟随系统时区），`PAUSED` 态绝不打扰 |
| **3. 个人能力与生态扩展** | 从“会聊天”升级为“能办事且越用越懂你” | 04 Skill Engine + 05 ToolPort + 06 MCP Adapter | ① **手机系统工具节点**：按系统授权接入日程/提醒/通知摘要/网页搜索等能力；<br>② **MCP 扩展**：一键挂载外部 MCP Server；<br>③ **个人 `SKILL.md` 库**：支持导入外部技能包，并由夜间 **Dreaming** 从成功多步轨迹中蒸馏新程序性技能候选，经用户确认后启用 |
| **4. Sentinel 信任与 Activity View** | 每一次外部动作与后台行为都可控、可追溯 | 05 Sentinel HITL + 01 EventBus/Tracer | ① **分层信任策略**：只读研究自动放行；改设备/建日程按需确认；外发消息/涉财/删除必经人类审批；<br>② **多端审批体验**：手机弹窗（支持改参数、`ALLOW_ONCE`/`ALLOW_SESSION`/`DENY_ALWAYS`）+ 耳机/吊坠物理键快速确认；<br>③ **Activity View**：时间线聚合展示后台任务、主动提醒、工具调用、记忆更新与审批记录 |

---

## 四、包内高内聚封装（严格遵循 `checkBizAgentEncapsulation`）

```text
com.yovo.biz_agent.agents.yobot/
├── YoBotAgentPlugin.java          # 唯一 public 类 (AGENT_ID = "agent.yobot")
├── YoBotPersonaPolicy.java        # package-private: 分层通道人格装配
├── YoBotRealtimeBehaviorHook.java # package-private: 四态实时策略与工具可见性钩子
├── YoBotTrustPolicy.java          # package-private: PA 默认信任与只读后台规则
├── YoBotStaySilentTool.java       # package-private: 环境陪伴静默反射工具
└── YoBotEscalateReasonerTool.java # package-private: 大小脑异步委派工具
```
