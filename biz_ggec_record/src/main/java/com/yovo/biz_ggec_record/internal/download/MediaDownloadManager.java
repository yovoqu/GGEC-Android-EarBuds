package com.yovo.biz_ggec_record.internal.download;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 会议录音下载器：拉取 {@code .media_manifest.json} → 解析 {@code audios[]} → 逐个下载。
 *
 * <p>纯 Java，不依赖 Android，便于单元测试。网络取数经 {@link MediaFetcher} 注入。</p>
 *
 * <p>URL 规则（参考设备实现）：</p>
 * <pre>
 *   清单：  {base}/api/file/download?path=/mnt/sdcard/.media_manifest.json
 *   文件：  {base}/api/file/download?path=/mnt/sdcard/{audioUrl}
 * </pre>
 * 其中 {@code base} 形如 {@code http://192.168.1.170:8080}。
 */
public final class MediaDownloadManager {

    public static final String SDCARD_ROOT = "/mnt/sdcard";
    public static final String MANIFEST_DEVICE_PATH = SDCARD_ROOT + "/.media_manifest.json";
    private static final String DOWNLOAD_API = "/api/file/download?path=";
    private static final int MANIFEST_RETRY = 3;
    private static final long RETRY_BACKOFF_MS = 500L;
    private static final int FILE_RETRY = 2;
    private static final long FILE_RETRY_BACKOFF_MS = 800L;

    private final MediaFetcher fetcher;
    private final Consumer<String> logger;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile Thread worker;

    public MediaDownloadManager(MediaFetcher fetcher) {
        this(fetcher, null);
    }

    public MediaDownloadManager(MediaFetcher fetcher, java.util.function.Consumer<String> logger) {
        this.fetcher = fetcher;
        this.logger = logger != null ? logger : msg -> {
        };
    }

    private void log(String message) {
        logger.accept(message);
    }

    private static String stackOf(Exception e) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(e.getClass().getName()).append(": ").append(e.getMessage());
        StackTraceElement[] frames = e.getStackTrace();
        int limit = Math.min(frames.length, 6);
        for (int i = 0; i < limit; i++) {
            sb.append(" <- ").append(frames[i]);
        }
        return sb.toString();
    }

    private static String snippet(String s, int max) {
        if (s == null) {
            return "null";
        }
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }

    /** 下载事件回调（在下载线程调用；调用方需自行切主线程）。 */
    public interface Listener {
        void onStarted();

        void onManifestLoaded(int count);

        void onFileStarted(int index, int total, String fileName);

        void onFileProgress(int index, int total, String fileName, long downloadedBytes, long totalBytes);

        void onFileSuccess(int index, int total, String fileName, File file, long bytes);

        void onFileFailed(int index, int total, String fileName, String reason);

        void onFinished(int successCount, int failedCount);

        void onError(String message);
    }

    /** 异步开始下载。 */
    public void start(String baseUrl, File targetDir, Listener listener) {
        cancelled.set(false);
        Thread t = new Thread(() -> run(baseUrl, targetDir, listener), "record-media-download");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    /** 请求取消（在文件之间生效，阻塞中的单次下载不可中断）。 */
    public void cancel() {
        cancelled.set(true);
        Thread t = worker;
        if (t != null) {
            t.interrupt();
        }
    }

    /** 同步执行（包内可见，供单元测试直接调用）。 */
    void run(String baseUrl, File targetDir, Listener listener) {
        try {
            if (listener != null) {
                listener.onStarted();
            }
            log("开始下载 baseUrl=" + baseUrl + " targetDir=" + targetDir.getAbsolutePath()
                    + " exists=" + targetDir.isDirectory() + " writable=" + targetDir.canWrite());
            String manifestUrl = manifestUrl(baseUrl);
            log("清单链接 " + manifestUrl);
            String json = fetchManifestWithRetry(manifestUrl);
            log("清单响应字节=" + (json == null ? 0 : json.length()));
            List<MediaManifestParser.AudioItem> audios = MediaManifestParser.parseAudios(json);
            log("解析完成 audios=" + audios.size());
            if (audios.isEmpty()) {
                log("清单解析为空，原始内容前 600 字: " + snippet(json, 600));
            }
            if (listener != null) {
                listener.onManifestLoaded(audios.size());
            }
            if (!targetDir.isDirectory() && !targetDir.mkdirs() && !targetDir.isDirectory()) {
                throw new IOException("无法创建下载目录(可能缺少存储权限): " + targetDir);
            }
            int total = audios.size();
            int success = 0;
            int failed = 0;
            for (int i = 0; i < total; i++) {
                if (cancelled.get()) {
                    break;
                }
                MediaManifestParser.AudioItem item = audios.get(i);
                final int index = i + 1;
                final String fileName = resolveFileName(item, index);
                final String fileUrl = fileUrl(baseUrl, item.url());
                final File dest = new File(targetDir, fileName);
                log("下载链接 [" + index + "/" + total + "] " + fileUrl
                        + " -> " + dest.getAbsolutePath());
                if (listener != null) {
                    listener.onFileStarted(index, total, fileName);
                }
                final long preLen = (dest.exists() && dest.isFile()) ? dest.length() : 0L;
                Exception lastError = null;
                long bytes = -1L;
                for (int attempt = 1; attempt <= FILE_RETRY; attempt++) {
                    if (cancelled.get()) {
                        break;
                    }
                    try {
                        final long[] totalLogged = {-1L};
                        bytes = fetcher.downloadTo(fileUrl, dest, (downloaded, len) -> {
                            if (totalLogged[0] != len) {
                                totalLogged[0] = len;
                                log("文件大小 [" + index + "/" + total + "] " + fileName
                                        + " contentLength=" + (len >= 0 ? len : "?"));
                            }
                            if (listener != null) {
                                listener.onFileProgress(index, total, fileName, downloaded, len);
                            }
                        });
                        lastError = null;
                        break;
                    } catch (Exception e) {
                        lastError = e;
                        log("文件失败(第 " + attempt + "/" + FILE_RETRY + " 次) ["
                                + index + "/" + total + "] " + fileName + " : " + messageOf(e));
                        if (attempt < FILE_RETRY) {
                            sleepQuietly(FILE_RETRY_BACKOFF_MS);
                        }
                    }
                }
                if (lastError == null && bytes >= 0L) {
                    success++;
                    if (preLen > 0 && bytes == preLen) {
                        log("已完整，跳过 [" + index + "/" + total + "] " + fileName + " bytes=" + bytes);
                    } else {
                        log("文件成功 [" + index + "/" + total + "] " + fileName + " bytes=" + bytes);
                    }
                    if (listener != null) {
                        listener.onFileSuccess(index, total, fileName, dest, bytes);
                    }
                } else if (lastError != null) {
                    failed++;
                    deleteQuietly(dest);
                    log("文件失败 [" + index + "/" + total + "] " + fileName + " : " + messageOf(lastError));
                    log(stackOf(lastError));
                    if (listener != null) {
                        listener.onFileFailed(index, total, fileName, messageOf(lastError));
                    }
                } else {
                    // 被取消且本文件未真正下载：既不算成功也不删设备，停止后续。
                    log("已取消，停止下载 [" + index + "/" + total + "] " + fileName);
                    break;
                }
            }
            log("下载结束 success=" + success + " failed=" + failed);
            if (listener != null) {
                listener.onFinished(success, failed);
            }
        } catch (Exception e) {
            log("下载异常: " + messageOf(e));
            log(stackOf(e));
            if (listener != null) {
                listener.onError(messageOf(e));
            }
        }
    }

    /** 清单 URL：{base}/api/file/download?path=/mnt/sdcard/.media_manifest.json */
    public static String manifestUrl(String baseUrl) {
        return baseUrl + DOWNLOAD_API + encodeQueryPath(MANIFEST_DEVICE_PATH);
    }

    /** 文件 URL：{base}/api/file/download?path=/mnt/sdcard/{audioUrl} */
    public static String fileUrl(String baseUrl, String audioUrl) {
        return baseUrl + DOWNLOAD_API + encodeQueryPath(devicePathFor(audioUrl));
    }

    /** 把 manifest 里的相对 url 拼成设备绝对路径。 */
    public static String devicePathFor(String audioUrl) {
        String u = audioUrl == null ? "" : audioUrl.trim();
        if (u.startsWith(SDCARD_ROOT)) {
            return u;
        }
        if (u.startsWith("/")) {
            return SDCARD_ROOT + u;
        }
        return SDCARD_ROOT + "/" + u;
    }

    private String fetchManifestWithRetry(String url) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < MANIFEST_RETRY; attempt++) {
            if (cancelled.get()) {
                throw new IOException("已取消");
            }
            try {
                return fetcher.fetchText(url);
            } catch (IOException e) {
                last = e;
                log("清单拉取失败(第 " + (attempt + 1) + "/" + MANIFEST_RETRY + " 次): " + messageOf(e));
                sleepQuietly(RETRY_BACKOFF_MS);
            }
        }
        throw last != null ? last : new IOException("manifest 下载失败");
    }

    private static String resolveFileName(MediaManifestParser.AudioItem item, int index) {
        String name = item.filename();
        if (name == null || name.trim().isEmpty()) {
            String url = item.url() == null ? "" : item.url();
            int slash = url.lastIndexOf('/');
            name = slash >= 0 ? url.substring(slash + 1) : url;
        } else {
            int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
            if (slash >= 0) {
                name = name.substring(slash + 1);
            }
        }
        name = sanitize(name);
        if (name.isEmpty()) {
            name = "audio_" + index + ".opus";
        }
        return name;
    }

    private static String sanitize(String name) {
        if (name == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"'
                    || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        while (out.startsWith(".") && !out.startsWith(".media")) {
            out = out.substring(1);
        }
        return out;
    }

    /** 只转义空格，保留 '/'（设备接口要求 path 参数保持原始路径形态）。 */
    private static String encodeQueryPath(String path) {
        return path.replace(" ", "%20");
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String messageOf(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }
}
