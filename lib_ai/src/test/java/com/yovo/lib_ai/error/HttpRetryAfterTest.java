package com.yovo.lib_ai.error;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.yovo.lib_ai.api.YoAiClient;
import com.yovo.lib_ai.chat.YoChatCompletionRequest;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.platform.gemini.GeminiPlatform;
import com.yovo.lib_ai.platform.openai.OpenAiPlatform;

import org.junit.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

/**
 * 验证 HTTP 429 {@code Retry-After}（秒数与 HTTP-date）解析以及经 {@link YoAiHttpException#retryAfterMs()} 透传。
 */
public final class HttpRetryAfterTest {

    @Test
    public void parsesDeltaSecondsAndHttpDate() {
        assertEquals(5_000L, YoAiHttpException.parseRetryAfterMs("5"));
        assertEquals(1_500L, YoAiHttpException.parseRetryAfterMs("1.5"));
        assertEquals(0L, YoAiHttpException.parseRetryAfterMs("0"));
        assertEquals(-1L, YoAiHttpException.parseRetryAfterMs(null));
        assertEquals(-1L, YoAiHttpException.parseRetryAfterMs("   "));
        assertEquals(-1L, YoAiHttpException.parseRetryAfterMs("not-a-date"));
        assertEquals(-1L, YoAiHttpException.parseRetryAfterMs("-5"));

        long nowMillis = Instant.parse("2026-05-01T12:00:00Z").toEpochMilli();
        String futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis + 45_000L), ZoneOffset.UTC));
        assertEquals(45_000L, YoAiHttpException.parseRetryAfterMs(futureDate, nowMillis));

        String pastDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMillis - 10_000L), ZoneOffset.UTC));
        assertEquals(0L, YoAiHttpException.parseRetryAfterMs(pastDate, nowMillis));
    }

    @Test
    public void propagatesRetryAfterHeaderOn429Responses() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Retry-After", "12")
                    .setBody("{\"error\":{\"message\":\"Rate limit exceeded\",\"type\":\"rate_limit_error\"}}"));
            server.enqueue(new MockResponse()
                    .setResponseCode(429)
                    .setHeader("Retry-After", DateTimeFormatter.RFC_1123_DATE_TIME.format(
                            ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(30)))
                    .setBody("{\"error\":{\"message\":\"Quota exceeded\",\"status\":\"RESOURCE_EXHAUSTED\"}}"));

            String baseUrl = server.url("/").toString().replaceAll("/+$", "");
            try (YoAiClient client = YoAiClient.builder()
                    .platform(OpenAiPlatform.builder().baseUrl(baseUrl).apiKey("sk-test").build())
                    .platform(GeminiPlatform.builder().baseUrl(baseUrl).apiKey("AIza-test").build())
                    .maxRetries(0)
                    .callbackExecutor(Runnable::run)
                    .build()) {
                try {
                    client.chatCompletions("openai").complete(
                            YoChatCompletionRequest.builder()
                                    .model("gpt-4o-mini")
                                    .addUserMessage("ping")
                                    .build());
                    fail("expected YoAiHttpException");
                } catch (YoAiHttpException ex) {
                    assertEquals(429, ex.statusCode());
                    assertEquals(12_000L, ex.retryAfterMs());
                    assertEquals(YoAiErrorKind.RATE_LIMITED, YoAiErrors.kindOf(ex));
                }

                try {
                    client.gemini("gemini").generate(
                            YoGeminiRequest.builder()
                                    .model("gemini-2.5-pro")
                                    .addUserText("ping")
                                    .build());
                    fail("expected YoAiHttpException");
                } catch (YoAiHttpException ex) {
                    assertEquals(429, ex.statusCode());
                    assertTrue("Expected positive Retry-After from HTTP-date, got " + ex.retryAfterMs(),
                            ex.retryAfterMs() >= 15_000L && ex.retryAfterMs() <= 35_000L);
                    assertEquals("RESOURCE_EXHAUSTED", ex.errorType());
                }
            }
        }
    }
}
