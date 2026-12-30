package com.yovo.lib_ai.internal.retrieval;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.FakeAiNetworkPort;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public final class RetrievalCrossOriginTest {

    @Test
    public void rawStripsAuthHeadersOnCrossOriginUrlsAndKeepsOnSameOrigin() {
        Map<String, String> authHeaders = new LinkedHashMap<>();
        authHeaders.put("Authorization", "Bearer sk-secret-123456789");
        authHeaders.put("x-api-key", "ant-secret");
        authHeaders.put("x-goog-api-key", "goog-secret");
        authHeaders.put("api-key", "generic-secret");
        authHeaders.put("X-Custom-Trace", "trace-1");
        YoServiceTarget target = new YoServiceTarget("https://api.example.com/v1", authHeaders);

        FakeAiNetworkPort port = new FakeAiNetworkPort()
                .reply(FakeAiNetworkPort.bytes(200, "r1", new byte[]{1}, "application/octet-stream"))
                .reply(FakeAiNetworkPort.bytes(200, "r2", new byte[]{2}, "application/octet-stream"))
                .reply(FakeAiNetworkPort.bytes(200, "r3", new byte[]{3}, "application/octet-stream"))
                .reply(FakeAiNetworkPort.bytes(200, "r4", new byte[]{4}, "application/octet-stream"));

        // 1. Cross-origin host -> strip all auth headers
        RetrievalCalls.raw(port, target, "GET", "https://cdn.other-domain.com/files/f1", new CancelToken());
        AiHttpRequest crossHost = port.requests.get(0);
        assertNull(crossHost.headers().get("Authorization"));
        assertNull(crossHost.headers().get("x-api-key"));
        assertNull(crossHost.headers().get("x-goog-api-key"));
        assertNull(crossHost.headers().get("api-key"));
        assertEquals("trace-1", crossHost.headers().get("X-Custom-Trace"));
        assertEquals("lib_ai", crossHost.headers().get("User-Agent"));

        // 2. Cross-scheme downgrade (http vs https) -> strip all auth headers
        RetrievalCalls.raw(port, target, "GET", "http://api.example.com/files/f2", new CancelToken());
        AiHttpRequest crossScheme = port.requests.get(1);
        assertNull(crossScheme.headers().get("Authorization"));
        assertNull(crossScheme.headers().get("x-api-key"));

        // 3. Same-origin explicit default port (:443) -> keep auth headers
        RetrievalCalls.raw(port, target, "GET", "https://api.example.com:443/v1/files/f3", new CancelToken());
        AiHttpRequest sameOriginPort = port.requests.get(2);
        assertEquals("Bearer sk-secret-123456789", sameOriginPort.headers().get("Authorization"));
        assertEquals("ant-secret", sameOriginPort.headers().get("x-api-key"));

        // 4. Relative path -> keep auth headers
        RetrievalCalls.raw(port, target, "GET", "/v1/files/f4", new CancelToken());
        AiHttpRequest relative = port.requests.get(3);
        assertEquals("Bearer sk-secret-123456789", relative.headers().get("Authorization"));
        assertEquals("https://api.example.com/v1/files/f4", relative.url());

        assertTrue(RetrievalCalls.isSameOrigin("https://api.example.com/v1", "https://API.EXAMPLE.COM:443/other"));
        assertFalse(RetrievalCalls.isSameOrigin("https://api.example.com", "https://api.example.com:8443/other"));
        assertFalse(RetrievalCalls.isSameOrigin("https://api.example.com", "not a valid uri ::"));
    }
}
