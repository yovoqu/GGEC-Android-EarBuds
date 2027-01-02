# 01 AI 吊坠持续音图流理解与可调主动陪伴架构

> **归属文档**：[GGEC Bot × AI 吊坠 AI 交互架构总纲](./README.md)  
> **覆盖需求**：需求 1（持续音图流与可调采样频率）、需求 2（持续视觉理解形成认知 + 灵敏度/场景/渠道全可调的主动陪伴）

---

## 一、设计目标与核心原则

1. **频率无关的持续感知抽象**：AI 吊坠支持持续上传音频流与图像流（默认 `5s/帧`，常用 `5s/帧` 与 `1s/帧`，亦可按硬件能力扩展其他帧率）。采集频率属于**硬件侧/用户侧可配置参数**，上层感知与认知引擎只消费带时间戳的 `MediaFrame` 流，不写死任何固定 FPS 假设。
2. **理解与决策解耦（Observe ≠ Interrupt）**：持续看画面（形成环境理解）与决定开口打扰（主动干预）必须物理拆分为两条流水线——**默认 95%+ 的时间只观察、更新认知、保持安静**，仅当跨过灵敏度与场景门槛时才经由已启用的渠道温和触达。
3. **推理策略可插拔抽象（Strategy SPI）**：视觉理解不绑定某一种特定厂商模型或单一协议；通过抽象策略接口按当前会话形态与模型能力自动选择最合适的推理轨。
4. **原始画面零落盘（Privacy-First Ephemeral Frames）**：持续上传的原始 JPEG 帧仅驻留有界内存（仅保留最新新鲜帧供 0ms 工具复用与去重对比），绝不自动写入相册或磁盘；进入长期记忆的只允许是脱敏后的高价值英文结构化事件。

---

## 二、持续音图流 → 视觉理解 → 主动陪伴数据流架构

```mermaid
flowchart LR
    subgraph HW["1. 吊坠采集层 (频率可配置)"]
        AudioIn["Audio Stream\n(PCM16 16kHz)"]
        ImageIn["Image Stream\n(JPEG, configurable interval:\ne.g. 5s / 1s / custom)"]
    end

    subgraph EDGE_FILTER["2. 端侧轻量前置过滤 (Zero-Token Cost)"]
        PreFilter["FrameQuality & ChangeFilter\n• 镜头遮挡/全黑/强模糊过滤\n• 感知哈希(dHash/aHash)相似度去重\n• 场景变化度 deltaScore ∈ [0.0, 1.0]\n• 新鲜帧内存缓存 (供 get_camera_image 0ms 复用)"]
    end

    subgraph STRATEGY["3. 抽象视觉理解层 (VisualUnderstandingStrategy SPI)"]
        S_Async["Track A: AsyncVlmObserver\n(适用于非视觉实时通道 / 后台低功耗陪伴\n调用 DEFAULT_FAST_UTILITY / VLM 生成英文场景增量)"]
        S_Native["Track B: NativeRealtimeVision\n(适用于支持实时视觉的 Omni / Gemini Live\n经背压节流直接馈入多模态实时流)"]
        S_Hybrid["Track C: HybridDualTrack (推荐默认)\n后台陪伴走 Track A 构建 RollingSceneBuffer;\n进入实时通话时平滑复用或切换至 Track B"]
    end

    subgraph STATE["4. 短期滚动场景认知 (English Canonical)"]
        SceneBuf["RollingSceneBuffer\n• currentScene (场所/活动/关键物体/可见文字)\n• recentTransitions (最近 5-15 分钟场景演变)\n• activeEntities & openSignals\n• privacyFlag (屏幕密码/证件/敏感界面抑制)"]
    end

    subgraph DECIDE["5. 可调主动陪伴仲裁与门控"]
        Eval["MultimodalProactivityArbiter\n融合: SceneDelta + AmbientAudio + LivingProfile"]
        Policy["ProactivityPolicyGate\n• 4 档灵敏度 (OFF/RESERVED/BALANCED/PROACTIVE)\n• 免打扰时段 (Quiet Hours)\n• 4 大可配置帮助场景开关\n• 冷却时间 / 小时预算 / 同主题去重"]
    end

    subgraph DELIVER["6. 可配置多渠道触达路由器"]
        D1["Voice Whisper\n(耳机/吊坠/扬声器轻声播报)"]
        D2["Chat Timeline Card\n(对话流主动观察卡片 + 触发帧缩略图)"]
        D3["Orb Micro-Bubble\n(全局悬浮球轻提示气泡)"]
        D4["System Notification\n(后台/锁屏高优先级系统通知)"]
    end

    AudioIn --> Eval
    ImageIn --> PreFilter
    PreFilter -->|"deltaScore 达标 或 心跳保底帧"| STRATEGY
    STRATEGY -->|"Structured SceneObservation"| SceneBuf
    SceneBuf --> Eval
    Eval --> Policy
    Policy -->|"ALLOW + targetChannels"| DELIVER
```

---

## 三、抽象可插拔视觉理解策略（`VisualUnderstandingStrategy`）

为适应端侧功耗、不同模型能力（如纯文本 Chat、无视觉 GPT-Live、原生视觉 Gemini Live / Qwen Omni）以及不同交互状态，视觉理解抽象为统一 SPI：

```java
package com.yovo.biz_agent.spi;

/**
 * 持续视觉理解抽象策略接口：
 * 将原始图像流转化为结构化英文场景观察（SceneObservation）或按背压规则同步至实时多模态通道。
 */
public interface VisualUnderstandingStrategy {

    enum Mode {
        /** 独立异步 VLM 观察：不依赖实时音频连接，适合后台陪伴与纯语音 Live 通道。 */
        ASYNC_VLM_OBSERVER,
        /** 原生多模态实时流：直接复用实时会话的视觉输入通路，降低双模型成本。 */
        NATIVE_REALTIME_VISION,
        /** 混合双轨：日常后台走异步轻量 VLM，进入实时视觉通话自动协同避免重复分析。 */
        HYBRID_DUAL_TRACK
    }

    @NonNull Mode mode();

    /**
     * 消费通过端侧变化过滤后的图像帧。
     * @param frame        带时间戳与来源标识的新鲜帧
     * @param deltaScore   端侧视觉变化度 [0.0, 1.0]（1.0 表示场景切换）
     * @param sceneContext 当前滚动场景快照（供增量理解避免重复描述）
     * @param sink         输出结构化英文观察结果与可选主动干预候选信号
     */
    void onCandidateFrame(
            @NonNull PerceivedMediaFrame frame,
            float deltaScore,
            @NonNull RollingSceneSnapshot sceneContext,
            @NonNull Consumer<SceneObservation> sink);
}
```

### 3.1 端侧零 Token 前置过滤管线（适配任意帧率）

无论吊坠当前运行在 `5s/帧`、`1s/帧` 还是其他用户配置的采样频率，所有帧先经端侧 `FrameChangeGate` 过滤：

1. **硬件/画面质量初筛**：检测黑屏/镜头盖遮挡（亮度方差极低）或剧烈拖影模糊，直接标记 `OCCLUDED/BLURRY` 并跳过云端推理；
2. **结构相似度去重（dHash / 缩略灰度网格 SAD）**：
   - 计算当前帧与上一已分析帧的变化度 `deltaScore ∈ [0.0, 1.0]`；
   - 若 `deltaScore < visualDeltaThreshold`（由当前灵敏度档位决定）且未达到最大静态保底间隔（例如 60s），**本地直接丢弃推理请求（0 Token 消耗）**，但仍刷新内存里的 `latestFreshFrame` 供 `get_camera_image` 0ms 复用；
3. **动态分析节流保护**：即便用户将硬件设为 `1s/帧`，后台视觉理解仍受 `minAnalysisIntervalMs` 与并发度 `maxInFlight = 1` 保护（新帧覆盖旧排队帧，永不积压）。

### 3.2 短期滚动场景缓冲（`RollingSceneBuffer`）

每次视觉理解产出的结果统一为紧凑的 **英文结构化 `SceneObservation`**，写入内存环形缓冲（默认保留最近 10–15 分钟或 20 条关键迁移，超出自动衰减）：

```json
{
  "observed_at_ms": 1767174509000,
  "environment": "indoor_kitchen",
  "user_activity": "preparing_coffee",
  "key_objects": ["espresso_machine", "milk_carton", "ceramic_mug"],
  "visible_text": ["OAT MILK - Best Before 2026-12-30"],
  "scene_change": "moderate",
  "privacy_sensitive": false,
  "proactive_candidate": {
    "should_consider": true,
    "domain": "SAFETY_ERROR",
    "urgency": 7,
    "reason": "Visible oat milk carton label shows expiration date yesterday.",
    "suggested_help_intent": "Gently remind the user to check the oat milk expiration date."
  }
}
```

- **隐私红线字段 `privacy_sensitive`**：一旦识别到手机/电脑密码输入框、验证码、银行卡/身份证件、私人聊天屏或私密场所，立即将 `privacy_sensitive = true`——该帧观察**禁止触发主动播报**且**禁止进入记忆巩固队列**。

---

## 四、可调节主动陪伴策略体系

### 4.1 四档灵敏度矩阵 + 独立免打扰时段

用户以直观的 **4 档灵敏度** 控制主动陪伴性格，底层统一映射到确定性参数组合（不暴露繁琐技术参数给普通用户，但底层保持配置化数据结构）：

| 灵敏度档位 | 枚举值 | 核心心智定位 | 视觉变化触发阈值 (`deltaScore`) | 最低干预紧迫度 (`minUrgency`, 1–10) | 两次主动发言冷却 (`cooldownMs`) | 每小时上限 (`maxPerHour`) | 允许触发的默认优先级 |
|---|---|---|---:|---:|---:|---:|---|
| **关闭** | `OFF` | 完全静默，仅响应用户主动呼唤/对话（持续画面仅作被动上下文缓存，不主动打扰） | — | — | — | 0 | 无 |
| **克制** | `RESERVED` | 只在关键安全防错或极明确高价值时机轻声提醒，绝不闲聊 | `0.35` | `8` | `180s` (3 min) | `4` | 仅高优安全/防错与紧急生活提醒 |
| **平衡（默认）** | `BALANCED` | 日常得体陪伴：关键提醒 + 明显可帮上忙的场景适度提示，有分寸 | `0.22` | `6` | `60s` (1 min) | `10` | 安全防错 + 明确环境/效率帮助 |
| **积极** | `PROACTIVE` | 探索/实操高互动模式：敏锐捕捉环境细节、外语/物品与情绪片段并主动提供补充 | `0.12` | `4` | `20s` | `24` | 全部已开启的 4 类帮助场景 |

**独立通用门控（跨所有档位生效）**：
- **免打扰时段（Quiet Hours）**：独立开关 + 起止时间（默认 `23:00–07:00`，跟随系统实时时区）；免打扰期间除 `urgency >= 9` 的紧急安全风险（且未关闭安全类开关）外一律静默抑制。
- **社交对话防打断（Social Protection）**：若音频流检测到用户正与他人持续对话，或用户处于主动电话/会议录音中，自动抑制非紧急主动发言（`urgency < 9`）。
- **同主题去重冷却（Topic Deduplication）**：同一物体/事件/意图在 `topicCooldownMs`（默认 10 分钟）内最多主动提醒一次，用户忽略后不再反复追问。
- **总闸尊重**：全局 AI 开关关闭或会话 `PAUSED` 时，100% 强制静默（包括紧急事件）。

### 4.2 四大可配置主动帮助场景（Domain Toggles）

全部 4 类主动帮助领域支持在设置中独立勾选开启/关闭（默认开启项按档位或产品默认策略初始化）：

| 场景枚举 (`ProactiveHelpDomain`) | 用户可见含义 | 典型触发示例 | 默认紧迫度区间 |
|---|---|---|---|
| `SAFETY_ERROR` | **安全与防错提醒** | 过马路障碍物/来车、炉灶未关火、食品过期标签、漏拿钥匙/证件、操作遗漏关键步骤 | `8 – 10` |
| `ENVIRONMENT_OBJECT` | **环境与物品识别帮助** | 眼前出现外语菜单/路牌/说明书提示可翻译、看到特色地标或陌生商品提供一句话补充 | `5 – 7` |
| `LIFE_EFFICIENCY` | **生活与效率衔接** | 结合 `Living Profile` / 记忆 / 日程发现关联（如在超市看到清单物品、临近会议仍未动身） | `6 – 8` |
| `EMOTIONAL_COMPANION` | **情绪与轻社交陪伴** | 察觉深夜加班久坐提醒休息、环境从室内切换到户外风景时的自然轻声寒暄 | `4 – 5` |

### 4.3 四种可配置主动触达渠道（Delivery Channel Toggles）

主动帮助被放行后，由 `ProactiveDeliveryRouter` 根据 **用户渠道开关 × 当前应用前后台状态 × 紧迫度** 路由至一种或多种载体：

```java
package com.yovo.biz_agent.model.wakeup;

public enum ProactiveDeliveryChannel {
    /** 实时语音轻声播报（走已连接耳机/吊坠/手机扬声器，遵循免打扰与静音态）。 */
    VOICE_WHISPER,
    /** 在 AI 主对话时间线写入一条结构化「主动观察/提醒」卡片（可附带触发画面缩略图与简短理由）。 */
    CHAT_TIMELINE_CARD,
    /** 通过全局悬浮球（Orb）弹出非打断式微气泡，点击可展开进入对话。 */
    ORB_MICRO_BUBBLE,
    /** App 位于后台或锁屏时通过 Android 系统通知渠道推送高优先级提醒。 */
    SYSTEM_NOTIFICATION
}
```

**确定性路由规则**：
1. 用户关闭的渠道永不投递；若全部渠道关闭，则等效于静默记录观察但不主动外发。
2. **前台且在 AI 对话/通话页**：启用 `VOICE_WHISPER` 时轻声播报，启用 `CHAT_TIMELINE_CARD` 时同步落一条带 `proactive` 标识的结构化卡片（不伪造 `USER` 气泡），避免重复弹出悬浮球气泡。
3. **前台但在其他页面（设备首页/设置等）**：启用 `ORB_MICRO_BUBBLE` 时弹出悬浮球微气泡（点击直达对话）；同时按配置决定是否语音轻播报与写入时间线卡片。
4. **App 处于后台或锁屏**：启用 `VOICE_WHISPER` 且穿戴音频链路活跃时可直接耳畔轻声播报；启用 `SYSTEM_NOTIFICATION` 时推送本地化通知（普通优先级走静默通知，安全防错 `urgency >= 9` 走高优横幅通知），点击通知直达对应时间线卡片。

---

## 五、持续视觉理解与长期记忆的三层沉淀架构

严格遵循「原始画面不落盘、短期场景滚存、长期只存英文高价值记忆」的三层模型：

```mermaid
flowchart TB
    L1["Layer 1: 瞬态内存原始帧 (Ephemeral Frame Memory)\n• 仅保留最近 1 帧新鲜 JPEG + 前 1 帧特征哈希\n• TTL <= 10s，零落盘、零相册写入"]
    L2["Layer 2: 短期滚动场景缓冲 (RollingSceneBuffer)\n• 内存结构化英文 SceneObservation 序列\n• 保留最近 10-15 分钟，作为 Zone C 动态上下文\n• 隐私标记帧 (privacy_sensitive=true) 自动屏蔽"]
    L3["Layer 3: 长期英文记忆库 (MemoryEngine · Sleep-Time Consolidation)\n• 仅在空闲 / 会话结束时由 SleepTimeConsolidator 离线提炼\n• 丢弃无意义流水账 (e.g. 'staring at desk for 5m')\n• 仅沉淀高价值英文 Episodic / Semantic / Preference 事实\n• 支持用户随时在记忆工作台查看、纠错、一键遗忘"]

    L1 -->|"端侧过滤 + VLM 理解"| L2
    L2 -->|"仅非隐私高价值片段 -> Episode 队列"| L3
```

---

## 六、三域解耦配置契约（Device ≠ Agent ≠ Model）

严禁将硬件采集参数与 Agent 行为或模型凭据互相耦合：
- **Device Layer（设备端）**：吊坠图像流上传频率（如 `5s/帧 = 0.2 fps`、`1s/帧 = 1.0 fps`）与音频码率属于具体硬件设备的音视频流参数，在设备侧 `AvParamsConfigActivity`（`CAMERA CmdAVParams(11)`）独立配置；
- **Agent Layer（GGEC Bot 配置页）**：独立页面 `AiAgentSettingsActivity` 仅管理设备无关的 `CompanionPreferences`（4 档灵敏度、免打扰、4 大帮助场景、4 大触达渠道）；
- **Model Layer（AI 模型配置页）**：`AiSettingsActivity` 仅管理服务商（ChatGPT / Qwen）、API Key、接口地址与实时模型列表。

```java
package com.yovo.biz_agent.model.wakeup;

public enum ProactiveSensitivityLevel {
    OFF,
    RESERVED,
    BALANCED,
    PROACTIVE
}

public record CompanionPreferences(
        @NonNull ProactiveSensitivityLevel sensitivity,
        boolean quietHoursEnabled,
        int quietStartHour,
        int quietEndHour,
        @NonNull Set<ProactiveHelpDomain> enabledHelpDomains,
        @NonNull Set<ProactiveDeliveryChannel> enabledDeliveryChannels
) {}
```
