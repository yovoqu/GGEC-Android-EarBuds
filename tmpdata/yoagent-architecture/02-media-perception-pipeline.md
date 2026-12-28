# 模块 02：统一媒体感知子系统架构设计（彻底解耦视觉与多模态流）

> **包路径**：`com.yovo.biz_agent.model.media`、`com.yovo.biz_agent.api`、`com.yovo.biz_agent.internal.kernel.perception`  
> **设计灵感**：Pipecat `FrameProcessor` 流水线 + LiveKit Agents `RoomIO / VideoSampler` 解耦架构 + MCP Resources

---

## 一、核心设计目标与解耦红线

1. **彻底消灭“视觉特例”**：在旧架构中，`VisualInputStream`、`AdaptiveImageSampler`、`visualStreamActive`、`AttachVisualStream` 渗透进了 `RealtimeRunner`、`RealtimeInboundRouter`、`RealtimeSessionRequest`、`SessionSignal`、`EndpointCapabilities`、`EndpointTrigger` 与 `ToolPolicy`。重构后**彻底删除全部旧接口与视觉专有路径**。
2. **三层职责严格分离**：
   - **L3/L1 数据源层（Source）**：仅负责从硬件或系统采集原始帧并封装为统一的 `MediaFrame`，通过 `MediaInputSource` 注入基座（不关心节流、不关心播报状态、不关心云端模型是否支持视觉）。
   - **L2 媒体感知中枢（`MediaPerceptionHub` + `MediaProcessor` SPI）**：负责按模态路由、自适应采样节流、播报/提问背压退避、省电降频、帧去重、关键帧提取、缓存最新感知快照并暴露为标准 MCP `ResourceProvider`。
   - **L2 会话与认知消费层（`RealtimeRunner` / `WorkingBeliefState` / System 2）**：仅通过窄接口 `MediaPerceptionPort` 注入运行时上下文信号（助手在说话、用户在按压采集、省电模式、当前模型能力），并订阅标准化的 `PerceivedMediaFrame` 上行事件——**对话内核完全不感知底层是图片、视频还是传感器**！

---

## 二、统一媒体感知数据流架构图

```mermaid
flowchart LR
    subgraph Ingress["数据源层 (L3/L1 适配, 实现 MediaInputSource)"]
        SrcImg["Image MediaInputSource<br/>(外设相机流 / 屏幕截图 / 拍照)"]
        SrcVid["Video MediaInputSource<br/>(短视频流 / 关键帧切片)"]
        SrcDoc["Document MediaInputSource<br/>(扫描文档页 / PDF 帧)"]
        SrcTel["Telemetry MediaInputSource<br/>(佩戴/环境/姿态传感快照)"]
    end

    subgraph Hub["MediaPerceptionHub (纯 Java 21 感知中枢)"]
        direction TB
        Reg["SourceRegistry<br/>(sourceId -> ActiveSourceBinding)"]
        Policy["MediaPerceptionPolicy<br/>(分模态节流 / 背压 / 功耗参数)"]
        Gate["Capability & Backpressure Coordinator<br/>(模型能力门控 + 播报/采集背压信号)"]
        subgraph SPI["可插拔模态处理器 (MediaProcessor SPI)"]
            PImg["ImageFrameProcessor<br/>热身3s(前15帧)->稳态8s->省电15s<br/>播报期 O(1) 覆盖暂存, 播完立即刷出"]
            PVid["VideoClipProcessor<br/>关键帧/时长元数据切片与预算门控"]
            PGen["GenericPassThroughProcessor<br/>DOCUMENT / TELEMETRY 结构化透传"]
        end
        Cache["LatestPerceivedStore<br/>(Map<MediaModality, PerceivedMediaFrame>)"]
        Reg --> Gate --> SPI --> Cache
        Policy --> SPI
    end

    subgraph Egress["多路消费者 (通过窄接口解耦)"]
        SinkRT["RealtimeRunner (仅依赖 MediaPerceptionPort)<br/>收到 PerceivedMediaFrame -> 按模态上行云端"]
        SinkMCP["PerceptionResourceProvider (MCP Resource)<br/>perception://media/latest/image<br/>perception://media/latest/video<br/>perception://media/latest/document"]
        SinkBelief["WorkingBeliefState (大小脑共享信念板)<br/>更新 activeModalities 与最新感知时间戳"]
    end

    Ingress --> Reg
    SPI --> SinkRT
    Cache --> SinkMCP
    Cache --> SinkBelief
```

---

## 三、核心契约设计（Java 21，零旧兼容）

### 3.1 公开媒体模型（`com.yovo.biz_agent.model.media`）

```java
/** 平台统一支持的输入感知模态枚举（零硬件/设备词汇）。 */
public enum MediaModality {
    AUDIO,
    IMAGE,
    VIDEO,
    DOCUMENT,
    TELEMETRY
}

/** 统一媒体数据源描述。 */
public record MediaSourceDescriptor(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        boolean continuousStream,
        boolean hardwareGated) {}

/** 统一不可变媒体输入帧信封。 */
public record MediaFrame(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        @NonNull String mimeType,
        @NonNull byte[] payload,
        long timestampMs,
        int width,
        int height,
        long durationMs,
        @NonNull Map<String, String> metadata) {}

/** 经处理器加工后对外发出的标准化感知帧。 */
public record PerceivedMediaFrame(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        @NonNull String mimeType,
        @NonNull byte[] payload,
        long capturedAtMs,
        @Nullable String textSummary,
        @NonNull Map<String, String> attributes) {}

/** 模态级感知采样与退避策略。 */
public record MediaPerceptionPolicy(
        int warmupFrameCount,
        long warmupIntervalMs,
        long steadyIntervalMs,
        long lowPowerIntervalMs,
        boolean pauseDuringAssistantSpeech,
        boolean pauseDuringUserCapture) {

    public static final MediaPerceptionPolicy DEFAULT_IMAGE =
            new MediaPerceptionPolicy(15, 3_000L, 8_000L, 15_000L, true, true);

    public static final MediaPerceptionPolicy DEFAULT_VIDEO =
            new MediaPerceptionPolicy(5, 5_000L, 12_000L, 20_000L, true, true);

    public static final MediaPerceptionPolicy IMMEDIATE =
            new MediaPerceptionPolicy(0, 0L, 0L, 0L, false, false);
}

/** 对外暴露的不可变媒体感知状态快照（挂在 AgentSessionSnapshot 上）。 */
public record MediaPerceptionSnapshot(
        @NonNull Set<MediaModality> activeModalities,
        @NonNull Set<MediaModality> modelSupportedModalities,
        @NonNull Map<MediaModality, Long> lastFrameAtMs,
        boolean lowPowerMode) {

    public static final MediaPerceptionSnapshot EMPTY =
            new MediaPerceptionSnapshot(Set.of(), Set.of(), Map.of(), false);

    public boolean hasActiveModality(@NonNull MediaModality modality) {
        return activeModalities.contains(modality);
    }
}
```

### 3.2 公开输入源端口（`com.yovo.biz_agent.api.MediaInputSource`）

```java
public interface MediaInputSource {
    @NonNull MediaSourceDescriptor descriptor();

    @NonNull AgentSubscription open(
            @NonNull Consumer<MediaFrame> onFrame,
            @NonNull Consumer<AgentError> onError);
}
```

> **说明**：`AudioInputStream` 作为低延迟 PCM16 语音热路径仍保留独立高性能字节接口（避免 20ms 音频帧每帧构造 `Map`/信封带来 GC 压力），而**图像、视频、文档、传感等非 PCM 感知流全部统一收口到 `MediaInputSource` + `MediaPerceptionHub`**！

### 3.3 内核解耦窄接口（`internal.kernel.perception.MediaPerceptionPort`）

```java
public interface MediaPerceptionPort extends ResourceProvider {
    void attachSource(@NonNull MediaInputSource source, @NonNull Consumer<PerceivedMediaFrame> uplinkConsumer);
    void detachSource(@NonNull String sourceId);
    void detachAll();
    void updateModelCapabilities(@NonNull Set<ModelCapability> capabilities);
    void onAssistantSpeakingChanged(boolean speaking);
    void onUserCaptureActiveChanged(boolean capturing);
    void onLowPowerChanged(boolean lowPower);
    @NonNull MediaPerceptionSnapshot snapshot();
    @Nullable PerceivedMediaFrame latest(@NonNull MediaModality modality);
}
```

---

## 四、媒体感知处理器状态机（`ImageFrameProcessor` / `VideoClipProcessor`）

```mermaid
stateDiagram-v2
    [*] --> DETACHED
    DETACHED --> ACTIVE_WARMUP : attachSource()\n(injectedCount = 0)

    ACTIVE_WARMUP --> ACTIVE_WARMUP : frame arrived & interval >= warmupIntervalMs(3s)\n-> emit() & injectedCount++
    ACTIVE_WARMUP --> ACTIVE_STEADY : injectedCount >= warmupFrameCount(15)

    ACTIVE_STEADY --> ACTIVE_STEADY : frame arrived & interval >= steadyIntervalMs(8s)\n-> emit()

    ACTIVE_WARMUP --> PAUSED_BACKPRESSURE : assistantSpeaking=true OR userCapturing=true
    ACTIVE_STEADY --> PAUSED_BACKPRESSURE : assistantSpeaking=true OR userCapturing=true
    LOW_POWER --> PAUSED_BACKPRESSURE : assistantSpeaking=true OR userCapturing=true

    PAUSED_BACKPRESSURE --> PAUSED_BACKPRESSURE : frame arrived\n-> overwrite pendingFrame (O(1) memory, zero queue bloat)
    PAUSED_BACKPRESSURE --> ACTIVE_WARMUP : speaking=false & capturing=false & !lowPower & count < 15\n(if pendingFrame != null & interval ok -> flush immediately)
    PAUSED_BACKPRESSURE --> ACTIVE_STEADY : speaking=false & capturing=false & !lowPower & count >= 15\n(if pendingFrame != null & interval ok -> flush immediately)
    PAUSED_BACKPRESSURE --> LOW_POWER : speaking=false & capturing=false & lowPower

    ACTIVE_WARMUP --> LOW_POWER : lowPower=true
    ACTIVE_STEADY --> LOW_POWER : lowPower=true
    LOW_POWER --> LOW_POWER : frame arrived & interval >= lowPowerIntervalMs(15s)\n-> emit()
    LOW_POWER --> ACTIVE_STEADY : lowPower=false

    ACTIVE_WARMUP --> MODEL_UNSUPPORTED : modelCapabilities lacks required cap\n(still updates LatestPerceivedStore for MCP Resource!)
    ACTIVE_STEADY --> MODEL_UNSUPPORTED : modelCapabilities lacks required cap
    MODEL_UNSUPPORTED --> ACTIVE_STEADY : modelCapabilities regains required cap

    ACTIVE_WARMUP --> DETACHED : detachSource() / detachAll()
    ACTIVE_STEADY --> DETACHED : detachSource() / detachAll()
    PAUSED_BACKPRESSURE --> DETACHED : detachSource() / detachAll()
    LOW_POWER --> DETACHED : detachSource() / detachAll()
    MODEL_UNSUPPORTED --> DETACHED : detachSource() / detachAll()
```

### 关键设计不变量
1. **O(1) 内存保证**：无论硬件帧率多高，处理器绝不积压帧队列；背压期间仅覆盖最新 1 帧，杜绝 OOM。
2. **缓存与上行解耦**：即使当前云端模型临时不支持 `VISION_IMAGE`（进入 `MODEL_UNSUPPORTED`），处理器仍更新 `LatestPerceivedStore`，确保 MCP Resource `perception://media/latest/image` 与工具读取始终可获得最新本地缓存帧。
3. **Qwen/OpenAI 协议安全**：`RealtimeRunner` 收到 `PerceivedMediaFrame(IMAGE)` 后仅调用 `channel.sendImage(...)`，具体字节预算（如 Qwen 180KB 原始 JPEG 压缩以严守 DashScope 262,144 字节 WebSocket 帧上限）下沉封装在 L2 Android 适配层 `LibAiModelGateway`。
4. **编译期防回退门禁**：Gradle 任务 `checkBizAgentPerceptionDecoupling` 强制校验 `internal/kernel/realtime/`、`internal/kernel/turn/`、`internal/kernel/wakeup/` 绝不直接 import 具体模态处理器或旧视觉类。
