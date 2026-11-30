# biz_ggec_cg

CG01 眼镜产品族的协议真源（L1）：BF 帧编解码、biz×cmd 命令表、命令队列、接收分发、设备数据模型与能力目录。
参考旧库 `cg01_android_app/biz_cg01`，但按本仓 `architecture-rules.md` 重构为 `api / internal / provider` 三面，
**不复制** 旧 `GlassManager` 单例、可变 POJO、静态队列。

## 对外权威面

- 根门面 `CgSdk`：`open(context)` / `close()`；`startScan/stopScan`、`connect/disconnect`、`snapshot()`、
  `read(capability)`、`write(capability, value)`、`products()`、`feature(modelId, capability)`。
- `api/CgDevice`：项目 / 形态 `Type.GLASSES` / 型号 `CG01` / 能力枚举 / 描述符 / 电量 / 信息 / 快照。
- `api/CgControl`：连接态 `State`、失败分类 `Failure`、`Outcome`、命令回调 `CommandCallback`、监听器 `Listener`。
- `api/CgScan`：扫描筛选（`SERVICE_UUID = 04000400-...`）、`Nearby`、`Listener`。

`api/**` 只依赖 `java.*` / `androidx.annotation` / `api` 自身。

## 内部结构（`internal/`）

```
center/
  CgGraph                 组合根：唯一装配 provider 适配、会话、目录、扫描
  protocol/               BF 帧内核（严格 1:1 旧实现，含 U64=6 字节等怪癖）
    BfFrame BfFlags BfChecksum BfCodec BfDecoded
    BfStreamReassembler BfBigDataAssembler JsonLite
    CgCommandTable CgErrorCode
    basecmd/  （Version/Bond/Unbond/HeartBeat）
    devcmd/   （Info/Time/Battery/Charger/... 全量 get-set）
    model/    （解析模型 CgDevModels）
  command/                CgCommand / CgCommandQueue（单飞行 + 显式超时 + 按 bizCmd 匹配）
  port/                   中层端口：CgCommandLink / CgClassicRadio / CgNearbyPort / CgTransportPort / CgScheduler
  interact/               CgCapabilityMap（能力 ↔ DEV 命令帧）
  catalog/                CgCatalogImpl（CG01 能力目录）+ CgSnapshotAssembler
link/CgSessionImpl        连接 -> 就绪 -> 基线读取 -> 能力读写 / 入站分发
```

`internal/**` 不 import `com.yovo.lib_bluetooth.*`（蓝牙只在 provider）；`center/protocol/**` 不 import `center/command/**`。

## provider 适配（`provider/`）

- `lib_bluetooth/CgBleCommandLink`：`YoBleClient` 普通命令写 `0600...` / 通知 `0500...`，就绪后自动订阅。
- `lib_bluetooth/CgNearbyScanner`：`YoBleClient.subscribeScan` + Service UUID 过滤。
- `lib_bluetooth/CgClassicRadioAdapter`：`YoCbtClient.openLinkSession` 经典链路就绪。
- `CgSchedulerImpl`：单线程调度器（超时/间隔）。

## 依赖

`implementation lib_bluetooth / lib_common`；不依赖 `lib_ggec_audio`（BF 帧不共用）。结构门禁 `checkBizGgecCgBoundary`。

## 用法

```java
CgSdk sdk = CgSdk.open(context);
sdk.startScan(new CgScan.Listener() {
    public void onFound(CgScan.Nearby d) { sdk.stopScan(); sdk.connect(d.address(), ""); }
});
sdk.watch(new CgControl.Listener() {
    public void onStateChanged(CgControl.State s) { /* READY 后 snapshot() 有设备信息 */ }
});
sdk.write(CgDevice.Capability.BACKLIGHT, 3, (code, data, msg) -> { });
sdk.close();
```
