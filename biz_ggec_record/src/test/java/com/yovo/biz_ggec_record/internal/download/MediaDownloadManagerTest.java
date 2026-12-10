package com.yovo.biz_ggec_record.internal.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MediaDownloadManagerTest {

    private static final String BASE = "http://192.168.1.170:8080";

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void urlRulesMatchDeviceApi() {
        assertEquals(BASE + "/api/file/download?path=/mnt/sdcard/.media_manifest.json",
                MediaDownloadManager.manifestUrl(BASE));
        assertEquals(BASE + "/api/file/download?path=/mnt/sdcard/audio/record_1.opus",
                MediaDownloadManager.fileUrl(BASE, "/audio/record_1.opus"));
        assertEquals(BASE + "/api/file/download?path=/mnt/sdcard/x.opus",
                MediaDownloadManager.fileUrl(BASE, "x.opus"));
        assertEquals("/mnt/sdcard/.media_manifest.json",
                MediaDownloadManager.MANIFEST_DEVICE_PATH);
        // 已是绝对值时不重复拼接
        assertEquals(BASE + "/api/file/download?path=/mnt/sdcard/a/b.opus",
                MediaDownloadManager.fileUrl(BASE, "/mnt/sdcard/a/b.opus"));
    }

    @Test
    public void downloadsAllAudiosInOrder() throws IOException {
        FakeFetcher fetcher = new FakeFetcher();
        String manifest = "{\"version\":1,\"audios\":["
                + "{\"filename\":\"record_1.opus\",\"url\":\"/audio/record_1.opus\"},"
                + "{\"filename\":\"record_2.opus\",\"url\":\"/audio/record_2.opus\"}]}";
        fetcher.texts.put(MediaDownloadManager.manifestUrl(BASE), manifest);
        fetcher.files.put(MediaDownloadManager.fileUrl(BASE, "/audio/record_1.opus"),
                "AAA".getBytes(StandardCharsets.UTF_8));
        fetcher.files.put(MediaDownloadManager.fileUrl(BASE, "/audio/record_2.opus"),
                "BBBB".getBytes(StandardCharsets.UTF_8));

        File dir = temp.newFolder("out");
        RecordingListener listener = new RecordingListener();
        new MediaDownloadManager(fetcher).run(BASE, dir, listener);

        File f1 = new File(dir, "record_1.opus");
        File f2 = new File(dir, "record_2.opus");
        assertTrue(f1.exists());
        assertTrue(f2.exists());
        assertEquals("AAA", new String(Files.readAllBytes(f1.toPath()), StandardCharsets.UTF_8));
        assertEquals("BBBB", new String(Files.readAllBytes(f2.toPath()), StandardCharsets.UTF_8));

        assertEquals(2, listener.manifestCount);
        assertTrue(listener.fileStarted.contains("1/2 record_1.opus"));
        assertTrue(listener.fileStarted.contains("2/2 record_2.opus"));
        assertEquals(2, listener.successCount);
        assertEquals(0, listener.failedCount);
        assertEquals(2, listener.finishedSuccess);
        assertEquals(0, listener.finishedFailed);
        // 请求顺序：清单 → 文件1 → 文件2
        assertEquals(MediaDownloadManager.manifestUrl(BASE), fetcher.requested.get(0));
        assertEquals(MediaDownloadManager.fileUrl(BASE, "/audio/record_1.opus"),
                fetcher.requested.get(1));
        assertEquals(MediaDownloadManager.fileUrl(BASE, "/audio/record_2.opus"),
                fetcher.requested.get(2));
    }

    @Test
    public void fallsBackToUrlBasenameWhenFilenameMissing() throws IOException {
        FakeFetcher fetcher = new FakeFetcher();
        String manifest = "{\"audios\":[{\"url\":\"/audio/rec_from_url.opus\"}]}";
        fetcher.texts.put(MediaDownloadManager.manifestUrl(BASE), manifest);
        fetcher.files.put(MediaDownloadManager.fileUrl(BASE, "/audio/rec_from_url.opus"),
                "Z".getBytes(StandardCharsets.UTF_8));

        File dir = temp.newFolder("out");
        new MediaDownloadManager(fetcher).run(BASE, dir, new RecordingListener());
        assertTrue(new File(dir, "rec_from_url.opus").exists());
    }

    @Test
    public void partialFailureKeepsGoingAndReportsCounts() throws IOException {
        FakeFetcher fetcher = new FakeFetcher();
        String manifest = "{\"audios\":["
                + "{\"filename\":\"a.opus\",\"url\":\"/audio/a.opus\"},"
                + "{\"filename\":\"b.opus\",\"url\":\"/audio/b.opus\"}]}";
        fetcher.texts.put(MediaDownloadManager.manifestUrl(BASE), manifest);
        // 只提供 a，b 缺失 → b 失败
        fetcher.files.put(MediaDownloadManager.fileUrl(BASE, "/audio/a.opus"),
                "a".getBytes(StandardCharsets.UTF_8));

        File dir = temp.newFolder("out");
        RecordingListener listener = new RecordingListener();
        new MediaDownloadManager(fetcher).run(BASE, dir, listener);

        assertEquals(1, listener.successCount);
        assertEquals(1, listener.failedCount);
        assertEquals(1, listener.finishedSuccess);
        assertEquals(1, listener.finishedFailed);
        assertTrue(listener.fileFailed.contains("2/2 b.opus"));
    }

    @Test
    public void manifestFailureReportsError() throws IOException {
        FakeFetcher fetcher = new FakeFetcher();
        fetcher.failText = true;
        File dir = temp.newFolder("out");
        RecordingListener listener = new RecordingListener();
        new MediaDownloadManager(fetcher).run(BASE, dir, listener);
        assertNotNull(listener.error);
    }

    private static final class FakeFetcher implements MediaFetcher {
        final Map<String, String> texts = new HashMap<>();
        final Map<String, byte[]> files = new HashMap<>();
        final List<String> requested = new ArrayList<>();
        boolean failText;

        @Override
        public String fetchText(String url) throws IOException {
            requested.add(url);
            if (failText) {
                throw new IOException("boom");
            }
            String t = texts.get(url);
            if (t == null) {
                throw new IOException("no manifest: " + url);
            }
            return t;
        }

        @Override
        public long downloadTo(String url, File dest, ProgressListener listener) throws IOException {
            requested.add(url);
            byte[] b = files.get(url);
            if (b == null) {
                throw new IOException("no file: " + url);
            }
            try (FileOutputStream out = new FileOutputStream(dest)) {
                out.write(b);
            }
            if (listener != null) {
                listener.onProgress(b.length, b.length);
            }
            return b.length;
        }
    }

    private static final class RecordingListener implements MediaDownloadManager.Listener {
        int manifestCount = -1;
        int successCount;
        int failedCount;
        int finishedSuccess = -1;
        int finishedFailed = -1;
        String error;
        final List<String> fileStarted = new ArrayList<>();
        final List<String> fileFailed = new ArrayList<>();

        @Override
        public void onStarted() {
        }

        @Override
        public void onManifestLoaded(int count) {
            this.manifestCount = count;
        }

        @Override
        public void onFileStarted(int index, int total, String fileName) {
            fileStarted.add(index + "/" + total + " " + fileName);
        }

        @Override
        public void onFileProgress(int index, int total, String fileName, long downloadedBytes,
                                   long totalBytes) {
        }

        @Override
        public void onFileSuccess(int index, int total, String fileName, File file, long bytes) {
            successCount++;
        }

        @Override
        public void onFileFailed(int index, int total, String fileName, String reason) {
            failedCount++;
            fileFailed.add(index + "/" + total + " " + fileName);
        }

        @Override
        public void onFinished(int successCount, int failedCount) {
            this.finishedSuccess = successCount;
            this.finishedFailed = failedCount;
        }

        @Override
        public void onError(String message) {
            this.error = message;
        }
    }
}
