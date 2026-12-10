package com.yovo.biz_ggec_record.internal.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class MediaManifestParserTest {

    @Test
    public void parsesAudiosIgnoringOtherSections() {
        String json = "{"
                + "\"version\":1,"
                + "\"photos\":[{\"filename\":\"p.jpg\",\"size\":123}],"
                + "\"videos\":[{\"filename\":\"v.mp4\"}],"
                + "\"audios\":["
                + "  {\"filename\":\"record_1.opus\",\"size\":\"2048\",\"duration\":12.5,"
                + "   \"url\":\"/audio/record_1.opus\"},"
                + "  {\"filename\":\"record_2.opus\",\"size\":4096,\"duration\":3.0,"
                + "   \"url\":\"/audio/record_2.opus\"}"
                + "]}";
        List<MediaManifestParser.AudioItem> items = MediaManifestParser.parseAudios(json);
        assertEquals(2, items.size());
        assertEquals("record_1.opus", items.get(0).filename());
        assertEquals("/audio/record_1.opus", items.get(0).url());
        assertEquals(12.5, items.get(0).duration(), 0.0001);
        assertEquals("record_2.opus", items.get(1).filename());
        assertEquals(3.0, items.get(1).duration(), 0.0001);
    }

    @Test
    public void toleratesMissingCommaBeforeAudiosAsInSpecExample() {
        // 文档 §2.6 示例在 sports 数组后缺逗号；只截取 audios 片段，应仍能解析。
        String json = "{\"version\":1,"
                + "\"sports\":[{\"filename\":\"s.mp4\"}]"
                + "\"audios\":[{\"filename\":\"record_x.opus\",\"duration\":1.0,"
                + "\"url\":\"/audio/record_x.opus\"}]}";
        List<MediaManifestParser.AudioItem> items = MediaManifestParser.parseAudios(json);
        assertEquals(1, items.size());
        assertEquals("/audio/record_x.opus", items.get(0).url());
    }

    @Test
    public void returnsEmptyWhenNoAudiosKey() {
        assertTrue(MediaManifestParser.parseAudios("{\"version\":1,\"photos\":[]}").isEmpty());
        assertTrue(MediaManifestParser.parseAudios("").isEmpty());
        assertTrue(MediaManifestParser.parseAudios(null).isEmpty());
    }

    @Test
    public void handlesNestedBracesAndEscapedQuotes() {
        String json = "{\"audios\":[{\"filename\":\"a\\\"b.opus\",\"url\":\"/audio/a.opus\"}]}";
        List<MediaManifestParser.AudioItem> items = MediaManifestParser.parseAudios(json);
        assertEquals(1, items.size());
        assertEquals("/audio/a.opus", items.get(0).url());
    }
}
