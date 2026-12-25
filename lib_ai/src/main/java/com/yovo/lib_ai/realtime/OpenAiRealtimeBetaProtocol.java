package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;

/**
 * OpenAI Realtime Beta 协议（扁平 session 结构 + {@code OpenAI-Beta: realtime=v1}）。
 */
final class OpenAiRealtimeBetaProtocol extends BaseRealtimeProtocol {

    static final OpenAiRealtimeBetaProtocol INSTANCE = new OpenAiRealtimeBetaProtocol();

    private static final String HEADER_OPENAI_BETA = "OpenAI-Beta";
    private static final String OPENAI_BETA_VALUE = "realtime=v1";

    private OpenAiRealtimeBetaProtocol() {
    }

    @NonNull
    @Override
    public String webSocketUrl(@NonNull YoRealtimeConfig config) {
        return YoServiceEndpoints.realtime(config.baseUrl(), config.model());
    }

    @NonNull
    @Override
    public Map<String, String> handshakeHeaders(@NonNull YoRealtimeConfig config) {
        Map<String, String> headers = super.handshakeHeaders(config);
        headers.put(HEADER_OPENAI_BETA, OPENAI_BETA_VALUE);
        return headers;
    }

    @NonNull
    @Override
    protected JSONObject encodeSessionObject(@NonNull YoRealtimeConfig config) throws JSONException {
        JSONObject session = new JSONObject();
        session.put("input_audio_format", betaFormatName(config.inputWireFormat()));
        session.put("output_audio_format", betaFormatName(config.outputWireFormat()));
        session.put("turn_detection", encodeTurn(config.turnDetection(), false));
        RealtimeWireCodec.putIfPresent(session, "voice", config.voice());
        RealtimeWireCodec.putIfPresent(session, "instructions", config.instructions());
        if (config.transcription() != null) {
            session.put("input_audio_transcription", transcriptionJson(config.transcription()));
        }
        putNoise(session, "input_audio_noise_reduction", config.noiseReduction());
        List<YoRealtimeOutputModality> modalities = config.outputModalities();
        if (modalities != null && !modalities.isEmpty()) {
            session.put("modalities", modalityArray(modalities));
        }
        putTools(session, config);
        return session;
    }

    @Nullable
    @Override
    protected JSONObject encodeSessionPatch(@NonNull YoRealtimeInput.UpdateSession update)
            throws JSONException {
        JSONObject session = new JSONObject();
        if (update.turnDetection() != null) {
            session.put("turn_detection", encodeTurn(update.turnDetection(), false));
        }
        if (update.voice() != null) {
            session.put("voice", update.voice());
        }
        if (update.instructions() != null) {
            session.put("instructions", update.instructions());
        }
        if (update.tools() != null) {
            putToolListPatch(session, update.tools());
        }
        return session.length() > 0 ? session : null;
    }

    @NonNull
    private static String betaFormatName(@NonNull YoRealtimeAudioFormat format) {
        return switch (format.encoding()) {
            case PCM16 -> "pcm16";
            case PCMU -> "g711_ulaw";
            case PCMA -> "g711_alaw";
        };
    }
}
