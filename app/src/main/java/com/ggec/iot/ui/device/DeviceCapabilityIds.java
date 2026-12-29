package com.ggec.iot.ui.device;

/**
 * 设备能力 id 的常量池：界面里唯一允许出现能力 id 字面量的地方。
 *
 * <p>能力 id 来自 biz 目录（{@code HsDevice.Capability.name()}，经 {@code DeviceCapabilityView.id()} 进入
 * APP），界面只在自己的呈现词汇里引用它——用于把「需要专门组件的行」路由到对应视图
 * （自定义 EQ 曲线、录音列表、双连接设备列表、查找耳机、改名、重启、清除配对、重置手势等）。
 * 除本类之外，界面不得再用别处的字符串字面量判断能力。</p>
 *
 * <p>{@link #LDAC} 与 {@link #VOLUME_ADAPTIVE} 是通用 TOGGLE 能力，没有专门组件：它们只作为
 * 「这条能力必须按通用开关行渲染」的断言锚点在测试里出现，界面代码不按 id 分支。</p>
 */
public final class DeviceCapabilityIds {

    public static final String CUSTOM_EQ = "CUSTOM_EQ";
    public static final String LDAC = "LDAC";
    public static final String VOLUME_ADAPTIVE = "VOLUME_ADAPTIVE";

    /** 声音页（音效设置）里的两个通用选择能力：均衡器预置、音质偏好。 */
    public static final String EQ_MODE = "EQ_MODE";
    public static final String SOUND_QUALITY = "SOUND_QUALITY";

    /** 本机设置（设备功能）里的通用开关能力。 */
    public static final String GAME_MODE = "GAME_MODE";
    public static final String BEGINNER_MODE = "BEGINNER_MODE";
    public static final String INTERPRET = "INTERPRET";

    /** 佩戴设置（WEAR）里的通用开关能力。 */
    public static final String WEAR_DETECT = "WEAR_DETECT";
    public static final String HALL_DETECTION = "HALL_DETECTION";
    public static final String TOUCH_DETECTION = "TOUCH_DETECTION";
    public static final String VOICE_WAKEUP = "VOICE_WAKEUP";
    public static final String VOLUME_REMIND = "VOLUME_REMIND";
    public static final String FALL_ALERT = "FALL_ALERT";

    /** 手势控制（CONTROL）里的触控/按压能力。 */
    public static final String TOUCH_TAP = "TOUCH_TAP";
    public static final String TOUCH_LONG = "TOUCH_LONG";
    public static final String TOUCH_SHORT = "TOUCH_SHORT";
    public static final String TOUCH_DOUBLE = "TOUCH_DOUBLE";

    public static final String AI_CHAT = "AI_CHAT";

    public static final String FIND_EAR = "FIND_EAR";
    public static final String RENAME = "RENAME";
    public static final String REBOOT = "REBOOT";
    public static final String CLEAR_PAIRING = "CLEAR_PAIRING";
    public static final String RESET_CONTROL = "RESET_CONTROL";

    public static final String RECORD_LOCAL = "RECORD_LOCAL";
    public static final String RECORD_STREAM = "RECORD_STREAM";
    public static final String RECORD_LIST = "RECORD_LIST";
    public static final String RECORD_TRANSFER = "RECORD_TRANSFER";
    /** 设备支持 RTSP 预览能力门控。 */
    public static final String RTSP_PREVIEW = "RTSP_PREVIEW";
    /** 设备支持 CAMERA 音视频页入口。 */
    public static final String AV_PROTOCOL_DEBUG = "AV_PROTOCOL_DEBUG";
    /** 设备支持 WiFi STA 配网页入口。 */
    public static final String WIFI_PROVISION = "WIFI_PROVISION";
    /** 主动上下行（录音时仍允许通过该耳机设备播放音频）。 */
    public static final String ACTIVE_DUPLEX = "ACTIVE_DUPLEX";

    /** 关于页里的 APP 级设备管理（重命名别名 / 忘记设备），不来自 biz 能力目录。 */
    public static final String DEVICE_MANAGEMENT = "APP_DEVICE_MANAGEMENT";

    public static final String DUAL_CONNECTION = "DUAL_CONNECTION";
    public static final String DUAL_CONNECTION_DEVICES = "DUAL_CONNECTION_DEVICES";

    private DeviceCapabilityIds() {
    }
}
