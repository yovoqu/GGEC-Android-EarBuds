package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.schema.YoJsonSchema;
import com.yovo.lib_ai.schema.YoSchemaDialect;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code /v1/realtime}（及通义 {@code /api-ws/v1/realtime}）共用轮次协议族基类。
 * 收拢 {@code session.created -> session.update -> session.updated} 握手与公共事件编解码，
 * 各子类仅定制自己那份 {@code session} schema 与端点/握手头。
 */
abstract sealed class BaseRealtimeProtocol implements RealtimeWireProtocol
        permits OpenAiRealtimeBetaProtocol,
                OpenAiRealtimeGaProtocol,
                QwenRealtimeProtocol,
                XaiGrokRealtimeProtocol {

    static final String TYPE_SESSION_UPDATE = "session.update";
    static final String TYPE_INPUT_APPEND = "input_audio_buffer.append";
    static final String TYPE_INPUT_COMMIT = "input_audio_buffer.commit";
    static final String TYPE_INPUT_CLEAR = "input_audio_buffer.clear";
    static final String TYPE_RESPONSE_CREATE = "response.create";
    static final String TYPE_RESPONSE_CANCEL = "response.cancel";
    static final String TYPE_ITEM_TRUNCATE = "conversation.item.truncate";
    static final String TYPE_ITEM_CREATE = "conversation.item.create";
    static final String TYPE_ITEM_DELETE = "conversation.item.delete";

    static final String TYPE_SESSION_CREATED = "session.created";
    static final String TYPE_SESSION_UPDATED = "session.updated";
    static final String TYPE_SPEECH_STARTED = "input_audio_buffer.speech_started";
    static final String TYPE_SPEECH_STOPPED = "input_audio_buffer.speech_stopped";
    static final String TYPE_INPUT_COMMITTED = "input_audio_buffer.committed";
    static final String TYPE_RESPONSE_CREATED = "response.created";
    static final String TYPE_AUDIO_DELTA = "response.audio.delta";
    static final String TYPE_TRANSCRIPT_DELTA = "response.audio_transcript.delta";
    static final String TYPE_TEXT_DELTA = "response.text.delta";
    static final String TYPE_OUTPUT_AUDIO_DELTA = "response.output_audio.delta";
    static final String TYPE_OUTPUT_AUDIO_TRANSCRIPT_DELTA = "response.output_audio_transcript.delta";
    static final String TYPE_OUTPUT_TEXT_DELTA = "response.output_text.delta";
    static final String TYPE_TRANSLATION_DELTA = "response.translation.delta";
    static final String TYPE_OUTPUT_TRANSLATION_DELTA = "response.output_translation.delta";
    static final String TYPE_INPUT_TRANSCRIPT_DELTA = "conversation.item.input_audio_transcription.delta";
    static final String TYPE_INPUT_TRANSCRIPT_UPDATED = "conversation.item.input_audio_transcription.updated";
    static final String TYPE_INPUT_TRANSCRIPT = "conversation.item.input_audio_transcription.completed";
    static final String TYPE_OUTPUT_ITEM_ADDED = "response.output_item.added";
    static final String TYPE_OUTPUT_ITEM_DONE = "response.output_item.done";
    static final String TYPE_FUNCTION_CALL_DONE = "response.function_call_arguments.done";
    static final String TYPE_RESPONSE_DONE = "response.done";
    static final String TYPE_ERROR = "error";

    private static final String AUDIO_FRAME_PREFIX = "{\"type\":\"" + TYPE_INPUT_APPEND + "\",\"audio\":\"";
    private static final String AUDIO_FRAME_SUFFIX = "\"}";

    private final Object toolCallLock = new Object();
    private final Map<String, String> pendingFunctionNames = new HashMap<>();
    private final Set<String> emittedCallIds = new HashSet<>();
    private final Object inputTranscriptLock = new Object();
    private final Map<String, String> lastCumulativeInputTranscript = new HashMap<>();

    @Override
    public void reset() {
        resetToolCallState();
        synchronized (inputTranscriptLock) {
            lastCumulativeInputTranscript.clear();
        }
    }

    private void resetToolCallState() {
        synchronized (toolCallLock) {
            pendingFunctionNames.clear();
            emittedCallIds.clear();
        }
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
    public final List<JSONObject> onTransportOpen(@NonNull YoRealtimeConfig config) {
        // Realtime 协议由服务端主动发 session.created 发起握手
        return List.of();
    }

    @NonNull
    final JSONObject encodeSessionUpdate(@NonNull YoRealtimeConfig config) throws JSONException {
        return new JSONObject()
                .put("type", TYPE_SESSION_UPDATE)
                .put("session", encodeSessionObject(config));
    }

    @NonNull
    protected abstract JSONObject encodeSessionObject(@NonNull YoRealtimeConfig config)
            throws JSONException;

    @NonNull
    @Override
    public final InboundAction onTextFrame(@NonNull String text, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException, JSONException {
        JSONObject frame = RealtimeWireCodec.objectOf(text);
        String type = frame.optString("type", "");
        return switch (type) {
            case TYPE_SESSION_CREATED -> {
                boolean readyNow = !config.dialect().holdsAudioUntilConfigured();
                yield new InboundAction.Handshake(
                        List.of(encodeSessionUpdate(config)),
                        readyNow,
                        readyNow);
            }
            case TYPE_SESSION_UPDATED -> new InboundAction.Handshake(
                    List.of(), true, config.dialect().holdsAudioUntilConfigured());
            case TYPE_SPEECH_STARTED -> new InboundAction.Emit(new YoRealtimeOutput.SpeechStarted());
            case TYPE_SPEECH_STOPPED -> new InboundAction.Emit(new YoRealtimeOutput.SpeechStopped());
            case TYPE_INPUT_COMMITTED -> new InboundAction.Emit(
                    new YoRealtimeOutput.InputCommitted(RealtimeWireCodec.itemIdOf(frame)));
            case TYPE_RESPONSE_CREATED -> {
                resetToolCallState();
                yield new InboundAction.Emit(
                        new YoRealtimeOutput.ResponseCreated(RealtimeWireCodec.responseIdOf(frame)));
            }
            case TYPE_AUDIO_DELTA, TYPE_OUTPUT_AUDIO_DELTA ->
                    new InboundAction.Emit(new YoRealtimeOutput.AssistantAudio(
                            RealtimeWireCodec.decodeAudioDelta(frame, text, type),
                            RealtimeWireCodec.itemIdOf(frame),
                            RealtimeWireCodec.contentIndexOf(frame),
                            RealtimeWireCodec.responseIdOf(frame)));
            case TYPE_TRANSCRIPT_DELTA, TYPE_OUTPUT_AUDIO_TRANSCRIPT_DELTA -> {
                String delta = frame.optString("delta", "");
                yield delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(
                                new YoRealtimeOutput.AssistantText(delta, RealtimeWireCodec.responseIdOf(frame)),
                                InboundAction.TextChannel.AUDIO_TRANSCRIPT);
            }
            case TYPE_TEXT_DELTA, TYPE_OUTPUT_TEXT_DELTA -> {
                String delta = frame.optString("delta", "");
                yield delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(
                                new YoRealtimeOutput.AssistantText(delta, RealtimeWireCodec.responseIdOf(frame)),
                                InboundAction.TextChannel.TEXT);
            }
            case TYPE_INPUT_TRANSCRIPT_DELTA -> {
                String delta = frame.optString("delta", "");
                yield delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UserTranscriptDelta(
                                delta, RealtimeWireCodec.itemIdOf(frame)));
            }
            case TYPE_INPUT_TRANSCRIPT_UPDATED -> {
                String itemId = RealtimeWireCodec.itemIdOf(frame);
                String transcript = frame.optString("transcript", "");
                if (transcript.isEmpty()) {
                    transcript = frame.optString("delta", "");
                }
                String delta = resolveCumulativeInputTranscriptDelta(itemId, transcript);
                yield delta == null || delta.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UserTranscriptDelta(delta, itemId));
            }
            case TYPE_INPUT_TRANSCRIPT -> {
                String itemId = RealtimeWireCodec.itemIdOf(frame);
                clearCumulativeInputTranscript(itemId);
                String transcript = frame.optString("transcript", "");
                yield transcript.isEmpty()
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(new YoRealtimeOutput.UserTranscript(
                                transcript, itemId));
            }
            case TYPE_TRANSLATION_DELTA, TYPE_OUTPUT_TRANSLATION_DELTA -> {
                String delta = frame.optString("delta", "");
                if (delta.isEmpty()) {
                    yield InboundAction.Ignore.INSTANCE;
                }
                String target = frame.optString("target_language", "");
                yield new InboundAction.Emit(new YoRealtimeOutput.TranslationDelta(
                        delta, target.isEmpty() ? null : target));
            }
            case TYPE_OUTPUT_ITEM_ADDED -> {
                rememberFunctionCallItem(frame.optJSONObject("item"));
                yield InboundAction.Ignore.INSTANCE;
            }
            case TYPE_FUNCTION_CALL_DONE -> {
                YoRealtimeOutput.ToolCall call = resolveToolCallFromArgumentsDone(frame);
                yield call == null ? InboundAction.Ignore.INSTANCE : new InboundAction.Emit(call);
            }
            case TYPE_OUTPUT_ITEM_DONE -> {
                YoRealtimeOutput.ToolCall call = resolveToolCallFromOutputItem(frame.optJSONObject("item"));
                yield call == null ? InboundAction.Ignore.INSTANCE : new InboundAction.Emit(call);
            }
            case TYPE_RESPONSE_DONE -> decodeResponseDone(frame);
            case TYPE_ERROR -> {
                YoRealtimeOutput.Failed failed = RealtimeWireCodec.errorOf(frame, true);
                yield failed == null
                        ? InboundAction.Ignore.INSTANCE
                        : new InboundAction.Emit(failed);
            }
            default -> InboundAction.Ignore.INSTANCE;
        };
    }

    @NonNull
    @Override
    public final String encodeAudioFrame(@NonNull byte[] pcm16, @NonNull YoRealtimeConfig config) {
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
    public final JSONObject encodeInput(@NonNull YoRealtimeInput input) throws JSONException {
        return encodeInput(input, null);
    }

    @Nullable
    @Override
    public final JSONObject encodeInput(
            @NonNull YoRealtimeInput input,
            @Nullable YoRealtimeConfig config) throws JSONException {
        return switch (input) {
            case YoRealtimeInput.Audio audio -> new JSONObject()
                    .put("type", TYPE_INPUT_APPEND)
                    .put("audio", RealtimeWireCodec.base64(audio.pcm16()));
            case YoRealtimeInput.Cancel ignored -> new JSONObject().put("type", TYPE_RESPONSE_CANCEL);
            case YoRealtimeInput.Truncate truncate -> new JSONObject()
                    .put("type", TYPE_ITEM_TRUNCATE)
                    .put("item_id", truncate.itemId())
                    .put("content_index", Math.max(0, truncate.contentIndex()))
                    .put("audio_end_ms", Math.max(0, truncate.audioEndMs()));
            case YoRealtimeInput.Commit ignored -> new JSONObject().put("type", TYPE_INPUT_COMMIT);
            case YoRealtimeInput.Clear ignored -> new JSONObject().put("type", TYPE_INPUT_CLEAR);
            case YoRealtimeInput.DeleteItem delete -> new JSONObject()
                    .put("type", TYPE_ITEM_DELETE)
                    .put("item_id", delete.itemId());
            case YoRealtimeInput.CreateResponse create -> encodeCreateResponse(create, config);
            case YoRealtimeInput.ToolOutput tool -> new JSONObject()
                    .put("type", TYPE_ITEM_CREATE)
                    .put("item", new JSONObject()
                            .put("type", "function_call_output")
                            .put("call_id", tool.callId())
                            .put("output", tool.output()));
            case YoRealtimeInput.Image image -> encodeImageInput(image);
            case YoRealtimeInput.UpdateSession update -> encodeSessionUpdatePatch(update);
            case YoRealtimeInput.TextMessage message -> encodeTextMessage(message);
            case YoRealtimeInput.AppendInstructions append ->
                    encodeTextMessage(new YoRealtimeInput.TextMessage("user", append.content()));
            case YoRealtimeInput.AppendCommentary append ->
                    encodeTextMessage(new YoRealtimeInput.TextMessage("user", append.content()));
            case YoRealtimeInput.AppendThinking ignored -> null;
            case YoRealtimeInput.MuteInput ignored -> null;
        };
    }

    @Nullable
    private JSONObject encodeSessionUpdatePatch(@NonNull YoRealtimeInput.UpdateSession update)
            throws JSONException {
        JSONObject session = encodeSessionPatch(update);
        if (session == null || session.length() == 0) {
            return null;
        }
        return new JSONObject()
                .put("type", TYPE_SESSION_UPDATE)
                .put("session", session);
    }

    /** 子类按各自方言 schema 编码运行期 {@code session.update} 增量补丁。 */
    @Nullable
    protected abstract JSONObject encodeSessionPatch(@NonNull YoRealtimeInput.UpdateSession update)
            throws JSONException;

    /** 各方言在 {@code conversation.item.create} 中表达助手文本的内容类型（GA 为 {@code output_text}，其余为 {@code text}）。 */
    @NonNull
    protected String assistantTextContentType() {
        return "text";
    }

    @NonNull
    protected JSONObject encodeTextMessage(@NonNull YoRealtimeInput.TextMessage message)
            throws JSONException {
        boolean assistant = "assistant".equalsIgnoreCase(message.role());
        String contentType = assistant ? assistantTextContentType() : "input_text";
        JSONObject content = new JSONObject()
                .put("type", contentType)
                .put("text", message.text());
        JSONObject item = new JSONObject()
                .put("type", "message")
                .put("role", assistant ? "assistant" : "user")
                .put("content", new JSONArray().put(content));
        return new JSONObject()
                .put("type", TYPE_ITEM_CREATE)
                .put("item", item);
    }

    /** 单次回复触发编码；OpenAI 支持通过 {@code response.instructions} 做单轮覆写。 */
    @NonNull
    protected JSONObject encodeCreateResponse(
            @NonNull YoRealtimeInput.CreateResponse create,
            @Nullable YoRealtimeConfig config) throws JSONException {
        return encodeCreateResponse(create);
    }

    /** 单次回复触发编码；OpenAI 支持通过 {@code response.instructions} 做单轮覆写。 */
    @NonNull
    protected JSONObject encodeCreateResponse(@NonNull YoRealtimeInput.CreateResponse create)
            throws JSONException {
        JSONObject payload = new JSONObject().put("type", TYPE_RESPONSE_CREATE);
        if (create.instructions() != null && !create.instructions().isBlank()) {
            payload.put("response", new JSONObject().put("instructions", create.instructions().trim()));
        }
        return payload;
    }

    /**
     * 图片输入编码：OpenAI Realtime 默认走 {@code conversation.item.create} + {@code input_image}；
     * 子类（如通义 Omni-Realtime）可覆写为专属事件格式。
     */
    @Nullable
    protected JSONObject encodeImageInput(@NonNull YoRealtimeInput.Image image) throws JSONException {
        String dataUrl = "data:" + image.mimeType() + ";base64," + RealtimeWireCodec.base64(image.data());
        JSONObject content = new JSONObject()
                .put("type", "input_image")
                .put("image_url", dataUrl);
        JSONObject item = new JSONObject()
                .put("type", "message")
                .put("role", "user")
                .put("content", new JSONArray().put(content));
        return new JSONObject()
                .put("type", TYPE_ITEM_CREATE)
                .put("item", item);
    }

    @Nullable
    @Override
    public final JSONObject encodeGracefulClose() {
        return null;
    }

    // ---------------------------------------------------------------- 共享 session 子结构编码

    @NonNull
    protected static Object encodeTurn(
            @Nullable YoRealtimeTurnDetection turn,
            boolean gaDefaults) throws JSONException {
        if (turn == null) {
            return encodeOpenAiTurn(new YoRealtimeTurnDetection.OpenAi(
                    YoRealtimeTurnDetection.Kind.SERVER_VAD, null, null, null, null, null, null),
                    gaDefaults);
        }
        return switch (turn) {
            case YoRealtimeTurnDetection.Disabled ignored -> JSONObject.NULL;
            case YoRealtimeTurnDetection.Native ignored -> JSONObject.NULL;
            case YoRealtimeTurnDetection.OpenAi openAi -> encodeOpenAiTurn(openAi, gaDefaults);
            case YoRealtimeTurnDetection.Qwen qwen -> encodeQwenTurn(qwen);
        };
    }

    @NonNull
    private static JSONObject encodeOpenAiTurn(
            @NonNull YoRealtimeTurnDetection.OpenAi turn,
            boolean gaDefaults) throws JSONException {
        YoRealtimeTurnDetection.Kind kind = turn.kind() == null
                ? YoRealtimeTurnDetection.Kind.SERVER_VAD
                : turn.kind();
        JSONObject json = new JSONObject().put("type", kind.wireName());
        if (turn.threshold() != null) {
            json.put("threshold", turn.threshold());
        }
        if (turn.prefixPaddingMs() != null) {
            json.put("prefix_padding_ms", turn.prefixPaddingMs());
        }
        if (turn.silenceDurationMs() != null) {
            json.put("silence_duration_ms", turn.silenceDurationMs());
        }
        if (turn.eagerness() != null) {
            json.put("eagerness", turn.eagerness());
        }
        if (gaDefaults) {
            json.put("create_response", turn.createResponse() == null || turn.createResponse());
            json.put("interrupt_response",
                    turn.interruptResponse() == null || turn.interruptResponse());
        } else {
            if (turn.createResponse() != null) {
                json.put("create_response", turn.createResponse());
            }
            if (turn.interruptResponse() != null) {
                json.put("interrupt_response", turn.interruptResponse());
            }
        }
        return json;
    }

    @NonNull
    private static JSONObject encodeQwenTurn(@NonNull YoRealtimeTurnDetection.Qwen turn)
            throws JSONException {
        JSONObject json = new JSONObject().put("type", turn.type());
        if (turn.threshold() != null) {
            json.put("threshold", turn.threshold());
        }
        if (turn.silenceDurationMs() != null) {
            json.put("silence_duration_ms", turn.silenceDurationMs());
        }
        if (turn.prefixPaddingMs() != null) {
            json.put("prefix_padding_ms", turn.prefixPaddingMs());
        }
        if (turn.idleTimeoutMs() != null) {
            json.put("idle_timeout_ms", turn.idleTimeoutMs());
        }
        return json;
    }

    @NonNull
    protected static JSONObject transcriptionJson(@NonNull YoRealtimeTranscription transcription)
            throws JSONException {
        JSONObject json = new JSONObject().put("model", transcription.model());
        RealtimeWireCodec.putIfPresent(json, "language", transcription.language());
        RealtimeWireCodec.putIfPresent(json, "prompt", transcription.prompt());
        return json;
    }

    protected static void putNoise(
            @NonNull JSONObject parent,
            @NonNull String key,
            @Nullable YoRealtimeNoiseReduction noise) throws JSONException {
        if (noise == null) {
            return;
        }
        parent.put(key, new JSONObject().put("type", noise.wireName()));
    }

    @NonNull
    protected static JSONArray modalityArray(
            @Nullable List<YoRealtimeOutputModality> modalities,
            @NonNull YoRealtimeOutputModality... fallback) {
        JSONArray array = new JSONArray();
        if (modalities == null || modalities.isEmpty()) {
            for (YoRealtimeOutputModality modality : fallback) {
                array.put(modality.wireName());
            }
            return array;
        }
        for (YoRealtimeOutputModality modality : modalities) {
            array.put(modality.wireName());
        }
        return array;
    }

    protected void putTools(@NonNull JSONObject session, @NonNull YoRealtimeConfig config)
            throws JSONException {
        putToolList(session, config.tools());
    }

    protected void putToolList(
            @NonNull JSONObject session, @NonNull List<YoRealtimeTool> toolList)
            throws JSONException {
        if (toolList.isEmpty()) {
            return;
        }
        putToolListPatch(session, toolList);
    }

    /** 运行期 session.update 增量补丁用：允许下发空数组 {@code "tools": []} 以注销先前绑定的工具。 */
    protected void putToolListPatch(
            @NonNull JSONObject session, @NonNull List<YoRealtimeTool> toolList)
            throws JSONException {
        JSONArray tools = new JSONArray();
        for (YoRealtimeTool tool : toolList) {
            tools.put(encodeToolObject(tool));
        }
        session.put("tools", tools);
    }

    /**
     * 编码单条函数工具声明。OpenAI Realtime（Beta / GA）使用扁平结构
     * {@code {"type":"function","name":...,"description":...,"parameters":...}}；
     * 子类（如通义 Omni-Realtime）可覆写为嵌套 {@code {"type":"function","function":{...}}} 结构。
     */
    @NonNull
    protected JSONObject encodeToolObject(@NonNull YoRealtimeTool tool) throws JSONException {
        JSONObject encoded = new JSONObject().put("type", "function").put("name", tool.name());
        RealtimeWireCodec.putIfPresent(encoded, "description", tool.description());
        encoded.put("parameters", YoJsonSchema.compileToolParameters(
                tool.parameters(), YoSchemaDialect.OPENAI_FUNCTION, false));
        return encoded;
    }

    private void rememberFunctionCallItem(@Nullable JSONObject item) {
        if (item == null || !"function_call".equals(item.optString("type", ""))) {
            return;
        }
        String name = item.optString("name", "").trim();
        if (name.isEmpty()) {
            return;
        }
        String callId = item.optString("call_id", "").trim();
        String itemId = item.optString("id", "").trim();
        synchronized (toolCallLock) {
            if (!callId.isEmpty()) {
                pendingFunctionNames.put(callId, name);
            }
            if (!itemId.isEmpty()) {
                pendingFunctionNames.put(itemId, name);
            }
        }
    }

    @Nullable
    private YoRealtimeOutput.ToolCall resolveToolCallFromArgumentsDone(@NonNull JSONObject frame) {
        String callId = frame.optString("call_id", "").trim();
        String itemId = frame.optString("item_id", "").trim();
        String effectiveId = !callId.isEmpty() ? callId : itemId;
        String name = frame.optString("name", "").trim();
        String arguments = frame.optString("arguments", "");
        synchronized (toolCallLock) {
            if (name.isEmpty() && !callId.isEmpty()) {
                name = pendingFunctionNames.getOrDefault(callId, "");
            }
            if (name.isEmpty() && !itemId.isEmpty()) {
                name = pendingFunctionNames.getOrDefault(itemId, "");
            }
            if (!effectiveId.isEmpty() && !emittedCallIds.add(effectiveId)) {
                return null;
            }
        }
        return new YoRealtimeOutput.ToolCall(effectiveId, name, arguments);
    }

    @Nullable
    private YoRealtimeOutput.ToolCall resolveToolCallFromOutputItem(@Nullable JSONObject item) {
        if (item == null || !"function_call".equals(item.optString("type", ""))) {
            return null;
        }
        String callId = item.optString("call_id", "").trim();
        String itemId = item.optString("id", "").trim();
        String effectiveId = !callId.isEmpty() ? callId : itemId;
        String name = item.optString("name", "").trim();
        String arguments = item.optString("arguments", "");
        synchronized (toolCallLock) {
            if (name.isEmpty() && !callId.isEmpty()) {
                name = pendingFunctionNames.getOrDefault(callId, "");
            }
            if (name.isEmpty() && !itemId.isEmpty()) {
                name = pendingFunctionNames.getOrDefault(itemId, "");
            }
            if (effectiveId.isEmpty() || name.isEmpty()) {
                return null;
            }
            if (!emittedCallIds.add(effectiveId)) {
                return null;
            }
        }
        return new YoRealtimeOutput.ToolCall(effectiveId, name, arguments);
    }

    @NonNull
    private InboundAction decodeResponseDone(@NonNull JSONObject frame) {
        JSONObject response = frame.optJSONObject("response");
        JSONArray outputItems = response == null ? null : response.optJSONArray("output");
        List<InboundAction.Emit> events = null;
        if (outputItems != null && outputItems.length() > 0) {
            for (int i = 0; i < outputItems.length(); i++) {
                YoRealtimeOutput.ToolCall fallbackCall =
                        resolveToolCallFromOutputItem(outputItems.optJSONObject(i));
                if (fallbackCall != null) {
                    if (events == null) {
                        events = new ArrayList<>();
                    }
                    events.add(new InboundAction.Emit(fallbackCall));
                }
            }
        }
        YoRealtimeOutput.ResponseDone done = responseDoneOf(frame);
        resetToolCallState();
        if (events != null && !events.isEmpty()) {
            events.add(new InboundAction.Emit(done));
            return new InboundAction.EmitAll(events);
        }
        return new InboundAction.Emit(done);
    }

    @Nullable
    private String resolveCumulativeInputTranscriptDelta(
            @Nullable String itemId,
            @NonNull String transcript) {
        if (transcript.isEmpty()) {
            return null;
        }
        String key = itemId == null ? "" : itemId;
        synchronized (inputTranscriptLock) {
            String prev = lastCumulativeInputTranscript.get(key);
            if (prev == null || prev.isEmpty()) {
                lastCumulativeInputTranscript.put(key, transcript);
                return transcript;
            }
            if (transcript.equals(prev)) {
                return null;
            }
            lastCumulativeInputTranscript.put(key, transcript);
            if (transcript.startsWith(prev)) {
                String suffix = transcript.substring(prev.length());
                return suffix.isEmpty() ? null : suffix;
            }
            if (prev.startsWith(transcript)) {
                return null;
            }
            int commonPrefix = 0;
            int limit = Math.min(prev.length(), transcript.length());
            while (commonPrefix < limit && prev.charAt(commonPrefix) == transcript.charAt(commonPrefix)) {
                commonPrefix++;
            }
            if (commonPrefix > 0 && commonPrefix < transcript.length()) {
                return transcript.substring(commonPrefix);
            }
            return transcript;
        }
    }

    private void clearCumulativeInputTranscript(@Nullable String itemId) {
        String key = itemId == null ? "" : itemId;
        synchronized (inputTranscriptLock) {
            lastCumulativeInputTranscript.remove(key);
        }
    }

    @NonNull
    private static YoRealtimeOutput.ResponseDone responseDoneOf(@NonNull JSONObject frame) {
        JSONObject response = frame.optJSONObject("response");
        String status = response == null ? "" : response.optString("status", "");
        JSONObject usage = response == null ? null : response.optJSONObject("usage");
        if (usage == null) {
            usage = frame.optJSONObject("usage");
        }
        return new YoRealtimeOutput.ResponseDone(
                status.isEmpty() ? null : status,
                RealtimeWireCodec.readUsage(usage),
                RealtimeWireCodec.responseIdOf(frame));
    }
}
