package com.yovo.biz_ggec_record.internal.download;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * 基于 {@link HttpURLConnection} 的 {@link MediaFetcher} 默认实现。
 * 无第三方依赖，适配设备 {@code http://ip:8080/api/file/download?path=...} 接口。
 */
public final class HttpUrlConnectionFetcher implements MediaFetcher {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int BUFFER_SIZE = 64 * 1024;

    @Override
    public String fetchText(String url) throws IOException {
        HttpURLConnection conn = open(url);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException(describe(conn, code));
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[BUFFER_SIZE];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return out.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }

    @Override
    public long downloadTo(String url, File dest, ProgressListener listener) throws IOException {
        long localLen = (dest.exists() && dest.isFile()) ? dest.length() : 0L;
        HttpURLConnection conn = open(url);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException(describe(conn, code));
            }
            long total = conn.getContentLengthLong();
            if (localLen > 0 && total > 0 && localLen == total) {
                // 本地已完整，跳过，不读正文。
                return localLen;
            }
            // 断点续传暂屏蔽（设备端尚未支持 Range）：未完整则默认从头重新下载。
            return writeBody(conn, dest, total, listener);
        } finally {
            conn.disconnect();
        }
    }

    private long writeBody(HttpURLConnection conn, File dest, long total,
                           ProgressListener listener) throws IOException {
        long written = 0L;
        try {
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(dest, false)) {
                byte[] buf = new byte[BUFFER_SIZE];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    written += n;
                    if (listener != null) {
                        listener.onProgress(written, total);
                    }
                }
                out.flush();
            }
            return written;
        } catch (IOException e) {
            throw new IOException("读取中断(已下载 " + written + "/"
                    + (total >= 0 ? total : "?") + " 字节, contentType="
                    + conn.getContentType() + "): " + e.getMessage(), e);
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Connection", "keep-alive");
        conn.setRequestProperty("Accept-Encoding", "identity");
        return conn;
    }

    /** 构造带状态码/原因/URL/错误体片段的异常信息，便于定位失败原因。 */
    private static String describe(HttpURLConnection conn, int code) {
        StringBuilder sb = new StringBuilder("HTTP ").append(code);
        try {
            String msg = conn.getResponseMessage();
            if (msg != null && !msg.isEmpty()) {
                sb.append(' ').append(msg);
            }
        } catch (IOException ignored) {
            // ignore
        }
        sb.append(" for ").append(conn.getURL());
        try (InputStream es = conn.getErrorStream()) {
            if (es != null) {
                byte[] buf = new byte[512];
                int n = es.read(buf);
                if (n > 0) {
                    sb.append(" body=").append(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {
            // ignore
        }
        return sb.toString();
    }
}
