package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.model.NetworkCacheEntry;
import com.yovo.lib_common.network.model.NetworkCachePolicy;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkCookie;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

public final class NetworkCacheAndCookieTest {

    private MockWebServer server;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void memoryCacheFirstAndNetworkElseCacheWork() {
        NetworkCacheStore cache = YoNetwork.memoryCacheStore(8, 64 * 1024);
        NetworkClient client = YoNetwork.newClient(NetworkClientConfig.builder()
                .cacheStore(cache)
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
        try {
            String url = server.url("/data").toString();
            server.enqueue(new MockResponse().setResponseCode(200).setBody("v1"));
            try (NetworkResponse r1 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.cacheFirst(60_000L)).build())) {
                assertEquals("v1", r1.bodyString());
                assertFalse(r1.fromCache());
            }
            try (NetworkResponse r2 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.cacheFirst(60_000L)).build())) {
                assertEquals("v1", r2.bodyString());
                assertTrue(r2.fromCache());
            }
            assertEquals(1, server.getRequestCount());

            server.enqueue(new MockResponse().setResponseCode(500).setBody("fail"));
            try (NetworkResponse r3 = client.execute(
                    NetworkRequest.get(url).cachePolicy(NetworkCachePolicy.networkElseCache(60_000L)).build())) {
                assertEquals("v1", r3.bodyString());
                assertTrue(r3.fromCache());
            }
        } finally {
            client.close();
        }
    }

    @Test
    public void diskCacheStorePersistsReadsRemovesAndClears() throws Exception {
        File dir = Files.createTempDirectory("yo-net-cache").toFile();
        try {
            NetworkCacheStore store = YoNetwork.diskCacheStore(dir, 1024 * 1024);
            long now = System.currentTimeMillis();
            store.put("k1", new NetworkCacheEntry(
                    200, "OK", NetworkHeaders.of(java.util.Map.of("X-Test", "1")),
                    "cached-body".getBytes(StandardCharsets.UTF_8), now, now + 60_000L));
            NetworkCacheEntry loaded = store.get("k1");
            assertNotNull(loaded);
            assertEquals(200, loaded.statusCode());
            assertEquals("1", loaded.headers().first("X-Test"));
            assertEquals("cached-body", new String(loaded.body(), StandardCharsets.UTF_8));
            store.remove("k1");
            assertNull(store.get("k1"));
            store.put("k2", loaded);
            store.clear();
            assertNull(store.get("k2"));
        } finally {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File f : children) {
                    f.delete();
                }
            }
            dir.delete();
        }
    }

    @Test
    public void memoryCookieStoreHandlesExpirySessionAndClear() {
        NetworkCookieStore store = YoNetwork.memoryCookieStore();
        long future = System.currentTimeMillis() + 60_000L;
        long past = System.currentTimeMillis() - 60_000L;
        store.saveFromResponse("https://example.com/a", List.of(
                new NetworkCookie("persist", "p1", future, "example.com", "/", true, true, true, true),
                new NetworkCookie("session", "s1", future, "example.com", "/", true, false, false, true),
                new NetworkCookie("expired", "e1", past, "example.com", "/", true, false, true, true)
        ));
        assertEquals(2, store.loadForRequest("https://example.com/b").size());
        assertEquals(0, store.loadForRequest("http://example.com/b").size()); // secure cookie rejected over http
        store.clearSession();
        List<NetworkCookie> afterSession = store.loadForRequest("https://example.com/b");
        assertEquals(1, afterSession.size());
        assertEquals("persist", afterSession.get(0).name());
        store.clearAll();
        assertEquals(0, store.loadForRequest("https://example.com/b").size());
    }
}
