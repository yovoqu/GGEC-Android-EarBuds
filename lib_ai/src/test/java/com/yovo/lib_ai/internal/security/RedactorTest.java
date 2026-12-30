package com.yovo.lib_ai.internal.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;

import org.junit.Test;

public class RedactorTest {

    @Test
    public void hidesBearerAndSkKeys() {
        String redacted = YoRedactor.redact("Authorization: Bearer sk-abcdef1234567890");
        assertFalse(redacted.contains("abcdef1234567890"));
        assertTrue(redacted.contains("Bearer ***"));
        assertFalse(redacted.contains("sk-abcdef"));
    }

    @Test
    public void hidesBase64Payload() {
        String redacted = YoRedactor.redact("data:image/png;base64,AAAAAAAABBBBBBBBCCCCCCCC");
        assertFalse(redacted.contains("AAAAAAAABBBBBBBB"));
        assertTrue(redacted.contains("data:image/png;base64,***"));
    }

    @Test
    public void hidesJsonSecrets() {
        String redacted = YoRedactor.redact("{\"api_key\":\"secret-value\",\"x\":1}");
        assertFalse(redacted.contains("secret-value"));
        assertTrue(redacted.contains("\"api_key\":\"***\""));
    }

    @Test
    public void hidesQueryParamsGoogleKeysEphemeralKeysAndApiHeaders() {
        String url = "wss://generativelanguage.googleapis.com/ws/Bidi?key=AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz123&alt=json"
                + "&api_key=my_api_key_99&token=tok_secret&access_token=acc_secret#done";
        String redactedUrl = YoRedactor.redact(url);
        assertFalse(redactedUrl.contains("AIzaSy"));
        assertFalse(redactedUrl.contains("my_api_key_99"));
        assertFalse(redactedUrl.contains("tok_secret"));
        assertFalse(redactedUrl.contains("acc_secret"));
        assertTrue(redactedUrl.contains("?key=***"));
        assertTrue(redactedUrl.contains("&alt=json"));
        assertTrue(redactedUrl.contains("&api_key=***"));
        assertTrue(redactedUrl.contains("&token=***"));
        assertTrue(redactedUrl.contains("&access_token=***#done"));

        String googleKey = YoRedactor.redact("bad key AIzaSyD1234567890abcdefghijk_lmno in request");
        assertFalse(googleKey.contains("1234567890"));
        assertTrue(googleKey.contains("AIza***"));

        String ephemeralKey = YoRedactor.redact("client secret ek_live_9876543210.abc expired");
        assertFalse(ephemeralKey.contains("9876543210"));
        assertTrue(ephemeralKey.contains("ek_***"));

        String headers = YoRedactor.redact("x-goog-api-key: secretGoog123, x-api-key: secretAnt456");
        assertFalse(headers.contains("secretGoog123"));
        assertFalse(headers.contains("secretAnt456"));
        assertTrue(headers.contains("x-goog-api-key: ***"));
        assertTrue(headers.contains("x-api-key: ***"));
    }

    @Test
    public void httpExceptionRedactsSecretsInMessageAndBody() {
        YoAiHttpException ex = ProtocolSupport.httpException(
                401,
                "req_redact",
                "{\"error\":{\"message\":\"Invalid key AIzaSyD1234567890abcdefghijk_lmno at https://host?key=secret123\"}}");
        assertFalse(ex.getMessage().contains("AIzaSyD"));
        assertFalse(ex.getMessage().contains("secret123"));
        assertTrue(ex.getMessage().contains("AIza***"));
        assertTrue(ex.getMessage().contains("?key=***"));
        assertFalse(ex.responseBody().contains("AIzaSyD"));
        assertFalse(ex.responseBody().contains("secret123"));
    }

    @Test
    public void leavesNormalText() {
        String text = "普通文本，没有密钥。";
        assertEquals(text, YoRedactor.redact(text));
    }
}
