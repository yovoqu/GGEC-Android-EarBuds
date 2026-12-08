package com.ggec.iot.domain.record.model;

/**
 * 挂件落盘 PCM 文件快照（领域侧，不含 IO）。
 */
public record PendantPcmFile(
        String absolutePath,
        String fileName,
        long sizeBytes
) {
    public PendantPcmFile {
        absolutePath = absolutePath == null ? "" : absolutePath;
        fileName = fileName == null ? "" : fileName;
        if (sizeBytes < 0L) {
            sizeBytes = 0L;
        }
    }
}
