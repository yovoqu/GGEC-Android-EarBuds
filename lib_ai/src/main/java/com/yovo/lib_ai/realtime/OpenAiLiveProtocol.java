package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoAiDiagnostics;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Live Sessions 协议（{@code /v1/live/sessions}，适用 {@code gpt-live-1} / {@code gpt-live-1.1}）。
 *
 * <p>核心契约差异：
 * <ul>
 *   <li>建连地址不带 {@code ?model=}，模型写在建连首帧 {@code session.start} 里；</li>
 *   <li>客户端在 {@code onOpen} 主动发送 {@code session.start}，等待服务端 {@code session.started}
 *       再放行音频（{@code session.input_audio.append}）；</li>
 *   <li>连续全双工输出 {@code session.output_audio.delta}、{@code session.input_transcript.delta}、
 *       {@code session.output_transcript.delta}；本地主动关闭发 {@code session.close}，
 *       服务端收尾发 {@code session.closed} / {@code session.ended}。</li>
 * </ul>
 */
final class OpenAiLiveProtocol implements RealtimeWireProtocol {

    static final OpenAiLiveProtocol INSTANCE = new OpenAiLiveProtocol();

    static final String TYPE_SESSION_START = "session.start";
    static final String TYPE_SESSION_STARTED = "session.started";
    static final String TYPE_SESSION_CLOSE = "session.close";
    static final String TYPE_SESSION_CLOSED = "session.closed";
    static final String TYPE_SESSION_ENDED = "session.ended";
    static final String TYPE_INPUT_AUDIO_APPEND = "session.input_audio.append";
    static final String TYPE_INPUT_AUDIO_MUTE = "session.input_audio.mute";
    static final String TYPE_INPUT_AUDIO_UNMUTE = "session.input_audio.unmute";
    static final String TYPE_OUTPUT_AUDIO_DELTA = "session.output_audio.delta";
    static final String TYPE_INPUT_TRANSCRIPT_DELTA = "session.input_transcript.delta";
    static final String TYPE_INPUT_TRANSCRIPT_DONE = "session.input_transcript.done";
    static final String TYPE_OUTPUT_TRANSCRIPT_DELTA = "session.output_transcript.delta";
    static final String TYPE_OUTPUT_TRANSCRIPT_DONE = "session.output_transcript.done";
    static final String TYPE_SESSION_USAGE_UPDATED = "session.usage.updated";
    static final String TYPE_ERROR = "error";
    static final String TYPE_SESSION_ERROR = "session.error";

    private OpenAiLiveProtocol() {
    }

    @NonNull
    @Override
    public String webSocketUrl(@NonNull YoRealtimeConfig config) {
        return YoServiceEndpoints.liveSessions(config.baseUrl());
    }

    @NonNull
    @Override
    public Map<String, String> handshakeHeaders(@NonNull YoRealtimeConfig config) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(RealtimeWireCodec.HEADER_AUTHORIZATION, "Bearer " + config.apiKey());
        return headers;
    }

    @NonNull
    @Override
    public List<JSONObject> onTransportOpen(@NonNull YoRealtimeConfig config) throws JSONException {
        return List.of(encodeSessionStart(config));
    }

    @NonNull
    JSONObject encodeSessionStart(@NonNull YoRealtimeConfig config) throws JSONException {
        JSONObject session = new JSONObject();
        session.put("model", config.model());
        RealtimeWireCodec.putIfPresent(session, "instructions", config.instructions());

        JSONObject audio = new JSONObject();
        audio.put("format", OpenAiRealtimeGaProtocol.encodeGaFormat(config.inputWireFormat()));
        if (config.voice() != null) {
            audio.put("output", new JSONObject().put("voice", config.voice()));
        }
        session.put("audio", audio);

        return new JSONObject()
                .put("type", TYPE_SESSION_START)
                .put("session", session);
    }

    @NonNull
    @Override
    public InboundAction onTextFrame(@NonNull String text, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException {
        JSONObject frame = RealtimeWireCodec.objectOf(text);
        String type = frame.optString("type", "");
        return switch (type) {
            case TYPE_SESSION_STARTED -> {
                JSONObject sessionObj = frame.optJSONObject("session");
                String sessionId = sessionObj != null ? sessionObj.optString("id", "") : "";
                YoAiDiagnostics.i("YoRealtime", sessionId.isEmpty()
                        ? "live session started"
                        : "live session started id=" + sessionId);
                yield new InboundAction.Handshake(List.of(), true, true);
            }
            case TYPE_OUTPUT_AUDIO_DELTA -> new InboundAction.Emit(
                    new YoRealtimeOutput.AssistantAudio(
                            RealtimeWireCodec.decodeAudioDelta(frame, text, TYPE_OUTPUT_AUDIO_DELTA),
                            RealtimeWireCodec.itemIdOf(frame),
                            RealtimeWireCodec.contentIndexOf(frame)));
            case TYPE_OUTPUT_TRANSCRIPT_DELTA -> {
                String delta = frame.optString("delta", "");
                yield delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.AssistantText(
                                delta, RealtimeWireCodec.responseIdOf(frame)));
            }
            case TYPE_INPUT_TRANSCRIPT_DELTA -> {
                String delta = frame.optString("delta", "");
                yield delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UserTranscriptDelta(
                                delta, RealtimeWireCodec.itemIdOf(frame)));
            }
            case TYPE_INPUT_TRANSCRIPT_DONE -> {
                String transcript = frame.optString("transcript", "");
                yield transcript.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UserTranscript(
                                transcript, RealtimeWireCodec.itemIdOf(frame)));
            }
            case TYPE_OUTPUT_TRANSCRIPT_DONE -> new InboundAction.Emit(
                    new YoRealtimeOutput.ResponseDone(
                            "completed",
                            null,
                            RealtimeWireCodec.responseIdOf(frame)));
            case TYPE_SESSION_USAGE_UPDATED -> InboundAction.Ignore.INSTANCE;
            case TYPE_SESSION_CLOSED, TYPE_SESSION_ENDED -> {
                String reason = frame.optString("reason", "");
                YoRealtimeUsage usage = RealtimeWireCodec.readUsage(frame.optJSONObject("usage"));
                yield new InboundAction.ServerClosed(reason.isEmpty() ? null : reason, usage);
            }
            case TYPE_ERROR, TYPE_SESSION_ERROR -> {
                YoRealtimeOutput.Failed failed = RealtimeWireCodec.errorOf(frame, false);
                yield failed == null
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(failed);
            }
            default -> {
                if (!type.isEmpty()) {
                    YoAiDiagnostics.d("YoRealtime", "live unhandled type=" + type);
                }
                yield InboundAction.Ignore.INSTANCE;
            }
        };
    }

    @Nullable
    @Override
    public JSONObject encodeInput(@NonNull YoRealtimeInput input) throws JSONException {
        return switch (input) {
            case YoRealtimeInput.Audio audio -> new JSONObject()
                    .put("type", TYPE_INPUT_AUDIO_APPEND)
                    .put("audio", RealtimeWireCodec.base64(audio.pcm16()));
            case YoRealtimeInput.MuteInput mute -> new JSONObject()
                    .put("type", mute.muted() ? TYPE_INPUT_AUDIO_MUTE : TYPE_INPUT_AUDIO_UNMUTE);
            case YoRealtimeInput.Cancel ignored -> null;
            case YoRealtimeInput.Truncate ignored -> null;
            case YoRealtimeInput.Commit ignored -> null;
            case YoRealtimeInput.Clear ignored -> null;
            case YoRealtimeInput.DeleteItem ignored -> null;
            case YoRealtimeInput.CreateResponse ignored -> null;
            case YoRealtimeInput.ToolOutput ignored -> null;
            case YoRealtimeInput.Image ignored -> null;
            case YoRealtimeInput.UpdateSession ignored -> null;
            case YoRealtimeInput.TextMessage ignored -> null;
        };
    }

    @NonNull
    @Override
    public JSONObject encodeGracefulClose() throws JSONException {
        return new JSONObject().put("type", TYPE_SESSION_CLOSE);
    }
}
