package com.ggec.iot.provider.biz_agent.node;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class ImageFrameCompressorAndAdapterTest {

    @Test
    public void computesDHash64AndLumaStatsForDarkOccludedAndPatternedGrids() {
        int[] darkGrid = new int[72];
        Arrays.fill(darkGrid, 0xFF040404);
        ImageFrameCompressor.VisualFeatures dark =
                ImageFrameCompressor.computeVisualFeaturesFromPixels(darkGrid);
        assertEquals("0000000000000000", dark.dHash64Hex());
        assertEquals(4.0f, dark.lumaMean(), 0.01f);
        assertEquals(0.0f, dark.lumaStd(), 0.01f);
        assertTrue("Occluded dark lens must satisfy lumaStd < 4.5 && lumaMean < 14.0",
                dark.lumaStd() < 4.5f && dark.lumaMean() < 14.0f);

        // Strictly descending left->right in every row -> all 64 bits set
        int[] descendingGrid = new int[72];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 9; x++) {
                int v = 240 - x * 25;
                descendingGrid[y * 9 + x] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        }
        ImageFrameCompressor.VisualFeatures desc =
                ImageFrameCompressor.computeVisualFeaturesFromPixels(descendingGrid);
        assertEquals("ffffffffffffffff", desc.dHash64Hex());
        assertTrue(desc.lumaMean() > 100.0f);
        assertTrue(desc.lumaStd() > 50.0f);

        // Alternating bright (220) and dark (20) columns -> 10101010 per row -> 0xaaaaaaaaaaaaaaaa
        int[] stripesGrid = new int[72];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 9; x++) {
                int v = (x % 2 == 0) ? 220 : 20;
                stripesGrid[y * 9 + x] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        }
        ImageFrameCompressor.VisualFeatures stripes =
                ImageFrameCompressor.computeVisualFeaturesFromPixels(stripesGrid);
        assertEquals("aaaaaaaaaaaaaaaa", stripes.dHash64Hex());
        assertEquals(16, stripes.dHash64Hex().length());
        assertTrue(stripes.lumaStd() > 90.0f);
    }

    @Test
    public void buildPerceivedImageFrameAttachesVisualMetadataAndDimensions() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, 10, 20, (byte) 0xFF, (byte) 0xD9};
        ImageFrameCompressor.ProcessedImage processed = new ImageFrameCompressor.ProcessedImage(
                jpeg, "0123456789abcdef", 128.456f, 42.123f, 640, 480);

        MediaFrame frame = AgentMediaAdapter.buildPerceivedImageFrame(
                "endpoint.record_wearable:image", processed, 987654321L);

        assertEquals("endpoint.record_wearable:image", frame.sourceId());
        assertEquals(MediaModality.IMAGE, frame.modality());
        assertEquals("image/jpeg", frame.mimeType());
        assertArrayEquals(jpeg, frame.payload());
        assertEquals(987654321L, frame.timestampMs());
        assertEquals(640, frame.width());
        assertEquals(480, frame.height());
        assertEquals("0123456789abcdef", frame.metadata().get(MediaFrame.META_VISUAL_DHASH64));
        assertEquals("128.46", frame.metadata().get(MediaFrame.META_VISUAL_LUMA_MEAN));
        assertEquals("42.12", frame.metadata().get(MediaFrame.META_VISUAL_LUMA_STD));
    }

    @Test
    public void buildPerceivedImageFrameHandlesUndecodableBytesGracefully() {
        byte[] raw = new byte[]{1, 2, 3, 4};
        MediaFrame frame = AgentMediaAdapter.buildPerceivedImageFrame(
                "endpoint.record_wearable:image", raw, 12345L);
        assertEquals(MediaModality.IMAGE, frame.modality());
        assertArrayEquals(raw, frame.payload());
        assertEquals(12345L, frame.timestampMs());
    }
}
