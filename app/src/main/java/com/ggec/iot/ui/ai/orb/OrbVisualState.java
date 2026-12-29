package com.ggec.iot.ui.ai.orb;

/**
 * 统一 AI 形象全生命周期 14 态专属视觉枚举（覆盖悬浮球、全屏通话页中心与对话空态，纯 UI 层模型，100% 零撞脸）：
 * <ul>
 *   <li>{@link #IDLE_READY}：未接通 / 准备就绪（深星空蓝 + 12 段静止虚线环 + 柔和双圆点眸）</li>
 *   <li>{@link #WAKEUP_STANDBY}：离线低功耗待命唤醒（暗夜深青 + 雷达慢扫单弧 + 轻眯守望双短横）</li>
 *   <li>{@link #WAKING}：端侧/语义唤醒确认中（冰川电青 + 外扩唤醒脉冲环 + 聚焦竖眸）</li>
 *   <li>{@link #CONNECTING}：正在接通（钴蓝 + 彗星高速旋弧 + 交替闪烁光点眸）</li>
 *   <li>{@link #CONNECTED_READY}：云端已接通热备待命（翡翠绿 + 双层常亮翡翠细环 + 清澈睁眼圆眸）</li>
 *   <li>{@link #SILENT_LISTENING}：静默聆听（深海靛青 + 双层缓呼吸波纹环 + 半垂温柔聆听眸）</li>
 *   <li>{@link #VISUAL_OBSERVING}：视觉感知中（极光青碧 + 四角取景框光弧 + 左右扫视胶囊眸 + 镜头微标）</li>
 *   <li>{@link #LISTENING_ACTIVE}：正在聆听（亮天海蓝 + 声波双涟漪 + 随电平跃动高亮胶囊眸；自由说/UI按住/物理VAD统一态）</li>
 *   <li>{@link #THINKING}：深度思考（星云紫罗兰 + 双星轨道公转光环 + 大小仰视思考眸）</li>
 *   <li>{@link #SPEAKING}：语音播报（活力蓝绿 + 律动声波厚环 + 欢快上弯月牙笑眼）</li>
 *   <li>{@link #MUTED}：麦克风静音（石板灰 + 静止灰环 + 水平闭眼线 + 右下角红底静音斜杠微标）</li>
 *   <li>{@link #SUSPENDED}：弱网挂起 / 正在重连（琥珀暖橙 + 双断弧缓转 + 高低交替等待眸）</li>
 *   <li>{@link #ENDED}：通话正常结束（夜暮灰蓝 + 极淡完全静止单细环 + 舒缓闭目休息弧，唯一闭目态）</li>
 *   <li>{@link #ERROR}：真实错误态（珊瑚警示红橙 + 急促警示脉冲环 + X 形警示眸）</li>
 * </ul>
 */
public enum OrbVisualState {
    HIDDEN,
    IDLE_READY,
    WAKEUP_STANDBY,
    WAKING,
    CONNECTING,
    CONNECTED_READY,
    SILENT_LISTENING,
    VISUAL_OBSERVING,
    LISTENING_ACTIVE,
    THINKING,
    SPEAKING,
    MUTED,
    PAUSED,
    SUSPENDED,
    ENDED,
    ERROR
}
