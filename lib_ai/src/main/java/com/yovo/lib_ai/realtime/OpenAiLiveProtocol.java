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
 * OpenAI Live Sessions 官方协议实现（{@code /v1/live/sessions}，适用 {@code gpt-live-1 / 1.1 / 1.2}）。
 *
 * <p>严格遵循 OpenAI GPT-Live API 规范并与 {@code /v1/realtime} 完全隔离：
 * <ul>
 *   <li>建连 URL 为 {@code wss://.../v1/live/sessions}（不带 {@code ?model=}）；</li>
 *   <li>客户端在 {@code onOpen} 首发 {@code session.start}（含 {@code model}、{@code instructions}、
 *       {@code audio.format}、{@code audio.output.voice}、{@code speech_eagerness} 与 {@code delegation}），
 *       等待 {@code session.started} 再放行缓存音频；</li>
 *   <li>连续全双工上下行音频（{@code session.input_audio.append} / {@code session.output_audio.delta}）与实时转写；</li>
 *   <li>完整适配 Live 原生控制原语：{@code session.instructions.append}、{@code session.commentary.append}、
 *       {@code session.thinking.append}、{@code session.input_audio.mute/unmute}、{@code session.close}，
 *       以及服务端委派生命周期事件 {@code session.delegation.created} / {@code session.delegation.completed}。</li>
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
    static final String TYPE_INSTRUCTIONS_APPEND = "session.instructions.append";
    static final String TYPE_COMMENTARY_APPEND = "session.commentary.append";
    static final String TYPE_THINKING_APPEND = "session.thinking.append";
    static final String TYPE_DELEGATION_CREATED = "session.delegation.created";
    static final String TYPE_DELEGATION_COMPLETED = "session.delegation.completed";
    static final String TYPE_OUTPUT_AUDIO_DELTA = "session.output_audio.delta";
    static final String TYPE_INPUT_TRANSCRIPT_DELTA = "session.input_transcript.delta";
    static final String TYPE_INPUT_TRANSCRIPT_DONE = "session.input_transcript.done";
    static final String TYPE_OUTPUT_TRANSCRIPT_DELTA = "session.output_transcript.delta";
    static final String TYPE_OUTPUT_TRANSCRIPT_DONE = "session.output_transcript.done";
    static final String TYPE_SESSION_USAGE_UPDATED = "session.usage.updated";
    static final String TYPE_ERROR = "error";
    static final String TYPE_SESSION_ERROR = "session.error";
    private static final String AUDIO_FRAME_PREFIX = "{\"type\":\"" + TYPE_INPUT_AUDIO_APPEND + "\",\"audio\":\"";
    private static final String AUDIO_FRAME_SUFFIX = "\"}";
    /**
     * OpenAI Live API 官方对 {@code session.commentary/thinking/instructions.append} 单次内容硬限制为 500 tokens；
     * 协议层保守裁剪至 480 估算 tokens 安全余量内，杜绝超长文本触发服务端 {@code BAD_REQUEST}。
     */
    static final int MAX_LIVE_APPEND_TOKENS = 480;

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
        audio.put("format", RealtimeWireCodec.encodeGaFormat(config.inputWireFormat()));
        if (config.voice() != null) {
            audio.put("output", new JSONObject().put("voice", config.voice()));
        }
        session.put("audio", audio);

        YoLiveSessionOptions liveOptions = config.liveOptions();
        if (liveOptions != null) {
            if (liveOptions.speechEagerness() != null) {
                session.put("speech_eagerness", liveOptions.speechEagerness().wireValue());
            }
            if (liveOptions.delegationMode() == YoLiveSessionOptions.DelegationMode.CLIENT) {
                session.put("delegation", new JSONObject().put("type", "client"));
            } else if (liveOptions.delegationMode() == YoLiveSessionOptions.DelegationMode.RESPONSES) {
                JSONObject responses = new JSONObject();
                RealtimeWireCodec.putIfPresent(responses, "model", liveOptions.responsesModel());
                RealtimeWireCodec.putIfPresent(responses, "instructions", liveOptions.responsesInstructions());
                session.put("delegation", new JSONObject()
                        .put("type", "responses")
                        .put("responses", responses));
            }
        }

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
                String eagerness = sessionObj != null ? sessionObj.optString("speech_eagerness", "") : "";
                YoAiDiagnostics.i("YoRealtime", "live session started"
                        + (sessionId.isEmpty() ? "" : " id=" + sessionId)
                        + (eagerness.isEmpty() ? "" : " eagerness=" + eagerness));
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
            case TYPE_OUTPUT_TRANSCRIPT_DONE -> {
                String transcript = frame.optString("transcript", "");
                yield new InboundAction.Emit(
                        new YoRealtimeOutput.AssistantTranscriptDone(
                                transcript,
                                RealtimeWireCodec.responseIdOf(frame)));
            }
            case TYPE_DELEGATION_CREATED -> {
                JSONObject del = frame.optJSONObject("delegation");
                String id = del != null ? del.optString("id", "") : frame.optString("delegation_id", "");
                if (id.isEmpty()) {
                    id = "del_" + System.currentTimeMillis();
                }
                String delType = del != null ? del.optString("type", "delegation") : "delegation";
                String target = del != null ? del.optString("target", "") : frame.optString("target", "");
                // 保留完整外层信封（含 offset_ms / event_id / delegation），供上层准确关联上下文
                yield new InboundAction.Emit(new YoRealtimeOutput.DelegationCreated(
                        id,
                        delType,
                        target.isEmpty() ? null : target,
                        frame.toString()));
            }
            case TYPE_DELEGATION_COMPLETED -> {
                JSONObject del = frame.optJSONObject("delegation");
                String id = del != null ? del.optString("id", "") : frame.optString("delegation_id", "");
                yield id.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.DelegationCompleted(id));
            }
            case TYPE_SESSION_USAGE_UPDATED -> {
                JSONObject usageJson = frame.optJSONObject("usage");
                if (usageJson == null || usageJson.length() == 0) {
                    yield InboundAction.Ignore.INSTANCE;
                }
                YoRealtimeUsage usage = RealtimeWireCodec.readUsage(usageJson);
                yield usage == null
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UsageUpdated(usage));
            }
            case "session.input_audio.muted",
                    "session.input_audio.unmuted",
                    "session.instructions.appended",
                    "session.commentary.appended",
                    "session.thinking.appended" -> InboundAction.Ignore.INSTANCE;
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

    @NonNull
    @Override
    public String encodeAudioFrame(@NonNull byte[] pcm16, @NonNull YoRealtimeConfig config) {
        int b64Len = ((pcm16.length + 2) / 3) * 4;
        StringBuilder out = new StringBuilder(
                AUDIO_FRAME_PREFIX.length() + b64Len + AUDIO_FRAME_SUFFIX.length());
        out.append(AUDIO_FRAME_PREFIX);
        RealtimeWireCodec.encodeInto(pcm16, out);
        out.append(AUDIO_FRAME_SUFFIX);
        return out.toString();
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
            case YoRealtimeInput.AppendInstructions append ->
                    encodeAppendEvent(TYPE_INSTRUCTIONS_APPEND, append.content(), append.delegationId());
            case YoRealtimeInput.AppendCommentary append ->
                    encodeAppendEvent(TYPE_COMMENTARY_APPEND, append.content(), append.delegationId());
            case YoRealtimeInput.AppendThinking append ->
                    encodeAppendEvent(TYPE_THINKING_APPEND, append.content(), append.delegationId());
            case YoRealtimeInput.TextMessage message -> {
                // Live 会话将 system 指令走 session.instructions.append，其余上下文/消息走 session.commentary.append
                String eventType = "system".equalsIgnoreCase(message.role())
                        ? TYPE_INSTRUCTIONS_APPEND
                        : TYPE_COMMENTARY_APPEND;
                yield encodeAppendEvent(eventType, message.text(), null);
            }
            case YoRealtimeInput.ToolOutput tool ->
                    encodeAppendEvent(TYPE_COMMENTARY_APPEND, tool.output(), tool.callId());
            case YoRealtimeInput.UpdateSession update ->
                    (update.instructions() != null && !update.instructions().isBlank())
                            ? encodeAppendEvent(TYPE_INSTRUCTIONS_APPEND, update.instructions(), null)
                            : null;
            case YoRealtimeInput.CreateResponse create ->
                    (create.instructions() != null && !create.instructions().isBlank())
                            ? encodeAppendEvent(TYPE_INSTRUCTIONS_APPEND, create.instructions(), null)
                            : null;
            case YoRealtimeInput.Cancel ignored -> null;
            case YoRealtimeInput.Truncate ignored -> null;
            case YoRealtimeInput.Commit ignored -> null;
            case YoRealtimeInput.Clear ignored -> null;
            case YoRealtimeInput.DeleteItem ignored -> null;
            case YoRealtimeInput.Image ignored -> null;
        };
    }

    @NonNull
    private static JSONObject encodeAppendEvent(
            @NonNull String type,
            @NonNull String content,
            @Nullable String delegationId) throws JSONException {
        // OpenAI Live API 规范：
        // 1) delegation_id 为必填字段（命中具体委派传字符串，会话全局注入显式传 null）；
        // 2) 单次 append content 上限 500 tokens，保守裁剪至 480 估算 tokens 以内。
        String boundedContent = clampToLiveAppendBudget(content, MAX_LIVE_APPEND_TOKENS);
        return new JSONObject()
                .put("type", type)
                .put("content", boundedContent)
                .put("delegation_id", (delegationId != null && !delegationId.isBlank())
                        ? delegationId
                        : JSONObject.NULL);
    }

    /**
     * 按保守 CJK/ASCII 混合估算将 Live append 文本裁剪至目标 token 上限以内（预留省略号余量）。
     */
    @NonNull
    static String clampToLiveAppendBudget(@NonNull String raw, int maxTokens) {
        if (raw.isEmpty() || maxTokens <= 0) {
            return "";
        }
        if (estimateLiveTokens(raw) <= maxTokens) {
            return raw;
        }
        int targetUnits = Math.max(10, (maxTokens - 2) * 10);
        int units = 0;
        int endIdx = 0;
        while (endIdx < raw.length()) {
            int cp = raw.codePointAt(endIdx);
            int cpUnits = codePointTokenUnits(cp);
            if (units + cpUnits > targetUnits) {
                break;
            }
            units += cpUnits;
            endIdx += Character.charCount(cp);
        }
        if (endIdx <= 0) {
            return "...";
        }
        return raw.substring(0, endIdx).trim() + "...";
    }

    static int estimateLiveTokens(@NonNull String text) {
        if (text.isEmpty()) {
            return 0;
        }
        int units = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            units += codePointTokenUnits(cp);
            i += Character.charCount(cp);
        }
        return (units + 9) / 10;
    }

    /** 以 0.1 token 为单位：CJK/非拉丁字符按 1.0 token（10 units），ASCII 按 0.35 token（4 units 保守上界）。 */
    private static int codePointTokenUnits(int cp) {
        if (cp <= 0x7F) {
            return 4;
        }
        return 10;
    }

    @NonNull
    @Override
    public JSONObject encodeGracefulClose() throws JSONException {
        return new JSONObject().put("type", TYPE_SESSION_CLOSE);
    }
}
