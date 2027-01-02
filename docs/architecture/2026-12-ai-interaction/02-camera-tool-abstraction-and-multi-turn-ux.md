# 02 摄像头工具抽象与多轮工具调用完善展示规范

> **归属文档**：[GGEC Bot × AI 吊坠 AI 交互架构总纲](./README.md)  
> **覆盖需求**：需求 3（AI 吊坠方法抽象为“获取摄像头图片”+ 独立相册保存工具）、需求 4（主动对话多轮工具调用完整串联展示与分级自主权）

---

## 一、摄像头能力与相册留存的正交工具抽象

### 1.1 为什么必须拆分 `get_camera_image` 与 `save_image_to_album`

旧实现将吊坠能力命名为 `pendant_take_photo`（“拍摄照片”），导致两类语义混淆：
1. **模型误解留存语义**：LLM 经常在调用后回复“已经帮你拍好并保存了”，与“仅临时观察”的实际行为矛盾；
2. **复用效率低且难以扩展**：吊坠本就在持续上传图像流，每次“看看前面是什么”若语义耦合到“拍照动作”，既模糊了“取帧”与“落盘”的边界，也不利于未来平滑扩展手机摄像头、智能眼镜等多视觉节点。

因此，本架构将视觉获取与持久化彻底正交拆分为两个标准英文契约工具：

| 工具名 | 归属节点 | 风险分级与自主权 | 核心语义 |
|---|---|---|---|
| **`get_camera_image`** | 硬件设备节点（当前 `:biz_ggec_record` `RecordDeviceSkill`） | **Tier 0 只读感知**（Agent 可自主连续调用，零弹窗） | 从当前视觉设备获取最新实时画面帧供视觉识别；**绝不自动保存到手机相册或设备闪存** |
| **`save_image_to_album`** | 宿主本机媒体节点（`:app` `PhoneMediaSkill`） | **Tier 1 低风险本机写**（仅在用户明确要求保存/拍照留念时调用；无需弹窗但以透明步骤卡片展示，可点击查看） | 将本轮或最近一次 `get_camera_image` 获取到的画面（按 `image_ref_id` 引用，绝不经 LLM 传递 Base64）写入系统相册 |

---

## 二、`get_camera_image` 智能取帧状态机与英文契约

### 2.1 新鲜流帧优先 0ms 复用 vs 按需硬件采集

`get_camera_image` 在 `:biz_ggec_record` 与 `MediaPerceptionHub` 协同执行以下确定性取帧策略：

```mermaid
flowchart TD
    Start["Agent 调用 get_camera_image(freshness_mode, max_age_ms, reason)"]
    CheckConn{"AI 吊坠已连接就绪?"}
    CheckCover{"霍尔滑盖状态 == 遮挡?"}
    CheckMode{"freshness_mode == 'fresh_capture'?"}
    CheckStream{"持续图像流活跃 且\n最新缓存帧 age <= max_age_ms?"}
    ReturnCached["0ms 零额外 BLE 指令\n直接复用内存最新新鲜帧\n(source='live_stream_cache')"]
    WaitOrStart{"持续图像流已运行\n但在首帧预热期?"}
    WaitNext["等待流中下一帧到达\n(超时受 DeviceSkillExecutionGuard 保护)"]
    OnDemand["SDK 自治按需短时拉起纯内存 AV 流\n抓取首帧有效 JPEG 后立即停流复原\n(source='on_demand_capture')"]
    RegisterRef["注册至会话短期 ImageRefRegistry\n分配 image_ref_id (如 img_turn_01)\n随 ToolOutput 挂载 Image 附件"]
    ErrConn["返回结构化错误: DEVICE_NOT_CONNECTED"]
    ErrCover["返回结构化错误: CAMERA_COVERED"]

    Start --> CheckConn
    CheckConn -->|No| ErrConn
    CheckConn -->|Yes| CheckCover
    CheckCover -->|Yes| ErrCover
    CheckCover -->|No| CheckMode
    CheckMode -->|Yes| WaitOrStart
    CheckMode -->|No: default prefer_recent| CheckStream
    CheckStream -->|Yes| ReturnCached --> RegisterRef
    CheckStream -->|No| WaitOrStart
    WaitOrStart -->|Yes| WaitNext --> RegisterRef
    WaitOrStart -->|No| OnDemand --> RegisterRef
```

- **默认时效阈值**：`max_age_ms` 默认 `3000`（3 秒）。若吊坠处于 `1s/帧` 流式上传，几乎 100% 命中 `0ms` 复用；若处于 `5s/帧` 且上一帧已超过 3 秒，或用户说“再拍一张/我刚挪动了镜头”，模型可传 `freshness_mode: "fresh_capture"` 获取最新一帧。
- **单次会话图像引用表（`ImageRefRegistry`）**：每次 `get_camera_image` 成功后，Tool 网关在内存为该帧分配轻量 ID（`image_ref_id`），供后续 `save_image_to_album(image_ref_id=...)` 或 UI 大图查看/手动保存直接索引，**严禁让模型复述或传递图像字节**。

### 2.2 工具英文 JSON Schema 契约

#### Tool 1: `get_camera_image`

```json
{
  "name": "get_camera_image",
  "description": "Acquire a live camera frame from the connected wearable AI Pendant for visual inspection in the current turn. Reuses the latest fresh frame from the continuous image stream when available and within max_age_ms; otherwise triggers an on-demand capture automatically. Does NOT save the image to the phone album or device storage.",
  "input_schema": {
    "type": "object",
    "properties": {
      "freshness_mode": {
        "type": "string",
        "enum": ["prefer_recent", "fresh_capture"],
        "description": "Use 'prefer_recent' (default) to reuse a fresh frame from the active stream for lowest latency, or 'fresh_capture' when the user explicitly adjusted the camera or asked for a brand-new frame."
      },
      "max_age_ms": {
        "type": "integer",
        "minimum": 500,
        "maximum": 10000,
        "description": "Maximum acceptable age in milliseconds when reusing a cached stream frame. Defaults to 3000."
      },
      "reason": {
        "type": "string",
        "description": "Brief English purpose of visual inspection (e.g., 'identify object in front of user', 'read foreign text on menu')."
      }
    },
    "additionalProperties": false
  },
  "output_schema": {
    "type": "object",
    "properties": {
      "image_ref_id": { "type": "string" },
      "captured_at_ms": { "type": "integer", "minimum": 0 },
      "frame_age_ms": { "type": "integer", "minimum": 0 },
      "acquisition_source": { "type": "string", "enum": ["live_stream_cache", "on_demand_capture"] },
      "image_bytes": { "type": "integer", "minimum": 1 },
      "saved_to_album": { "type": "boolean", "const": false }
    },
    "required": ["image_ref_id", "captured_at_ms", "frame_age_ms", "acquisition_source", "image_bytes", "saved_to_album"],
    "additionalProperties": false
  }
}
```

#### Tool 2: `save_image_to_album`

```json
{
  "name": "save_image_to_album",
  "description": "Save an image already acquired in the current session to the user's phone photo album. Call this ONLY when the user explicitly asks to take/save/keep a photo. If no recent camera frame exists yet, call get_camera_image first, then call save_image_to_album with its image_ref_id.",
  "input_schema": {
    "type": "object",
    "properties": {
      "image_ref_id": {
        "type": "string",
        "description": "The image_ref_id returned by a prior get_camera_image call in this session. Omit to save the most recently acquired camera image."
      },
      "caption": {
        "type": "string",
        "description": "Optional short English label used in metadata or filename suffix."
      }
    },
    "additionalProperties": false
  },
  "output_schema": {
    "type": "object",
    "properties": {
      "saved": { "type": "boolean" },
      "image_ref_id": { "type": "string" },
      "album_name": { "type": "string" },
      "media_uri": { "type": "string" }
    },
    "required": ["saved", "image_ref_id", "album_name"],
    "additionalProperties": false
  }
}
```

> **典型多轮组合链路示例**：用户说“帮我看看前面这是什么，顺便拍张照存相册”。  
> - **Round 1**：Agent 自主调用 `get_camera_image(freshness_mode="fresh_capture", reason="identify object and prepare photo to save")` → 获取 `img_turn_01` + 图像视觉内容；  
> - **Round 2**：Agent 调用 `save_image_to_album(image_ref_id="img_turn_01", caption="front_view_snapshot")` → 写入手机系统相册；  
> - **Final Answer**：Agent 结合画面识别结果 + 保存成功状态，用自然中文一次给出完整答复。

---

## 三、分级自主权矩阵（Tiered Autonomy）

为兼顾多轮工具调用的流畅体验与系统安全，所有工具执行在 `PolicyPort` 层统一按 3 级治理：

| 权限级别 | 适用工具示例 | 主动对话中的执行策略 | UI 呈现要求 |
|---|---|---|---|
| **Tier 0：只读感知与查询** | `get_camera_image`、`pendant_get_device_info`、耳机状态查询、`recall_memory`、`activate_skill` | **全自主多轮连续执行**，零打断弹窗 | 实时记录至本回合工具时间线步骤（含状态/耗时/缩略图） |
| **Tier 1：低风险本机写操作** | `save_image_to_album`、`pendant_set_hall_detection`、`pendant_set_touch_detection`、写入个人偏好记忆 | 用户明确意图触发时**直接执行**，不弹阻塞确认窗 | 透明渲染为带结果摘要的步骤卡片，支持事后查看/撤销（如相册预览或记忆编辑） |
| **Tier 2：高风险/破坏性/外发操作** | 恢复出厂设置、批量删除录音/记忆、外部 MCP 写/发消息/涉财操作 | 强制挂起进入 **`AWAITING_APPROVAL`（HITL）**，等待用户审批 | 在当前时间线步骤中原地内嵌审批操作栏（批准本次 / 本会话允许 / 拒绝） |

---

## 四、主动对话多轮工具完善展示架构

### 4.1 单回合时间线数据模型（消除工具与正文割裂）

当前实现中，多轮工具消息容易被拆散或与思考过程、中间文本、多模态图片割裂。目标架构在 `:app/domain/ai/agent/` 建立**单回合聚合时间线模型（`AgentTurnTimeline`）**，保证一个用户提问对应的一整套多轮 Agent 执行过程严格按时间序完整保留：

```java
package com.ggec.iot.domain.ai.agent;

/**
 * 单个助手回复回合内的完整有序执行片段：
 * 严格按真实发生时间排序，完整覆盖「思考 -> 工具轮 1 -> 中间思考 -> 工具轮 2 -> ... -> 最终回复」。
 */
public sealed interface TurnTimelineSegment
        permits TurnTimelineSegment.ReasoningSegment,
                TurnTimelineSegment.ToolStepSegment,
                TurnTimelineSegment.ApprovalSegment,
                TurnTimelineSegment.AssistantTextSegment {

    /** 模型思考/规划片段（可独立存在或穿插在多轮工具之间）。 */
    record ReasoningSegment(
            @NonNull String segmentId,
            @NonNull String content,
            boolean streaming,
            long durationMs) implements TurnTimelineSegment {}

    /** 单次工具调用完整轨迹（含执行轮次 roundIndex、语义标题、参数摘要、状态、耗时、结果摘要、失败原因与媒体附件）。 */
    record ToolStepSegment(
            @NonNull String segmentId,
            int roundIndex,
            @NonNull AgentToolTraceView trace,
            @Nullable String localizedInputSummary,
            @Nullable String localizedResultSummary) implements TurnTimelineSegment {}

    /** 内联 HITL 审批挂起节点（仅 Tier 2 高危操作出现）。 */
    record ApprovalSegment(
            @NonNull String segmentId,
            @NonNull AgentPendingApproval approval) implements TurnTimelineSegment {}

    /** 助手最终（或阶段性）自然语言回复正文。 */
    record AssistantTextSegment(
            @NonNull String segmentId,
            @NonNull String markdownText,
            boolean streaming) implements TurnTimelineSegment {}
}
```

### 4.2 视觉交互层次与折叠/展开规范

**默认体验（折叠总览，原地点击展开）** 与 **设置项「默认展开全部工具过程」** 由单一纯函数投影器驱动：

```text
┌──────────────────────────────────────────────────────────────┐
│ 👤 用户：帮我看看前面是什么，顺便查一下吊坠电量，把画面存相册    │
└──────────────────────────────────────────────────────────────┘
┌──────────────────────────────────────────────────────────────┐
│ ✦ GGEC Bot                                                   │
│ ┌──────────────────────────────────────────────────────────┐ │
│ │ ✓ 已完成 3 个步骤 · 1.8s                      [展开 ▾]  │ │  <-- 默认折叠总览头
│ │ ┌────────────────┐                                       │ │
│ │ │  [画面缩略图]   │  (点击查看大图 / 一键保存至相册)        │ │  <-- 折叠态保留缩略图条
│ │ └────────────────┘                                       │ │
│ └──────────────────────────────────────────────────────────┘ │
│                                                              │
│ 展开后原地平滑呈现完整多轮时间线（或设置开启「默认全展开」）：   │
│ ┌──────────────────────────────────────────────────────────┐ │
│ │ ✓ 已完成 3 个步骤 · 1.8s                      [收起 ▴]  │ │
│ │ ├ 💭 思考过程 (0.3s) · 点击展开                            │ │
│ │ ├ ✓ 1. 获取摄像头画面 · AI 吊坠 (实时流复用 · 0.05s)       │ │
│ │ │    ┌────────────────┐                                  │ │
│ │ │    │  [画面缩略图]   │  已获取当前视野画面                │ │
│ │ │    └────────────────┘                                  │ │
│ │ ├ ✓ 2. 查询设备状态 · AI 吊坠 (0.42s)                     │ │
│ │ │    电量 82% · 未充电 · 镜头盖已打开                      │ │
│ │ └ ✓ 3. 保存图片至相册 · 手机本地 (0.28s)                   │ │
│ │      已保存至系统相册「GGEC」                              │ │
│ └──────────────────────────────────────────────────────────┘ │
│                                                              │
│ 前面是一台意式咖啡机和一盒燕麦奶。你的 AI 吊坠当前电量 82%，   │
│ 刚才的画面也已经帮你保存到手机相册里了。                        │
└──────────────────────────────────────────────────────────────┘
```

### 4.3 强制 UX 铁律

1. **零原始 JSON 暴露**：`localizedInputSummary` 与 `localizedResultSummary` 由强类型 `ToolCategory` + 结构化字段在 `:app` 本地化映射生成（严禁向普通用户裸露 `{"freshness_mode":"fresh_capture"}` 或堆栈）。
2. **执行中实时可见**：在工具执行期间，步骤卡片实时显示当前正在跑的步骤名与脉冲指示器（如「正在获取吊坠画面… (步骤 1)」→「正在保存至相册… (步骤 2)」），多轮之间不闪烁、不丢失上一轮已完成步骤。
3. **图文一等公民**：任何步骤产出的 `ToolMediaAttachment`（如 `get_camera_image` 获得的画面）同时在**折叠态总览缩略图条**与**展开态对应步骤行**可见；点击缩略图打开 `AiImagePreviewDialog`，提供**高清缩放**与**手动保存至相册**按钮。
4. **失败可理解、不静默吞错**：当某一步返回 `CAMERA_COVERED` / `DEVICE_NOT_CONNECTED` / `TIMEOUT` / `PERMISSION_DENIED` 时，对应步骤标红并展示本地化中文原因与建议动作（如“吊坠镜头盖已关闭，请滑开镜头盖后重试”），且完整保留前后其他成功步骤。
5. **跨通道一致性**：
   - **文本对话页**：采用上述完整单回合可折叠/可展开时间线；
   - **实时语音通话字幕面板**：复用同一套 `AgentTurnTimeline` 真源，默认紧凑胶囊（单行状态 + 缩略图），点击胶囊原地展开完整多轮步骤，确保语音中多轮工具调用同样透明可追溯。
6. **历史持久化保真**：`FileSessionStore` 与消息还原链路必须完整序列化/反序列化多轮 `ToolInvocation`、工具结果摘要与关联图片元信息，重启 App 回看历史会话时仍可展开查看每一步。
