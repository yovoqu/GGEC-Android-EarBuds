package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * OpenAI Realtime GA 协议（嵌套 {@code audio.input}/{@code audio.output} schema，与 {@code client_secrets} 复用）。
 */
final class OpenAiRealtimeGaProtocol extends BaseRealtimeProtocol {

    static final OpenAiRealtimeGaProtocol INSTANCE = new OpenAiRealtimeGaProtocol();

    private OpenAiRealtimeGaProtocol() {
    }

    @NonNull
    @Override
    public String webSocketUrl(@NonNull YoRealtimeConfig config) {
        return YoServiceEndpoints.realtime(config.baseUrl(), config.model());
    }

    @NonNull
    @Override
    protected JSONObject encodeSessionObject(@NonNull YoRealtimeConfig config) throws JSONException {
        JSONObject session = new JSONObject();
        session.put("type", "realtime");
        session.put("model", config.model());
        session.put("output_modalities",
                modalityArray(config.outputModalities(), YoRealtimeOutputModality.AUDIO));
        RealtimeWireCodec.putIfPresent(session, "instructions", config.instructions());
        JSONObject input = new JSONObject();
        input.put("format", encodeGaFormat(config.inputWireFormat()));
        input.put("turn_detection", encodeTurn(config.turnDetection(), true));
        if (config.transcription() != null) {
            input.put("transcription", transcriptionJson(config.transcription()));
        }
        putNoise(input, "noise_reduction", config.noiseReduction());
        JSONObject output = new JSONObject();
        output.put("format", encodeGaFormat(config.outputWireFormat()));
        RealtimeWireCodec.putIfPresent(output, "voice", config.voice());
        session.put("audio", new JSONObject().put("input", input).put("output", output));
        putTools(session, config);
        return session;
    }

    @NonNull
    @Override
    protected String assistantTextContentType() {
        return "output_text";
    }

    @Nullable
    @Override
    protected JSONObject encodeSessionPatch(@NonNull YoRealtimeInput.UpdateSession update)
            throws JSONException {
        JSONObject session = new JSONObject();
        session.put("type", "realtime");
        boolean changed = false;
        if (update.instructions() != null) {
            session.put("instructions", update.instructions());
            changed = true;
        }
        JSONObject audio = new JSONObject();
        if (update.turnDetection() != null) {
            audio.put("input", new JSONObject()
                    .put("turn_detection", encodeTurn(update.turnDetection(), true)));
            changed = true;
        }
        if (update.voice() != null) {
            audio.put("output", new JSONObject().put("voice", update.voice()));
            changed = true;
        }
        if (audio.length() > 0) {
            session.put("audio", audio);
        }
        if (update.tools() != null) {
            putToolListPatch(session, update.tools());
            changed = true;
        }
        return changed ? session : null;
    }

    @NonNull
    static JSONObject encodeClientSecretRequest(@NonNull YoRealtimeConfig config, int ttlSeconds)
            throws JSONException {
        if (config.dialect() != YoRealtimeDialect.OPENAI_GA) {
            throw new IllegalArgumentException("client_secrets 仅适用于 OPENAI_GA 方言");
        }
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("ttlSeconds must be positive");
        }
        return new JSONObject()
                .put("expires_after", new JSONObject()
                        .put("anchor", "created_at")
                        .put("seconds", ttlSeconds))
                .put("session", INSTANCE.encodeSessionObject(config));
    }

    @NonNull
    static YoRealtimeClientSecret parseClientSecret(@NonNull String body)
            throws YoAiProtocolException {
        JSONObject json = RealtimeWireCodec.objectOf(body);
        String value = json.optString("value", "");
        long expiresAt = json.optLong("expires_at", 0L);
        if (value.isBlank()) {
            throw new YoAiProtocolException("client_secrets 响应缺少 value", body);
        }
        return new YoRealtimeClientSecret(value, expiresAt);
    }

    @NonNull
    static JSONObject encodeGaFormat(@NonNull YoRealtimeAudioFormat format) throws JSONException {
        return switch (format.encoding()) {
            case PCM16 -> new JSONObject().put("type", "audio/pcm").put("rate", format.sampleRateHz());
            case PCMU -> new JSONObject().put("type", "audio/pcmu");
            case PCMA -> new JSONObject().put("type", "audio/pcma");
        };
    }
}
