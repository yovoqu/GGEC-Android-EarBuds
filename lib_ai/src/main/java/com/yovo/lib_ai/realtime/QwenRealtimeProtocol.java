package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 通义 Omni-Realtime 协议（{@code /api-ws/v1/realtime}、{@code sample_rate} 与可选 {@code translation}）。
 */
final class QwenRealtimeProtocol extends BaseRealtimeProtocol {

    static final QwenRealtimeProtocol INSTANCE = new QwenRealtimeProtocol();

    QwenRealtimeProtocol() {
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
        session.put("input_audio_format", qwenEncodingName(config.inputWireFormat()));
        session.put("output_audio_format", qwenEncodingName(config.outputWireFormat()));
        // 百炼官方 Omni-Realtime schema：turn_detection 与 input_audio_transcription 均位于 session 顶层
        session.put("turn_detection", encodeTurn(config.turnDetection(), false));
        if (config.transcription() != null) {
            session.put("input_audio_transcription", transcriptionJson(config.transcription()));
        }
        JSONObject input = new JSONObject();
        input.put("format", encodeQwenFormat(config.inputWireFormat()));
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
            session.put("audio", new JSONObject()
                    .put("output", new JSONObject().put("voice", update.voice())));
        }
        if (update.turnDetection() != null) {
            session.put("turn_detection", encodeTurn(update.turnDetection(), false));
        }
        if (update.tools() != null) {
            putToolListPatch(session, update.tools());
        }
        return session.length() > 0 ? session : null;
    }

    @NonNull
    @Override
    protected JSONObject encodeToolObject(@NonNull YoRealtimeTool tool) throws JSONException {
        // 百炼 Qwen-Omni-Realtime 官方 schema：tools[].type="function" 且详情嵌套在 function 对象内
        JSONObject fn = new JSONObject().put("name", tool.name());
        RealtimeWireCodec.putIfPresent(fn, "description", tool.description());
        fn.put("parameters", YoJsonSchema.compileToolParameters(
                tool.parameters(), YoSchemaDialect.OPENAI_FUNCTION, false));
        return new JSONObject()
                .put("type", "function")
                .put("function", fn);
    }

    @NonNull
    @Override
    protected JSONObject encodeCreateResponse(
            @NonNull YoRealtimeInput.CreateResponse create,
            @Nullable YoRealtimeConfig config) throws JSONException {
        JSONObject response = new JSONObject().put("modalities", modalityArray(
                config == null ? null : config.outputModalities(),
                YoRealtimeOutputModality.TEXT,
                YoRealtimeOutputModality.AUDIO));
        if (create.instructions() != null && !create.instructions().isBlank()) {
            response.put("instructions", create.instructions().trim());
        }
        return new JSONObject()
                .put("type", TYPE_RESPONSE_CREATE)
                .put("response", response);
    }

    @NonNull
    @Override
    protected JSONObject encodeCreateResponse(@NonNull YoRealtimeInput.CreateResponse create)
            throws JSONException {
        return encodeCreateResponse(create, null);
    }

    @NonNull
    @Override
    protected JSONObject encodeImageInput(@NonNull YoRealtimeInput.Image image) throws JSONException {
        return new JSONObject()
                .put("type", "input_image_buffer.append")
                .put("image", RealtimeWireCodec.base64(image.data()));
    }

    @NonNull
    private static String qwenEncodingName(@NonNull YoRealtimeAudioFormat format) {
        return switch (format.encoding()) {
            case PCM16 -> "pcm";
            case PCMU -> "pcmu";
            case PCMA -> "pcma";
        };
    }

    @NonNull
    private static JSONObject encodeQwenFormat(@NonNull YoRealtimeAudioFormat format)
            throws JSONException {
        return new JSONObject()
                .put("type", qwenEncodingName(format))
                .put("sample_rate", format.sampleRateHz());
    }
}
