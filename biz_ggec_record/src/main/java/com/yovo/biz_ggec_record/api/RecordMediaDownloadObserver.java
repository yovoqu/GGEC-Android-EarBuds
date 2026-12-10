package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;

import java.io.File;

/**
 * 会议录音下载事件（设备 WiFi 连上后，先拉 {@code .media_manifest.json}，再逐条下载 audios）。
 *
 * <p>所有回调在主线程派发。索引 {@code index}/{@code total} 均从 1 开始，便于直接展示“第 N/M 个”。</p>
 */
public interface RecordMediaDownloadObserver {

    /** 已下发 CmdHttpStart，等待设备 WiFi 就绪并开始拉取清单。 */
    default void onDownloadStarted() {
    }

    /** 清单解析完成。@param audioCount audios 条目数（0 表示设备无录音） */
    default void onManifestLoaded(int audioCount) {
    }

    /** 开始下载某个文件。 */
    default void onFileStarted(int index, int total, @NonNull String fileName) {
    }

    /**
     * 单个文件下载进度。
     *
     * @param downloadedBytes 已下载字节
     * @param totalBytes      文件总字节；未知时为 {@code -1}
     */
    default void onFileProgress(int index, int total, @NonNull String fileName,
                                long downloadedBytes, long totalBytes) {
    }

    /** 单个文件下载成功。@param file 落盘文件 */
    default void onFileSuccess(int index, int total, @NonNull String fileName,
                               @NonNull File file, long bytes) {
    }

    /** 单个文件下载失败，继续下一个。 */
    default void onFileFailed(int index, int total, @NonNull String fileName, @NonNull String reason) {
    }

    /** 全部完成（含部分失败）。 */
    default void onDownloadFinished(int successCount, int failedCount) {
    }

    /** 致命错误（未连接 / 清单拉取失败等），流程终止。 */
    default void onDownloadError(@NonNull String message) {
    }
}
