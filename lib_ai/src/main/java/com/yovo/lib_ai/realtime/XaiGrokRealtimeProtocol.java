package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * xAI Grok Voice Agent 实时协议（{@code wss://api.x.ai/v1/realtime}）。
 *
 * <p>协议契约：
 * <ul>
 *   <li>握手仅携带 {@code Authorization: Bearer}，不发送 {@code OpenAI-Beta} 头；</li>
 *   <li>{@code session} 顶层声明 {@code voice}（默认 {@code eve}）、{@code instructions}、
 *       {@code turn_detection} 与扁平 {@code tools}；</li>
 *   <li>{@code audio.input/output.format} 采用 GA 格式对象，{@code audio.input.transcription} 可选；</li>
 *   <li>{@code turn_detection} 仅支持 {@code null} 或纯净 {@code server_vad}（不得透传 OpenAI 专属的
 *       {@code create_response}/{@code interrupt_response}/{@code eagerness}/{@code semantic_vad}）；</li>
 *   <li>纯音频 WebSocket，不支持图片输入帧。</li>
 * </ul>
 */
final class XaiGrokRealtimeProtocol extends BaseRealtimeProtocol {

    static final XaiGrokRealtimeProtocol INSTANCE = new XaiGrokRealtimeProtocol();

    XaiGrokRealtimeProtocol() {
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
        String voice = config.voice() == null
                ? YoRealtimeDialect.XAI_GROK.defaultVoice()
                : config.voice();
        session.put("voice", voice);
        RealtimeWireCodec.putIfPresent(session, "instructions", config.instructions());
        session.put("turn_detection", encodeGrokTurn(config.turnDetection()));

        JSONObject input = new JSONObject();
        input.put("format", RealtimeWireCodec.encodeGaFormat(config.inputWireFormat()));
        if (config.transcription() != null) {
            input.put("transcription", transcriptionJson(config.transcription()));
        }
        JSONObject output = new JSONObject();
        output.put("format", RealtimeWireCodec.encodeGaFormat(config.outputWireFormat()));
        session.put("audio", new JSONObject().put("input", input).put("output", output));

        putTools(session, config);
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
            session.put("turn_detection", encodeGrokTurn(update.turnDetection()));
        }
        if (update.tools() != null) {
            putToolListPatch(session, update.tools());
        }
        return session.length() > 0 ? session : null;
    }

    @Nullable
    @Override
    protected JSONObject encodeImageInput(@NonNull YoRealtimeInput.Image image) {
        return null;
    }

    @NonNull
    @Override
    protected String assistantTextContentType() {
        return "output_text";
    }

    @NonNull
    private static Object encodeGrokTurn(@Nullable YoRealtimeTurnDetection turn) throws JSONException {
        if (turn instanceof YoRealtimeTurnDetection.Disabled
                || turn instanceof YoRealtimeTurnDetection.Native) {
            return JSONObject.NULL;
        }
        JSONObject json = new JSONObject()
                .put("type", YoRealtimeTurnDetection.Kind.SERVER_VAD.wireName());
        if (turn instanceof YoRealtimeTurnDetection.OpenAi openAi) {
            if (openAi.threshold() != null) {
                json.put("threshold", openAi.threshold());
            }
            if (openAi.prefixPaddingMs() != null) {
                json.put("prefix_padding_ms", openAi.prefixPaddingMs());
            }
            if (openAi.silenceDurationMs() != null) {
                json.put("silence_duration_ms", openAi.silenceDurationMs());
            }
        }
        return json;
    }
}
