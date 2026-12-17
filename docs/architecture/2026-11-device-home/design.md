# 设备首页 UI 组件 · 架构设计（推倒重来）

> 触发：设备首页组件架构重构（公共卡片 + 定制组件），按 YoAgentDocs「架构审查 → 架构设计 → 实现」流程。
> 范围：`app` 模块 `ui/device/home` 与 `ui/device/component` 切片。不动领域/数据/provider 层。

## 1. 分层（Android 应用模块：View / ViewModel / Model）

- **View**：`ui/device/home`（页面 + 定制组件）、`ui/device/component`（公共组件）。只做渲染与事件上送。
- **ViewModel**：`DeviceHomeViewModel`。持台账观察、内联开关写入槽、派发意图。
- **Model / 映射**：`domain/device/*`（经用例）+ `DeviceHomeUiMapper`（纯 Model→UiState，无 View/Context）。

## 2. 组件分层（公共 / 定制）

```
ui/device/component        // 公共组件：与业务无关、可复用
  DeviceLayouts            // 布局参数工厂（matchWrap / 页边距 / 竖距）
  DeviceSectionHeader      // 版块标题（与行文字对齐）
  DeviceCardView           // 公共卡片：一张卡的渲染（标题 + 尾槽），支持整列/半列
  DeviceCardRow            // 卡片排布：一行一列 / 一行两列
  BatteryGlyphView         // 电量电池图形（自绘原语）

ui/device/home             // 定制组件：设备首页专用
  DeviceHeroSectionView    // 概览：状态胶囊 + 产品主图 + 三段电量
  DeviceBatteryStrip       // 三段电量（复用 BatteryGlyphView）
  DeviceHomeSectionView    // 一个版块：标题 + 卡片排布（复用公共组件）
  DeviceHomeSectionsView   // 动态版块列表（体验设置 / AI / 录音与媒体 / 更多）
  DeviceHomePage           // 装配：标题栏 + 概览 + 版块 / 空态
  DeviceHomeUiState/Mapper/ViewModel, DeviceTitleView
```

**关键决策：不再用 YoList 承载首页行。** 首页是「版块 + 卡片」结构，卡片的宽度（整列/半列）、
尾槽（图标+箭头 / 开关）、按压面都由卡片自身统一；YoList 的行模型不表达半列卡片，套用会逼出补丁。
公共卡片 `DeviceCardView` 承载所有行：入口卡（尾槽=图标+箭头）、开关卡（尾槽=开关）。

## 3. 数据链路

### 设计前（旧）
`ShellScreen → DeviceHomeViewModel(ObserveDeviceRoster) → DeviceHomeUiMapper(roster,entries,writes) → DeviceHomeUiState(sections) → DeviceHomePage.rebuild → DeviceHomeSectionsView(5×YoList) → 屏幕`。
问题：版块行全部用 YoList，无法表达「一行两列」卡片；标题与行文字靠硬编码 dp 猜对齐（表面对齐）；组件混职责。

### 设计后（新）
`ShellScreen → DeviceHomeViewModel(ObserveDeviceRoster + WriteDeviceControl) → DeviceHomeUiMapper(roster,entries) → DeviceHomeUiState(dualConnection, sections{cards}) → DeviceHomePage.rebuild → DeviceHeroSectionView + DeviceHomeDualConnectionView + DeviceHomeSectionsView(4×DeviceHomeSectionView→DeviceCardRow→DeviceCardView) → 屏幕`。

## 4. 首页信息架构（四模块 + 独立设备连接中心）

1. **顶部栏（`DeviceTitleView` + `+`）**：设备名称 + `MAC · 型号` + 下拉菜单（仅收录连接成功进入过首页的设备）+ 添加设备按钮。
2. **概览区（`DeviceHeroSectionView`）**：连接状态胶囊 + 产品主图 + 电量槽位（+ 温度状态徽标）。
3. **设备连接中心（`DeviceHomeDualConnectionView`）**：仅在机型支持 `DUAL_CONNECTION_DEVICES` 时显示，采用统一版块标题字阶（`TEXT_SUBHEAD` Medium）与节间距（`SPACE_XL`）。
4. **正文四大语义版块（`DeviceHomeSectionsView`）**：空版块自动省略，**每个可见版块均强制显示标题**：
   - **体验设置（`OddAnchor.FIRST`）**：音效设置（`MUSIC`）、控制设置（`CONTROL`）、佩戴设置（`WEAR`）。
   - **AI（`OddAnchor.FIRST`）**：AI 对话（`PAGE_AI_CHAT`）。
   - **录音与媒体（`OddAnchor.FIRST`）**：录音（`RECORD`）、会议录音（`PAGE_RECORDED_AUDIO`）、音视频（`PAGE_AV_PROTOCOL_DEBUG`）、RTSP 测试（`PAGE_RTSP_PREVIEW`）。
   - **更多（`OddAnchor.LAST`）**：查找设备（`PAGE_FIND_DEVICE`）、本机设置（`FUNCTION`）、OTA（`PAGE_OTA`）、关于设备（`ABOUT`）。

## 5. 卡片尺寸与零孤立半列排布

`DeviceCardView` 由 `DeviceCardRow` 按 `CardSize` 排布：
- `FULL`：整行一张卡（一行一列）。
- `HALF`：两两并排（一行两列）。

`DeviceHomeUiMapper.reflow(cards, oddAnchor)` 对连续 `HALF` 序列自动对称排布（彻底消灭孤立半列卡）：
- 偶数张：全部保持 `HALF`，两两成对；
- 奇数张：按版块 `OddAnchor` 将首张（`FIRST`）或末张（`LAST`）升格为 `FULL`，其余两两配对。

各机型渲染矩阵：
- **HS02**：`体验设置`（音效设置[FULL]、控制设置 | 佩戴设置）→ `AI`（AI 对话[FULL]）→ `录音与媒体`（录音[FULL]）→ `更多`（查找设备 | 本机设置、关于设备[FULL]）。
- **WY01**：`AI`（AI 对话[FULL]）→ `录音与媒体`（录音[FULL]）。
- **HS01**：`体验设置`（音效设置[FULL]、控制设置 | 佩戴设置）→ `录音与媒体`（录音[FULL]）→ `更多`（查找设备 | 本机设置、关于设备[FULL]）。
- **AMBIQ (AIRecord)**：`体验设置`（佩戴设置[FULL]）→ `录音与媒体`（会议录音[FULL]、音视频 | RTSP 测试）→ `更多`（OTA | 关于设备）。

## 6. 统一内边距与标题字阶

- 卡片外沿离屏幕 = `LIST_EDGE`(16dp)。所有版块卡片、概览卡左沿同一竖线。
- 版块标题文字（`DeviceSectionHeader` 与 `DeviceHomeDualConnectionView`）统一采用 `TEXT_SUBHEAD` + `Weight.MEDIUM` + `text3`，左沿 `LIST_EDGE`(16dp)，与卡片底间距 `SPACE_M`(12dp)，版块之间统一顶间距 `SPACE_XL`(24dp)。

## 7. 不做什么

- 不再给首页行套 YoList；不再使用无标题（`titleRes == 0`）版块吞并下一分组；不保留旧 `DeviceCardList`/`DeviceHeroView`。
- 不留兼容层/双轨/TODO/半成品；旧文件删除而非注释冻结。
- 尺寸/颜色/文案只进 `DeviceTheme` 与 `strings.xml`。

## 8. 验收（本轮必须全部通过）

1. 存在公共卡片 `DeviceCardView` + `DeviceCardRow`，支持 `FULL`/`HALF`；`reflow` 保证各机型零孤立半列卡。
2. 首页功能区收敛为四个独立带标题版块：体验设置 / AI / 录音与媒体 / 更多（外加设备连接中心独立面板）。
3. 每个可见版块必显示标题，无版块吞并或间距失衡问题。
4. `DeviceManagementCenter` 仅在 `ConnectSettlement.Ready` 时将新设备写入台账并显示在设备菜单中。
5. `:app:testDebugUnitTest`、架构门禁（`checkAppDependencyBoundary` / `checkAppLayering` / `checkAppMvvmLayers`）与 `:app:assembleDebug` 全绿。
```
