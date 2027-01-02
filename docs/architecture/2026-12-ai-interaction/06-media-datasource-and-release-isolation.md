# 媒体数据源解耦与 Release 构建彻底隔离架构规范（06）

> **状态**：active（权威目标架构规范，与 `:biz_ggec_record` / `:biz_agent` / `:app` 重构及 Gradle 编译期门禁强制对齐）  
> **适用模块**：`:biz_ggec_record`（硬件媒体采集与协议层）、`:biz_agent`（通用多模态智能体内核）、`:app`（宿主领域端口、统一媒体中继、构建变体装配与 UI 表现层）  
> **前置规范**：承接 [04-agent-bottom-up-decoupling-spec.md](./04-agent-bottom-up-decoupling-spec.md) 的四条正交数据轨道与三域正交铁律，补齐「单一媒体数据源中继」与「Debug / Release 编译期零泄漏隔离」工程基线。

---

## 一、重构背景与根因审计总结

在完成 `:app` → `:biz_agent` → `:biz_ggec_record` 自底向上的全链路源码与构建脚本审计后，识别出 **10 项高优先级架构耦合与 Release 产物泄漏缺陷**。这些问题导致生产包混入调试字节码、开发凭据与磁盘裸媒体落盘，同时在宿主侧引发音频订阅脑裂与跨层循环依赖。

### 1.1 `:app` 侧耦合与 Release 泄漏清单

| # | 审计对象 | 根因缺陷 | 生产与架构风险 |
|---|---|---|---|
| **A1** | `AgentMediaAdapter`（`src/main`）↔ `DebugAudioStreamInjector`（`src/debug` & `src/release`） | `src/main` 生产代码静态调用 `DebugAudioStreamInjector.wrap(...)` / `.detach(...)`，依赖同包同名影子替换（shadow-class hack）在 `src/release` 中塞入空壳 stub | `src/main` 直接污染 `Debug*` 符号；Release DEX 仍携带 `DebugAudioStreamInjector` 字节码；测试拦截能力被写死在 `provider` 内部，无法通过纯 Java 端口组合 |
| **A2** | `DebugAudioInjectorReceiver`（`app/src/debug/java/com/ggec/iot/debug/`） | 调试广播接收器直接 `import com.ggec.iot.provider.biz_agent.node.DebugAudioStreamInjector` | 明确违反「`provider.**` 仅允许 `wiring/**` 与 `provider/**` 引用」分层铁律；原 `checkAppLayering` 仅扫描 `src/main/java`，遗漏了 `src/debug` 与 `src/release` |
| **A3** | **音频数据源脑裂（Audio Split-Brain）**：`AgentSessionOrchestrator` vs `AgentMediaAdapter` | `AgentSessionOrchestrator`（`domain/ai/session`）在待机 VAD 路径直接持有 `standbyVadAudioSub = endpoint.subscribeAudioStream(...)` 并调用 `gateway.feedStandbyAudio(...)`；而实时通话路径由 `AgentMediaAdapter.wrapEndpointAudioStream(endpoint)` 独立打开第二条 `endpoint.subscribeAudioStream(...)` | 同一蓝牙端点出现双订阅与切换期竞态；待机音频绕过 `AgentMediaAdapter` 拦截链，导致自动化注入音频与真实通话音频语义不一致 |
| **A4** | `AgentMediaAdapter` ↔ `EndpointVisualStreamRelay` 双向循环引用 | `AgentMediaAdapter` 持有 `visualRelayResolver` 并依赖 `EndpointVisualStreamRelay`；同时 `EndpointVisualStreamRelay` 反向静态调用 `AgentMediaAdapter::buildPerceivedImageFrame` 与 `AgentMediaAdapter.endpointImageSourceId(endpoint)` | 适配器与中继器职责边界缠绕、形成包内双向强耦合，无法独立演进与单测隔离 |
| **A5** | `YoLogProvider` 与 `app/build.gradle` `defaultConfig` | `YoLogProvider.config()` 无条件写死 `.minLevel(LogLevel.DEBUG)`；`app/build.gradle` 在 `defaultConfig` 直接读取 `local.properties` 中的 `OPENAI_API_KEY` / `QWEN_API_KEY` 注入 `BuildConfig` | Release APK 携带开发者本地 API Key 明文常量，且在生产环境持续输出高噪 `DEBUG` 日志，带来严重安全与性能隐患 |

### 1.2 `:biz_ggec_record` 侧耦合与 Release 泄漏清单

| # | 审计对象 | 根因缺陷 | 生产与架构风险 |
|---|---|---|---|
| **R1** | `YoRecordClientImpl.startAvStream()` 与 `syncMediaCaptureState()` | 启动或同步 AV 流时无条件调用 `startPendantCapture()`，经 `PendantRecordStorage` 将原始 PCM / Opus / JPEG 裸媒体直接写入公共存储 `/sdcard/GGECRecord/audioimg/` | 生产环境后台对话或实时流期间静默落盘用户私密语音与画面至公共 SD 卡，构成隐私泄漏与存储失控 |
| **R2** | `PendantMediaRecorder` 与 `PendantRecordStorage`（均在 `src/main`） | `PendantMediaRecorder` 将「BLE 媒体解帧 + Opus 解码 + 内存最新 JPEG 缓存」与「本地文件落盘（`AudioFileWriter` / `opusOut` / JPEG 落盘）」强融合；`PendantRecordStorage` 直接常驻 `src/main` | 实时流式主轨与调试落盘工具职责不分，Release 产物被迫携带调试文件存储实现与落盘 IO 逻辑 |
| **R3** | `RecordProductCatalog`（`api/RecordProductCatalog.java`） | `AMBIQ_FEATURES` 无条件静态注册 `RecordDevice.Capability.AV_PROTOCOL_DEBUG` | Release APK 仍向外广播并暴露底层 AV 协议调试能力入口 |
| **R4** | `YoRecordClientImpl.startMediaDownload(...)` | 通过 `RecordLog.i(...)` 直接拼接并打印明文 WiFi 热点密码（`" pwd=" + password`） | 用户 WiFi 凭证在 Release logcat 与落盘日志文件（`earbuds.log`）中明文暴露 |
| **R5** | `CameraImageCoordinator.expireTimedOut(...)` | 内嵌测试专用的 `boolean stubbedZeroClock = nowElapsedMs == 0L && req.armedElapsedMs() == 0L;` 分支 hack，用于迁就 JVM 单测中 `SystemClock.elapsedRealtime()` 默认返回 `0` | 测试妥协侵入生产状态机核心超时判定；真实时钟单调性依赖未通过显式时钟源端口注入 |

### 1.3 `:biz_agent` 侧基线核验结论

`:biz_agent` 已通过 `checkBizAgentCorePureJava`、`checkBizAgentNoDeviceTerms`、`checkBizAgentNoPluginLeaksInKernel` 等门禁保持纯净内核，但仍需补齐 Release 纯净度守卫（`checkBizAgentReleasePurity`），永久禁止未来向通用智能体底座引入任何 `Debug*` 注入器、硬编码开发凭据或绕过 `AgentLogAdapter` 的原始日志输出。

---

## 二、统一高内聚低耦合数据源架构设计

### 2.1 设计核心原则

1. **单一底层订阅真源（Single-Subscription Single-Source）**：每个硬件端点（`AgentEndpointPort`）的音频流与图像流分别至多存在 **1 条**底层 BLE 订阅，统一收口于 `:app` 的 `EndpointMediaHub`（聚合 `EndpointAudioStreamRelay` + `EndpointVisualStreamRelay`），彻底根治音频脑裂与视觉双解码。
2. **单向无环映射（Acyclic Mapping）**：将 JPEG 压缩、缩放、dHash/亮度特征提取与 `MediaFrame` 构造抽离为无状态的 `ImageFramePerceptionMapper`，使 `AgentMediaAdapter`、`EndpointMediaHub`、`EndpointVisualStreamRelay` 形成严格单向有向无环图（DAG）。
3. **纯 Java 拦截器 SPI（Pure-Java Interceptor Port）**：在 `com.ggec.iot.domain.ai.port` 声明 `AudioStreamInterceptor` 与 `VisualFrameInterceptor`（零 Android / SDK 依赖，自带 `NO_OP` 常量）；生产默认直通零开销，调试能力仅在 `wiring` 装配根经变体工厂注入。
4. **底层被动旁路 SPI（Passive Lower-Layer Tap）**：`:biz_ggec_record` 的 `PendantMediaRecorder` 仅保留纯内存解帧/解码/流式派发职责，通过单向只读旁路接口 `PendantMediaDebugSink` 向外暴露可选观测点；`src/release` 绑定 `NO_OP`，`src/debug` 绑定 `FileCapturePendantMediaDebugSink`（封装 `PendantRecordStorage`）。
5. **显式时钟与敏感信息脱敏**：`CameraImageCoordinator` 通过构造注入单调时钟 `LongSupplier`（默认 `SystemClock::elapsedRealtime`，单测注入可控虚拟时钟），彻底删除 `stubbedZeroClock`；`:biz_ggec_record` 所有 WiFi/配网日志严禁打印明文 `password`/`passwd`（仅允许打印掩码或是否为空状态）。

### 2.2 端到端统一数据源全景架构图

```mermaid
flowchart TB
    subgraph HW["Hardware Sources (:biz_ggec_record & :app/platform)"]
        YRC["YoRecordClient / YoRecordClientImpl\n(BLE Pendant AV Stream & Control)"]
        PMR["PendantMediaRecorder\n(Pure In-Memory Demux / Opus->PCM16 / Latest JPEG)"]
        CIC["CameraImageCoordinator (Track A On-Demand)\n(Freshness Cache Hit 0ms OR Transient AV + Injected Clock)"]
        MIC["AndroidVoiceCapture\n(Phone Mic 16kHz PCM16, platform/ai/voice)"]
    end

    subgraph TAP["Passive Lower-Layer Tap SPI (:biz_ggec_record/internal/media)"]
        PMS["PendantMediaDebugSink (Read-Only Passive SPI)\nrelease: NO_OP | debug: FileCapturePendantMediaDebugSink -> PendantRecordStorage"]
    end

    subgraph PORT["Pure-Java Interceptor SPI (:app/domain/ai/port)"]
        ASI["AudioStreamInterceptor\n(Pure Java, default NO_OP)"]
        VFI["VisualFrameInterceptor\n(Pure Java, default NO_OP)"]
    end

    subgraph RELAY["Single-Subscription Relays (:app/provider/biz_agent/node)"]
        EMH["EndpointMediaHub\n(Single Owner per AgentEndpointPort)"]
        EAR["EndpointAudioStreamRelay\n(1x subscribeAudioStream -> Standby VAD OR Active Realtime)"]
        EVR["EndpointVisualStreamRelay\n(1x subscribeImageStream -> Drop-Oldest Worker -> Ambient OR Realtime)"]
        IFM["ImageFramePerceptionMapper\n(Stateless JPEG Resize + dHash/Luma + MediaFrame Builder)"]
        AMA["AgentMediaAdapter\n(Thin Facade: Delegates to Hub / PhoneMic / Playback)"]
    end

    subgraph AGENT["Downstream Consumers (:biz_agent/internal/kernel)"]
        AUP["AudioUplinkPipeline\n(Realtime Voice Uplink)"]
        WKE["WakeupEngine\n(Standby VAD / Hybrid Cascade Wakeup)"]
        MPH["MediaPerceptionHub\n(Unified Multimodal Frame Buffer)"]
        CVO["ContinuousVisualObserver\n(FrameChangeGate -> VLM -> RollingSceneBuffer)"]
        RTE["RealtimeToolExecutionHandler\n(Track A get_camera_image & Visual Grounding)"]
    end

    YRC --> PMR
    PMR -->|"Passive Read-Only Tap (Zero Blocking)"| PMS
    PMR -->|"In-Memory Latest JPEG & Non-Dropping Notify"| CIC
    PMR -->|"PCM16 Stream"| EAR
    PMR -->|"JPEG Stream (Track B)"| EVR

    EMH --> EAR
    EMH --> EVR
    EVR -->|"Stateless One-Way Call"| IFM
    AMA -->|"Stateless One-Way Call"| IFM
    AMA -->|"Resolve Endpoint Streams"| EMH
    MIC -->|"Phone PCM16"| AMA

    ASI -.->|"Intercept / Inject PCM16 (Debug Only)"| EAR
    ASI -.->|"Intercept / Inject PCM16 (Debug Only)"| AMA
    VFI -.->|"Observe / Intercept Frame (Debug Only)"| EVR

    EAR -->|"Standby Audio Route"| WKE
    EAR -->|"Active Call Audio Route"| AUP
    AMA -->|"Phone Mic Audio Route"| AUP
    EVR -->|"Realtime Visual Route"| MPH
    EVR -->|"Ambient Visual Route"| CVO
    MPH --> CVO
    CIC -->|"Track A Fresh/On-Demand Image"| RTE
```

### 2.3 关键组件职责与解耦契约

| 组件 / 接口 | 所在模块与包路径 | 核心职责与唯一所有权 | 强制解耦约束 |
|---|---|---|---|
| `AudioStreamInterceptor` | `:app` `com.ggec.iot.domain.ai.port` | 纯 Java 音频帧拦截与注入端口：`attach(String streamId, FrameSink downstream) -> InterceptedSink`（`extends FrameSink, AutoCloseable`），提供零分配 `NO_OP` 常量 | 严禁 import Android / `:biz_agent` / `provider.**`；仅操作 `byte[] pcm16`、`int sampleRateHz`、`long timestampMs` 与纯 Java 回调 |
| `VisualFrameInterceptor` | `:app` `com.ggec.iot.domain.ai.port` | 纯 Java 视觉帧观测/拦截端口：`attach(String sourceId, FrameSink downstream) -> InterceptedSink`（`extends FrameSink, AutoCloseable`），提供 `NO_OP` 常量 | 严禁阻塞 BLE 回调线程；与音频拦截器正交独立 |
| `EndpointMediaHub` | `:app` `com.ggec.iot.provider.biz_agent.node` | 按 `endpointId` 统一管理 `EndpointAudioStreamRelay` 与 `EndpointVisualStreamRelay` 实例生命周期（连接创建、断连退订、全局释放） | 宿主侧访问外设实时音图流的**唯一入口**；`AgentSessionOrchestrator` 不再直接调用 `endpoint.subscribeAudioStream(...)` |
| `EndpointAudioStreamRelay` | `:app` `com.ggec.iot.provider.biz_agent.node` | 对单端点至多持有 1 次 `endpoint.subscribeAudioStream(...)`；以原子路由在「待机 VAD 消费者（`WakeupEngine`）」与「活跃实时通话消费者（`AudioUplinkPipeline`）」之间无缝切换，统一挂载 `AudioStreamInterceptor` | 彻底消除音频脑裂；切换输入源或关闭会话时确定性释放订阅，不泄漏 BLE 音频流 |
| `EndpointVisualStreamRelay` | `:app` `com.ggec.iot.provider.biz_agent.node` | 对单端点至多持有 1 次 `endpoint.subscribeImageStream(...)`；BLE 线程 O(1) drop-oldest 覆盖，单工作线程调用 `ImageFramePerceptionMapper` 完成单次压缩与特征提取，原子扇出至实时视觉或持续环境感知 | 不再反向引用 `AgentMediaAdapter`；单向依赖 `ImageFramePerceptionMapper` 与 `VisualFrameInterceptor` |
| `ImageFramePerceptionMapper` | `:app` `com.ggec.iot.provider.biz_agent.node` | 纯工具映射类：提供 `endpointImageSourceId(endpoint)` 与 `toPerceivedMediaFrame(sourceId, jpegBytes, timestampMs)`，内部复用 `ImageFrameCompressor.processForPerception` 填充 `MediaFrame.META_VISUAL_*` | 无状态、零外部反向依赖，彻底切断 `AgentMediaAdapter` ↔ `EndpointVisualStreamRelay` 循环引用 |
| `AgentMediaAdapter` | `:app` `com.ggec.iot.provider.biz_agent.node` | 薄翻译门面：将 `EndpointMediaHub`（外设音/图）、`AndroidVoiceCapture`（手机麦，经 `AudioStreamInterceptor`）及 `AiAudioPlayback` / `AiAudioRoutePort` 翻译为 `:biz_agent` 的 `AudioInputStream` / `MediaInputSource` / `AudioOutputSink` | 零 `Debug*` 符号引用；零自建重复端点订阅；零循环引用 |
| `PendantMediaDebugSink` | `:biz_ggec_record` `com.yovo.biz_ggec_record.internal.media` | 底层只读被动旁路 SPI：`isActive()`、`startSession(sessionPrefix)`、`onOpusPacket(opusBytes)`、`onPcmFrame(pcm16, sampleRateHz)`、`onJpegAssembled(jpegBytes, crcOk, index, onSavedPath)`、`stopSession()`，提供 `NO_OP` 常量 | 仅在独立异步抓取路径或 Debug 显式开启时触发；`PendantMediaRecorder` 主轨默认纯内存运行，**绝不隐式写盘** |
| `CameraImageCoordinator` | `:biz_ggec_record` `com.yovo.biz_ggec_record.internal.session` | 轨道 A 按需拍照合并等待队列与自治短开 AV 状态机，构造注入 `LongSupplier elapsedRealtimeMsClock` | 彻底移除 `stubbedZeroClock` 测试 hack；保持非丢帧路径，不与轨道 B 竞争丢帧队列 |

---

## 三、Debug / Release 编译期彻底隔离契约

核心策略：**放弃「`src/main` 引用 `Debug*` + `src/release` 放同名 `Debug*` 空壳」的影子替换反模式**，改为「`src/main` 定义纯生产 SPI + `src/release` 零开销 `NO_OP` 变体绑定 + `src/debug` 独立隔离调试实现」的编译期变体装配模式。

### 3.1 `src/main` vs `src/release` vs `src/debug` 三源集隔离契约矩阵

| 隔离维度 | `src/main`（公共生产主源集） | `src/release`（生产发布变体） | `src/debug`（开发与真机 E2E 变体） |
|---|---|---|---|
| **`:app` 变体装配入口** | `wiring/AppContainer`、`wiring/AiGraph` 仅依赖纯生产契约 `wiring/AppVariantHooks`（提供 `audioStreamInterceptor()`、`visualFrameInterceptor()`、`verboseDiagnosticsEnabled()`、`allowSeededDevSecrets()` 与 `NO_OP` 默认实例），由同构工厂 `wiring/VariantHooksFactory.create()` 构造 | `app/src/release/java/com/ggec/iot/wiring/VariantHooksFactory.java`：直接返回 `AppVariantHooks.NO_OP`（即 `AudioStreamInterceptor.NO_OP`、`VisualFrameInterceptor.NO_OP`、`verboseDiagnosticsEnabled() == false`、`allowSeededDevSecrets() == false`） | `app/src/debug/java/com/ggec/iot/wiring/VariantHooksFactory.java`：创建并绑定 `DebugMediaStreamHub`，暴露其 `AudioStreamInterceptor` / `VisualFrameInterceptor` 视图，开启 `verboseDiagnosticsEnabled() == true` 与 `allowSeededDevSecrets() == true` |
| **`:app` 调试类与包边界** | **零 `Debug*` 类、零 `Debug*` 符号引用**；`AgentMediaAdapter` 只接收构造注入的 `AudioStreamInterceptor` | **零 `Debug*` 类**（彻底删除原 `src/release/.../DebugAudioStreamInjector.java` 影子桩） | 全部调试类收敛于 `com.ggec.iot.debug` 包：`DebugMediaStreamHub`（唯一状态中心）+ `DebugAudioInjectorReceiver`（仅调用同包 `DebugMediaStreamHub`，**绝不 import `com.ggec.iot.provider.**`**） |
| **`:app` AndroidManifest** | 仅声明生产组件；`RecordMainActivity` 严格 `android:exported="false"`；零测试 `BroadcastReceiver` | 不额外注入任何调试组件或 `exported="true"` 覆盖；合并后 Manifest 零 `.debug.*` 组件与 `INJECT_AUDIO` Action | `app/src/debug/AndroidManifest.xml` 仅在 Debug 声明 `DebugAudioInjectorReceiver`（`com.ggec.iot.debug.INJECT_AUDIO`）与测试用 `RecordMainActivity` 覆盖 |
| **`:app` 日志级别与开发密钥** | `YoLogProvider.bootstrap(context, minLevel)` 接受外部传入日志级别；`app/build.gradle` `defaultConfig` 中 `OPENAI_API_KEY` / `QWEN_API_KEY` 默认恒为 `""` | `LogLevel.INFO`（抑制高频 `DEBUG` 帧/信令日志）；`buildTypes.release` 强制 `OPENAI_API_KEY = ""`、`QWEN_API_KEY = ""`，完全忽略本机 `local.properties` | `LogLevel.DEBUG`；仅在 `buildTypes.debug` 按需读取 `local.properties` 中的开发 API Key 供联调使用 |
| **`:biz_ggec_record` 媒体落盘与调试能力** | `PendantMediaRecorder` 仅做纯内存解帧/解码/流式回调，接收 `PendantMediaDebugSink`（默认 `NO_OP`）；`RecordProductCatalog` 仅通过 `RecordVariantBindings.debugProductFeatures()` 合并调试能力；`src/main` 移除 `PendantRecordStorage` 及协议调试编解码器 | `biz_ggec_record/src/release/java/com/yovo/biz_ggec_record/internal/variant/RecordVariantBindings.java`：`createMediaDebugSink(context)` 返回 `PendantMediaDebugSink.NO_OP`、`isDebugFeaturesEnabled() == false`、`isVerboseBleHexLoggingEnabled() == false`、`debugProductFeatures() == List.of()`、存储查询返回 `null` / `List.of()` / `0`；**零 SD 卡落盘代码、零 `AV_PROTOCOL_DEBUG` 能力广告** | `biz_ggec_record/src/debug/java/com/yovo/biz_ggec_record/internal/variant/RecordVariantBindings.java`：绑定同包 `FileCapturePendantMediaDebugSink` + `PendantRecordStorage`（以及 `internal/protocol/debugcmd/*` 调试指令编解码）；`isDebugFeaturesEnabled() == true`、`debugProductFeatures()` 注入 `AV_PROTOCOL_DEBUG` |
| **`:biz_ggec_record` 凭据安全与测试时钟** | `YoRecordClientImpl` WiFi 配网/下载日志对密码字段强制脱敏（仅输出 `pwdPresent=true/false`）；`CameraImageCoordinator` 仅接收注入的 `LongSupplier` 时钟 | 零明文 WiFi 密码输出；零 `stubbedZeroClock` 等测试妥协分支 | 与生产保持同一脱敏与时钟契约，不破坏安全基线 |

### 3.2 真机自动化 E2E 能力 100% 保留与 Release 零足迹证明

本隔离方案在彻底清除 Release 调试残留的同时，**完整保留且增强了真机自动化 E2E 验收能力**：

```mermaid
sequenceDiagram
    participant ADB as ADB Automation Harness (Debug Only)
    participant RCV as DebugAudioInjectorReceiver (com.ggec.iot.debug)
    participant HUB as DebugMediaStreamHub (AudioStreamInterceptor)
    participant RELAY as EndpointAudioStreamRelay / AgentMediaAdapter
    participant AGENT as AudioUplinkPipeline / WakeupEngine (:biz_agent)
    participant BLE as YoRecordClient Official BLE AV Stream

    Note over ADB,BLE: Debug Build - 100% Real-Device Automated E2E Path
    ADB->>RCV: am broadcast -a com.ggec.iot.debug.INJECT_AUDIO --es wav_path /sdcard/Download/test.wav
    RCV->>HUB: injectWavAsync(wavPath) [Same Package, Zero provider.** Import]
    HUB->>HUB: Set INJECTING=true (Suppress Live Mic/BLE Background Noise)
    loop Every 120ms (3840B 16kHz Mono PCM16 + Lead/Trail Silence)
        HUB->>RELAY: Dispatch Injected PCM16 Frame to Active Consumer
        RELAY->>AGENT: Deliver Exact Same AudioFrameConsumer Contract
    end
    HUB->>HUB: Set INJECTING=false (Restore Live Audio Stream)
    BLE-->>AGENT: Official BLE AV JPEG Stream & Track A get_camera_image (Unmodified Real Hardware Path)
```

- **音频直注无外放**：在 Debug 构建下，`VariantHooksFactory` 将 `DebugMediaStreamHub` 同时注入 `EndpointMediaHub`（统一覆盖待机 VAD 与吊坠实时通话）以及 `AgentMediaAdapter`（覆盖手机麦），测试脚本继续通过标准 `adb shell am broadcast -n com.ggec.iot/.debug.DebugAudioInjectorReceiver -a com.ggec.iot.debug.INJECT_AUDIO --es wav_path ...` 将 16kHz PCM16 WAV 直接按 120ms/3840B 真实帧节奏注入活跃音频流，**全程无需扬声器外放**，且能同步覆盖待机唤醒与实时多轮对话。
- **视觉走官方真实 BLE AV 流**：图像持续感知（轨道 B）与按需取帧（轨道 A `get_camera_image`）始终走真实吊坠 BLE AV 协议链路，确保真机测试覆盖蓝牙拆帧、CRC 校验、dHash 门控与多模态视觉接地全链路。
- **Release 零字节残留保证**：
  1. **字节码零足迹**：`DebugMediaStreamHub`、`DebugAudioInjectorReceiver`、`FileCapturePendantMediaDebugSink`、`PendantRecordStorage` 仅存在于 `src/debug`，根本不参与 Release `compileReleaseJavaWithJavac` 编译；`VariantHooksFactory` 与 `RecordVariantBindings` 在 `src/release` 中直接返回编译期常量 `NO_OP` 与 `false`，经 R8 内联优化后运行时开销趋近于零。
  2. **清单零足迹**：`src/debug/AndroidManifest.xml` 不参与 Release Manifest 合并，Release APK 中不存在任何调试 `BroadcastReceiver`、调试 Action 或额外 `exported="true"` Activity。
  3. **资源与凭据零足迹**：Release 构建不读取 `local.properties` 开发密钥，不包含任何测试 WAV/图片资产，且不向公共外部存储写入裸音视频文件。

---

## 四、编译期 Release 纯净度与层级门禁矩阵

所有架构约束必须以 Gradle 自动化任务固化为硬门禁，杜绝人工 Code Review 漏检导致回归。

### 4.1 跨模块编译期门禁总览表

| 门禁任务名 | 所属模块 | 扫描/校验目标 | 强制拦截规则（任一命中即构建失败） | 挂载生命周期 |
|---|---|---|---|---|
| **`checkAppReleasePurity`** | `:app` | `app/src/main/**`、`app/src/release/**`、`app/build.gradle` | 1. 禁止 `src/main` 与 `src/release` 出现任何 `Debug*` 类文件、类型声明或 `DebugAudio*` / `DebugMedia*` 符号引用；<br>2. 禁止出现 `INJECT_AUDIO`、`com.ggec.iot.debug` 或调试 WAV 路径硬编码；<br>3. 禁止 `YoLogProvider` 在 `src/main` 或 `src/release` 中硬编码 `LogLevel.DEBUG`；<br>4. 校验 `app/build.gradle` 中 `defaultConfig` 与 `release` buildType 不得将 `local.properties` 中的 `OPENAI_API_KEY` / `QWEN_API_KEY` 注入 `BuildConfig` | `preBuild`、`check` |
| **`checkReleaseManifestPurity`** | `:app` | `app/src/main/AndroidManifest.xml`、`app/src/release/AndroidManifest.xml` 以及 Release 合并清单 `build/intermediates/merged_manifests/release/**/AndroidManifest.xml` | 1. 严禁包含 `DebugAudioInjectorReceiver` 或任何 `.debug.` 前缀组件；<br>2. 严禁包含 `com.ggec.iot.debug.INJECT_AUDIO` intent-filter；<br>3. 严禁 `android:debuggable="true"`；<br>4. 校验 `RecordMainActivity` 等非入口页在 Release 清单中严格为 `android:exported="false"`（严禁被异常导出） | `check`、Release 打包链路（`processReleaseMainManifest` 之后） |
| **`checkAppLayering`（扩展版）** | `:app` | **`src/main/java` + `src/debug/java` + `src/release/java`** 全源集 | 在保留既有 `ui`/`data`/`domain`/`provider`/`ViewModel` 全部单向分层规则的基础上，将扫描覆盖扩展至 `src/debug` 与 `src/release`：<br>1. `src/debug` 中的 `com.ggec.iot.debug.**` **严禁** `import com.ggec.iot.provider.**`（必须仅通过 `wiring/VariantHooksFactory` 装配与 `domain/ai/port` 纯 Java 端口交互）；<br>2. 防止 `AgentMediaAdapter` 与 `EndpointVisualStreamRelay` 恢复反向循环引用；<br>3. 禁止 `domain/ai/session/**` 直接绕过统一中继进行裸设备流订阅重复装配 | `preBuild`、`check` |
| **`checkAppDependencyBoundary`（扩展版）** | `:app` | **`src/main/java` + `src/debug/java` + `src/release/java`** 全源集 | 将原有仅限 `src/main` 的业务模块依赖边界检查扩展至全构建变体：<br>1. `src/debug` 与 `src/release` 中非 `provider/<module>` 代码同样不得直接 `import com.yovo.<module>.*`；<br>2. 任何变体代码均不得引用依赖模块的 `.internal.` 或 `.impl.` 包 | `preBuild`、`check` |
| **`checkBizAgentReleasePurity`** | `:biz_agent` | `biz_agent/src/main/**`、`biz_agent/src/release/**` | 1. 禁止出现 `Debug*` 注入器/测试桩类及 `INJECT_AUDIO` 等调试入口；<br>2. 禁止出现开发密钥硬编码或绕过 `AgentLogAdapter` 的原始日志输出；<br>3. 与既有 `checkBizAgentCorePureJava` / `checkBizAgentNoDeviceTerms` / `checkBizAgentNoPluginLeaksInKernel` / `checkBizAgentPerceptionDecoupling` 协同守护纯生产运行时 | `preBuild`、`check` |
| **`checkBizGgecRecordReleasePurity`** | `:biz_ggec_record` | `biz_ggec_record/src/main/**`、`biz_ggec_record/src/release/**` | 1. 严禁 `src/main` 或 `src/release` 存在 `PendantRecordStorage`、`FileCapturePendantMediaDebugSink`、`DebugCommandCodec` 或任何 `Debug*` 调试抓取实现；<br>2. 严禁在 `src/main` / `src/release` 出现 `Environment.getExternalStorageDirectory()`、`GGECRecord/audioimg` 等公共外部存储落盘路径；<br>3. 严禁 `RecordProductCatalog` 无条件硬编码暴露 `AV_PROTOCOL_DEBUG`（必须受 `RecordVariantBindings.debugProductFeatures()` 变体门控）；<br>4. 严禁 `CameraImageCoordinator` 残留 `stubbedZeroClock` 等测试时钟后门；<br>5. 严禁 `RecordLog` 语句中拼接打印明文 WiFi 密码（如 `pwd=`、`passwd=` + 明文变量） | `preBuild`、`check` |

### 4.2 门禁演进与验收闭环

1. **开发期即时反馈（`preBuild` 强拦截）**：所有静态源码与源集门禁挂载于各模块的 `preBuild` 与 `check`，任何违规引入在本地编译首秒即失败阻断，无需等到打包或测试阶段。
2. **Release 产物终态核验**：`checkReleaseManifestPurity` 与 `:app:assembleRelease` 联动，确保合并清单（Merged Manifest）与 R8 混淆产物满足零调试组件、零开发密钥、零公共 SD 卡裸媒体落盘三项上线底线。
3. **跨模块协同校验命令**：重构落地后，通过单一 Gradle 校验入口统一验证三模块门禁、单测与双变体构建：
   - 门禁与单元测试：`:biz_ggec_record:check :biz_agent:check :app:check`
   - Release 清单纯净度与双变体编译：`:app:checkReleaseManifestPurity :app:assembleDebug :app:assembleRelease`
