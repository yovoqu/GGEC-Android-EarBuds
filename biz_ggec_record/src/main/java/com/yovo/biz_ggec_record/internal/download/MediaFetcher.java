package com.yovo.biz_ggec_record.internal.download;

import java.io.File;
import java.io.IOException;

/**
 * 设备 http server 的最小取数抽象（{@code /api/file/download?path=...}）。
 * 抽成接口是为了让 {@link MediaDownloadManager} 不依赖具体网络实现，便于单元测试。
 */
public interface MediaFetcher {

    /** 拉取文本内容（用于 .media_manifest.json）。失败抛 {@link IOException}。 */
    String fetchText(String url) throws IOException;

    /**
     * 下载到文件，返回实际写入字节数。
     *
     * @param dest     目标文件（父目录需已存在）
     * @param listener 进度回调；{@code totalBytes} 未知时为 {@code -1}
     */
    long downloadTo(String url, File dest, ProgressListener listener) throws IOException;

    interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }
}
