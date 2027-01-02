package com.ggec.iot.provider.biz_agent.node;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public final class SessionImageRefRegistryTest {

    @Test
    public void evictsLeastRecentlyUsedAndTracksLatestRegisteredEntry() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry(3);

        registry.put("img_1", new byte[]{1}, "image/jpeg", 100L);
        registry.put("img_2", new byte[]{2}, "image/jpeg", 200L);
        registry.put("img_3", new byte[]{3}, "image/jpeg", 300L);

        assertEquals(3, registry.size());
        assertEquals("img_3", registry.latest().imageRefId());

        // Reading img_1 promotes it in LRU order, while latest() still reflects img_3 (most recently acquired).
        assertNotNull(registry.get("img_1"));
        assertEquals("img_3", registry.latest().imageRefId());

        // Adding img_4 should evict img_2 (least recently used), keeping img_1, img_3, img_4.
        registry.put("img_4", new byte[]{4}, "image/jpeg", 400L);
        assertEquals(3, registry.size());
        assertNull(registry.get("img_2"));
        assertNotNull(registry.get("img_1"));
        assertNotNull(registry.get("img_3"));
        assertNotNull(registry.get("img_4"));
        assertEquals("img_4", registry.latest().imageRefId());
    }

    @Test
    public void defensiveCopiesImageBytesAndClearsCleanly() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();
        byte[] source = new byte[]{10, 20, 30};
        registry.put("img_a", source, "image/jpeg", 500L);
        source[0] = 99;

        SessionImageRefRegistry.Entry fetched = registry.get("img_a");
        assertNotNull(fetched);
        assertArrayEquals(new byte[]{10, 20, 30}, fetched.bytes());

        byte[] returned = fetched.bytes();
        returned[1] = 88;
        assertArrayEquals(new byte[]{10, 20, 30}, registry.get("img_a").bytes());

        registry.clear();
        assertEquals(0, registry.size());
        assertNull(registry.latest());
    }

    @Test
    public void isolatesEntriesBySessionIdAndEvictsLeastRecentlyUsedSessions() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry(2, 2);

        registry.register("session-a", "img_1", new byte[]{1}, "image/jpeg", 100L);
        registry.register("session-b", "img_2", new byte[]{2}, "image/jpeg", 200L);

        assertNotNull(registry.get("session-a", "img_1"));
        assertNull(registry.get("session-a", "img_2"));
        assertNull(registry.get("session-b", "img_1"));
        assertEquals("img_1", registry.latest("session-a").imageRefId());
        assertEquals("img_2", registry.latest("session-b").imageRefId());
        assertEquals(2, registry.sessionCount());

        // Access session-a to make session-b least recently used, then register session-c
        assertNotNull(registry.get("session-a", "img_1"));
        registry.register("session-c", "img_3", new byte[]{3}, "image/jpeg", 300L);

        assertEquals(2, registry.sessionCount());
        assertNull("LRU session-b should be evicted when maxSessions=2 is exceeded",
                registry.get("session-b", "img_2"));
        assertNotNull(registry.get("session-a", "img_1"));
        assertNotNull(registry.get("session-c", "img_3"));

        registry.clearSession("session-a");
        assertNull(registry.latest("session-a"));
        assertNotNull(registry.latest("session-c"));
    }

    @Test
    public void missingOrBlankSessionIdsNeverCollapseIntoSharedCrossSessionBucket() {
        SessionImageRefRegistry registry = new SessionImageRefRegistry();

        registry.register("session-real", "img_real", new byte[]{1, 2}, "image/jpeg", 100L);
        registry.register(null, "img_orphan_1", new byte[]{3, 4}, "image/jpeg", 200L);
        registry.register("   ", "img_orphan_2", new byte[]{5, 6}, "image/jpeg", 300L);

        assertNull("Null sessionId lookup must never read shared bucket", registry.get(null, "img_orphan_1"));
        assertNull("Blank sessionId lookup must never read shared bucket", registry.get(" ", "img_orphan_2"));
        assertNull("Null sessionId latest must return null", registry.latest(null));
        assertNull("Blank sessionId latest must return null", registry.latest(""));
        assertEquals(0, registry.size(null));
        assertEquals(0, registry.size("   "));

        // Clearing null/blank sessionId is a safe no-op and does not disturb valid sessions
        registry.clearSession(null);
        registry.clearSession("  ");
        assertNotNull(registry.get("session-real", "img_real"));
    }
}
