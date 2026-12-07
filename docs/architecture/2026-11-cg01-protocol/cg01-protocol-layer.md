# CG01（G01）蓝牙交互协议层 · 彻底梳理

> 对象：旧库 `D:\A_yoprogram\Gitlab_Gallery\cg01_android_app` 的协议层。
> 目的：在动手迁 `biz_ggec_cg` 之前，把「一条 BLE 数据从进来到变成业务对象」的每个字节、每条命令、每个状态机钉死。
> 证据等级：全部为「已读到」（有代码位置），**未接真机 / 未抓包**，运行期行为仍需真机核对（见 §9）。
> 只覆盖**蓝牙交互协议**；WiFi/HTTP 媒体传输、OTA 文件流、Room 数据库、Opus 编解码、P2P、MMKV 属于外围，另列 §8 边界。

---

## 0. 协议层在旧库里的位置

```
lib_ble (GGECBLEApi)        ← BLE 扫描/连接/GATT 读写/Notify（传输，机制层）
lib_bt  (GGECA2dpApi)       ← 经典蓝牙 A2DP/SPP（音频输出，机制层）
        ▲
biz_cg01                    ← ★协议层 + 业务命令层 + 设备外观
  biz/G01Protocol, G01ProtocolPackUtils, G01Receive,
      G01ProtocolDetailHelper, G01bigDataReceive, G01AudioReceive,
      G01ACKHelper, G01ErrorCode, G01SidCache, G01Command, G01BizCommon
  biz/{base,devcfg,camera,custom,ota,wifi,ai,debug,audio}/  I*Cmd + *CmdImpl + *CmdParser
  enums/CmdTypeEnum, GlassBizTypeEnum, AudioCmdTypeEnum, ...
  data/Glass*.java
  manager/CommandQueueCenter, G01GlobalEventManager
  GlassManager             ← 唯一对外门面（单例）
```

协议层核心 = `G01Protocol`（帧对象）+ `G01ProtocolPackUtils`（封包/校验）+ `G01Receive`/`G01ProtocolDetailHelper`（收包/解帧）+ `CommandQueueCenter`（命令排队与应答匹配）+ 各 `*CmdImpl/*CmdParser`（命令字与业务对象互转）。

---

## 1. 线格式（Wire Format）· 全部已核对

物理承载：**BLE GATT**（普通命令），另有**两路 BLE 音频服务**（音频流 + 音频命令）。

### 1.1 普通命令帧（`G01ProtocolPackUtils.packData` L21-48 / `G01ProtocolDetailHelper` L16-206）

```
偏移  字段      长度   说明
0     tag       2B    固定 0x42 0x46 = ASCII "BF"（G01Protocol.tag 默认 "BF"）
2     cs        1B    checksum。= bytes[3..end] 全部相加（按有符号 byte 相加后取低 8 位），
                      不包含 tag 与 cs 自身（getCheckSum L50-56 / calCs L74-90）
3     ver       1B    协议版本。高4位 major / 低4位 minor；默认 18 = 0x12 = 协议 1.2
4     sid       1B    序列号。ack/nck 时须原样回带 req 的 sid，请求方据此对应请求
5     bizVer    1B    业务版本。格式同 ver，默认 18 = 0x12
6     bizCmd    1B    Bit5~7 = 业务号 biz(0~7)，Bit0~4 = 命令字 cmd(0~31)
7     flag      1B    标志位，见 §2
8..9  len       2B    仅当 flag.Bit0_3 > 4（变长）时存在；大端
10..  data     变长   仅当 flag.Bit0_3 > 4 时长度由 len 给出；定长类型(1/2/4)无 len 字段
```

- `G01Protocol.create(biz, cmd)` = `(biz<<5)|cmd`，并令 `sid = bizCmd`（L111-116）。**sid 初值恒等于 bizCmd**，不是递增序号。
- `packData` 只写 `bizCmd` 单字节（L29），biz/cmd 合并在该字节里。
- 定长类型（Bit0_3 = 1/2/3/4）**不写 len**；变长（5/6/7）才写 2 字节 len。

### 1.2 flag 位定义（`GlassBleWifiConstants` L27-49 / 详细解析 `G01ProtocolDetailHelper` L66-154）

| 位段 | 名称 | 取值 |
|------|------|------|
| Bit0~3 | 数据类型 FlagDataType | 0=None 无数据 / 1=U8(1B) / 2=U16(2B) / 3=U32(4B) / 4=U64(→代码按 **6B** 处理，见怪癖) / 5=Binary(len) / 6=plain text(len) / 7=JSON(len) |
| Bit4~5 | 报文类型 FlagCmdType | 0=REQ 请求 / 1=ACK 正常响应(可带数据) / 2=NCK 异常响应(带 U8 错误码) / 3=IND 主动上报(可带数据) |
| Bit6 | getter/setter | 0=getter / 1=setter（`FLAG_REQ_TYPE_GETTER/SETTER`） |
| Bit7 | 数据类型大类 | 0=普通数据 / 1=大数据（分片，见 §4） |

- **怪癖1**：Bit0_3==4（U64）在 `G01ProtocolDetailHelper` 里 `dataLength = 6`（L100-103）。实际 `cmdTimeSet` 写的是 `putLong` 8 字节（DevConfigCmdImpl L55-59）。→ 读写两侧对 U64 长度不一致，迁移时必须按**真实 8 字节**定死并写单测，不能照抄 6。
- **怪癖2**：checksum 用**有符号 byte 累加**再与 `bytes[2]`（有符号）比较（`G01Receive.checkHeadCs` L164-171）。Java byte 溢出等价于 mod 256，结果可复现；迁到新库用 `(a+b)&0xFF` 等价实现即可，但黄金向量要按原实现生成。

### 1.3 常量（`GlassBleWifiConstants` L17-25）

```
普通命令服务   SERVICE_UUID             04000400-0000-1000-8000-009078563412
               WRITE_CHARACTERISTIC      06000600-0000-1000-8000-009278563412   (APP→设备)
               READ/NOTIFY_CHARACTERISTIC05000500-0000-1000-8000-009178563412   (设备→APP)
音频服务       AUDIO_SERVICE_UUID        65786365-6c70-6f69-6e74-2e636f820000
               AUDIO_STREAM_CHAR         ...820003   (Opus 音频流，设备→APP)
               AUDIO_CMD_CHAR            ...820001   (音频命令，设备→APP)
               AUDIO_CMD_TX_UUID         ...820002   (APP→设备，命令下行)
```

`GlassManager.init` 用三组 UUID 配置 `GGECBLEApi`（L146-164），并在 `bleGattDataListener`（L100-130）按 characteristicUuid 分流：READ→`G01Receive.execute`；STREAM→`G01AudioReceive.executeAudioStream`；CMD→`G01AudioReceive.executeCmd`。

---

## 2. biz × cmd 命令表（`enums/GlassBizTypeEnum` + `enums/CmdTypeEnum`）

**Biz（Bit5~7，0~7）**：0=BASE 基础 / 1=DEV 设备配置 / 2=OTA / 3=WIFI / 4=DEBUG 调试 / 5=CUSTOM 自定义(录音) / 6=CAMERA 相机 / 7=AI。

| Biz | Cmd | 名称 | 方向/形态 | 数据 (flag 类型) |
|-----|-----|------|-----------|------------------|
| **BASE(0)** | 0 | Version 版本协商 | REQ/ACK | None |
| | 1 | Bond 绑定 | setter JSON `{uuid,type,model,timestamp}` | JSON |
| | 2 | Unbond 解绑 | setter text(uuid) | text |
| | 3 | HeartBeat 心跳 | REQ/ACK | None（响应 `GlassHearBeat.heartBeatSid`） |
| **DEV(1)** | 0 | Info 查询设备信息 | getter | — → 响应 JSON `GlassInfo` |
| | 1 | Time 眼镜时间 | get/set | getter None / setter U64(8B, 大端 ms) |
| | 2 | Backlight 屏幕亮度 | get/set | U8 |
| | 3 | Language 系统语言 | get/set | U8 (0中/1英) |
| | 4 | Battery 电量 | getter | — → U8 `GlassBattery` |
| | 5 | Charger 充电状态 | getter | — → U8 `GlassCharger`(1充/2满/0未充) |
| | 6 | FactoryReset 恢复出厂 | ACTION | None |
| | 7 | PromptVol 提示音量 | get/set | U8 |
| | 8 | EQMode | get/set | U8 (0默认/1低音/2高音/3人声) |
| | 9 | GameMode | get/set | U8 Toggle |
| | 10 | StandbyTime 待机时间 | get/set | U8 |
| | 11 | PrivacyMode 隐私模式 | get/set（set 超时 4000ms） | U8 (0标准/1隐私/2户外) |
| | 12 | Storage 录音存储 | getter | — → JSON `GlassStorage{total,used,free}` |
| | 13 | WearDetection 佩戴检测 | get/set | U8 Toggle |
| | 14 | BluetoothName 蓝牙名 | get/set | getter None / setter text |
| | 15 | IndicatorLight 指示灯 | get/set | U8 (0自动/1低/2中/3高) |
| | 16 | AutoPhoto 自动拍照 | get/set | U8 Toggle |
| **OTA(2)** | 0 | CmdStart 开始OTA | | |
| | 1 | Stop 结束OTA | | |
| | 2 | FileStart 开始传文件 | | |
| | 3 | Progress 传输进度 | | |
| | 4 | FileCancel 传失败 | | |
| | 5 | FileStop 传结束(CRC) | | |
| | 6 | IspStatus ISP OTA状态上报 | | |
| | 7 | Status BES OTA状态上报 | | |
| | 8 | IspVerify ISP OTA校验上报 | | |
| **WIFI(3)** | 0 | Status 获取wifi状态 | | → JSON `GlassWifiStatus` |
| | 1 | Start 启动wifi | | |
| | 2 | Stop 关闭wifi | | |
| | 3 | HttpStart 启动http server | | → `GlassWifiStartACK{ssid,passwd,mac}` |
| | 4 | HttpStop 关闭http server | | |
| **DEBUG(4)** | 0 | MicDumpStart | | |
| | 1 | MicDumpStop | | |
| | 2 | MoveFile 转存文件 | | |
| | 3 | FactoryReset 强制恢复出厂 | | |
| | 4 | FormatEmmc 强制格式化 | | |
| | 5 | EmmcLog | | |
| | 6 | CleanLog 清日志 | | |
| **CUSTOM(5)** | 0 | RecordStart 开始录音 | | |
| | 1 | RecordStop 停止录音 | | |
| | 2 | RecordStatus 录音状态 | | |
| | 3 | GetAudioList 录音列表 | | → `GlassRecordList` |
| | 4 | GetAudio 获取录音文件 | | |
| | 5 | AudioFileDelete 删除录音 | | |
| | 6 | KeySettings 设置按键 | | JSON `GlassKeySettings` |
| | 7 | KeyGettings 获取按键 | | → `GlassKeySettings` |
| **CAMERA(6)** | 0 | SnapParams 拍照参数 | get/set | JSON `GlassSnapParameter{width,height}` |
| | 1 | VideoParams 录像参数 | get/set | JSON `GlassVideoParameter{duration,width,height}` |
| | 2 | Snap 拍照(count) | | |
| | 3 | Scan 扫码拍照(AI识别) | | |
| | 4 | Live 直播 | | |
| | 5 | Video 录像(duration) | | |
| | 6 | Stop 停止直播/录像 | | |
| | 7 | Thumb 获取缩略图(fileName) | 大数据 | `GlassThumb` |
| | 8 | Photo 获取图片(fileName) | 大数据 | `GlassPhoto` |
| | 9 | FileDelete 删缩略图/图片/视频 | | |
| | 10 | Empty 清空所有媒体 | | |
| | 11 | AVParams AI音视频流参数 | get/set | JSON `{audio_rate,video_fps}` |
| | 12 | AVStart AI音视频流启动 | | |
| | 13 | AVStatus AI音视频流状态 | get | JSON `{status,av_type,duration}` |
| **AI(7)** | 0 | CmdRequest AI语音文本 | | text/json |
| | 1 | CmdResponse AI语音结果 | | |
| | 2 | CmdNetwork AI命令网络 | | |

> 上述「方向/形态/数据类型」以 `*CmdImpl` 实际 setFlag/setData 为准（§3 模板）；未逐一抄写 payload 的 OTA/部分 DEBUG 命令在首切片可先不实现（见设计文档开放问题）。

### 2.1 音频命令（另一条 BLE 特性，非 BF 帧，`enums/AudioCmdTypeEnum`）

16 位 opcode：0x8000 响应 / 0x8001 开始传数据 / 0x8002 验证数据段 / 0x8003 结束传数据 / 0x8004 开始智能语音流 / 0x8005 结束智能语音流 / 0x8006 音乐播放控制 / 0x8008 智能语音确认 / 0x800D 获取解码器配置 / 0x800E 通知语音状态 / 0x800F 角色切换请求 / 0x8010 角色切换AI参数。

`G01AudioReceive.executeCmd`（L41-81）实测识别：
- 前缀 `00 80 29 00 0D 80`（`BES_GLASSES_SMARTVOICE_TAG`）→ 解析 Opus 编解码配置（大端多字段，`GlassOpusConfig`）。
- `05 80 00 00` → OP_STOP_SMART_VOICE_STREAM。
- `04 80 01 00 02` → OP_START_SMART_VOICE_STREAM。

`G01AudioReceive.executeAudioStream`（L29-39）：数据以 `FF FF` 开头 → 去掉前 3 字节，余下即 Opus 包，抛给 `notifyAudioStreamReceived`。

---

## 3. 命令构造模板（`biz/*/*CmdImpl extends G01BizCommon`）

所有命令 impl 统一套路（以 `DevConfigCmdImpl` 为准，L39-240）：

1. `create(cmd)` = `G01Protocol.create(BizX, cmd)`，默认 `flag_Bit0_3 = NONE`。
2. **getter**：直接 `execute(create(cmd), callback)`（flag_Bit6 默认 0=getter）。
3. **setter**：`p.setFlag_Bit6(SETTER)` + `p.setFlag_Bit0_3(数据类型)` + `p.setData(值)`。
4. 特殊超时：如 `cmdPrivacyModeSet` 用 `execute(p, 4000, callback)`。
5. `execute(...)`（`G01BizCommon` L6-30）→ `new G01Command(protocol, callback)` → `CommandQueueCenter.enqueue`。

数据编码约定：U8=`(byte)value`；U64=大端 8B；text=`getBytes()`；JSON=Gson/Fastjson 序列化。→ 新库要统一用一处 `ByteOrder.BIG_ENDIAN` 与一处 JSON 编解码。

---

## 4. 接收流水（`G01Receive` L45-176 / `G01bigDataReceive` L52-93 / `G01ProtocolDetailHelper`）

```
BLE notify(READ char) → G01Receive.execute(mac, value)
  1) 若正处大数据接收态(isReceiveBigDataWork) → 全部交给 G01bigDataReceive.receiveBigData 后返回
  2) checkHeadCs(value)?  head==0x42 0x46 且 sum(bytes[3..])==bytes[2]
       - 通过 → logReceiveDataDetail 解出 ProBean
           a. 非分片(isBinPartPack=false) → 清缓冲 → logReceiveDataDetail(ProBean)
           b. 是分片 → 把本包写入 bufferedReceive，凑够(len+10)再放行
       - 不通过 → 缓存到 bufferedReceive，叠加后再校验（粘包/拆包重组）
  3) logReceiveDataDetail(ProBean):
       - isBigData          → G01bigDataReceive.prepareReceive(...)，收满 total 后 parserData
       - g01NCK != null      → CommandQueueCenter.onDataReceived(mac, NCK)（走失败结算）
       - 否则                → parserData(mac, sid, BizCmd, bytes)
  4) parserData: biz =(BizCmd&0xE0)>>5, cmd = BizCmd&0x1F
       bytes 为空/长度<1 → 视为 ACK：G01ACKHelper.mapping(biz,cmd)
       否则按 biz 分派到各 *CmdParser.parserData(cmd, bytes)
       → CommandQueueCenter.onDataReceived(mac, blueData)
```

- **粘包/拆包**：`G01Receive` 用 `ByteArrayOutputStream bufferedReceive` 累积，`isBinPartPack = (bytesLen>10) && (dataLength+10>bytesLen)`（DetailHelper L388/L439）。
- **大数据**（flag.Bit7=1）：首包 data 开头 `segSize(2B) + totalSize(4B)`（DetailHelper L393-407）；后续包若头 `42 46` 则丢 12 字节头写入（`G01bigDataReceive` L56-60）；收满 `mustDataTotalSize` 合并回调。典型用于 Photo/Thumb 大图、录音文件。
- **NCK**：flag.Bit4_5==2，data 起点 1 字节错误码（DetailHelper L368-390），`G01ErrorCode` 映射中文。

### 4.1 CommandQueueCenter 状态机（`manager/CommandQueueCenter` L27-288）

- 单队列 `Queue<G01Command>`，单飞行 `currentCommand`，`COMMAND_INTERVAL=500ms`。
- `isDeviceReady` 门：`BleConnectStateListener.onConnected` → ready=true 并触发；`onDisConnected` → ready=false 且清队列（L280-288）。
- `sendCommand`：`GGECBLEApi.sendData(packData(protocol))`；`needResponse` → SENT + `postDelayed(handleCommandTimeout, timeoutMs)`（默认 2000）；`!needResponse` → 50ms 后直接 COMPLETED。
- `onDataReceived`（L220-271）：有 `currentCommand` 且 `isResponseMatch(data)`（**只比 bizCmd**，G01Command L119-130）→ 回调 SUCCESS + 全局上报；命令 `isCommandFinish()` 才真正 COMPLETED；不匹配 → 当主动上报直发全局事件。
- **已知缺陷（迁移时修正，不复制）**：`mainHandler.removeCallbacksAndMessages(null)` 会连带清除主线程 Handler 上所有消息（L189/L234）；超时用单一 Handler postDelayed，易受其它 post 干扰；`isExecuting` 与 `currentCommand` 双源。

---

## 5. 数据模型（`data/Glass*.java`）

全部是**可变 public 字段 POJO**，`GlassBlueData` 基类带 `bizTypeInt/cmdTypeInt`，JSON 用 Gson/Fastjson 反序列化。字段清单（迁移时改为不可变 record + 显式 unknown，见设计文档）：

- `GlassInfo`：battery, bt_addr, bt_name, bt_status, build_no, charger, emmc_fw_version, firmware, isp_build_no, isp_version, model, sn, time。
- `GlassBattery.battery` / `GlassCharger.state` / `GlassInteger.value` / `GlassHearBeat.heartBeatSid`。
- `GlassStorage{total,used,free}` / `GlassBondACK{btmac,btname,result}`。
- `GlassSnapParameter{width,height}` / `GlassVideoParameter{duration,width,height}` / `GlassSnapList{List<GlassMediaItem>}` / `GlassVideoList` / `GlassRecordList` / `GlassRecordStop` / `GlassMediaItem{filename,size,url}`。
- `GlassThumb{fileName,path,type}` / `GlassPhoto{fileName,path}`。
- `GlassKeySettings{GlassCameraKey camera_key, GlassTouchArea touch_area}`；`GlassCameraKey{click,double_click,long_press}`；`GlassTouchArea{click,double_click,triple_click,long_press,swipe_forward,swipe_backward}`。
- `GlassWifiStatus{cause,httpd,ip,mode,passwd,ssid,status}` / `GlassWifiStartACK{ssid,passwd,mac}`。
- `GlassOpusConfig{periodPerFrame,encodedFrameSize,pcmFrameSize,frameCountPerXfer}` / `GlassAudioACK{cmdType}`。
- `GlassOTACmdStatus.value` / `GlassIspStatus{file,progress}` / `GlassIspVerify.value`。

---

## 6. 错误码（`G01ErrorCode` L14-47）

1 need_more / 2 req_type_len / 3 prot_version / 4 biz_version / 5 prot_len / 6 prot_crc / 7 invalid_data_type / 8 biz_unsupported / 9 cmd_unsupported / 10 cmd_not_implemented / 11 busy / 12 bad_param / 13 data_type_mismatch / 14 json_parse_failed / 15 json_not_array / 16 not_ready / 17 no_memory / 18 payload_not_json / 19 write_nv / 20 illegal_package / 21 failed / 22 bond_another / 23 unexpected / 24 cam_snap_failed / 25 cam_video_failed / 26 cam_get_thumb_failed / 27 file_not_exist / 28 file_read / 29 record_start / 30 record_stop。

新库：错误码 -> 分类枚举（协议错误/业务错误/相机/文件/录音），文案进资源层，不把中文塞进 biz。

---

## 7. 设备信息（眼镜）· `GlassInfo` 全景

`cmdInfo`（DEV/Info，getter）返回 JSON：

| 字段 | 含义 | 备注 |
|------|------|------|
| `battery` | 电量 | % |
| `charger` | 充电状态 | 0未充/1充电/2充满 |
| `firmware` / `emmc_fw_version` | 固件版本 / emmc 固件版本 | 主固件用 `firmware` |
| `isp_version` / `isp_build_no` | ISP 版本 / build 号 | 相机 ISP |
| `build_no` | 构建号 | |
| `model` | 型号 | 设备型号字符串 |
| `sn` | 序列号 | |
| `bt_addr` / `bt_name` / `bt_status` | 经典/IAP 蓝牙地址、名称、状态 | 与 BLE 地址可能不同，需单独字段 |
| `time` | 设备时间 | ms |

其他分散在专命令：`cmdStorage`（存储）、`cmdBattery`、`cmdCharger`、`cmdBluetoothName(Get)`、`cmdBond`（bond ack 带 `btmac/btname`）。

**设备形态**：眼镜（Glasses）。能力域天然分三组：**设备配置（DEV）**、**影像（CAMERA）**、**录音（CUSTOM）**、**AI 语音（AI+音频流）**、**WiFi 传输（WIFI）**、**OTA**。这比耳机（HS）多了「相机/拍照/录像/直播/扫码」与「WiFi 直连传文件」。

---

## 8. 明确不属于「蓝牙交互协议」的东西（首切片不做，另立范围）

| 旧库位置 | 内容 | 归类 |
|----------|------|------|
| `helper/wifi/*`（FileSyncManager / HttpDownImpl / HttpUpImpl / WifiConnectHelper） | WiFi 直连 + HTTP 上传下载媒体 | 媒体传输子系统（WiFi，非 BLE） |
| `helper/ble/MediaSyncHelper` | BLE 触发 + WiFi 文件同步编排 | 媒体同步编排 |
| `helper/ble/OTAHelper`（43KB） | OTA 文件分片、进度、ISP 校验 | OTA 子系统 |
| `media/*`（MediaEis / Mp4Process）、`opus/*` | 视频封装、Opus 编解码 | 编解码（当前仓用 lib_ggec_audiocodec） |
| `db/*`（Room） | 文件列表、会议纪要 | 持久化（当前仓在 app/data） |
| `utils/*`（P2PUtils / MMKVUtils / ArrayUtil / SPHelper） | P2P、KV、数组工具 | 通用工具（当前仓有 lib_common） |
| `GlassManager` 单例门面 | 旧单例 + 静态装配 | 旧架构反模式（当前仓禁静态装配，改门面实例） |

> 「把蓝牙交互的协议挪过来」= §1~§7；§8 这些要么另有对应库，要么后续单开切片。

---

## 9. 待真机核对（已读到但未观察）

1. checksum 有符号 byte 叠加 vs 无符号：黄金向量按原实现生成后，真机抓一帧比对。
2. U64 到底是 6 还是 8 字节（§1.2 怪癖1）：`cmdTimeSet` 写 8B，解析器按 6B，二者矛盾，必须真机确认设备侧期望。
3. `sid` 是否恒等于 bizCmd，还是设备侧要求递增：`create` 恒等 bizCmd，但协议注释说「ack 回带 req 的 sid」——若多个同类请求并发会被覆盖，需确认设备是否只按 bizCmd 匹配（当前 `isResponseMatch` 也只比 bizCmd）。
4. 大数据分片 segSize/totalSize 端序（现为大端）与首包跳过 12 字节头的实际对齐。
5. 音频流 `FF FF` 头 + 丢 3 字节的稳定性和 Opus 参数协商时序。
6. 广告包/扫描识别：旧 `lib_ble` 如何锁定 CG01（按名称？按 Service UUID？按厂商数据？）——**待确认**（旧 biz_cg01 无 HS 那样的广播解码器）。
