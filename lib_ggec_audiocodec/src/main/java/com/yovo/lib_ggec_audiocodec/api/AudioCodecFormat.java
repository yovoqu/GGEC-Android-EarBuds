package com.yovo.lib_ggec_audiocodec.api;

/**
 * 三种音频编码格式的统一标识与能力声明（格式的单一真源）。
 *
 * <p>本枚举把「格式是什么」与「它能做什么」放在一处：上层只依赖本枚举选择服务，
 * 不再用散落的 if / 字符串去判断某个格式是否支持编解码。新增一种格式时，
 * 只需在枚举里加一项、在 {@code internal} 下补一份实现，门面与上层调用方无需改动。</p>
 *
 * <p>能力位说明：</p>
 * <ul>
 *   <li>{@link #OPUS}：有损压缩，设备上行/下行主用格式，解码与编码都支持；</li>
 *   <li>{@link #PCM}：16-bit 小端原始采样，读写都是恒等直通，另提供文件落盘；</li>
 *   <li>{@link #MP3}：有损压缩，仅用于导出；内置 LAME 只带编码器，故只支持编码。</li>
 * </ul>
 */
public enum AudioCodecFormat {

    /** Opus：VOIP 场景，16 kHz / 单声道 / 20 ms 帧。 */
    OPUS(true, true, "audio/opus"),

    /** PCM：16-bit 小端原始采样，恒等直通并可落盘。 */
    PCM(true, true, "audio/L16"),

    /** MP3：LAME 编码导出，只支持编码。 */
    MP3(false, true, "audio/mpeg");

    private final boolean decoding;
    private final boolean encoding;
    private final String mimeType;

    AudioCodecFormat(boolean decoding, boolean encoding, String mimeType) {
        this.decoding = decoding;
        this.encoding = encoding;
        this.mimeType = mimeType;
    }

    /** 是否支持解码（编码包 → PCM）。 */
    public boolean supportsDecoding() {
        return decoding;
    }

    /** 是否支持编码（PCM → 编码包）。 */
    public boolean supportsEncoding() {
        return encoding;
    }

    /** 该格式对应的 MIME 类型，供上层落盘/分享时声明。 */
    public String mimeType() {
        return mimeType;
    }
}
