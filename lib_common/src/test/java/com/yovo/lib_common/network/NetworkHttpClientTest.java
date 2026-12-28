package com.yovo.lib_common.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.model.MultipartBodySpec;
import com.yovo.lib_common.network.model.NetworkBody;
import com.yovo.lib_common.network.model.NetworkClientConfig;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;
import com.yovo.lib_common.network.model.NetworkRetryPolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

public final class NetworkHttpClientTest {

    private MockWebServer server;
    private NetworkClient client;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        client = YoNetwork.newClient(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .defaultHeader("X-Default", "yes")
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
    }

    @After
    public void tearDown() throws Exception {
        client.close();
        server.shutdown();
    }

    @Test
    public void supportsGetQueryDefaultHeadersAndIdempotencyKey() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"ok\":true}"));
        NetworkRequest req = NetworkRequest.get("/api/items")
                .query("q", "ear buds")
                .idempotencyKey("idem-1")
                .header("X-Req", "123")
                .build();
        try (NetworkResponse res = client.execute(req)) {
            assertTrue(res.isSuccessful());
            assertEquals("{\"ok\":true}", res.bodyString());
        }
        RecordedRequest recorded = server.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("GET", recorded.getMethod());
        assertTrue(recorded.getPath().startsWith("/api/items?q="));
        assertEquals("yes", recorded.getHeader("X-Default"));
        assertEquals("123", recorded.getHeader("X-Req"));
        assertEquals("idem-1", recorded.getHeader("Idempotency-Key"));
    }

    @Test
    public void supportsPostJsonFormMultipartAndGzipBodies() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("json-ok"));
        try (NetworkResponse res = client.execute(NetworkRequest.post("/json").jsonBody("{\"a\":1}").build())) {
            assertEquals("json-ok", res.bodyString());
        }
        RecordedRequest jsonReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("{\"a\":1}", jsonReq.getBody().readUtf8());

        server.enqueue(new MockResponse().setResponseCode(200).setBody("form-ok"));
        try (NetworkResponse res = client.execute(
                NetworkRequest.post("/form").body(NetworkBody.form(Map.of("k", "v"))).build())) {
            assertEquals("form-ok", res.bodyString());
        }
        RecordedRequest formReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertTrue(formReq.getBody().readUtf8().contains("k=v"));

        server.enqueue(new MockResponse().setResponseCode(200).setBody("mp-ok"));
        MultipartBodySpec mp = MultipartBodySpec.builder()
                .addFormField("model", "whisper")
                .addBytesPart("file", "a.wav", "RIFF".getBytes(StandardCharsets.UTF_8), "audio/wav")
                .build();
        try (NetworkResponse res = client.execute(
                NetworkRequest.post("/mp").body(NetworkBody.multipart(mp)).build())) {
            assertEquals("mp-ok", res.bodyString());
        }
        RecordedRequest mpReq = server.takeRequest(2, TimeUnit.SECONDS);
        String mpBody = mpReq.getBody().readUtf8();
        assertTrue(mpBody.contains("whisper"));
        assertTrue(mpBody.contains("RIFF"));

        server.enqueue(new MockResponse().setResponseCode(200).setBody("gz-ok"));
        try (NetworkResponse res = client.execute(
                NetworkRequest.post("/gz").jsonBody("{\"hello\":\"gzip\"}").gzipRequest(true).build())) {
            assertEquals("gz-ok", res.bodyString());
        }
        RecordedRequest gzReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertEquals("gzip", gzReq.getHeader("Content-Encoding"));
        byte[] compressed = gzReq.getBody().readByteArray();
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            String inflated = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertEquals("{\"hello\":\"gzip\"}", inflated);
        }
    }

    @Test
    public void truncatesErrorBodyAndEnforcesPerRequestTimeout() {
        String big = "x".repeat(20_000);
        server.enqueue(new MockResponse().setResponseCode(500).setBody(big));
        try (NetworkResponse res = client.execute(
                NetworkRequest.get("/err").maxErrorBodyBytes(1024).build())) {
            assertFalse(res.isSuccessful());
            assertEquals(500, res.statusCode());
            assertEquals(1024, res.bodyBytes().length);
        }

        server.enqueue(new MockResponse().setResponseCode(200).setBody("slow").setBodyDelay(700, TimeUnit.MILLISECONDS));
        try {
            client.execute(NetworkRequest.get("/slow").callTimeoutMillis(100L).build());
            fail("Expected timeout NetworkException");
        } catch (NetworkException expected) {
            assertEquals(NetworkErrorKind.TIMEOUT, expected.kind());
            assertTrue(expected.isTimeout());
        }
    }

    @Test
    public void derivedClientCloseDoesNotBreakParent() {
        NetworkClient derived = client.derive(NetworkClientConfig.builder()
                .baseUrl(server.url("/").toString())
                .retryPolicy(NetworkRetryPolicy.none())
                .build());
        server.enqueue(new MockResponse().setResponseCode(200).setBody("child"));
        try (NetworkResponse res = derived.execute(NetworkRequest.get("/c").build())) {
            assertEquals("child", res.bodyString());
        }
        derived.close();

        server.enqueue(new MockResponse().setResponseCode(200).setBody("parent-still-alive"));
        try (NetworkResponse res = client.execute(NetworkRequest.get("/p").build())) {
            assertEquals("parent-still-alive", res.bodyString());
        }
    }

    @Test
    public void cancelByTagCancelsInFlightRequest() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("late").setBodyDelay(2, TimeUnit.SECONDS));
        Object tag = new Object();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Future<?> future = executor.submit(() -> {
                started.countDown();
                try {
                    client.execute(NetworkRequest.get("/hang").tag(tag).build());
                    fail("Should have been cancelled");
                } catch (NetworkException expected) {
                    // OkHttp cancel surfaces as IO/CANCELLED depending on race.
                    assertTrue(expected.kind() == NetworkErrorKind.CANCELLED
                            || expected.kind() == NetworkErrorKind.IO);
                }
            });
            started.await(1, TimeUnit.SECONDS);
            Thread.sleep(150);
            client.cancelByTag(tag);
            future.get(3, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}
