# biz_ggec_cg · CG01 眼镜协议迁移设计（2026-11）

> 权威契约：本文件 + `cg01-protocol-layer.md`（协议字节细节）。
> 依据：`docs/architecture/2026-11-app-rebuild/architecture-rules.md`（四层、provider、自底而上、门禁）、`biz_ggec_hs/README.md`（同族模块的目录契约范本）。
> 结论先行：**不是把 `biz_cg01` 整包搬过来**，而是只搬「BF 帧协议 + 命令表 + 队列 + 设备模型 + 设备信息」，按当前仓 L1 的 `api / internal / provider` 三面重构；旧 `GlassManager` 单例、可变 POJO、静态单例队列一律不复制。

---

## 1. 位置与依赖

```
L0  lib_bluetooth   （BLE: YoBleClient / 经典: YoCbtClient）   ← 传输，不动
    lib_common      （日志缝/权限/工具）
    lib_ggec_audiocodec（Opus 编解码，AI 语音用）
L1  biz_ggec_cg     ★本模块：cg01 协议真源
L2  app/domain/device ← 经 provider/biz_ggec_cg 适配接入 DeviceLinkPort
```

`biz_ggec_cg/build.gradle` 依赖（对齐 `biz_ggec_hs`）：
```gradle
implementation project(':lib_bluetooth')
implementation project(':lib_common')
implementation project(':lib_ggec_audiocodec')   // AI 语音 / Opus（首切片可后置）
```
**不依赖** `lib_ggec_audio`（那是 HS/WY 的帧装配，BF 帧不共用）。协议帧装配只在本模块一处。

---

## 2. 目标目录（对齐 biz_ggec_hs 的 api/internal/provider 三面）

```
biz_ggec_cg/src/main/java/com/yovo/biz_ggec_cg/
  api/                              对外权威面（只依赖 java.* / androidx.annotation / api 自身）
    CgDevice.java                   项目/型号/形态(GLASSES)/能力枚举/描述符/身份/电量/信息/快照
    CgControl.java                  连接态、写入值与动作、失败分类、Outcome、监听器与设备事件
    CgScan.java                     扫描筛选、已识别设备、扫描视图
    CgMediaApi.java                 （影像/录音/相册，首切片可空壳或后置）
    CgAudioApi.java                 （AI 语音流，首切片可后置）
  internal/
    CgGraph.java                    组合根：唯一装配 provider 适配、协议引擎、会话、目录
    center/
      protocol/                     ★BF 帧协议内核（纯字节，无 Android/蓝牙/JSON 依赖除明确编解码器）
        BfFrame.java                帧字段值对象（tag/ver/sid/bizVer/biz/bizCmd/flag/len/data）
        BfFlags.java                位段定义（DataType/CmdType/ReqType/BigData）
        BfCodec.java                封包 + checksum（pack/unpack/checkHeadCs）
        BfChecksum.java
        BfParseResult.java          解帧结果（定长/变长/大数据头/NCK）
        BfBigDataAssembler.java     大数据分片重组
        BfStreamReassembler.java    粘包/拆包缓冲
        CgCommandTable.java         biz×cmd 全表（单一真源：biz、cmd、名称、默认数据类型、getter/setter）
        CgErrorCode.java            错误码 -> 分类枚举
        protocol/
          basecmd/ devcmd/ otacmd/ wificmd/ debugcmd/ customcmd/ cameracmd/ aicmd/
            每个包 = I*Command（契约）+ *CommandCodec（命令<->bytes）+ *CommandParser（bytes<->模型）
      command/                      命令运行期（队列、超时、应答匹配、策略）
        CgCommandQueue.java         单飞行队列 + 显式超时句柄 + 应答匹配（不用全局 Handler 清场）
        CgCommand.java              命令状态机（QUEUED/SENDING/SENT/RECEIVING/DONE/FAILED）
        CgCommandExecutor.java      把 BfFrame 交给 transport 写、把回复路由回队列
      exchange/                     帧路由与流量
        CgFrameRouter.java          按 characteristic/通道把 BLE 数据路由到 协议/音频/大数据
      port/                         中层端口（只在 internal/provider 之间）
        CgBleTransportPort.java     写普通命令、订阅 notify、写音频命令（由 provider 实现）
        CgAudioStreamPort.java      音频流下行（可选）
        CgCommandLink.java
      catalog/                      CgCatalogImpl（能力目录/描述符，型号差异唯一真源）
    link/                           CgSessionImpl（扫描->连接->服务发现->Notify 使能->就绪->握手）
    scan/                           CgNearby（扫描识别：按 §9-6 确定的识别规则）
    audio/                          AI 语音流会话（首切片可后置）
  provider/
    lib_bluetooth/                  CgBleTransport（实现 CgBleTransportPort，封装 YoBleClient）
                                    CgClassicRadio（如用 A2DP/SPP，封装 YoCbtClient）
    lib_common/log/                 CgLog（日志缝，只此一处用 lib_common.log）
  CgSdk.java                        根门面：open(context)/close()，转发 scan/connect/snapshot/write/perform
```

**分层自律（沿用 HS 门禁口径）**：
- `api/` 只 import `java.*` / `androidx.annotation` / `api` 自身；不 import `internal/**`、`provider/**`、`lib_bluetooth`、`android.bluetooth`。
- `internal/**` 不 import `com.yovo.lib_bluetooth.*`（蓝牙只在 `provider/lib_bluetooth`）。
- `internal/center/protocol/**` 不得 import `internal/center/command/**`（协议纯字节，命令运行期在上层）。
- `provider/**` 只做适配：不承载业务规则、不持静态可写状态、不导出 install/setPort。
- 禁 `static volatile` / 静态集合字段 / `Thread.sleep` / `catch(ignored)` / `android.util.Log`（结构门禁照抄 `biz_ggec_hs/build.gradle` 的 `checkBizGgecHsBoundary` + `checkBizProtocolPurity`，改名 `checkBizGgecCgBoundary` + `checkCgProtocolPurity`）。

---

## 3. 旧 → 新 映射表

| 旧（biz_cg01） | 新（biz_ggec_cg） | 处理方式 |
|----------------|-------------------|----------|
| `biz/G01Protocol` | `center/protocol/BfFrame` + `BfFlags` | 可变字段 → 不可变值对象；`create(biz,cmd)` 保留语义，明确 sid 策略（开放问题 Q3） |
| `biz/G01ProtocolPackUtils` | `center/protocol/BfCodec` + `BfChecksum` | 修 U64 长度怪癖（8B 定死），checksum 用 `&0xFF` 等价实现，黄金向量单测 |
| `biz/G01ProtocolDetailHelper` | `BfParseResult`（解帧）+ `CgDiagnostics`（原日志拆出） | 解帧与「打日志」分离；不把中文描述塞进协议层 |
| `biz/G01Receive` | `BfStreamReassembler` + `CgFrameRouter` + `CgInboundDispatcher` | 粘包缓冲/分派/大数据/音频三路分离 |
| `biz/G01bigDataReceive` | `BfBigDataAssembler` | 状态化重组，回调结构不变 |
| `biz/G01AudioReceive` | `audio/CgAudioStreamSession`（后置） | 非 BF 帧，独立流 |
| `biz/G01ACKHelper` | `CgCommandTable.ack(biz,cmd)` | 合并进命令表 |
| `biz/G01ErrorCode` | `CgErrorCode`（分类枚举）+ 资源文案 | 去掉 Context/R 依赖 |
| `biz/G01SidCache` | `command/CgSidCache`（或取消，见 Q3） | 若不需按 sid 回填则删 |
| `biz/G01Command` | `command/CgCommand` | 状态枚举保留，去掉 `String commandId` 靠时间戳 |
| `biz/G01BizCommon` | 删除 | `execute` 直接由各 Command 调 `CgCommandQueue.enqueue` |
| `manager/CommandQueueCenter` | `command/CgCommandQueue` + `CgCommandExecutor` | 单飞行 + 显式超时句柄（ScheduledExecutor），不 `removeCallbacksAndMessages(null)`；`isExecuting` 单源 |
| `manager/G01GlobalEventManager` | `api/CgControl.Listener`（观察者集合）+ `internal` 事件总线（实例，非单例） | 去单例 |
| `biz/{base,devcfg,camera,custom,ota,wifi,ai,debug}/I*Cmd` | `api/CgControl` 或分域 api + `internal/center/protocol/*cmd/I*Command` | 接口收敛到 api，实现落 internal |
| `biz/*/XxxCmdImpl` | `internal/center/protocol/*cmd/XxxCommandCodec` | 命令构造与 flag/data 编码 |
| `biz/*/XxxCmdParser` | `internal/center/protocol/*cmd/XxxCommandParser` | 字节 -> 领域模型 |
| `enums/CmdTypeEnum`, `GlassBizTypeEnum`, `AudioCmdTypeEnum` | `CgCommandTable`（biz/cmd）+ `BfFlags`（位）+ `audio`（opcode） | 单一真源，禁散落魔数 |
| `data/Glass*.java` | `api/CgDevice.*`（不可变 record）+ `internal/.../model`（解析中间体） | 可变 POJO → 不可变 record；未知用显式 UNKNOWN，不用 `"---"` 占位 |
| `GlassManager`（单例门面） | `CgSdk`（门面实例，构造注入 transport） | 去单例与静态装配 |
| `base/GlassBleWifiConstants` | `internal/center/port/CgBleUuids`（UUID）+ `CgCommandTable`（命令常量） | 常量归位 |

---

## 4. 传输绑定（关键：旧 lib_ble/lib_bt → 新 lib_bluetooth）

旧协议层通过 `GGECBLEApi.sendData()` 发、通过 `BleGattDataListener` 收（`GlassManager` L100-130）。新库用 `lib_bluetooth.api.YoBleClient`：

| 旧行为 | 新 `YoBleClient` 调用 |
|--------|----------------------|
| `init(uuidConfigs)` 注册三组 UUID | 连接后在 `BleConnectionObserver` 收到 READY → `discoverServices` + `subscribe(target, AUTO, observer)` 三路 |
| 普通命令写 `06000600-...` | `write(deviceId, BleGattTarget.of(service, writeChar), packData, WRITE_DEFAULT, observer)` |
| 普通命令收 `05000500-...`(notify) | `subscribe(...)` 的 `BleNotificationObserver.onValue` → `CgFrameRouter` |
| 音频流 `...820003` | 同一 `subscribe` 另一 target → `audio` 路 |
| 音频命令 `...820001`/TX `...820002` | 订阅 + `write` 到 TX |
| 大数据（Photo/Thumb） | 同一 notify 通道，按 flag.Bit7 走 `BfBigDataAssembler`；写出用 `writeSplit`（受 MTU） |
| 扫描 + 名称/UUID 过滤 | `subscribeScan` + `BleScanFrameFilter`（识别规则见 Q6） |
| `connect(device, config, listener)` | `connect(BleDeviceId, BleConnectionConfig, BleConnectionObserver)` |
| `isDeviceReady` | `getConnectionSnapshot`/observer 的 ready 态 |

经典侧（若 CG01 音频输出需 A2DP/SPP）用 `YoCbtClient.openLinkSession / connectSpp / send`，**首切片可先只做 BLE**（Q1）。

> 注意：新 `lib_bluetooth` 的 `BleGattTarget`/`BleDeviceId`/`BleConnectionConfig` 都是 `model/` 公开契约，provider 层引用合法；`internal/**` 一律不 `import com.yovo.lib_bluetooth`。

---

## 5. 设备信息与能力目录（眼镜）

`api/CgDevice.java`（对齐 `HsDevice` / `WyDevice` 形状）：
```java
public record Project(String projectId, String displayName) {}
public enum Type { GLASSES }                    // CG01 = 眼镜；后续如有墨镜/运动款另加
public record Product(String modelId, String displayName, String projectId,
                      Type deviceType, Set<Capability> capabilities) {}
public record Radios(String bleAddress, String bleName,
                     String classicAddress, String classicName) {}  // bt_addr/bt_name 来自 GlassInfo
public enum Capability {
    CONNECTION, DEVICE_INFO, BATTERY, CHARGER, TIME, BACKLIGHT, LANGUAGE,
    EQ_MODE, GAME_MODE, PROMPT_VOLUME, STANDBY_TIME, PRIVACY_MODE, STORAGE,
    WEAR_DETECT, BLUETOOTH_NAME, INDICATOR_LIGHT, AUTO_PHOTO,
    CAMERA_SNAP, CAMERA_VIDEO, CAMERA_LIVE, CAMERA_SCAN, CAMERA_THUMB, CAMERA_ALBUM, CAMERA_DELETE,
    RECORD_LOCAL, RECORD_LIST, RECORD_TRANSFER, KEY_SETTINGS,
    AI_VOICE, AI_CHAT, WIFI_TRANSFER, OTA, FACTORY_RESET, DEBUG_LOG
}
public record Battery(int level, int chargerState) { ... }
public record Info(String firmware, String emmcFirmware, String ispVersion, String model,
                   String sn, String btAddress, String btName, long deviceTime) { ... }
public record Snapshot(State connection, Battery battery, Info deviceInfo,
                       Map<Capability, Value> values) {}
```

`internal/center/catalog/CgCatalogImpl`：
- 型号 `MODEL_CG01 = "CG01"`（确认真实 modelId，见 Q3/Q6），`projectId` 待定，`Type.GLASSES`。
- 能力 -> `Feature(title, group, Form, options, range)` 一一对应；`getter/setter` 能力给 `LEVEL/TOGGLE/CHOICE`，纯动作给 `ACTION`，只读信息给 `GATE`。
- 分组：`Group { DEVICE, CAMERA, RECORD, AI, NETWORK, ABOUT }`。
- 型号差异只在 catalog 声明，调用方不写机型分支。

---

## 6. 首切片建议（先支持 cg01，可二判）

**Slice 1（协议内核 + 基础设备域，必须可编译可单测）**
1. `BfFrame/BfFlags/BfCodec/BfChecksum` + 黄金向量单测（含定长/变长/U64/大数据头/NCK）。
2. `CgCommandTable`（全表声明）+ `CgCommandQueue/CgCommand/CgCommandExecutor` + 队列行为单测（超时/匹配/间隔/设备未就绪丢弃）。
3. `base/devcfg` 两族命令（Version/Bond/Unbond/HeartBeat + Info/Time/Battery/Charger/Backlight/Language/PromptVol/EQMode/GameMode/Standby/Privacy/Storage/WearDetection/BluetoothName/IndicatorLight/AutoPhoto）+ 解析单测。
4. `CgDevice` + `CgCatalogImpl` + 设备信息快照装配单测。
5. `CgSdk` + `CgGraph` + `provider/lib_bluetooth/CgBleTransport`（真实 `YoBleClient` 接线）+ `link/CgSessionImpl`（连接->发现->Notify->就绪->Version 握手）。
6. `build.gradle` 结构门禁（照 HS 模板）。

**Slice 2**：CAMERA / CUSTOM(录音列表) / WIFI(status/start/stop) / DEBUG 基础 / OTA 控制帧（不含文件流）。
**Slice 3**：大数据（Photo/Thumb/录音文件）、AI 语音流（音频服务 + Opus）、WiFi 媒体同步编排放 `app` 或另立 `biz_ggec_cg` 子域（见 Q1/Q7）。
**Slice 4**：`app/provider/biz_ggec_cg` 适配器 + `wiring/device` 端点注册（`DeviceTransport.BLE`），让首页能扫到并打开 CG01。

---

## 7. 开放问题（迁之前必须定，先问再动手）

- **Q1 传输范围**：首切片只做 BLE-GATT 普通命令 + 大数据（`YoBleClient`），经典 A2DP/SPP 与 WiFi-HTTP 媒体同步先不做？还是第一版就要「BLE + 经典 + WiFi」全链路？
- **Q2 命令范围**：Slice 1 只做 BASE+DEV，还是要把 CAMERA/CUSTOM 也并进第一版？（决定首切片大小与真机联调点）
- **Q3 型号标识与设备身份**：CG01 的 `modelId`（"CG01"？）、`projectId`、显示名；设备唯一键是否 `(modelId, bleAddress)`，`bt_addr` 作为 `classicAddress` 属性？
- **Q4 旧协议怪癖是否照原样**：U64 按 8B（真机确认？）、sid 恒等 bizCmd vs 递增、checksum 有符号叠加——按我文档的「以真实字节为准」修正，还是严格 1:1 复刻旧行为以保兼容？
- **Q5 是否保留旧 `GlassManager` 语义**：新 `CgSdk` 门面实例 + `api` 分域接口（推荐，合当前架构），调用方从旧 API 迁移过来即可？还是要提供旧 API 兼容层（与当前仓「禁兼容层」冲突，不建议）？
- **Q6 扫描识别规则**：CG01 靠什么被识别（广播名称前缀 / Service UUID `04000400-...` / 厂商数据）？旧 `biz_cg01` 没有 HS 那样的广播解码器，需你给规则或用真机广播抓包定。
- **Q7 媒体/OTA/DB 归属**：Photo/Thumb 大图、录音文件、OTA 文件流、WiFi 媒体同步、文件列表 Room —— 首切片全不做，后续在 `biz_ggec_cg` 内另开 `media/`/`ota/`，还是放 app 数据层？

---

## 8. 验收（可二判）

1. `:biz_ggec_cg:assembleDebug` 通过；`:biz_ggec_cg:testDebugUnitTest` 全绿（重点：BF 黄金向量、队列超时/匹配、命令表解析）。
2. `:biz_ggec_cg:check`（结构门禁）通过：api/internal/provider 边界、protocol 不依赖 command、无静态装配/无 `android.util.Log`/无 `Thread.sleep`。
3. `grep`：`internal/**` 无 `import com.yovo.lib_bluetooth`；`api/**` 无 `internal/provider/android.bluetooth`；`center/protocol/**` 无 `center/command`。
4. 真机：能扫描到 CG01、连接、服务发现、Notify 使能、Version 握手、`cmdInfo` 回读到 `GlassInfo`（如实标注「已读到/已观察」）。

---

## 9. 本轮决议（2026-11-30，已锁定）

| 项 | 决定 |
|----|------|
| 传输范围 | **BLE-GATT + 经典 A2DP/SPP（YoCbtClient）**；WiFi-HTTP 媒体同步后置 |
| 首切片命令 | **BASE + DEV**（其余 Slice 2 起） |
| 协议怪癖 | **严格 1:1 复刻旧行为**（U64 解码按 6 字节、sid=bizCmd、checksum 有符号叠加、backlight 无 setter 位等，全部保留并单测钉住） |
| 设备标识 | `modelId = CG01`，`projectId = CG`，`Type = GLASSES`；扫描按 BLE Service UUID `04000400-0000-1000-8000-009078563412` 识别 |

## 10. 进度（Slice 1a 已完成，已编译/已单测）

已落地并通过 `:biz_ggec_cg:testDebugUnitTest`（25 例全绿）与 `:biz_ggec_cg:check` 结构门禁：

- 模块骨架：`settings.gradle` include、`biz_ggec_cg/build.gradle`（`checkBizGgecCgBoundary` 门禁）。
- 协议内核 `internal/center/protocol/`：`BfFrame`、`BfFlags`、`BfChecksum`、`BfCodec`、`BfDecoded`、`BfStreamReassembler`、`BfBigDataAssembler`、`JsonLite`、`CgCommandTable`、`CgErrorCode`。
- 命令运行期 `internal/center/command/`：`CgCommand`、`CgCommandQueue`（单飞行 + 显式超时 + 按 bizCmd 匹配）。
- 命令族 `protocol/basecmd`、`protocol/devcmd`：BASE(Version/Bond/Unbond/HeartBeat) + DEV 全量 get/set 编解码与解析。
- 设备模型 `api/CgDevice`、`api/CgControl`、`api/CgScan`；目录 `CgCatalogImpl`（CG01/GLASSES）；`CgSnapshotAssembler`。
- 单测：`BfCodecTest`（黄金向量/U64 怪癖/U8 无 setter/变长）、`BfReassemblerTest`（拆包/双帧/乱码重同步/大数据）、`CgCommandTableTest`、`CgParsersTest`、`CgCommandQueueTest`（发送/超时/未就绪/不匹配/无响应/NCK）。

**未做（下一轮）**：`CgSdk` 门面 + `CgGraph` + `provider/lib_bluetooth`（`YoBleClient` 普通命令 + 大数据 + `YoCbtClient` 经典）+ `link/CgSessionImpl`（扫描→连接→发现→Notify→就绪→Version 握手）+ `scan/CgNearby`；再下一轮接入 `app/provider/biz_ggec_cg` 与 `wiring/device` 端点。

## 11. 进度（Slice 1b 已完成：传输与会话接线）

已完成并通过 `:biz_ggec_cg:testDebugUnitTest`（27 例全绿）与 `:biz_ggec_cg:assembleDebug`、`checkBizGgecCgBoundary`：

- 门面 `CgSdk` + 组合根 `internal/center/CgGraph`。
- 会话 `internal/link/CgSessionImpl`：连接→就绪→基线读取（Info/Battery/Charger）→ 能力读写 → 入站分发（普通帧按 biz 分派到 BASE/DEV 解析器并回填快照；大数据经 `BfBigDataAssembler`；NCK 走失败结算）。
- 能力映射 `internal/center/interact/CgCapabilityMap`（DEV get/set + Privacy 4000ms 超时）。
- provider 适配：`CgBleCommandLink`（YoBleClient 写 0600/订阅 0500，READY 后自动订阅并通知就绪）、`CgNearbyScanner`（subscribeScan + Service UUID `04000400-...` 过滤，名称含 CG 兜底）、`CgClassicRadioAdapter`（YoCbtClient.openLinkSession）、`CgSchedulerImpl`。
- 新增单测 `CgSessionImplTest`（就绪触发基线 + Info 回包更新快照；断开转 IDLE）。

**未做（下一轮）**：`app/provider/biz_ggec_cg`（`CgDeviceProviders` / `CgDeviceLinkAdapter` / `CgCapabilityCatalogAdapter`）+ `wiring/device/CgDeviceEndpoint` 注册到 `DeviceEndpoints`（`DeviceTransport.BLE`）；真机联调（扫描→连接→Info）与「已读到/已观察」标注。

## 12. 进度（Slice 1c 完成：音频流接收 + app 端点接入）

已完成并通过验证：

- **音频流接收**（补齐「接收分发：普通/大数据/音频流」）：`api/CgAudio`（OpusConfig/Event/Listener）、`internal/center/protocol/audio/CgAudioParser`（`FF FF` Opus 取包、smart-voice 配置、start/stop 事件）、会话 `onAudioStream/onAudioCmd` 路由、`CgSdk.watchAudio`、`CgBleCommandLink` 订阅音频服务 `…820003/…820001`；单测 `CgAudioParserTest`。
- **app 端点接入**：`app/provider/biz_ggec_cg/{device,value,record}`（`CgDeviceProviders` / `CgDeviceLinkAdapter` / `CgCapabilityCatalogAdapter` / `CgValueMapper` / `CgEmptyRecordPort`）+ `wiring/device/CgDeviceEndpoint`；`DeviceTransport` 增 `BLE_CG`（与 HS 的 `BLE` 隔离）；`DeviceGraph` 注册端点；`app/build.gradle` 增依赖。
- 验证：`:biz_ggec_cg:testDebugUnitTest`（含协议黄金向量、队列、解析、音频）全绿；`:app:compileDebugJavaWithJavac` 成功；`:app:preBuild` 全部门禁通过；`:app:testDebugUnitTest` BUILD SUCCESSFUL。

**边界/后续（非本轮目标阻断项）**：真实设备联调（扫描→连接→Info）尚未在真机观察，标注「已读到」；CAMERA/CUSTOM/WIFI/OTA 命令族、大数据文件（Photo/Thumb/录音）、WiFi-HTTP 媒体同步按先前决策属后续切片。
