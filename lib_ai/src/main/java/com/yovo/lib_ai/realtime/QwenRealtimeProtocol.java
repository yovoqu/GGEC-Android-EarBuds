package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 通义 Omni-Realtime 协议（{@code /api-ws/v1/realtime}、{@code sample_rate} 与可选 {@code translation}）。
 */
final class QwenRealtimeProtocol extends BaseRealtimeProtocol {

    static final QwenRealtimeProtocol INSTANCE = new QwenRealtimeProtocol();

    private QwenRealtimeProtocol() {
    }

    @NonNull
    @Override
    public String webSocketUrl(@NonNull YoRealtimeConfig config) {
        return YoServiceEndpoints.qwenRealtime(config.baseUrl(), config.model());
    }

    @NonNull
    @Override
    protected JSONObject encodeSessionObject(@NonNull YoRealtimeConfig config) throws JSONException {
        JSONObject session = new JSONObject();
        session.put("modalities", modalityArray(
                config.outputModalities(), YoRealtimeOutputModality.TEXT, YoRealtimeOutputModality.AUDIO));
        RealtimeWireCodec.putIfPresent(session, "instructions", config.instructions());
        String voice = config.voice() == null ? "Tina" : config.voice();
        session.put("voice", voice);
        JSONObject input = new JSONObject();
        input.put("format", encodeQwenFormat(config.inputWireFormat()));
        input.put("turn_detection", encodeTurn(config.turnDetection(), false));
        if (config.transcription() != null) {
            input.put("transcription", transcriptionJson(config.transcription()));
        }
        JSONObject output = new JSONObject();
        output.put("format", encodeQwenFormat(config.outputWireFormat()));
        output.put("voice", voice);
        session.put("audio", new JSONObject().put("input", input).put("output", output));
        putTools(session, config);
        if (config.translationTarget() != null) {
            session.put("translation", new JSONObject().put("target_language", config.translationTarget()));
        }
        return session;
    }

    @Nullable
    @Override
    protected JSONObject encodeSessionPatch(@NonNull YoRealtimeInput.UpdateSession update)
            throws JSONException {
        JSONObject session = new JSONObject();
        if (update.instructions() != null) {
            session.put("instructions", update.instructions());
        }
        if (update.voice() != null) {
            session.put("voice", update.voice());
        }
        if (update.turnDetection() != null) {
            session.put("audio", new JSONObject()
                    .put("input", new JSONObject()
                            .put("turn_detection", encodeTurn(update.turnDetection(), false))));
        }
        if (update.tools() != null) {
            putToolList(session, update.tools());
        }
        return session.length() > 0 ? session : null;
    }

    @NonNull
    @Override
    protected JSONObject encodeCreateResponse(@NonNull YoRealtimeInput.CreateResponse create)
            throws JSONException {
        return new JSONObject().put("type", TYPE_RESPONSE_CREATE);
    }

    @NonNull
    @Override
    protected JSONObject encodeImageInput(@NonNull YoRealtimeInput.Image image) throws JSONException {
        return new JSONObject()
                .put("type", "input_image_buffer.append")
                .put("image", RealtimeWireCodec.base64(image.data()));
    }

    @NonNull
    private static JSONObject encodeQwenFormat(@NonNull YoRealtimeAudioFormat format)
            throws JSONException {
        String type = switch (format.encoding()) {
            case PCM16 -> "pcm";
            case PCMU -> "pcmu";
            case PCMA -> "pcma";
        };
        return new JSONObject().put("type", type).put("sample_rate", format.sampleRateHz());
    }
}
