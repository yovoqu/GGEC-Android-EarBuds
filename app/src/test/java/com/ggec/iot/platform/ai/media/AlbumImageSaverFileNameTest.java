package com.ggec.iot.platform.ai.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class AlbumImageSaverFileNameTest {

    @Test
    public void sanitizesCaptionSlugAndBuildsDeterministicFileName() {
        assertEquals("", AlbumImageSaver.sanitizeSlug(null));
        assertEquals("", AlbumImageSaver.sanitizeSlug("   "));
        assertEquals("front_view_snapshot", AlbumImageSaver.sanitizeSlug("front view / snapshot!!"));
        assertEquals("menu-01", AlbumImageSaver.sanitizeSlug("menu-01   "));

        String withoutCaption = AlbumImageSaver.buildFileName(1_700_000_000_123L, null);
        assertTrue(withoutCaption.startsWith("GGEC_"));
        assertTrue(withoutCaption.endsWith(".jpg"));

        String withCaption = AlbumImageSaver.buildFileName(1_700_000_000_123L, "coffee mug");
        assertTrue(withCaption.startsWith("GGEC_"));
        assertTrue(withCaption.endsWith("_coffee_mug.jpg"));
    }
}
