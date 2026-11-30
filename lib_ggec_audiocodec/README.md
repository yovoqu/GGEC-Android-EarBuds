# lib_ggec_audiocodec

音频编解码基础库（L0）：**Opus / PCM / MP3 三种格式**的统一编解码服务。只提供机制，不认识产品。

> 由原 `lib_ggec_opus` 重构而来：不只是改名，而是把「单一 Opus 解码 + PCM 落盘」升级为
> 「按格式选择编解码服务」的统一 SPI，并把 MP3（LAME）从孤立 JNI 收编为正式的编码服务。

## 架构（高内聚 / 低耦合）

```
com.yovo.lib_ggec_audiocodec
├── GgecAudioCodecSdk          唯一门面：按 AudioCodecFormat 暴露三种格式的编解码/落盘服务
├── api/                       公开契约（格式无关）
│   ├── AudioCodecFormat       格式枚举 + 能力位（supportsDecoding / supportsEncoding / mimeType）
│   ├── AudioCodecContract     几何与码率的唯一信息源（16k/16bit/mono/20ms + 各码率推导）
│   ├── AudioDecoder           解码 SPI：编码包 → PCM
│   ├── AudioEncoder           编码 SPI：PCM → 编码包（含 flush）
│   ├── AudioPcmSink           PCM 落盘 SPI
│   └── CodecStatus            落盘状态分类（打开/写入/关闭失败，粘滞）
├── internal/                  实现（包内可见，按格式分包、互不 import）
│   ├── opus/                  Opus 解码/编码（JNI besOpus）
│   ├── pcm/                   PCM 恒等直通 + PCM 文件落盘
│   └── mp3/                   MP3 编码（JNI besMp3 / LAME 3.100）
└── (src/vendored/java)        com.bes.opus / com.bes.lame：第三方 JNI 绑定，包名不可改（JNI 符号由包名+类名决定）
```

三条设计约束（由 `checkLibGgecAudioCodecBoundary` 门禁强制）：

1. **公开面只有** `GgecAudioCodecSdk` 与 `api/**`；`internal/**` 不对外。
2. **格式分包互不依赖**：`internal/opus`、`internal/pcm`、`internal/mp3` 之间零 import，
   每个格式只依赖 `api/**` 与自己的 vendored 绑定 —— 新增格式不触碰其它格式。
3. **vendored 是叶子**：只允许依赖 `api/**`，`com.bes.*` 禁止出现在模块外。

## 三种格式的规范化

| 格式 | 解码 | 编码 | 说明 |
|------|------|------|------|
| `OPUS` | ✅ | ✅ | VOIP / 16 kHz / 单声道 / 20 ms；CBR 16/32/64 kbps 由 `AudioCodecContract` 推导 |
| `PCM`  | ✅（恒等） | ✅（恒等） | 16-bit 小端原始采样；另有 `openPcmSink(File)` 落盘 |
| `MP3`  | ❌ | ✅ | LAME 仅提供编码；用于导出，默认 64 kbps / quality 5 |

上层统一用法：

```java
AudioDecoder decoder = GgecAudioCodecSdk.openDecoder(AudioCodecFormat.OPUS);
byte[] pcm = decoder.decode(opusPacket);
decoder.release();

AudioEncoder mp3 = GgecAudioCodecSdk.openEncoder(AudioCodecFormat.MP3);
byte[] frame = mp3.encode(pcmFrame);
byte[] tail = mp3.flush();
mp3.release();

AudioPcmSink sink = GgecAudioCodecSdk.openPcmSink(file);
sink.writePcm(pcm);
sink.close();
if (sink.status().isFailure()) { /* 记录 sink.status().detail() */ }
```

## 依赖方向

`biz_* → lib_ggec_audio → lib_ggec_audiocodec/api`（几何单源）。本模块不反向依赖任何下游。
