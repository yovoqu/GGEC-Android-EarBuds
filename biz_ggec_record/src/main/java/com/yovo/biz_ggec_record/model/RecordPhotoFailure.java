package com.yovo.biz_ggec_record.model;

/**
 * 录播穿戴终端获取实时照片（复用 AV 流最新 JPEG 帧）的结构化失败分类。
 */
public enum RecordPhotoFailure {
    /** 设备未连接或协议链路未就绪。 */
    NOT_CONNECTED,
    /** 摄像头滑盖已关闭（纯音频模式 av_type=1 或 Hall 闭合），无法采集图像。 */
    CAMERA_COVERED,
    /** 设备正在本地会议录音，固件拒绝并发开启 AV 视频流。 */
    BUSY_MEETING_RECORD,
    /** 设备正处于独立音频会话中，暂不可抢占切换 AV 视频流。 */
    BUSY_AUDIO_SESSION,
    /** 等待 AV 流推送有效 JPEG 帧超时。 */
    TIMEOUT,
    /** 请求被更新的拍照请求取代或设备拒绝启动。 */
    FAILED
}
