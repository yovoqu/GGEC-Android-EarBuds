# 音频编解码重构 · 全量复审（自底而上）

> 对象：`lib_ggec_opus → lib_ggec_audiocodec` 架构重构及其上层调用方改造。
> 方法：按 L0 → L4 逐层静读 + 门禁实跑 + 负向探针 + 单测/编译/打包证据。
> 结论：**PASS**（无阻塞项；2 处可改进已在本次复审中修复）。

## 0. 复审范围与证据口径

- 结构门禁按「目录 + 包前缀」判定，无类名/文件名白名单。
- 每个结论附实跑证据（Gradle 任务 / 测试计数 / 产物），不凭“看起来对”。

## 1. L0 · lib_ggec_audiocodec（编解码基础库）

### 1.1 公开面
- 唯一门面 `GgecAudioCodecSdk`（模块根包）+ `api/**`，实现全部在 `internal/**`。
- `api/` 六类：`AudioCodecFormat`（格式+能力位）、`AudioCodecContract`（几何/码率单源）、
  `AudioDecoder`、`AudioEncoder`、`AudioPcmSink`、`CodecStatus`。
- 结论：公开面收口正确，`internal/**` 不对外。

### 1.2 三格式规范化与分包隔离
- `internal/opus`（解码+编码，JNI besOpus）、`internal/pcm`（恒等直通 + 落盘）、`internal/mp3`（编码，JNI besMp3）。
- 门禁强制 `internal/<fmt>` 互不 import；每包仅一个 public 顶层类型（`OpusCodecs`/`PcmCodecs`/`Mp3Codecs`）。
- **复审修复 R1**：`Mp3EncoderCore` 原借用 `com.bes.opus.OpusUtils.Bytes2Shorts`，属「MP3 反向耦合 Opus 的 vendored 工具」。
  已改为本格式内联 `toShorts(...)`，MP3 不再依赖 Opus 命名空间。

### 1.3 vendored 与原生
- `com.bes.opus` / `com.bes.lame` 包名保持不变（JNI 符号由包名+类名决定）。
- 新增 `com.bes.lame.Mp3Encoder`（此前只有 C JNI、无 Java 绑定）：静态 native 签名与
  `com_bes_lame_Mp3Encoder.c` 逐一对应；`System.loadLibrary("besMp3")`；`close()` 幂等。
- `com.bes.opus.OpusEncoder` 补 `System.loadLibrary("besOpus")`（避免编码器先于解码器使用时链接失败）。
- CMake 两目标 `besOpus` / `besMp3` 未改；四 ABI 均产出 `libbesOpus.so`、`libbesMp3.so`。

### 1.4 失败与生命周期
- 解码器/编码器 `release()` 幂等；写盘失败按 `CodecStatus` 分类且**粘滞**（打开/写入/关闭各一档，不吞异常）。
- `AudioEncoder` 契约已明确「一次一帧（`PCM_FRAME_BYTES`）」（**复审修复 R2**：原表述“整数倍”会让 Opus frame_size 与 MP3 输出缓冲失真，已收紧为单帧）。

### 1.5 门禁有效性（负向探针）
- 在 `internal/mp3` 临时放入 `import ...internal.opus.OpusCodecs` 的探针 → `checkLibGgecAudioCodecBoundary` **BUILD FAILED**；
  删除探针后 **BUILD SUCCESSFUL**。证明格式隔离门禁非空转。

## 2. L0 · lib_ggec_audio（共享音频装配）

- `AudioFrameContract` 全部常量改由 `api.AudioCodecContract` 推导；依赖改为 `:lib_ggec_audiocodec`，
  门禁白名单同步为 `...GgecAudioCodecSdk` + `api.**`，禁 `internal.**`。
- 方向仍为单向 `lib_ggec_audio → lib_ggec_audiocodec/api`；audiocodec 不反向依赖。
- 结论：几何单源保持，边界 CLEAN。

## 3. L1 · biz_ggec_hs / biz_ggec_wy（产品适配）

- provider 目录按「目录=模块名」：`provider/lib_ggec_audiocodec/`；类 `HsAudioCodecProvider` / `WyAudioCodecProvider`。
- 仅做类型翻译：`openDecoder(AudioCodecFormat.OPUS)` → `AudioDecoder` 端口；`openPcmSink(File)` → `AudioFileWriter` 端口；无产品策略。
- `HsGraph` / `WyGraph` 装配点同步；两模块 build 门禁路径/包前缀同步。
- 结论：provider 仍是「第三方 ↔ 端口」唯一适配层，未引入第二套实现。

## 4. L2–L4 · app

- app 未直接依赖 codec 模块；经 `biz_* → lib_ggec_audio(api) → lib_ggec_audiocodec` 传递。
- `:app:compileDebugJavaWithJavac` 触发 app 全部 preBuild 门禁（依赖边界/分层/MVVM/组件归属/显式 import 等）全绿。

## 5. 复审发现与处置

| 编号 | 层 | 发现 | 处置 | 状态 |
|------|----|------|------|------|
| R1 | L0 | MP3 借用 Opus vendored 工具类，跨格式耦合 | 内联 `toShorts`，去除依赖 | 已修复 |
| R2 | L0 | `AudioEncoder.encode` 文档允许“多帧整数倍”，与 Opus/MP3 单帧实现不符 | 契约收紧为“一次一帧” | 已修复 |
| — | docs | `design.md` / `2026-11-full-review` 仍写 `lib_ggec_opus` | 属历史阶段记录，保留不改写历史；`architecture-rules.md` 已更新为现名 | 说明项 |

无兼容层/别名残留：全仓 `*.java/*.gradle/*.pro/*.properties/*.kt` 中 `lib_ggec_opus|YoOpusSdk|YoOpusDecoder|YoPcmWriter|PcmWriterStatus|YoOpusAudioContract|YoOpusCodecProvider|WyOpusCodecProvider` 命中 **0**。

## 6. 验证证据矩阵（本次复审实跑）

| 项 | 命令 | 结果 |
|----|------|------|
| 编解码库编译+原生+打包 | `:lib_ggec_audiocodec:assembleDebug` | BUILD SUCCESSFUL；`lib_ggec_audiocodec-debug.aar` ≈2.79MB，四 ABI 含 `libbesOpus.so`/`libbesMp3.so` |
| 编解码库单测 | `:lib_ggec_audiocodec:testDebugUnitTest` | 11/11 通过 |
| 共享层单测 | `:lib_ggec_audio:testDebugUnitTest` | 34/34 通过 |
| HS 单测 | `:biz_ggec_hs:testDebugUnitTest` | 189/189 通过 |
| WY 单测 | `:biz_ggec_wy:testDebugUnitTest` | 41/41 通过 |
| L0 门禁 | `checkLibGgecAudioCodecBoundary` / `checkLibGgecAudioBoundary` | 通过（含负向探针验证有效） |
| L1 门禁 | `checkBizGgecHsBoundary` / `checkBizGgecWyBoundary` | 通过 |
| L4 全链编译 | `:app:compileDebugJavaWithJavac`（含 9 个 app 门禁） | BUILD SUCCESSFUL |

## 7. 结论

- 架构达成：三种格式（Opus/PCM/MP3）经统一 SPI + 门面服务上层；格式分包高内聚、互不耦合；vendored 为叶子。
- 上层改造达成：`lib_ggec_audio` 与两个 biz provider 已按新架构调用，无旧名残留、无兼容层。
- 复审后无阻塞项；R1/R2 已在本次复审修复并复跑全绿。
