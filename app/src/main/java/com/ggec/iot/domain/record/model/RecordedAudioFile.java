package com.ggec.iot.domain.record.model;

/**
 * 一个已下载的录音文件（领域模型，纯 Java，不依赖 java.io）。
 */
public final class RecordedAudioFile {

    private final String name;
    private final String path;
    private final long sizeBytes;
    private final long modifiedMs;

    public RecordedAudioFile(String name, String path, long sizeBytes, long modifiedMs) {
        this.name = name == null ? "" : name;
        this.path = path == null ? "" : path;
        this.sizeBytes = sizeBytes;
        this.modifiedMs = modifiedMs;
    }

    public String name() {
        return name;
    }

    /** 文件绝对路径（供播放等使用）。 */
    public String path() {
        return path;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public long modifiedMs() {
        return modifiedMs;
    }
}
